package com.payments.demo.trace.service;

import com.payments.demo.audit.domain.AuditLogRepository;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.ledger.domain.LedgerEntry;
import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.payment.service.PaymentService;
import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.trace.api.TraceStep;
import com.payments.demo.trace.api.TraceStep.Kind;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Collects a payment's audit entries, webhooks, ledger postings and Kafka events into one timeline.
 */
@Service
public class TraceService {

    private final PaymentService paymentService;
    private final RefundRepository refunds;
    private final AuditLogRepository auditLogs;
    private final WebhookEventRepository webhookEvents;
    private final LedgerTransactionRepository ledgerTransactions;
    private final LedgerEntryRepository ledgerEntries;
    private final OutboxEventRepository outboxEvents;

    public TraceService(
            PaymentService paymentService,
            RefundRepository refunds,
            AuditLogRepository auditLogs,
            WebhookEventRepository webhookEvents,
            LedgerTransactionRepository ledgerTransactions,
            LedgerEntryRepository ledgerEntries,
            OutboxEventRepository outboxEvents
    ) {
        this.paymentService = paymentService;
        this.refunds = refunds;
        this.auditLogs = auditLogs;
        this.webhookEvents = webhookEvents;
        this.ledgerTransactions = ledgerTransactions;
        this.ledgerEntries = ledgerEntries;
        this.outboxEvents = outboxEvents;
    }

    @Transactional(readOnly = true)
    public List<TraceStep> trace(MerchantPrincipal principal, UUID paymentId) {
        // Throws 404 for another merchant's payment, so nothing below can leak across tenants.
        paymentService.getPaymentById(principal, paymentId);

        // The payment itself plus its refunds: every record we want points at one of these IDs.
        List<UUID> ids = new ArrayList<>(List.of(paymentId));
        refunds.findAllByPaymentId(paymentId).stream().map(Refund::getId).forEach(ids::add);

        List<TraceStep> steps = new ArrayList<>();
        auditLogs.findAllByEntityIdIn(ids).forEach(log -> steps.add(new TraceStep(
                log.getCreatedAt(), Kind.AUDIT, log.getAction(), log.getReason(), log.getNewValue())));
        webhookEvents.findAllByPaymentId(paymentId).forEach(event -> steps.add(new TraceStep(
                event.getReceivedAt(), Kind.WEBHOOK, event.getEventType(),
                event.getFailureReason() == null ? event.getEventId() : event.getFailureReason(),
                event.getStatus().name())));
        outboxEvents.findAllByAggregateIdIn(ids).forEach(event -> steps.add(new TraceStep(
                event.getCreatedAt(), Kind.EVENT, event.getEventType(),
                "attempts failed: " + event.getRetryCount(), event.getStatus().name())));
        ledgerTransactions.findAllByReferenceIdIn(ids).forEach(tx -> steps.add(new TraceStep(
                tx.getCreatedAt(), Kind.LEDGER, tx.getReferenceType() + "_POSTED",
                describe(ledgerEntries.findAllByTransactionId(tx.getId())), "BALANCED")));

        steps.sort(Comparator.comparing(TraceStep::at));
        return steps;
    }

    private static String describe(List<LedgerEntry> entries) {
        return entries.stream()
                .map(entry -> entry.getEntryType() + " " + entry.getAmount() + " " + entry.getCurrency())
                .sorted(Comparator.reverseOrder())
                .collect(Collectors.joining(", "));
    }
}
