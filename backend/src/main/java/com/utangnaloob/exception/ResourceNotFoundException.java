package com.utangnaloob.exception;

/** A requested record does not exist. Mapped to HTTP 404 by {@link com.utangnaloob.config.GlobalExceptionHandler}. */
public class ResourceNotFoundException extends RuntimeException {
    public ResourceNotFoundException(String message) {
        super(message);
    }
}
