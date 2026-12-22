# Learning Notes

## Phase 0: Foundations
- **Flyway & `ddl-auto: validate`:** Flyway runs versioned SQL files (`V1__...sql`, `V2__...sql`) in order and stores checksums in `flyway_schema_history`. Never edit an already-applied migration—create a new `V<n>` file instead. Hibernate's `validate` mode checks that `@Entity` mappings match PostgreSQL without altering tables.
- **YAML vs `.properties` precedence:** Spring Boot parses indented YAML only in `.yml`/`.yaml` files, and stale `target/classes/application.properties` files can silently override `application.yml` until `mvnw clean` clears `target/`.
- **Spring Boot Actuator:** `/actuator/health` probes live dependencies (like PostgreSQL via JDBC `isValid()`), `diskSpace`, `livenessState`, and `readinessState`.
- **Docker Compose Healthchecks:** `Up` only means a container's main process started; `(healthy)` means the probe (`pg_isready`, `redis-cli ping`, `kafka-topics.sh`) succeeded.
- **Kafka KRaft Listeners:** In combined `broker,controller` mode, both `PLAINTEXT` and `CONTROLLER` listeners must have routable addresses in `KAFKA_ADVERTISED_LISTENERS` (not `0.0.0.0`).
- **Testcontainers 2.0 & `@ServiceConnection`:** In Spring Boot 4.2 / Testcontainers 2.0, PostgreSQL lives in `testcontainers-postgresql` (`org.testcontainers.postgresql.PostgreSQLContainer`, non-generic), and `@ServiceConnection` auto-wires JDBC settings so tests run against disposable containers instead of the dev DB.
- **Test JVM Timezone:** Because JUnit tests do not execute `main(...)`, `TimeZone.setDefault(...)` in `main` does not apply to tests; configuring `maven-surefire-plugin` (`-Duser.timezone=UTC`) and a test-class `static` block covers both Maven/CI and IntelliJ runs.

## Phase 1: Modular Monolith & Hardened Payment Core
- **Domain Modules (`common` + `payment`):** Splitting `api`, `service`, and `domain` under feature packages keeps HTTP DTOs (`PaymentResponse`), validation, and `@Entity` invariants cleanly separated while staying in one Spring Boot deployable.
- **`@RestControllerAdvice` & `ApiError`:** Centralizing exception mapping produces consistent JSON error payloads (`400` with `fieldErrors`, `404`, `409`) without repeating `ResponseStatusException` across services.
- **Optimistic Locking (`@Version`):** Adding a `version` column (`V3`) lets Hibernate reject concurrent updates to the same `Payment` row with `ObjectOptimisticLockingFailureException` (`409 Conflict`) instead of silently overwriting.
- **Concurrency-Safe Idempotency:** If two parallel `POST /payments` requests race on the same `Idempotency-Key`, catching `DataIntegrityViolationException` after `TransactionOperations` rolls back lets the service re-query the winning row in a fresh transaction without hitting PostgreSQL's `current transaction is aborted` state.

## Phase 2: Security, Isolation & Auditability
- **Hashed API Keys vs Passwords:** User passwords use slow salted `BCrypt`, while high-entropy random API keys use `SHA-256` (`key_hash` + `key_prefix`) so lookups stay O(1) indexed and raw keys are shown only once at creation.
- **`404` vs `403` for Tenant Isolation:** Scoping queries by `findByIdAndMerchantId(id, merchantId)` returns `404` on another tenant's UUID so attackers cannot probe whether an ID exists.
- **`@ConditionalOnBean` Ordering Pitfall:** Spring Boot processes `@Component` classes before auto-configuration beans like `StringRedisTemplate`; injecting `ObjectProvider<StringRedisTemplate>` avoids silently disabling Redis-backed components while keeping `@WebMvcTest` slices decoupled.
- **Atomic Redis Rate Limiting (Lua):** Running `INCR` + `EXPIRE` in one Redis Lua script guarantees a key never gets stuck without a TTL if a crash occurs mid-request.
- **Database-Enforced Append-Only Audit Logs:** `Propagation.MANDATORY` guarantees audit writes share the payment transaction, and a PostgreSQL `BEFORE UPDATE OR DELETE` trigger blocks tampering at the DB layer.

## Phase 3: Gateway Adapter & Webhooks
- **No External Calls Inside DB Transactions:** `PaymentService.initiatePayment` checks the state first, calls `PaymentGateway.createOrder` without an open DB transaction, and then opens a short `TransactionOperations` block to transition `CREATED -> PROCESSING`, save `gateway_order_id`, and write the audit log.
- **Raw-Body HMAC Verification (`MessageDigest.isEqual`):** `WebhookController` accepts `@RequestBody String rawBody` (never re-serializing a DTO) and `WebhookSignatureVerifier` compares `HmacSHA256` digests in constant time to prevent timing attacks.
- **Separate Transactions for Raw Event Storage vs Payment Mutation:** Saving `WebhookEvent` (`RECEIVED`) in TX 1 before applying the payment transition in TX 2 guarantees that unknown orders or illegal state transitions (`FAILED` webhook rows) still leave a permanent forensic record instead of disappearing in a rollback.
- **Avoid Hardcoding Total Migration Counts in Feature Tests:** Checking `>= currentVersion` and `failed == 0` in `flyway_schema_history` keeps earlier integration tests green when new migrations (`V8+`) are added.

