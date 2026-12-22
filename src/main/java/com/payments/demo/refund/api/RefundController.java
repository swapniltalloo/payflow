package com.payments.demo.refund.api;

import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.refund.service.CreateRefundResult;
import com.payments.demo.refund.service.RefundService;
import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/**
 * REST endpoints for creating and querying merchant-scoped refunds.
 */
@RestController
@RequestMapping("/api/v1")
public class RefundController {

    private final RefundService refundService;

    public RefundController(RefundService refundService) {
        this.refundService = refundService;
    }

    @PostMapping("/payments/{paymentId}/refunds")
    public ResponseEntity<RefundResponse> createRefund(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID paymentId,
            @Valid @RequestBody CreateRefundRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        CreateRefundResult result = refundService.createRefund(principal, paymentId, request, idempotencyKey);
        if (result.created()) {
            URI location = URI.create("/api/v1/refunds/" + result.refund().id());
            return ResponseEntity.created(location).body(result.refund());
        }
        return ResponseEntity.ok(result.refund());
    }

    @GetMapping("/payments/{paymentId}/refunds")
    public Page<RefundResponse> getRefundsForPayment(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID paymentId,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable
    ) {
        return refundService.getRefundsForPayment(principal, paymentId, pageable);
    }

    @GetMapping("/refunds/{refundId}")
    public RefundResponse getRefundById(
            @AuthenticationPrincipal MerchantPrincipal principal,
            @PathVariable UUID refundId
    ) {
        return refundService.getRefundById(principal, refundId);
    }
}
