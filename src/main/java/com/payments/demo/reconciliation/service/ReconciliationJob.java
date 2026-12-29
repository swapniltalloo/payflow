package com.payments.demo.reconciliation.service;

import com.payments.demo.reconciliation.api.ReconciliationReport;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs reconciliation every night and logs an error for each mismatch so it can trigger an alert.
 */
@Component
@ConditionalOnProperty(name = "app.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final ReconciliationService reconciliationService;

    public ReconciliationJob(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @Scheduled(cron = "${app.jobs.reconciliation-cron:0 30 1 * * *}", zone = "UTC")
    @SchedulerLock(name = "nightly_reconciliation", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void run() {
        ReconciliationReport report = reconciliationService.runReport();
        if (report.healthy()) {
            log.info("Reconciliation healthy: {} payments checked", report.totalPaymentsChecked());
            return;
        }
        log.error("Reconciliation found {} mismatch(es)", report.mismatches().size());
        report.mismatches().forEach(mismatch -> log.error("Reconciliation mismatch: {}", mismatch));
    }
}
