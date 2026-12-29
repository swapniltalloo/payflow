# Testing Log

Each phase is complete only after verifying:
1. Automated tests (`.\mvnw.cmd test`)
2. Manual proof (`curl.exe` / `docker compose ps` / `psql`)
3. A "break it on purpose" check

---

## Phase 0: Foundations

### 1. Automated tests
- **Command:** `.\mvnw.cmd test`
- **Setup:** `DemoApplicationTests` boots the Spring Boot context against an isolated Testcontainers `postgres:16` container (`@ServiceConnection`), running Flyway (`V1`, `V2`) and Hibernate schema validation (`ddl-auto: validate`) in `UTC` (`-Duser.timezone=UTC` in `maven-surefire-plugin` plus static `TimeZone.setDefault(...)` in `DemoApplicationTests`).
- **Observed / Status:** Initial run before the `UTC` timezone fix failed with `FATAL: invalid value for parameter "TimeZone": "Asia/Calcutta"`. The `UTC` fix was applied in `pom.xml` and `DemoApplicationTests.java` and reported completed by the user (paste exact `Tests run: 1, Failures: 0, Errors: 0` output here after running).

### 2. Manual proof
- **Flyway & Hibernate `ddl-auto: validate` (observed):**
  - `flyway_schema_history` in `payments_db` recorded:
    - Version `1`: `create payments table` (`success = t`)
    - Version `2`: `add idempotency key` (`success = t`)
  - `\d payments` confirmed `id`, `amount`, `currency`, `status`, `created_at`, `updated_at`, `idempotency_key`, `payments_pkey`, `payments_idempotency_key_key`, and `payments_status_check`.
- **Actuator health (observed):**
  - `GET http://localhost:8080/actuator/health` returned HTTP `200` with `"status":"UP"`, `"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"}`, `"diskSpace":"UP"`, `"livenessState":"UP"`, and `"readinessState":"UP"`.
- **Docker Compose services (`docker compose ps`):**
  - Observed `payments-postgres` (`postgres:16`) and `payments-redis` (`redis:7-alpine`) both `Up (healthy)`.
  - Fixed `KAFKA_ADVERTISED_LISTENERS` (`PLAINTEXT://localhost:9092,CONTROLLER://payments-kafka:9093`) for `payments-kafka` (`apache/kafka:3.9.0`); verified `docker compose ps` with `payments-postgres`, `payments-redis`, and `payments-kafka` all `Up (healthy)`.

### 3. Break it on purpose
- **Check A — Database outage detection (`docker compose stop postgres`):**
  - Stop Postgres, call `curl.exe http://localhost:8080/actuator/health`, verify HTTP `503` with `"status":"DOWN"` (`"db":{"status":"DOWN"}`), then run `docker compose start postgres` and verify `/actuator/health` recovers to `200` (`"status":"UP"`).
  - **Result:** *(User reported completed locally — paste observed `503`/`DOWN` and recovery output here)*
- **Check B — Schema mismatch guard (`ddl-auto: validate`):**
  - Earlier mismatched schema / unapplied `idempotency_key` check demonstrated that `ddl-auto: validate` catches entity-vs-database drift at startup unless Flyway applies the matching migration (`V2__add_idempotency_key.sql`).

---

## Phase 1: Core Domain, `/api/v1` API, State Machine & Concurrency Hardening

### 1. Automated tests
- **Command:** `.\mvnw.cmd test`
- **Observed:** `Tests run: 53, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`), including:
  - `DemoApplicationTests`: 1 (Testcontainers `postgres:16`, Flyway `V1`–`V4`, Hibernate `ddl-auto: validate`)
  - `PaymentIntegrationTest`: 1 (end-to-end `/api/v1/payments` create, `Idempotency-Key` replay `200` and conflict `409`, process + `@Version` increment, re-process `409`, paginated `?status=` filter)
  - `PaymentControllerTest`: 7 (`@WebMvcTest` covering `201 Created` + `Location`, `200 OK` replay, `400` validation `fieldErrors`, `404`, `409` state & optimistic lock conflicts)
  - `PaymentServiceTest`: 8 (unit tests including concurrent `DataIntegrityViolationException` idempotency recovery)
  - `PaymentTest`: 36 (exhaustive parameterized test covering all 6×6 `(from, to)` `PaymentStatus` transitions)

