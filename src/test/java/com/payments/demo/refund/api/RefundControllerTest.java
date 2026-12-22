package com.payments.demo.refund.api;

import com.payments.demo.common.exception.GatewayUnavailableException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.common.security.JwtAndApiKeyAuthenticationFilter;
import com.payments.demo.common.security.JwtService;
import com.payments.demo.common.security.MerchantPrincipal;
import com.payments.demo.common.security.RateLimitFilter;
import com.payments.demo.common.security.SecurityConfig;
import com.payments.demo.refund.domain.RefundStatus;
import com.payments.demo.refund.service.CreateRefundResult;
import com.payments.demo.refund.service.RefundService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RefundController.class)
@Import({
        SecurityConfig.class,
        JwtService.class,
        JwtAndApiKeyAuthenticationFilter.class,
        RateLimitFilter.class
})
class RefundControllerTest {

    private static final UUID MERCHANT_ID = UUID.randomUUID();
    private static final MerchantPrincipal PRINCIPAL =
            new MerchantPrincipal(MERCHANT_ID, "merchant@test.com", "MERCHANT");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RefundService refundService;

    private static RequestPostProcessor merchantAuth() {
        return authentication(new UsernamePasswordAuthenticationToken(
                PRINCIPAL, null, PRINCIPAL.authorities()
        ));
    }

    @Test
    void createRefundReturns201AndLocationHeader() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        Instant now = Instant.now();
        RefundResponse response = new RefundResponse(
                refundId, paymentId, MERCHANT_ID, 15000L, "INR",
                RefundStatus.SUCCEEDED, "ref-1", "mock", "gw_ref_1", "Returned", null, now, now
        );
        when(refundService.createRefund(eq(PRINCIPAL), eq(paymentId), any(), eq("ref-1")))
                .thenReturn(new CreateRefundResult(response, true));

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .with(merchantAuth())
                        .header("Idempotency-Key", "ref-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":15000,\"reason\":\"Returned\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/refunds/" + refundId))
                .andExpect(jsonPath("$.id").value(refundId.toString()))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.amount").value(15000));
    }

    @Test
    void createRefundValidatesAmountAndHandlesErrors() throws Exception {
        UUID paymentId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .with(merchantAuth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":-10}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.amount").exists());

        when(refundService.createRefund(eq(PRINCIPAL), eq(paymentId), any(), eq(null)))
                .thenThrow(new InvalidPaymentStateException("Exceeds remaining"))
                .thenThrow(new GatewayUnavailableException("Gateway unavailable", new RuntimeException("OPEN")));

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .with(merchantAuth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/payments/" + paymentId + "/refunds")
                        .with(merchantAuth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void getRefundByIdEnforcesAuthAndReturns404WhenMissing() throws Exception {
        UUID refundId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/refunds/" + refundId))
                .andExpect(status().isUnauthorized());

        when(refundService.getRefundById(PRINCIPAL, refundId))
                .thenThrow(new ResourceNotFoundException("Refund not found: " + refundId));

        mockMvc.perform(get("/api/v1/refunds/" + refundId).with(merchantAuth()))
                .andExpect(status().isNotFound());
    }
}
