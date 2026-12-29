# Progress Diary

## Step 1: Check Java installation
- **What we did:** Checked the empty project folder and ran `java -version` in the terminal to confirm Java 21 is installed.
- **What I learned:** Java is the programming language we use for our backend, and the terminal is a text window for running commands.
- **What is next:** Check if Docker is installed, or create the starting Spring Boot project.

## Step 2: Create the starter Spring Boot project
- **What we did:** Created a starter project on Spring Initializr (`start.spring.io`) with Java 21, Maven, and Spring Web, and moved the files into the main project folder.
- **What I learned:** Spring Initializr builds a ready-to-use folder template, and Maven is the helper tool that manages dependencies (extra toolboxes like Spring Web).
- **What is next:** Look at `pom.xml` (and check the version/name) and run the starter app for the first time.

## Step 3: Run the Spring Boot app for the first time
- **What we did:** Fixed `JAVA_HOME` to point to `C:\Program Files\Java\jdk-21.0.12.1` and ran `.\mvnw.cmd spring-boot:run`. The app started on port `8080`.
- **What I learned:** `JAVA_HOME` tells tools like Maven where Java lives, and a web server listens on a port (like `8080`) for requests.
- **What is next:** Read `DemoApplication.java` line by line and create our first tiny web endpoint.

## Step 4: Understand `DemoApplication.java`
- **What we did:** Opened `DemoApplication.java` and read all 13 lines in plain English.
- **What I learned:** `package` is the code's folder address, `import` borrows tools, `@SpringBootApplication` turns on Spring Boot's setup, and `main` is the Start button.
- **What is next:** Create our first tiny web endpoint (a `/health` URL) so our backend can answer a real request.

## Step 5: Create `HealthController.java` and fix IntelliJ Maven sync
- **What we did:** Created `HealthController.java` with a `/health` endpoint, set IntelliJ's SDK to Java 21, and switched IntelliJ's Maven home path to Bundled Maven so it reads `pom.xml` cleanly.
- **What I learned:** A controller (`@RestController`) handles web requests, and `@GetMapping("/health")` connects the `/health` URL to a Java method.
- **What is next:** Start the app and open `http://localhost:8080/health` in the browser to see our backend respond.

## Step 6: Test the `/health` endpoint in the browser
- **What we did:** Restarted the Spring Boot app with `.\mvnw.cmd spring-boot:run` and visited `http://localhost:8080/health` in the browser.
- **What I learned:** `localhost` means our own computer, and our backend now receives real web requests on port `8080` and sends back `"Payment backend is running!"`.
- **What is next:** Check if Docker is installed so we can run a PostgreSQL database to store payments safely.

## Step 7: Check Docker installation
- **What we did:** Ran `docker --version` in the terminal and saw Docker `29.9.3` is installed.
- **What I learned:** A database (like PostgreSQL) saves payment records permanently, and Docker runs programs inside neat boxes called containers so we do not have to install PostgreSQL manually.
- **What is next:** Make sure Docker is running and start a PostgreSQL database container using Docker.

## Step 8: Create `docker-compose.yml` for PostgreSQL
- **What we did:** Created `docker-compose.yml` in the main project folder with settings for PostgreSQL 16 (`payments_db`, `payments_user`, `payments_password`, port `5432`, and a storage volume).
- **What I learned:** `docker-compose.yml` acts like a recipe card for Docker, and a volume keeps database data safe even when the container restarts.
- **What is next:** Start the PostgreSQL container using `docker compose up -d`.

## Step 9: Start PostgreSQL with Docker
- **What we did:** Ran `docker compose up -d`. Docker downloaded `postgres:16`, created the `payments-platform_postgres_data` volume, and started the `payments-postgres` container.
- **What I learned:** A Docker volume acts like a safe storage locker outside the container, and `-d` runs the container quietly in the background.
- **What is next:** Add Spring Data JPA and PostgreSQL Driver to `pom.xml` so our Spring Boot app can talk to PostgreSQL.

## Step 10: Add Spring Data JPA and PostgreSQL Driver to `pom.xml`
- **What we did:** Added `spring-boot-starter-data-jpa` and `postgresql` to `pom.xml` and reloaded Maven in IntelliJ.
- **What I learned:** Spring Data JPA translates Java objects to database tables, and the PostgreSQL driver connects Java to PostgreSQL.
- **What is next:** Add the PostgreSQL address, username, and password to `application.properties` and verify the app connects to PostgreSQL.

