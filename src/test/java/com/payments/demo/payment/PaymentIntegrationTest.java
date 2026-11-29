package com.payments.demo.payment;

import com.payments.demo.audit.domain.AuditLog;
import com.payments.demo.audit.domain.AuditLogRepository;
import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PaymentIntegrationTest {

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
    private PaymentRepository paymentRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDb() {
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
        // audit_logs is append-only in normal operation; no delete needed across fresh UUIDs
    }

    @Test
    void fullPaymentLifecycleWithIdempotencyStatusFilteringAndAudit() throws Exception {
        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Acme Store\",\"email\":\"acme@payflow.test\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode authJson = objectMapper.readTree(authResult.getResponse().getContentAsString());
        String jwt = authJson.get("token").asString();
        String bearer = "Bearer " + jwt;

        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "phase2-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"inr\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(49900))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andReturn();

        JsonNode createdJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        UUID paymentId = UUID.fromString(createdJson.get("id").asString());

        // Same key + same payload replays the original payment with 200 OK
        mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "phase2-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"INR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(paymentId.toString()));

        // Same key + different payload returns 409 Conflict
        mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", "phase2-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000,\"currency\":\"INR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // Process payment -> SUCCEEDED and increments optimistic lock version
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/process")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        assertThat(paymentRepository.findById(paymentId))
                .get()
                .satisfies(saved -> {
                    assertThat(saved.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
                    assertThat(saved.getVersion()).isGreaterThan(0L);
                });

        // Re-processing returns 409 Conflict
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/process")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isConflict());

        // Filter by status with pagination
        mockMvc.perform(get("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .param("status", "SUCCEEDED")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(paymentId.toString()));

        mockMvc.perform(get("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));

        // Verify transactional audit entries exist for this payment
        List<AuditLog> paymentAudits = auditLogRepository
                .findAllByEntityTypeAndEntityId("PAYMENT", paymentId, org.springframework.data.domain.Pageable.unpaged())
                .getContent();
        assertThat(paymentAudits).extracting(AuditLog::getAction)
                .containsExactlyInAnyOrder("PAYMENT_CREATED", "PAYMENT_PROCESSED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = true", Integer.class))
                .isGreaterThanOrEqualTo(8);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = false", Integer.class))
                .isZero();
    }
}
