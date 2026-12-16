# V3 Architecture

## Runtime

React is built into static assets and Nginx proxies `/api/` to Spring Boot. Spring Boot persists data in MySQL. Redis and Kafka are optional and excluded by the Render cloud-free profile.

## Backend boundaries

- Controllers: HTTP DTO validation and authorization context
- Services: financial workflows and database operations
- Repositories: JPA persistence for existing domains
- JdbcTemplate: new aggregate planning operations requiring exact financial SQL
- Scheduler: idempotent cleanup and recurring execution
- Security: JWT authentication, refresh rotation, rate limiting, correlation and object access checks

## Planning flow

Client → planning controller → authenticated user context → planning service → MySQL transaction → account/goal/recurring records.

Account transfers use `@Transactional`: source validation, source debit, destination credit and transfer-history insert commit together. Repeated requests with the same idempotency key return without repeating the transfer.
