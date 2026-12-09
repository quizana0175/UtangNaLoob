package com.utangnaloob.exception;

/**
 * An external system (payment gateway, email/SMS provider, cloud storage) is down, slow or refused
 * the request. The message is safe to show to users; details are logged where the call failed.
 * Mapped to HTTP 503 by {@link com.utangnaloob.config.GlobalExceptionHandler}.
 */
public class ExternalServiceException extends RuntimeException {
    private final String service;

    public ExternalServiceException(String service, String userMessage, Throwable cause) {
        super(userMessage, cause);
        this.service = service;
    }

    public String getService() {
        return service;
    }
}