## Step 11: Configure PostgreSQL connection in `application.properties`
- **What we did:** Added the database URL (`jdbc:postgresql://localhost:5432/payments_db`), username, password, and JPA/Hibernate settings to `src/main/resources/application.properties`.
- **What I learned:** `application.properties` is the app's settings notebook, and `ddl-auto=update` lets Hibernate build tables from our Java code.
- **What is next:** Run the Spring Boot app to verify it connects to our Docker PostgreSQL database cleanly.

## Step 12: Connect Spring Boot to PostgreSQL in Docker
- **What we did:** Moved Docker PostgreSQL's port to `5433` (avoiding a clash with Windows PostgreSQL on `5432`), set the app's default timezone to `UTC` in `DemoApplication.java`, and ran the app.
- **What I learned:** Two databases cannot share the same port (`5432`), and `HikariPool-1 - Start completed` confirms Spring Boot connected to PostgreSQL `16.16`.
- **What is next:** Create our `PaymentStatus` list (`CREATED`, `PROCESSING`, `SUCCEEDED`, `FAILED`) and our `Payment` database table class.

## Step 13: Create `PaymentStatus.java` enum
- **What we did:** Created `PaymentStatus.java` with the four allowed statuses: `CREATED`, `PROCESSING`, `SUCCEEDED`, and `FAILED`.
- **What I learned:** An `enum` is a fixed list of allowed choices so typos or invalid statuses cannot happen.
- **What is next:** Create `Payment.java` so PostgreSQL builds a `payments` table to store each payment.

## Step 14: Create `Payment.java` entity
- **What we did:** Created `Payment.java` with `id` (UUID), `amount` (in smallest currency units like cents/paise), `currency` (3-letter code), `status` (`PaymentStatus`), `createdAt`, and `updatedAt`, and verified it compiles with `.\mvnw.cmd compile`.
- **What I learned:** `@Entity` and `@Table(name = "payments")` tell Hibernate to turn this Java class into a database table, `@Enumerated(EnumType.STRING)` stores status names as readable text, and `@PrePersist`/`@PreUpdate` automatically stamp creation and update times.
- **What is next:** Start Docker PostgreSQL (`docker compose up -d`) and run the app to see Hibernate create the `payments` table, or create `PaymentRepository.java` to save and fetch payments.

## Step 15: Create `PaymentRepository.java` and auto-create `payments` table
- **What we did:** Updated `PaymentRepository.java` to `interface PaymentRepository extends JpaRepository<Payment, UUID>`, ran the Spring Boot app in IntelliJ, and verified in PostgreSQL (`\d payments`) that Hibernate created the `payments` table.
- **What I learned:** A Spring Data JPA `Repository` is just an interface—Spring builds the SQL implementation automatically at startup, and Hibernate (`ddl-auto=update`) translated `Payment.java` into a real PostgreSQL table with a primary key and status check constraint.
- **What is next:** Create our first payment API endpoints (`POST /payments` to save a payment and `GET /payments` / `GET /payments/{id}` to read payments from PostgreSQL).

## Step 16: Create `CreatePaymentRequest.java` and `PaymentController.java`
- **What we did:** Created `CreatePaymentRequest.java` (a Java `record` for `amount` and `currency`) and `PaymentController.java` with `POST /payments`, `GET /payments`, and `GET /payments/{id}`, and verified compilation with `.\mvnw.cmd compile`.
- **What I learned:** A request DTO (`CreatePaymentRequest`) keeps callers from setting internal fields like `id` or `status`, `@RequestBody` reads JSON into Java, `@PathVariable` reads the `{id}` from the URL, and `ResponseStatusException` returns clean `400` / `404` HTTP errors.
- **What is next:** Restart the Spring Boot app and test `POST /payments` and `GET /payments` to save and read a real payment in PostgreSQL.

## Step 17: Save and inspect a real payment in PostgreSQL
- **What we did:** Sent a `POST /payments` request (`amount: 250`, `currency: "INR"`) and confirmed the saved row (`0eb69a4a-06f4-4de8-bed7-69acf66349eb`, status `CREATED`) directly in PostgreSQL using `psql`.
- **What I learned:** Our full flow works end to end—JSON hits `PaymentController`, Hibernate writes a row into the `payments` table in PostgreSQL with an auto-generated UUID and UTC timestamps, and `psql` lets us inspect the stored data.
- **What is next:** Create `PaymentService.java` to handle payment processing and status transitions (`CREATED` -> `PROCESSING` -> `SUCCEEDED` / `FAILED`).

