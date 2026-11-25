package com.payments.demo.payment.api;

import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.service.CreatePaymentResult;
import com.payments.demo.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/**
 * REST endpoints for creating, reading, and processing payments.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> createPayment(
            @Valid @RequestBody CreatePaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        CreatePaymentResult result = paymentService.createPayment(request, idempotencyKey);
        if (result.created()) {
            URI location = URI.create("/api/v1/payments/" + result.payment().id());
            return ResponseEntity.created(location).body(result.payment());
        }
        return ResponseEntity.ok(result.payment());
    }

    @GetMapping
    public Page<PaymentResponse> getPayments(
            @RequestParam(required = false) PaymentStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable
    ) {
        return paymentService.getPayments(status, pageable);
    }

    @GetMapping("/{id}")
    public PaymentResponse getPaymentById(@PathVariable UUID id) {
        return paymentService.getPaymentById(id);
    }

    @PostMapping("/{id}/process")
    public PaymentResponse processPayment(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "false") boolean simulateFailure
    ) {
        return paymentService.processPayment(id, simulateFailure);
    }
}