### 2. Manual proof
- **Docker Compose (`docker compose ps`):** `payments-kafka` (`apache/kafka:3.9.0`), `payments-postgres` (`postgres:16`), and `payments-redis` (`redis:7-alpine`) all `Up (healthy)`.
- **Actuator health:** `GET http://localhost:8080/actuator/health` returned `200` with `"status":"UP"` and `"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"}`.
- **API lifecycle (`/api/v1/payments`):**
  - `POST /api/v1/payments` (`Idempotency-Key: manual-p1-verify-20261210155807`, `amount: 49900`, `currency: "inr"`) → `HTTP 201`, `Location: /api/v1/payments/ba62a8c6-d95a-4374-b0e9-92ea6fd8fb1a`, `currency: "INR"`, `status: "CREATED"`.
  - Replay `POST /api/v1/payments` with same key/payload → `HTTP 200`, same UUID `ba62a8c6-d95a-4374-b0e9-92ea6fd8fb1a`.
  - `GET /api/v1/payments?page=0&size=5&status=CREATED` → `HTTP 200`, `"totalElements":1`, `"size":5`.
  - `POST /api/v1/payments/ba62a8c6-d95a-4374-b0e9-92ea6fd8fb1a/process` → `HTTP 200`, `"status":"SUCCEEDED"`.
- **Database inspection (`psql`):**
  - `flyway_schema_history`: versions `1` (`create payments table`), `2` (`add idempotency key`), `3` (`add payment version and status index`), and `4` (`expand payment status check`) all `success = t`.
  - `payments` row: `id = ba62a8c6-d95a-4374-b0e9-92ea6fd8fb1a`, `amount = 49900`, `currency = INR`, `status = SUCCEEDED`, `version = 1`.

### 3. Break it on purpose
- **Validation rejection (`400 Bad Request`):** `POST /api/v1/payments` with `{"amount":-5,"currency":"US"}` → `HTTP 400`, `"message":"Validation failed"`, `fieldErrors: {"currency":"currency must be a 3-letter ISO code","amount":"amount must be greater than 0"}`.
- **Idempotency mismatch (`409 Conflict`):** `POST /api/v1/payments` reusing `manual-p1-verify-20261210155807` with `{"amount":1000,"currency":"INR"}` → `HTTP 409`, `"message":"Idempotency-Key already used for a different payment"`.
- **Illegal state transition (`409 Conflict`):** `POST /api/v1/payments/ba62a8c6-d95a-4374-b0e9-92ea6fd8fb1a/process` on `SUCCEEDED` payment → `HTTP 409`, `"message":"Cannot transition payment from SUCCEEDED to PROCESSING"`.

---

## Phase 2: Security, Merchant Isolation, Rate Limiting & Append-Only Audit Log

### 1. Automated tests
- **Command:** `.\mvnw.cmd test`
- **Observed:** `Tests run: 57, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`) against Testcontainers `postgres:16` + `redis:7-alpine`, including:
  - `DemoApplicationTests`: 1 (Flyway `V1`–`V7`, Hibernate `ddl-auto: validate`, Redis)
  - `PaymentIntegrationTest`: 1 (authenticated JWT payment lifecycle, per-merchant idempotency, `@Version`, transactional `audit_logs`, 7 applied Flyway migrations)
  - `SecurityAndIsolationIntegrationTest`: 1 (unauthenticated `401`, hashed `X-API-Key` creation/auth/revocation, cross-merchant idempotency independence, cross-tenant `404` isolation, RBAC `MERCHANT` vs `AUDITOR` `403`, and DB trigger rejecting `UPDATE`/`DELETE` on `audit_logs`)
  - `RateLimitIntegrationTest`: 1 (Redis Lua fixed-window limit returning `X-RateLimit-Limit: 3`, `X-RateLimit-Remaining`, and `429 Too Many Requests` + `Retry-After` on the 4th request)
  - `PaymentControllerTest`: 9, `PaymentServiceTest`: 8, `PaymentTest`: 36

