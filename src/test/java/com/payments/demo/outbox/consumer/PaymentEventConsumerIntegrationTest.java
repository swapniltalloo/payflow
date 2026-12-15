package com.payments.demo.outbox.consumer;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
        "app.outbox.relay-enabled=false",
        "app.kafka.consumer-enabled=true",
        "app.kafka.retry.max-retries=2",
        "app.kafka.retry.backoff-ms=50",
        "spring.kafka.producer.properties.max.block.ms=10000"
})
class PaymentEventConsumerIntegrationTest {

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
    private KafkaTemplate<String, String> kafkaTemplate;

    @MockitoSpyBean
    private PaymentEventProcessor paymentEventProcessor;

    @Test
    void retriesTransientFailureAndRoutesExhaustedOrPoisonMessagesToDlt() throws Exception {
        UUID transientPaymentId = UUID.randomUUID();
        UUID failingPaymentId = UUID.randomUUID();

        // Fail twice then succeed on 3rd attempt (1 initial + 2 retries).
        doThrow(new RuntimeException("Transient glitch 1"))
                .doThrow(new RuntimeException("Transient glitch 2"))
                .doCallRealMethod()
                .when(paymentEventProcessor)
                .process(argThat(env -> env != null && transientPaymentId.equals(env.aggregateId())));

        // Always fail -> exhausts 2 retries (3 total attempts) and routes to payment.events.DLT.
        doThrow(new RuntimeException("Permanent downstream outage"))
                .when(paymentEventProcessor)
                .process(argThat(env -> env != null && failingPaymentId.equals(env.aggregateId())));

        String transientPayload = envelopeJson(transientPaymentId, "PAYMENT_CREATED");
        String failingPayload = envelopeJson(failingPaymentId, "PAYMENT_SUCCEEDED");
        String poisonPayload = "{invalid-json";

        kafkaTemplate.send("payment.events", transientPaymentId.toString(), transientPayload).get();
        kafkaTemplate.send("payment.events", failingPaymentId.toString(), failingPayload).get();
        kafkaTemplate.send("payment.events", "poison-key", poisonPayload).get();

        // Transient message recovered on attempt 3 without entering DLT
        verify(paymentEventProcessor, timeout(15000).times(3))
                .process(argThat(env -> env != null && transientPaymentId.equals(env.aggregateId())));
        verify(paymentEventProcessor, never())
                .recordDeadLetter(Mockito.any(), Mockito.any(), contains(transientPaymentId.toString()));

        // Persistent failure tried 3 times (1 + 2 retries), then sent to DLT
        verify(paymentEventProcessor, timeout(15000).times(3))
                .process(argThat(env -> env != null && failingPaymentId.equals(env.aggregateId())));
        verify(paymentEventProcessor, timeout(15000).times(1))
                .recordDeadLetter(eq("payment.events"), contains("Permanent downstream outage"), contains(failingPaymentId.toString()));

        // Poison pill skipped retries and landed in DLT
        verify(paymentEventProcessor, timeout(15000).times(1))
                .recordDeadLetter(eq("payment.events"), contains("Malformed payment event payload"), eq(poisonPayload));

        List<ConsumerRecord<String, String>> dltRecords = pollDltRecords(2);
        assertThat(dltRecords).hasSize(2);
        assertThat(dltRecords)
                .extracting(ConsumerRecord::value)
                .anyMatch(v -> v.contains(failingPaymentId.toString()))
                .contains(poisonPayload);
        assertThat(dltRecords)
                .allSatisfy(rec -> assertThat(
                        new String(rec.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(), StandardCharsets.UTF_8)
                ).isEqualTo("payment.events"));
    }

    private List<ConsumerRecord<String, String>> pollDltRecords(int expectedCount) {
        Map<String, Object> props = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-verifier-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class
        );
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of("payment.events.DLT"));
            long deadline = System.currentTimeMillis() + 15_000;
            while (records.size() < expectedCount && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(250));
                polled.forEach(records::add);
            }
        }
        return records;
    }

    private static String envelopeJson(UUID aggregateId, String eventType) {
        return """
                {
                  "aggregateType": "PAYMENT",
                  "aggregateId": "%s",
                  "eventType": "%s",
                  "occurredAt": "2026-12-15T09:30:00Z",
                  "data": {"paymentId": "%s"}
                }
                """.formatted(aggregateId, eventType, aggregateId);
    }
}
