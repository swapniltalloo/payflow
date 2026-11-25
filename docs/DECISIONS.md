# Architecture Decisions

## ADR-001: Modular Monolith
- **Decision:** Start PayFlow as a single deployable Spring Boot application organized by domain module (`payment`, `merchant`, `refund`, `ledger`, `webhook`, `reconciliation`, `audit`), with shared error handling in `common`.
- **Reason:** Keeps early development fast and debuggable (single database transaction boundary, no premature network hops) while keeping clean module boundaries if a module ever needs extraction.

## ADR-002: Integer Minor Units for Money
- **Decision:** Store all monetary amounts as `Long` / `BIGINT` in minor units (e.g., paise or cents: `49900` = INR 499.00).
- **Reason:** Floating-point types (`float`, `double`) cannot represent base-10 decimals accurately and cause rounding errors.

## ADR-003: Flyway Owns the Schema (`ddl-auto: validate`)
- **Decision:** Disable Hibernate schema auto-modification and manage all DDL via versioned Flyway SQL migrations under `src/main/resources/db/migration/`.
- **Reason:** Production databases require ordered, immutable, reviewable migration history (`flyway_schema_history`). Hibernate `validate` acts as a startup safety check against schema drift. Applied migrations are never edited (`V2__add_idempotency_key.sql` was added instead of editing `V1`).

## ADR-004: Kafka in KRaft Mode
- **Decision:** Run `apache/kafka:3.9.0` in single-node KRaft (`broker,controller`) mode in `docker-compose.yml`.
- **Reason:** Eliminates ZooKeeper container overhead locally while matching modern Kafka architecture.

## ADR-005: Docker PostgreSQL on Host Port `5433`
- **Decision:** Map container port `5432` to host port `5433`.
- **Reason:** Avoids port conflict with an existing local Windows PostgreSQL installation on `5432`.

## ADR-006: Explicit UTC Timezone in App and Tests
- **Decision:** Set JVM default timezone to `UTC` in `DemoApplication.main`, `maven-surefire-plugin` (`-Duser.timezone=UTC`), and `DemoApplicationTests` (`static` block).
- **Reason:** JUnit/Surefire skips `main(...)`, leaving Windows hosts in `Asia/Calcutta`, which PostgreSQL 16 rejects as an invalid `TimeZone` startup parameter.

## ADR-007: Standardized API Errors & Optimistic Locking
- **Decision:** Return a uniform `ApiError` payload from `@RestControllerAdvice` (`GlobalExceptionHandler`), expose `PaymentResponse` DTOs instead of JPA entities, and add `@Version` (`V3__add_payment_version_and_status_index.sql`) on `Payment`.
- **Reason:** Keeps error contracts consistent across validation, missing resources, and conflicts, prevents entity schema leakage, and guards against concurrent double-processing without pessimistic database locks.
