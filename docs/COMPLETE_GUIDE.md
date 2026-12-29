# PayFlow: The Complete Guide

This guide teaches Spring Boot from the beginning, using PayFlow as the example. It assumes you know basic Java: classes, methods, interfaces and exceptions.

**How to use it.** Read parts 1 to 4 in order with the code open beside you. After each chapter, find the class it mentions and read it. Part 5 follows one payment through the whole system; if you can explain that part aloud, you understand the project. Part 8 is for interviews.

The companion file [The Code You Must Understand](CODE_SNIPPETS.md) explains the 27 most important pieces of code one by one. Read it after part 4.

| Part | Topic |
|---|---|
| [1](#part-1-the-basics) | The basics: backends, HTTP, JSON, databases |
| [2](#part-2-spring-boot-from-zero) | Spring Boot from zero |
| [3](#part-3-saving-data) | Saving data: JPA, transactions, migrations, locks |
| [4](#part-4-security) | Security |
| [5](#part-5-follow-one-payment) | Follow one payment through the code |
| [6](#part-6-staying-correct-when-things-break) | Staying correct when things break |
| [7](#part-7-testing-running-and-deploying) | Testing, running and deploying |
| [8](#part-8-interview-preparation) | Interview preparation |
| [9](#part-9-exercises) | Exercises |
| [10](#part-10-glossary) | Glossary |

---

# Part 1: The basics

## 1.1 What a backend is

When you pay in an app, the screen on your phone is the **frontend**. It sends a message over the internet to a program on a server. That program is the **backend**. It checks who you are, applies the rules, saves the result and answers.

PayFlow is only a backend. Its users are other programs, for example an online shop that wants to accept payments. The shop is called a **merchant**.

## 1.2 HTTP: how programs talk

A program sends an HTTP **request** and gets an HTTP **response**.

```http
POST /api/v1/payments HTTP/1.1          <- method and path
Authorization: Bearer eyJhbGci...       <- headers: extra information
Idempotency-Key: order-1001
Content-Type: application/json

{"amount": 49900, "currency": "INR"}    <- body: the data
```

```http
HTTP/1.1 201 Created                    <- status code
Location: /api/v1/payments/ba62a8c6-...

{"id": "ba62a8c6-...", "amount": 49900, "status": "CREATED"}
```

The **method** says what you want: `GET` reads, `POST` creates or triggers something, `DELETE` removes.

The **status code** says how it went. The first digit is the important part: 2xx worked, 4xx means the caller made a mistake, 5xx means the server failed.

| Code | Meaning | When PayFlow uses it |
|---|---|---|
| 200 | OK | A read, or a repeated request that already succeeded |
| 201 | Created | A new payment or refund |
| 400 | Bad request | Negative amount, unknown currency |
| 401 | Not logged in | Missing or wrong token |
| 403 | Not allowed | A merchant opening an admin page |
| 404 | Not found | No such payment, **or it belongs to someone else** |
| 409 | Conflict | Refunding more than is left |
| 429 | Too many requests | Rate limit reached |
| 503 | Unavailable | The payment gateway is down |

## 1.3 JSON

JSON is text that represents data: `{"amount": 49900, "currency": "INR"}`. Spring converts between JSON and Java objects for you, using a library called Jackson.

## 1.4 Databases and SQL

A relational database stores **tables**, which have **columns** and **rows**. PayFlow uses PostgreSQL.

```sql
SELECT status FROM payments WHERE id = 'ba62a8c6-...';
```

Three words you will meet often:

- **Primary key:** the column that identifies a row. PayFlow uses UUIDs, which are long random values that cannot be guessed, unlike 1, 2, 3.
- **Constraint:** a rule the database enforces, such as "this must be unique". Even if the Java code has a bug, the database refuses bad data.
- **Index:** like the index of a book. It finds rows without reading the whole table.

## 1.5 Money is stored as whole numbers

INR 499.00 is stored as `49900` paise. Never use `double` for money:

```java
System.out.println(0.1 + 0.2);   // 0.30000000000000004
```

Decimals like 0.1 cannot be represented exactly in binary, so small errors appear and add up. Whole numbers are exact. PayFlow uses `Long` in Java and `BIGINT` in PostgreSQL.

---

# Part 2: Spring Boot from zero

## 2.1 The problem Spring solves

Imagine writing PayFlow in plain Java. You would need to listen on a network port, parse HTTP, convert JSON, open database connections and create every object in the right order:

```java
var dataSource = new HikariDataSource(...);
var repository = new PaymentRepositoryImpl(dataSource);
var auditService = new AuditService(...);
var paymentService = new PaymentService(repository, auditService, ...);
var controller = new PaymentController(paymentService);
```

- **Spring Framework** creates these objects and connects them.
- **Spring Boot** adds sensible defaults on top, so a web server, a connection pool and JSON conversion work with almost no setup.

## 2.2 Beans and the application context

An object that Spring creates and manages is a **bean**. The container holding all beans is the **application context**.

You mark a class, and Spring finds it at startup:

| Annotation | Use it for | Example |
|---|---|---|
| `@RestController` | Handling HTTP requests | `PaymentController` |
| `@Service` | Business rules | `PaymentService` |
| `@Component` | Any other bean | `OutboxRelay` |
| `@Configuration` with `@Bean` methods | Objects from libraries, which you cannot annotate yourself | `SecurityConfig` |

By default there is **one** instance of each bean, shared by all requests. Many requests run at the same time, so a service must never keep request data in its fields. In PayFlow, services only hold `final` references to other beans.

## 2.3 Dependency injection

`PaymentService` needs a repository. It does not create one; it asks for one in its constructor:

```java
@Service
public class PaymentService {
    private final PaymentRepository paymentRepository;

    public PaymentService(PaymentRepository paymentRepository, ...) {
        this.paymentRepository = paymentRepository;
    }
}
```

Spring sees the constructor, finds a matching bean and passes it in. That is **dependency injection**.

Why it is worth it:

1. **Testing.** A test can pass a fake repository.
2. **Swapping.** `PaymentService` asks for the `PaymentGateway` *interface*. Today the implementation is a mock; tomorrow it could be Razorpay, without changing `PaymentService`.

If two beans match one interface, Spring needs help choosing. PayFlow has `MockGatewayAdapter` and `ResilientPaymentGateway`. The second is marked `@Primary`, so everyone receives it. It asks for the first by name with `@Qualifier("mockGatewayAdapter")` and wraps it.

## 2.4 How the application starts

```java
@SpringBootApplication
public class DemoApplication {
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(DemoApplication.class, args);
    }
}
```

`@SpringBootApplication` combines three things:

- **Component scan:** find annotated classes in this package and below. This is why `DemoApplication` sits in the top package.
- **Auto-configuration:** look at the libraries present and set them up. The PostgreSQL driver is there, so create a connection pool.
- **Configuration:** this class may define beans itself.

Startup order: read the settings, create beans, run Flyway migrations, check entities against the tables, start the Tomcat web server on port 8080, then run `ApplicationRunner` beans such as `AdminBootstrap`.

## 2.5 Maven and `pom.xml`

Maven downloads libraries and builds the project. `pom.xml` lists what you need. A **starter** such as `spring-boot-starter-webmvc` is a bundle of libraries that work together. The `parent` section fixes compatible versions, which is why most dependencies have no version number.

`mvnw` is the Maven Wrapper: it downloads the right Maven version, so nobody has to install it.

| Command | What it does |
|---|---|
| `.\mvnw.cmd spring-boot:run` | Start the application |
| `.\mvnw.cmd test` | Compile and run tests |
| `.\mvnw.cmd package` | Build `target/payflow.jar`, which contains everything including the web server |

## 2.6 Settings and profiles

Settings live in `application.yml`. This line:

```yaml
url: ${DB_URL:jdbc:postgresql://localhost:5433/payments_db}
```

means "use the environment variable `DB_URL`; if it is not set, use the value after the colon". The same jar can therefore run on your laptop and on a server.

A **profile** is a named set of extra settings. With `SPRING_PROFILES_ACTIVE=prod`, Spring also loads `application-prod.yml`, which overrides the first file. There, `secret: ${JWT_SECRET}` has no default. If you forget it, the application refuses to start, which is much better than running with a password that is public on GitHub.

Code reads settings with `@Value("${app.outbox.batch-size:50}")`, or with a class like `WebhookProperties` marked `@ConfigurationProperties`.

`@ConditionalOnProperty` creates a bean only when a setting has a certain value. PayFlow uses it to switch background jobs off in tests.

## 2.7 Layers: who does what

```text
HTTP request
   |
Controller    reads the request, calls the service, chooses the status code
   |
Service       business rules and transactions
   |
Repository    reads and writes the database
   |
PostgreSQL
```

Each layer talks only to the one below. If a rule sat in the controller, a background job could not reuse it.

Packages are grouped by business area first, then by layer: `payment/api`, `payment/service`, `payment/domain`. Everything about refunds is in `refund`. This design is a **modular monolith**: one program, with clear internal borders. Microservices would add network calls and distributed transactions, which this project does not need.

## 2.8 Controllers

```java
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    @PostMapping
    public ResponseEntity<PaymentResponse> createPayment(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @Valid @RequestBody CreatePaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) { ... }
```

| Annotation | Where the value comes from |
|---|---|
| `@RequestBody` | The JSON body |
| `@PathVariable` | The URL: `/payments/{id}` |
| `@RequestParam` | After the `?`: `/payments?status=CREATED` |
| `@RequestHeader` | A header |
| `@AuthenticationPrincipal` | The logged-in user, set by the security filter |
| `@Valid` | Not a source: it means "check the rules on this object first" |

A `Pageable` parameter reads `?page=0&size=20&sort=createdAt,desc`. Lists are always returned in pages, because a merchant may have a million payments.

## 2.9 DTOs and validation

A **DTO** (data transfer object) defines what enters or leaves the API. PayFlow writes them as Java records:

```java
public record CreatePaymentRequest(
        @NotNull @Positive @Max(999_999_999_999L) Long amount,
        @NotBlank @IsoCurrency String currency
) { }
```

Why not accept the `Payment` entity directly? Because a caller could then send `"status": "SUCCEEDED"` and give themselves a paid order. The DTO contains only what the caller may choose.

`@IsoCurrency` is our own rule. It checks the value against Java's list of real currencies; look at `common/validation/IsoCurrency.java` to see how small a custom rule is.

## 2.10 Handling errors in one place

Services throw exceptions that describe the problem, such as `ResourceNotFoundException`. They know nothing about HTTP. `GlobalExceptionHandler` turns them into responses:

```java
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(...) { ... }   // 404
}
```

Every error therefore has the same JSON shape. The last handler catches everything unexpected: it logs the details and tells the caller only "Unexpected error", because internal details help attackers.

## 2.11 Filters and proxies

A **filter** runs before every controller. PayFlow has three: `RequestIdFilter` gives the request an ID, `JwtAndApiKeyAuthenticationFilter` finds out who is calling, and `RateLimitFilter` counts requests.

A **proxy** explains how `@Transactional`, `@CircuitBreaker` and `@SchedulerLock` work. Spring does not give you the real object. It gives you a wrapper that does something before and after your method:

```text
caller -> proxy: begin transaction -> your method -> proxy: commit or roll back
```

This leads to a famous trap: **if a method calls another method of the same class, it skips the proxy**, so the annotation on the second method does nothing. That is one reason `PaymentService` uses `TransactionOperations.execute(...)`: the transaction borders are visible in the code and always work.

---

# Part 3: Saving data

## 3.1 Entities

An **entity** is a class mapped to a table. The standard is called JPA, and Hibernate is the library that implements it.

```java
@Entity
@Table(name = "payments")
public class Payment {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Enumerated(EnumType.STRING)
    private PaymentStatus status;

    @Version
    private Long version;
}
```

- `EnumType.STRING` stores the word `CREATED`. The default stores a position number, so reordering the enum would silently change old rows.
- `@Version` is explained in 3.6.
- There is no `setStatus`. The only way to change the status is `transitionTo(...)`, which checks the rules:

```java
public boolean canTransitionTo(PaymentStatus target) {
    return switch (this) {
        case CREATED -> target == PROCESSING;
        case PROCESSING -> target == SUCCEEDED || target == FAILED;
        case SUCCEEDED, PARTIALLY_REFUNDED -> ...
        case FAILED, REFUNDED -> false;
    };
}
```

This is a **state machine**. A failed payment can never become successful by accident.

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> PROCESSING: initiate
    PROCESSING --> SUCCEEDED: webhook
    PROCESSING --> FAILED: webhook
    SUCCEEDED --> PARTIALLY_REFUNDED: part refund
    SUCCEEDED --> REFUNDED: full refund
    PARTIALLY_REFUNDED --> PARTIALLY_REFUNDED: another part
    PARTIALLY_REFUNDED --> REFUNDED: the rest
```

## 3.2 Repositories

```java
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);
}
```

You write only the interface. Spring creates the implementation and builds the SQL from the method name. For anything more complicated you write the query yourself with `@Query`. `Optional` means "there may be no result", so you cannot forget that case.

## 3.3 Migrations with Flyway

The database structure changes over time. Flyway runs numbered SQL files from `db/migration` in order and remembers which ones it has run.

**Never edit a file that has already run.** Flyway stores a checksum and refuses to start if it changed. Add a new file instead.

| File | Adds |
|---|---|
| V1 to V4 | `payments`, idempotency key, version, statuses |
| V5, V6 | Merchants, API keys, and an owner for each payment |
| V7 | Audit log |
| V8 | Gateway columns, webhook events |
| V9, V10 | Outbox, scheduler lock |
| V11, V12 | Ledger, refunds |
| V13 | Recovery support, protection against `TRUNCATE` |

`ddl-auto: validate` makes Hibernate compare entities with tables at startup and stop if they differ. It changes nothing.

## 3.4 Transactions

A **transaction** groups changes so that all of them happen or none do. When a payment succeeds, PayFlow changes the payment, writes two ledger lines, adds an audit entry and stores an event. If the power fails in the middle, a payment without its ledger lines would be a disaster. In one transaction, that cannot happen.

There are two ways to write it:

```java
@Transactional                               // the whole method is one transaction
public PaymentResponse processPayment(...) { ... }

transactionOperations.execute(status -> {    // only this block is one transaction
    ...
});
```

`@Transactional` rolls back on unchecked exceptions (`RuntimeException`) but **not** on checked ones, unless you say so.

`Propagation.MANDATORY` on `AuditService.record` means "I must be called inside an existing transaction, otherwise fail". It stops someone from writing an audit entry separately from the change it describes.

## 3.5 No network calls inside a transaction

A transaction holds a database connection, and the pool has only about 10. If each one waits 5 seconds for a slow gateway, 10 slow calls block the entire application, including requests that need no gateway.

So PayFlow always works in three steps:

```text
Transaction 1:  check and reserve    (milliseconds)
No transaction: call the gateway     (may take seconds)
Transaction 2:  save the result      (milliseconds)
```

**A hidden trap.** Spring Boot has a setting called `open-in-view`, on by default, that keeps the connection for the whole request. The code looked right but the rule was broken anyway. PayFlow turns it off, and the test `gatewayCallDoesNotHoldADatabaseConnection` proves it stays off.

## 3.6 Two people change the same row

Two requests both read "refunded: 0" and both write "refunded: 6000". One update is lost. There are two solutions, and PayFlow uses both.

**Optimistic locking** (`@Version`). Each row has a version number. The update says `WHERE id = ? AND version = 3`. If someone else changed the row, the version is now 4, no row matches, and Hibernate throws an exception. The caller gets `409`. It is good when conflicts are rare.

**Pessimistic locking** (`SELECT ... FOR UPDATE`). The first transaction locks the row and the second waits.

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT p FROM Payment p WHERE p.id = :id AND p.merchantId = :merchantId")
Optional<Payment> findForUpdate(...);
```

Refunds use the lock. After the gateway has already moved money, "sorry, conflict" is not an acceptable answer; waiting a few milliseconds is.

The database adds a last line of defence: `CHECK (refunded_amount <= amount)`.

---

# Part 4: Security

## 4.1 Two questions

- **Authentication:** who are you? Failure gives `401`.
- **Authorization:** may you do this? Failure gives `403`.

## 4.2 Passwords

PayFlow never stores passwords. It stores a BCrypt **hash**: a one-way calculation that is slow on purpose, so guessing billions of passwords takes too long. Each hash includes a random **salt**, so equal passwords have different hashes.

BCrypt reads only the first 72 bytes, so longer passwords are refused.

If an email is unknown, login still runs BCrypt against a dummy hash. Otherwise the faster answer would reveal which emails have accounts.

## 4.3 JWT

After login you receive a **JWT**: a text with your ID, role and expiry time, plus a signature made with a secret key. You send it with each request. The server checks the signature and needs no database lookup or session.

- A JWT is **signed, not encrypted**. Anyone can read it, so never put secrets inside. Nobody can change it without the key.
- It cannot be cancelled early. That is why it expires after one hour.

## 4.4 API keys

A server that calls PayFlow all day uses an API key instead. It is shown once, and only its SHA-256 hash is stored. Fast SHA-256 is fine here, although not for passwords, because the key is 128 random bits and cannot be guessed.

## 4.5 Roles and tenants

Roles are `MERCHANT`, `AUDITOR` and `ADMIN`. `SecurityConfig` says which role may open which path. Public registration always creates a merchant. The first admin comes from `ADMIN_EMAIL` and `ADMIN_PASSWORD`, and creates the others.

Separately, merchant A must never see merchant B's data. Every query includes the merchant ID, as in `findByIdAndMerchantId`. The answer for someone else's payment is `404`, not `403`, because `403` would confirm that the payment exists.

## 4.6 Rate limiting

`FixedWindowRedisRateLimiter` allows 240 requests per minute per merchant, or per IP address if nobody is logged in. The counter lives in Redis so that several copies of the application share it. The two steps "add one" and "set expiry" run as one Lua script; if they were separate, a crash in between could leave a counter that never expires.

## 4.7 Webhook signatures

The webhook address is public, so anyone could send "payment succeeded". The gateway and PayFlow share a secret, and the gateway sends an **HMAC**: a hash of the body mixed with that secret. PayFlow calculates it again and compares.

- It must use the **exact raw text** of the body. Parsing the JSON and writing it again could change a space, and then the hash differs.
- `MessageDigest.isEqual` compares in constant time. A normal comparison stops at the first difference, and that timing can leak information.

A valid signature proves who sent the event, not that it fits. PayFlow also checks the amount and currency when they are included.

---

# Part 5: Follow one payment

Open the code and follow along. `scripts/demo.sh` performs exactly these steps.

## 5.1 Create

`POST /api/v1/payments` with `Idempotency-Key: order-1001`

1. `RequestIdFilter` assigns an ID, the authentication filter reads the JWT, and the rate limiter counts the request.
2. Spring converts and validates the JSON. A mistake here gives `400`.
3. `PaymentService.createPayment` looks for a payment with this key.
4. In one transaction it inserts the payment, an audit entry and a `PAYMENT_CREATED` event.
5. The answer is `201`.

**Idempotent** means that doing it twice has the same effect as doing it once. If the client's connection drops, it does not know whether the payment exists, so it repeats the request with the same key and receives the *same* payment with `200`. The same key with a different amount gives `409`.

What if both requests arrive at the same instant and both find nothing? Both insert, and the unique index lets only one win. The loser catches the exception and returns the winner's payment. **The check in Java is for speed; the index in the database is what guarantees correctness.**

## 5.2 Initiate

`POST /api/v1/payments/{id}/initiate` asks the gateway for an order ID (no transaction open), then saves it and moves the payment to `PROCESSING`. Asking twice for the same payment returns the same order.

## 5.3 Webhook

The customer pays on the gateway's page. The gateway then calls us: `POST /api/v1/webhooks/mock`.

`WebhookService.handleWebhook`:

1. Check the signature. If it is wrong, answer `401` and store nothing.
2. **Store first:** save the raw event with status `RECEIVED`.
3. **Then apply**, in one transaction with the event row locked: change the payment to `SUCCEEDED`, write the ledger lines, the audit entry and the outbox event, and mark the event `PROCESSED`.

Gateways send the same event several times. The unique index on `(gateway, event_id)` and the row lock make sure it counts once.

## 5.4 The ledger

PayFlow does not store "balance = 34900". It stores every movement and calculates the balance. Each movement has two sides that are equal; this is **double-entry bookkeeping**, used by accountants for centuries.

| Event | Debit | Credit |
|---|---|---|
| Payment of 49900 succeeds | `GATEWAY_CLEARING` 49900 | `MERCHANT_PAYABLE` 49900 |
| Refund of 15000 succeeds | `MERCHANT_PAYABLE` 15000 | `GATEWAY_CLEARING` 15000 |

`GATEWAY_CLEARING` is the money the gateway holds for us. `MERCHANT_PAYABLE` is what we owe the merchant: 49900 - 15000 = 34900.

If debits and credits ever differ, something is wrong, and you can see it. The rows can never be changed or deleted; triggers in the database refuse it. A mistake is corrected by adding a new entry.

## 5.5 Refund

`POST /api/v1/payments/{id}/refunds` uses the three steps from 3.5:

1. **Reserve.** Lock the payment, check that enough is left, add the amount to `refundedAmount`, and save a `PENDING` refund.
2. **Call the gateway.** No transaction, no lock.
3. **Finish.** Lock the payment again, mark the refund `SUCCEEDED`, update the payment status, write the ledger, audit and event.

Three things can happen in step 2:

| Result | What PayFlow does |
|---|---|
| Success | Finish |
| The circuit breaker blocked the call | The gateway was never asked, so release the money, mark `FAILED`, answer `503` |
| Timeout | **Unknown.** Maybe the gateway refunded and only the reply was lost. Keep `PENDING` |

The last row is the most important idea in the project: **a timeout is not a failure**. Treating it as one could refund a customer twice.

## 5.6 The event reaches Kafka

`OutboxRelay` runs every 2 seconds, reads waiting events and sends them to the Kafka topic `payment.events`. `PaymentEventConsumer` reads them. In PayFlow the consumer only writes a log line; in a company it could send an email or update a report.

---

# Part 6: Staying correct when things break

## 6.1 The outbox

You must save to the database *and* tell Kafka. Whatever order you choose, a crash between the two leaves them disagreeing. This is the **dual-write problem**.

The solution: save the event in the table `outbox_events` in the **same transaction** as the payment. Now both exist or neither does. A separate job sends it to Kafka later.

- **At least once.** The relay may crash after sending but before writing "sent", so the event is sent again. Each message has an `eventId`, so a consumer can ignore repeats.
- **Order.** The payment ID is the Kafka key, so all events of a payment go to the same partition and stay in order. If one fails, later events of that payment wait.
- **Waiting between attempts.** The delay doubles: 2, 4, 8 seconds, up to about 17 minutes. This is **exponential backoff**; it avoids hammering a system that is trying to recover.

## 6.2 Bad messages and the dead-letter topic

If the consumer fails, Spring Kafka retries 3 times and then moves the message to `payment.events.DLT`, the **dead-letter topic**. Without that, one broken message would block everything behind it. Messages that are not valid JSON go there at once, because repeating cannot fix them.

## 6.3 Circuit breaker

If the gateway is down, every request would wait and fail. The breaker in `ResilientPaymentGateway` watches the last 5 calls.

- **Closed:** normal.
- **Open:** half or more of the calls failed. For 10 seconds, fail at once with `503`.
- **Half-open:** let 2 calls through as a test. If they work, close again.

## 6.4 Recovery jobs

Storing work is only useful if something finishes it later.

| Job | Finds | Does |
|---|---|---|
| `RefundRecoveryJob`, every minute | Refunds still `PENDING` after 2 minutes | Repeats the gateway call with the **same refund ID** |
| `WebhookRecoveryJob`, every 30 seconds | Events still `RECEIVED` | Applies them |
| `ReconciliationJob`, every night | Any disagreement between tables | Logs an error for each one |

Repeating a refund is safe because the gateway treats the refund ID as an idempotency key and returns the first result. Providers forget such keys eventually, so automatic repeats stop after 23 hours and reconciliation reports the refund for a person to check.

**ShedLock.** If two copies of the application run, both have these jobs. ShedLock uses a row in the table `shedlock` so that only one runs each job at a time.

## 6.5 Reconciliation

`ReconciliationService` checks that every journal balances, every settled payment has its ledger entry, and refund totals match. It uses the isolation level `REPEATABLE_READ`, so all its queries see the same moment in time. Otherwise a payment finishing halfway through would look like an error.

## 6.6 Seeing what happens

- **Logs.** Each line contains the request ID, which is also returned in the `X-Request-Id` header. With one ID you can find everything about one request.
- **Health.** `/actuator/health/liveness` answers "is the program alive?". It ignores the database on purpose: restarting the app does not repair a database.
- **Metrics.** `/actuator/prometheus` shows numbers such as `payflow_refunds_pending`. Prometheus collects them, and `deploy/alerts.yml` defines when to raise an alarm.

## 6.7 Real bugs found in this project

These existed after Phase 5. They are excellent interview stories because each one is real and has a test.

| Bug | Why it happened | Fix |
|---|---|---|
| Two overlapping partial refunds: both paid out, one answered `409` and stayed `PENDING` | The version check failed *after* the gateway had refunded | Row lock when finishing |
| A webhook could be lost forever | After a crash, the redelivery was called "duplicate" and skipped | Skip only if it was really applied |
| A webhook arriving before `/initiate` had saved was lost | It was marked `FAILED` permanently | Keep it and retry |
| Database connection held during gateway calls | `open-in-view` is on by default | Turned off, with a test |
| Events lost after 30 seconds without Kafka | Only 5 attempts | 100 attempts and an admin tool |
| Merchants could mark their own payment as paid | `/process` was available everywhere | Disabled in production |
| Very long event ID made a payment fail | The audit column was too short, and the error cancelled the transaction | Shorten the text |

---

# Part 7: Testing, running and deploying

## 7.1 Kinds of tests

| Kind | Starts | Speed | Example |
|---|---|---|---|
| Unit | Nothing; other classes are fakes (**mocks**) | Milliseconds | `RefundServiceTest` |
| Web slice, `@WebMvcTest` | Only the web layer | About a second | `PaymentControllerTest` |
| Integration, `@SpringBootTest` | The whole application with real databases | Seconds | `HardeningIntegrationTest` |

A Mockito mock is a fake that you program: `when(gateway.refund(any())).thenThrow(...)`. It lets you test a timeout without waiting for one.

**Testcontainers** starts real PostgreSQL, Redis and Kafka in Docker for the tests and deletes them afterwards. Fakes would not catch database errors: locks and unique indexes only exist in the real thing.

Concurrency tests start several threads and release them together with a `CountDownLatch` or `CyclicBarrier`, so they really do collide.

**A good habit:** write the test for a bug first and watch it fail. Then fix the bug and watch it pass. Otherwise you do not know whether the test checks anything.

## 7.2 Running it yourself

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

Open <http://localhost:8080> and choose **Open the live demo**. Create a payment, send it to the gateway, pay it in the mock checkout, refund it, and read its timeline. Then run the tests in the **Failure lab**.

To use the API directly, open <http://localhost:8080/swagger-ui.html>, register, copy the token into **Authorize**, and try the endpoints. Then look at the data:

```powershell
docker exec -it payments-postgres psql -U payments_user -d payments_db
```

```sql
SELECT id, status, amount, refunded_amount FROM payments;
SELECT entry_type, amount FROM ledger_entries;
SELECT event_type, status FROM outbox_events ORDER BY created_at;
```

### How the web app fits in

The files in `src/main/resources/static` are part of the jar, and Spring Boot serves them at `/`. The browser loads them once and then calls the same `/api/v1` endpoints as any other client. It has no special rights.

| File | Job |
|---|---|
| `index.html` | An empty page that loads the script |
| `app/main.js` | Chooses the page from the address, for example `#/payments` |
| `app/api.js` | Sends requests and handles expired logins |
| `app/ui.js` | Builds elements, formats money |
| `app/views/*.js` | One file per page |

Text from the server is always inserted as text, never as HTML. Otherwise a merchant could write a script into a refund reason and it would run in someone else's browser (**XSS**).

The **sandbox** (`app.sandbox.enabled`) plays the role of the gateway's checkout page. It signs a webhook with the shared secret and passes it to the normal webhook code, so the demo uses the same path as a real gateway.

## 7.3 Docker

An **image** is a package with your program and everything it needs. A **container** is a running image. Our `Dockerfile` has two stages: the first has Maven and builds the jar; the second has only Java and the result, so it is smaller and has less to attack. It runs as a normal user, not as root.

**Docker Compose** starts several containers together. Inside Compose, containers find each other by name, so the address is `postgres:5432`, not `localhost`.

## 7.4 CI

On every push, GitHub Actions runs all tests, then builds the image, starts the production stack and runs `scripts/demo.sh` against it. See `.github/workflows/ci.yml`.

To deploy, follow [DEPLOYMENT.md](DEPLOYMENT.md).

---

# Part 8: Interview preparation

## 8.1 Explain the project in 30 seconds

> PayFlow is a payment backend in Spring Boot. Merchants create payments, a gateway confirms them through signed webhooks, and merchants can refund them. Balances come from a double-entry ledger. I focused on failures: retried requests, lost gateway replies, duplicate webhooks, and Kafka or Redis being down. I tested those cases against real databases.

Say clearly that the gateway is a mock. Interviewers respect that, and it is easy to find out.

## 8.2 For your resume

- Built a payment backend in Java 21 and Spring Boot 4 with idempotent APIs, HMAC-verified webhooks, partial refunds and an append-only double-entry ledger in PostgreSQL.
- Prevented lost and duplicated events with a transactional outbox, ordered Kafka delivery, retries and a dead-letter topic.
- Fixed a race where overlapping refunds left money unrecorded, using row locks and idempotent recovery; covered by concurrency tests.
- Built a web app that runs concurrency and forgery attacks against the live API and traces each payment across audit log, webhooks, ledger and outbox.
- Wrote 132 automated tests with Testcontainers, and a CI pipeline that starts the full Docker stack.

Use only what you can explain.

## 8.3 Questions and answers

**What is dependency injection, and why use constructors for it?**
Spring passes in the objects a class needs. With constructors, fields can be `final`, nothing is missing after creation, and tests can pass fakes without Spring.

**What does `@SpringBootApplication` do?**
It combines component scanning, auto-configuration and configuration.

**What happens if a `@Transactional` method is called from the same class?**
The call skips the proxy, so no new transaction starts.

**How do you prevent a double payment?**
An idempotency key per merchant with a unique index. The lookup handles normal repeats, and the index handles two at the same instant.

**The gateway times out during a refund. What do you do?**
The outcome is unknown, so I keep it `PENDING` with the money reserved. A job repeats the call with the same refund ID, which the gateway treats as the same refund.

**Optimistic or pessimistic locking?**
Optimistic when conflicts are rare and the caller can retry. Pessimistic when failing late is costly. My refunds use a lock because the money has already moved by then.

**Why not call Kafka directly after saving?**
A crash in between loses the event. The outbox saves it in the same transaction.

**Is delivery exactly once?**
No, at least once. Consumers use `eventId` to ignore repeats.

**Why keep network calls outside transactions?**
They would hold a database connection while waiting, and a slow gateway would empty the pool.

**How do you know a webhook is real?**
HMAC-SHA256 over the raw body with a shared secret, compared in constant time.

**Why `404` for another merchant's payment?**
`403` would confirm that it exists.

**Why BCrypt for passwords but SHA-256 for API keys?**
Passwords are guessable, so the hash must be slow. API keys are random and long, so a fast hash is safe and allows a direct lookup.

**Why double-entry instead of a balance column?**
A single number can become wrong without anyone noticing. With entries I can recalculate, explain and check every balance.

**Why a monolith?**
One transaction can cover payment, ledger, audit and outbox. Splitting them would need distributed transactions, and this size gives no benefit in return.

**How would you scale it?**
Run several copies: the app keeps no session state, rate limits are in Redis, and ShedLock protects the jobs. Then add Kafka partitions, database read replicas for reports, and make reconciliation work in batches.

**What would you improve?**
A real gateway adapter with network timeouts, comparison with the gateway's settlement file, reconciliation in batches, and refresh tokens so that access can be withdrawn.

---

# Part 9: Exercises

Do these yourself; you learn most here.

1. **Watch the state machine.** Try to initiate the same payment twice. Find the line that produces the `409`.
2. **Break Kafka.** Run `docker compose stop kafka`, create a payment, and look at `outbox_events`. Start Kafka again and watch the status change.
3. **Break the ledger.** Run `UPDATE ledger_entries SET amount = 1;` in `psql` and read the error.
4. **Add a field.** Give payments an optional `description`. You need a new migration (V14), the entity, the request, the response and a test.
5. **Add an endpoint.** `POST /api/v1/payments/{id}/cancel` for payments that are still `CREATED`. You need a new status, a new rule in `canTransitionTo`, and a migration that extends the `CHECK` on status.
6. **Undo a fix.** Set `open-in-view: true` and run `HardeningIntegrationTest`. Read which test fails and explain why. Then set it back.
7. **Harder:** make the consumer ignore repeated events by storing each `eventId` in a table with a unique index.

# Part 10: Glossary

| Word | Meaning |
|---|---|
| ACID | The guarantees of a transaction: atomic, consistent, isolated, durable |
| Aggregate | A main object with everything that belongs to it, such as a payment |
| Backoff | Waiting longer after each failed attempt |
| Bean | An object created and managed by Spring |
| Consumer, producer | Programs that read from or write to Kafka |
| DTO | An object that defines API input or output |
| Entity | A class mapped to a table |
| Gateway | The company that actually moves the money, such as Stripe or Razorpay |
| Idempotent | Repeating it has no further effect |
| Migration | A numbered SQL file that changes the database structure |
| Partition | Part of a Kafka topic; order is guaranteed only inside one |
| Principal | The logged-in user |
| Race condition | The result depends on which of two actions happens first |
| Tenant | One customer of a shared system; here, a merchant |
| Topic | A named stream of messages in Kafka |
| Webhook | A request another system sends to you when something happens |
