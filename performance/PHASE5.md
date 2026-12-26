# Phase 5 · Financial integrity and recovery

Branch only. No deployment, external load test or database migration. Production code under test was [0a1eb42](https://github.com/Pruthvi226/Smart_Expense_Manager/commit/0a1eb422dbc93e5dbce7f3b549bfcac9fc9aea3c). The initial branch upload omitted two source file bodies. Both were restored and file hashes checked before taking results. Later revisions added checks and documentation.

[Fault test](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51923398519) · [Stress test](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51923241766) · [57 passing tests, including 17 with MySQL](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51923507243) · [Measurements](phase5-results.json)

## What changed

* Transfers lock both owned, active accounts by ascending ID in a single transaction. Opposite directions acquire locks in the same order. The debit checks the balance again in SQL. An unsuccessful history insert rolls back both balances. Nonpositive rounded transfers are rejected.
* An optional recurring account reference must belong to the authenticated user. Planning POST and PATCH requests now participate in the existing per-user idempotency filter. Clients must reuse the same Idempotency-Key and identical request for retries. The existing reservation expires after 24 hours. Operations without a key have no general retry guarantee.
* Each scheduled item is processed in a transaction even at startup. A lock rechecks its due date before posting. A rollback leaves the item due. Historical failed markers are retried. Before rollout, reconcile any ambiguous legacy failed markers against historical entries, since the previous scheduler could partially commit. Rows failing repeatedly need operator attention.
* Each process uses unpredictable per-account generations for dashboard and analytics keys. After a write commits, the old generation is retired. An old cache fill can only populate an obsolete key. Redis values expire in 15 minutes. Owner generation metadata is bounded to 4,096 entries. The cache bypasses Redis for two seconds after data-access errors and computes from SQL. Development, test and cloud-free profiles compute these views directly. Redis is optional in the production readiness group. MySQL remains required.
* This cache protocol assumes a single writer process. Additional writers or direct database edits would need coordinated invalidation. Obsolete entries consume Redis memory until expiry. The previous dashboard and analytics probe scripts use old key names and must be adapted before rerunning their forced-miss checks on this revision.
* Database availability failures during session lookup, filter processing and MVC calls return HTTP 503 with Retry-After. Overload uses a configurable servlet thread ceiling (SEM_MAX_THREADS defaults to 48) with 20 database connections. Requests can still queue. Never retry an uncertain write with a new key.

## Isolated fault evidence

| Scenario | Observation |
|---|---|
| Foreign account references | Both transfer and recurring creation returned 404. Corrected retry stored one recurring rule. |
| Simultaneous withdrawals | Twenty requests for 100 against 1,000 yielded ten successes and ten rejections. Balances ended at 0 and 1,000. |
| Duplicate transfer and goal | Twelve submissions posted once. A changed amount with the same key returned 409. Eight goal requests stored one contribution. |
| Fault after debit and credit | A temporary MySQL trigger forced the history insert to fail. The intentional HTTP 500 left balances and reservation unchanged. Retrying after trigger removal posted once. |
| Replayed expenses | 100 groups of 11 concurrent submissions yielded 100 rows. Every response ID matched the stored ID. |
| Cache validity | Dashboard and one- and six-month analytics reflected create, edit and delete. The same key was isolated between accounts. |
| Redis offline and restarted | A saved cache held 30. A write while offline brought the total to 70, which remained 70 after recovery. Real Redis hits resumed. |
| MySQL stopped and restarted | Authenticated read and write returned 503. First correct read using the original session came 4.194 seconds after issuing start. Seven tables matched exactly before replay. A retry of the rejected write posted once. The owner finished with 103 records totaling 172. |
| Recurring retry | Two competing scheduler calls and one additional pass against a failed marker created one expense, updated the dashboard and advanced the due date once. |

The earlier database restart observation was 2.14 seconds. This run took longer. Both are single controlled container stops and restarts, not crash recovery or failover measurements. The rollback trigger covers an interrupted transaction independently.

## Stress results

The Phase 3 driver ran unchanged with 1,000 seed expenses per account. Each level used a different four-vCPU GitHub runner with about 15.6 GiB RAM, Java 21, a 900 MiB heap, Redis 7.4.12 and MySQL 8.0.46. Each ran 60 s read warmup, then 200 s mixed traffic (75% reads, 25% writes scheduled), with final drain included in throughput. One operation per second per client, no more than one outstanding. Overdue requests are skipped. All warmup requests sent also passed, with 289 and 28,406 missed warmup slots respectively.

| Users | Sent / planned | Errors | Missed | Valid/s | P50 ms | P95 ms | P99 ms | P95 incl. dispatch lag ms |
|---|---|---|---|---:|---:|---:|---:|---:|
| 500 | 88,452 / 100,000 | 0 | 11,548 | 442.26 | 814.11 | 1392.126 | 2630.571 | 1759.527 |
| 1,000 | 57,303 / 200,000 | 0 | 142,697 | 282.513 | 3222.304 | 4784.835 | 7597.119 | 4941.793 |

Both jobs reconciled all expected expenses (511,467 and 1,007,438) with no missing, unexpected or changed records. All benchmark containers were removed. No missed slot enters the latency distribution. The 1,000-user run missed 71.35% of planned starts. Do not advertise support for 1,000 concurrent users based on this evidence.

| Users | Phase 3 → 5 HTTP failures | Connection timeouts | Mean acquisition ms | Host CPU mean | Peak sampled Java RSS MiB |
|---|---|---|---|---|---|
| 500 | 10 → 0 | 10 → 0 | 205.38 → 21.40 | 94.69% | 827.8 |
| 1,000 | 97 → 0 | 100 → 0 | 313.35 → 45.38 | 85.24% | 881.93 |

[Phase 3 reference](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51815016499). Host variation and multiple changes including Phase 4 prevent attributing improvements to a single change. Queueing persists even though fewer servlet threads compete for the pool. The measured Java RSS is above the earlier 768 MiB deployment limit. Validate with production-like CPU and memory limits before deployment. The tests use real database and Redis processes, synthetic financial data and local HTTP. They exclude an external reverse proxy, internet latency and production traffic.

To reproduce this exact evidence, rerun the three linked jobs on their original revisions. Fault injection is restricted to disposable GitHub-hosted services. The harness uses a deliberate SQL exception and container restarts. Never direct it at shared databases.
