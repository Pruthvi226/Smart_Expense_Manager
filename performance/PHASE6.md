# Phase 6 · Compact deployment candidate

This branch has no deployment step. The checks use disposable MySQL, local synthetic accounts and no AWS credentials. The private EC2 Compose file and environment were unavailable for comparison. Never point the fault harness at shared services.

## Design

Keep one Spring Boot process and its MySQL database. The bundled image serves React through Nginx and forwards API requests to Java on loopback. No Redis or Kafka is required for the compact profile. The separate fault job uses Redis to exercise the optional cache path. New services would compete for memory on this host.

* The Java heap remains 256 MiB inside a 768 MiB container. The code cache and direct memory each have a 64 MiB cap. Native allocations, thread stacks, Nginx and supervisor also count against the container. Check cgroup peaks and OOM events instead of relying on heap size.
* JSON access records correlate Nginx and Spring by request ID. IDs use up to 64 safe characters. Rejected IDs are replaced. Neither access format records bodies, URLs or authorization headers. Framework diagnostics and error logs remain separate and may contain sensitive data. Restrict access and rotate logs.
* On the compact image, scrape /actuator/prometheus from the same network namespace on 127.0.0.1 port 8080. Nginx blocks public management paths except health. The separate developer Compose stack opts into network scraping for its Prometheus container. Do not use that override on a public listener.
* Watch the HTTP duration buckets, 5xx and 429 counts, Hikari pending connections, JVM memory, restarts and disk space. Investigate a readiness failure immediately. Compare tail latency at similar traffic levels before changing the pool. Expense and budget counters exclude user categories to bound time series and avoid exposing financial labels. Counters reset on restart. SQL is authoritative.

## Sydney deployment proposal

Use the existing Caddy entry point on 443, with 80 for certificate verification and redirects. Restrict SSH to the administrator. Bind the application to host loopback port 3000 and keep MySQL on a private Docker network with a persistent volume. Preserve Scientia's routes and volumes. Keep secrets outside Git and the build context. Configure bounded Docker log rotation. Avoid adding a full monitoring stack to the small VM.

