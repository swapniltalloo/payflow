package com.payments.demo.trace.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.trace.service.TraceService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Shows everything the system recorded about one of the merchant's payments.
 */
@RestController
@RequestMapping("/api/v1/payments/{paymentId}/trace")
public class TraceController {

    private final TraceService traceService;

    public TraceController(TraceService traceService) {
        this.traceService = traceService;
    }

    @GetMapping
    public List<TraceStep> getTrace(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID paymentId
    ) {
        return traceService.trace(principal, paymentId);
    }
}
