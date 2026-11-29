package com.payments.demo.webhook.api;

import com.payments.demo.common.exception.InvalidWebhookPayloadException;
import com.payments.demo.common.exception.InvalidWebhookSignatureException;
import com.payments.demo.common.exception.UnsupportedGatewayException;
import com.payments.demo.common.security.JwtAndApiKeyAuthenticationFilter;
import com.payments.demo.common.security.JwtService;
import com.payments.demo.common.security.RateLimitFilter;
import com.payments.demo.common.security.SecurityConfig;
import com.payments.demo.webhook.domain.WebhookEventStatus;
import com.payments.demo.webhook.service.WebhookService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WebhookController.class)
@Import({
        SecurityConfig.class,
        JwtService.class,
        JwtAndApiKeyAuthenticationFilter.class,
        RateLimitFilter.class
})
class WebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WebhookService webhookService;

    @Test
    void allowsUnauthenticatedPostWhenWebhookSignatureIsValid() throws Exception {
        String rawBody = "{\"eventId\":\"evt_1\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"gw_ord_1\"}";
        UUID eventRowId = UUID.randomUUID();
        when(webhookService.handleWebhook("mock", "valid-sig", rawBody))
                .thenReturn(new WebhookAckResponse(eventRowId, "mock", "evt_1", WebhookEventStatus.PROCESSED, false));

        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, "valid-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webhookEventId").value(eventRowId.toString()))
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void returns401WhenSignatureIsInvalid() throws Exception {
        String rawBody = "{\"eventId\":\"evt_1\",\"eventType\":\"payment.succeeded\"}";
        when(webhookService.handleWebhook("mock", "bad-sig", rawBody))
                .thenThrow(new InvalidWebhookSignatureException("Invalid webhook signature"));

        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, "bad-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid webhook signature"));
    }

    @Test
    void returns400ForUnsupportedGatewayOrMalformedPayload() throws Exception {
        when(webhookService.handleWebhook("unknown", "sig", "{}"))
                .thenThrow(new UnsupportedGatewayException("Unsupported gateway: unknown"));
        when(webhookService.handleWebhook("mock", "sig", "{bad"))
                .thenThrow(new InvalidWebhookPayloadException("Malformed webhook JSON payload"));

        mockMvc.perform(post("/api/v1/webhooks/unknown")
                        .header(WebhookController.SIGNATURE_HEADER, "sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/v1/webhooks/mock")
                        .header(WebhookController.SIGNATURE_HEADER, "sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }
}
