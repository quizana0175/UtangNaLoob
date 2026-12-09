package com.utangnaloob.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * NFR-S4: HMAC-SHA256 webhook signature computation and verification.
 *
 * Supports three formats:
 * - PayMongo: header "Paymongo-Signature: t=<unix ts>,te=<test sig>,li=<live sig>",
 *   where each signature is HMAC-SHA256(secret, t + "." + rawBody), hex-encoded.
 * - Stripe: header "Stripe-Signature: t=<unix ts>,v1=<sig>[,v1=<sig>...]",
 *   where sig is HMAC-SHA256(STRIPE_WEBHOOK_SECRET, t + "." + rawBody), hex-encoded.
 * - Internal sandbox: header "X-Signature: <hex HMAC-SHA256(secret, rawBody)>".
 *
 * The secret comes from PAYMENT_WEBHOOK_SECRET (PayMongo's whsk_... webhook secret key).
 * When it is not set, a random secret is generated at startup: the internal sandbox keeps
 * working, but nobody outside this process can produce a valid signature.
 */
@Service
public class WebhookSignatureService {

    private static final Logger logger = LoggerFactory.getLogger(WebhookSignatureService.class);

    /** Stripe's recommended maximum age for a signed event (replay protection). */
    private static final long STRIPE_TOLERANCE_SECONDS = 300;

    private final byte[] secret;
    private final byte[] stripeSecret;

    public WebhookSignatureService(@Value("${payment.webhook.secret:}") String configuredSecret,
                                   @Value("${stripe.webhook.secret:}") String stripeWebhookSecret) {
        this.stripeSecret = (stripeWebhookSecret == null || stripeWebhookSecret.isBlank())
                ? null
                : stripeWebhookSecret.trim().getBytes(StandardCharsets.UTF_8);
        if (configuredSecret == null || configuredSecret.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secret = HexFormat.of().formatHex(random).getBytes(StandardCharsets.UTF_8);
            logger.warn("PAYMENT_WEBHOOK_SECRET is not set: using a random per-startup secret. "
                    + "Real PayMongo webhooks will be rejected until you set it to your webhook's whsk_... secret key.");
        } else {
            this.secret = configuredSecret.trim().getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Hex HMAC-SHA256 of the payload with the webhook secret. */
    public String computeHex(String payload) {
        return hmacHex(secret, payload);
    }

    private static String hmacHex(byte[] key, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature.", e);
        }
    }

    /** Verifies the internal sandbox "X-Signature" header (optionally prefixed with "sha256="). */
    public boolean verifyHex(String rawBody, String providedSignature) {
        if (providedSignature == null || providedSignature.isBlank()) {
            return false;
        }
        String clean = providedSignature.trim().replaceFirst("^sha256=", "").toLowerCase();
        return constantTimeEquals(computeHex(rawBody), clean);
    }

    /**
     * Verifies a PayMongo "Paymongo-Signature" header. Uses the "li" signature for live-mode
     * events and "te" for test-mode events.
     */
    public boolean verifyPaymongo(String rawBody, String header, boolean livemode) {
        if (header == null || header.isBlank()) {
            return false;
        }
        Map<String, String> parts = new HashMap<>();
        for (String piece : header.split(",")) {
            String[] kv = piece.split("=", 2);
            if (kv.length == 2) {
                parts.put(kv[0].trim(), kv[1].trim());
            }
        }
        String timestamp = parts.get("t");
        String provided = parts.get(livemode ? "li" : "te");
        if (timestamp == null || provided == null || provided.isBlank()) {
            return false;
        }
        return constantTimeEquals(computeHex(timestamp + "." + rawBody), provided.toLowerCase());
    }

    /**
     * Verifies a "Stripe-Signature" header against STRIPE_WEBHOOK_SECRET (whsec_...).
     * Rejects everything when that secret is not configured, and rejects signatures older than 5 minutes.
     */
    public boolean verifyStripe(String rawBody, String header) {
        if (stripeSecret == null) {
            logger.warn("Rejected Stripe webhook: STRIPE_WEBHOOK_SECRET is not set.");
            return false;
        }
        if (header == null || header.isBlank()) {
            return false;
        }
        String timestamp = null;
        java.util.List<String> v1Signatures = new java.util.ArrayList<>();
        for (String piece : header.split(",")) {
            String[] kv = piece.split("=", 2);
            if (kv.length != 2) continue;
            String k = kv[0].trim();
            if ("t".equals(k)) timestamp = kv[1].trim();
            else if ("v1".equals(k)) v1Signatures.add(kv[1].trim().toLowerCase());
        }
        if (timestamp == null || v1Signatures.isEmpty()) {
            return false;
        }
        try {
            long age = Math.abs(java.time.Instant.now().getEpochSecond() - Long.parseLong(timestamp));
            if (age > STRIPE_TOLERANCE_SECONDS) {
                logger.warn("Rejected Stripe webhook: signature timestamp is {} seconds old.", age);
                return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = hmacHex(stripeSecret, timestamp + "." + rawBody);
        return v1Signatures.stream().anyMatch(sig -> constantTimeEquals(expected, sig));
    }

    private boolean constantTimeEquals(String expected, String provided) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }
}
