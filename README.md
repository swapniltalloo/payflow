# PayFlow

A payment processing backend with a web app, built with Java 21 and Spring Boot 4. Merchants create payments, settle them through signed gateway webhooks, issue partial or full refunds, and read balances from a double-entry ledger.

The project focuses on what makes payments hard: requests that are retried, replies that get lost, services that go down, and two things happening at once. The payment gateway is a mock; no real money moves.

![PayFlow landing page](docs/images/landing.png)

## Try to break it

The **Failure lab** in the web app attacks the running server with real requests: six clicks on "Pay" at once, five refunds of the same money, repeated and forged webhooks. It shows the server's actual replies.

![Failure lab with real responses](docs/images/lab.png)

Every payment page shows what happened across the audit log, webhooks, ledger and outbox. The engraved pattern is calculated from the payment's ID.

![Payment page with its timeline](docs/images/payment.png)

## What it does

| Problem | How PayFlow handles it |
|---|---|
| A client retries "create payment" | `Idempotency-Key` header, backed by a unique database index per merchant |
| Two refunds race for the same money | Short row lock on the payment, plus a database check that refunds never exceed the amount |
| The gateway refunds but the reply is lost | Refund stays `PENDING`; a recovery job repeats the call with the same refund ID |
| A forged or repeated webhook | HMAC-SHA256 signature over the raw body, then deduplication by event ID |
| The app crashes halfway through a webhook | The event is stored first and applied later by redelivery or the recovery job |
| Kafka is down | Events wait in an outbox table, in order, and are sent when it returns |
| The gateway is down | Circuit breaker fails fast with `503` |
| Redis is down | Rate limiting switches off; payments continue |
| Someone edits financial history | Ledger and audit tables reject `UPDATE`, `DELETE` and `TRUNCATE` by trigger |
| Records drift apart | Nightly reconciliation compares payments, refunds and ledger |

## Architecture

```mermaid
flowchart LR
    Client[Merchant client] -->|JWT or API key| App
    Gateway[Payment gateway] -->|signed webhook| App
    App[PayFlow<br/>Spring Boot] -->|create order, refund| Gateway
    App --> PG[(PostgreSQL)]
    App -->|rate limits| Redis[(Redis)]
    PG -->|outbox relay| Kafka[[Kafka]]
    Kafka --> Consumer[Event consumer]
    Consumer -->|failed events| DLT[[Dead-letter topic]]
```

It is a modular monolith: one application, with a package per business area (`payment`, `refund`, `ledger`, `webhook`, `outbox`, `merchant`, `reconciliation`, `audit`, `trace`, `sandbox`, `admin`). The reasons behind each choice are in [docs/DECISIONS.md](docs/DECISIONS.md).

**Stack:** Java 21, Spring Boot 4.2, Spring Security, Spring Data JPA, PostgreSQL 16, Flyway, Redis 7, Kafka 3.9, Resilience4j, ShedLock, Micrometer and Prometheus, springdoc OpenAPI, JUnit 5, Testcontainers, Docker, GitHub Actions. The web app uses plain HTML, CSS and JavaScript modules, served from the same jar with no build step.

## Run it locally

You need JDK 21 and Docker.

```bash
docker compose up -d          # PostgreSQL, Redis, Kafka
./mvnw spring-boot:run        # Windows: .\mvnw.cmd spring-boot:run
bash scripts/demo.sh          # full payment lifecycle (Windows: run in Git Bash)
```

Open <http://localhost:8080> and choose **Open the live demo**. It creates a merchant with sample payments. The API reference is at <http://localhost:8080/swagger-ui.html>.

## Main endpoints

| Method and path | Purpose |
|---|---|
| `POST /api/v1/auth/register`, `/login` | Get a JWT |
| `POST /api/v1/api-keys` | Create an API key, shown once |
| `POST /api/v1/payments` | Create a payment |
| `POST /api/v1/payments/{id}/initiate` | Create the gateway order |
| `GET /api/v1/payments/{id}/trace` | Everything recorded about a payment |
| `GET /api/v1/payments/summary` | Totals per currency and status |
| `POST /api/v1/webhooks/{gateway}` | Receive a signed gateway event |
| `POST /api/v1/payments/{id}/refunds` | Refund part or all of a payment |
| `GET /api/v1/ledger/balances`, `/entries` | Merchant balance and history |
| `GET /api/v1/reconciliation/report` | Consistency report (admin, auditor) |
| `GET /api/v1/audit-logs` | Audit trail (admin, auditor) |
| `POST /api/v1/admin/accounts` | Create an account with a role (admin) |

## Tests

```bash
./mvnw verify                 # Docker must be running
```

132 tests cover the state machine, HTTP contracts, tenant isolation, concurrent requests, lost gateway replies, Kafka retries and recovery. Integration tests use real PostgreSQL, Redis and Kafka through Testcontainers.

## Deploy

[docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) covers a single server with Docker Compose and managed platforms.

## Documentation

- [Complete guide](docs/COMPLETE_GUIDE.md): Spring Boot from the beginning, explained through this project, with interview questions
- [The code you must understand](docs/CODE_SNIPPETS.md): 27 key snippets, each with the problem it solves and what breaks without it
- [Architecture decisions](docs/DECISIONS.md), [testing log](TESTING.md), [progress diary](docs/PROGRESS.md)

## Known limits

- The gateway is a mock. A real adapter must implement `PaymentGateway`, set network timeouts, and map a definite refusal of a refund to `FAILED`.
- Reconciliation loads all records into memory, which suits thousands of payments, not millions.
- It compares PayFlow's own tables only; a real system would also compare the gateway's settlement file.
- A JWT stays valid until it expires (one hour), even if the account is deactivated.
