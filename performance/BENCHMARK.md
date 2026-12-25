# Smart Expense Manager · Isolated backend benchmark

[Completed run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51810636644) · [Measurements](results.json) · [Driver](isolated.py) · [Workflow](../.github/workflows/isolated-bench.yml)

Tested commit `bcbb0c7c1fa6d017c9b9118f926e39f6ae00f950` uses application code from `f9efe1674023c5789da48e44b2c96b2967ebcdf5`. One GitHub hosted Ubuntu runner ran the Python client, Java 21 application (900 MB maximum heap), MySQL 8.0.46 and Redis 7.4.12 on loopback. No AWS requests, production credentials or customer data were used. All figures below are from one complete run. These are local comparison measurements, not production capacity or availability figures.

## Results

| Check | Observed result |
| --- | --- |
| Authenticated expense reads | 10,000 valid responses out of 10,000 in 10.982 s, averaging 910.61 reads/s. P50 94.158 ms, P95 245.827 ms, P99 338.304 ms. |
| Duplicate prevention | 1,100 submissions including 1,000 retries produced 100 expenses for 100 accounts. All 1,100 responses matched the persisted expense ID for that account. |
| Dashboard summary | P50 22.119 ms on forced misses and 3.439 ms on warm hits (84.5% lower). Redis was enabled in both cases. |
| MySQL 30 day spending sum | P50 0.849 ms with the user index and 0.282 ms with the composite user and date index (66.8% lower). |
| MySQL restart | The offline request returned HTTP 401. A read with the same token succeeded 2.14 s after issuing the container start command. |

## What was tested

* Created 100 accounts through the registration API and inserted 1,000 synthetic expenses per account directly into an empty database. Setup and 200 warmup reads were excluded. Each of 100 synchronized clients sent 100 sequential GET requests to `/api/v1/expenses/{id}`. The driver checked HTTP status, ID, title and amount. Each client used its own loopback address. Timing ends when the body is received. Percentiles use nearest rank.
* For each of 100 new expenses, 11 clients submitted the same payload and idempotency key together. The check compared response IDs with a direct MySQL query. This covers concurrent identical submissions, not arbitrary failures during commit.
* Compared 100 dashboard request pairs after 10 warmups. Each pair deleted the account's dashboard cache entry, fetched the summary twice, and checked key creation, a Redis hit counter increase and identical responses. The miss always came first. This measures a warm path versus a miss, not an improvement over an earlier release.
* Alternated execution order for 100 SQL pairs after 10 warmups on one account. EXPLAIN showed `idx_expenses_user_id` when ignoring the composite index and `idx_expenses_user_date` normally. Both returned equal totals. No index was removed.
* Stopped only the temporary MySQL container and restarted it once. The API stayed running. The offline 401 is a misleading authentication response during a dependency outage. Investigate returning 503 for unavailable authentication storage. No recovery guarantee is inferred.
* Kafka was disabled. [Separate integration tests](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51388332441) cover failed outbox delivery and event ID reuse with a mocked sender. No live broker outage was tested.

The [initial run](https://github.com/Pruthvi226/Smart_Expense_Manager/actions/runs/51810330610) failed in the driver's SQL wildcard formatting. Only the driver argument default was corrected before the full rerun. The workflow is restricted to benchmark file changes on the dedicated branch. No deployment workflow or application code was changed.
