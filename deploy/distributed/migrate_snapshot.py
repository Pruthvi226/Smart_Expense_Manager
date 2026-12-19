#!/usr/bin/env python3
"""Import an OFFLINE, disposable legacy snapshot into empty distributed staging.

This is deliberately not an online migration. No source writes or public cutover.
A failed partial import must be reconciled or discarded; do not rerun blindly.
"""
import argparse
import json
import re
import subprocess
import sys

TABLES=("categories","expenses","incomes","budgets","accounts","account_transfers","financial_goals",
        "goal_contributions","recurring_transactions","recurring_executions")
SUM_FIELDS={"expenses":"amount","incomes":"amount","budgets":"limit_amount","accounts":"current_balance",
            "account_transfers":"amount","financial_goals":"saved_amount","goal_contributions":"amount","recurring_transactions":"amount"}
NOTIFICATION_INSPECT=r"""
import json,os,sqlite3
from pathlib import Path
path=Path(os.environ.get("NOTIFICATION_DB","/data/notifications.sqlite3"))
counts={"notifications":0,"processed_events":0,"deleted_users":0}
if path.exists():
    with sqlite3.connect(path.resolve().as_uri()+"?mode=ro",uri=True) as c:
        for table in counts:
            exists=c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",(table,)).fetchone()
            if exists:
                counts[table]=c.execute("SELECT count(*) FROM "+table).fetchone()[0]
print(json.dumps(counts))
"""
NOTIFICATION_IMPORT=r"""
import os,sys,json,sqlite3
from notifications import create_app
path=os.environ.get("NOTIFICATION_DB","/data/notifications.sqlite3")
create_app(path)
with sqlite3.connect(path) as c:
    c.execute("BEGIN IMMEDIATE")
    for table in ("notifications","processed_events","deleted_users"):
        if c.execute("SELECT count(*) FROM "+table).fetchone()[0]:
            raise RuntimeError("Destination notification store not empty")
    for line in sys.stdin:
        row=json.loads(line)
        c.execute("INSERT INTO notifications(id,user_id,title,message,type,is_read,created_at) VALUES(?,?,?,?,?,?,?)",
                  (row["id"],row["user_id"],row["title"],row["message"],row["type"],int(row["is_read"]),row["created_at"]))
    print(c.execute("SELECT count(*) FROM notifications").fetchone()[0])
"""

def output(args, input_bytes=None):
    return subprocess.run(args,input=input_bytes,check=True,capture_output=True).stdout

def check_empty_databases(query):
    # Seeded global categories are replaced by the source categories during import.
    tables=("users",*TABLES[1:],"refresh_tokens","idempotency_keys","notifications","audit_logs",
            "microservice_outbox","distributed_ledger_actors")
    for service in ("identity-db","ledger-db"):
        for table in tables:
            if int(query(service,"SELECT COUNT(*) FROM "+table)):
                raise RuntimeError(service+" contains "+table+" rows; destination must be empty")

