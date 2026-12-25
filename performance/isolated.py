"""GitHub hosted runner only. No supplied endpoints, existing accounts or production data."""
import concurrent.futures as cf
import datetime as dt
import http.client as http
import json, math, os, secrets, statistics, subprocess, threading, time, uuid
from collections import Counter
import pymysql
import redis

if (os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted"
        or os.getenv("SPRING_PROFILES_ACTIVE") != "benchmark" or not __debug__):
    raise SystemExit("Use the isolated GitHub workflow")
host = "127.0.0.1"
clock = time.perf_counter
results = {}
errors = []
today = dt.date.today()


def report(name, **values):
    print("BENCH", name, json.dumps(values))
    results[name] = values
    with open("results.json", "w") as f:
        json.dump(results, f, indent=2)


def summary(times):
    return {key: round(sorted(times)[math.ceil(len(times)*pct)-1], 3)
            for key, pct in (("p50_ms", .5), ("p95_ms", .95), ("p99_ms", .99))}


def connection():
    return pymysql.connect(host=host, port=13306, user="root", database="sem_bench",
                           password=os.environ["SPRING_DATASOURCE_PASSWORD"], autocommit=True)


db = connection()
cache = redis.Redis(host=host, port=16379, socket_timeout=3)


def query(sql, args=None):
    with db.cursor() as cur:
        cur.execute(sql, args)
        return cur.fetchall()


def client(group, n):
    # One real loopback connection per virtual client. No proxy headers.
    return http.HTTPConnection(host, 18080, timeout=25, source_address=(f"127.0.{group}.{n+1}", 0))


