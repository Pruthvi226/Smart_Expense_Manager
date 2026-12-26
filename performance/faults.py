"""Loopback only. Run exclusively against fresh, workflow-owned services."""
import concurrent.futures as cf
from collections import Counter
from datetime import date,timedelta
import http.client, json, os, secrets, subprocess, threading, time
import pymysql, redis

assert __debug__ and os.getenv("RUNNER_ENVIRONMENT")=="github-hosted"
assert os.environ["SPRING_PROFILES_ACTIVE"]=="benchmark"
host="127.0.0.1"
def connect():
    return pymysql.connect(host=host,port=13306,database="sem_bench",user="root",
                           password=os.environ["SPRING_DATASOURCE_PASSWORD"],autocommit=True)
db=connect()
cache=redis.Redis(host=host,port=16379,socket_timeout=3)
def sql(query,args=None):
    with db.cursor() as c:
        c.execute(query,args)
        return c.fetchall()
assert sql("SELECT DATABASE(),COUNT(*) FROM users")[0]==("sem_bench",0)
assert cache.dbsize()==0
results={}
def report(name,**data):
    results[name]=data
    print('CHECK',name,json.dumps(data))
    with open('results.json','w') as f:
        json.dump(results,f,indent=2)

def call(method,path,token=None,body=None,key=None,ip='127.1.1.1',allow=(200,201,204)):
    conn=http.client.HTTPConnection(host,18080,timeout=20,source_address=(ip,0))
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    if key: headers['Idempotency-Key']=key
    try:
        conn.request(method,'/api/v1/'+path,json.dumps(body) if body else None,headers)
        response=conn.getresponse()
        payload=response.read()
        assert response.status in allow,(method,path,response.status,allow)
        return response.status,json.loads(payload) if payload else None
    finally:
        conn.close()

def register(n):
    a=call('POST','auth/register',body=dict(name='Test User',email=f'qa{n}@example.com',
           password='Aa3!'+secrets.token_hex(16)))[1]
    return a['user']['id'],a['token']
uid,t=register(1)
other,t2=register(2)
today=date.today()
def account(token,name,funds):
    call('POST','planning/accounts',token,dict(name=name,type='BANK',openingBalance=funds),name)
    return sql("SELECT id FROM accounts WHERE name=%s",(name,))[0][0]
src=account(t,'Source',1000)
dst=account(t,'Destination',0)
foreign=account(t2,'Foreign',200)
def balances():
    return [int(x[0]) for x in sql('SELECT current_balance FROM accounts ORDER BY id')]
transfer=dict(fromAccountId=src,toAccountId=dst,amount=100)
rule=dict(name='Rent',type='EXPENSE',amount=25,category='Housing',frequency='MONTHLY',
          nextRunDate=str(today+timedelta(days=2)),accountId=foreign)
call('POST','planning/recurring',t,rule,'rent',allow=(404,))
call('POST','planning/transfers',t,dict(transfer,toAccountId=foreign),'bad',allow=(404,))
assert balances()==[1000,0,200] and not sql('SELECT id FROM recurring_transactions')
rule['accountId']=src
call('POST','planning/recurring',t,rule,'rent')
call('POST','planning/recurring',t,rule,'rent')
assert len(sql('SELECT id FROM recurring_transactions'))==1
report('ownership',foreign_transfer=404,foreign_recurring=404,valid_recurring_rows=1)
def parallel(n,fn):
    gate=threading.Barrier(n,timeout=25)
    def run(i):
        gate.wait()
        return fn(i)
    with cf.ThreadPoolExecutor(n) as pool:
        return list(pool.map(run,range(n)))
def send(i):
    return call('POST','planning/transfers',t,transfer,'debit-'+str(i),f'127.2.1.{i+1}',(201,400))[0]
statuses=Counter(parallel(20,send))
report('competing_debits',statuses=statuses,balances=balances())
assert statuses=={201:10,400:10} and balances()==[0,1000,200]
reverse=dict(fromAccountId=dst,toAccountId=src,amount=50)
statuses=Counter(parallel(12,lambda i:call('POST','planning/transfers',t,reverse,'same',f'127.2.2.{i+1}')[0]))
call('POST','planning/transfers',t,dict(reverse,amount=60),'same',allow=(409,))
assert balances()==[50,950,200] and sql('SELECT COUNT(*) FROM account_transfers')[0][0]==11
report('replayed_transfer',statuses=statuses,balances=balances(),changed_body=409)
# A database fault after debit and credit must roll back both and the HTTP reservation.
sql("CREATE TRIGGER fail_history BEFORE INSERT ON account_transfers FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic history failure'")
try:
    status=call('POST','planning/transfers',t,reverse,'rollback',allow=(500,503))[0]
    assert balances()==[50,950,200] and not sql("SELECT id FROM idempotency_keys WHERE idempotency_key='rollback'")
