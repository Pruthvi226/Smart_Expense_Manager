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


import random, csv, gzip, psutil
from pathlib import Path

N = 100
SECONDS = 900
MIX = dict(page=25, detail=20, dashboard=15, analytics=10, create=15,
           update=8, delete=2, income=3, budget=2)
assert sum(MIX.values()) == 100
assert query("SELECT DATABASE()")[0][0] == "sem_bench" and not cache.dbsize()
assert query("SELECT COUNT(*) FROM expenses")[0][0] == 0
assert query("SELECT COUNT(*) FROM users")[0][0] == 0
cpu = next((l.split(':')[-1].strip() for l in Path('/proc/cpuinfo').read_text().splitlines()
            if l.startswith('model name')), 'unknown')
report('runner', cpu=cpu, cores=len(os.sched_getaffinity(0)), ram_MiB=psutil.virtual_memory().total//2**20,
       mysql=query("SELECT VERSION()")[0][0], redis=cache.info()['redis_version'],
       sha=os.environ['GITHUB_SHA'], day=str(today), image=os.getenv('ImageVersion'))

class Status(Exception):
    pass

def http_call(c, method, path, body=None, headers=None):
    h = {"Content-Type":"application/json", **(headers or {})}
    t = clock()
    c.request(method, "/api/v1/"+path, json.dumps(body) if body else None, h)
    r = c.getresponse()
    raw = r.read()
    ms = (clock()-t)*1000
    if r.status not in (200,201,204):
        raise Status(str(r.status))
    return json.loads(raw) if raw else None, ms, r.getheader("Set-Cookie","").split(';')[0]

def register(i):
    c = client(1,i)
    a,_,cookie = http_call(c,'POST','auth/register',dict(name='Synthetic Tester',
        email=f'bench{i}@example.com',password='Safe!Aa9'+secrets.token_hex(10)))
    c.close()
    assert cookie.startswith('sem_refresh=') and a['sessionId']
    return dict(uid=a['user']['id'],token=a['token'],sid=a['sessionId'],cookie=cookie)

with cf.ThreadPoolExecutor(4) as pool:
    users = list(pool.map(register,range(N)))
assert len({a['uid'] for a in users}) == N
# Mirror every expected row independently from the API and compare with MySQL at the end.
expected = [{} for _ in users]
with db.cursor() as cur:
    for i,a in enumerate(users):
        uid = a['uid']
        rows = expected[i]
        for j in range(1000):
            rows[i*1000+j+1] = (uid,f'Seed {i} {j}',j+1,'Food',today-dt.timedelta(days=j%365),0)
        cur.executemany('INSERT INTO expenses (id,user_id,title,amount,category,expense_date,version) VALUES (%s,%s,%s,%s,%s,%s,%s)',
                        [(eid,*v) for eid,v in rows.items()])
        cur.execute("INSERT INTO incomes (user_id,source,amount,income_date) VALUES (%s,'Salary',80000,%s)",(uid,today))
        cur.execute("INSERT INTO budgets (user_id,category,month,year,limit_amount) VALUES (%s,'Food',%s,%s,100000)",(uid,today.month,today.year))
query('ANALYZE TABLE expenses')
assert query('SELECT COUNT(*) FROM expenses')[0][0] == 100000
report('fixture',expenses=100000,users=N,incomes=N,budgets=N)

def operation(c,i,k,op,rng):
    a = users[i]
    uid = a['uid']
    rows = expected[i]
    method,body = 'GET',None
    headers = {'Authorization':'Bearer '+a['token']}
    if op=='refresh':
        data,ms,cookie = http_call(c,'POST','auth/refresh',headers={'Cookie':a['cookie'],'X-Session-Id':a['sid']})
        assert data['accessToken'] and cookie.startswith('sem_refresh=')
        a.update(token=data['accessToken'],cookie=cookie)
        return ms
    if op=='page':
        page=rng.choice([0,0,1,2,5,10,25])
        path=f'expenses?page={page}&size=20'
    elif op=='detail':
        eid=max(rows) if k<0 else rng.choice(list(rows))
        path=f'expenses/{eid}'
    elif op in ('create','update'):
        method='POST' if op=='create' else 'PUT'
        path='expenses'
        body=dict(title=f'{op} {i} {k}',amount=rng.randint(1,250),category=rng.choice(['Food','Rent','Travel']),
                  expenseDate=today.isoformat())
        headers['Idempotency-Key']=f'mix-{i}-{k}-{op}'
        if op=='update':
            eid=max(rows) if k<0 else rng.choice(list(rows))
            path+=f'/{eid}'
            body['version']=rows[eid][-1]
    elif op=='delete':
        eid=max(rows) if k<0 else rng.choice(list(rows))
        method,path='DELETE',f'expenses/{eid}'
    else:
        path=dict(dashboard='dashboard/summary',analytics='analytics?months=6',
                  income='incomes',budget='budgets')[op]
    data,ms,_=http_call(c,method,path,body,headers)
    if op=='detail':
        assert data['id']==eid and (data['userId'],data['title'],data['amount'],data['category'],
               dt.date.fromisoformat(data['expenseDate']),data['version'])==rows[eid]
    elif op=='page':
        assert data['pageNumber']==page and data['totalElements']==len(rows) and len(data['content'])==20
        assert all(x['userId']==uid and x['id'] in rows for x in data['content'])
    elif op in ('create','update'):
        if op=='create':
            eid=data['id']
            assert eid not in rows
        version=body.get('version',-1)+1
        assert data['userId']==uid and data['id']==eid and data['version']==version
        assert all(data[k]==v for k,v in body.items() if k!='version')
        rows[eid]=(uid,body['title'],body['amount'],body['category'],today,version)
    elif op=='delete':
        assert data is None
        del rows[eid]
    elif op=='dashboard':
        assert data['totalExpenses']>=0 and all(x['userId']==uid for x in data['recentTransactions'])
    elif op=='analytics':
        assert data['averageDailySpending']>=0
    elif op=='income':
        assert data['content'][0]['userId']==uid and data['content'][0]['amount']==80000
    elif op=='budget':
        assert len(data)==1 and data[0]['category']=='Food'
    return ms

