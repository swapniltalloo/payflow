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
