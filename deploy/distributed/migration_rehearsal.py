#!/usr/bin/env python3
"""Rehearse a synthetic legacy snapshot using fresh, disposable Docker volumes.

Run after building compose.distributed.yml images. Works on Windows and Linux.
Every invocation creates a unique Compose project and removes its own resources.
"""
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
PASSWORD = "Migration!Aa9Synthetic"
# Generated solely for the public synthetic fixture above.
PASSWORD_HASH = "$2b$10$VC9mRlAgfWShx6zKoVh9guaNS2BBubh8mXrjXonTmq6h4TvGaTHci"
EMAIL = "synthetic-migration@example.com"


def main():
    suffix = uuid.uuid4().hex[:12]
    project = "sem-distributed-verify-migration-"+suffix
    source_name = "sem-migration-source-"+suffix
    environment = dict(os.environ, COMPOSE_PROJECT_NAME=project)
    for key in ("SEM_IDENTITY_DB_PASSWORD", "SEM_IDENTITY_ROOT_PASSWORD", "SEM_LEDGER_DB_PASSWORD",
                "SEM_LEDGER_ROOT_PASSWORD", "SEM_SERVICE_TOKEN", "SEM_GATEWAY_TOKEN", "SEM_DELETION_TOKEN"):
        environment[key] = secrets.token_hex(32)
    for key in ("SEM_IDENTITY_JWT_SECRET", "SEM_LEDGER_JWT_SECRET"):
        environment[key] = secrets.token_hex(48)
    # Docker chooses an available loopback port for this invocation.
    environment["SEM_DISTRIBUTED_PORT"] = "0"
    environment["SEM_DISTRIBUTED_PUBLIC_URL"] = "http://localhost"
    compose = ["docker", "compose", "-p", project, "-f", str(ROOT/"compose.distributed.yml")]
    env_file = ROOT/"target"/(project+".env")
    env_file.parent.mkdir(exist_ok=True)
    env_file.write_text("", encoding="utf-8")
    compose[2:2] = ["--env-file", str(env_file)]
    source_password = secrets.token_hex(24)

    def run(arguments, data=None, capture=False, check=True, timeout=360):
        return subprocess.run(arguments, cwd=ROOT, env=environment, input=data,
                              check=check, capture_output=capture, timeout=timeout)

    def stage(*arguments, **kwargs):
        return run(compose+list(arguments), **kwargs)

    def source_sql(sql, check=True):
        return run(["docker", "exec", "-i", source_name, "sh", "-c",
                    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"'],
                   data=sql, capture=True, check=check)

    def stage_sql(service, query):
        result = stage("exec", "-T", service, "sh", "-c",
                       'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -B -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',
                       "_", query, capture=True)
        return result.stdout.decode().strip()

    def require(condition, message):
        if not condition:
            raise RuntimeError(message)

    try:
        print("Starting disposable migration project "+project, flush=True)
        stage("up", "-d", "--wait", "--wait-timeout", "300")
        stage("stop", "gateway", "identity", "ledger", "notifications")
        run(["docker", "run", "-d", "--name", source_name, "--label", "sem.verification="+project,
             "--memory", "768m", "-e", "MYSQL_ROOT_PASSWORD="+source_password,
             "-e", "MYSQL_DATABASE=sem_snapshot", "mysql:8.0"], capture=True)
        deadline = time.monotonic()+180
        while source_sql(b"SELECT 1;", check=False).returncode:
            if time.monotonic() >= deadline:
                raise RuntimeError("Synthetic snapshot database did not become ready")
            time.sleep(2)
        for version in range(1, 5):
            migration = next((ROOT/"src/main/resources/db/migration").glob("V"+str(version)+"__*.sql"))
            source_sql(migration.read_bytes())
        fixture = f"""
INSERT INTO users(id,name,email,password,role,reset_password_token,reset_password_token_expires_at)
VALUES(42,'Synthetic','{EMAIL}','{PASSWORD_HASH}','USER','expired-synthetic-reset','2000-01-01');
INSERT INTO expenses(id,title,amount,category,expense_date,user_id)
VALUES(101,'Snapshot expense',12.34,'Food & Dining','2026-12-01',42);
INSERT INTO incomes(id,source,amount,income_date,user_id) VALUES(102,'Snapshot income',123.45,'2026-12-01',42);
INSERT INTO accounts(id,user_id,name,type,opening_balance,current_balance)
VALUES(103,42,'Snapshot account','BANK',100,100);
INSERT INTO notifications(id,user_id,title,message,type,is_read)
VALUES(104,42,'Snapshot title','Snapshot message','WELCOME',TRUE);
"""
        source_sql(fixture.encode())
        importer = [sys.executable, str(ROOT/"deploy/distributed/migrate_snapshot.py"),
                    "--source-container", source_name, "--source-db", "sem_snapshot", "--env-file", str(env_file)]
        run(importer)
        run(importer+["--apply"])
        require(stage_sql("identity-db", "SELECT COUNT(*) FROM users WHERE id=42 AND reset_password_token IS NULL") == "1",
                "Migrated reset credential was retained")
        require(stage_sql("ledger-db", "SELECT email,password FROM users WHERE id=42") == "actor-42@ledger.invalid\t!",
                "Ledger contains an unexpected credential projection")
        # A repeated apply must fail before changing either destination.
        repeated = run(importer+["--apply"], capture=True, check=False)
        require(repeated.returncode != 0, "Importer accepted a nonempty destination")
        require(stage_sql("ledger-db", "SELECT COUNT(*) FROM expenses WHERE user_id=42") == "1",
                "Repeated import changed financial rows")
        stage("up", "-d", "--wait", "--wait-timeout", "300")
        published = stage("port", "gateway", "8000", capture=True).stdout.decode().strip().splitlines()[0]
        base = "http://"+published

        def api(method, path, body=None, token=None, expected=200):
            headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
            if token:
                headers["Authorization"] = "Bearer "+token
            request = urllib.request.Request(base+path, method=method, headers=headers,
                                             data=json.dumps(body).encode() if body is not None else None)
            try:
                with urllib.request.urlopen(request, timeout=30) as response:
                    status, payload = response.status, response.read()
            except urllib.error.HTTPError as response:
                status, payload = response.code, response.read()
            require(status == expected, method+" "+path+" returned "+str(status))
            return json.loads(payload) if payload else None

        login = api("POST", "/api/v1/auth/login", {"email": EMAIL, "password": PASSWORD})
        login = login.get("data", login)
        token = login.get("token") or login.get("accessToken")
        require(bool(token), "Migrated account login did not return an access token")
        archive = api("GET", "/api/v1/users/export", token=token)
        require(archive["profile"]["id"] == 42, "Migrated account identity changed")
        require(len(archive["expenses"]) == 1 and float(archive["expenses"][0]["amount"]) == 12.34,
                "Migrated expense export did not reconcile")
        require(len(archive["incomes"]) == 1 and len(archive["accounts"]) == 1,
                "Migrated income or account export did not reconcile")
        notifications = api("GET", "/api/v1/notifications", token=token)["content"]
        require(any(row["id"] == 104 and row["isRead"] for row in notifications),
                "Notification identity or read state changed")
        created = api("POST", "/api/v1/auth/register", {"name": "After migration", "email": suffix+"@example.com",
                                                        "password": "AfterMigration!Aa9Synthetic"}, expected=201)
        created = created.get("data", created)
        new_token = created.get("token") or created.get("accessToken")
        profile = api("GET", "/api/v1/users/profile", token=new_token)["data"]
        require(profile["id"] > 42, "Migrated identity sequence was reused")
        result = {"project": project, "passed": True, "synthetic": True,
                  "checks": ["preflight", "row and amount reconciliation", "credential separation", "reset token clearing",
                             "repeat refusal", "login", "combined export", "notification ID and read state", "identity sequence"]}
        (ROOT/"target/distributed-migration-result.json").write_text(json.dumps(result, indent=2)+"\n", encoding="utf-8")
        print("PASS synthetic snapshot migration, login, export, preserved notifications and repeated-import refusal", flush=True)
    except Exception:
        stage("logs", "--tail", "60", check=False)
        raise
    finally:
        run(["docker", "rm", "-f", source_name], capture=True, check=False, timeout=45)
        stage("down", "-v", "--remove-orphans", check=False, timeout=90)
        env_file.unlink(missing_ok=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        # Subprocess arguments can contain synthetic database credentials.
        detail = str(error) if isinstance(error, RuntimeError) else type(error).__name__
        print("Synthetic migration rehearsal failed ("+detail+"). See preceding service logs.", file=sys.stderr)
        sys.exit(1)
