package com.payments.demo;

import com.payments.demo.common.exception.GatewayUnavailableException;
import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.payment.gateway.MockGatewayAdapter;
import com.payments.demo.reconciliation.service.ReconciliationService;
import com.payments.demo.refund.service.RefundService;
import com.payments.demo.webhook.service.WebhookService;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Covers what keeps PayFlow correct while running: recovery jobs, outbox ordering, admin tools,
 * metrics and production switches.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "app.security.rate-limit.enabled=false",
        "app.payments.simulation-enabled=false",
        "app.bootstrap.admin-email=root@payflow.test",
        "app.bootstrap.admin-password=RootPassword123"
})
class OperationsIntegrationTest {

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
    private JdbcTemplate jdbc;

    @Autowired
    private RefundService refundService;

    @Autowired
    private WebhookService webhookService;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private ReconciliationService reconciliationService;

    @Autowired
    private OutboxEventRepository outboxEvents;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @MockitoSpyBean
    private MockGatewayAdapter gateway;

    private String merchant;

    @BeforeEach
    void setUp() throws Exception {
        circuitBreakers.circuitBreaker("paymentGateway").reset();
        jdbc.update("DELETE FROM refunds");
        jdbc.update("DELETE FROM webhook_events");
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM payments");
        merchant = token("/api/v1/auth/register", "{\"name\":\"Shop\",\"email\":\"" + UUID.randomUUID()
                + "@payflow.test\",\"password\":\"StrongPass123\"}");
    }

    // ---------- refund recovery ----------

    @Test
    void refundWithLostReplyIsSettledOnceByRecovery() throws Exception {
        String paymentId = pendingRefundAfterLostReply();
        assertThat(balance()).isEqualTo(10_000);

        reset(gateway);
        assertThat(recoverRefunds()).isEqualTo(1);
        assertThat(recoverRefunds()).isZero();

        assertThat(refundStatus(paymentId)).isEqualTo("SUCCEEDED");
        assertThat(balance()).isEqualTo(6_000);
        String refundId = jdbc.queryForObject("SELECT id::text FROM refunds", String.class);
        verify(gateway).refund(argThat(r -> r.refundId().toString().equals(refundId)));
        assertThat(reconciliationService.runReport().healthy()).isTrue();
    }

