package com.payments.demo.webhook;

import com.payments.demo.audit.domain.AuditLog;
import com.payments.demo.audit.domain.AuditLogRepository;
import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.webhook.api.WebhookController;
import com.payments.demo.webhook.domain.WebhookEvent;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.domain.WebhookEventStatus;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class WebhookIntegrationTest {

    static {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @BeforeEach
    void cleanDb() {
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
    }

    @Test
    void initiatesPaymentVerifiesSignedWebhookDeduplicatesAndProtectsStateMachine() throws Exception {
        // 1. Register merchant
        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Webhook Shop\",\"email\":\"shop@payflow.test\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String bearer = "Bearer " + objectMapper.readTree(authResult.getResponse().getContentAsString())
                .get("token").asString();

        // 2. Create payment -> CREATED
        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "wh-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":75000,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andReturn();
        UUID paymentId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asString()
        );

        // 3. Initiate payment -> PROCESSING with gateway & gatewayOrderId
        MvcResult initResult = mockMvc.perform(post("/api/v1/payments/" + paymentId + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.gateway").value("mock"))
                .andReturn();
        String gatewayOrderId = objectMapper.readTree(initResult.getResponse().getContentAsString())
                .get("gatewayOrderId").asString();
        assertThat(gatewayOrderId).startsWith("gw_ord_");

        // Re-initiating a PROCESSING payment returns 409 Conflict
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isConflict());

        // 4. Forged webhook signature -> 401 and nothing stored
        String rawSucceededPayload = "{\"eventId\":\"evt_int_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\""
                + gatewayOrderId + "\"}";
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, "forged-signature")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawSucceededPayload))
                .andExpect(status().isUnauthorized());
        assertThat(webhookEventRepository.count()).isZero();

        // 5. Valid signed webhook -> 200 PROCESSED, payment SUCCEEDED, raw payload & audit stored
        String validSig = signatureVerifier.sign("mock", rawSucceededPayload);
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawSucceededPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.duplicate").value(false));

        Payment succeededPayment = paymentRepository.findById(paymentId).orElseThrow();
        assertThat(succeededPayment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        long versionAfterSuccess = succeededPayment.getVersion();

        WebhookEvent storedEvent = webhookEventRepository.findByGatewayAndEventId("mock", "evt_int_1").orElseThrow();
        assertThat(storedEvent.getPayload()).isEqualTo(rawSucceededPayload);
        assertThat(storedEvent.getStatus()).isEqualTo(WebhookEventStatus.PROCESSED);
        assertThat(storedEvent.getPaymentId()).isEqualTo(paymentId);

        List<AuditLog> audits = auditLogRepository
                .findAllByEntityTypeAndEntityId("PAYMENT", paymentId, Pageable.unpaged())
                .getContent();
        assertThat(audits).extracting(AuditLog::getAction)
                .containsExactlyInAnyOrder("PAYMENT_CREATED", "PAYMENT_INITIATED", "PAYMENT_WEBHOOK_SUCCEEDED");

        // 6. Replay same webhook eventId -> 200 duplicate=true, version unchanged
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawSucceededPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.status").value("PROCESSED"));
        assertThat(paymentRepository.findById(paymentId).orElseThrow().getVersion())
                .isEqualTo(versionAfterSuccess);
        assertThat(webhookEventRepository.count()).isEqualTo(1);

        // 7. Signed payment.failed after SUCCEEDED -> state machine blocks transition, event marked FAILED
        String rawFailedPayload = "{\"eventId\":\"evt_int_2\",\"eventType\":\"payment.failed\",\"gatewayOrderId\":\""
                + gatewayOrderId + "\"}";
        String failedSig = signatureVerifier.sign("mock", rawFailedPayload);
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, failedSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawFailedPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.duplicate").value(false));

        assertThat(paymentRepository.findById(paymentId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        WebhookEvent failedEvent = webhookEventRepository.findByGatewayAndEventId("mock", "evt_int_2").orElseThrow();
        assertThat(failedEvent.getStatus()).isEqualTo(WebhookEventStatus.FAILED);
        assertThat(failedEvent.getFailureReason()).contains("Cannot transition payment from SUCCEEDED to FAILED");
    }
}
