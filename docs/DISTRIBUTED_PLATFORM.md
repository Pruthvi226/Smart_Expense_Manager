# Smart Expense Manager — distributed financial platform
Stage release candidate; original monolith and the previous phase remain supported.

## Architecture and why the boundaries exist
| Independently deployed service | Ownership / stack |
|---|---|
| Edge gateway | FastAPI, stateless; routes allowlisted endpoints, validates the actor with Identity, forwards only an opaque subject secured with a dedicated internal credential; also proxies original React assets |
| Identity | Spring Boot, dedicated MySQL database/credentials/volume; real user credentials, token lifecycle, TOTP, password reset and profile; uses the existing original implementation |
| Ledger | Spring Boot, separate MySQL database/credentials/volume; categories, expense/income/budgets, account balances, transfers, goals, recurring execution, dashboard and grounded Copilot |
| Analytics | FastAPI, stateless; receives aggregate-only authorized inputs and returns existing analytics DTO |
| Notifications | FastAPI, dedicated SQLite WAL volume; replay-safe inbox, read state, user deletion and late-event suppression |

Identity and ledger use the same source artifact with enforced service roles, not two public replicas of a monolith. Separate databases use separate internal networks and credentials. The reused JPA schema contains unused tables; ledger's existing user FKs target a synthetic, credential-free subject projection. Public JWTs never go to the ledger. Ledger accepts only the gateway credential and actor ID, with independent route enforcement. Identity cannot perform financial writes. Only the gateway publishes a loopback port. Protect it with an HTTPS reverse proxy for remote users. Internal traffic is trusted private-network HTTP, not mTLS; use encrypted authenticated transport for multi-host operation.

Keep cash transfers, account balances and the journal in one ledger transaction. A per-subject lock serializes transfer checks and idempotency, and account row locks prevent concurrent overdrafts. The ledger's keyed POST/PUT financial mutations commit the response journal, business update and outbox together (24-hour replay window). A transfer has an additional permanent body idempotency key. Recurring occurrences lock and commit one posting/journal/schedule update atomically; legacy failed occurrences require manual remediation. No real bank transfer is performed; this is personal-finance record keeping.

Identity and ledger write outbox events in their own transactions. Consumers deduplicate atomically; a failed HTTP delivery is retried with bounded backoff. Identity erasure first removes credentials/revokes access and queues a durable delete event. The worker retries ledger and notifications, whose tombstones prevent re-creation by delayed work. A successful account-delete response means access removed and distributed erasure queued, not synchronous completion. Exports combine identity, ledger and notification results and fail closed on unavailable services; exports/deletion are eventually consistent, not distributed ACID.

## Disposable staging
Use a separate fresh host/VM (start evaluation from 6–8 GB RAM and ~25 GB disk; measure actual consumption before sizing). The existing 2 GB EC2 running two applications is unsuitable. No AWS resources are provisioned by this change.

```bash
bash deploy/distributed/generate-stage-env.sh
docker compose --env-file .env.distributed -f compose.distributed.yml build identity
docker compose --env-file .env.distributed -f compose.distributed.yml build ledger
docker compose --env-file .env.distributed -f compose.distributed.yml build gateway analytics notifications
docker compose --env-file .env.distributed -f compose.distributed.yml up -d --wait --wait-timeout 300
curl -fsS http://127.0.0.1:3200/actuator/health/readiness
```

Original UI uses the same API paths. Access port 3200 through an SSH tunnel first. Secrets are local, mode 0600, and excluded by the existing .env.* gitignore. Never reuse production passwords or expose database/internal ports.

For opt-in question interpretation, follow the [Gemini gateway setup and smoke test](GEMINI_COPILOT.md). Leave the key unset to run entirely locally.

## Test gates
1. Python service and gateway contract tests: `cd microservices && python -m unittest -v test_services test_gateway`.
2. Original Java Maven suite; this must pass before promotion.
3. GitHub Actions distributed workflow builds two Java role images, three Python service images, and two MySQL databases; verifies API routes, ownership, user isolation, concurrent transfer debit, atomic replay, original Copilot, analytics, notification outage, combined export, and distributed account deletion with ledger outage. It then rebuilds disposable volumes and rehearses importing a synthetic legacy snapshot. All CI data is synthetic and cleanup deletes only CI volumes.
4. On staging, exercise login, refresh/revoke, TOTP, budget checks, recurring worker, account exports, UI and browser smoke. Measure p95, throughput, memory, DB connections and outbox backlog; no unmeasured SLA or scale assertion.

## Legacy migration rehearsal — isolated snapshot only
Do not point this profile at a live monolith DB. Take and verify a fresh MySQL backup, restore it to a disposable MySQL container named `sem-migration-source-<unique>` with no published ports and its own generated root password. The source database should be writable only by the backup restore operator; the migration code only reads it. The snapshot must be from the legacy profile (not an already split deployment) and have no unprocessed external notification events.

Start the empty distributed stage once to run Flyway/create the inbox, confirm that there are no users, then stop gateway/identity/ledger/notifications while the stage DB containers stay running. On that staging host:
```bash
python3 deploy/distributed/migrate_snapshot.py --source-container sem-migration-source-20261218 --source-db sem_snapshot
# Review the counts and source identity; this is a separate explicit write action:
python3 deploy/distributed/migrate_snapshot.py --source-container sem-migration-source-20261218 --source-db sem_snapshot --apply
```
The utility copies identity credentials only to identity storage, constructs synthetic ledger subjects with stable IDs, copies financial rows and preserves legacy notification IDs/read state. It checks row counts and per-user sum/count reconciliation for money tables. It intentionally does not migrate active refresh tokens, old reset tokens, request replay records, audit logs or historical outbox events. Retain the encrypted original backup for permitted audit access; require re-login and review records-retention/erasure obligations. There is no cross-database commit: on partial failure, keep the stage isolated and reconcile or rebuild a fresh stage. Never run `down -v` against production. The importer requires a real migration rehearsal and restore test, including failure paths, before a change window.

## Deployment exit criteria and known limits
- No live AWS cutover or merge. Test against fresh container volumes first, then a separate staging clone of the backup.
- Use one writer per database; notification SQLite and the workers are single-instance staging components, not a multi-region or highly available system.
- Gateway limiter is bounded in memory, with peer and actor limits; configuring trusted proxy identity and shared rate limits is a separate multi-replica concern. Gateway checks identity for each financial operation, so identity outage fails closed.
- Analytics and Copilot calculations preserve current algorithms; no improved intelligence or latency claimed. Copilot and reporting deliberately remain with ledger read logic for compatibility; splitting read models further is an optional next architecture rather than a fake extra service.
- A service-health check is not proof of user-journey correctness. Establish monitoring, per-service alerting and backups, TLS, secrets manager, sustained workload testing and an agreed rollback point. Review eventual deletion failures and retention of processed-event IDs/tombstones.
- For approved production migration: freeze legacy writes, create and verify final backup, repeat migration on fresh isolated volumes, reconcile, run acceptance tests and only then switch the reverse proxy. If anything fails before traffic switch, continue using unchanged monolith. After switch, rollback requires preservation/reconciliation of new writes; never blindly route writes back to stale storage.
