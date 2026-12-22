package com.payments.demo.refund.service;

import com.payments.demo.refund.api.RefundResponse;

/**
 * Result of a refund creation call distinguishing a newly created refund from an idempotent replay.
 */
public record CreateRefundResult(RefundResponse refund, boolean created) {
}
