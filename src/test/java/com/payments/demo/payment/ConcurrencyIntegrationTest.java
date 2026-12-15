package com.payments.demo.payment;

import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.webhook.api.WebhookController;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "app.security.rate-limit.enabled=false"
})
class ConcurrencyIntegrationTest {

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
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @BeforeEach
    void cleanDb() {
        outboxEventRepository.deleteAll();
        webhookEventRepository.deleteAll();
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
    }

    @Test
    void concurrentIdempotentCreatesProduceSinglePaymentAndOutboxEvent() throws Exception {
        String bearer = registerMerchant("conc-idem@payflow.test");
        int threads = 8;

        List<MvcResult> results = runConcurrently(threads, () -> mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "race-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":75000,\"currency\":\"INR\"}"))
                .andReturn());

        long createdCount = results.stream().filter(r -> r.getResponse().getStatus() == 201).count();
        long replayedCount = results.stream().filter(r -> r.getResponse().getStatus() == 200).count();
        assertThat(createdCount).isEqualTo(1);
        assertThat(replayedCount).isEqualTo(threads - 1);

        Set<String> returnedIds = results.stream()
                .map(r -> readJson(r).get("id").asString())
                .collect(Collectors.toSet());
        assertThat(returnedIds).hasSize(1);
        assertThat(paymentRepository.count()).isEqualTo(1);
        assertThat(outboxEventRepository.count()).isEqualTo(1);
    }

    @Test
    void concurrentInitiateAllowsOnlyOneWinnerAndRejectsOthersWith409() throws Exception {
        String bearer = registerMerchant("conc-init@payflow.test");
        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "race-init-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":32000,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID paymentId = UUID.fromString(readJson(createResult).get("id").asString());

        int threads = 6;
        List<MvcResult> results = runConcurrently(threads, () -> mockMvc.perform(
                        post("/api/v1/payments/" + paymentId + "/initiate")
                                .header(HttpHeaders.AUTHORIZATION, bearer))
                .andReturn());

        long succeeded = results.stream().filter(r -> r.getResponse().getStatus() == 200).count();
        long conflicts = results.stream().filter(r -> r.getResponse().getStatus() == 409).count();
        assertThat(succeeded).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);

        Payment updated = paymentRepository.findById(paymentId).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(updated.getVersion()).isEqualTo(1L);

        List<OutboxEvent> outbox = outboxEventRepository.findAllByAggregateIdOrderByCreatedAtAsc(paymentId);
        assertThat(outbox).extracting(OutboxEvent::getEventType)
                .containsExactly("PAYMENT_CREATED", "PAYMENT_INITIATED");
    }

    @Test
    void concurrentDuplicateWebhooksProcessOnceAndDeduplicateOthers() throws Exception {
        String bearer = registerMerchant("conc-wh@payflow.test");
        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "race-wh-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":41000,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID paymentId = UUID.fromString(readJson(createResult).get("id").asString());

        MvcResult initResult = mockMvc.perform(post("/api/v1/payments/" + paymentId + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andReturn();
        String gatewayOrderId = readJson(initResult).get("gatewayOrderId").asString();

        String rawBody = "{\"eventId\":\"evt_race_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\""
                + gatewayOrderId + "\"}";
        String sig = signatureVerifier.sign("mock", rawBody);

        int threads = 6;
        List<MvcResult> results = runConcurrently(threads, () -> mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andReturn());

        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus()).isEqualTo(200));
        long nonDuplicates = results.stream()
                .filter(r -> !readJson(r).get("duplicate").asBoolean())
                .count();
        long duplicates = results.stream()
                .filter(r -> readJson(r).get("duplicate").asBoolean())
                .count();
        assertThat(nonDuplicates).isEqualTo(1);
        assertThat(duplicates).isEqualTo(threads - 1);

        assertThat(webhookEventRepository.count()).isEqualTo(1);
        Payment updated = paymentRepository.findById(paymentId).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(updated.getVersion()).isEqualTo(2L);

        List<OutboxEvent> outbox = outboxEventRepository.findAllByAggregateIdOrderByCreatedAtAsc(paymentId);
        assertThat(outbox).extracting(OutboxEvent::getEventType)
                .containsExactly("PAYMENT_CREATED", "PAYMENT_INITIATED", "PAYMENT_SUCCEEDED");
    }

    private String registerMerchant(String email) throws Exception {
        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Conc Shop\",\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return "Bearer " + readJson(authResult).get("token").asString();
    }

    private JsonNode readJson(MvcResult result) {
        try {
            return objectMapper.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static List<MvcResult> runConcurrently(int threads, Callable<MvcResult> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> f : futures) {
                results.add(f.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