def exercise(c,i,k,op,rng):
    t=clock()
    try:
        ms=operation(c,i,k,op,rng)
        return (t,i,op,'ok',ms)
    except Exception as e:
        c.close()
        return (t,i,op,str(e) if isinstance(e,Status) else type(e).__name__,(clock()-t)*1000)

# Exercise all endpoints before the timed run. Keep the original row count.
c=client(2,0)
for k,op in enumerate(['refresh','page','detail','dashboard','analytics','income','budget','create','update','delete']):
    sample=exercise(c,0,-10+k,op,random.Random(123+k))
    print('SMOKE',op,sample[3])
    assert sample[3]=='ok'
c.close()
assert query('SELECT COUNT(*) FROM expenses')[0][0]==100000

def aggregate(rows):
    ok=[x[4] for x in rows if x[3]=='ok']
    return dict(sent=len(rows),ok=len(ok),failures=dict(Counter(x[3] for x in rows if x[3]!='ok')),
                **(summary(ok) if ok else {}))

def phase(seconds,warm):
    start=clock()+1
    def worker(i):
        c=client(3,i)
        rng=random.Random(20000*int(warm)+i)
        log=[]
        for k in range(seconds):
            if k%100==0:
                deck=list(Counter(MIX).elements())
                rng.shuffle(deck)
            op=rng.choice(['page','detail','dashboard','analytics','income','budget']) if warm else deck[k%100]
            due=start+k+0.1+0.8*rng.random()
            time.sleep(max(0,due-clock()))
            if clock()>=start+k+1:
                continue  # no burst catch-up after a slow request
            if not warm and k==500+i:
                log.append(exercise(c,i,k,'refresh',rng))
            log.append(exercise(c,i,k,op,rng))
        c.close()
        return log
    java=psutil.Process(int(os.environ['JAVA_PID']))
    java.cpu_percent()
    psutil.cpu_percent()
    samples=[]
    with cf.ThreadPoolExecutor(N) as pool:
        tasks=[pool.submit(worker,i) for i in range(N)]
        for tick in range(10,seconds+1,10):
            time.sleep(max(0,start+tick-clock()))
            samples.append([psutil.cpu_percent(),java.cpu_percent(),java.memory_info().rss/2**20,
                            psutil.virtual_memory().available/2**20])
            if tick%60==0:
                print('PROGRESS', 'warmup' if warm else 'baseline',tick,'s', [round(x,1) for x in samples[-1]])
        lines=[r for task in tasks for r in task.result()]
    elapsed=clock()-start
    if warm:
        report('warmup',seconds=round(elapsed,3),**aggregate(lines))
        assert len(lines)>0 and sum(x[3]=='ok' for x in lines)>=0.95*len(lines)
        return
    with gzip.open('requests.csv.gz','wt') as out:
        w=csv.writer(out)
        w.writerow(['start_s','client','op','result','ms'])
        for t,i,op,result,ms in lines:
            w.writerow([round(t-start,6),i,op,result,round(ms,6)])
    requests=[x for x in lines if x[2]!='refresh']
    stats=aggregate(requests)
    report('overall',duration_s=round(elapsed,4),planned=seconds*N,missed=seconds*N-len(requests),
           req_s=round(len(requests)/elapsed,3),good_s=round(stats['ok']/elapsed,3),
           **stats,all_attempts_ms=summary([x[4] for x in requests]) if requests else {})
    for name in [*MIX,'refresh']:
        report(name,**aggregate([x for x in lines if x[2]==name]))
    for m in range(seconds//60):
        report(f'min{m+1}',**aggregate([x for x in requests if int((x[0]-start)//60)==m]))
    for name,values in zip(['host_cpu_pct','java_cpu_pct_one_core','java_rss_mib','host_available_mib'],zip(*samples)):
        report(name,mean=round(statistics.mean(values),2),peak=round(max(values),2),low=round(min(values),2))

phase(120,True)
phase(SECONDS,False)
actual={key:tuple(v) for key,*v in query('SELECT id,user_id,title,amount,category,expense_date,version FROM expenses')}
want={k:v for d in expected for k,v in d.items()}
mismatch=sum(actual[k]!=want[k] for k in actual.keys() & want.keys())
count=100000+results['create']['ok']-results['delete']['ok']
report('reconciliation',expected=count,stored=len(actual),missing=len(want.keys()-actual.keys()),
       unexpected=len(actual.keys()-want.keys()),different=mismatch)
assert actual==want and len(actual)==count
assert results['overall']['sent']==results['overall']['ok'] and results['refresh']['ok']==N
