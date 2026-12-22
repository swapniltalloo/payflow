package com.payments.demo.refund;

import com.payments.demo.audit.domain.AuditLogRepository;
import com.payments.demo.ledger.domain.LedgerEntryRepository;
import com.payments.demo.ledger.domain.LedgerTransactionRepository;
import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.Merchant;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.merchant.domain.MerchantRole;
import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.refund.domain.RefundRepository;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "app.security.rate-limit.enabled=false"
})
class RefundAndLedgerIntegrationTest {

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
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @BeforeEach
    void setUp() {
        refundRepository.deleteAll();
        outboxEventRepository.deleteAll();
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
    }

    @Test
    void endToEndPaymentToPartialAndFullRefundUpdatesLedgerOutboxAndReconciliation() throws Exception {
        String merchantTokenA = registerAndGetBearer("Shop A", "shopa-p5@payflow.test");
        String merchantTokenB = registerAndGetBearer("Shop B", "shopb-p5@payflow.test");
        String auditorToken = createAuditorAndGetBearer("auditor-p5@payflow.test");

        // 1. Create -> initiate -> succeed via signed webhook (49900 INR)
        MvcResult createRes = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .header("Idempotency-Key", "p5-pay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID paymentId = UUID.fromString(
                objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asString()
        );

        MvcResult initRes = mockMvc.perform(post("/api/v1/payments/" + paymentId + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andReturn();
        String gatewayOrderId = objectMapper.readTree(initRes.getResponse().getContentAsString())
                .get("gatewayOrderId").asString();

        String webhookBody = "{\"eventId\":\"evt_p5_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\""
                + gatewayOrderId + "\"}";
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header("X-Webhook-Signature", signatureVerifier.sign("mock", webhookBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"));

        // 2. Merchant ledger reflects +49900 INR balance
        mockMvc.perform(get("/api/v1/ledger/balances")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].currency").value("INR"))
                .andExpect(jsonPath("$[0].totalCredits").value(49900))
                .andExpect(jsonPath("$[0].totalDebits").value(0))
                .andExpect(jsonPath("$[0].availableBalance").value(49900));

        // 3. Partial refund of 15000 INR -> payment PARTIALLY_REFUNDED, balance 34900
        MvcResult ref1Res = mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .header("Idempotency-Key", "p5-ref-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":15000,\"reason\":\"Partial return\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.amount").value(15000))
                .andReturn();
        UUID refund1Id = UUID.fromString(
                objectMapper.readTree(ref1Res.getResponse().getContentAsString()).get("id").asString()
        );

        // Idempotent replay -> 200 OK, mismatched amount -> 409
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .header("Idempotency-Key", "p5-ref-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":15000,\"reason\":\"Partial return\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(refund1Id.toString()));

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .header("Idempotency-Key", "p5-ref-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":16000}"))
                .andExpect(status().isConflict());

        // Over-refund (> 34900 remaining) -> 409 Conflict
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":40000}"))
                .andExpect(status().isConflict());

        // Tenant isolation: Merchant B gets 404 on Merchant A's refund and payment refund list
        mockMvc.perform(get("/api/v1/refunds/" + refund1Id)
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenB))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/payments/" + paymentId)
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIALLY_REFUNDED"))
                .andExpect(jsonPath("$.refundedAmount").value(15000));

        mockMvc.perform(get("/api/v1/ledger/balances")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableBalance").value(34900));

        // 4. Final refund of 34900 INR -> payment REFUNDED, balance 0
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .header("Idempotency-Key", "p5-ref-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":34900,\"reason\":\"Remaining return\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        mockMvc.perform(get("/api/v1/payments/" + paymentId)
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUNDED"))
                .andExpect(jsonPath("$.refundedAmount").value(49900));

        mockMvc.perform(get("/api/v1/ledger/balances")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].totalCredits").value(49900))
                .andExpect(jsonPath("$[0].totalDebits").value(49900))
                .andExpect(jsonPath("$[0].availableBalance").value(0));

        mockMvc.perform(get("/api/v1/ledger/entries")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA)
                        .param("currency", "INR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3));

        // 5. Append-only ledger DB triggers reject UPDATE and DELETE
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE ledger_entries SET amount = 999999"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM ledger_transactions"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        // 6. Outbox & audit checks
        List<OutboxEvent> outboxEvents = outboxEventRepository.findAll();
        assertThat(outboxEvents)
                .extracting(OutboxEvent::getEventType)
                .contains("PAYMENT_SUCCEEDED", "REFUND_SUCCEEDED");
        assertThat(auditLogRepository.findAll())
                .extracting(a -> a.getAction())
                .contains("REFUND_CREATED", "REFUND_SUCCEEDED", "PAYMENT_REFUNDED");

        // 7. Reconciliation RBAC (MERCHANT -> 403, AUDITOR -> 200 healthy)
        mockMvc.perform(get("/api/v1/reconciliation/report")
                        .header(HttpHeaders.AUTHORIZATION, merchantTokenA))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/reconciliation/report")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true))
                .andExpect(jsonPath("$.mismatches").isEmpty())
                .andExpect(jsonPath("$.totalPaymentsChecked").value(1));
    }

    @Test
    void concurrentOverRefundAttemptsAllowOnlyOneWinnerUnderOptimisticLocking() throws Exception {
        String merchantToken = registerAndGetBearer("Concurrent Refund Shop", "cr-p5@payflow.test");
        String auditorToken = createAuditorAndGetBearer("cr-auditor@payflow.test");

        MvcResult createRes = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, merchantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID paymentId = UUID.fromString(
                objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asString()
        );

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/process")
                        .header(HttpHeaders.AUTHORIZATION, merchantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        int threads = 6;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final String idemKey = "race-ref-" + i;
            Callable<Integer> task = () -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                                .header(HttpHeaders.AUTHORIZATION, merchantToken)
                                .header("Idempotency-Key", idemKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"amount\":30000,\"reason\":\"Concurrent attempt\"}"))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            };
            futures.add(pool.submit(task));
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : futures) {
            statuses.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(5);

        Payment updated = paymentRepository.findById(paymentId).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(updated.getRefundedAmount()).isEqualTo(30000L);
        assertThat(refundRepository.findAll()).hasSize(1);

        mockMvc.perform(get("/api/v1/ledger/balances")
                        .header(HttpHeaders.AUTHORIZATION, merchantToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableBalance").value(19900));

        mockMvc.perform(get("/api/v1/reconciliation/report")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true))
                .andExpect(jsonPath("$.mismatches").isEmpty());
    }

    private String registerAndGetBearer(String name, String email) throws Exception {
        MvcResult authRes = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(authRes.getResponse().getContentAsString());
        return "Bearer " + json.get("token").asString();
    }

    private String createAuditorAndGetBearer(String email) throws Exception {
        merchantRepository.save(new Merchant(
                "Auditor User",
                email,
                passwordEncoder.encode("StrongPass123"),
                MerchantRole.AUDITOR
        ));
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return "Bearer " + objectMapper.readTree(loginRes.getResponse().getContentAsString())
                .get("token").asString();
    }
}