## Step 18: Create `PaymentService.java` and add payment processing
- **What we did:** Created `PaymentService.java` with validation, read methods, and `processPayment` (`CREATED` -> `PROCESSING` -> `SUCCEEDED` / `FAILED`), updated `PaymentController.java` to delegate to `PaymentService` and expose `POST /payments/{id}/process`, and verified compilation with `.\mvnw.cmd compile`.
- **What I learned:** A `@Service` class keeps business rules (like only allowing `CREATED` payments to be processed and returning `409 Conflict` otherwise) separate from HTTP routing in `@RestController`, and `@Transactional` wraps database updates safely.
- **What is next:** Add idempotency key support (`Idempotency-Key` header on `POST /payments`) so network retries never create duplicate payments.

## Step 19: Phase 1 — Modular Monolith, Validation, Error Handling & Concurrency Hardening
- **What we did:**
  - Reorganized `com.payments.demo` into domain modules: `common.api` (`HealthController`, `ApiError`, `GlobalExceptionHandler`), `common.exception` (`ResourceNotFoundException`, `InvalidPaymentStateException`, `IdempotencyConflictException`), and `payment.{api,domain,service}`.
  - Added `spring-boot-starter-validation` with Jakarta Bean Validation on `CreatePaymentRequest` and added `PaymentResponse` / `CreatePaymentResult` DTOs (`201 Created` + `Location` on new payments, `200 OK` on idempotent replay), plus optional `?status=` filtering on `GET /payments`.
  - Hardened `PaymentStatus` transitions (`canTransitionTo` + `Payment.transitionTo`), added `@Version` optimistic locking and a `status` index via `V3__add_payment_version_and_status_index.sql`, and made `PaymentService.createPayment` concurrency-safe on `DataIntegrityViolationException` using `TransactionOperations`.
  - Added `PaymentTest`, `PaymentServiceTest`, `PaymentControllerTest` (`17/17` passing), and `PaymentIntegrationTest` (`@SpringBootTest` + Testcontainers).
- **What I learned:** Separating API DTOs, domain state-machine rules, and `@RestControllerAdvice` error mapping keeps controllers thin; handling unique-key races outside a rolled-back transaction prevents PostgreSQL aborted-transaction errors.
- **What is next:** Start Docker Desktop to run the full Testcontainers suite (`.\mvnw.cmd test`) including `PaymentIntegrationTest` and `DemoApplicationTests`, then move on to the next domain module (e.g., `merchant` or `refund`).

## Step 20: Align Phase 1 with `/api/v1`, Pagination, 6-State Machine & Complete 3-Layer Verification
- **What we did:**
  - Added `V4__expand_payment_status_check.sql` and expanded `PaymentStatus` to 6 states (`CREATED`, `PROCESSING`, `SUCCEEDED`, `FAILED`, `PARTIALLY_REFUNDED`, `REFUNDED`).
  - Updated `PaymentController` to `/api/v1/payments` and added `Pageable` + `?status=` filtering via `PaymentRepository` and `PaymentService`.
  - Updated `PaymentTest` to test all 36 `(from, to)` state pairs, updated `PaymentServiceTest`, `PaymentControllerTest`, and `PaymentIntegrationTest`, and ran all 53 tests (`.\mvnw.cmd test`), manual `Invoke-WebRequest`/`psql` checks, and break-it checks, recording observed outputs in `TESTING.md`.
- **What I learned:** Parameterized exhaustive tests catch illegal state-machine transitions across every enum pair, and Flyway check-constraint migrations (`V4`) keep PostgreSQL constraints aligned with domain enums under `ddl-auto: validate`.
- **What is next:** Add `README.md` (with Phase 0 & Phase 1 checked off) if not yet committed, then start **Phase 2: Security** (`merchant` / JWT, hashed API keys, roles, rate limiting, and append-only audit log).

## Step 21: Phase 2 — Security, Merchant Isolation, Redis Rate Limiting & Append-Only Audit Log
- **What we did:**
  - Added `spring-boot-starter-security`, `spring-boot-starter-data-redis`, `jjwt`, and `spring-boot-starter-security-test` in `pom.xml`.
  - Added Flyway migrations `V5` (`merchants`, `api_keys`), `V6` (`payments.merchant_id` + per-merchant partial unique idempotency index), and `V7` (`audit_logs` + `prevent_audit_log_mutation()` trigger).
  - Built `merchant` (`AuthController`, `ApiKeyController`, `MerchantAuthService`, `ApiKeyHasher`), `audit` (`AuditService`, `AuditLogController`), and `common.security` (`SecurityConfig`, `JwtService`, `JwtAndApiKeyAuthenticationFilter`, `FixedWindowRedisRateLimiter`, `RateLimitFilter`).
  - Scoped all `PaymentService` / `PaymentRepository` operations to `merchantId` with transactional `AuditService.record(...)` writes.
  - Verified all 57 tests (`.\mvnw.cmd test` with Testcontainers Postgres 16 + Redis 7), live API/DB checks, and break-it checks (`401`, `403`, cross-tenant `404`, `429`, revoked key, DB trigger rejection) in `TESTING.md`.