### 2. Manual proof
- **Auth & API key lifecycle:**
  - `POST /api/v1/auth/register` and `POST /api/v1/auth/login` issued JWTs; `POST /api/v1/api-keys` returned `keyPrefix = pf_test_47b0` and one-time raw key (`id = 1582d4c1-8ad0-4c74-ae94-6614cc81f07a`).
  - `POST /api/v1/payments` with `X-API-Key` → `HTTP 201`, `X-RateLimit-Limit: 60`, `X-RateLimit-Remaining: 58`, `id = 781de060-fc5a-46ae-ae3d-c21468a5c67d`.
  - `DELETE /api/v1/api-keys/1582d4c1-8ad0-4c74-ae94-6614cc81f07a` → `HTTP 204`.
- **Database inspection (`psql`):**
  - `flyway_schema_history`: versions `1`–`7` (`V5` merchants/api_keys, `V6` payment `merchant_id`, `V7` `audit_logs`) all `success = t`.
  - `audit_logs`: recorded `MERCHANT_REGISTERED`, `API_KEY_CREATED`, `PAYMENT_CREATED`, and `API_KEY_REVOKED`.

### 3. Break it on purpose
- **Unauthenticated request:** `GET /api/v1/payments` without credentials → `HTTP 401`.
- **Cross-merchant ID guessing:** Merchant B calling `GET /api/v1/payments/781de060-fc5a-46ae-ae3d-c21468a5c67d` → `HTTP 404` (no data leak).
- **RBAC privilege boundary:** `MERCHANT` calling `GET /api/v1/audit-logs` → `HTTP 403`.
- **Revoked API key reuse:** `GET /api/v1/payments` with revoked `X-API-Key` → `HTTP 401`.
- **Append-only audit tamper check (`psql`):** `UPDATE audit_logs SET action = 'TAMPERED';` → rejected by trigger `prevent_audit_log_mutation()` (`ERROR: audit_logs is append-only: UPDATE is not allowed`).

---

## Phase 3: Gateway Adapter & Webhooks

### 1. Automated tests
- **Command:** `.\mvnw.cmd test`
- **Observed:** `Tests run: 72, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`) against Testcontainers `postgres:16` + `redis:7-alpine`, including:
  - `DemoApplicationTests`: 1 (Flyway `V1`–`V8`, Hibernate `ddl-auto: validate`, Redis)
  - `PaymentIntegrationTest`: 1 (authenticated lifecycle + `flyway_schema_history` >= 8 checks)
  - `WebhookIntegrationTest`: 1 (create -> `/initiate` -> `409` re-initiate -> forged `401` -> signed `payment.succeeded` `200 PROCESSED` -> replay `duplicate=true` -> signed `payment.failed` after `SUCCEEDED` kept as `FAILED` event without mutating payment -> `audit_logs` check)
  - `WebhookControllerTest`: 3 (`@WebMvcTest` verifying unauthenticated `POST /api/v1/webhooks/mock` reachability, `401` invalid signature, `400` bad payload/gateway)
  - `WebhookServiceTest`: 6 (HMAC verification + `PROCESSED`, duplicate recovery, concurrent race recovery, `IGNORED`, illegal state `FAILED`, malformed JSON)
  - `WebhookSignatureVerifierTest`: 3 (raw hex + `sha256=` prefix, tampered payload rejection, unknown gateway)
  - `PaymentControllerTest`: 9, `PaymentServiceTest`: 10 (`+2` initiate tests), `PaymentTest`: 36, `SecurityAndIsolationIntegrationTest`: 1, `RateLimitIntegrationTest`: 1

### 2. Manual proof
- **Live lifecycle (`2026-12-12`, packaged app + Docker Postgres/Redis/Kafka):**
  - `POST /api/v1/payments` (`Idempotency-Key: manual-p3-20261212172152`, `amount: 55500`) → `HTTP 201`, `id = 3865dea4-3c22-4682-82cc-e2d5598b8be2`, `status = CREATED`.
  - `POST /api/v1/payments/3865dea4-3c22-4682-82cc-e2d5598b8be2/initiate` → `HTTP 200`, `status = PROCESSING`, `gateway = mock`, `gatewayOrderId = gw_ord_ab4f9957dbe84f85a0f92b699c7e4298`.
  - Signed `POST /api/v1/webhooks/mock` (`eventId = evt_manual_ok_20261212172152`, `eventType = payment.succeeded`) → `HTTP 200`, `status = PROCESSED`, `duplicate = false`.
