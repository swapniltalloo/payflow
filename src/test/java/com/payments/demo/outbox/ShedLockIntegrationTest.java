package com.payments.demo.outbox;

import com.payments.demo.outbox.domain.OutboxEvent;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.outbox.domain.OutboxEventStatus;
import com.payments.demo.outbox.service.OutboxRelay;
import com.payments.demo.outbox.service.OutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
        "app.outbox.relay-enabled=true",
        "app.outbox.poll-interval-ms=60000",
        "app.kafka.consumer-enabled=false"
})
class ShedLockIntegrationTest {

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
    private OutboxService outboxService;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private TransactionOperations transactionOperations;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDb() {
        outboxEventRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM shedlock WHERE name = 'outbox_relay_publish'");
    }

    @Test
    void skipsOutboxRelayWhileShedLockIsHeldAndPublishesOnceReleased() {
        UUID paymentId = UUID.randomUUID();
        transactionOperations.executeWithoutResult(tx -> outboxService.enqueue(
                "PAYMENT",
                paymentId,
                "PAYMENT_CREATED",
                Map.of("paymentId", paymentId)
        ));

        // Simulate another instance holding the ShedLock row
        jdbcTemplate.update("""
                INSERT INTO shedlock (name, lock_until, locked_at, locked_by)
                VALUES ('outbox_relay_publish', NOW() + INTERVAL '60 seconds', NOW(), 'node-2')
                """);

        outboxRelay.pollAndPublish();

        OutboxEvent stillPending = outboxEventRepository
                .findAllByAggregateIdOrderByCreatedAtAsc(paymentId)
                .getFirst();
        assertThat(stillPending.getStatus()).isEqualTo(OutboxEventStatus.PENDING);

        // Expire the other instance's lock and invoke again
        jdbcTemplate.update("""
                UPDATE shedlock
                SET lock_until = NOW() - INTERVAL '1 second'
                WHERE name = 'outbox_relay_publish'
                """);

        outboxRelay.pollAndPublish();

        OutboxEvent sent = outboxEventRepository
                .findAllByAggregateIdOrderByCreatedAtAsc(paymentId)
                .getFirst();
        assertThat(sent.getStatus()).isEqualTo(OutboxEventStatus.SENT);
        assertThat(sent.getSentAt()).isNotNull();

        String lockedBy = jdbcTemplate.queryForObject(
                "SELECT locked_by FROM shedlock WHERE name = 'outbox_relay_publish'",
                String.class
        );
        assertThat(lockedBy).isNotBlank().isNotEqualTo("node-2");
    }
}
