# Smart Expense Manager: phased service extraction

**Staging only. Do not point this branch at the existing AWS database or run it on the existing 2 GB instance.** This release changes notification ownership and has no production backfill yet.

| Process | Responsibility | Data ownership |
|---|---|---|
| Spring Boot Core / React / Nginx | Public API and UI; JWT, users, expenses, planning, Copilot, authorized snapshot and outbox | MySQL |
| Analytics (FastAPI) | Decimal calculations over the aggregate snapshot; no identity or individual expense rows | Stateless |
| Notifications (FastAPI) | Event consumption, inbox, mark-read, export, deletion | Dedicated durable SQLite volume |

The core routes public requests using existing JWT identity, not caller-provided user IDs. Services authenticate a separate internal token; their ports are private. Core-to-service HTTP has bounded connection/request timeouts. A failed analytics or inbox request returns 503 on a cache miss rather than pretending data exists. Notification publishing uses a MySQL outbox written in the same transaction as the business change. The dispatcher retries with backoff; an atomic SQLite processed-event insert and inbox write prevents duplicate notifications after a crash. Deletion uses a tombstone so delayed events cannot recreate an erased inbox. Notifications are eventually consistent. The core still sends password-reset email via its legacy mechanism; extracted event alerts are in-app only.

## Run on a separate staging host
Use a fresh clone of this branch, Docker Engine and Compose plugin. Start with ≥4 GB RAM and enough disk for builds; actual load testing determines capacity. No AWS resources are created by this profile.
Generate unique secrets on the staging host (never commit them):
```bash
umask 077
{
  echo "SEM_STAGE_DB_PASSWORD=$(openssl rand -hex 24)"
  echo "SEM_STAGE_ROOT_PASSWORD=$(openssl rand -hex 24)"
  echo "SEM_STAGE_INTERNAL_TOKEN=$(openssl rand -hex 32)"
  echo "SEM_STAGE_JWT_SECRET=$(openssl rand -hex 48)"
} > .env.microservices
docker compose --env-file .env.microservices -f compose.microservices.yml up -d --build --wait --wait-timeout 300
docker compose --env-file .env.microservices -f compose.microservices.yml ps
curl -fsS http://127.0.0.1:3100/actuator/health/readiness
```
The UI is loopback-only; use an SSH tunnel to the staging host (local port 3100) or configure a TLS reverse proxy later. Add .env.microservices to local git exclude if not already ignored. Never use `down -v` on a host with important data. Back up MySQL and the SQLite database (SQLite online backup API; do not copy a live WAL database casually). Rollback for staging is `docker compose ... down` without deleting volumes; leave the existing monolith untouched.

## Verification and known limitations
- Python unit tests: calculation contracts, token authentication, persistence, replay and ownership, delayed event suppression after deletion.
- GitHub workflow builds all three images and a disposable MySQL, then exercises public APIs, consumer outage/recovery, export and deletion. CI cleanup removes only the disposable volumes.
- The analytics algorithm preserves the existing definition: moving averages over seven recorded dates, a heuristic forecast (+5%), not an ML model; no claim of improved performance.
- The core still owns transactions/authentication, not six pretend services. Synchronous aggregates/HTTP presently occur inside a read transaction and can hold a DB connection during downstream latency. Single dispatcher, no broker, one SQLite writer; no horizontally scaled notification claim.
- Stage uses a fresh isolated database. Existing monolith notifications must be migrated with stable IDs and a verified backup, reconciliation and maintenance window before cutover. Delete is eventual across services, exports are not atomic across stores, and SQLite/processed-event retention and monitoring need a production policy. Internal traffic is plain HTTP inside a private Docker network; multi-host deployment needs encrypted/authenticated transport.
- No measured load capacity, availability SLA or live AWS cutover is claimed. Pending production decisions: infrastructure, migration rehearsal, measured latency and resource usage, alerting and backup/restore, rollout/rollback.