- **Database inspection (`psql`):**
  - `flyway_schema_history`: versions `1`–`8` (`V8` `add gateway and webhook events`) all `success = t`.
  - `payments`: `id = 3865dea4-3c22-4682-82cc-e2d5598b8be2`, `status = SUCCEEDED`, `gateway = mock`, `version = 2`.
  - `audit_logs`: `PAYMENT_CREATED` (`MERCHANT`), `PAYMENT_INITIATED` (`MERCHANT`: `CREATED` → `PROCESSING`), `PAYMENT_WEBHOOK_SUCCEEDED` (`GATEWAY`: `PROCESSING` → `SUCCEEDED`).

### 3. Break it on purpose
- **Forged signature:** `POST /api/v1/webhooks/mock` with `X-Webhook-Signature: forged123` → `HTTP 401`, `"message":"Invalid webhook signature"`, no row written to `webhook_events`.
- **Duplicate webhook replay:** Re-sending `evt_manual_ok_20261212172152` with valid signature → `HTTP 200`, `"duplicate":true`, `payments.version` stayed `2`.
- **Illegal state transition via valid webhook:** Signed `evt_manual_bad_20261212172152` (`payment.failed`) after `SUCCEEDED` → `HTTP 200`, `"status":"FAILED"`; `payments` remained `SUCCEEDED` (`version = 2`), and `webhook_events` logged `failure_reason = Cannot transition payment from SUCCEEDED to FAILED`.

---

## Phase 4: Reliability (Transactional Outbox, Kafka Consumer & DLT, Circuit Breaker, ShedLock & Concurrency)

### 1. Automated tests
- **Command:** `.\mvnw.cmd test`
- **Observed:** `Tests run: 85, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`) against Testcontainers `postgres:16`, `redis:7-alpine`, and `apache/kafka:3.9.0`, including:
  - `OutboxRelayTest`: 2 (unit tests verifying `aggregateId` Kafka partition keying, `SENT` marking, exponential backoff, and `FAILED` transition at `maxRetries`)
  - `PaymentEventConsumerTest`: 3 (unit tests verifying valid JSON envelope parsing, `InvalidEventPayloadException` on malformed/incomplete payloads, and `DLT` UTF-8 header extraction)
  - `OutboxKafkaIntegrationTest`: 1 (atomic outbox writes for `PAYMENT_CREATED` → `PAYMENT_INITIATED` → `PAYMENT_SUCCEEDED` and ordered Kafka delivery keyed by `paymentId`)
  - `PaymentEventConsumerIntegrationTest`: 1 (transient failure retried 2 times and recovered on attempt 3; permanent failure exhausted retries and routed to `payment.events.DLT`; poison-pill JSON routed straight to `payment.events.DLT` with `kafka_dlt-original-topic` header)
  - `GatewayCircuitBreakerIntegrationTest`: 1 (5 consecutive gateway failures open `paymentGateway` circuit breaker, 6th `/initiate` fails fast with `HTTP 503` without calling `MockGatewayAdapter`, and `/actuator/health` reports `circuitBreakers.paymentGateway.state = OPEN`)
  - `ShedLockIntegrationTest`: 1 (active `shedlock` row held by `node-2` causes `OutboxRelay.pollAndPublish()` to skip publishing; once expired, relay acquires lock and publishes to `SENT`)
  - `ConcurrencyIntegrationTest`: 3 (8-thread parallel `Idempotency-Key` race yielding 1×`201` + 7×`200` and 1 payment/outbox row; 6-thread parallel `/initiate` race yielding 1×`200` + 5×`409`; 6-thread parallel duplicate webhook delivery yielding 1 non-duplicate + 5 `duplicate=true`)
  - All Phase 0–3 tests (`DemoApplicationTests`, `PaymentIntegrationTest`, `WebhookIntegrationTest`, `SecurityAndIsolationIntegrationTest`, `RateLimitIntegrationTest`, `PaymentControllerTest` (+1 `503` test = 10), `PaymentServiceTest` (10), `WebhookControllerTest` (3), `WebhookServiceTest` (6), `WebhookSignatureVerifierTest` (3), `PaymentTest` (36))

