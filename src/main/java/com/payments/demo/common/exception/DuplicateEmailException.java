package com.payments.demo.common.exception;

/**
 * Thrown when registering or creating a merchant with an email that already exists.
 */
public class DuplicateEmailException extends RuntimeException {

    public DuplicateEmailException(String message) {
        super(message);
    }
}
