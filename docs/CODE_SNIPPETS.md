# PayFlow: The Code You Must Understand

This file walks through the most important code in PayFlow. Every snippet is copied from the project and links to its file. `// ...` marks lines left out because they repeat an idea or only fill in data.

If annotations, beans or transactions are new to you, read Parts 1 to 3 of the [Complete Guide](COMPLETE_GUIDE.md) first.

**How to study a snippet**

1. Read the problem before the code.
2. Read the code and say in your own words what each block does.
3. Read the explanation, then the "without it" line. If you can explain that line, you understand the snippet.

| If you only have | Read |
|---|---|
| 30 minutes | 1, 5, 9, 12, 13 |
| Two hours | Parts 1 to 5 |
| Interview tomorrow | The "without it" line of every snippet, then the [last section](#ten-lines-to-know-by-heart) |

**Contents**

- [Part 1: A request enters](#part-1-a-request-enters) (1 to 3)
- [Part 2: The payment](#part-2-the-payment) (4 to 7)
- [Part 3: The gateway answers](#part-3-the-gateway-answers) (8 to 11)
- [Part 4: Refunds](#part-4-refunds) (12 to 14)
- [Part 5: Events](#part-5-events) (15 to 18)
- [Part 6: Security](#part-6-security) (19 to 23)
- [Part 7: The web app](#part-7-the-web-app) (24 to 25)
- [Part 8: Tests and Docker](#part-8-tests-and-docker) (26 to 27)

---

# Part 1: A request enters

## 1. The controller

**Problem:** something must turn an HTTP request into a Java method call, and the result back into HTTP.

[`PaymentController.java`](../src/main/java/com/payments/demo/payment/api/PaymentController.java#L47)

```java
@PostMapping
public ResponseEntity<PaymentResponse> createPayment(
        @AuthenticationPrincipal MerchantPrincipal principal,
        @Valid @RequestBody CreatePaymentRequest request,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
) {
    CreatePaymentResult result = paymentService.createPayment(principal, request, idempotencyKey);
    if (result.created()) {
        URI location = URI.create("/api/v1/payments/" + result.payment().id());
        return ResponseEntity.created(location).body(result.payment());
    }
    return ResponseEntity.ok(result.payment());
}
```

- `@PostMapping` connects `POST /api/v1/payments` to this method. The first part of the path is on the class.
- `@RequestBody` turns the JSON body into a Java object. `@Valid` checks its rules first (snippet 2).
- `@AuthenticationPrincipal` is the logged-in merchant. The security filter put it there (snippet 20). The merchant ID is **never** read from the request body, because a client could write anything there.
- A new payment answers `201 Created`. A repeated request answers `200 OK` with the same payment.

**Without it:** nothing is reachable. Notice what is missing: no SQL and no business rules. A controller only translates.

## 2. Input validation

**Problem:** clients send missing, negative and absurd values.

[`CreatePaymentRequest.java`](../src/main/java/com/payments/demo/payment/api/CreatePaymentRequest.java#L12)

```java
public record CreatePaymentRequest(
        @NotNull(message = "amount is required")
        @Positive(message = "amount must be greater than 0")
        @Max(value = 999_999_999_999L, message = "amount is too large")
        Long amount,

        @NotBlank(message = "currency is required")
        @IsoCurrency
        String currency
) {
    public CreatePaymentRequest {
        currency = currency == null ? null : currency.trim();
    }
}
```

- A `record` is a short way to write a class that only carries data.
- Each annotation is one rule. If a rule fails, Spring answers `400` and the controller never runs.
- `amount` is a `Long` in the smallest unit: `49900` means ₹499.00. Never use `double` for money, because `0.1 + 0.2` is not exactly `0.3` in binary.
- `@IsoCurrency` is our own annotation. It accepts real currency codes only.

**Without it:** a payment of `-500` could be stored, and refunding it would create money.

## 3. One place for errors

**Problem:** every error should have the same JSON shape, and no controller should need `try/catch`.

[`GlobalExceptionHandler.java`](../src/main/java/com/payments/demo/common/api/GlobalExceptionHandler.java#L48)

```java
@ExceptionHandler({
        InvalidPaymentStateException.class,
        IdempotencyConflictException.class,
        DuplicateEmailException.class
})
public ResponseEntity<ApiError> handleConflict(
        RuntimeException ex,
        HttpServletRequest request
) {
    return build(HttpStatus.CONFLICT, ex.getMessage(), request);
}
```

- `@RestControllerAdvice` on the class makes it listen to all controllers.
- Services throw exceptions that describe the business problem. This class alone decides the HTTP status.
- `409 Conflict` means: the request is well formed, but it does not fit the current state.

**Without it:** clients would get different error formats, or a `500` with internal details.

---

# Part 2: The payment

## 4. The state machine

**Problem:** a failed payment must never become successful, and an unpaid one must never be refunded.

[`PaymentStatus.java`](../src/main/java/com/payments/demo/payment/domain/PaymentStatus.java#L14)

```java
public boolean canTransitionTo(PaymentStatus target) {
    return switch (this) {
        case CREATED -> target == PROCESSING;
        case PROCESSING -> target == SUCCEEDED || target == FAILED;
        case SUCCEEDED -> target == PARTIALLY_REFUNDED || target == REFUNDED;
        case PARTIALLY_REFUNDED -> target == PARTIALLY_REFUNDED || target == REFUNDED;
        case FAILED, REFUNDED -> false;
    };
}
```

[`Payment.java`](../src/main/java/com/payments/demo/payment/domain/Payment.java#L103)

```java
public void transitionTo(PaymentStatus target) {
    if (!this.status.canTransitionTo(target)) {
        throw new InvalidPaymentStateException(
                "Cannot transition payment from " + this.status + " to " + target
        );
    }
    this.status = target;
}
```

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> PROCESSING
    PROCESSING --> SUCCEEDED
    PROCESSING --> FAILED
    SUCCEEDED --> PARTIALLY_REFUNDED
    SUCCEEDED --> REFUNDED
    PARTIALLY_REFUNDED --> REFUNDED
```

- The enum holds the full list of allowed moves. `Payment` has no `setStatus`, so there is no way around it.
- The `switch` has no `default`. If you add a status and forget it here, the code does not compile.

**Without it:** a late `payment.failed` webhook could overwrite a payment that already succeeded.

## 5. Creating a payment only once

**Problem:** the customer clicks twice, or the app retries after a timeout. Two requests, one purchase.

[`PaymentService.java`](../src/main/java/com/payments/demo/payment/service/PaymentService.java#L75)

```java
if (normalizedKey != null) {
    Optional<Payment> existing = paymentRepository
            .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey);
    if (existing.isPresent()) {
        return replayOrThrowConflict(existing.get(), request.amount(), normalizedCurrency);
    }
}

try {
    Payment saved = transactionOperations.execute(status -> {
        Payment created = paymentRepository.saveAndFlush(
                new Payment(merchantId, request.amount(), normalizedCurrency, normalizedKey)
        );
        // ...
        return created;
    });
    return new CreatePaymentResult(PaymentResponse.from(saved), true);
} catch (DataIntegrityViolationException ex) {
    if (normalizedKey == null) {
        throw ex;
    }
    // Concurrent retry won the unique-key insert; inspect outside the rolled-back tx.
    Payment existing = paymentRepository
            .findByMerchantIdAndIdempotencyKey(merchantId, normalizedKey)
            .orElseThrow(() -> ex);
    return replayOrThrowConflict(existing, request.amount(), normalizedCurrency);
}
```

The database rule that makes it work:

[`V6__add_merchant_id_to_payments.sql`](../src/main/resources/db/migration/V6__add_merchant_id_to_payments.sql#L30)

```sql
CREATE UNIQUE INDEX uq_payments_merchant_idempotency_key
    ON payments (merchant_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
```

1. **Look first.** If this merchant already used the key, return the stored payment.
2. **Insert.** If two requests pass step 1 at the same moment, both try to insert. The unique index accepts one and rejects the other.
3. **Catch the rejection.** `DataIntegrityViolationException` means "someone else won". The loser loads the winner's payment and returns that.

`replayOrThrowConflict` also compares amount and currency. The same key with a different amount is a client bug and gets `409`.

The `catch` is outside the transaction on purpose. After a failed insert PostgreSQL refuses all further queries in that transaction.

**Without it:** checking in Java alone is not enough. Between "does it exist?" and "insert" another request can slip in. Only the database can decide this safely.

## 6. All or nothing

**Problem:** a payment, its audit entry and its event must be saved together or not at all.

[`PaymentService.java`](../src/main/java/com/payments/demo/payment/service/PaymentService.java#L163)

```java
// External gateway calls must run outside any database transaction to avoid holding locks.
GatewayOrderResult order = paymentGateway.createOrder(
        new GatewayOrderRequest(initial.getId(), initial.getAmount(), initial.getCurrency())
);

Payment updated = transactionOperations.execute(status -> {
    Payment payment = findPaymentOrThrow(merchantId, id);
    PaymentStatus previousStatus = payment.getStatus();
    payment.transitionTo(PaymentStatus.PROCESSING);
    payment.assignGatewayOrder(order.gateway(), order.gatewayOrderId());
    Payment saved = paymentRepository.save(payment);

    // ...
    return saved;
});
```

- Everything inside `transactionOperations.execute(...)` is one transaction. If any line throws, the database undoes all of it.
- The gateway call is **before** the transaction. It may take seconds. Inside a transaction it would hold a database connection for that time.
- The payment is loaded again inside the transaction, because it may have changed during the gateway call.

**Without it:** with ten connections and a slow gateway, ten waiting requests would freeze the whole application.

> **`@Transactional` or `TransactionOperations`?** Both start a transaction. The annotation covers a whole method. `TransactionOperations` covers only a block, which is what we need when a method also calls the gateway.

## 7. The version check

**Problem:** two requests load the same payment, both change it, and the second save silently destroys the first.

[`Payment.java`](../src/main/java/com/payments/demo/payment/domain/Payment.java#L56)

```java
@Version
@Column(nullable = false)
private Long version;
```

Hibernate adds the version to each update:

```sql
UPDATE payments SET status = ?, version = 6 WHERE id = ? AND version = 5
```

If someone else saved first, the version is already 6, no row matches, and Hibernate throws. The client gets `409` and can try again. This is called **optimistic locking**: hope for no conflict, and detect it if it happens.

**Without it:** one of the two changes disappears and nobody notices.

---

# Part 3: The gateway answers

## 8. Is this webhook real?

**Problem:** the webhook URL is public. Anyone could send "payment succeeded".

[`WebhookSignatureVerifier.java`](../src/main/java/com/payments/demo/webhook/service/WebhookSignatureVerifier.java#L39)

```java
String providedHex = stripPrefix(signatureHeader.trim()).toLowerCase(Locale.ROOT);
String expectedHex = computeHexHmac(secret, rawPayload);

byte[] providedBytes = providedHex.getBytes(StandardCharsets.UTF_8);
byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);

if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
    throw new InvalidWebhookSignatureException("Invalid webhook signature");
}
```

- The gateway and PayFlow share a secret. The gateway mixes the secret with the message and sends the result, the **signature**. We repeat the calculation and compare.
- The signature covers the exact bytes of the body. The controller therefore receives the raw text, not a parsed object. One changed space gives a different signature.
- `MessageDigest.isEqual` always takes the same time. `equals` stops at the first wrong character, and an attacker could measure that to guess the signature step by step.

**Without it:** anyone who knows the URL can mark orders as paid. Try "Forge a webhook" in the Failure lab.

## 9. Store first, then apply

**Problem:** gateways send the same webhook several times, and our server can crash halfway.

[`WebhookService.java`](../src/main/java/com/payments/demo/webhook/service/WebhookService.java#L145)

```java
private WebhookEvent applyEvent(UUID webhookEventId, ParsedWebhook parsed) {
    return transactionOperations.execute(tx -> {
        WebhookEvent event = webhookEventRepository.findForUpdate(webhookEventId).orElseThrow();
        if (event.getStatus() != WebhookEventStatus.RECEIVED) {
            return event;
        }

        PaymentStatus targetStatus = mapEventType(parsed.eventType());
        if (targetStatus == null) {
            event.markIgnored(null, "Ignored event type: " + parsed.eventType());
            return webhookEventRepository.save(event);
        }
        // ...
        Optional<Payment> match = paymentRepository
                .findByGatewayAndGatewayOrderId(event.getGateway(), parsed.gatewayOrderId());
        if (match.isEmpty()) {
            // The gateway can call back before initiatePayment commits. Stay RECEIVED and retry later.
            event.noteWaiting("Payment not found for gatewayOrderId: " + parsed.gatewayOrderId());
            return webhookEventRepository.save(event);
        }

        Payment payment = match.get();
        Optional<String> rejection = rejectionReason(payment, targetStatus, parsed);
        if (rejection.isPresent()) {
            log.error("Webhook event {} rejected for payment {}: {}",
                    event.getId(), payment.getId(), rejection.get());
            event.markFailed(payment.getId(), rejection.get());
            return webhookEventRepository.save(event);
        }

        settlePayment(event, payment, targetStatus);
        event.markProcessed(payment.getId());
        return webhookEventRepository.save(event);
    });
}
```

1. The raw event was already saved as `RECEIVED` before this method runs.
2. `findForUpdate` locks that event row. Two deliveries of the same event now wait for each other.
3. The status check sends the second one home: the work is already done.
4. The payment change, the ledger entry and `PROCESSED` are saved in one transaction.
5. If the payment is not known yet, the event stays `RECEIVED`, and a job tries again later.

**Without it:** an earlier version of this project treated every second delivery as finished. If the server crashed between "store" and "apply", the customer had paid and the payment stayed `PROCESSING` forever.

## 10. The ledger

**Problem:** a balance stored as one number can become wrong, and nobody can say why.

[`LedgerService.java`](../src/main/java/com/payments/demo/ledger/service/LedgerService.java#L208)

```java
LedgerTransaction tx = ledgerTransactionRepository.saveAndFlush(new LedgerTransaction(
        referenceType,
        referenceId,
        idempotencyKey,
        currency,
        description
));

LedgerEntry debit = new LedgerEntry(tx.getId(), debitAccountId, LedgerEntryType.DEBIT, amount, currency);
LedgerEntry credit = new LedgerEntry(tx.getId(), creditAccountId, LedgerEntryType.CREDIT, amount, currency);
ledgerEntryRepository.saveAll(List.of(debit, credit));
return tx;
```

- Each movement writes two lines with the same amount: a **debit** on one account and a **credit** on the other. This is **double-entry bookkeeping**.
- When a payment succeeds, the merchant's account is credited. A refund does the opposite.
- The balance is not stored. It is `credits - debits`, calculated from the lines.
- `idempotencyKey` is unique, for example `PAYMENT_SUCCEEDED:<id>`. The same payment cannot be booked twice.

**Without it:** you could see that a balance is wrong, but not which movement caused it.

## 11. History that cannot be changed

**Problem:** a bug or a person with database access could edit old entries.

[`V11__create_ledger_tables.sql`](../src/main/resources/db/migration/V11__create_ledger_tables.sql#L50)

```sql
CREATE OR REPLACE FUNCTION prevent_ledger_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'ledger tables are append-only: % on % is not allowed', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;
```

[`V11__create_ledger_tables.sql`](../src/main/resources/db/migration/V11__create_ledger_tables.sql#L62)

```sql
CREATE TRIGGER trg_ledger_entries_no_update_delete
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_mutation();
```

A **trigger** is code that the database runs by itself. This one stops every `UPDATE` and `DELETE` with an error. To correct a mistake you add a new entry, as a real accountant does.

**Without it:** "we never change the ledger" would be a promise in a document. Now it is a rule the database enforces.

---

# Part 4: Refunds

A refund is the hardest part of the project, because money leaves and the gateway's answer can get lost. It has three steps:

```mermaid
sequenceDiagram
    participant P as PayFlow
    participant D as Database
    participant G as Gateway
    P->>D: 1. Lock payment, reserve amount, save PENDING
    Note over D: transaction ends, lock released
    P->>G: 2. Refund, using our refund ID
    G-->>P: Done
    P->>D: 3. SUCCEEDED + ledger + audit + event
```

## 12. Step 1: reserve under a lock

**Problem:** two refunds of ₹300 arrive together for a payment of ₹500.

[`RefundService.java`](../src/main/java/com/payments/demo/refund/service/RefundService.java#L167)

```java
Payment payment = lockPaymentOrThrow(merchantId, paymentId);

// Another request with this key may have finished while we waited for the lock.
Optional<Refund> winner = findByKey(merchantId, key);
if (winner.isPresent()) {
    return new Reservation(winner.get(), payment.getGatewayOrderId(), false);
}

payment.reserveRefund(amount);
paymentRepository.saveAndFlush(payment);
Refund created = refundRepository.saveAndFlush(
        new Refund(paymentId, merchantId, amount, payment.getCurrency(), key, reason));
```

[`PaymentRepository.java`](../src/main/java/com/payments/demo/payment/domain/PaymentRepository.java#L27)

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT p FROM Payment p WHERE p.id = :id AND p.merchantId = :merchantId")
Optional<Payment> findForUpdate(@Param("id") UUID id, @Param("merchantId") UUID merchantId);
```

- `PESSIMISTIC_WRITE` becomes `SELECT ... FOR UPDATE`. The first request holds the row and the second waits.
- The first reserves ₹300. When the second gets the row it sees only ₹200 left, and `reserveRefund` refuses.
- The key is checked again after waiting, because the request we waited for may have been the same one.

**Why a lock here and a version in snippet 7?** With only a version check, both refunds could reach the gateway and one would fail *afterwards*, when the money had already moved. The lock makes them queue *before* the gateway is called.

**Without it:** the merchant refunds ₹600 of a ₹500 payment.

## 13. Step 2: a timeout is not a failure

**Problem:** the gateway did not answer. Did the money move or not? You cannot know.

[`RefundService.java`](../src/main/java/com/payments/demo/refund/service/RefundService.java#L108)

```java
GatewayRefundResult gatewayResult;
try {
    gatewayResult = paymentGateway.refund(toGatewayRequest(refund, reservation.gatewayOrderId()));
} catch (GatewayCallBlockedException ex) {
    // The gateway was never called, so releasing the reservation is safe.
    markRefundFailed(principal, refund, ex.getMessage());
    throw ex;
} catch (GatewayUnavailableException ex) {
    // A lost reply can follow a successful refund. Keep the reservation for RefundRecoveryJob.
    return new CreateRefundResult(RefundResponse.from(refund), true);
}

Refund finalized = finalizeSucceeded(merchantId, principal.role(), refund, gatewayResult);
return new CreateRefundResult(RefundResponse.from(finalized), true);
```

There are three different outcomes:

| What happened | Did money move? | What we do |
|---|---|---|
| The gateway confirmed | Yes | Finish the refund |
| The circuit breaker blocked the call | No, it was never sent | Release the reserved amount |
| Timeout or broken connection | **Unknown** | Keep it `PENDING` and ask again later |

**Without it:** treating the timeout as a failure frees the amount. The merchant tries again, and the customer is refunded twice. This is the best story in the project for an interview.

## 14. Step 3 for lost replies: the recovery job

**Problem:** someone must finish the refunds that stayed `PENDING`.

[`RefundRecoveryJob.java`](../src/main/java/com/payments/demo/refund/service/RefundRecoveryJob.java#L35)

```java
@Scheduled(fixedDelayString = "${app.jobs.refund-recovery-interval:PT1M}")
@SchedulerLock(name = "refund_recovery", lockAtMostFor = "PT10M")
public void run() {
    Instant now = Instant.now();
    int settled = refundService.recoverPendingRefunds(now.minus(MAX_AGE), now.minus(MIN_AGE), BATCH_SIZE);
    if (settled > 0) {
        log.info("Refund recovery settled {} refund(s)", settled);
    }
}
```

[`RefundService.java`](../src/main/java/com/payments/demo/refund/service/RefundService.java#L139)

```java
try {
    String gatewayOrderId = findPaymentOrThrow(refund.getMerchantId(), refund.getPaymentId())
            .getGatewayOrderId();
    GatewayRefundResult result = paymentGateway.refund(toGatewayRequest(refund, gatewayOrderId));
    finalizeSucceeded(null, SYSTEM_ACTOR, refund, result);
    settled++;
} catch (GatewayCallBlockedException ex) {
    log.warn("Refund recovery stopped early: circuit breaker is open");
    break;
} catch (RuntimeException ex) {
    log.warn("Refund {} is still unresolved: {}", refund.getId(), ex.getMessage());
}
```

- `@Scheduled` runs the method every minute.
- `@SchedulerLock` uses a row in PostgreSQL so that only one copy of the application runs it.
- The job sends the **same refund ID** again. The gateway recognises it and returns the first result, so no second refund happens.
- `finalizeSucceeded` checks that the refund is still `PENDING`. If the original request finished in the meantime, nothing happens twice.

**Without it:** a crash at the wrong second leaves the amount reserved forever, and a person must fix it.

---

# Part 5: Events

## 15. The outbox: write

**Problem:** PayFlow must save a payment **and** tell Kafka. If one works and the other fails, the two systems disagree.

[`OutboxService.java`](../src/main/java/com/payments/demo/outbox/service/OutboxService.java#L29)

```java
@Transactional(propagation = Propagation.MANDATORY)
public void enqueue(
        String aggregateType,
        UUID aggregateId,
        String eventType,
        Map<String, Object> data
) {
    Map<String, Object> envelope = new LinkedHashMap<>();
    // Delivery is at-least-once, so consumers use eventId to recognise a repeated message.
    envelope.put("eventId", UUID.randomUUID());
    envelope.put("aggregateType", aggregateType);
    envelope.put("aggregateId", aggregateId);
    envelope.put("eventType", eventType);
    envelope.put("occurredAt", Instant.now().toString());
    envelope.put("data", data);

    String payload = objectMapper.writeValueAsString(envelope);
    outboxEventRepository.save(new OutboxEvent(aggregateType, aggregateId, eventType, payload));
}
```

- The event is not sent. It is saved as a row in `outbox_events`, in the same transaction as the payment. Both are saved or neither is.
- `MANDATORY` means "a transaction must already be running". Calling this method without one is an error, so nobody can use it wrongly.
- `eventId` lets a receiver recognise a message it has already seen.

**Without it:** if the server stops between saving and sending, the payment exists and no other system ever hears about it.

## 16. The outbox: send

**Problem:** the saved events must reach Kafka, also after Kafka was down for hours.

[`OutboxRelay.java`](../src/main/java/com/payments/demo/outbox/service/OutboxRelay.java#L77)

```java
try {
    // Partition key = aggregateId preserves event ordering per payment in Kafka.
    kafkaTemplate.send(topic, event.getAggregateId().toString(), event.getPayload())
            .get(5, TimeUnit.SECONDS);

    transactionOperations.executeWithoutResult(tx -> {
        OutboxEvent fresh = outboxEventRepository.findById(event.getId()).orElseThrow();
        fresh.markSent(Instant.now());
        outboxEventRepository.save(fresh);
    });
    published++;
} catch (Exception ex) {
    log.warn("Failed to relay outbox event {} (attempt {}): {}",
            event.getId(), event.getRetryCount() + 1, ex.getMessage());
    transactionOperations.executeWithoutResult(tx -> {
        OutboxEvent fresh = outboxEventRepository.findById(event.getId()).orElseThrow();
        fresh.recordFailure(ex.getMessage(), maxRetries, Instant.now());
        outboxEventRepository.save(fresh);
    });
    // Usually the broker is down. Stop here: it keeps per-aggregate order and avoids waiting
    // for a timeout on every remaining event. The next poll skips the event that is backing off.
    break;
}
```

- A scheduled method calls this every two seconds.
- `.get(5, SECONDS)` waits until Kafka confirms. Only then is the event marked `SENT`.
- The payment ID is the Kafka key. Messages with the same key keep their order.
- On an error the loop stops. If it continued, `PAYMENT_SUCCEEDED` could arrive before `PAYMENT_CREATED`.

**What can still happen:** a crash after `send` and before `markSent` sends the event twice. This is **at-least-once delivery**. Receivers must ignore an `eventId` they already know.

**Without it:** you can test it. Stop Kafka, create a payment, and look at its page: the event is pending. Start Kafka and it is sent.

## 17. A query that keeps the order

**Problem:** while an old event waits for its retry, a newer one of the same payment must wait too.

[`OutboxEventRepository.java`](../src/main/java/com/payments/demo/outbox/domain/OutboxEventRepository.java#L23)

```java
@Query("""
        SELECT e FROM OutboxEvent e
        WHERE e.status = com.payments.demo.outbox.domain.OutboxEventStatus.PENDING
          AND e.nextRetryAt <= :now
          AND NOT EXISTS (
              SELECT 1 FROM OutboxEvent earlier
              WHERE earlier.aggregateId = e.aggregateId
                AND earlier.status = com.payments.demo.outbox.domain.OutboxEventStatus.PENDING
                AND earlier.createdAt < e.createdAt
                AND earlier.nextRetryAt > :now
          )
        ORDER BY e.createdAt ASC
        """)
List<OutboxEvent> findPublishable(@Param("now") Instant now, Limit limit);
```

Read it as: "pending events that are due, except those with an **older** event of the same payment still waiting". `NOT EXISTS` is true when the inner query finds nothing.

This is JPQL. It looks like SQL but uses Java class and field names (`OutboxEvent`, `nextRetryAt`).

**Without it:** one network error could turn the order of a payment's history around.

## 18. When a message cannot be processed

**Problem:** one broken message must not block all messages behind it.

[`KafkaConsumerConfig.java`](../src/main/java/com/payments/demo/outbox/consumer/KafkaConsumerConfig.java#L39)

```java
DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
        kafkaTemplate,
        (record, ex) -> new TopicPartition(record.topic() + ".DLT", -1)
);
DefaultErrorHandler errorHandler = new DefaultErrorHandler(
        recoverer,
        new FixedBackOff(backoffMs, maxRetries)
);
errorHandler.addNotRetryableExceptions(InvalidEventPayloadException.class);
return errorHandler;
```

- A failed message is tried again three times with a short pause.
- After that it goes to `payment.events.DLT`, the **dead-letter topic**, and the consumer continues.
- Invalid JSON goes there at once. It will not become valid by waiting.

**Without it:** the consumer would stop at the bad message or lose it without a trace.

---

# Part 6: Security

## 19. Who may do what

**Problem:** each URL needs a clear rule.

[`SecurityConfig.java`](../src/main/java/com/payments/demo/common/security/SecurityConfig.java#L75)

```java
        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/**").permitAll()
        .requestMatchers("/api/v1/audit-logs/**", "/api/v1/reconciliation/**").hasAnyRole("ADMIN", "AUDITOR")
        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
        .requestMatchers(
                "/api/v1/payments/**",
                "/api/v1/refunds/**",
                "/api/v1/ledger/**",
                "/api/v1/sandbox/**",
                "/api/v1/api-keys/**"
        ).hasAnyRole("MERCHANT", "ADMIN")
        .anyRequest().authenticated()
)
.addFilterBefore(authFilter, UsernamePasswordAuthenticationFilter.class)
.addFilterAfter(rateLimitFilter, JwtAndApiKeyAuthenticationFilter.class)
.build();
```

- The rules are checked from top to bottom and the first match wins.
- The last rule, `anyRequest().authenticated()`, closes everything that was not mentioned. A new endpoint is protected even if you forget it.
- `401` means "I don't know who you are". `403` means "I know you, and you may not do this".
- `addFilterBefore` puts our login filter into the chain. The rate limiter comes after it, so it can count per merchant.

**Without it:** a new controller would be open to everybody.

## 20. The login filter

**Problem:** HTTP has no memory. Every request must prove who sent it.

[`JwtAndApiKeyAuthenticationFilter.java`](../src/main/java/com/payments/demo/common/security/JwtAndApiKeyAuthenticationFilter.java#L43)

```java
if (SecurityContextHolder.getContext().getAuthentication() == null) {
    resolvePrincipal(request).ifPresent(principal -> {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal,
                null,
                principal.authorities()
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    });
}
filterChain.doFilter(request, response);
```

[`JwtService.java`](../src/main/java/com/payments/demo/common/security/JwtService.java#L51)

```java
public Optional<MerchantPrincipal> parseToken(String token) {
    try {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        UUID merchantId = UUID.fromString(claims.getSubject());
        String email = claims.get("email", String.class);
        String role = claims.get("role", String.class);
        if (email == null || role == null) {
            return Optional.empty();
        }
        return Optional.of(new MerchantPrincipal(merchantId, email, role));
    } catch (JwtException | IllegalArgumentException ex) {
        return Optional.empty();
    }
}
```

- The filter runs before every controller. It reads the token and stores the merchant in the `SecurityContextHolder`.
- `verifyWith(signingKey)` checks the signature. If someone changes the role in the token, the signature no longer fits.
- A bad token gives `Optional.empty()`. The filter does not answer by itself; the rules in snippet 19 then decide whether the URL needs a login.

**Without it:** you would have to check the login in every controller, and one day you would forget one.

A JWT is signed but **not encrypted**. Anyone can read it, so never put a secret inside.

## 21. One merchant cannot see another

**Problem:** merchant A knows the ID of a payment of merchant B.

[`PaymentService.java`](../src/main/java/com/payments/demo/payment/service/PaymentService.java#L248)

```java
private Payment findPaymentOrThrow(UUID merchantId, UUID id) {
    return paymentRepository.findByIdAndMerchantId(id, merchantId)
            .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + id));
}
```

- The query asks for the ID **and** the merchant. A foreign payment is simply not found.
- The answer is `404`, not `403`. A `403` would confirm that the payment exists.
- Spring Data writes the SQL from the method name `findByIdAndMerchantId`.

**Without it:** changing the ID in the URL would show other people's data. This mistake is so common that it has a name: **IDOR**, insecure direct object reference.

## 22. Login without hints

**Problem:** an attacker wants to find out which emails have an account.

[`MerchantAuthService.java`](../src/main/java/com/payments/demo/merchant/service/MerchantAuthService.java#L126)

```java
// Always run BCrypt, so response time does not reveal whether the email exists.
String hash = merchant == null ? unknownUserHash : merchant.getPasswordHash();
boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
if (merchant == null || !passwordMatches) {
    throw new BadCredentialsException("Invalid email or password");
}

return issueAuthResponse(merchant);
```

- BCrypt is slow on purpose, so guessing millions of passwords takes very long.
- For an unknown email we still check against a fixed hash. Otherwise the answer would come faster, and the speed alone would reveal that the email is unknown.
- The message is the same in both cases.

**Without it:** the attacker first collects valid emails and then attacks only those.

## 23. The rate limiter

**Problem:** one client sends thousands of requests, and we may run several servers that must count together.

[`FixedWindowRedisRateLimiter.java`](../src/main/java/com/payments/demo/common/security/FixedWindowRedisRateLimiter.java#L22)

```java
"""
local current = redis.call('INCR', KEYS[1])
if current == 1 then
    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
end
local ttl = redis.call('TTL', KEYS[1])
return {current, ttl}
""",
```

- This is **Lua**, a small language that runs inside Redis. Redis runs the whole script without interruption.
- `INCR` adds one. The first request in a window also sets an end time, and after that the counter disappears.
- When the count is above the limit the client gets `429 Too Many Requests` and a `Retry-After` header.
- If Redis is down, requests are allowed. Losing the limit for a while is better than refusing every payment.

**Without it:** if you sent `INCR` and `EXPIRE` as two commands and the server crashed between them, the counter would never end and the merchant would stay blocked.

---

# Part 7: The web app

The web app is plain HTML, CSS and JavaScript in `src/main/resources/static`. Spring Boot serves these files from the same jar, so there is nothing extra to build or deploy.

## 24. One function for all requests

**Problem:** every request needs the token, JSON handling and the same reaction to an expired login.

[`api.js`](../src/main/resources/static/app/api.js#L42)

```js
async function call(method, path, options) {
  const { status, body } = await raw(method, path, options);
  if (status === 401 && session) {
    setSession(null);
    location.hash = '';
    dispatchEvent(new Event('session-ended'));
  }
  if (status >= 400) throw new ApiError(status, body);
  return body;
}
```

- `raw` sends the request and adds `Authorization: Bearer <token>`. `call` adds the error handling.
- After a `401` the session is deleted and the login page appears.
- The token is kept in `sessionStorage` and disappears when the tab is closed. Scripts on the page can read it, so SecurityConfig sends a **Content Security Policy** that allows only our own scripts.

**Without it:** each page would handle errors in its own way, and one would forget.

## 25. Money without rounding errors

**Problem:** the user types `499.50` and the API needs `49950`.

[`ui.js`](../src/main/resources/static/app/ui.js#L55)

```js
export function toMinor(text, currency) {
  const places = digits(currency);
  const match = text.trim().replaceAll(',', '').match(/^(\d+)(?:\.(\d+))?$/);
  if (!match || (match[2] ?? '').length > places) return null;
  const value = Number(match[1] + (match[2] ?? '').padEnd(places, '0'));
  return Number.isSafeInteger(value) && value > 0 ? value : null;
}
```

The number is built from **text**. It adds missing zeros and removes the dot. The obvious way, `value * 100`, is wrong for some values: in JavaScript `1.15 * 100` is `114.99999999999999`.

**Without it:** some payments would be one paisa too low.

---

# Part 8: Tests and Docker

## 26. Proving that a race is safe

**Problem:** "it works on my machine" says nothing about eight requests in the same moment.

[`ConcurrencyIntegrationTest.java`](../src/test/java/com/payments/demo/payment/ConcurrencyIntegrationTest.java#L102)

```java
@Test
void concurrentIdempotentCreatesProduceSinglePaymentAndOutboxEvent() throws Exception {
    String bearer = registerMerchant("conc-idem@payflow.test");
    int threads = 8;

    List<MvcResult> results = runConcurrently(threads, () -> mockMvc.perform(post("/api/v1/payments")
                    .header(HttpHeaders.AUTHORIZATION, bearer)
                    .header("Idempotency-Key", "race-key-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"amount\":75000,\"currency\":\"INR\"}"))
            .andReturn());

    long createdCount = results.stream().filter(r -> r.getResponse().getStatus() == 201).count();
    long replayedCount = results.stream().filter(r -> r.getResponse().getStatus() == 200).count();
    assertThat(createdCount).isEqualTo(1);
    assertThat(replayedCount).isEqualTo(threads - 1);

    Set<String> returnedIds = results.stream()
            .map(r -> readJson(r).get("id").asString())
            .collect(Collectors.toSet());
    assertThat(returnedIds).hasSize(1);
    assertThat(paymentRepository.count()).isEqualTo(1);
    assertThat(outboxEventRepository.count()).isEqualTo(1);
}
```

- Eight threads send the same request with the same key.
- The test checks the answers (one `201`, seven `200`) **and** the database (one payment, one event).
- It runs against a real PostgreSQL, started by Testcontainers. A fake database would not have the unique index that makes this safe.

**Without it:** someone could remove the `catch` block of snippet 5 and not notice. Tests that send one request at a time would still pass.

## 27. The image for the server

**Problem:** the server should run exactly what you built, without installing Java or Maven there.

[`Dockerfile`](../Dockerfile#L2)

```dockerfile
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
# Tests need Docker (Testcontainers), so CI runs them before this image is built.
RUN mvn -B -q package -DskipTests \
    && java -Djarmode=tools -jar target/payflow.jar extract --layers --destination extracted

# Stage 2: only a Java runtime and the application, running as a non-root user.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S payflow && adduser -S payflow -G payflow
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER payflow
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD wget -qO- "http://127.0.0.1:${MANAGEMENT_SERVER_PORT:-${PORT:-8080}}/actuator/health/liveness" || exit 1
ENTRYPOINT ["java", "-jar", "payflow.jar"]
```

- **Two stages.** The first has Maven and builds the jar. The second has only a Java runtime and copies the result, so the image is smaller.
- `pom.xml` is copied before `src`. Docker keeps the downloaded libraries until `pom.xml` changes, so most builds are quick.
- `USER payflow`: the application does not run as administrator. A break-in can do less damage.
- `HEALTHCHECK` lets Docker see whether the application is alive.

**Without it:** you would install everything by hand on each server, and each would be a little different.

---

# Ten lines to know by heart

Cover the right side and try to explain each one.

| Code | Why it is there |
|---|---|
| `CREATE UNIQUE INDEX ... (merchant_id, idempotency_key)` | Only the database can stop two identical requests in the same moment |
| `catch (DataIntegrityViolationException ex)` | The other request won, so return its payment |
| `@Version` | Notices that someone else changed the row |
| `@Lock(PESSIMISTIC_WRITE)` | Makes refunds of one payment queue up |
| `catch (GatewayUnavailableException ex)` returns `PENDING` | A timeout does not mean failure |
| `@Transactional(propagation = MANDATORY)` | An event may only be saved together with its business change |
| `break` in the relay's `catch` | Keeps events in order |
| `MessageDigest.isEqual` | Comparison time must not reveal the signature |
| `findByIdAndMerchantId` | One merchant cannot open another's data |
| `.anyRequest().authenticated()` | A forgotten endpoint is closed, not open |

# Break it yourself

Reading is not enough. Make one change, run the test, watch it fail, and undo the change.

| Change | Run | What you learn |
|---|---|---|
| Remove the `catch` in snippet 5 | `.\mvnw.cmd test -Dtest=ConcurrencyIntegrationTest` | Why checking first is not enough |
| Let `FAILED` move to `SUCCEEDED` in snippet 4 | `.\mvnw.cmd test -Dtest=PaymentTest` | How the state machine is protected |
| Remove the amount check in `rejectionReason` | `.\mvnw.cmd test -Dtest=HardeningIntegrationTest` | A real signature can still carry a wrong amount |
| Remove `break` in snippet 16 | `.\mvnw.cmd test -Dtest=OutboxRelayTest` | Why the relay stops at an error |

`PaymentTest` and `OutboxRelayTest` need nothing else. The other two need Docker running.
