package com.payments.demo.payment.api;

import com.payments.demo.common.exception.IdempotencyConflictException;
import com.payments.demo.common.exception.InvalidPaymentStateException;
import com.payments.demo.common.exception.ResourceNotFoundException;
import com.payments.demo.payment.domain.PaymentStatus;
import com.payments.demo.payment.service.CreatePaymentResult;
import com.payments.demo.payment.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PaymentController.class)
class PaymentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentService paymentService;

    @Test
    void createPaymentReturns201AndLocationHeader() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        PaymentResponse response = new PaymentResponse(
                id, 49900L, "INR", PaymentStatus.CREATED, "idem-1", now, now
        );
        when(paymentService.createPayment(any(), eq("idem-1")))
                .thenReturn(new CreatePaymentResult(response, true));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"inr\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/payments/" + id))
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.amount").value(49900))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.status").value("CREATED"));
    }

    @Test
    void createPaymentReplayReturns200() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        PaymentResponse response = new PaymentResponse(
                id, 49900L, "INR", PaymentStatus.CREATED, "idem-1", now, now
        );
        when(paymentService.createPayment(any(), eq("idem-1")))
                .thenReturn(new CreatePaymentResult(response, false));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":49900,\"currency\":\"INR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()));
    }

    @Test
    void createPaymentValidatesRequestAndReturnsFieldErrors() throws Exception {
        mockMvc.perform(post("/api/v1/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":-10,\"currency\":\"US\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.fieldErrors.amount").exists())
                .andExpect(jsonPath("$.fieldErrors.currency").exists());
    }

    @Test
    void createPaymentReturns409OnIdempotencyConflict() throws Exception {
        when(paymentService.createPayment(any(), eq("idem-dup")))
                .thenThrow(new IdempotencyConflictException("Idempotency-Key already used for a different payment"));

        mockMvc.perform(post("/api/v1/payments")
                        .header("Idempotency-Key", "idem-dup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1000,\"currency\":\"INR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Idempotency-Key already used for a different payment"));
    }

    @Test
    void getPaymentsSupportsStatusFilterAndRejectsInvalidStatus() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        when(paymentService.getPayments(eq(PaymentStatus.SUCCEEDED), any()))
                .thenReturn(new PageImpl<>(List.of(
                        new PaymentResponse(id, 1000L, "INR", PaymentStatus.SUCCEEDED, null, now, now)
                )));

        mockMvc.perform(get("/api/v1/payments").param("status", "SUCCEEDED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].status").value("SUCCEEDED"));

        mockMvc.perform(get("/api/v1/payments").param("status", "NOT_A_STATUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void getPaymentByIdReturns404WhenMissing() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.getPaymentById(id))
                .thenThrow(new ResourceNotFoundException("Payment not found: " + id));

        mockMvc.perform(get("/api/v1/payments/" + id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void processPaymentReturns409OnStateOrOptimisticLockConflict() throws Exception {
        UUID id = UUID.randomUUID();
        when(paymentService.processPayment(id, false))
                .thenThrow(new InvalidPaymentStateException("Cannot transition payment from SUCCEEDED to PROCESSING"))
                .thenThrow(new ObjectOptimisticLockingFailureException("Payment", id));

        mockMvc.perform(post("/api/v1/payments/" + id + "/process"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(post("/api/v1/payments/" + id + "/process"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Payment was modified concurrently; please retry"));
    }
}