    @Test
    void recoveryKeepsRefundPendingWhileGatewayStillFails() throws Exception {
        String paymentId = pendingRefundAfterLostReply();
        assertThat(recoverRefunds()).isZero();
        assertThat(refundStatus(paymentId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT last_attempt_at FROM refunds", Instant.class)).isNotNull();
    }

    @Test
    void refundTooOldForSafeRetryIsReportedInsteadOfRepeated() throws Exception {
        pendingRefundAfterLostReply();
        jdbc.update("UPDATE refunds SET created_at = NOW() - INTERVAL '2 days'");
        reset(gateway);

        assertThat(recoverRefunds()).isZero();
        assertThat(reconciliationService.runReport().mismatches())
                .extracting("checkType").containsExactly("STALE_PENDING_REFUND");
    }

    // ---------- webhook recovery ----------

    @Test
    void earlyWebhookIsAppliedByTheRecoveryJob() throws Exception {
        String paymentId = initiatedPayment();
        String order = jdbc.queryForObject("SELECT gateway_order_id FROM payments", String.class);
        jdbc.update("UPDATE payments SET gateway_order_id = NULL");
        deliverSuccess(order);
        assertThat(recoverWebhooks(Duration.ofHours(24))).isZero();

        jdbc.update("UPDATE payments SET gateway_order_id = ?", order);
        assertThat(recoverWebhooks(Duration.ofHours(24))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id = ?::uuid", String.class, paymentId))
                .isEqualTo("SUCCEEDED");
    }

    @Test
    void webhookThatNeverMatchesIsEventuallyMarkedFailed() throws Exception {
        deliverSuccess("gw_ord_unknown");
        assertThat(recoverWebhooks(Duration.ZERO)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM webhook_events", String.class)).isEqualTo("FAILED");
    }

    // ---------- outbox ----------

    @Test
    void laterEventsWaitForAnEarlierOneThatIsBackingOff() {
        UUID blocked = UUID.randomUUID();
        UUID free = UUID.randomUUID();
        Instant now = Instant.now();
        insertEvent(blocked, "first", now.minusSeconds(30), now.plusSeconds(60));
        insertEvent(blocked, "second", now.minusSeconds(20), now.minusSeconds(20));
        insertEvent(free, "other", now.minusSeconds(10), now.minusSeconds(10));

        assertThat(outboxEvents.findPublishable(now, Limit.of(50)))
                .extracting(OutboxEvent::getEventType).containsExactly("other");
        assertThat(outboxEvents.findPublishable(now.plusSeconds(61), Limit.of(50)))
                .extracting(OutboxEvent::getEventType).containsExactly("first", "second", "other");
    }

    // ---------- admin and access control ----------

    @Test
    void bootstrappedAdminCanCreateAuditorsAndRequeueEvents() throws Exception {
        String admin = token("/api/v1/auth/login", "{\"email\":\"root@payflow.test\",\"password\":\"RootPassword123\"}");
        String email = UUID.randomUUID() + "@payflow.test";
        String body = "{\"role\":\"AUDITOR\",\"account\":{\"name\":\"Aud\",\"email\":\"" + email
                + "\",\"password\":\"StrongPass123\"}}";

        assertThat(status(post("/api/v1/admin/accounts"), merchant, body)).isEqualTo(403);
        assertThat(status(post("/api/v1/admin/accounts"), admin, body)).isEqualTo(201);
        assertThat(status(post("/api/v1/admin/accounts"), admin, body)).isEqualTo(409);

        String auditor = token("/api/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}");
        assertThat(status(get("/api/v1/reconciliation/report"), auditor, null)).isEqualTo(200);
        assertThat(status(get("/api/v1/audit-logs"), auditor, null)).isEqualTo(200);

        insertEvent(UUID.randomUUID(), "stuck", Instant.now(), Instant.now());
        jdbc.update("UPDATE outbox_events SET status = 'FAILED'");
        assertThat(status(post("/api/v1/admin/outbox/requeue-failed"), admin, null)).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM outbox_events", String.class)).isEqualTo("PENDING");
    }

    @Test
    void simulationEndpointCannotCreateMoneyWhenDisabled() throws Exception {
        initiatedPayment();
        String id = jdbc.queryForObject("SELECT id::text FROM payments", String.class);
        assertThat(status(post("/api/v1/payments/" + id + "/process"), merchant, null)).isEqualTo(404);
    }

    @Test
    void probesAndDocsArePublicButMetricsNeedAnAdmin() throws Exception {
        assertThat(status(get("/actuator/health/liveness"), null, null)).isEqualTo(200);
        assertThat(status(get("/actuator/health/readiness"), null, null)).isEqualTo(200);
        assertThat(status(get("/v3/api-docs"), null, null)).isEqualTo(200);
        assertThat(status(get("/actuator/prometheus"), null, null)).isEqualTo(401);
        assertThat(status(get("/actuator/prometheus"), merchant, null)).isEqualTo(403);

        String admin = token("/api/v1/auth/login", "{\"email\":\"root@payflow.test\",\"password\":\"RootPassword123\"}");
        String metrics = mockMvc.perform(get("/actuator/prometheus").header(HttpHeaders.AUTHORIZATION, admin))
                .andReturn().getResponse().getContentAsString();
        assertThat(metrics).contains("payflow_outbox_pending", "payflow_refunds_pending", "payflow_webhooks_unapplied");
    }

    @Test
    void appendOnlyTablesRejectTruncate() {
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE ledger_entries"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE audit_logs"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void requestIdIsReturnedAndUnsafeValuesAreReplaced() throws Exception {
        assertThat(mockMvc.perform(get("/health").header("X-Request-Id", "order-42"))
                .andReturn().getResponse().getHeader("X-Request-Id")).isEqualTo("order-42");
        assertThat(mockMvc.perform(get("/health").header("X-Request-Id", "bad id!"))
                .andReturn().getResponse().getHeader("X-Request-Id")).isNotEqualTo("bad id!").isNotBlank();
    }

    // ---------- helpers ----------

    private int recoverRefunds() {
        Instant now = Instant.now();
        return refundService.recoverPendingRefunds(now.minus(Duration.ofHours(23)), now, 20);
    }

    private int recoverWebhooks(Duration giveUpAfter) {
        Instant now = Instant.now();
        return webhookService.recoverUnappliedEvents(now, now.minus(giveUpAfter), 20);
    }

    private String pendingRefundAfterLostReply() throws Exception {
        String paymentId = initiatedPayment();
        deliverSuccess(jdbc.queryForObject("SELECT gateway_order_id FROM payments", String.class));
        doThrow(new GatewayUnavailableException("read timed out", null)).when(gateway).refund(any());
        assertThat(status(post("/api/v1/payments/" + paymentId + "/refunds"), merchant, "{\"amount\":4000}"))
                .isEqualTo(201);
        assertThat(refundStatus(paymentId)).isEqualTo("PENDING");
        return paymentId;
    }

    private String refundStatus(String paymentId) {
        return jdbc.queryForObject("SELECT status FROM refunds WHERE payment_id = ?::uuid", String.class, paymentId);
    }

    private long balance() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/ledger/balances").header(HttpHeaders.AUTHORIZATION, merchant))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get(0).get("availableBalance").asLong();
    }

    private void insertEvent(UUID aggregateId, String type, Instant createdAt, Instant nextRetryAt) {
        jdbc.update("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, status, next_retry_at, created_at)
                VALUES (?, 'PAYMENT', ?, ?, '{}', 'PENDING', ?::timestamptz, ?::timestamptz)
                """, UUID.randomUUID(), aggregateId, type, nextRetryAt.toString(), createdAt.toString());
    }

    private String initiatedPayment() throws Exception {
        assertThat(status(post("/api/v1/payments"), merchant, "{\"amount\":10000,\"currency\":\"INR\"}")).isEqualTo(201);
        String id = jdbc.queryForObject("SELECT id::text FROM payments", String.class);
        assertThat(status(post("/api/v1/payments/" + id + "/initiate"), merchant, null)).isEqualTo(200);
        return id;
    }

    private void deliverSuccess(String orderId) {
        String body = "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\""
                + orderId + "\"}";
        webhookService.handleWebhook("mock", signatureVerifier.sign("mock", body), body);
    }

    private int status(MockHttpServletRequestBuilder request, String bearer, String body) throws Exception {
        if (bearer != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request).andReturn().getResponse().getStatus();
    }

    private String token(String path, String body) throws Exception {
        MvcResult result = mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        return "Bearer " + objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asString();
    }
}
