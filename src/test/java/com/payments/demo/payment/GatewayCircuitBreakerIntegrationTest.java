package com.payments.demo.payment;

import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.outbox.domain.OutboxEventRepository;
import com.payments.demo.payment.domain.PaymentRepository;
import com.payments.demo.payment.gateway.MockGatewayAdapter;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
class GatewayCircuitBreakerIntegrationTest {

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
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @MockitoSpyBean
    private MockGatewayAdapter mockGatewayAdapter;

    @BeforeEach
    void setUp() {
        circuitBreakerRegistry.circuitBreaker("paymentGateway").reset();
        outboxEventRepository.deleteAll();
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
    }

    @Test
    void opensCircuitBreakerAfterRepeatedGatewayFailuresAndFailsFast() throws Exception {
        MvcResult authResult = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"CB Shop\",\"email\":\"cb@payflow.test\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String bearer = "Bearer " + objectMapper.readTree(authResult.getResponse().getContentAsString())
                .get("token").asString();

        List<UUID> paymentIds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            MvcResult created = mockMvc.perform(post("/api/v1/payments")
                            .header(HttpHeaders.AUTHORIZATION, bearer)
                            .header("Idempotency-Key", "cb-pay-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\":15000,\"currency\":\"INR\"}"))
                    .andExpect(status().isCreated())
                    .andReturn();
            paymentIds.add(UUID.fromString(
                    objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asString()
            ));
        }

        doThrow(new RuntimeException("Simulated upstream gateway timeout"))
                .when(mockGatewayAdapter)
                .createOrder(any());

        // First 5 failures meet minimumNumberOfCalls=5 and failureRateThreshold=50 -> circuit opens.
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/payments/" + paymentIds.get(i) + "/initiate")
                            .header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value(503));
        }

        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("paymentGateway");
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // 6th call fails fast without invoking MockGatewayAdapter
        mockMvc.perform(post("/api/v1/payments/" + paymentIds.get(5) + "/initiate")
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.message").value("Payment gateway is temporarily unavailable (circuit breaker open)"));

        verify(mockGatewayAdapter, times(5)).createOrder(any());

        // Actuator exposes circuit breaker health indicator
        mockMvc.perform(get("/actuator/health"))
                .andExpect(jsonPath("$.components.circuitBreakers.details.paymentGateway.details.state").value("OPEN"));
    }
}