- **What I learned:** Combining `JwtAndApiKeyAuthenticationFilter`, `ObjectProvider`-injected Redis Lua rate limiting, composite per-merchant unique constraints, and `Propagation.MANDATORY` audit writes enforces authentication, tenant isolation, and tamper-evident auditing end to end.
- **What is next:** Commit & push Phase 2 (and optionally add `README.md`), then start **Phase 3: Gateway Adapter & Webhooks** (signature verification and raw event storage).

## Step 22: Phase 3 — Gateway Adapter, Raw Webhooks & HMAC Verification
- **What we did:**
  - Fixed the accidental line-1 prefix typo in `V6__add_merchant_id_to_payments.sql` and added `V8__add_gateway_and_webhook_events.sql` (`payments.gateway`, `payments.gateway_order_id`, partial unique index, and `webhook_events` with `(gateway, event_id)` deduplication).
  - Built outbound `payment.gateway` port (`PaymentGateway`, `GatewayOrderRequest`, `GatewayOrderResult`, `MockGatewayAdapter`) and `PaymentService.initiatePayment` / `POST /api/v1/payments/{id}/initiate` calling the gateway outside any DB transaction.
  - Built `webhook` module (`WebhookSignatureVerifier` using constant-time `HmacSHA256` over the raw request body, `WebhookEvent`, `WebhookEventRepository`, `WebhookService`, `WebhookController` at `POST /api/v1/webhooks/{gateway}`) and allowed `POST /api/v1/webhooks/**` in `SecurityConfig`.
  - Fixed `PaymentIntegrationTest`'s hardcoded migration count and added `WebhookSignatureVerifierTest`, `WebhookServiceTest`, `WebhookControllerTest`, `WebhookIntegrationTest`, and `PaymentServiceTest` initiate tests (`72/72` passing), plus live manual & break-it checks in `TESTING.md`.
- **What I learned:** External gateway calls must run outside DB transactions; HMAC signatures must be verified over the untouched raw request body using `MessageDigest.isEqual`; storing raw `WebhookEvent` rows in a separate transaction preserves failure diagnostics even if payment state transitions are rejected.
- **What is next:** Commit & push Phase 3, then start **Phase 4: Reliability** (transactional outbox, Kafka producer/consumer retries & DLQ, Resilience4j circuit breaker, ShedLock, and concurrency tests).

## Step 23: Phase 4 (Part 1) — Transactional Outbox & Kafka Publisher
- **What we did:**
  - Added `spring-boot-starter-kafka`, `spring-boot-starter-kafka-test`, and `testcontainers-kafka` to `pom.xml`, configured idempotent Kafka producer settings (`acks: all`, `enable.idempotence: true`, `max.block.ms: 2000`) and `app.outbox.*` in `application.yml`, and disabled background polling by default in `src/test/resources/application.properties` (`app.outbox.relay-enabled=false`).
  - Added `V9__create_outbox_events_table.sql` with a partial index on `PENDING` rows (`idx_outbox_events_pending`).
  - Built `outbox` module (`OutboxEventStatus`, `OutboxEvent` with exponential backoff, `OutboxEventRepository`, `OutboxService` with `Propagation.MANDATORY`, and `OutboxRelay` publishing keyed by `aggregateId` to `payment.events`).
  - Wired `OutboxService.enqueue(...)` atomically into `PaymentService` (`PAYMENT_CREATED`, `PAYMENT_INITIATED`, `PAYMENT_PROCESSED`) and `WebhookService` (`PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`).
  - Added `OutboxRelayTest` (2 unit tests) and `OutboxKafkaIntegrationTest` (Testcontainers Postgres + Redis + `apache/kafka:3.9.0`), passing all `75/75` tests (`.\mvnw.cmd test`).
- **What I learned:** Never call Kafka directly inside a business method (dual-write problem); writing an outbox row in the same DB transaction (`Propagation.MANDATORY`) and relaying with `aggregateId` as the Kafka partition key guarantees zero lost events and strict per-payment message ordering.
- **What is next:** Start **Day 2 (Phase 4 Part 2)**: Kafka consumer retries + Dead-Letter Topic (`payment.events.DLT`), Resilience4j circuit breaker, ShedLock, multi-threaded concurrency tests, and Kafka-down break-it verification.