def call(c, path, token=None, body=None, key=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if key:
        headers["Idempotency-Key"] = key
    t = clock()
    c.request("POST" if body else "GET", "/api/v1/"+path, json.dumps(body) if body else None, headers)
    r = c.getresponse()
    raw = r.read()
    elapsed = 1000*(clock()-t)
    if r.status not in (200, 201):
        raise ValueError("HTTP " + str(r.status))
    return json.loads(raw), elapsed


def register(i):
    c = client(1, i)
    auth, _ = call(c, "auth/register", body={"name":"Synthetic Tester", "email":f"bench{i}@example.com",
                                            "password":"Safe!Aa9"+secrets.token_hex(10)})
    c.close()
    return auth["user"]["id"], auth["token"]


assert query("SELECT count(*) FROM expenses")[0][0] == 0 and cache.dbsize() == 0
with cf.ThreadPoolExecutor(4) as pool:
    users = list(pool.map(register, range(100)))
assert len(set(u for u, _ in users)) == 100
# Deterministic IDs, dates and amounts. Direct fixtures are excluded from HTTP timing.
with db.cursor() as cur:
    for i,(uid, _) in enumerate(users):
        cur.executemany("INSERT INTO expenses (id,user_id,title,amount,category,expense_date) VALUES (%s,%s,%s,%s,%s,%s)",
                        [(1000*i+j+1, uid, f"Seed {i} {j}", j+1, "Food", today-dt.timedelta(days=j%365))
                         for j in range(1000)])
assert query("SELECT count(*) FROM expenses")[0][0] == 100000
query("ANALYZE TABLE expenses")
report("seed", users=len(users), expenses=100000, mysql=query("SELECT VERSION()")[0][0],
       redis=cache.info()["redis_version"], commit=os.environ["GITHUB_SHA"])


def reads():
    barrier = threading.Barrier(100, timeout=40)
    def task(i):
        c = client(2, i)
        uid, token = users[i]
        times, failures = [], Counter()
        barrier.wait()
        start = clock()
        for k in range(100):
            j = (i*31+k*73)%1000
            eid = 1000*i+j+1
            try:
                row, elapsed = call(c, f"expenses/{eid}", token)
                assert row["id"] == eid and row["title"] == f"Seed {i} {j}" and row["amount"] == j+1
                times.append(elapsed)
            except Exception as ex:
                failures[str(ex) if isinstance(ex, ValueError) and str(ex).startswith("HTTP ") else type(ex).__name__] += 1
                c.close()
        c.close()
        return start, clock(), times, failures
    for i in range(10):
        c = client(3,i)
        for _ in range(20):
            call(c, f"expenses/{1000*i+1}", users[i][1])
        c.close()
    with cf.ThreadPoolExecutor(100) as pool:
        runs = list(pool.map(task, range(100)))
    sec = max(x[1] for x in runs)-min(x[0] for x in runs)
    times = [t for x in runs for t in x[2]]
    report("reads", clients=100, valid=len(times), failures=dict(sum((x[3] for x in runs),Counter())),
           seconds=round(sec,3), valid_per_sec=round(len(times)/sec,2), **(summary(times) if times else {}))
    assert len(times)==10000


def indexes():
    # Compare identical aggregate and data without dropping any index.
    args = (users[0][0], today-dt.timedelta(days=29), today)
    base = "SELECT SUM(amount) FROM expenses {} WHERE user_id=%s AND expense_date BETWEEN %s AND %s"
    sql = [base.format(h) for h in ("IGNORE INDEX (idx_expenses_user_date)", "")]
    plans = [query("EXPLAIN "+s,args)[0][6] for s in sql]
    times = [[],[]]
    for k in range(110):
        pair=[]
        for i in [k%2,1-k%2]:
            t=clock()
            pair.append(query(sql[i],args))
            if k>=10:
                times[i].append((clock()-t)*1000)
        assert pair[0]==pair[1] and pair[0][0][0]
    report("index", plans=plans, pairs=100, without_composite=summary(times[0]), normal=summary(times[1]))


def dashboard():
    miss, hit = [], []
    for k in range(110):
        i=k%100
        uid,token=users[i]
        c=client(4+k//100,i)
        key=f"dashboard::{uid}"
        call(c, f"expenses/{i*1000+1}",token)
        cache.delete(key)
        a,t1=call(c,"dashboard/summary",token)
        assert cache.exists(key)
        before=cache.info("stats")["keyspace_hits"]
        b,t2=call(c,"dashboard/summary",token)
        assert cache.info("stats")["keyspace_hits"]>before
        assert a==b and a["totalExpenses"]>0
        if k>=10:
            miss.append(t1)
            hit.append(t2)
        c.close()
    report("dashboard",pairs=len(hit),forced_miss=summary(miss),warm_hit=summary(hit))


def duplicates():
    # 100 distinct writes. Each has ten additional concurrent submissions.
    gate=threading.Barrier(11,timeout=25)
    def send(j):
        c=client(6,j)
        ids=[]
        for i,(uid,token) in enumerate(users):
            gate.wait()
            try:
                row,_=call(c,"expenses",token,{"title":f"Replay {i}","amount":125.50,"category":"Food",
                                               "expenseDate":today.isoformat()},keys[i])
                ids.append(row["id"] if row["title"]==f"Replay {i}" else None)
            except Exception:
                ids.append(None)
                c.close()
        c.close()
        return ids
    keys=[str(uuid.uuid4()) for _ in users]
    with cf.ThreadPoolExecutor(11) as pool:
        values=list(pool.map(send, range(11)))
    rows=query("SELECT user_id,id FROM expenses WHERE title LIKE 'Replay %'")
    expected=dict(rows)
    matches=sum(expected.get(uid)==v[i] and v[i] is not None for v in values for i,(uid,_) in enumerate(users))
    report("replay",submissions=1100,additional=1000,clients=11,rows=len(rows),owners=len(expected),correct=matches)
    assert matches==1100 and len(rows)==len(expected)==100


def recover():
    c=client(7,0)
    _,token=users[0]
    assert call(c,"expenses/1",token)[0]["id"]==1
    db.close()
    try:
        subprocess.run(["docker","stop","-t","20","sem-bench-mysql"],check=True)
        try:
            call(c,"expenses/1",token)
            raise AssertionError("Unexpected success with DB offline")
        except (ValueError,OSError,http.HTTPException) as ex:
            outage=str(ex)[:20]
    finally:
        t=clock()
        subprocess.run(["docker","start","sem-bench-mysql"],check=True)
    for k in range(40):
        try:
            c.close()
            row,_=call(c,"expenses/1",token)
            assert row["title"]=="Seed 0 0"
            report("recovery",offline=outage,seconds_from_start=round(clock()-t,2),attempts=k+1)
            return
        except (ValueError,OSError,http.HTTPException):
            time.sleep(1)
    raise AssertionError("No recovery")


for stage in (reads,indexes,dashboard,duplicates,recover):
    try:
        stage()
    except Exception:
        import traceback
        traceback.print_exc()
        errors.append(stage.__name__)
report("finished",failed_stages=errors)
assert not errors
