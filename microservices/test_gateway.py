import json
import unittest
import httpx
from fastapi.testclient import TestClient
from gateway import create_app, EXPORT_FIELDS

TOKEN="gateway-test-token-"+"a"*40
AUTH={"Authorization":"Bearer alice-token"}
class GatewayTests(unittest.TestCase):
    def setUp(self):
        self.calls=[]; self.down=set(); self.responses={}
        def handle(request):
            self.calls.append(request)
            host=request.url.host; path=request.url.path
            if host in self.down: raise httpx.ConnectError("synthetic outage",request=request)
            if (host,path) in self.responses: return self.responses[(host,path)]
            if "/health" in path: return httpx.Response(200,json={"status":"UP"})
            if host=="identity" and path=="/api/v1/users/profile":
                return httpx.Response(200,json={"data":{"id":7}}) if request.headers.get("Authorization")=="Bearer alice-token" else httpx.Response(401)
            if host=="identity" and path=="/api/v1/users/export": return httpx.Response(200,json={"profile":{"id":7},"notifications":[],"expenses":[]})
            if host=="ledger" and path=="/api/internal/v1/ledger/export":
                return httpx.Response(200,json={k:[{"id":1}] if k=="expenses" else [] for k in EXPORT_FIELDS})
            if host=="identity" and path=="/api/v1/users/account": return httpx.Response(200,json={"success":True,"data":None})
            return httpx.Response(200,json={"owner":host,"path":path})
        self.ctx=TestClient(create_app("http://identity","http://ledger",TOKEN,httpx.MockTransport(handle),"http://analytics","http://notifications"))
        self.client=self.ctx.__enter__()
    def tearDown(self): self.ctx.__exit__(None,None,None)
    def test_authentication_and_actor_binding(self):
        r=self.client.post("/api/v1/expenses",headers={**AUTH,"X-SEM-Actor":"42","X-SEM-Gateway-Token":"fake","Idempotency-Key":"operation-key"},json={"title":"Test"})
        self.assertEqual(200,r.status_code)
        self.assertEqual(["identity","ledger"],[r.url.host for r in self.calls])
        call=self.calls[-1]
        self.assertEqual("7",call.headers["X-SEM-Actor"])
        self.assertEqual(TOKEN,call.headers["X-SEM-Gateway-Token"])
        self.assertEqual("operation-key",call.headers["Idempotency-Key"])
        self.assertNotIn("Authorization",call.headers)
        self.assertEqual({"title":"Test"},json.loads(call.content))
    def test_no_unauthenticated_financial_access(self):
        self.assertEqual(401,self.client.get("/api/v1/expenses").status_code)
        self.assertFalse(self.calls)
        self.assertEqual(401,self.client.get("/api/v1/expenses",headers={"Authorization":"Bearer forged"}).status_code)
        self.assertEqual(["identity"],[r.url.host for r in self.calls])
    def test_service_allowlist_and_no_internal_routes(self):
        self.assertEqual("identity",self.client.get("/api/v1/notifications",headers=AUTH).json()["owner"])
        self.assertEqual("identity",self.client.get("/api/v1/users/profile",headers=AUTH).json().get("owner","identity"))
        self.assertEqual("ledger",self.client.get("/api/expenses",headers=AUTH).json()["owner"])
        for path in ("/api/internal/v1/ledger/deletion","/internal/v1/events","/api/v1/unknown"):
            self.assertEqual(404,self.client.post(path,headers=AUTH).status_code,path)
    def test_fail_closed_on_identity_outage(self):
        self.down.add("identity")
        self.assertEqual(503,self.client.get("/api/v1/expenses",headers=AUTH).status_code)
        self.assertNotIn("ledger",[r.url.host for r in self.calls])
    def test_export_combines_data_and_fails_closed(self):
        r=self.client.get("/api/v1/users/export",headers=AUTH)
        self.assertEqual(200,r.status_code)
        self.assertEqual([{"id":1}],r.json()["expenses"])
        self.assertEqual({"id":7},r.json()["profile"])
        self.down.add("ledger")
        self.assertEqual(503,self.client.get("/api/v1/users/export",headers=AUTH).status_code)
    def test_deletion_response_discloses_eventual_consistency(self):
        r=self.client.request("DELETE","/api/v1/users/account",headers=AUTH,json={"password":"test"})
        self.assertEqual(200,r.status_code)
        self.assertIn("queued",r.json()["message"])
    def test_malformed_identity_responses_fail_closed(self):
        for response in (httpx.Response(200,text="upstream startup page"),httpx.Response(200,json=[])):
            with self.subTest(body=response.content):
                self.responses[("identity","/api/v1/users/account")]=response
                r=self.client.request("DELETE","/api/v1/users/account",headers=AUTH,json={"password":"test"})
                self.assertEqual(502,r.status_code)
                self.assertEqual("Invalid identity response",r.json()["message"])
        self.responses[("identity","/api/v1/users/profile")]=httpx.Response(200,json={"data":{"id":True}})
        self.assertEqual(502,self.client.get("/api/v1/expenses",headers=AUTH).status_code)
        self.assertNotIn("ledger",[r.url.host for r in self.calls])
    def test_readiness_and_request_limits(self):
        self.assertEqual(200,self.client.get("/actuator/health/readiness").status_code)
        self.down.add("notifications")
        self.assertEqual(503,self.client.get("/actuator/health/readiness").status_code)
        self.assertEqual(200,self.client.get("/health").status_code)
        self.assertEqual(413,self.client.post("/api/v1/expenses",headers=AUTH,content=b"x"*(1024*1024+1)).status_code)
    def test_notification_outage_does_not_block_ledger_route(self):
        self.down.add("notifications")
        self.assertEqual(200,self.client.post("/api/v1/expenses",headers=AUTH,json={"amount":12}).status_code)

if __name__=="__main__": unittest.main()
