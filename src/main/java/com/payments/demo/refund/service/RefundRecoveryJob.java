package com.payments.demo.refund.service;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Periodically resolves refunds stuck in PENDING after a lost gateway reply or an application crash.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class RefundRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(RefundRecoveryJob.class);
    private static final int BATCH_SIZE = 20;

    /** Long enough that the original request has normally finished. */
    private static final Duration MIN_AGE = Duration.ofMinutes(2);

    /** Providers may forget idempotency keys after 24 hours, so stop repeating the call before that. */
    static final Duration MAX_AGE = Duration.ofHours(23);

    private final RefundService refundService;

    public RefundRecoveryJob(RefundService refundService) {
        this.refundService = refundService;
    }

    @Scheduled(fixedDelayString = "${app.jobs.refund-recovery-interval:PT1M}")
    @SchedulerLock(name = "refund_recovery", lockAtMostFor = "PT10M")
    public void run() {
        Instant now = Instant.now();
        int settled = refundService.recoverPendingRefunds(now.minus(MAX_AGE), now.minus(MIN_AGE), BATCH_SIZE);
        if (settled > 0) {
            log.info("Refund recovery settled {} refund(s)", settled);
        }
    }
}
