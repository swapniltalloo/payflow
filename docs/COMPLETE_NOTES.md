# PayFlow — Complete Study Notes (Foundations Through Phase 0)

> These notes stop at Phase 0. The full guide to the finished project is [COMPLETE_GUIDE.md](COMPLETE_GUIDE.md).

A complete reference of everything built, fixed, and learned so far in **PayFlow**—from checking Java 21 in an empty folder to a Spring Boot 4.2 + PostgreSQL + Flyway + Actuator + Docker Compose (Postgres, Redis, Kafka) + Testcontainers + GitHub Actions CI setup.

---

## 1. Big Picture: How Requests Flow Today

```text
Client / curl / Browser
   │
   ▼  HTTP (port 8080)
PaymentController / HealthController   (@RestController: routes URLs, headers, status codes)
   │
   ▼
PaymentService                         (@Service, @Transactional: validation, idempotency, state transitions)
   │
   ▼
PaymentRepository                      (Spring Data JPA interface: generates SQL queries)
   │
   ▼  JDBC + HikariCP (port 5433)
PostgreSQL 16 (Docker: payments-postgres)
   ▲
   │  Schema owned & migrated on startup by Flyway (V1, V2), validated by Hibernate (ddl-auto: validate)
```

Supporting infrastructure in Docker & CI:
- **PostgreSQL 16** (`payments-postgres`, host port `5433` -> container `5432`): persistent relational store for `payments` and `flyway_schema_history`.
- **Redis 7** (`payments-redis`, port `6379`): in-memory store with AOF persistence (`--appendonly yes`), ready for distributed idempotency locks, rate limiting, and caching in later phases.
- **Apache Kafka 3.9.0** (`payments-kafka`, port `9092`): event streaming broker in KRaft mode (no ZooKeeper), ready for transactional outbox and async events in later phases.
- **Spring Boot Actuator** (`/actuator/health`): live health probe checking PostgreSQL, disk space, liveness, and readiness.
- **Testcontainers + GitHub Actions CI**: runs `./mvnw test` against a disposable `postgres:16` container in UTC.

---

## 2. Current File Map