def require(condition, message):
    if not condition:
        raise RuntimeError(message)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--source-container",required=True)
    p.add_argument("--source-db",required=True)
    p.add_argument("--env-file",default=".env.distributed")
    p.add_argument("--apply",action="store_true",help="Write to empty stage; without this flag only inspect counts")
    args=p.parse_args()
    if not re.fullmatch(r"sem-migration-source-[A-Za-z0-9_-]+",args.source_container):
        p.error("Source container must be a disposable sem-migration-source-* snapshot")
    if not re.fullmatch(r"[A-Za-z0-9_]+",args.source_db): p.error("Invalid source database name")
    compose=["docker","compose","--env-file",args.env_file,"-f","compose.distributed.yml"]
    source=["docker","exec","-i",args.source_container,"sh","-c"]
    source_sql='MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -r "$1" -e "$2"'
    stage_sql='MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -B -r -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"'
    stage_import='MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"'
    def src(query): return output(source+[source_sql,"_",args.source_db,query])
    def dst(service,query): return output(compose+["exec","-T",service,"sh","-c",stage_sql,"_",query])
    def insert(service,sql): output(compose+["exec","-T",service,"sh","-c",stage_import],sql)
    def count(query): return int(src(query).strip())
    counts={t:count("SELECT COUNT(*) FROM "+t) for t in ("users",*TABLES,"notifications")}
    # Capture only counts, never names, balances, passwords or credentials in logs.
    print("Snapshot row counts:",json.dumps(counts,sort_keys=True))
    running=output(compose+["ps","--status","running","--services"]).decode().splitlines()
    if any(s in running for s in ("gateway","identity","ledger","notifications")):
        raise RuntimeError("Stop all distributed application services before importing")
    check_empty_databases(dst)
    pending_table=count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='microservice_outbox'")
    if pending_table and count("SELECT COUNT(*) FROM microservice_outbox"):
        raise RuntimeError("Snapshot has pending outbox events; reconcile them before migration")
    notification_counts=json.loads(output(compose+["run","--rm","--no-deps","-T","notifications","python","-c",NOTIFICATION_INSPECT]))
    if any(notification_counts.values()):
        raise RuntimeError("Destination notification store contains inbox, event or deletion state")
    raw_ids=src("SELECT id FROM users ORDER BY id").splitlines()
    if any(not x.isdigit() or int(x)<=0 for x in raw_ids):
        raise RuntimeError("Invalid subject IDs")
    if not args.apply:
        print("Read-only preflight complete; no changes. Rerun with --apply only after reviewing the isolated destination.")
        return
    # Each snapshot dump is streamed directly, never saved as a new plaintext file.
    def copy(service,tables):
        dump='MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-create-info --complete-insert --skip-triggers --skip-add-locks --skip-lock-tables --no-tablespaces --set-gtid-purged=OFF "$@"'
        with subprocess.Popen(source+[dump,"_",args.source_db,*tables],stdout=subprocess.PIPE,stderr=subprocess.DEVNULL) as proc:
            imported=subprocess.run(compose+["exec","-T",service,"sh","-c",stage_import],stdin=proc.stdout,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            proc.stdout.close()
            if proc.wait()!=0 or imported.returncode!=0: raise RuntimeError("Snapshot import failed for "+service)
    copy("identity-db",["users"])
    insert("identity-db",b"UPDATE users SET reset_password_token=NULL,reset_password_token_expires_at=NULL;")
    for raw in raw_ids:
        ident=int(raw)
        insert("ledger-db",(f"START TRANSACTION; INSERT INTO distributed_ledger_actors(user_id,deleted) VALUES ({ident},FALSE); "
            f"INSERT INTO users(id,name,email,password,role) VALUES({ident},'Ledger subject','actor-{ident}@ledger.invalid','!','USER'); COMMIT;").encode())
    # The ledger's seeded categories are safe to remove only in the confirmed empty staging database.
    insert("ledger-db",b"DELETE FROM categories;")
    copy("ledger-db",TABLES)
    # Legacy inbox migration maintains IDs, ownership and read state.
    rows=src("""SELECT JSON_OBJECT('id',id,'user_id',user_id,'title',title,'message',message,'type',type,
          'is_read',is_read+0,'created_at',DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%s')) FROM notifications ORDER BY id""")
    migrated=output(compose+["run","--rm","--no-deps","-T","notifications","python","-c",NOTIFICATION_IMPORT],rows)
    require(int(migrated.strip().splitlines()[-1])==counts["notifications"],"Notification row count differs")
    require(int(dst("identity-db","SELECT COUNT(*) FROM users"))==counts["users"],"Identity row count differs")
    require(int(dst("ledger-db","SELECT COUNT(*) FROM users"))==counts["users"],"Ledger subject count differs")
    require(dst("ledger-db","SELECT COUNT(*) FROM users WHERE password <> '!'").strip()==b"0", "Ledger credentials were copied")
    for table in TABLES:
        require(int(dst("ledger-db","SELECT COUNT(*) FROM "+table))==counts[table],"Row count differs for "+table)
        if table in SUM_FIELDS:
            field=SUM_FIELDS[table]
            query=f"SELECT user_id,COUNT(*),COALESCE(SUM({field}),0) FROM {table} GROUP BY user_id ORDER BY user_id"
            require(src(query)==dst("ledger-db",query),"Per-user financial reconciliation failed for "+table)
    print("Import and count/per-user financial sum reconciliation passed. Services remain stopped.")
    print("Existing refresh/reset credentials are not reused. Validate login, TOTP, export, and sample expenses before any cutover.")

if __name__=="__main__":
    try: main()
    except (RuntimeError,AssertionError,subprocess.CalledProcessError,ValueError) as exc:
        # Never print subprocess arguments/output which can include sensitive data.
        print("Migration did not complete: "+(str(exc) if isinstance(exc,(RuntimeError,AssertionError)) else type(exc).__name__),
              file=sys.stderr)
        print("Keep destination isolated. Do not rerun a partially imported stage; inspect/reconcile or create fresh staging volumes.",file=sys.stderr)
        sys.exit(1)
