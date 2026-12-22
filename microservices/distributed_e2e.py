"""Integration gates for the fresh, disposable distributed Compose profile."""
from concurrent.futures import ThreadPoolExecutor
import json, subprocess, time, uuid, urllib.request, urllib.error
from datetime import date

BASE="http://127.0.0.1:3200"
def api(method,path,body=None,token=None,expected=200,key=None):
    headers={"Content-Type":"application/json","Idempotency-Key":key or str(uuid.uuid4())}
    if token: headers["Authorization"]="Bearer "+token
    req=urllib.request.Request(BASE+path,data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    try:
        with urllib.request.urlopen(req,timeout=25) as r: status,raw=r.status,r.read()
    except urllib.error.HTTPError as e: status,raw=e.code,e.read()
    allowed=expected if isinstance(expected,tuple) else (expected,)
    assert status in allowed, f"{method} {path}: status {status}; expected {allowed}"
    return status,json.loads(raw) if raw else None

def register():
    password="Test!Aa9"+uuid.uuid4().hex
    details={"name":"Staging User","email":"stage-"+uuid.uuid4().hex+"@example.com","password":password}
    _,res=api("POST","/api/v1/auth/register",details,expected=(200,201))
    data=res.get("data",res);token=data.get("token") or data.get("accessToken")
    assert token
    _,profile=api("GET","/api/v1/users/profile",token=token)
    return token,password,profile["data"]["id"],details["email"]

def compose(*args,capture=False):
    return subprocess.run(["docker","compose","-f","compose.distributed.yml",*args],check=True,text=True,capture_output=capture)

def sql(service,query):
    return compose("exec","-T",service,"sh","-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -B -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',"_",query,capture=True).stdout.strip()

def inbox(token):
    return api("GET","/api/v1/notifications",token=token)[1]["content"]

def wait(predicate,seconds=120):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        try:
            if predicate(): return
        except (AssertionError, subprocess.CalledProcessError, urllib.error.URLError): pass
        time.sleep(3)
    raise AssertionError("Eventual-consistency test timed out")

def expense(token,amount):
    return api("POST","/api/v1/expenses",{"title":"Synthetic ledger expense","amount":amount,"category":"Food & Dining",
        "expenseDate":date.today().isoformat(),"description":"CI synthetic"},token=token,expected=(200,201))

a,password,aid,email=register()
b,_,bid,_=register()
wait(lambda:any(n["type"]=="WELCOME" for n in inbox(a)))
welcome=next(n for n in inbox(a) if n["type"]=="WELCOME")
assert api("PATCH",f"/api/v1/notifications/{welcome['id']}/read",token=b,expected=404)[0]==404
api("PATCH",f"/api/v1/notifications/{welcome['id']}/read",token=a,expected=204)
api("GET","/api/v1/expenses",expected=401)
api("POST","/api/internal/v1/ledger/deletion",{"userId":aid},a,expected=404)

# Consumer outage must not roll back a financial transaction.
compose("stop","notifications")
try:
    expense(a,5500)
    stats=api("GET","/api/v1/analytics?months=1",token=a)[1]
    assert float(stats["highestSpendingDay"]["amount"])==5500
    assert float(api("GET","/api/v1/analytics?months=1",token=b)[1]["highestSpendingDay"]["amount"])==0
finally:
    compose("start","notifications")
wait(lambda:len([n for n in inbox(a) if n["type"]=="LARGE_EXPENSE"])==1)
assert not any(n["type"]=="LARGE_EXPENSE" for n in inbox(b))

# Same idempotency key posted concurrently: one expense row, identical response.
replay_key=str(uuid.uuid4())
replay_body={"title":"Atomic replay test","amount":10,"category":"Transport","expenseDate":date.today().isoformat()}
def replay(_):
    return api("POST","/api/v1/expenses",replay_body,a,expected=(200,201),key=replay_key)[1]
with ThreadPoolExecutor(max_workers=2) as pool:
    r1,r2=list(pool.map(replay,range(2)))
assert r1["id"]==r2["id"]
api("POST","/api/v1/expenses",{**replay_body,"amount":11},a,expected=409,key=replay_key)
api("DELETE",f"/api/v1/expenses/{r1['id']}",token=a,expected=204)

# DB ownership: no finance rows in identity; no actual credentials in ledger.
assert sql("identity-db",f"SELECT COUNT(*) FROM expenses WHERE user_id={aid}")=="0"
assert sql("ledger-db",f"SELECT COUNT(*) FROM expenses WHERE user_id={aid}")=="1"
assert sql("ledger-db",f"SELECT email,password FROM users WHERE id={aid}")==f"actor-{aid}@ledger.invalid\t!"
assert sql("identity-db",f"SELECT COUNT(*) FROM users WHERE id={aid}")=="1"

# Concurrency: balance 100, two distinct 80-unit transfer requests; only one debit succeeds.
for name,balance in (("Source",100),("Target",0)):
    api("POST","/api/v1/planning/accounts",{"name":name,"type":"BANK","openingBalance":balance,"institution":"Synthetic"},a,expected=201)
accounts=api("GET","/api/v1/planning/accounts",token=a)[1]
ids={x["name"]:x["id"] for x in accounts}
def transfer(key,amount=80):
    body={"fromAccountId":ids["Source"],"toAccountId":ids["Target"],"amount":amount,
          "transferDate":date.today().isoformat(),"idempotencyKey":key,"note":"CI"}
    return api("POST","/api/v1/planning/transfers",body,a,expected=(201,400,409))[0]
keys=[str(uuid.uuid4()),str(uuid.uuid4())]
with ThreadPoolExecutor(max_workers=2) as pool:
    statuses=list(pool.map(transfer,keys))
assert sorted(statuses)==[201,400],statuses
winner=keys[statuses.index(201)]
assert transfer(winner)==201
assert transfer(winner,79) in (400,409)
accounts=api("GET","/api/v1/planning/accounts",token=a)[1]
balances={x["name"]:float(x["current_balance"]) for x in accounts}
assert balances=={"Source":20.0,"Target":80.0},balances
assert len(api("GET","/api/v1/planning/transfers",token=a)[1])==1

# Existing grounded Copilot route still operates on ledger-owned data.
answer=api("POST","/api/v1/ai/query",{"query":"How much did I spend this month?"},a)[1]
assert "5500" in answer["answer"],answer["answer"]
# Use the installed interpreter with a mocked Google transport. The actual authenticated
# API then calculates the preview for two different accounts on the running Java ledger.
probe = """
import asyncio, httpx, json
from gemini_copilot import Gemini
def provider(req):
    plan = dict(intent="spending", scope="category", subject="food", period="current")
    return httpx.Response(200, json={"candidates":[{"finishReason":"STOP",
        "content":{"parts":[{"text":json.dumps(plan)}]}}]})
print(asyncio.run(Gemini(httpx.MockTransport(provider)).interpret("What went toward food this month?")))
"""
preview = compose("exec", "-T", "-e", "GEMINI_API_KEY=synthetic-key", "gateway",
                  "python", "-c", probe, capture=True).stdout.strip()
assert preview == "How much did I spend on food this month?"
for owner, expected in ((a,5500), (b,0)):
    result = api("POST", "/api/v1/ai/query", {"query": preview, "useGemini": False}, owner)[1]
    assert result["mode"] == "RULE_BASED" and result["totalSpent"] == expected
    assert len(result["matchingExpenses"]) == (1 if expected else 0)
assert "No matching purchases" in api("POST", "/api/v1/ai/query", {"query":"How much did I spend at Zomato?"}, a)[1]["answer"]
print("PASS: simulated Gemini interpretation, authenticated ledger totals and cross-user isolation")
archive=api("GET","/api/v1/users/export",token=a)[1]
assert len(archive["expenses"])==1 and len(archive["accounts"])==2
assert any(n["type"]=="LARGE_EXPENSE" for n in archive["notifications"])

# Delete while ledger is unavailable. Identity deletion and event commit remain atomic;
# the worker replays after ledger recovery. No new requests can authenticate meanwhile.
compose("stop","ledger")
try:
    api("DELETE","/api/v1/users/account",{"password":password},a)
    api("GET","/api/v1/expenses",token=a,expected=401)
finally:
    compose("start","ledger")
wait(lambda:sql("ledger-db",f"SELECT COUNT(*) FROM expenses WHERE user_id={aid}")=="0")
wait(lambda:sql("ledger-db",f"SELECT COUNT(*) FROM distributed_ledger_actors WHERE user_id={aid} AND deleted=TRUE")=="1")
def notices_deleted():
    result=compose("exec","-T","notifications","python","-c",
        f"import sqlite3; c=sqlite3.connect('/data/notifications.sqlite3'); print(c.execute('SELECT count(*) FROM deleted_users WHERE user_id=?',({aid},)).fetchone()[0]); print(c.execute('SELECT count(*) FROM notifications WHERE user_id=?',({aid},)).fetchone()[0])",capture=True)
    return result.stdout.split()==["1","0"]
wait(notices_deleted)
assert api("GET","/api/v1/expenses",token=b)[1]["totalElements"]==0
print("PASS: separate database ownership, JWT identity boundary, ledger concurrency and replay, analytics, Copilot, notification outage, combined export and distributed deletion")

# The distributed test deployment has no Google credential. Do not send live prompts from CI.
capabilities = api("GET", "/api/v1/ai/capabilities", token=b)[1]
assert isinstance(capabilities.get("gemini"), bool)
if not capabilities["gemini"]:
    fallback = api("POST", "/api/v1/ai/query", {"query": "Explain statistics", "useGemini": True}, b)[1]
    assert fallback["mode"] == "LOCAL_FALLBACK" and "0.00" in fallback["answer"]
print("PASS: Copilot capabilities and local-only operation without a provider key")