| File | Role |
|---|---|
| [pom.xml](pom.xml) | Maven build config: Java 21, Spring Boot `4.2.0`, WebMVC, Data JPA, PostgreSQL driver, Actuator, Flyway + `flyway-database-postgresql`, Testcontainers 2.0, and `maven-surefire-plugin` (`-Duser.timezone=UTC`). |
| [docker-compose.yml](docker-compose.yml) | Runs `postgres:16`, `redis:7-alpine`, and `apache/kafka:3.9.0` (KRaft) with persistent named volumes and `healthcheck` probes. |
| [.github/workflows/ci.yml](.github/workflows/ci.yml) | GitHub Actions workflow running `./mvnw test` on `ubuntu-latest` with JDK 21 on pushes/PRs to `main`. |
| [application.yml](src/main/resources/application.yml) | App settings (`spring.application.name: payflow`, JDBC URL on `localhost:5433`, `ddl-auto: validate`, Flyway enabled, Actuator `/actuator/health`). |
| [V1__create_payments_table.sql](src/main/resources/db/migration/V1__create_payments_table.sql) | Flyway migration `1`: creates `payments` table with `CHECK` constraint on `status`. |
| [V2__add_idempotency_key.sql](src/main/resources/db/migration/V2__add_idempotency_key.sql) | Flyway migration `2`: adds `idempotency_key VARCHAR(255) UNIQUE` to `payments`. |
| [DemoApplication.java](src/main/java/com/payments/demo/DemoApplication.java) | App entry point (`@SpringBootApplication`), sets JVM default timezone to `UTC` in `main`. |
| [HealthController.java](src/main/java/com/payments/demo/HealthController.java) | First learning endpoint `GET /health` returning `"Payment backend is running!"`. |
| [PaymentStatus.java](src/main/java/com/payments/demo/PaymentStatus.java) | `enum` restricting payment statuses to `CREATED`, `PROCESSING`, `SUCCEEDED`, `FAILED`. |
| [Payment.java](src/main/java/com/payments/demo/Payment.java) | JPA `@Entity` mapped to `payments`, storing `amount` as integer minor units (`Long`), `UUID` ID, `idempotencyKey`, and `@PrePersist`/`@PreUpdate` UTC timestamps. |
| [PaymentRepository.java](src/main/java/com/payments/demo/PaymentRepository.java) | `JpaRepository<Payment, UUID>` plus derived query `findByIdempotencyKey(String)`. |
| [CreatePaymentRequest.java](src/main/java/com/payments/demo/CreatePaymentRequest.java) | Java `record` DTO (`amount`, `currency`) preventing callers from setting internal fields (`id`, `status`, timestamps). |
| [PaymentService.java](src/main/java/com/payments/demo/PaymentService.java) | Business logic: input validation, currency uppercasing, idempotency check, and `processPayment` state transition guard (`CREATED` only). |
| [PaymentController.java](src/main/java/com/payments/demo/PaymentController.java) | REST API under `/payments`: `POST /payments` (with optional `Idempotency-Key` header), `GET /payments`, `GET /payments/{id}`, `POST /payments/{id}/process`. |
| [DemoApplicationTests.java](src/test/java/com/payments/demo/DemoApplicationTests.java) | `@SpringBootTest` + `@Testcontainers` integration test booting against `PostgreSQLContainer("postgres:16")` via `@ServiceConnection` in `UTC`. |
| [PROGRESS.md](PROGRESS.md) | Step-by-step diary from Step 1 to Step 18. |
| [DECISIONS.md](DECISIONS.md) | Architecture Decision Records (ADR-001 through ADR-006). |
| [LEARNING_NOTES.md](LEARNING_NOTES.md) | Concise concept notes for Phase 0. |
| [TESTING.md](../TESTING.md) | Verification log across automated tests, manual proofs, and break-it checks. |

---

## 3. Chronological Journey: What We Did & Why

### Part A — Initial Setup & First Endpoint (Steps 1–6)
1. **Verified Java 21 (`jdk-21.0.12.1`)**
   - **What:** Checked `java -version` and fixed `JAVA_HOME` in the terminal.
   - **Why:** Spring Boot 4.x requires Java 17+, and Maven (`mvnw.cmd`) uses `JAVA_HOME` to find the exact JDK compiler rather than guessing from PATH.
2. **Generated the Spring Boot starter project (`pom.xml`, `mvnw.cmd`, `DemoApplication.java`)**
   - **What:** Created a Maven + Java 21 + Spring Web starter from Spring Initializr.
   - **Why:** Gives a standard, reproducible build layout and Maven Wrapper (`mvnw.cmd`) so everyone and CI run the exact same Maven version without installing Maven globally.
3. **Created `HealthController.java` (`GET /health`) & configured IntelliJ**
   - **What:** Added `@RestController` + `@GetMapping("/health")`, pointed IntelliJ's SDK to Java 21, and switched IntelliJ Maven home to Bundled Maven.
   - **Why:** Verified the embedded Tomcat web server boots on port `8080`, handles real HTTP requests, and syncs dependencies cleanly in the IDE before adding database complexity.

### Part B — Docker & PostgreSQL Persistence (Steps 7–15)
4. **Set up PostgreSQL 16 in `docker-compose.yml` (`payments-postgres`)**
   - **What:** Ran `postgres:16` in Docker with credentials (`payments_db`, `payments_user`), a named volume (`postgres_data`), and host port `5433:5432`.
   - **Why:** Docker isolates Postgres cleanly so there is no messy manual database install; the named volume preserves data across container restarts; port `5433` avoids colliding with an existing local Windows Postgres on `5432`.
