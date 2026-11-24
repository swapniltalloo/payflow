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
  - Fixed `KAFKA_ADVERTISED_LISTENERS` (`PLAINTEXT://localhost:9092,CONTROLLER://payments-kafka:9093`) for `payments-kafka` (`apache/kafka:3.9.0`) and reported completed by the user (paste `docker compose ps` showing all three `(healthy)` here).

### 3. Break it on purpose
- **Check A — Database outage detection (`docker compose stop postgres`):**
  - Stop Postgres, call `curl.exe http://localhost:8080/actuator/health`, verify HTTP `503` with `"status":"DOWN"` (`"db":{"status":"DOWN"}`), then run `docker compose start postgres` and verify `/actuator/health` recovers to `200` (`"status":"UP"`).
  - **Result:** *(User reported completed locally — paste observed `503`/`DOWN` and recovery output here)*
- **Check B — Schema mismatch guard (`ddl-auto: validate`):**
  - Earlier mismatched schema / unapplied `idempotency_key` check demonstrated that `ddl-auto: validate` catches entity-vs-database drift at startup unless Flyway applies the matching migration (`V2__add_idempotency_key.sql`).
