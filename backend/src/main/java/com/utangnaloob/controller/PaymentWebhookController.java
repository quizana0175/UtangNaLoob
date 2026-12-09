package com.utangnaloob.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.MessageResponse;
import com.utangnaloob.dto.PaymentReceiptResponse;
import com.utangnaloob.entity.CheckoutSession;
import com.utangnaloob.repository.CheckoutSessionRepository;
import com.utangnaloob.service.LendingService;
import com.utangnaloob.service.WebhookSignatureService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * FR-019 / FR-020 / FR-022 / NFR-S4:
 * Public payment gateway webhook endpoint protected by HMAC-SHA256 signature verification
 * and idempotent external_transaction_id reconciliation.
 *
 * Accepts:
 * - Real Stripe events (header "Stripe-Signature"): checkout.session.completed and
 *   checkout.session.async_payment_succeeded.
 * - Real PayMongo events (header "Paymongo-Signature"): checkout_session.payment.paid and payment.paid.
 * - Internal sandbox events (header "X-Signature"): checkout.session.completed and payment.paid.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentWebhookController {

    private static final Logger logger = LoggerFactory.getLogger(PaymentWebhookController.class);

    @Autowired
    private WebhookSignatureService signatureService;

    @Autowired
    private LendingService lendingService;

    @Autowired
    private CheckoutSessionRepository checkoutSessionRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @PostMapping("/webhook")
    public ResponseEntity<?> handlePaymentWebhook(
            @RequestHeader(value = "Stripe-Signature", required = false) String stripeSignature,
            @RequestHeader(value = "Paymongo-Signature", required = false) String paymongoSignature,
            @RequestHeader(value = "X-Signature", required = false) String sandboxSignature,
            @RequestBody String rawPayload,
            HttpServletRequest request) {

        JsonNode root;
        try {
            root = objectMapper.readTree(rawPayload);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(new MessageResponse("Malformed webhook payload.", false));
        }

        boolean isStripe = stripeSignature != null && !stripeSignature.isBlank();
        boolean isPaymongo = !isStripe && paymongoSignature != null && !paymongoSignature.isBlank();
        boolean verified;
        if (isStripe) {
            verified = signatureService.verifyStripe(rawPayload, stripeSignature);
        } else if (isPaymongo) {
            boolean livemode = root.path("data").path("attributes").path("livemode").asBoolean(false);
            verified = signatureService.verifyPaymongo(rawPayload, paymongoSignature, livemode);
        } else {
            verified = signatureService.verifyHex(rawPayload, sandboxSignature);
        }
        if (!verified) {
            logger.warn("Rejected webhook with invalid or missing signature from {}", request.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new MessageResponse("Invalid or missing HMAC-SHA256 webhook signature.", false));
        }

        try {
            if (isStripe) {
                return handleStripeEvent(root, request.getRemoteAddr());
            }
            return isPaymongo
                    ? handlePaymongoEvent(root, request.getRemoteAddr())
                    : handleSandboxEvent(root, request.getRemoteAddr());
        } catch (Exception e) {
            logger.error("Webhook processing error: {}", e.getMessage(), e);
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Webhook processing error: " + e.getMessage(), false));
        }
    }

    /**
     * Stripe event shape: { id: "evt_...", type, livemode, data: { object: <checkout.session> } }
     * where the checkout session has id (cs_...), amount_total (centavos), payment_status,
     * payment_intent (pi_...) and the metadata we set when creating it.
     */
    private ResponseEntity<?> handleStripeEvent(JsonNode root, String ipAddress) {
        String eventType = root.path("type").asText("");
        JsonNode session = root.path("data").path("object");

        boolean completedAndPaid = "checkout.session.completed".equals(eventType)
                && "paid".equals(session.path("payment_status").asText());
        boolean asyncSucceeded = "checkout.session.async_payment_succeeded".equals(eventType);
        if (!completedAndPaid && !asyncSucceeded) {
            return ResponseEntity.ok(new MessageResponse("Webhook event acknowledged: " + eventType, true));
        }

        String gatewaySessionId = session.path("id").asText(null);
        // The PaymentIntent id identifies the actual payment; fall back to the session id.
        String externalPaymentId = session.path("payment_intent").asText("");
        if (externalPaymentId.isBlank()) {
            externalPaymentId = gatewaySessionId;
        }

        long centavos = session.path("amount_total").asLong(0);
        if (centavos <= 0) {
            throw new IllegalArgumentException("Paid amount missing from Stripe event.");
        }
        BigDecimal amount = BigDecimal.valueOf(centavos, 2);

        return reconcileGatewayPayment(gatewaySessionId, session.path("metadata"),
                externalPaymentId, amount, "STRIPE_CARD", ipAddress);
    }

    /**
     * PayMongo event shape: { data: { id: "evt_...", attributes: { type, livemode, data: <resource> } } }
     * where <resource> is a checkout_session (with attributes.payments[] and attributes.metadata)
     * or a payment (with attributes.amount in centavos and attributes.metadata).
     */
    private ResponseEntity<?> handlePaymongoEvent(JsonNode root, String ipAddress) {
        String eventType = root.path("data").path("attributes").path("type").asText("");
        if (!"checkout_session.payment.paid".equals(eventType) && !"payment.paid".equals(eventType)) {
            return ResponseEntity.ok(new MessageResponse("Webhook event acknowledged: " + eventType, true));
        }

        JsonNode resource = root.path("data").path("attributes").path("data");
        JsonNode resourceAttrs = resource.path("attributes");
        JsonNode metadata = resourceAttrs.path("metadata");

        JsonNode payment;
        String gatewaySessionId = null;
        if ("checkout_session".equals(resource.path("type").asText())) {
            gatewaySessionId = resource.path("id").asText(null);
            payment = resourceAttrs.path("payments").path(0);
        } else {
            payment = resource;
        }
        JsonNode paymentAttrs = payment.path("attributes");

        // Prefer the payment id (pay_...) so checkout_session.payment.paid and payment.paid
        // for the same payment reconcile only once (FR-022 idempotency).
        String externalPaymentId = payment.path("id").asText("");
        if (externalPaymentId.isBlank() && gatewaySessionId != null) {
            externalPaymentId = gatewaySessionId;
        }

        long centavos = paymentAttrs.path("amount").asLong(0);
        if (centavos <= 0) {
            throw new IllegalArgumentException("Paid amount missing from PayMongo event.");
        }
        BigDecimal amount = BigDecimal.valueOf(centavos, 2);

        String paymentMethod = paymentAttrs.path("source").path("type").asText("");
        if (paymentMethod.isBlank()) {
            paymentMethod = resourceAttrs.path("payment_method_used").asText("PAYMONGO");
        }
        paymentMethod = paymentMethod.toUpperCase();

        return reconcileGatewayPayment(gatewaySessionId, metadata, externalPaymentId, amount, paymentMethod, ipAddress);
    }

    /** Shared by Stripe and PayMongo: resolve the loan, reconcile idempotently, mark our checkout session COMPLETED. */
    private ResponseEntity<?> reconcileGatewayPayment(String gatewaySessionId, JsonNode metadata,
                                                      String externalPaymentId, BigDecimal amount,
                                                      String paymentMethod, String ipAddress) {
        // Trust our own stored checkout session over event metadata when we have one.
        Optional<CheckoutSession> local = gatewaySessionId != null
                ? checkoutSessionRepository.findBySessionId(gatewaySessionId)
                : Optional.empty();
        Long loanId;
        Long installmentId;
        if (local.isPresent()) {
            loanId = local.get().getLoanId();
            installmentId = local.get().getInstallmentId();
        } else {
            loanId = metadata.hasNonNull("loanId") ? metadata.get("loanId").asLong() : null;
            installmentId = metadata.hasNonNull("installmentId") ? metadata.get("installmentId").asLong() : null;
        }

        if (loanId == null || loanId <= 0) {
            // Not one of our loan repayments (or a payment event without our metadata): acknowledge so
            // the gateway stops retrying; for PayMongo the checkout_session.payment.paid event carries the loan.
            return ResponseEntity.ok(new MessageResponse("Webhook event acknowledged: no loan reference.", true));
        }

        PaymentReceiptResponse receipt = lendingService.processWebhookPayment(
                externalPaymentId, loanId, installmentId, amount, paymentMethod, ipAddress);

        local.ifPresent(session -> {
            if (!"COMPLETED".equalsIgnoreCase(session.getStatus())) {
                session.setStatus("COMPLETED");
                session.setExternalTransactionId(receipt.getTransactionReference());
                session.setCompletedAt(LocalDateTime.now());
                checkoutSessionRepository.save(session);
            }
        });

        return ResponseEntity.ok(receipt);
    }

    /** Internal sandbox event shape: { event, data: { externalTransactionId, loanId, installmentId, amount, paymentMethod } } */
    private ResponseEntity<?> handleSandboxEvent(JsonNode root, String ipAddress) {
        String eventType = root.path("event").asText("");
        if (!"checkout.session.completed".equals(eventType) && !"payment.paid".equals(eventType)) {
            return ResponseEntity.ok(new MessageResponse("Webhook event acknowledged: " + eventType, true));
        }

        JsonNode data = root.path("data");
        PaymentReceiptResponse receipt = lendingService.processWebhookPayment(
                data.path("externalTransactionId").asText(""),
                data.path("loanId").asLong(0),
                data.hasNonNull("installmentId") ? data.get("installmentId").asLong() : null,
                new BigDecimal(data.path("amount").asText("0")),
                data.path("paymentMethod").asText("SANDBOX_WEBHOOK"),
                ipAddress);
        return ResponseEntity.ok(receipt);
    }
}
