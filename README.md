# Multi-Warehouse Fulfillment Platform

Cloud-native order fulfillment backend: Spring Boot 3.5 (Java 21), PostgreSQL, Redis, RabbitMQ, Docker Compose.

> Work in progress – full architecture, decisions and test results will be documented here.

## Quick start

```bash
cp .env.example .env          # adjust secrets
docker compose up -d --build  # postgres, redis, rabbitmq, 2x api, 2x worker, nginx lb
curl localhost:8080/actuator/health/readiness
```

| URL | What |
|---|---|
| http://localhost:8080/swagger-ui.html | OpenAPI / Swagger UI |
| http://localhost:8080/actuator/health | Health (liveness / readiness under `/liveness`, `/readiness`) |
| http://localhost:15672 | RabbitMQ management UI |

## Runtime roles

One jar, two roles selected by `SPRING_PROFILES_ACTIVE`:

- **api** – REST API, webhook receivers, outbox relay, leader-locked schedulers. Runs behind nginx (`API_REPLICAS`).
- **worker** – RabbitMQ consumers. Scale with `WORKER_REPLICAS`; per-instance concurrency via `WORKER_CONCURRENCY`.

Both are stateless: all state lives in PostgreSQL / Redis / RabbitMQ.

## Database permissions

- `fulfillment_owner` owns the schema and is used **only** by Flyway migrations.
- `fulfillment_app` is the runtime user with DML only (no DDL / DROP / TRUNCATE).