## Step 24: Phase 4 (Part 2) — Consumer Retries & DLT, Circuit Breaker, ShedLock & Concurrency Tests
- **What we did:**
  - Added `resilience4j-spring-boot4` (`2.4.0`), `spring-boot-starter-aspectj`, and `shedlock-spring` / `shedlock-provider-jdbc-template` (`7.9.0`) to `pom.xml`, plus `V10__create_shedlock_table.sql`.
  - Built Kafka consumer reliability in `outbox.consumer` (`PaymentEventEnvelope`, `InvalidEventPayloadException`, `PaymentEventProcessor`, `KafkaConsumerConfig` declaring `payment.events` / `payment.events.DLT` and `DefaultErrorHandler` with `FixedBackOff` + `DeadLetterPublishingRecoverer`, and `PaymentEventConsumer`).
  - Added `ResilientPaymentGateway` (`@Primary` wrapper around `MockGatewayAdapter` with `@CircuitBreaker(name = "paymentGateway")`), `GatewayUnavailableException`, `503 Service Unavailable` mapping in `GlobalExceptionHandler`, and Actuator circuit breaker health reporting.
  - Added `ShedLockConfig` (`JdbcTemplateLockProvider.usingDbTime()`) and guarded `OutboxRelay.pollAndPublish()` with `@SchedulerLock(name = "outbox_relay_publish")`.
  - Added `PaymentEventConsumerTest`, `PaymentEventConsumerIntegrationTest`, `GatewayCircuitBreakerIntegrationTest`, `ShedLockIntegrationTest`, `ConcurrencyIntegrationTest`, and `PaymentControllerTest` `503` coverage (`85/85` passing in `.\mvnw.cmd test`), plus live Docker Compose & Kafka-down break-it verification in `TESTING.md`.
- **What I learned:** Wrapping `PaymentGateway` with a `@Primary` Resilience4j decorator keeps `PaymentService` unit tests clean while failing fast (`503`) during gateway outages; separating `DefaultErrorHandler` non-retryable payload exceptions from transient retries routes poison pills directly to `.DLT`; and ShedLock on a `void` `@Scheduled` wrapper avoids proxy unboxing errors when a lock is skipped.
- **What is next:** Start **Phase 5: Refunds & Ledger** (double-entry accounting, partial/full refunds, `PARTIALLY_REFUNDED`/`REFUNDED` transitions, and reconciliation).

## Step 25: Phase 5 — Refunds, Double-Entry Ledger & Reconciliation
- **What we did:** Added the ledger (`V11`), partial and full refunds (`V12`), and the reconciliation report. A lost gateway reply keeps the refund `PENDING`.
- **What I learned:** Balances are safest when calculated from immutable debit and credit lines, and a timeout does not mean failure.
- **What is next:** Review everything built so far before deploying.

## Step 26: Phase 6 — Review, Recovery & Observability
- **What we did:**
  - Wrote `HardeningIntegrationTest` first. All 13 tests failed on the Phase 5 code, which proved the bugs, and pass after the fixes.
  - Fixed overlapping refunds, lost webhooks, database connections held during gateway calls, outbox ordering, and several inputs that caused a `500`.
  - Added recovery jobs (`V13`), admin endpoints, the bootstrap admin, Prometheus metrics, request IDs and Swagger UI.
- **What I learned:** Defaults matter (`open-in-view` broke a design rule without any error), and storing work before doing it only helps if something later finishes it.
- **What is next:** Package the application for deployment.

## Step 27: Phase 7 — Deployment
- **What we did:** Added the `Dockerfile`, `docker-compose.prod.yml`, the `prod` profile, a CI job that starts the whole stack, `scripts/demo.sh`, `docs/DEPLOYMENT.md`, `README.md` and `docs/COMPLETE_GUIDE.md`.
- **What I learned:** The same jar runs everywhere; only environment variables change.
- **What is next:** Push, check that CI passes, and deploy with `docs/DEPLOYMENT.md`.

## Step 28: Phase 8 — Web App & Code Notes
- **What we did:** Added the web app with its failure lab, the endpoints it needs (`/trace`, `/summary`, `/sandbox`), and `docs/CODE_SNIPPETS.md`. Raised the default rate limit from 60 to 240 requests per minute.
- **What I learned:** Using your own API shows what is missing. The first complete click-through ran into our own rate limit.
- **What is next:** Push, check that CI passes, and deploy with `docs/DEPLOYMENT.md`.
