package com.payments.demo.payment.api;

import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.service.CreatePaymentResult;
import com.payments.demo.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * REST endpoints for creating, reading, and processing payments scoped to the authenticated merchant.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final boolean simulationEnabled;

    public PaymentController(
            PaymentService paymentService,
            @Value("${app.payments.simulation-enabled:false}") boolean simulationEnabled
    ) {
        this.paymentService = paymentService;
        this.simulationEnabled = simulationEnabled;
    }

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

    @GetMapping
    public Page<PaymentResponse> getPayments(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @RequestParam(required = false) PaymentStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable
    ) {
        return paymentService.getPayments(principal, status, pageable);
    }

    @GetMapping("/summary")
    public List<PaymentSummary> getSummary(@AuthenticationPrincipal MerchantPrincipal principal) {
        return paymentService.getSummary(principal);
    }

    @GetMapping("/{id}")
    public PaymentResponse getPaymentById(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID id
    ) {
        return paymentService.getPaymentById(principal, id);
    }

    @PostMapping("/{id}/initiate")
    public PaymentResponse initiatePayment(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID id
    ) {
        return paymentService.initiatePayment(principal, id);
    }

    /**
     * Local shortcut that settles a payment without a gateway. It credits the merchant's ledger, so it
     * must stay disabled in production; there only a signed webhook may settle a payment.
     */
    @PostMapping("/{id}/process")
    public PaymentResponse processPayment(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID id,
            @RequestParam(defaultValue = "false") boolean simulateFailure
    ) {
        if (!simulationEnabled) {
            throw new ResourceNotFoundException("Payment simulation is disabled");
        }
        return paymentService.processPayment(principal, id, simulateFailure);
    }
}
