package com.utangnaloob.controller;

import com.utangnaloob.dto.CheckoutSessionResponse;
import com.utangnaloob.service.PaymentGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Hosted Sandbox Checkout endpoints for completing FR-018 checkout sessions
 * via the HMAC-SHA256 webhook reconciliation pipeline.
 */
@CrossOrigin(originPatterns = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/public/checkout")
public class PaymentCheckoutController {

    @Autowired
    private PaymentGatewayService paymentGatewayService;

    @GetMapping("/{sessionId}")
    public ResponseEntity<CheckoutSessionResponse> getCheckoutSession(@PathVariable String sessionId) {
        return ResponseEntity.ok(paymentGatewayService.getSessionDetails(sessionId));
    }

    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<Map<String, Object>> completeSandboxCheckout(
            @PathVariable String sessionId,
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest request) {
        String methodOverride = body != null ? body.get("paymentMethod") : null;
        return ResponseEntity.ok(paymentGatewayService.completeSandboxCheckout(
                sessionId, methodOverride, request.getRemoteAddr()));
    }
}
