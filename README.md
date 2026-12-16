# Smart Expense Manager

A React/TypeScript expense workspace with a Spring Boot REST API, MySQL persistence, Redis caching, and optional Kafka publishing.

Implemented features include registration and login, token refresh, emailed password recovery, expense/income CRUD, monthly category budgets, dashboards, reports, CSV exports, local financial insights, and persisted notifications. Demo mode is isolated from the live API.

## Run locally

Use this directory as the project root. Requirements: Java 21 or newer, Maven, Node.js 22, npm.

```powershell
mvn verify
java -jar target/smart-expense-manager-2.0.0.jar --spring.profiles.active=dev --server.address=127.0.0.1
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

React -> same-origin /api/v1 -> Spring Security -> services -> JPA/MySQL. Flyway manages production schema; Redis caches dashboard and analytics results. Local asynchronous listeners run after transaction commit. Kafka receives optional event copies; the repository does not contain Kafka consumers or a durable outbox.

The insights engine uses local rules; it does not call an external AI provider. The current UI uses USD and does not convert currencies. Support tickets, service status, external integrations, and several presentation metadata fields are demonstration features, not connected services.

Idempotency replays completed writes and rejects changed payloads. Simultaneous first requests with the same key still need an atomic reservation design. Browser tokens are stored in sessionStorage; stronger session and immediate access-token revocation designs remain release work.

## Documentation

- [Architecture, database, API inventory, and prioritized roadmap](docs/PROJECT_AUDIT.md)
- [Completed work and verification evidence](docs/IMPLEMENTATION_REPORT.md)
- [API and user guide](docs/API_AND_USER_GUIDE.md)
- [Deployment and release checklist](docs/DEPLOYMENT.md)
- [Free public hosting: Render and Aiven MySQL](docs/FREE_HOSTING.md)
