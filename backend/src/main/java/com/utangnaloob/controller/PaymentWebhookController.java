package com.utangnaloob.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.MessageResponse;
import com.utangnaloob.dto.PaymentReceiptResponse;
import com.utangnaloob.service.LendingService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * FR-019 / FR-020 / FR-022 / NFR-S4:
 * Public payment gateway webhook endpoint protected by HMAC-SHA256 signature verification
 * and idempotent external_transaction_id reconciliation.
 */
@CrossOrigin(originPatterns = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentWebhookController {

    @Value("${payment.webhook.secret:utangnaloob-sandbox-webhook-secret}")
    private String webhookSecret;

    @Autowired
    private LendingService lendingService;

    @Autowired
    private ObjectMapper objectMapper;

    @PostMapping("/webhook")
    public ResponseEntity<?> handlePaymentWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            @RequestBody String rawPayload,
            HttpServletRequest request) {

        if (signatureHeader == null || !verifyHmacSha256(rawPayload, signatureHeader)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new MessageResponse("Invalid or missing HMAC-SHA256 webhook signature.", false));
        }

        try {
            JsonNode root = objectMapper.readTree(rawPayload);
            // Support both direct JSON format and PayMongo nested webhook format
            String eventType = root.path("event").asText("");
            if (eventType.isBlank()) {
                eventType = root.path("data").path("attributes").path("type").asText("payment.paid");
            }

            if (!"checkout.session.completed".equalsIgnoreCase(eventType)
                    && !"checkout_session.payment.paid".equalsIgnoreCase(eventType)
                    && !"payment.paid".equalsIgnoreCase(eventType)) {
                return ResponseEntity.ok(new MessageResponse("Webhook event acknowledged: " + eventType, true));
            }

            JsonNode data = root.has("data") ? root.get("data") : root;
            String externalPaymentId;
            long loanId;
            Long installmentId;
            BigDecimal amount;
            String paymentMethod;

            if (data.has("attributes") && data.path("attributes").has("data")) {
                JsonNode eventData = data.path("attributes").path("data");
                JsonNode attrs = eventData.path("attributes");
                JsonNode meta = attrs.path("metadata");
                externalPaymentId = eventData.path("id").asText("");
                loanId = meta.path("loanId").asLong(0);
                installmentId = meta.hasNonNull("installmentId") ? meta.get("installmentId").asLong() : null;
                long centavos = attrs.path("amount").asLong(0);
                amount = centavos > 0
                        ? BigDecimal.valueOf(centavos).divide(BigDecimal.valueOf(100))
                        : new BigDecimal(meta.path("amount").asText("0"));
                paymentMethod = attrs.path("source").path("type").asText("PAYMONGO_WEBHOOK").toUpperCase();
            } else {
                externalPaymentId = data.path("externalTransactionId").asText("");
                loanId = data.path("loanId").asLong(0);
                installmentId = data.hasNonNull("installmentId") ? data.get("installmentId").asLong() : null;
                amount = new BigDecimal(data.path("amount").asText("0"));
                paymentMethod = data.path("paymentMethod").asText("PAYMONGO_WEBHOOK");
            }

            PaymentReceiptResponse receipt = lendingService.processWebhookPayment(
                    externalPaymentId,
                    loanId,
                    installmentId,
                    amount,
                    paymentMethod,
                    request.getRemoteAddr()
            );

            return ResponseEntity.ok(receipt);
        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Webhook processing error: " + e.getMessage(), false));
        }
    }

    private boolean verifyHmacSha256(String payload, String providedSignature) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKeySpec);
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expectedHex = HexFormat.of().formatHex(hash);
            String cleanProvided = providedSignature.trim().replaceFirst("^sha256=", "");
            return MessageDigest.isEqual(
                    expectedHex.getBytes(StandardCharsets.UTF_8),
                    cleanProvided.toLowerCase().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            return false;
        }
    }
}
