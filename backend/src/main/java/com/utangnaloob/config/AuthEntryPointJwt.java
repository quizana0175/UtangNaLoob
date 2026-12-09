package com.utangnaloob.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** 401 for requests to protected endpoints without a valid access token, in the standard {@link ApiError} shape. */
@Component
public class AuthEntryPointJwt implements AuthenticationEntryPoint {

    private static final Logger logger = LoggerFactory.getLogger(AuthEntryPointJwt.class);

    private final ObjectMapper objectMapper;

    public AuthEntryPointJwt(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        Object reason = request.getAttribute(AuthTokenFilter.AUTH_FAILURE_REASON);
        String message;
        if ("EXPIRED".equals(reason)) {
            message = "Your session has expired. Please sign in again.";
        } else if ("LOCKED".equals(reason)) {
            message = "This account is deactivated. Please contact support.";
        } else if ("INVALID".equals(reason)) {
            message = "Your sign-in is not valid. Please sign in again.";
        } else {
            message = "Please sign in to continue.";
        }
        logger.debug("Unauthenticated request to {} ({})", request.getRequestURI(), reason);

        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), new ApiError(401, "Unauthorized", message,
                request.getRequestURI(), null));
    }
}
