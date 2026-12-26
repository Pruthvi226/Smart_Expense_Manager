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
    print("BENCH", os.environ["VARIANT"], name, json.dumps(values))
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
    return http.HTTPConnection(host, 18080, timeout=25, source_address=(f"127.{group}.{n//250}.{n%250+1}", 0))


import random, csv, gzip, psutil
from pathlib import Path

N = int(os.environ['VUS'])
assert N in (200,500,1000)
threading.stack_size(1024*1024)
SECONDS = 100
MIX = dict(page=25, detail=20, dashboard=15, analytics=10, create=15,
           update=8, delete=2, income=3, budget=2)
assert sum(MIX.values()) == 100
assert query("SELECT DATABASE()")[0][0] == "sem_bench" and not cache.dbsize()
assert query("SELECT COUNT(*) FROM expenses")[0][0] == 0
assert query("SELECT COUNT(*) FROM users")[0][0] == 0
cpu = next((l.split(':')[-1].strip() for l in Path('/proc/cpuinfo').read_text().splitlines()
            if l.startswith('model name')), 'unknown')
report('runner',variant=os.environ['VARIANT'], cpu=cpu, cores=len(os.sched_getaffinity(0)), ram_MiB=psutil.virtual_memory().total//2**20,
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
assert query('SELECT COUNT(*) FROM expenses')[0][0] == 1000*N
report('fixture',expenses=1000*N,users=N,incomes=N,budgets=N)

def endpoint_check():
    import hashlib
    reference=[]
    def selects():
        return int(query("SHOW GLOBAL STATUS LIKE 'Com_select'")[0][1])
    for route in ('analytics','single','multiple'):
        if route=='multiple':
            with db.cursor() as cursor:
                cursor.executemany('INSERT INTO budgets (user_id,category,month,year,limit_amount) VALUES (%s,%s,%s,%s,100000)',
                    [(a['uid'],f'Other{j}',today.month,today.year) for a in users for j in range(9)])
        path='analytics?months=6' if route=='analytics' else f'budgets?month={today.month}&year={today.year}'
        times=[]
        for k in range(200):
            if k==100:
                before=selects()
            i=k%100
            a=users[i]
            c=client(7,i)
            hdr={'Authorization':'Bearer '+a['token']}
            if route=='analytics':
                cache.delete(f"analytics::{a['uid']}-6")
            data,ms,_=http_call(c,'GET',path,headers=hdr)
            if route=='analytics':
                assert cache.exists(f"analytics::{a['uid']}-6")
                assert data['expenseHeatmap'][today.isoformat()]==3
            else:
                assert len(data)==(10 if route=='multiple' else 1)
                prices={x['category']:x['spentAmount'] for x in data}
                assert prices['Food']==sum(v[2] for v in expected[i].values() if v[4]>=today.replace(day=1))
                assert all(v==0 for cat,v in prices.items() if cat!='Food')
                data=sorted([{k:v for k,v in x.items() if k!='id'} for x in data],key=lambda x:x['category'])
            if k>=100:
                times.append(ms)
                reference.append(data)
            c.close()
        report(route,selects=(selects()-before)/100,**summary(times))
    report('probe',digest=hashlib.sha256(json.dumps(reference,sort_keys=True).encode()).hexdigest())

if os.environ.get('MODE')=='endpoints':
    endpoint_check()
    raise SystemExit(0)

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
assert query('SELECT COUNT(*) FROM expenses')[0][0]==1000*N

def aggregate(rows):
    ok=[x[4] for x in rows if x[3]=='ok']
    return dict(sent=len(rows),ok=len(ok),failures=dict(Counter(x[3] for x in rows if x[3]!='ok')),
                **(summary(ok) if ok else {}))

import re
from collections import defaultdict

def metrics():
    c=client(4,0)
    try:
        c.request('GET','/actuator/prometheus')
        res=c.getresponse()
        data=res.read().decode()
        assert res.status==200
        metrics=Counter()
        for l in data.splitlines():
            if l.startswith(('hikaricp_connections','jvm_gc_pause_seconds','tomcat_threads_busy')):
                name=l.split('{')[0].split()[0]
                metrics[name]+=float(l.split()[-1])
        return metrics
    except Exception as exc:
        print('metrics error',type(exc).__name__)
        return Counter()
    finally:
        c.close()

def sql_stats():
    return {name:int(val) for name,val in query("SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time','Innodb_deadlocks','Threads_running','Questions','Created_tmp_disk_tables')")}

def digests():
    return {d:(sql,float(t)/1e9,n,rows) for d,sql,t,n,rows in query("""
        SELECT DIGEST,DIGEST_TEXT,SUM_TIMER_WAIT,COUNT_STAR,SUM_ROWS_EXAMINED
        FROM performance_schema.events_statements_summary_by_digest
        WHERE SCHEMA_NAME='sem_bench' AND DIGEST_TEXT IS NOT NULL""")}

def plans():
    u=users[0]['uid']
    # Representative SELECT shapes. No mutation is explained or run.
    for name,sql,args in [
        ('page','SELECT * FROM expenses WHERE user_id=%s ORDER BY expense_date DESC LIMIT 20 OFFSET 500',(u,)),
        ('count','SELECT COUNT(*) FROM expenses WHERE user_id=%s',(u,)),
        ('detail','SELECT * FROM expenses WHERE id=%s',(next(iter(expected[0])),)),
        ('daily','SELECT SUM(amount) FROM expenses WHERE user_id=%s AND expense_date BETWEEN %s AND %s',(u,today,today)),
        ('summary','SELECT SUM(amount) FROM expenses WHERE user_id=%s AND expense_date BETWEEN %s AND %s',(u,today-dt.timedelta(days=29),today)),
        ('analytics','SELECT * FROM expenses WHERE user_id=%s AND expense_date BETWEEN %s AND %s',(u,today-dt.timedelta(days=182),today)),
        ('recent','SELECT * FROM expenses WHERE user_id=%s ORDER BY expense_date DESC,created_at DESC LIMIT 5',(u,)),
        ('category','SELECT SUM(amount) FROM expenses WHERE user_id=%s AND category=%s AND expense_date BETWEEN %s AND %s',(u,'Food',today.replace(day=1),today))]:
        report('plan_'+name,tree=query('EXPLAIN ANALYZE '+sql,args)[0][0])

def jfr(action,*args):
    subprocess.run(['jcmd',os.environ['JAVA_PID'],'JFR.'+action,'name=stress',*args],check=True,timeout=30)

def profile():
    jfr('stop','filename=/tmp/stress.jfr')
    raw=subprocess.check_output(['jfr','print','--json','--stack-depth','12','--events',
                                 'jdk.ExecutionSample,jdk.GarbageCollection','/tmp/stress.jfr'])
    leaves=Counter()
    groups=Counter()
    gc=[]
    for event in json.loads(raw)['recording']['events']:
        v=event['values']
        if event['type']=='jdk.GarbageCollection':
            gc.append(v.get('sumOfPauses'))
            continue
        frames=(v.get('stackTrace') or {}).get('frames',[])
        if frames:
            m=frames[0]['method']
            name=m['type']['name'].replace('/','.')
            leaves[name+'.'+m['name']]+=1
            groups['.'.join(name.split('.')[:3])]+=1
    report('jfr',samples=sum(leaves.values()),collections=len(gc),methods=leaves.most_common(12),
           packages=groups.most_common(12))

def phase(seconds,warm):
    samples=defaultdict(list)
    if not warm:
        jfr('start','settings=profile','maxsize=128m','dumponexit=false')
        before=digests()
        first=metrics()
        sql0=sql_stats()
        redis0=cache.info('stats')
    procs={key:psutil.Process(int(os.environ[key+'_PID'])) for key in ['JAVA','MYSQL','REDIS']}
    procs['CLIENT']=psutil.Process()
    for p in procs.values():
        p.cpu_percent()
    psutil.cpu_percent()
    start=clock()+2
    def worker(i):
        c=client(3,i)
        rng=random.Random(20000*int(warm)+i)
        log=[]
        missed=Counter()
        for k in range(seconds):
            if k%100==0:
                deck=list(Counter(MIX).elements())
                rng.shuffle(deck)
            op=rng.choice(['page','detail','dashboard','analytics','income','budget']) if warm else deck[k%100]
            due=start+k+0.1+0.8*rng.random()
            time.sleep(max(0,due-clock()))
            if clock()>=start+k+1:
                missed[op]+=1
                continue
            row=exercise(c,i,k,op,rng)
            log.append((*row,1000*(row[0]-due)))
        c.close()
        return log,missed,clock()
    with cf.ThreadPoolExecutor(N) as pool:
        tasks=[pool.submit(worker,i) for i in range(N)]
        for tick in range(2,seconds+1,2):
            time.sleep(max(0,start+tick-clock()))
            if not warm:
                samples['host_cpu'].append(psutil.cpu_percent())
                for key,p in procs.items():
                    samples[key+'_cpu'].append(p.cpu_percent())
                    samples[key+'_rss'].append(p.memory_info().rss/2**20)
                if tick<seconds:
                    met=metrics()
                    for key in ('hikaricp_connections_active','hikaricp_connections_pending','tomcat_threads_busy_threads'):
                        if key in met:
                            samples[key].append(met[key])
            if tick%20==0:
                print('progress',N,warm,tick)
        runs=[task.result() for task in tasks]
    elapsed=max(seconds,max(x[2] for x in runs)-start)
    if not warm:
        last=metrics()
        sql1=sql_stats()
        redis1=cache.info('stats')
        after=digests()
    lines=[r for log,_,_ in runs for r in log]
    missed=sum((x[1] for x in runs),Counter())
    assert len(lines)+sum(missed.values())==N*seconds
    stats=aggregate(lines)
    if warm:
        report('warmup',seconds=elapsed,missed=dict(missed),**stats)
        return
    with gzip.open('requests.csv.gz','wt') as out:
        w=csv.writer(out)
        w.writerow(['start_s','client','op','result','ms','lag_ms'])
        for t,i,op,result,ms,lag in lines:
            w.writerow([round(t-start,6),i,op,result,round(ms,6),round(lag,6)])
    report('overall',duration_s=round(elapsed,4),users=N,planned=seconds*N,missed=sum(missed.values()),
           missed_by_op=dict(missed),req_s=round(len(lines)/elapsed,3),good_s=round(stats['ok']/elapsed,3),
           **stats,all_ms=summary([x[4] for x in lines]),lag_ms=summary([x[5] for x in lines]),
           incl_lag_ms=summary([x[4]+x[5] for x in lines]))
    for name in MIX:
        report(name,**aggregate([x for x in lines if x[2]==name]))
    for m in range(seconds//20):
        report(f'window{m+1}',**aggregate([x for x in lines if int((x[0]-start)//20)==m]))
    for name,values in samples.items():
        report(name,mean=round(statistics.mean(values),3),peak=round(max(values),3),low=round(min(values),3))
    report('counters',delta={k:round(last[k]-first[k],5) for k in first if k.endswith(('_count','_sum','_total'))},
           mysql={k:sql1[k]-v for k,v in sql0.items() if k!='Threads_running'},
           redis={k:redis1[k]-redis0[k] for k in ('keyspace_hits','keyspace_misses','evicted_keys')})
    costs=[]
    for key,(sql,ms,n,rows) in after.items():
        _,t0,n0,r0=before.get(key,('',0,0,0))
        if n>n0:
            costs.append((ms-t0,n-n0,rows-r0,sql))
    report('sql',sum_ms=round(sum(x[0] for x in costs),2),statements=sum(x[1] for x in costs))
    for j,(ms,n,rows,sql) in enumerate(sorted(costs,reverse=True)[:12]):
        # Only normalized Performance Schema digests, never literal values.
        report(f'sql{j}',ms=round(ms,2),calls=n,rows=rows,shape=sql[:950])
    try:
        profile()
    except Exception as exc:
        report('profiling_error',error=type(exc).__name__)
    plans()

def dashboard_check():
    import hashlib
    from decimal import Decimal
    def count_selects():
        return int(query("SHOW GLOBAL STATUS LIKE 'Com_select'")[0][1])
    reference=[]
    for start in (0,40):
        cache_hits=[]
        misses=[]
        before=count_selects()
        for i in range(start,start+40):
            a=users[i]
            c=client(6,i)
            headers={'Authorization':'Bearer '+a['token']}
            cache.delete("dashboard::"+str(a['uid']))
            data,ms,_=http_call(c,'GET','dashboard/summary',headers=headers)
            warm,hit,_=http_call(c,'GET','dashboard/summary',headers=headers)
            assert data==warm and cache.exists("dashboard::"+str(a['uid']))
            assert data['totalIncome']==80000
            assert data['totalExpenses']==sum(v[2] for v in expected[i].values() if v[4]>=today.replace(day=1))
            assert len(data['monthlyTrend'])==6 and len(data['weeklyTrend'])==7
            assert all(x['userId']==a['uid'] for x in data.pop('recentTransactions'))
            reference.append(data)
            misses.append(ms)
            cache_hits.append(hit)
            c.close()
        after=count_selects()
    report('probe',miss=summary(misses),hit=summary(cache_hits),selects_per_pair=(after-before)/40,
           digest=hashlib.sha256(json.dumps(reference,sort_keys=True).encode()).hexdigest())
dashboard_check()
cache.delete(*["dashboard::"+str(a["uid"]) for a in users])

phase(60,True)
phase(SECONDS,False)
# Stream the final comparison to avoid materializing another million records.
count=N*1000+results['create']['ok']-results['delete']['ok']
indices={a['uid']:i for i,a in enumerate(users)}
extra=different=stored=0
with db.cursor(pymysql.cursors.SSCursor) as cur:
    cur.execute('SELECT id,user_id,title,amount,category,expense_date,version FROM expenses')
    for eid,uid,*values in cur:
        stored+=1
        want=expected[indices[uid]].pop(eid,None)
        if want is None:
            extra+=1
        elif want!=(uid,*values):
            different+=1
missing=sum(map(len,expected))
report('reconciliation',expected=count,stored=stored,missing=missing,unexpected=extra,different=different)
assert stored==count and missing==extra==different==0