## Phase 4 (Part 1): Transactional Outbox & Kafka
- **Solving the Dual-Write Problem:** Updating PostgreSQL and calling Kafka separately risks losing events if Kafka is down or the app crashes in between. Enqueuing into `outbox_events` with `Propagation.MANDATORY` guarantees DB and event state commit or roll back together.
- **Per-Payment Ordering via Kafka Partition Key:** Sending `kafkaTemplate.send(topic, aggregateId.toString(), payload)` routes all events for the same `paymentId` to the same Kafka partition in order (`PAYMENT_CREATED` → `PAYMENT_INITIATED` → `PAYMENT_SUCCEEDED`).
- **Null-Safe Event Maps:** `Map.of(...)` throws `NullPointerException` on `null` values; using `LinkedHashMap` prevents unit-test or optional-field crashes when building outbox payloads.
- **Testcontainers `apache/kafka:3.9.0` KRaft Fix:** Overriding `KAFKA_LISTENERS` (`CONTROLLER://127.0.0.1:9094`) and `KAFKA_CONTROLLER_QUORUM_VOTERS` (`1@127.0.0.1:9094`) avoids Kafka 3.9's `0.0.0.0` `advertised.listeners` startup rejection in `KafkaContainer`.

## Phase 4 (Part 2): Consumer Retries & DLT, Circuit Breaker, ShedLock & Concurrency
- **Consumer Retries & `.DLT` Header Types:** `DeadLetterPublishingRecoverer` writes `kafka_dlt-original-topic` and `kafka_dlt-exception-message` as UTF-8 `byte[]` headers; reading them via `ConsumerRecord.headers()` avoids header type conversion issues, while marking `InvalidEventPayloadException` as non-retryable routes malformed JSON straight to `payment.events.DLT`.
- **Resilience4j `@Primary` Decorator:** Placing `@CircuitBreaker` on `ResilientPaymentGateway` (`@Primary`) rather than `PaymentService` leaves `PaymentService` unit tests untouched and cleanly opens the circuit after `minimumNumberOfCalls` failures, returning `503 Service Unavailable`.
- **ShedLock on `void` Scheduled Methods:** Putting `@Scheduled` + `@SchedulerLock` on a `void` wrapper (`pollAndPublish()`) avoids primitive return-value unboxing NPEs when ShedLock skips execution because another instance holds the `shedlock` row.
- **Real Contention Concurrency Tests:** Launching threads behind a `CountDownLatch` barrier against real Testcontainers PostgreSQL exercises unique-index `Idempotency-Key` races, `@Version` optimistic locking on `/initiate`, and `webhook_events` deduplication simultaneously.

## Phase 5: Refunds, Double-Entry Ledger & Reconciliation
- **Double-Entry Invariant (`SUM(DEBIT) == SUM(CREDIT)`):** Every payment success debits `GATEWAY_CLEARING` and credits `MERCHANT_PAYABLE`; every succeeded refund debits `MERCHANT_PAYABLE` and credits `GATEWAY_CLEARING`, protected by PostgreSQL `BEFORE UPDATE OR DELETE` append-only triggers (`V11`).
- **Concurrency-Safe Account Auto-Creation:** Using PostgreSQL `INSERT ... ON CONFLICT DO NOTHING` when lazily creating `GATEWAY_CLEARING` or `MERCHANT_PAYABLE` accounts avoids aborting an outer `Propagation.MANDATORY` transaction on concurrent first-time insertions.
- **3-Step Non-Transactional Gateway Refund Flow:** Reserving `payments.refunded_amount` + `PENDING` refund in TX 1 (guarded by `@Version` and `CHECK (refunded_amount <= amount)`), calling `PaymentGateway.refund(...)` outside any DB transaction, and finalizing or releasing in TX 2 prevents both connection-pool starvation and concurrent over-refunding.
- **Avoiding Premature `REFUNDED` Transitions Under Concurrent Partial Refunds:** Only transitioning `Payment` to terminal `REFUNDED` when `refundedAmount >= amount` *and* no other `PENDING` refunds remain open on that payment ensures earlier in-flight partial refunds still finalize cleanly.

### Phase 5 lesson 1 - When a refund response is lost

Follow a payment of 49900 paise and a refund of 15000 paise in RefundService.createRefund.

1. Look up the merchant and idempotency key. Reusing the key for the same payment and amount returns the existing refund. A changed payment or amount gives a conflict.
2. In the first transaction, reserve 15000 and insert a PENDING row. The payment now has 34900 available. The refundedAmount field includes pending and successful refunds. V12 enforces the upper bound. Optimistic locking detects competing updates.
3. Call the gateway outside the transaction. The gateway cannot participate in a local PostgreSQL rollback.
4. On success, the second transaction updates both states, posts a balanced ledger journal, writes the audit trail and queues an outbox event. A rollback here still requires checking the external outcome.
5. If the circuit breaker blocked dispatch, release 15000 and mark FAILED. The API returns 503. Replaying that key retrieves the failed record.
6. If the reply was lost, keep PENDING and return the newly created refund (201). Replay with the same key (200) or GET /api/v1/refunds/{refundId}. Neither reads the gateway. A fresh key can create a second refund if enough remains.

Interview exercise: why can internal reconciliation pass while the customer has already received money? Both local tables can agree on PENDING. Resolution requires independent provider evidence correlated by the original refund ID. The current mock gateway has no lookup operation. Never infer failure solely from elapsed time.

Run the service tests with .\mvnw.cmd "-Dtest=RefundServiceTest" test
