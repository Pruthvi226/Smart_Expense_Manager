import os
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4
from fastapi.testclient import TestClient
from analytics import app
from notifications import create_app

TOKEN = "synthetic-test-token-" + "a"*40
AUTH = {"Authorization": "Bearer " + TOKEN}
os.environ["APP_MICROSERVICES_TOKEN"] = TOKEN
SNAPSHOT = {"startDate":"2026-11-18","endDate":"2026-12-18","months":1,
            "daily":{"2026-12-01":"1200.00","2026-12-02":"600.00"},
            "heatmap":{"2026-12-01":1,"2026-12-02":2},
            "currentCategories":{"Housing":"1200","Food":"600"},
            "previousCategories":{"Food":"300"},"currentYear":"1800","previousYear":"900"}

class AnalyticsTests(unittest.TestCase):
    def setUp(self): self.client = TestClient(app)
    def test_aggregate_contract(self):
        r=self.client.post("/internal/v1/analytics",json=SNAPSHOT,headers=AUTH)
        self.assertEqual(200,r.status_code,r.text)
        x=r.json()
        self.assertEqual("58.06",x["averageDailySpending"])
        self.assertEqual("1200.00",x["highestSpendingDay"]["amount"])
        self.assertEqual("900.00",x["movingAverage"][-1]["value"])
        self.assertEqual({"Housing":100.0,"Food":100.0},x["categoryGrowth"])
        self.assertEqual(100.0,x["yearOverYearComparison"]["percentageChange"])
        self.assertEqual("1890.0000",x["forecastNextMonthSpending"])
    def test_empty_and_invalid(self):
        empty={**SNAPSHOT,"daily":{},"heatmap":{},"currentCategories":{},"previousCategories":{},"currentYear":"0","previousYear":"0"}
        x=self.client.post("/internal/v1/analytics",json=empty,headers=AUTH)
        self.assertEqual(200,x.status_code,x.text)
        self.assertEqual("0.00",x.json()["averageDailySpending"])
        self.assertEqual(422,self.client.post("/internal/v1/analytics",json={**SNAPSHOT,"heatmap":{}},headers=AUTH).status_code)
    def test_private(self):
        self.assertEqual(401,self.client.post("/internal/v1/analytics",json=SNAPSHOT).status_code)

class NotificationTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.path=self.tmp.name+"/inbox.sqlite3"
        self.client=TestClient(create_app(self.path))
    def tearDown(self): self.tmp.cleanup()
    def emit(self,uid=1,kind="WELCOME",event_id=None):
        e={"eventId":str(event_id or uuid4()),"userId":uid,"type":kind,"title":"Test","message":"Synthetic"}
        r=self.client.post("/internal/v1/events",json=e,headers=AUTH)
        self.assertEqual(200,r.status_code,r.text)
        return r.json()
    def inbox(self,uid):
        return self.client.get(f"/internal/v1/users/{uid}/notifications",headers=AUTH).json()["content"]
    def test_replay_restart_and_ownership(self):
        event=uuid4()
        self.assertFalse(self.emit(event_id=event)["duplicate"])
        self.assertTrue(self.emit(event_id=event)["duplicate"])
        self.client=TestClient(create_app(self.path))
        self.assertTrue(self.emit(event_id=event)["duplicate"])
        n=self.inbox(1)
        self.assertEqual(1,len(n))
        ident=n[0]["id"]
        self.assertEqual([],self.inbox(2))
        self.assertEqual(404,self.client.patch(f"/internal/v1/users/2/notifications/{ident}/read",headers=AUTH).status_code)
        self.assertEqual(204,self.client.patch(f"/internal/v1/users/1/notifications/{ident}/read",headers=AUTH).status_code)
        self.assertTrue(self.inbox(1)[0]["isRead"])
    def test_delete_prevents_late_event(self):
        self.emit()
        self.emit(2)
        self.emit(kind="USER_DELETED")
        self.emit(kind="LARGE_EXPENSE")
        self.assertEqual([],self.inbox(1))
        self.assertEqual(1,len(self.inbox(2)))
        self.assertEqual([],self.client.get("/internal/v1/users/1/export",headers=AUTH).json())
    def test_concurrent_replay_creates_one_notification(self):
        event=uuid4()
        with ThreadPoolExecutor(max_workers=8) as workers:
            results=list(workers.map(lambda _:self.emit(event_id=event),range(8)))
        self.assertEqual(1,sum(not result["duplicate"] for result in results))
        self.assertEqual(1,len(self.inbox(1)))
    def test_concurrent_deletion_and_late_events_leave_no_notifications(self):
        self.emit()
        with ThreadPoolExecutor(max_workers=8) as workers:
            list(workers.map(lambda i:self.emit(kind="USER_DELETED" if i==3 else "LARGE_EXPENSE"),range(8)))
        self.assertEqual([],self.inbox(1))
        self.emit(kind="WELCOME")
        self.assertEqual([],self.inbox(1))
    def test_private(self):
        self.assertEqual(401,self.client.get("/internal/v1/users/1/notifications").status_code)

if __name__ == "__main__":
    unittest.main()
