package com.payments.demo;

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

import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Covers the endpoints that exist for the web app: summary, trace, sandbox and the static page.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {"app.security.rate-limit.max-requests=1000", "app.sandbox.enabled=true"})
class WebAppApiIntegrationTest {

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

    @Test
    void seededAccountHasConsistentSummaryLedgerAndTrace() throws Exception {
        String merchant = register();
        assertThat(call("POST", "/api/v1/sandbox/seed", merchant, null).getResponse().getStatus()).isEqualTo(204);
        assertThat(call("POST", "/api/v1/sandbox/seed", merchant, null).getResponse().getStatus()).isEqualTo(409);

        long expected = 0;
        for (JsonNode row : json(call("GET", "/api/v1/payments/summary", merchant, null))) {
            if (Set.of("SUCCEEDED", "PARTIALLY_REFUNDED", "REFUNDED").contains(row.get("status").asString())) {
                expected += row.get("totalAmount").asLong() - row.get("totalRefunded").asLong();
            }
        }
        long balance = json(call("GET", "/api/v1/ledger/balances", merchant, null)).get(0).get("availableBalance").asLong();
        assertThat(balance).isPositive().isEqualTo(expected);

        String refunded = json(call("GET", "/api/v1/payments?status=REFUNDED", merchant, null))
                .get("content").get(0).get("id").asString();
        Set<String> kinds = new HashSet<>();
        json(call("GET", "/api/v1/payments/" + refunded + "/trace", merchant, null))
                .forEach(step -> kinds.add(step.get("kind").asString()));
        assertThat(kinds).containsExactlyInAnyOrder("AUDIT", "WEBHOOK", "LEDGER", "EVENT");

        String stranger = register();
        assertThat(call("GET", "/api/v1/payments/" + refunded + "/trace", stranger, null).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(call("POST", "/api/v1/sandbox/payments/" + refunded + "/checkout", stranger,
                "{\"outcome\":\"SUCCEEDED\"}").getResponse().getStatus()).isEqualTo(404);
        assertThat(json(call("GET", "/api/v1/payments/summary", stranger, null))).isEmpty();
    }

    @Test
    void repeatedCheckoutCountsOnce() throws Exception {
        String merchant = register();
        String id = json(call("POST", "/api/v1/payments", merchant, "{\"amount\":5000,\"currency\":\"INR\"}"))
                .get("id").asString();
        String checkout = "/api/v1/sandbox/payments/" + id + "/checkout";
        assertThat(call("POST", checkout, merchant, "{\"outcome\":\"SUCCEEDED\"}").getResponse().getStatus()).isEqualTo(409);
        call("POST", "/api/v1/payments/" + id + "/initiate", merchant, null);

        assertThat(json(call("POST", checkout, merchant, "{\"outcome\":\"SUCCEEDED\"}")).get("duplicate").asBoolean()).isFalse();
        assertThat(json(call("POST", checkout, merchant, "{\"outcome\":\"SUCCEEDED\"}")).get("duplicate").asBoolean()).isTrue();
        assertThat(json(call("GET", "/api/v1/ledger/balances", merchant, null)).get(0).get("availableBalance").asLong())
                .isEqualTo(5000);
    }

    @Test
    void pageIsPublicProtectedByCspAndNotRateLimited() throws Exception {
        var page = call("GET", "/index.html", null, null).getResponse();
        assertThat(page.getStatus()).isEqualTo(200);
        assertThat(page.getHeader("Content-Security-Policy")).contains("default-src 'self'");
        assertThat(page.getHeader("X-RateLimit-Limit")).isNull();
        assertThat(call("GET", "/api/v1/sandbox", null, null).getResponse().getStatus()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/sandbox/seed", null, null).getResponse().getStatus()).isEqualTo(401);
    }

    private String register() throws Exception {
        return "Bearer " + json(call("POST", "/api/v1/auth/register", null, "{\"name\":\"Shop\",\"email\":\""
                + UUID.randomUUID() + "@payflow.test\",\"password\":\"StrongPass123\"}")).get("token").asString();
    }

    private MvcResult call(String method, String path, String bearer, String body) throws Exception {
        var request = "GET".equals(method) ? get(path) : post(path);
        if (bearer != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
