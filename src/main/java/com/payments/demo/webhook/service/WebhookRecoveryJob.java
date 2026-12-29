package com.payments.demo.webhook.service;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Periodically applies webhook events that were stored but never applied to a payment.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class WebhookRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(WebhookRecoveryJob.class);
    private static final int BATCH_SIZE = 50;
    private static final Duration MIN_AGE = Duration.ofSeconds(30);
    private static final Duration GIVE_UP_AFTER = Duration.ofHours(24);

    private final WebhookService webhookService;

    public WebhookRecoveryJob(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @Scheduled(fixedDelayString = "${app.jobs.webhook-recovery-interval:PT30S}")
    @SchedulerLock(name = "webhook_recovery", lockAtMostFor = "PT5M")
    public void run() {
        Instant now = Instant.now();
        int resolved = webhookService.recoverUnappliedEvents(now.minus(MIN_AGE), now.minus(GIVE_UP_AFTER), BATCH_SIZE);
        if (resolved > 0) {
            log.info("Webhook recovery resolved {} event(s)", resolved);
        }
    }
}
