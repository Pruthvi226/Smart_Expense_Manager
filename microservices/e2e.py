"""Black-box contract and recovery checks against disposable Compose staging."""
import json
import subprocess
import time
import uuid
from datetime import date
import urllib.request
import urllib.error

BASE = "http://127.0.0.1:3100/api/v1"
def request(method,path,body=None,token=None,expected=200):
    headers={"Content-Type":"application/json","Idempotency-Key":str(uuid.uuid4())}
    if token: headers["Authorization"]="Bearer "+token
    req=urllib.request.Request(BASE+path, data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        with urllib.request.urlopen(req,timeout=20) as r:
            code,raw=r.status,r.read()
    except urllib.error.HTTPError as e:
        code,raw=e.code,e.read()
    allowed=expected if isinstance(expected,tuple) else (expected,)
    assert code in allowed, f"{method} {path}: {code}; expected {allowed}"
    return json.loads(raw) if raw else None

def register():
    password="Test!Aa9"+uuid.uuid4().hex
    body={"name":"Staging QA","email":f"test-{uuid.uuid4().hex}@example.com","password":password}
    x=request("POST","/auth/register",body,expected=(200,201))
    data=x.get("data",x)
    token=data.get("accessToken") or data.get("token")
    assert token
    return token,password

def expense(token,amount):
    request("POST","/expenses",{"title":"Synthetic staging expense","amount":amount,"category":"Food & Dining","expenseDate":date.today().isoformat(),"description":"CI test"},token,(200,201))

def inbox(token):
    return request("GET","/notifications",token=token)["content"]

def wait_for(token,kind,count=1):
    end=time.monotonic()+100
    while time.monotonic()<end:
        matches=[n for n in inbox(token) if n["type"]==kind]
        if len(matches)>=count:
            assert len(matches)==count
            return matches
        time.sleep(2)
    raise AssertionError(f"Timed out waiting for {kind}")

def compose(*args):
    subprocess.run(["docker","compose","-f","compose.microservices.yml",*args],check=True)

a,password=register()
b,_=register()
welcome=wait_for(a,"WELCOME")[0]
wait_for(b,"WELCOME")
request("PATCH",f"/notifications/{welcome['id']}/read",token=b,expected=404)
request("PATCH",f"/notifications/{welcome['id']}/read",token=a,expected=204)
assert any(n["id"]==welcome["id"] and n["isRead"] for n in inbox(a))

# Confirm the public transaction API succeeds while notification consumer is down.
compose("stop","notifications")
try:
    expense(a,5500)
    # Analytics service independently computes the user's own aggregates.
    stats=request("GET","/analytics?months=1",token=a)
    assert float(stats["highestSpendingDay"]["amount"])==5500
    assert float(request("GET","/analytics?months=1",token=b)["highestSpendingDay"]["amount"])==0
finally:
    compose("start","notifications")
wait_for(a,"LARGE_EXPENSE")
assert not any(n["type"]=="LARGE_EXPENSE" for n in inbox(b))
archive=request("GET","/users/export",token=a)
assert any(n["type"]=="LARGE_EXPENSE" for n in archive["notifications"])
request("DELETE","/users/account",{"password":password},token=a)
# Wait for consumer-owned data to be deleted; outbox polling is eventual.
end=time.monotonic()+90
while time.monotonic()<end:
    result=subprocess.run(["docker","compose","-f","compose.microservices.yml","exec","-T","notifications","python","-c",
        "import sqlite3; c=sqlite3.connect('/data/notifications.sqlite3'); print(c.execute('SELECT count(*) FROM deleted_users').fetchone()[0]); print(c.execute('SELECT count(*) FROM notifications WHERE user_id=?', ("+str(int(welcome["userId"]))+",)).fetchone()[0])"],check=True,capture_output=True,text=True)
    if result.stdout.strip().splitlines()==["1","0"]: break
    time.sleep(2)
else: raise AssertionError("Consumer-owned data not deleted")
print("Passed: registration, analytics contract, cross-user isolation, mark-read, outage recovery, export, deletion")
