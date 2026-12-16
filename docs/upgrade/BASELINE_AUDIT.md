# V3 Baseline Engineering Audit

## Repository state

- Baseline repository: `Pruthvi226/Smart_Expense_Manager`
- Upgrade branch: `feature/smart-expense-manager-v3`
- Initial remote `main` SHA: `5803920`
- `render-free-deploy` baseline SHA: `3953d11`
- GitHub permission: administrator
- Baseline local changes were preserved through a Git stash and restored onto the upgrade branch.

## Technology baseline

- Java 21 / Spring Boot 3.3.2
- Spring Security, JWT, MySQL, Hibernate, Flyway
- Optional Redis and Kafka profiles
- React 19, TypeScript 6, Vite 8, Tailwind CSS 4
- Recharts, Docker, Nginx, Render deployment profile
- 122 production Java source files and 9 Java test source files

## Actual baseline verification

| Check | Result |
|---|---|
| Maven test suite | 24 tests, 23 passed, 0 failed, 1 skipped |
| Frontend build | Passed |
| Frontend npm audit | 2 high-severity findings |
| Maven build | Success |
| Flyway migration smoke test | MySQL migration test skipped without external MySQL |

## Implemented at baseline

Authentication and refresh-token rotation, expenses, incomes, budgets, categories, dashboard summaries, analytics, notifications, AI query/categorization endpoints, idempotency, audit logging, correlation IDs, rate limiting, Docker, Render cloud-free profile, and CI workflows.

## V3 gaps identified

- No accounts/wallet model or atomic account transfer API.
- No persisted financial goals or contribution history.
- No recurring transaction execution records.
- No server-side unified transaction import/export domain.
- TOTP and account deletion are not implemented.
- Test coverage is below the requested critical-domain targets.
- Frontend lacks Vitest/RTL and a Playwright browser suite.
- Dependency and secret scanners require final workflow verification.
- Live browser and cloud restart evidence remain external/deployment-dependent.
