package com.payments.demo.payment;

import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.domain.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentRepository paymentRepository;

    @BeforeEach
    void cleanDb() {
        paymentRepository.deleteAll();
    }

    @Test
    void fullPaymentLifecycleWithIdempotencyAndStatusFiltering() throws Exception {
        MvcResult createResult = mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "phase1-int-1")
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
                        .header("Idempotency-Key", "phase1-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"INR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(paymentId.toString()));

        // Same key + different payload returns 409 Conflict
        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "phase1-int-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000,\"currency\":\"INR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // Process payment -> SUCCEEDED and increments optimistic lock version
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/process"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        assertThat(paymentRepository.findById(paymentId))
                .get()
                .satisfies(saved -> {
                    assertThat(saved.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
                    assertThat(saved.getVersion()).isGreaterThan(0L);
                });

        // Re-processing returns 409 Conflict
        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/process"))
                .andExpect(status().isConflict());

        // Filter by status with pagination
        mockMvc.perform(get("/api/v1/payments")
                        .param("status", "SUCCEEDED")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(paymentId.toString()));

        mockMvc.perform(get("/api/v1/payments").param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }
}
