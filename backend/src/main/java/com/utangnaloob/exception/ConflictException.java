package com.utangnaloob.exception;

/**
 * The request conflicts with the current state of a record (duplicate submission, already paid,
 * concurrent update). Mapped to HTTP 409 by {@link com.utangnaloob.config.GlobalExceptionHandler}.
 */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
