package com.payments.demo;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;

    public PaymentService(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Transactional
    public Payment createPayment(CreatePaymentRequest request, String idempotencyKey) {
        if (request == null || request.amount() == null || request.amount() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be greater than 0");
        }

        String currency = request.currency() == null ? "" : request.currency().trim();
        if (!currency.matches("[A-Za-z]{3}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "currency must be a 3-letter code");
        }

        String normalizedCurrency = currency.toUpperCase(Locale.ROOT);
        String normalizedKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();

        if (normalizedKey != null) {
            Optional<Payment> existing = paymentRepository.findByIdempotencyKey(normalizedKey);
            if (existing.isPresent()) {
                Payment saved = existing.get();
                if (!saved.getAmount().equals(request.amount()) || !saved.getCurrency().equals(normalizedCurrency)) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Idempotency-Key already used for a different payment"
                    );
                }
                return saved;
            }
        }

        Payment payment = new Payment(request.amount(), normalizedCurrency, normalizedKey);
        return paymentRepository.save(payment);
    }

    @Transactional(readOnly = true)
    public List<Payment> getAllPayments() {
        return paymentRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Payment getPaymentById(UUID id) {
        return paymentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found"));
    }

    @Transactional
    public Payment processPayment(UUID id, boolean simulateFailure) {
        Payment payment = paymentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found"));

        if (payment.getStatus() != PaymentStatus.CREATED) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Only CREATED payments can be processed; current status is " + payment.getStatus()
            );
        }

        payment.setStatus(PaymentStatus.PROCESSING);
        paymentRepository.save(payment);

        payment.setStatus(simulateFailure ? PaymentStatus.FAILED : PaymentStatus.SUCCEEDED);
        return paymentRepository.save(payment);
    }
}