5. **Connected Spring Boot to PostgreSQL (`spring-boot-starter-data-jpa` + `postgresql`)**
   - **What:** Added JPA + Postgres driver dependencies and set `TimeZone.setDefault(TimeZone.getTimeZone("UTC"))` in `DemoApplication.main`.
   - **Why:** JPA/Hibernate translates Java objects to SQL without manual JDBC boilerplate, and forcing `UTC` prevents Windows's legacy `Asia/Calcutta` timezone ID from being rejected by PostgreSQL 16 (and keeps all financial timestamps unambiguous).
6. **Created `PaymentStatus` enum, `Payment` entity & `PaymentRepository`**
   - **What:** Defined `CREATED`, `PROCESSING`, `SUCCEEDED`, `FAILED` in `PaymentStatus`; created `Payment` (`UUID` ID, `Long amount`, 3-char `currency`, `EnumType.STRING` status, `@PrePersist`/`@PreUpdate` timestamps); created `PaymentRepository extends JpaRepository<Payment, UUID>`; inspected `\d payments` in `psql`.
   - **Why:** Using an `enum` + `EnumType.STRING` prevents invalid status typos and avoids fragile ordinal numbers; `Long` minor units prevent floating-point rounding bugs; `UUID` avoids predictable sequential payment IDs; `JpaRepository` generates standard CRUD queries automatically.

### Part C — REST API, Service Layer & Idempotency (Steps 16–19)
7. **Built initial REST endpoints (`CreatePaymentRequest` + `PaymentController`)**
   - **What:** Added `POST /payments` (`201 Created`), `GET /payments`, and `GET /payments/{id}`, then saved and inspected a real payment (`250 INR`, `CREATED`) in PostgreSQL.
   - **Why:** Using `CreatePaymentRequest` (a Java `record`) instead of accepting `Payment` directly stops callers from forging `id`, `status`, or timestamps; testing end-to-end in `psql` proved HTTP → Java → PostgreSQL persistence worked.
8. **Extracted `PaymentService` & added `POST /payments/{id}/process`**
   - **What:** Moved validation and business logic into `@Service` + `@Transactional` `PaymentService` and added `processPayment` (`CREATED` → `PROCESSING` → `SUCCEEDED` or `FAILED`, throwing `409 Conflict` if not `CREATED`).
   - **Why:** Controllers should only handle HTTP concerns (paths, headers, status codes), while `@Service` enforces business invariants and `@Transactional` guarantees database writes succeed or roll back atomically. Blocking re-processing of non-`CREATED` payments prevents double-charging.
9. **Added `Idempotency-Key` support**
   - **What:** Added `idempotencyKey` (`@Column(unique = true)`) to `Payment`, `findByIdempotencyKey` to `PaymentRepository`, and `@RequestHeader(value = "Idempotency-Key", required = false)` in `PaymentController` / `PaymentService`.
   - **Why:** Network drops and client double-clicks cause retries of `POST /payments`. Returning the original payment when the same key + payload is retried (and rejecting with `409 Conflict` if the payload differs) enforces exactly-once payment creation.

### Part D — Phase 0 Foundations Alignment (PayFlow README)
10. **Switched to `application.yml`, Actuator & Flyway (`ddl-auto: validate`)**
    - **What:** Added `spring-boot-starter-actuator`, `spring-boot-starter-flyway`, and `flyway-database-postgresql`; replaced `application.properties` with `application.yml` (`ddl-auto: validate`); created `V1__create_payments_table.sql` and `V2__add_idempotency_key.sql`; ran `mvnw clean` to remove stale `target/classes/application.properties`; verified `flyway_schema_history` and `/actuator/health` (`200 UP`).
    - **Why:** `ddl-auto: update` is unsafe for real databases because Hibernate cannot manage controlled migrations or history. Letting Flyway own versioned SQL migrations (never editing applied files—adding `V2` instead of changing `V1`) while Hibernate runs `validate` guarantees reproducible, drift-free schemas. Actuator `/actuator/health` gives Docker, Kubernetes, and load balancers a real dependency check (`db: UP`).
