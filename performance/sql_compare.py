"""Measure individual query shapes on disposable MySQL, no server or customer data."""
import datetime as dt
import os, json, statistics, time
import pymysql

assert os.environ['RUNNER_ENVIRONMENT']=='github-hosted' and __debug__
conn=pymysql.connect(host='127.0.0.1',port=13306,user='root',database='probe',
                     password=os.environ['MYSQL_ROOT_PASSWORD'],autocommit=True)
cur=conn.cursor()
def q(sql,args=None):
    cur.execute(sql,args)
    return cur.fetchall()

assert q('SELECT DATABASE()')[0][0]=='probe' and q('select count(*) from users')[0][0]==0
day=dt.date(2026,12,25)
fields='user_id,title,category,amount,expense_date,created_at'
def insert(table,rows):
    cur.executemany(f'INSERT INTO {table} ({fields}) VALUES (%s,%s,%s,%s,%s,%s)',rows)

def batch(i,n):
    return [(i,'Fixture',f'Category {j%10}',j%200+1,day-dt.timedelta(days=j%365),
             dt.datetime(2026,1,1)+dt.timedelta(seconds=j)) for j in range(n)]
for i in range(1,101):
    q("INSERT INTO users(id,name,email,password) VALUES(%s,'Example',%s,'unused')",(i,f'test{i}@example.com'))
    insert('expenses',batch(i,1000))
q('ANALYZE TABLE expenses')
def stats(v):
    return [round(statistics.median(v),4),round(sorted(v)[94],4)]
def compare(name,left,right,eq=True):
    times=[[],[]]
    for k in range(110):
        result=[]
        for i in [k%2,1-k%2]:
            t=time.perf_counter()
            result.append((left,right)[i]())
            elapsed=(time.perf_counter()-t)*1000
            if k>=10: times[i].append(elapsed)
        if eq: assert result[0]==result[1]
    print('SQLTEST',name,json.dumps(dict(before_ms=stats(times[0]),after_ms=stats(times[1]))))

def raw_daily():
    data={}
    for row in q("SELECT * FROM expenses WHERE user_id=1 AND expense_date BETWEEN '2026-06-25' AND '2026-12-25'"):
        date=row[5]
        amount,count=data.get(date,(0,0))
        data[date]=(amount+row[2],count+1)
    return data
def grouped_daily():
    return {d:(a,c) for d,a,c in q("SELECT expense_date,SUM(amount),COUNT(*) FROM expenses WHERE user_id=1 AND expense_date BETWEEN '2026-06-25' AND '2026-12-25' GROUP BY expense_date")}
compare('daily_totals_and_counts',raw_daily,grouped_daily)
def budget(n):
    return {f'Category {i}':q("SELECT SUM(amount) FROM expenses WHERE user_id=1 AND category=%s AND expense_date BETWEEN '2026-12-01' AND '2026-12-31'",(f'Category {i}',))[0][0] for i in range(n)}
def grouped(n):
    r=dict(q("SELECT category,SUM(amount) FROM expenses WHERE user_id=1 AND expense_date BETWEEN '2026-12-01' AND '2026-12-31' GROUP BY category"))
    return {f'Category {i}':r.get(f'Category {i}') for i in range(n)}
for n in (1,10):
    compare(f'budgets_{n}',lambda:budget(n),lambda:grouped(n))
for skip in (20,500):
    date,eid=q(f'SELECT expense_date,id FROM expenses WHERE user_id=1 ORDER BY expense_date DESC,id DESC LIMIT 1 OFFSET {skip-1}')[0]
    compare(f'page_{skip}',lambda:q(f'SELECT * FROM expenses WHERE user_id=1 ORDER BY expense_date DESC,id DESC LIMIT 20 OFFSET {skip}'),
            lambda:q('SELECT * FROM expenses WHERE user_id=1 AND (expense_date<%s OR (expense_date=%s AND id<%s)) ORDER BY expense_date DESC,id DESC LIMIT 20',(date,date,eid)))
q('CREATE TABLE candidate LIKE expenses')
q('INSERT INTO candidate SELECT * FROM expenses')
q('CREATE INDEX idx_recent ON candidate(user_id,expense_date,created_at,id)')
q('ANALYZE TABLE candidate')
recent='SELECT * FROM {} WHERE user_id=1 ORDER BY expense_date DESC,created_at DESC LIMIT 5'
for table in ('expenses','candidate'):
    print('SQLTEST',table,json.dumps(q('EXPLAIN ANALYZE '+recent.format(table))[0][0]))
compare('recent',lambda:q(recent.format('candidate IGNORE INDEX(idx_recent)')),lambda:q(recent.format('candidate')))
# Compare inserts with identical foreign key enforcement and data in two test copies.
q('CREATE TABLE control LIKE expenses')
q('INSERT INTO control SELECT * FROM expenses')
rows=batch(99,100)
compare('insert_100',lambda:insert('control',rows),lambda:insert('candidate',rows))
assert q('SELECT count(*) FROM control')==q('SELECT count(*) FROM candidate')
