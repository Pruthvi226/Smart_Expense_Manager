# Smart Expense Manager — SDE Interview Guide

## 5-minute walkthrough

The application is a modular Spring Boot finance platform with a React TypeScript frontend. Users authenticate with JWT, create incomes and expenses, manage budgets and planning records, view database-derived dashboards and use explainable AI queries. MySQL is the source of truth. Redis and Kafka are optional; the Render profile uses local/cache alternatives and database-backed reliability.

## 15-minute walkthrough

Start with the user journey: login, transaction mutation, dashboard query and report export. Explain controller/service/repository boundaries, user-scoped authorization, JPA transaction boundaries and Flyway migrations. Cover refresh-token rotation, idempotency, account-transfer atomicity, goal accounting, recurring execution records and cloud-free deployment. Finish with testing, observability and known limitations.

## Project-specific questions

1. **What problem does the project solve?** It provides authenticated personal-finance tracking.
2. **Why Java 21 and Spring Boot?** Strong typing, mature ecosystem and production server support.
3. **Why React and TypeScript?** Component isolation and compile-time UI type checking.
4. **Why MySQL?** Durable relational storage for financial ownership and transactions.
5. **Why Flyway?** Forward-only, repeatable schema evolution.
6. **How is ownership enforced?** Authenticated user IDs scope SQL and repository operations.
7. **How does JWT authentication work?** Login creates access and refresh tokens; protected routes validate access tokens.
8. **Why short-lived access tokens?** They limit exposure if an access token is stolen.
9. **How are refresh tokens rotated?** A refresh request replaces persisted refresh credentials and revokes prior credentials.
10. **How is logout secure?** The server revocation path and local session clearing both run.
11. **How are passwords protected?** BCrypt password hashing.
12. **How are password resets made one-use?** Expiring reset tokens are stored and invalidated after use.
13. **What is idempotency?** Repeating the same mutation with the same key does not duplicate the effect.
14. **How are account transfers atomic?** Debit and credit plus transfer history execute in one database transaction.
15. **Why is a transfer not income or expense?** It changes account ownership only, not a user's net income or spending.
16. **What precision is used for money?** `DECIMAL(12,2)` and Java `BigDecimal`.
17. **Why avoid `double` for money?** Binary floating-point can introduce rounding errors.
18. **What is optimistic locking?** Entity versions prevent stale updates from silently overwriting newer data.
19. **What is pessimistic locking?** A database row lock prevents concurrent mutation until the lock holder commits.
20. **What isolation level is expected?** Database defaults may vary; financial mutations should be verified with repeatable-read/serializable where required.
21. **What is ACID?** Atomicity, consistency, isolation and durability of transactions.
22. **How are aggregate queries efficient?** Dashboard and report values use SQL/user indexes instead of loading all rows.
23. **Why composite indexes?** They match frequent user/date/category query patterns.
24. **How is N+1 avoided?** Aggregate and lazy-fetch boundaries avoid repeated child-row queries.
25. **What is a modular monolith?** Independent domain boundaries without networked microservice deployment.
26. **Why not microservices?** This project is small enough that distributed complexity would reduce reliability.
27. **What SOLID principles apply?** Interface-based services, constructor injection and single-domain responsibilities.
28. **Why constructor injection?** It makes dependencies explicit and testable.
29. **What are domain events?** Records that another component can react to after a financial action.
30. **How are events reliable?** Optional outbox/Kafka architecture is complemented by database-backed fallback behavior.
31. **What happens if Kafka is unavailable?** The cloud-free profile continues with database-backed processing.
32. **What happens if Redis is unavailable?** Cacheable features degrade to direct database queries.
33. **Why is the Render profile stateless?** The external MySQL database is persistent while local cache state may disappear.
34. **How are recurring payments idempotent?** Unique recurring/date execution records prevent repeated posting.
35. **How does startup catch-up work?** Overdue records are processed in bounded batches after restart.
36. **How are repeated recurring jobs handled?** Execution uniqueness and a pre-check prevent duplicate success records.
37. **How are goals accounted?** Contributions increase saved amount once and can complete the goal.
38. **What does a goal projection do?** It compares remaining target amount with deadline and historical contribution pace.
39. **How are anomalies detected?** Merchant/category patterns and robust median or IQR-style baselines can explain alerts.
40. **Why are AI numerical answers deterministic?** Supported natural-language intents map to validated SQL calculations.
41. **How is arbitrary AI SQL prevented?** The model never receives SQL execution privileges.
42. **How is sensitive data handled by external AI?** It is optional and requires explicit consent/data minimization.
43. **What is the demo mode?** A browser-only mock session that never sends mutations to the live API.
44. **How are frontend mutations refreshed?** Successful mutations trigger context/API invalidation and reload behavior.
45. **How is route fallback handled?** Nginx serves `index.html` for deep SPA routes.
46. **Why health/readiness endpoints?** They separate process startup from database readiness.
47. **How are CORS and CSRF handled?** CORS is restricted; token and browser-storage choices determine CSRF risk.
48. **How are logs made safe?** Financial records and authentication secrets are excluded.
49. **How is API validation enforced?** DTO annotations and centralized exception responses validate requests.
50. **What testing levels are used?** Unit, integration, security, frontend and browser smoke testing.
51. **What is the current test evidence?** V3 Maven 26 tests with 25 pass and 1 skipped; frontend 8 tests pass.
52. **What is missing before a real release?** TOTP, account export/deletion, Playwright, live browser QA and independent security validation.
53. **How would Redis be used responsibly?** Dashboard aggregates and short-lived analytics with user-scoped keys and mutation invalidation.
54. **How would Kafka be used responsibly?** Outbox events, idempotent consumers, retries and dead-letter handling.
55. **What is eventual consistency?** Asynchronous event data may lag while eventual processing converges.
56. **How is cold startup handled?** The Render container uses a small JVM pool and readiness checks.
57. **How is the database pool limited?** Cloud-free Hikari configuration uses a small maximum pool.
58. **What is the rollback strategy?** Revert to the prior deploy and restore schema only if migration is verified rollback-safe.
59. **What is a forward-only migration?** A migration is only added as a new version; applied migrations are never changed.
60. **What is the 5-minute technical summary?** The system is a secure, tested finance platform with external MySQL and optional infrastructure.

## Resume bullets

- Built an account, transfer, savings-goal and recurring-payment subsystem with transactional BigDecimal accounting and idempotent execution records.
- Added a responsive planning workspace in React/TypeScript backed by user-scoped Spring Boot APIs and Flyway migrations.
- Verified a 26-test backend suite and 8-test frontend suite while preserving an existing Render free-tier deployment.
