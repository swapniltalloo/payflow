package com.payments.demo.outbox;

import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.outbox.domain.OutboxEventStatus;
import com.payments.demo.outbox.service.OutboxRelay;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.webhook.api.WebhookController;
import com.payments.demo.webhook.domain.WebhookEventRepository;
import com.payments.demo.webhook.service.WebhookSignatureVerifier;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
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
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "app.outbox.relay-enabled=true",
        "app.outbox.poll-interval-ms=60000"
})
class OutboxKafkaIntegrationTest {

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

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.0")
            .withEnv("KAFKA_LISTENERS", "PLAINTEXT://0.0.0.0:9092,BROKER://0.0.0.0:9093,CONTROLLER://127.0.0.1:9094")
            .withEnv("KAFKA_CONTROLLER_QUORUM_VOTERS", "1@127.0.0.1:9094")
            .withEnv("KAFKA_HEAP_OPTS", "-Xmx512M -Xms256M")
            .withStartupTimeout(Duration.ofSeconds(120));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxRelay outboxRelay;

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
    void writesOutboxEventsAtomicallyAndRelaysOrderedMessagesToKafka() throws Exception {
        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Outbox Shop\",\"email\":\"outbox@payflow.test\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String bearer = "Bearer " + objectMapper.readTree(authResult.getResponse().getContentAsString())
                .get("token").asString();

        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "outbox-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":99000,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID paymentId = UUID.fromString(
                objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asString()
        );

        MvcResult initResult = mockMvc.perform(post("/api/v1/payments/" + paymentId + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andReturn();
        String gatewayOrderId = objectMapper.readTree(initResult.getResponse().getContentAsString())
                .get("gatewayOrderId").asString();

        String webhookPayload = "{\"eventId\":\"evt_outbox_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\""
                + gatewayOrderId + "\"}";
        String sig = signatureVerifier.sign("mock", webhookPayload);
        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isOk());

        // Trigger relay explicitly for deterministic verification
        int published = outboxRelay.publishPendingBatch();
        assertThat(published).isEqualTo(3);

        List<OutboxEvent> stored = outboxEventRepository.findAllByAggregateIdOrderByCreatedAtAsc(paymentId);
        assertThat(stored).hasSize(3);
        assertThat(stored).extracting(OutboxEvent::getEventType)
                .containsExactly("PAYMENT_CREATED", "PAYMENT_INITIATED", "PAYMENT_SUCCEEDED");
        assertThat(stored).extracting(OutboxEvent::getStatus)
                .containsOnly(OutboxEventStatus.SENT);

        // Verify all 3 messages landed in Kafka topic payment.events with paymentId as partition key
        Map<String, Object> consumerProps = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "outbox-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class
        );
        List<ConsumerRecord<String, String>> consumed = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProps)) {
            consumer.subscribe(List.of("payment.events"));
            long deadline = System.currentTimeMillis() + 10_000;
            while (consumed.size() < 3 && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                records.forEach(consumed::add);
            }
        }

        assertThat(consumed).hasSize(3);
        assertThat(consumed).extracting(ConsumerRecord::key)
                .containsOnly(paymentId.toString());
        assertThat(consumed.get(0).value()).contains("PAYMENT_CREATED");
        assertThat(consumed.get(1).value()).contains("PAYMENT_INITIATED");
        assertThat(consumed.get(2).value()).contains("PAYMENT_SUCCEEDED");
    }
}