### 2. Manual proof
- **Live lifecycle (`2026-12-15`, packaged JAR + Docker Compose Postgres/Redis/Kafka all `healthy`):**
  - `GET /actuator/health` → `HTTP 200`, `"status":"UP"`, `"db":"UP"`, `"redis":"UP"`, `"circuitBreakers.paymentGateway.state":"CLOSED"`.
  - `POST /api/v1/payments` (`45000 INR`), `POST /api/v1/payments/{id}/initiate`, and signed `POST /api/v1/webhooks/mock` (`evt_p4_20261215154746`, `payment.succeeded`) for payment `97273672-316f-49c8-8d9e-e41e39c7565e` → `PROCESSED`, `duplicate = false`.
- **Database & consumer inspection (`psql` + app logs):**
  - `flyway_schema_history`: versions `1`–`10` (`V9` `create outbox events table`, `V10` `create shedlock table`) all `success = t`.
  - `outbox_events`: `PAYMENT_CREATED`, `PAYMENT_INITIATED`, and `PAYMENT_SUCCEEDED` all `status = SENT`, `retry_count = 0`.
  - `shedlock`: row `outbox_relay_publish` recorded `locked_by = Swap`.
  - App logs confirmed `PaymentEventProcessor` consumed all 3 ordered events from `payment.events`.

### 3. Break it on purpose
- **Kafka outage & automatic recovery (`docker compose stop kafka`):**
  - Stopped `payments-kafka` and created payment `501b1ebc-ce73-4445-baa5-c1dc1038a356` (`99900 INR`) → API still returned `201 Created` cleanly; `outbox_events` recorded `status = PENDING`, `retry_count = 1`, `last_error = Send failed...`.
  - Restarted `payments-kafka` (`docker compose start kafka`) → `OutboxRelay` automatically retried (`retry_count = 2`), marked `status = SENT`, and `PaymentEventProcessor` logged receipt of `PAYMENT_CREATED` for `501b1ebc-ce73-4445-baa5-c1dc1038a356`.

---

## Phases 5 to 7: Refunds, Hardening & Deployment (`2026-12-23`)

### 1. Automated tests
- **Observed:** 132 tests, 0 failures, 0 errors, on JDK 21.
- **Setup used for this run:** Docker was not available on this machine. The same test classes ran with the Testcontainers fields replaced by a local PostgreSQL 17, a real Redis process and an in-process Kafka broker.
- **Still to do:** run `./mvnw verify` with Docker, or let CI do it, to confirm the unmodified suite on `postgres:16`, `redis:7-alpine` and `apache/kafka:3.9.0`.
- `HardeningIntegrationTest` (13): every test failed on the Phase 5 code and passes now.
- `WebAppApiIntegrationTest` (3): web app files, payment summary, trace, and the sandbox.
- `OperationsIntegrationTest` (11): refund and webhook recovery, outbox ordering, admin tools, metrics access, `TRUNCATE` protection.

### 2. Manual proof
- Packaged jar, `prod` profile, laid out as in the `Dockerfile`: `scripts/demo.sh` finished with `All steps passed`, all 4 outbox events were `SENT`, and the consumer processed all 4.
- `/actuator/prometheus` returned `404` on the public port and metrics on the management port.

### 3. Break it on purpose
- **Missing secret:** without `JWT_SECRET` the app exited with code 1 and `Could not resolve placeholder 'JWT_SECRET'`.
- **Redis and Kafka stopped together:** `scripts/demo.sh` still passed. Liveness and readiness stayed `200`, full health reported `503`, and 4 events waited as `PENDING`, with later events of the payment held behind the first.

### 4. Not verified yet
- Building the Docker image and starting `docker-compose.prod.yml`, including the `https` and `monitoring` profiles. The CI `docker` job covers the image and the main stack, not the two profiles.

### 3. Web app in Chrome
- A script opened every page at 1440 px and 390 px, in both themes: landing, live demo, create, checkout, refund, ledger, API keys, command palette, wrong password, admin platform page and Swagger UI. No script errors, no blocked files, no sideways scrolling.
- Failure lab results: six identical requests gave one payment; five competing refunds gave one `201` and four `409`; five deliveries of a webhook gave one ledger credit; a forged webhook got `401`; another merchant got `404`.
- The first run hit the limit of 60 requests per minute through normal clicking, so the default is now 240.
- The four changes suggested under "Break it yourself" in `docs/CODE_SNIPPETS.md` were made in a copy of the project. Each one failed the test named there.
