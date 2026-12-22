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


class GeminiGatewayTests(unittest.TestCase):
    def setUp(self):
        self.cloud, self.local = [], []
        self.plan = dict(intent="spending", scope="title", subject="Metro", period="week")
        self.failure = None
        self.question = "How much went to Metro in the last 7 days?"

    def provider(self, request):
        self.cloud.append(request)
        if self.failure == "timeout":
            raise httpx.ReadTimeout("private upstream error")
        if isinstance(self.failure, int):
            return httpx.Response(self.failure, text="private upstream error")
        if self.failure == "invalid":
            return httpx.Response(200, text="not JSON")
        if self.failure == "oversize":
            return httpx.Response(200, content=b"x" * 32769)
        return httpx.Response(200, json={"candidates": [
            {"finishReason": self.failure or "STOP",
             "content": {"parts": [{"text": json.dumps(self.plan)}]}}]})

    def upstream(self, request):
        self.local.append(request)
        if request.url.host == "identity":
            return httpx.Response(200, json={"data": {"id": 7, "email": "private@example.org"}})
        return httpx.Response(200, json={"mode": "RULE_BASED", "answer": "ledger answer"})

    def gateway(self, key="synthetic-key"):
        from unittest.mock import patch
        with patch.dict("os.environ", {"GEMINI_API_KEY": key, "GEMINI_MODEL": "gemini-3.1-flash-lite"}):
            return TestClient(create_app("http://identity", "http://ledger", TOKEN, httpx.MockTransport(self.upstream),
                                         gemini_transport=httpx.MockTransport(self.provider)))

    def ask(self, client, **extra):
        return client.post("/api/v1/ai/query", headers=AUTH,
                           json={"query": self.question, "useGemini": True, **extra})

    def test_preview_confirmation_and_credential_isolation(self):
        with self.gateway() as client:
            self.assertTrue(client.get("/api/v1/ai/capabilities", headers=AUTH).json()["gemini"])
            answer = self.ask(client, userId=42, history=["private history"]).json()
            self.assertEqual("GEMINI_PREVIEW", answer["mode"])
            self.assertEqual("How much did I spend at Metro in the last 7 days?", answer["proposedQuery"])
            self.assertTrue(all(r.url.host == "identity" for r in self.local))
            request, = self.cloud
            self.assertEqual("synthetic-key", request.headers["x-goog-api-key"])
            self.assertEqual("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite:generateContent", str(request.url))
            self.assertNotIn("Authorization", request.headers)
            self.assertNotIn("X-SEM-Actor", request.headers)
            self.assertNotIn("X-SEM-Gateway-Token", request.headers)
            self.assertNotIn(b"private", request.content)
            self.assertEqual([{"role":"user","parts":[{"text":self.question}]}], json.loads(request.content)["contents"])
            local = self.ask(client, useGemini=False, query=answer["proposedQuery"]).json()
            self.assertEqual("RULE_BASED", local["mode"])
            self.assertEqual(1, len(self.cloud))
            self.assertEqual("7", self.local[-1].headers["X-SEM-Actor"])
            self.assertNotIn("x-goog-api-key", self.local[-1].headers)

    def test_auth_and_request_validation_before_provider(self):
        with self.gateway() as client:
            self.assertEqual(401, client.post("/api/v1/ai/query", json={"query":"test","useGemini":True}).status_code)
            self.assertEqual(400, self.ask(client, query="x"*501).status_code)
            self.assertEqual(400, self.ask(client, useGemini="true").status_code)
            self.assertEqual(400, self.ask(client, query="  ").status_code)
            for q in ["my PIN is 1234", "card 1234 5678 9012 3456", "user@example.com"]:
                self.assertEqual("LOCAL_FALLBACK", self.ask(client, query=q).json()["mode"])
            self.assertFalse(self.cloud)

    def test_unconfigured_and_legacy_clients_do_not_contact_google(self):
        with self.gateway("") as client:
            self.assertFalse(client.get("/api/v1/ai/capabilities", headers=AUTH).json()["gemini"])
            self.assertEqual("LOCAL_FALLBACK", self.ask(client).json()["mode"])
        with self.gateway() as client:
            self.assertEqual("RULE_BASED", client.post("/api/v1/ai/query",headers=AUTH,json={"query":"expenses"}).json()["mode"])
        self.assertFalse(self.cloud)

    def test_unavailable_or_blocked_provider_uses_original_question(self):
        for failure in [403, 429, 503, 302, "timeout", "invalid", "SAFETY", "oversize"]:
            with self.subTest(failure=failure), self.gateway() as client:
                self.failure = failure
                result = self.ask(client)
                self.assertEqual("LOCAL_FALLBACK", result.json()["mode"])
                self.assertNotIn("private", result.text)
                self.assertEqual({"query": self.question}, json.loads(self.local[-1].content))

    def test_illegal_model_output_never_executes(self):
        for change in [dict(subject="Another merchant"), dict(actor=42), dict(intent="transfer"),
                       dict(intent="forecast"), dict(period="lifetime"), dict(subject=123)]:
            with self.subTest(change=change), self.gateway() as client:
                original = self.plan
                self.plan = {**original, **change}
                self.assertEqual("LOCAL_FALLBACK", self.ask(client).json()["mode"])
                self.assertEqual({"query":self.question}, json.loads(self.local[-1].content))
                self.plan = original

    def test_per_user_quota_falls_back_without_retry(self):
        from unittest.mock import patch
        with self.gateway() as client, patch("gateway.time", new=type("Clock", (), {"monotonic":lambda: 90})):
            for _ in range(5):
                self.assertEqual("GEMINI_PREVIEW", self.ask(client).json()["mode"])
            self.assertEqual("LOCAL_FALLBACK", self.ask(client).json()["mode"])
            self.assertEqual(5, len(self.cloud))