11. **Added Redis and Kafka (KRaft) to `docker-compose.yml` with healthchecks**
    - **What:** Added `redis:7-alpine` (`--appendonly yes`, `redis-cli ping`) and `apache/kafka:3.9.0` (KRaft `broker,controller`, `kafka-topics.sh` probe, `kafka_data` volume), and fixed `KAFKA_ADVERTISED_LISTENERS` to include both `PLAINTEXT://localhost:9092` and `CONTROLLER://payments-kafka:9093`.
    - **Why:** Later PayFlow phases need Redis (fast idempotency locks, rate limiting) and Kafka (transactional outbox & async retries). Using KRaft eliminates ZooKeeper overhead; healthchecks ensure `docker compose ps` only reports `(healthy)` when services truly accept requests; advertising both listeners avoids Kafka's `0.0.0.0` startup crash.
12. **Added Testcontainers 2.0, UTC test config, GitHub Actions CI & Phase 0 docs**
    - **What:** Added `spring-boot-testcontainers`, `testcontainers-junit-jupiter`, and `testcontainers-postgresql` to `pom.xml`; updated `DemoApplicationTests` with `@Testcontainers` + `@ServiceConnection` `PostgreSQLContainer("postgres:16")`; configured `-Duser.timezone=UTC` in `maven-surefire-plugin` + a `static` block in `DemoApplicationTests`; created `.github/workflows/ci.yml`, `TESTING.md`, `docs/DECISIONS.md`, and `docs/LEARNING_NOTES.md`.
    - **Why:** Tests must run against real PostgreSQL 16 (not H2) without touching your dev database on port `5433`, and must pass identically on CI (`ubuntu-latest`). Setting `UTC` in Surefire + the test `static` block fixes the `Asia/Calcutta` crash caused by JUnit skipping `DemoApplication.main`. CI + `TESTING.md` + ADRs enforce PayFlow's rule that every phase is verified by automated tests, manual proof, and break-it checks.

---

## 4. Core Concepts Explained in Detail

### Java & Spring Boot Basics
- **Package & Module Thinking:** `package com.payments.demo;` is the code's namespace. Starting in Phase 1, we will organize by **domain module** (`payment/api`, `payment/domain`, `payment/service`, `common`) instead of flat folders.
- **Dependency Injection (Constructor Injection):** `PaymentController` asks for `PaymentService` in its constructor, and `PaymentService` asks for `PaymentRepository`. Spring creates and wires these `@Service` / `@RestController` / `Repository` beans automatically.
- **DTOs vs Entities (`CreatePaymentRequest` vs `Payment`):**
  - `Payment` is the **database entity** (`@Entity`) representing a row in PostgreSQL.
  - `CreatePaymentRequest` is a **Java `record`** (immutable data carrier) representing only what the API caller is allowed to send (`amount`, `currency`). Callers cannot forge `id`, `status`, or `createdAt`.
- **Money as Integer Minor Units (`Long` / `BIGINT`):**
  - Always store `49900` for INR `499.00` (or `1000` for USD `$10.00`), never `double` or `float`, which lose precision on base-10 decimals.
- **HTTP Status Codes Used:**
  - `200 OK` — read or process succeeded.
  - `201 Created` — new payment resource created (`@ResponseStatus(HttpStatus.CREATED)`).
  - `400 Bad Request` — invalid `amount` (`<= 0` or `null`) or non-3-letter `currency`.
  - `404 Not Found` — no payment exists for that `UUID`.
  - `409 Conflict` — invalid state transition (processing a non-`CREATED` payment) or reusing an `Idempotency-Key` with different payment details.
