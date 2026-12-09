package com.utangnaloob.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * The single JSON shape for every error response:
 * { "timestamp", "status", "error", "message", "path", "success": false, "fieldErrors": {field: message} }.
 * "message" is always safe to show to the user; stack traces and internal details are never included.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiError {
    private final LocalDateTime timestamp = LocalDateTime.now();
    private final int status;
    private final String error;
    private final String message;
    private final String path;
    private final boolean success = false;
    private final Map<String, String> fieldErrors;

    public ApiError(int status, String error, String message, String path, Map<String, String> fieldErrors) {
        this.status = status;
        this.error = error;
        this.message = message;
        this.path = path;
        this.fieldErrors = fieldErrors;
    }

    public LocalDateTime getTimestamp() { return timestamp; }
    public int getStatus() { return status; }
    public String getError() { return error; }
    public String getMessage() { return message; }
    public String getPath() { return path; }
    public boolean isSuccess() { return success; }
    public Map<String, String> getFieldErrors() { return fieldErrors; }
}
