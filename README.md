# Smart Expense Manager

A React/TypeScript expense workspace with a Spring Boot REST API, MySQL persistence, Redis caching, and optional Kafka publishing.

Implemented features include registration and login, token refresh, emailed password recovery, expense/income CRUD, monthly category budgets, dashboards, reports, CSV exports, local financial insights, and persisted notifications. Demo mode is isolated from the live API.

## Run locally

Use this directory as the project root. Requirements: Java 21 or newer, Maven, Node.js 22, npm.

```powershell
mvn verify
java -jar target/smart-expense-manager-3.0.0.jar --spring.profiles.active=dev --server.address=127.0.0.1
```

In a separate terminal:

```powershell
cd frontend
npm ci
npm run dev
```

Use the Vite URL printed in the terminal. The development API uses an in-memory H2 database: restarting erases its data. Redis and Kafka are not needed in this profile. Email delivery is disabled by default; password recovery needs configured SMTP and APP_MAIL_ENABLED=true. The development signing key is only for local use.

For a sample-data demonstration, open the frontend with ?demo=1. Demo mutations stay in the browser; they are not submitted to the backend.

## Verification

```powershell
mvn verify
cd frontend
npm test
npm run lint
npm run build
npm audit --omit=dev --audit-level=high
```

The backend suite includes HTTP integration tests for authorization, account lockout, recovery, budgets, idempotency, notifications, and transaction rollback. A separate production MySQL/Flyway test runs only when RUN_MYSQL_SCHEMA_TESTS=true and database/Redis environment variables are provided; CI configures these services.

## Container setup

Read [deployment instructions](docs/DEPLOYMENT.md) before starting containers. Copy .env.example to .env and supply unique database, JWT, and Grafana secrets. Production refuses missing signing/database settings. The JWT secret must be at least 64 UTF-8 bytes.

```powershell
Copy-Item .env.example .env
# Fill required values in .env before running:
docker compose config --quiet
docker compose up --build -d
```

Ports bind to localhost by default. Public deployment requires an HTTPS reverse proxy, SMTP, backups, and completed release checks. The existing local Docker application has been updated; see [local deployment evidence](docs/LOCAL_DEPLOYMENT.md). No cloud infrastructure has been provisioned or publicly deployed.

## Architecture and limits

React -> same-origin /api/v1 -> Spring Security -> services -> JPA/MySQL. Flyway manages production schema; Redis caches dashboard and analytics results. Local asynchronous listeners run after transaction commit. With SPRING_KAFKA_ENABLED=true, domain events are persisted in event_outbox in the same transaction. A polling relay retries with backoff and removes rows after broker acknowledgement. Delivery is at least once. Consumers should deduplicate by the event-id header and tolerate reordering. Monitor the backlog during outages. Disabled publishing does not queue new Kafka events.

The insights engine uses local rules; it does not call an external AI provider. The current UI uses USD and does not convert currencies. Support tickets, service status, external integrations, and several presentation metadata fields are demonstration features, not connected services.

## Upgrade to schema V5

Back up MySQL and release the frontend and API together over same-site HTTPS. Flyway adds the session identifier and outbox. Earlier JWTs lack a session identifier, so existing users must sign in again. Prefer a same-origin reverse proxy for /api/. The cloud-free profile used for Pages and Render sets SameSite=None, Secure and Partitioned. Browser policies that block cross-site cookies may still require a new login. Other profiles use SameSite=Strict.

Login and registration return a bearer token and sessionId. Keep the bearer token in memory. The server sets a rotating HttpOnly refresh cookie scoped to /api/ with Secure enabled outside local development. Send a credentialed POST to /api/v1/auth/refresh with X-Session-Id from the login response. No refresh token is returned in JSON. Each sign-in has its own session. A successful authenticated POST to /api/v1/auth/logout revokes that session immediately. Password reset invalidates all sessions. Every authenticated request checks live session and account state through a database projection. Only password-free principal objects are cached.

Send the latest version from the expense response when updating an expense with PUT. Missing and stale versions return 409. Reload the expense and reconcile edits before retrying. Financial POST and PUT requests using Idempotency-Key reserve a unique per-user key and commit the result in the same transaction as the write. Reuse the original key and body for retries within 24 hours. A changed payload returns 409. Auth endpoints are excluded.

Run mvn verify with RUN_MYSQL_SCHEMA_TESTS=true only on a disposable MySQL database with Redis available. The CI workflow supplies the environment variables. These tests perform writes.

## Documentation

- [Architecture, database, API inventory, and prioritized roadmap](docs/PROJECT_AUDIT.md)
- [Completed work and verification evidence](docs/IMPLEMENTATION_REPORT.md)
- [API and user guide](docs/API_AND_USER_GUIDE.md)
- [Deployment and release checklist](docs/DEPLOYMENT.md)
- [Free public hosting: Render and Aiven MySQL](docs/FREE_HOSTING.md)