- **`@Transactional`:** Wraps a service method in one database transaction—either all writes inside succeed together, or all roll back if an exception is thrown. `@Transactional(readOnly = true)` hints Hibernate/Postgres not to track dirty writes for read queries.

### JPA, Hibernate & Flyway
- **Spring Data JPA (`JpaRepository<Payment, UUID>`):** Declaring an interface gives you `save`, `findById`, `findAll`, `deleteById`, and derived queries like `findByIdempotencyKey(...)` without writing boilerplate SQL.
- **JPA Annotations on `Payment`:**
  - `@Entity` + `@Table(name = "payments")`: maps class to table `payments`.
  - `@Id` + `@GeneratedValue(strategy = GenerationType.UUID)`: auto-generates random UUIDs (harder to guess than `1, 2, 3`).
  - `@Enumerated(EnumType.STRING)`: saves `"CREATED"` instead of ordinal `0`, so adding/reordering enum values later doesn't corrupt old rows.
  - `@PrePersist` / `@PreUpdate`: lifecycle hooks that stamp `createdAt` and `updatedAt` in UTC before `INSERT`/`UPDATE`.
- **Flyway vs `ddl-auto: update`:**
  - `ddl-auto: update` is only for quick prototyping; it cannot safely rename columns or enforce controlled rollouts.
  - With `ddl-auto: validate` + Flyway, **SQL files (`V1__...`, `V2__...`) own the schema**. Flyway runs migrations in order, records checksums in `flyway_schema_history`, and **never edits already-applied files**. Hibernate only verifies that `@Entity` fields match PostgreSQL on startup.

### Infrastructure, Testing & Pitfalls Solved
- **YAML vs `.properties` precedence:** YAML requires spaces for indentation and only parses inside `.yml`/`.yaml`. Even after deleting `src/main/resources/application.properties`, a stale `target/classes/application.properties` overrode `application.yml` until `mvnw clean` wiped `target/`.
- **Timezone (`UTC` vs `Asia/Calcutta`):** `DemoApplication.main` runs in production, **not** during JUnit tests. Tests needed `-Duser.timezone=UTC` in `maven-surefire-plugin` (for Maven/CI) plus a `static` initializer in `DemoApplicationTests` (for IDE test runs).
- **Docker Compose Healthchecks:** `Up` means a process started; `(healthy)` means `pg_isready`, `redis-cli ping`, or `kafka-topics.sh` actually succeeded.
- **Kafka KRaft `KAFKA_ADVERTISED_LISTENERS`:** In combined `broker,controller` KRaft mode (`apache/kafka:3.9.0`), both `PLAINTEXT` and `CONTROLLER` listeners must have routable advertised addresses (`PLAINTEXT://localhost:9092,CONTROLLER://payments-kafka:9093`), otherwise Kafka falls back to `0.0.0.0` from `KAFKA_LISTENERS` and refuses to boot.
- **Testcontainers 2.0 (Spring Boot 4.2):** Uses `testcontainers-postgresql` and `org.testcontainers.postgresql.PostgreSQLContainer` (non-generic) with `@ServiceConnection`, which automatically wires a temporary Docker Postgres into Spring Boot without touching your dev database on port `5433`.

---

## 5. Useful Commands Cheat Sheet

```powershell
# Start Postgres, Redis, and Kafka and check health
docker compose up -d
docker compose ps

# View logs or inspect a service
docker compose logs kafka
docker exec -it payments-postgres psql -U payments_user -d payments_db

# Common psql commands inside payments_db=#
#   \dt
#   \d payments
#   SELECT version, description, success FROM flyway_schema_history;
#   SELECT * FROM payments;

# Simulate a Postgres failure and recovery
docker compose stop postgres
docker compose start postgres

# Clean build, run tests (Testcontainers), and run app
.\mvnw.cmd clean test
.\mvnw.cmd spring-boot:run

# Check Actuator health
curl.exe http://localhost:8080/actuator/health
```
