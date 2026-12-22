package com.payments.demo.reconciliation.api;

import com.payments.demo.reconciliation.service.ReconciliationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin/auditor endpoint executing on-demand financial reconciliation across payments, refunds, and ledger.
 */
@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationService reconciliationService;

    public ReconciliationController(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @GetMapping("/report")
    public ReconciliationReport getReport() {
        return reconciliationService.runReport();
    }
}
