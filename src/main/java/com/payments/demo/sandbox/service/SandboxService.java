package com.payments.demo.sandbox.service;

import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.payment.api.CreatePaymentRequest;
import com.payments.demo.payment.api.PaymentResponse;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.service.PaymentService;
import com.payments.demo.refund.api.CreateRefundRequest;
import com.payments.demo.refund.service.RefundService;
import com.payments.demo.sandbox.api.CheckoutRequest.Outcome;
import com.payments.demo.webhook.api.WebhookAckResponse;
import com.payments.demo.webhook.service.WebhookService;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Sends the same signed webhooks a real gateway would send, through the same verification code.
 */
@Service
@ConditionalOnProperty(name = "app.sandbox.enabled", havingValue = "true")
public class SandboxService {

    private static final List<SamplePayment> SAMPLES = List.of(
            new SamplePayment(249_900, Outcome.SUCCEEDED, 0),
            new SamplePayment(84_900, Outcome.SUCCEEDED, 84_900),
            new SamplePayment(1_299_000, Outcome.SUCCEEDED, 0),
            new SamplePayment(45_000, Outcome.FAILED, 0),
            new SamplePayment(399_900, Outcome.SUCCEEDED, 120_000),
            new SamplePayment(159_900, Outcome.SUCCEEDED, 0),
            new SamplePayment(720_000, Outcome.SUCCEEDED, 0),
            new SamplePayment(99_900, null, 0),
            new SamplePayment(315_000, Outcome.SUCCEEDED, 65_000)
    );

    private final PaymentService paymentService;
    private final PaymentRepository paymentRepository;
    private final RefundService refundService;
    private final WebhookService webhookService;
    private final WebhookSignatureVerifier signatureVerifier;
    private final ObjectMapper objectMapper;

    public SandboxService(
            PaymentService paymentService,
            PaymentRepository paymentRepository,
            RefundService refundService,
            WebhookService webhookService,
            WebhookSignatureVerifier signatureVerifier,
            ObjectMapper objectMapper
    ) {
        this.paymentService = paymentService;
        this.paymentRepository = paymentRepository;
        this.refundService = refundService;
        this.webhookService = webhookService;
        this.signatureVerifier = signatureVerifier;
        this.objectMapper = objectMapper;
    }

    /**
     * Completes checkout for one of the merchant's payments. The event ID depends only on the payment and the
     * outcome, so calling this repeatedly behaves like a gateway that redelivers one event.
     */
    public WebhookAckResponse checkout(MerchantPrincipal principal, UUID paymentId, Outcome outcome) {
        PaymentResponse payment = paymentService.getPaymentById(principal, paymentId);
        if (payment.gatewayOrderId() == null) {
            throw new InvalidPaymentStateException("Initiate the payment before opening checkout");
        }
        String type = "payment." + outcome.name().toLowerCase(Locale.ROOT);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventId", "evt_sandbox_" + type + "_" + paymentId);
        event.put("eventType", type);
        event.put("gatewayOrderId", payment.gatewayOrderId());
        event.put("amount", payment.amount());
        event.put("currency", payment.currency());

        String body = objectMapper.writeValueAsString(event);
        String gateway = payment.gateway();
        return webhookService.handleWebhook(gateway, signatureVerifier.sign(gateway, body), body);
    }

    /**
     * Gives a new merchant some history by running real payments and refunds through the normal services.
     */
    public void seed(MerchantPrincipal principal) {
        if (paymentRepository.existsByMerchantId(principal.merchantId())) {
            throw new InvalidPaymentStateException("Sample data can only be added to an account without payments");
        }
        for (SamplePayment sample : SAMPLES) {
            UUID id = paymentService.createPayment(
                    principal, new CreatePaymentRequest(sample.amount(), "INR"), null).payment().id();
            if (sample.outcome() == null) {
                continue;
            }
            paymentService.initiatePayment(principal, id);
            checkout(principal, id, sample.outcome());
            if (sample.refund() > 0) {
                refundService.createRefund(
                        principal, id, new CreateRefundRequest(sample.refund(), "Item returned"), null);
            }
        }
    }

    private record SamplePayment(long amount, Outcome outcome, long refund) {
    }
}