[Regional AWS price list](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/ap-southeast-2/index.csv) published 2026-12-24, [verified rates](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51926210484/job/160544679546) and [public IPv4 pricing](https://aws.amazon.com/vpc/pricing/). Values are USD per month, Linux shared On Demand, 730 hours. These are alternative total host budgets, not incremental application fees.

| Item | t3.small | t3.medium |
| --- | ---: | ---: |
| Compute at 0.0264 or 0.0528 per hour | 19.272 | 38.544 |
| 20 GB gp3 at 0.096 | 1.920 | 1.920 |
| One public IPv4 at 0.005 per hour | 3.650 | 3.650 |
| Rounded total | 24.84 | 44.11 |

Reuse of already provisioned capacity may add no fixed infrastructure cost. Check actual instance type and credits before relying on either estimate. Taxes, extra transfer, CPU surplus credits, backup storage, monitoring ingestion and optional provider usage are excluded. No free hosting guarantee. A single host remains a single failure domain.

## Release and recovery gates

1. Compare the actual private Compose settings, host disk and memory headroom, schema versions, allowed origins and TLS routes against the candidate. Keep the current release until a representative long run with real companion demand passes. Build off the host and pin the tested image digest.
2. Save the old image digest and configuration. Take an encrypted off-host database backup, restore into a disposable database and reconcile row counts and per-owner totals. Confirm backward schema compatibility before allowing any migrations.
3. Only after explicit deployment approval, replace the app alone during a maintenance window. Allow 180 seconds for readiness. Verify public HTTPS, both apps, separate account visibility, write and retry, dashboard totals and logs. A single replica can incur downtime.
4. For failures, stop the rollout, restore the previous app image and configuration and recheck both routes. The existing deploy/aws/redeploy.sh builds on the host and restores the old image for failed readiness only. It does not reverse database changes. If the schema is incompatible, pause writes and reconcile post-backup data on a separate restored volume before any cutover. Never delete live volumes or overwrite newer writes automatically.

## How to reproduce and interpret the checks

Rerun the linked GitHub Actions runs on their original commits. The branch-only workflow is .github/workflows/phase6.yml. The compact job builds deploy/render/Dockerfile, creates an internal network and starts disposable containers with swap disabled. No ports are published. performance/compact.py runs inside the app network namespace. It checks the HTML shell, registers 12 accounts, then runs 12 simultaneous sessions of five dashboard reads and one write each, checking the owner-specific totals. Timings exclude registration, readiness, the quota probe and monitoring. Percentiles use nearest rank. The first requests include cold application paths.

CPU quotas are 1 for the app, 0.60 for MySQL and 0.35 for a Python process holding 192 MiB and periodically busy for 30 ms. The peer is a synthetic load, not Scientia. These are per-container limits on a larger CI host. There is no 2 GiB cap on the entire runner. Peak figures include cgroup-accounted memory and are independent maxima, not a simultaneous measurement. The limits total 1,920 MiB, leaving only 128 MiB of a nominal 2 GiB before Ubuntu, Docker and Caddy. Even a passing short check cannot establish sustained capacity. This workload has 12 new expenses. Do not compare it directly with the 100,000-row benchmark.

### Diagnostic history

* [Initial run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51925892371) passed 59 tests and the fault job. The bundle served 72 requests at 32.98 requests/s with p50, p95 and p99 of 291.92, 801.30 and 884.40 ms. It failed the expected expense metric name check. The first pricing parser also missed the gp3 row. MySQL recovery took 4.190 s.
* [Second run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51926210484) passed 60 tests. The new commit counter returned exactly 12, public metrics were blocked and the pricing check passed. Throughput fell to 32.80 requests/s and p50 rose to 295.47 ms. P95 and p99 fell to 695.76 and 793.47 ms. Recovery took 4.234 s. The 101st aggregate API request received a 429 because all accounts appeared to come from Nginx. This was a functional issue even though the diagnostic probe passed.
* For the next run, the compact profile verifies the token before choosing a quota. Authenticated private routes use the account ID across devices. Anonymous and authentication requests still share the proxy address. No client-supplied address is trusted. An independent Nginx ceiling of 50 requests/s with a burst allowance of 100 bounds pre-authentication work. That ceiling is a provisional configuration choice, not a measured capacity claim. Limits are per instance and reset on restart. The separate benchmark profile retains its original IP-based limiter.

### Final candidate

[Code 0638b24](https://github.com/Pruthvi226/Smart_Expense_Manager/commit/0638b24f81d8738939fb75a4766c80881acb2d76) · [Four successful jobs](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51926589859)

| Check | Observed result |
| --- | --- |
| Maven verify | 60 passed, including 17 MySQL schema tests. No failures, errors or skips. |
| 72 timed proxy requests | 60 dashboard reads and 12 expense writes. No unexpected responses. 27.75 requests/s. P50 318.02 ms, p95 871.31 ms, p99 970.58 ms. |
| Quota boundary | 120 combined calls without throttling. Account A received 429 at its own request 101. Account B still read its own correct total. |
| Telemetry | 214 matched edge and application IDs, 12 expense commits, private scrape passed and public metrics denied. |
| Cgroup peaks | App 340.34 of 768 MiB, MySQL 273.34 of 640 MiB, peer 200.67 of 512 MiB. No OOM kills or container restarts. |
| Fault job | 1,100 submissions persisted 100 distinct expenses. All 1,000 additional retries avoided duplicate rows. Foreign transfers and recurring references returned 404. Rollback passed. Redis outage and reconnection preserved the new total of 70. |
| MySQL restart | 503 during outage. Correct read 4.145 s after issuing start. Seven tables matched before replay. Slower than the original 2.14 s claim. |

Throughput declined and all three latency percentiles rose versus the second run. The last run's app peak also increased from 328.38 MiB to 340.34 MiB during a longer quota check. Different runners, startup effects and a short sample prevent attributing the regression to a particular change. Repeat on consistent hardware with warmup and a sustained realistic dataset before treating this as a performance baseline. Do not claim the earlier 910.61 requests/s for this configuration. Keep production unchanged.
