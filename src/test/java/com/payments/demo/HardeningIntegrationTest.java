package com.payments.demo;

import com.payments.demo.payment.gateway.GatewayOrderRequest;
import com.payments.demo.payment.gateway.GatewayRefundResult;
import com.payments.demo.payment.gateway.MockGatewayAdapter;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Regression tests for defects found in the pre-deployment review. They only use HTTP and SQL,
 * so they describe observable behaviour rather than implementation details.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = "app.security.rate-limit.enabled=false")
class HardeningIntegrationTest {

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
    private HikariDataSource dataSource;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @MockitoSpyBean
    private MockGatewayAdapter gateway;

    private String bearer;

    @BeforeEach
    void registerMerchant() throws Exception {
        String email = "m-" + UUID.randomUUID() + "@payflow.test";
        MvcResult result = send(post("/api/v1/auth/register"),
                "{\"name\":\"Shop\",\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}");
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        bearer = "Bearer " + json(result).get("token").asString();
    }

    // ---------- money safety ----------

    @Test
    void overlappingPartialRefundsBothSettle() throws Exception {
        String paymentId = succeededPayment(10_000);
        CyclicBarrier bothInsideGateway = new CyclicBarrier(2);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            bothInsideGateway.await(10, TimeUnit.SECONDS);
            return result;
        }).when(gateway).refund(any());

        // Reservations are made one after the other, but both gateway calls finish together.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<MvcResult> first = pool.submit(refund(paymentId, 4_000, "overlap-1"));
        awaitPendingRefunds(paymentId, 1);
        Future<MvcResult> second = pool.submit(refund(paymentId, 6_000, "overlap-2"));

        assertThat(first.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
        assertThat(second.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
        pool.shutdownNow();

        assertThat(jdbc.queryForList("SELECT status FROM refunds WHERE payment_id = ?::uuid", String.class, paymentId))
                .containsExactly("SUCCEEDED", "SUCCEEDED");
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
    }

    @Test
    void gatewayCallDoesNotHoldADatabaseConnection() throws Exception {
        String paymentId = succeededPayment(10_000);
        AtomicInteger activeDuringCall = new AtomicInteger(-1);
        doAnswer(call -> {
            activeDuringCall.set(dataSource.getHikariPoolMXBean().getActiveConnections());
            return new GatewayRefundResult("mock", "gw_ref_" + UUID.randomUUID());
        }).when(gateway).refund(any());

        assertThat(refund(paymentId, 1_000, "conn-1").call().getResponse().getStatus()).isEqualTo(201);
        assertThat(activeDuringCall).hasValue(0);
    }

    @Test
    void retriedInitiateReachesTheSameGatewayOrder() {
        var request = new GatewayOrderRequest(UUID.randomUUID(), 100L, "INR");
        assertThat(gateway.createOrder(request)).isEqualTo(gateway.createOrder(request));
    }

    // ---------- webhook delivery ----------

    @Test
    void redeliveryFinishesAWebhookThatWasStoredButNeverApplied() throws Exception {
        String paymentId = initiatedPayment(5_000);
        String eventId = "evt-" + UUID.randomUUID();
        String body = webhook(eventId, "payment.succeeded", orderId(paymentId));
        // State left behind by a crash between "store event" and "apply event".
        jdbc.update("""
                INSERT INTO webhook_events (id, gateway, event_id, event_type, gateway_order_id, payload, signature, status, received_at)
                VALUES (?, 'mock', ?, 'payment.succeeded', ?, ?, 'sig', 'RECEIVED', NOW())
                """, UUID.randomUUID(), eventId, orderId(paymentId), body);

        assertThat(deliver(body).getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void webhookArrivingBeforeTheOrderIsSavedIsAppliedOnRedelivery() throws Exception {
        String paymentId = initiatedPayment(5_000);
        String order = orderId(paymentId);
        jdbc.update("UPDATE payments SET gateway_order_id = NULL WHERE id = ?::uuid", paymentId);
        String body = webhook("evt-" + UUID.randomUUID(), "payment.succeeded", order);
        deliver(body);
        assertThat(paymentStatus(paymentId)).isEqualTo("PROCESSING");

        jdbc.update("UPDATE payments SET gateway_order_id = ? WHERE id = ?::uuid", order, paymentId);
        deliver(body);
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void longEventIdDoesNotLoseThePayment() throws Exception {
        String paymentId = initiatedPayment(5_000);
        String body = webhook("e".repeat(250), "payment.succeeded", orderId(paymentId));
        assertThat(deliver(body).getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void webhookWithWrongAmountIsRejected() throws Exception {
        String paymentId = initiatedPayment(5_000);
        String body = "{\"eventId\":\"evt-" + UUID.randomUUID() + "\",\"eventType\":\"payment.succeeded\","
                + "\"gatewayOrderId\":\"" + orderId(paymentId) + "\",\"amount\":1,\"currency\":\"INR\"}";
        assertThat(json(deliver(body)).get("status").asString()).isEqualTo("FAILED");
        assertThat(paymentStatus(paymentId)).isEqualTo("PROCESSING");
    }

    // ---------- bad input must be a 4xx with a JSON body ----------

    @Test
    void passwordLongerThanBcryptLimitIsAValidationError() throws Exception {
        expectError(send(post("/api/v1/auth/register"), "{\"name\":\"A\",\"email\":\"long-" + UUID.randomUUID()
                + "@payflow.test\",\"password\":\"" + "p".repeat(80) + "\"}"), 400);
    }

    @Test
    void oversizedIdempotencyKeyIsABadRequest() throws Exception {
        expectError(send(authed(post("/api/v1/payments")).header("Idempotency-Key", "k".repeat(300)),
                "{\"amount\":100,\"currency\":\"INR\"}"), 400);
    }

    @Test
    void unknownCurrencyIsABadRequest() throws Exception {
        expectError(send(authed(post("/api/v1/payments")), "{\"amount\":100,\"currency\":\"ZZZ\"}"), 400);
    }

    @Test
    void unknownSortFieldIsABadRequest() throws Exception {
        expectError(send(authed(get("/api/v1/payments?sort=bogus")), null), 400);
    }

    @Test
    void unknownRouteAndWrongMethodReturnJsonErrors() throws Exception {
        expectError(send(authed(get("/api/v1/nope")), null), 404);
        expectError(send(get("/api/v1/auth/login"), null), 405);
    }

    @Test
    void simultaneousRegistrationsGiveOneAccountAndConflicts() throws Exception {
        String body = "{\"name\":\"A\",\"email\":\"race-" + UUID.randomUUID() + "@payflow.test\",\"password\":\"StrongPass123\"}";
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<MvcResult>> calls = pool.invokeAll(Collections.nCopies(4,
                (Callable<MvcResult>) () -> send(post("/api/v1/auth/register"), body)));
        int created = 0;
        for (Future<MvcResult> call : calls) {
            int status = call.get().getResponse().getStatus();
            assertThat(status).isIn(201, 409);
            created += status == 201 ? 1 : 0;
        }
        pool.shutdownNow();
        assertThat(created).isEqualTo(1);
    }

    // ---------- helpers ----------

    private MvcResult send(MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request).andReturn();
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, bearer);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void expectError(MvcResult result, int status) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        assertThat(json(result).get("status").asInt()).isEqualTo(status);
    }

    private String initiatedPayment(long amount) throws Exception {
        String id = json(send(authed(post("/api/v1/payments")),
                "{\"amount\":" + amount + ",\"currency\":\"INR\"}")).get("id").asString();
        assertThat(send(authed(post("/api/v1/payments/" + id + "/initiate")), null).getResponse().getStatus())
                .isEqualTo(200);
        return id;
    }

    private String succeededPayment(long amount) throws Exception {
        String id = initiatedPayment(amount);
        deliver(webhook("evt-" + UUID.randomUUID(), "payment.succeeded", orderId(id)));
        assertThat(paymentStatus(id)).isEqualTo("SUCCEEDED");
        return id;
    }

    private Callable<MvcResult> refund(String paymentId, long amount, String key) {
        return () -> send(authed(post("/api/v1/payments/" + paymentId + "/refunds")).header("Idempotency-Key", key),
                "{\"amount\":" + amount + "}");
    }

    private void awaitPendingRefunds(String paymentId, int expected) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM refunds WHERE payment_id = ?::uuid AND status = 'PENDING'",
                    Integer.class, paymentId);
            if (count != null && count == expected) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("refund was never reserved");
    }

    private MvcResult deliver(String body) throws Exception {
        return send(post("/api/v1/webhooks/mock").header("X-Webhook-Signature", signatureVerifier.sign("mock", body)), body);
    }

    private static String webhook(String eventId, String type, String orderId) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + type + "\",\"gatewayOrderId\":\"" + orderId + "\"}";
    }

    private String orderId(String paymentId) {
        return jdbc.queryForObject("SELECT gateway_order_id FROM payments WHERE id = ?::uuid", String.class, paymentId);
    }

    private String paymentStatus(String paymentId) {
        return jdbc.queryForObject("SELECT status FROM payments WHERE id = ?::uuid", String.class, paymentId);
    }
}