finally:
    sql('DROP TRIGGER fail_history')
call('POST','planning/transfers',t,reverse,'rollback')
assert balances()==[100,900,200]
report('rollback',injected_http=status,successful_retry=True,balances=balances())
goal=dict(name='Savings',goalType='SAVINGS',targetAmount=500)
call('POST','planning/goals',t,goal,'goal')
gid=sql('SELECT id FROM financial_goals')[0][0]
path=f'planning/goals/{gid}/contributions'
parallel(8,lambda i:call('POST',path,t,dict(amount=20),'fund',f'127.2.3.{i+1}'))
assert sql('SELECT saved_amount FROM financial_goals')[0][0]==20 and len(sql('SELECT id FROM goal_contributions'))==1
report('goal',submissions=8,contributions=1)

def expense(label,amount):
    return dict(title=label,category='Food',expenseDate=str(today),amount=amount)
def verify(total,count,token=t):
    dashboard=call('GET','dashboard/summary',token)[1]
    assert dashboard['totalExpenses']==total,('dashboard',total,dashboard['totalExpenses'])
    for months in (1,6):
        data=call('GET',f'analytics?months={months}',token)[1]
        assert data['expenseHeatmap'].get(str(today),0)==count
        if count: assert data['highestSpendingDay']['amount']==total
first=call('POST','expenses',t,expense('Tea',10),'tea')[1]
verify(10,1)
hits=cache.info()['keyspace_hits']
verify(10,1)
assert cache.info()['keyspace_hits']>=hits+3
call('PUT',f"expenses/{first['id']}",t,dict(expense('Tea',20),version=first['version']),'edit')
verify(20,1)
call('DELETE',f"expenses/{first['id']}",t)
verify(0,0)
call('POST','expenses',t,expense('New',30),'new')
verify(30,1)
call('POST','expenses',t2,expense('Second',90),'new')
verify(90,1,t2)
verify(30,1)
report('cache',views=3,write_checks=['update','delete','create','second_account'])
def docker(action,service):
    assert service in ('mysql','redis') and action in ('start','stop')
    subprocess.run(['docker',action,'sem-bench-'+service],timeout=40,check=True)
cache.save()
docker('stop','redis')
try:
    verify(30,1)
    call('POST','expenses',t,expense('Offline',40),'offline')
    verify(70,2)
finally:
    docker('start','redis')
time.sleep(4)
verify(70,2)
hits=cache.info()['keyspace_hits']
verify(70,2)
assert cache.info()['keyspace_hits']>=hits+3
report('redis',before=30,offline=70,recovered=70,cache_hits_restored=True)

# 100 groups, each comprising 11 simultaneous HTTP submissions.
gate=threading.Barrier(11,timeout=20)
def retry(j):
    rows=[]
    for i in range(100):
        gate.wait()
        rows.append(call('POST','expenses',t,expense(f'Replay {i}',1),f'retry{i}',f'127.3.1.{j+1}')[1]['id'])
    return rows
with cf.ThreadPoolExecutor(11) as pool:
    ids=list(pool.map(retry,range(11)))
assert all(v==ids[0] for v in ids) and len(set(ids[0]))==100
stored=dict(sql("SELECT title,id FROM expenses WHERE title LIKE 'Replay %'"))
assert stored=={f'Replay {i}':eid for i,eid in enumerate(ids[0])}
report('retries',requests=1100,additional=1000,stored=len(stored))

def snapshot():
    return [sql('SELECT * FROM '+table+' ORDER BY id') for table in
            ('accounts','account_transfers','expenses','financial_goals','goal_contributions','recurring_transactions','idempotency_keys')]
before=snapshot()
db.close()
docker('stop','mysql')
try:
    code=call('GET','dashboard/summary',t,allow=(503,))[0]
    call('POST','expenses',t,expense('Resumed',2),'resume',allow=(503,))
finally:
    start=time.monotonic()
    docker('start','mysql')
for _ in range(30):
    status,record=call('GET','expenses/'+str(ids[0][0]),t,allow=(200,503))
    if status==200: break
    time.sleep(1)
assert status==200 and record['id']==ids[0][0]
elapsed=round(time.monotonic()-start,3)
db=connect()
assert before==snapshot()
assert call('POST','expenses',t,expense('Replay 0',1),'retry0')[1]['id']==ids[0][0]
for _ in range(2): call('POST','expenses',t,expense('Resumed',2),'resume')
assert sql('SELECT COUNT(*), SUM(amount) FROM expenses WHERE user_id=%s',(uid,))[0]==(103,172)
verify(172,103)
report('mysql',offline_http=code,recovery_seconds=elapsed,tables_equal=len(before),final_owner_rows=103,final_owner_total=172)
