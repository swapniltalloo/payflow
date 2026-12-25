package com.payments.demo.common.exception;

/**
 * Thrown when a request is well-formed JSON but contains a value the API cannot accept.
 */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
