package com.payments.demo.common.config;

import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.outbox.domain.OutboxEventStatus;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.refund.domain.RefundStatus;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.domain.WebhookEventStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Exposes backlogs that should normally be close to zero, so they can be graphed and alerted on.
 */
@Component
public class OperationalMetrics implements MeterBinder {

    private final OutboxEventRepository outboxEvents;
    private final RefundRepository refunds;
    private final WebhookEventRepository webhookEvents;

    public OperationalMetrics(
            OutboxEventRepository outboxEvents,
            RefundRepository refunds,
            WebhookEventRepository webhookEvents
    ) {
        this.outboxEvents = outboxEvents;
        this.refunds = refunds;
        this.webhookEvents = webhookEvents;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        gauge(registry, "payflow.outbox.pending", "Events waiting to reach Kafka",
                () -> outboxEvents.countByStatus(OutboxEventStatus.PENDING));
        gauge(registry, "payflow.outbox.failed", "Events that exhausted their retries",
                () -> outboxEvents.countByStatus(OutboxEventStatus.FAILED));
        gauge(registry, "payflow.refunds.pending", "Refunds without a confirmed gateway outcome",
                () -> refunds.countByStatus(RefundStatus.PENDING));
        gauge(registry, "payflow.webhooks.unapplied", "Webhooks stored but not applied yet",
                () -> webhookEvents.countByStatus(WebhookEventStatus.RECEIVED));
    }

    private static void gauge(MeterRegistry registry, String name, String description, Supplier<Number> value) {
        Gauge.builder(name, value).description(description).register(registry);
    }
}
