package com.payments.demo.payment.domain;

import com.payments.demo.common.exception.InvalidPaymentStateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTest {

    private static final UUID MERCHANT_ID = UUID.randomUUID();

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED_TRANSITIONS = Map.of(
            PaymentStatus.CREATED, Set.of(PaymentStatus.PROCESSING),
            PaymentStatus.PROCESSING, Set.of(PaymentStatus.SUCCEEDED, PaymentStatus.FAILED),
            PaymentStatus.SUCCEEDED, Set.of(PaymentStatus.PARTIALLY_REFUNDED, PaymentStatus.REFUNDED),
            PaymentStatus.PARTIALLY_REFUNDED, Set.of(PaymentStatus.PARTIALLY_REFUNDED, PaymentStatus.REFUNDED),
            PaymentStatus.FAILED, Set.of(),
            PaymentStatus.REFUNDED, Set.of()
    );

    static Stream<Arguments> allStatePairs() {
        return Stream.of(PaymentStatus.values())
                .flatMap(from -> Stream.of(PaymentStatus.values())
                        .map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest
    @MethodSource("allStatePairs")
    void enforcesStateMachineForEveryStatePair(PaymentStatus from, PaymentStatus to) {
        boolean expectedAllowed = ALLOWED_TRANSITIONS.get(from).contains(to);
        assertThat(from.canTransitionTo(to)).isEqualTo(expectedAllowed);

        Payment payment = paymentInState(from);
        if (expectedAllowed) {
            payment.transitionTo(to);
            assertThat(payment.getStatus()).isEqualTo(to);
        } else {
            assertThatThrownBy(() -> payment.transitionTo(to))
                    .isInstanceOf(InvalidPaymentStateException.class)
                    .hasMessageContaining(from + " to " + to);
        }
    }

    @Test
    void fullReservationStaysPartialUntilBothRefundsSucceed() {
        Payment payment = paymentInState(PaymentStatus.SUCCEEDED);
        payment.reserveRefund(400L);
        payment.reserveRefund(600L);

        assertThat(payment.remainingRefundableAmount()).isZero();
        assertThatThrownBy(() -> payment.reserveRefund(1L))
                .isInstanceOf(InvalidPaymentStateException.class);

        payment.applyRefundCompletionStatus(true);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);

        payment.applyRefundCompletionStatus(false);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    void failedSecondRefundReleasesOnlyItsReservation() {
        Payment payment = paymentInState(PaymentStatus.SUCCEEDED);
        payment.reserveRefund(400L);
        payment.reserveRefund(600L);
        payment.applyRefundCompletionStatus(true);

        payment.releaseRefund(600L);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualTo(400L);
        assertThat(payment.remainingRefundableAmount()).isEqualTo(600L);
    }

    private Payment paymentInState(PaymentStatus target) {
        Payment payment = new Payment(MERCHANT_ID, 1000L, "INR");
        switch (target) {
            case CREATED -> { }
            case PROCESSING -> payment.transitionTo(PaymentStatus.PROCESSING);
            case SUCCEEDED -> {
                payment.transitionTo(PaymentStatus.PROCESSING);
                payment.transitionTo(PaymentStatus.SUCCEEDED);
            }
            case FAILED -> {
                payment.transitionTo(PaymentStatus.PROCESSING);
                payment.transitionTo(PaymentStatus.FAILED);
            }
            case PARTIALLY_REFUNDED -> {
                payment.transitionTo(PaymentStatus.PROCESSING);
                payment.transitionTo(PaymentStatus.SUCCEEDED);
                payment.transitionTo(PaymentStatus.PARTIALLY_REFUNDED);
            }
            case REFUNDED -> {
                payment.transitionTo(PaymentStatus.PROCESSING);
                payment.transitionTo(PaymentStatus.SUCCEEDED);
                payment.transitionTo(PaymentStatus.REFUNDED);
            }
        }
        return payment;
    }
}
