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

## ADR-008: Stateless JWT + SHA-256 Hashed API Keys
- **Decision:** Support both short-lived HMAC-SHA256 JWTs (`Authorization: Bearer`) and high-entropy `pf_test_...` API keys (`X-API-Key`) stored only as SHA-256 hashes + 12-char prefixes (`V5`).
- **Reason:** Raw API keys have 128+ bits of `SecureRandom` entropy so fast SHA-256 lookup is safe, prevents raw secrets from persisting in the database, and allows instant revocation while JWT handles interactive login sessions.

## ADR-009: Merchant Isolation via `404` & Per-Merchant Idempotency
- **Decision:** Scope all payment queries and `(merchant_id, idempotency_key)` uniqueness (`V6`) to the authenticated `merchantId`, returning `404 Not Found` when a merchant requests another merchant's payment ID.
- **Reason:** Returning `404` instead of `403` prevents cross-tenant payment ID enumeration, and composite uniqueness lets different merchants reuse the same idempotency key independently.

## ADR-010: Append-Only Audit Log Enforced in Transaction & Database
- **Decision:** Write `AuditLog` entries using `Propagation.MANDATORY` inside the business transaction and enforce immutability with a PostgreSQL `BEFORE UPDATE OR DELETE` trigger (`V7`).
- **Reason:** Guarantees audit trails stay atomic with state mutations and cannot be silently altered or deleted even by direct SQL.

## ADR-011: Outbound Gateway Port & Separate Raw Webhook Storage Transaction
- **Decision:** Abstract outbound gateway calls behind `PaymentGateway` (`MockGatewayAdapter` in test mode) called outside any DB transaction, and persist verified raw `WebhookEvent` rows (`V8`) in a separate transaction before applying payment state transitions.
- **Reason:** Prevents holding database connections/locks during external HTTP latency and preserves raw signed webhook payloads (and failure reasons) even when a payment transition is rejected by the state machine.

## ADR-012: Transactional Outbox (`V9`) for Reliable Kafka Publishing
- **Decision:** Persist domain events into `outbox_events` (`Propagation.MANDATORY`) inside the same PostgreSQL transaction as payment/webhook mutations, and relay due `PENDING` rows asynchronously to Kafka (`payment.events`) keyed by `aggregateId` with exponential backoff retries.
- **Reason:** Eliminates dual-write inconsistencies between PostgreSQL and Kafka, preserves per-payment ordering, and isolates `OutboxRelay` scheduling via `app.outbox.relay-enabled` so non-Kafka tests remain fast.

## ADR-013: Kafka Consumer Retries & Dead-Letter Topic (`payment.events.DLT`)
- **Decision:** Configure Spring Kafka `DefaultErrorHandler` with `FixedBackOff` retries for transient failures and a `DeadLetterPublishingRecoverer` routing exhausted or `InvalidEventPayloadException` poison-pill records to `payment.events.DLT`.
- **Reason:** Prevents poison pills or permanent downstream failures from blocking consumer partitions indefinitely while preserving failed payloads and exception headers for inspection and replay.

## ADR-014: Resilience4j Circuit Breaker on Outbound Gateway Calls
- **Decision:** Wrap `MockGatewayAdapter` behind a `@Primary` `ResilientPaymentGateway` annotated with `@CircuitBreaker(name = "paymentGateway")`, mapping `GatewayUnavailableException` to `HTTP 503` in `GlobalExceptionHandler`.
- **Reason:** Fails fast when an upstream payment gateway degrades instead of piling up blocked request threads, while keeping the `PaymentGateway` interface unchanged for unit tests.

## ADR-015: PostgreSQL ShedLock (`V10`) for Scheduled Outbox Relay
- **Decision:** Coordinate `OutboxRelay.pollAndPublish()` with ShedLock (`JdbcTemplateLockProvider` using database time) backed by the `shedlock` table (`V10`).
- **Reason:** Prevents multiple application instances from polling and publishing the same outbox batch concurrently without requiring extra coordination infrastructure beyond PostgreSQL.

## ADR-016: Append-Only Double-Entry Ledger (`V11`)
- **Decision:** Model balances via immutable `ledger_accounts` (`GATEWAY_CLEARING` and per-merchant `MERCHANT_PAYABLE` scoped by currency), `ledger_transactions` (keyed by unique `idempotency_key`), and balanced `ledger_entries` (`DEBIT`/`CREDIT`), enforced with PostgreSQL `BEFORE UPDATE OR DELETE` triggers (`V11`) and `Propagation.MANDATORY` postings.
- **Reason:** Deriving balances from immutable double-entry lines prevents silent balance corruption and preserves full financial traceability for every payment and refund.

## ADR-017: Concurrency-Safe Partial & Full Refunds (`V12`)
- **Decision:** Track `payments.refunded_amount` (`CHECK (refunded_amount <= amount)`) alongside `@Version` optimistic locking on `Payment`, reserve refund amounts in a fast TX 1 (`Refund` = `PENDING`), invoke `PaymentGateway.refund(...)` outside any DB transaction, and finalize `Refund` (`SUCCEEDED`/`FAILED`), `PaymentStatus`, ledger entries, audit logs, and outbox events atomically in TX 2.
- **Reason:** Prevents concurrent over-refunding without holding database locks open during external gateway HTTP latency, while safely releasing reserved amounts if the gateway call fails.
