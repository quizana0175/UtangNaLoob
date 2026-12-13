package com.utangnaloob.controller;

import com.utangnaloob.dto.CheckoutSessionResponse;
import com.utangnaloob.service.PaymentGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Hosted Sandbox Checkout endpoints for completing FR-018 checkout sessions
 * via the HMAC-SHA256 webhook reconciliation pipeline.
 *
 * Requires an authenticated session (see SecurityConfig): a borrower can only view or
 * complete their own checkout sessions, and sandbox completion is disabled whenever a live
 * PayMongo key is configured.
 */
@RestController
@RequestMapping("/api/public/checkout")
public class PaymentCheckoutController {

    @Autowired
    private PaymentGatewayService paymentGatewayService;

    /** Asks the payment gateway about the borrower's open checkouts and applies any that were paid. */
    @PostMapping("/sync")
    public ResponseEntity<Map<String, Object>> syncPayments(Authentication authentication, HttpServletRequest request) {
        java.util.List<String> references = paymentGatewayService.syncStripePayments(authentication.getName(), request.getRemoteAddr());
        return ResponseEntity.ok(Map.of("applied", references.size(), "references", references));
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<CheckoutSessionResponse> getCheckoutSession(@PathVariable String sessionId,
                                                                      Authentication authentication) {
        return ResponseEntity.ok(paymentGatewayService.getSessionDetails(sessionId, authentication.getName()));
    }

    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<Map<String, Object>> completeSandboxCheckout(
            @PathVariable String sessionId,
            @RequestBody(required = false) Map<String, String> body,
            Authentication authentication,
            HttpServletRequest request) {
        String methodOverride = body != null ? body.get("paymentMethod") : null;
        return ResponseEntity.ok(paymentGatewayService.completeSandboxCheckout(
                sessionId, authentication.getName(), methodOverride, request.getRemoteAddr()));
    }
}
