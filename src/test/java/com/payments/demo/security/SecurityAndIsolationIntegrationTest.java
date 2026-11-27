package com.payments.demo.security;

import com.payments.demo.common.security.JwtService;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.merchant.domain.ApiKey;
import com.payments.demo.merchant.domain.ApiKeyRepository;
import com.payments.demo.merchant.domain.Merchant;
import com.payments.demo.merchant.domain.MerchantRepository;
import com.payments.demo.merchant.domain.MerchantRole;
import com.payments.demo.merchant.service.ApiKeyHasher;
import com.payments.demo.payment.domain.PaymentRepository;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SecurityAndIsolationIntegrationTest {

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
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ApiKeyHasher apiKeyHasher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDb() {
        paymentRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();
    }

    @Test
    void enforcesMerchantIsolationApiKeysRbacAndAppendOnlyAuditLog() throws Exception {
        String jwtA = registerAndGetToken("Merchant A", "a@payflow.test");
        String jwtB = registerAndGetToken("Merchant B", "b@payflow.test");

        // 1. Unauthenticated access rejected with 401
        mockMvc.perform(get("/api/v1/payments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // 2. Merchant A creates a hashed API key and authenticates with X-API-Key
        MvcResult keyResult = mockMvc.perform(post("/api/v1/api-keys")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ci-key\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.apiKey").exists())
                .andReturn();

        JsonNode keyJson = objectMapper.readTree(keyResult.getResponse().getContentAsString());
        UUID keyId = UUID.fromString(keyJson.get("id").asString());
        String rawApiKey = keyJson.get("apiKey").asString();

        ApiKey storedKey = apiKeyRepository.findById(keyId).orElseThrow();
        assertThat(storedKey.getKeyHash()).isEqualTo(apiKeyHasher.sha256(rawApiKey));
        assertThat(storedKey.getKeyHash()).isNotEqualTo(rawApiKey);

        // 3. Merchant A creates payment using X-API-Key with shared Idempotency-Key
        MvcResult paymentAResult = mockMvc.perform(post("/api/v1/payments")
                        .header("X-API-Key", rawApiKey)
                        .header("Idempotency-Key", "shared-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":15000,\"currency\":\"INR\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String paymentAId = objectMapper.readTree(paymentAResult.getResponse().getContentAsString())
                .get("id").asString();

        // 4. Merchant B can use the same Idempotency-Key independently without conflict
        mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtB)
                        .header("Idempotency-Key", "shared-order-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":9900,\"currency\":\"USD\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.currency").value("USD"));

        // 5. Merchant B cannot read or process Merchant A's payment (returns 404 to prevent ID enumeration)
        mockMvc.perform(get("/api/v1/payments/" + paymentAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtB))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/payments/" + paymentAId + "/process")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtB))
                .andExpect(status().isNotFound());

        // 6. Revoking API key immediately blocks subsequent requests
        mockMvc.perform(delete("/api/v1/api-keys/" + keyId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/payments")
                        .header("X-API-Key", rawApiKey))
                .andExpect(status().isUnauthorized());

        // 7. RBAC: MERCHANT cannot read audit logs; AUDITOR can read audit logs but cannot create payments
        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
                .andExpect(status().isForbidden());

        Merchant auditor = merchantRepository.saveAndFlush(new Merchant(
                "External Auditor",
                "auditor@payflow.test",
                passwordEncoder.encode("AuditPass123"),
                MerchantRole.AUDITOR
        ));
        String auditorJwt = jwtService.generateToken(
                new MerchantPrincipal(auditor.getId(), auditor.getEmail(), auditor.getRole().name())
        );

        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorJwt)
                        .param("entityType", "PAYMENT")
                        .param("entityId", paymentAId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].action").value("PAYMENT_CREATED"));

        mockMvc.perform(post("/api/v1/payments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + auditorJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100,\"currency\":\"INR\"}"))
                .andExpect(status().isForbidden());

        // 8. Database trigger enforces append-only audit_logs (no UPDATE or DELETE allowed)
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE audit_logs SET action = 'TAMPERED'"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("audit_logs is append-only");

        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM audit_logs"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("audit_logs is append-only");
    }

    private String registerAndGetToken(String name, String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"StrongPass123\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asString();
    }
}
