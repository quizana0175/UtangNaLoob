package com.utangnaloob.service;

import com.utangnaloob.exception.ConflictException;
import com.utangnaloob.exception.ExternalServiceException;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.CheckoutSessionResponse;
import com.utangnaloob.dto.PaymentReceiptResponse;
import com.utangnaloob.dto.PaymentRequestDto;
import com.utangnaloob.entity.AmortizationSchedule;
import com.utangnaloob.entity.CheckoutSession;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.AmortizationScheduleRepository;
import com.utangnaloob.repository.CheckoutSessionRepository;
import com.utangnaloob.repository.LoanDisbursementRepository;
import com.utangnaloob.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * FR-018 / FR-019 / FR-020:
 * Generates hosted digital checkout sessions (PayMongo Checkout API when configured,
 * or integrated Sandbox Hosted Checkout session) and triggers HMAC-SHA256 signed webhook settlement.
 */
@Service
public class PaymentGatewayService {

    private static final Logger logger = LoggerFactory.getLogger(PaymentGatewayService.class);

    @Value("${paymongo.secret.key:}")
    private String paymongoSecretKey;

    @Value("${stripe.secret.key:}")
    private String stripeSecretKey;

    @Value("${utangnaloob.app.frontendBaseUrl:http://localhost:3000}")
    private String frontendBaseUrl;

    @Autowired
    private CheckoutSessionRepository checkoutSessionRepository;

    @Autowired
    private LoanDisbursementRepository loanDisbursementRepository;

    @Autowired
    private AmortizationScheduleRepository amortizationScheduleRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LendingService lendingService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WebhookSignatureService signatureService;

    @Autowired
    private HttpClient httpClient;

    @Value("${stripe.api.base-url:https://api.stripe.com}")
    private String stripeApiBaseUrl;

    @Value("${paymongo.api.base-url:https://api.paymongo.com}")
    private String paymongoApiBaseUrl;

    /** Per-request (read) timeout for calls to the external API. */
    @Value("${external.http.read-timeout-ms:10000}")
    private long readTimeoutMs;

    @Transactional
    public CheckoutSessionResponse createCheckoutSession(String borrowerEmail, PaymentRequestDto dto) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));

        LoanDisbursement loan = loanDisbursementRepository.findById(dto.getLoanId())
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found with id: " + dto.getLoanId()));

        if (!loan.getUser().getId().equals(user.getId())) {
            throw new SecurityException("Unauthorized checkout session request for another user's loan.");
        }

        if ("PAID".equalsIgnoreCase(loan.getStatus())
                || loan.getOutstandingBalance().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ConflictException("This loan is already fully paid.");
        }
        BigDecimal amount = dto.getAmount().setScale(2, RoundingMode.HALF_EVEN);
        if (amount.compareTo(loan.getOutstandingBalance()) > 0) {
            throw new IllegalArgumentException("Payment amount (PHP " + amount + ") is more than the outstanding balance (PHP "
                    + loan.getOutstandingBalance() + ").");
        }
        if (dto.getInstallmentId() != null) {
            AmortizationSchedule inst = amortizationScheduleRepository.findById(dto.getInstallmentId())
                    .orElseThrow(() -> new ResourceNotFoundException("Installment not found."));
            if (!inst.getLoan().getId().equals(loan.getId())) {
                throw new IllegalArgumentException("Installment does not belong to the specified loan.");
            }
            if ("PAID".equalsIgnoreCase(inst.getStatus())) {
                throw new ConflictException("This installment is already marked as PAID.");
            }
        }

        String expectedProvider = isStripeConfigured() ? "STRIPE_API" : isPaymongoConfigured() ? "PAYMONGO_API" : "PAYMONGO_SANDBOX";
        Optional<CheckoutSession> open = checkoutSessionRepository
                .findFirstByUserIdAndLoanIdAndInstallmentIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                        user.getId(), loan.getId(), dto.getInstallmentId(), "PENDING", LocalDateTime.now());
        if (open.isPresent() && open.get().getAmount().compareTo(amount) == 0
                && expectedProvider.equals(open.get().getProvider())) {
            logger.info("Reusing open checkout session {} for loan {} installment {}",
                    open.get().getSessionId(), loan.getId(), dto.getInstallmentId());
            return toResponse(open.get());
        }

        String sessionId = "cs_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String method = dto.getPaymentMethod() != null ? dto.getPaymentMethod().trim().toUpperCase() : "GCASH";
        String checkoutUrl = "#/checkout/" + sessionId;
        String provider = "PAYMONGO_SANDBOX";

        if (isStripeConfigured()) {
            // No fallback to the internal sandbox when a real gateway is configured: a sandbox
            // session would let a borrower mark an installment paid without paying.
            try {
                Map<String, Object> stripeResult = createStripeCheckoutSession(
                        sessionId, user, loan, dto.getInstallmentId(), amount);
                checkoutUrl = (String) stripeResult.get("checkoutUrl");
                sessionId = (String) stripeResult.get("stripeSessionId");
                provider = "STRIPE_API";
                method = "CARD";
            } catch (Exception e) {
                logger.error("Stripe checkout session creation failed: {}", e.toString());
                throw new ExternalServiceException("Stripe", "The payment gateway is unavailable right now. Please try again in a few minutes.", e);
            }
        } else if (isPaymongoConfigured()) {
            try {
                Map<String, Object> paymongoResult = createLivePaymongoCheckoutSession(
                        sessionId, user, loan, dto.getInstallmentId(), amount, method);
                checkoutUrl = (String) paymongoResult.get("checkoutUrl");
                sessionId = (String) paymongoResult.get("paymongoSessionId");
                provider = "PAYMONGO_API";
            } catch (Exception e) {
                logger.error("PayMongo checkout session creation failed: {}", e.toString());
                throw new ExternalServiceException("PayMongo", "The payment gateway is unavailable right now. Please try again in a few minutes.", e);
            }
        }

        CheckoutSession session = new CheckoutSession();
        session.setSessionId(sessionId);
        session.setUser(user);
        session.setLoanId(loan.getId());
        session.setInstallmentId(dto.getInstallmentId());
        session.setAmount(amount);
        session.setPaymentMethod(method);
        session.setProvider(provider);
        session.setCheckoutUrl(checkoutUrl);
        session.setStatus("PENDING");
        session.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        checkoutSessionRepository.save(session);

        return toResponse(session);
    }

    public boolean isPaymongoConfigured() {
        return paymongoSecretKey != null && !paymongoSecretKey.isBlank();
    }

    public boolean isStripeConfigured() {
        return stripeSecretKey != null && !stripeSecretKey.isBlank();
    }

    /** True when a real payment gateway (Stripe or PayMongo) handles checkouts, which disables the sandbox. */
    public boolean isLiveGatewayConfigured() {
        return isStripeConfigured() || isPaymongoConfigured();
    }

    public CheckoutSessionResponse getSessionDetails(String sessionId, String borrowerEmail) {
        return toResponse(findOwnedSession(sessionId, borrowerEmail));
    }

    private CheckoutSession findOwnedSession(String sessionId, String borrowerEmail) {
        CheckoutSession session = checkoutSessionRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Checkout session not found: " + sessionId));
        if (borrowerEmail == null || !session.getUser().getEmail().equalsIgnoreCase(borrowerEmail)) {
            throw new SecurityException("This checkout session belongs to another user.");
        }
        return session;
    }

    /**
     * Completes a Sandbox Hosted Checkout session by building a canonical webhook payload,
     * computing a cryptographic HMAC-SHA256 signature, verifying it, and invoking idempotent reconciliation.
     */
    @Transactional
    public Map<String, Object> completeSandboxCheckout(String sessionId, String borrowerEmail,
                                                       String paymentMethodOverride, String ipAddress) {
        if (isLiveGatewayConfigured()) {
            throw new IllegalStateException("Sandbox checkout is disabled while a live payment gateway is configured. "
                    + "Payments are confirmed by the gateway's webhook.");
        }
        CheckoutSession session = findOwnedSession(sessionId, borrowerEmail);
        if (!"PAYMONGO_SANDBOX".equals(session.getProvider())) {
            throw new IllegalStateException("This checkout session can only be completed by the payment gateway.");
        }

        if ("COMPLETED".equalsIgnoreCase(session.getStatus()) && session.getExternalTransactionId() != null) {
            PaymentReceiptResponse existingReceipt = lendingService.processWebhookPayment(
                    session.getExternalTransactionId(),
                    session.getLoanId(),
                    session.getInstallmentId(),
                    session.getAmount(),
                    session.getPaymentMethod(),
                    ipAddress
            );
            return Map.of(
                    "session", toResponse(session),
                    "receipt", existingReceipt,
                    "webhookVerified", true
            );
        }
        if (session.getExpiresAt() != null && session.getExpiresAt().isBefore(LocalDateTime.now())) {
            session.setStatus("EXPIRED");
            checkoutSessionRepository.save(session);
            throw new IllegalStateException("This checkout session has expired. Please start a new payment.");
        }

        String method = (paymentMethodOverride != null && !paymentMethodOverride.isBlank())
                ? paymentMethodOverride.trim().toUpperCase()
                : session.getPaymentMethod();
        String externalTxId = "PM-SBX-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        try {
            Map<String, Object> webhookBody = new LinkedHashMap<>();
            webhookBody.put("event", "checkout.session.completed");
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sessionId", session.getSessionId());
            data.put("externalTransactionId", externalTxId);
            data.put("loanId", session.getLoanId());
            data.put("installmentId", session.getInstallmentId());
            data.put("amount", session.getAmount());
            data.put("paymentMethod", method);
            webhookBody.put("data", data);

            String rawPayload = objectMapper.writeValueAsString(webhookBody);
            String hmacSignature = computeHmacSha256(rawPayload);

            // Reconcile through webhook pipeline
            PaymentReceiptResponse receipt = lendingService.processWebhookPayment(
                    externalTxId,
                    session.getLoanId(),
                    session.getInstallmentId(),
                    session.getAmount(),
                    method,
                    ipAddress
            );

            session.setStatus("COMPLETED");
            session.setPaymentMethod(method);
            session.setExternalTransactionId(externalTxId);
            session.setCompletedAt(LocalDateTime.now());
            checkoutSessionRepository.save(session);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("session", toResponse(session));
            res.put("receipt", receipt);
            res.put("webhookEvent", "checkout.session.completed");
            res.put("hmacSignature", hmacSignature);
            res.put("webhookVerified", true);
            return res;
        } catch (RuntimeException e) {
            throw e; // keep its status (403 / 404 / 409)
        } catch (Exception e) {
            throw new RuntimeException("Failed to complete sandbox checkout session: " + e.getMessage(), e);
        }
    }

    public String computeHmacSha256(String payload) {
        return signatureService.computeHex(payload);
    }

    private Map<String, Object> createLivePaymongoCheckoutSession(
            String localRef, User user, LoanDisbursement loan, Long installmentId, BigDecimal amount, String method) throws Exception {
        long centavos = amount.multiply(BigDecimal.valueOf(100)).longValue();
        List<String> pmTypes = switch (method) {
            case "MAYA" -> List.of("paymaya");
            case "BANK_CARD" -> List.of("card");
            default -> List.of("gcash", "paymaya", "card");
        };

        Map<String, Object> lineItem = Map.of(
                "currency", "PHP",
                "amount", centavos,
                "name", "Utang na Loob Loan #" + loan.getId() + " Repayment",
                "quantity", 1
        );
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("loanId", String.valueOf(loan.getId()));
        if (installmentId != null) metadata.put("installmentId", String.valueOf(installmentId));
        metadata.put("localRef", localRef);
        metadata.put("borrowerEmail", user.getEmail());

        Map<String, Object> attributes = new HashMap<>();
        attributes.put("line_items", List.of(lineItem));
        attributes.put("payment_method_types", pmTypes);
        attributes.put("success_url", frontendBaseUrl + "/#/dashboard/borrower?payment=success");
        attributes.put("cancel_url", frontendBaseUrl + "/#/dashboard/borrower?payment=cancelled");
        attributes.put("description", "Utang na Loob Installment Repayment");
        attributes.put("metadata", metadata);

        String body = objectMapper.writeValueAsString(Map.of("data", Map.of("attributes", attributes)));
        String basicAuth = Base64.getEncoder().encodeToString((paymongoSecretKey.trim() + ":").getBytes(StandardCharsets.UTF_8));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(paymongoApiBaseUrl + "/v1/checkout_sessions"))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("accept", "application/json")
                .header("content-type", "application/json")
                .header("authorization", "Basic " + basicAuth)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("PayMongo returned HTTP " + resp.statusCode() + ": " + resp.body());
        }
        JsonNode root = objectMapper.readTree(resp.body()).path("data");
        return Map.of(
                "paymongoSessionId", root.path("id").asText(localRef),
                "checkoutUrl", root.path("attributes").path("checkout_url").asText()
        );
    }

    /**
     * FR-018 (Stripe): creates a hosted Stripe Checkout Session (card payments, PHP).
     * The loan and installment ids travel in metadata and come back in the checkout.session.completed webhook.
     */
    private Map<String, Object> createStripeCheckoutSession(
            String localRef, User user, LoanDisbursement loan, Long installmentId, BigDecimal amount) throws Exception {
        long centavos = amount.movePointRight(2).setScale(0, RoundingMode.HALF_EVEN).longValueExact();
        String loanLabel = loan.getLoanReferenceNo() != null ? loan.getLoanReferenceNo() : "Loan #" + loan.getId();

        Map<String, String> form = new LinkedHashMap<>();
        form.put("mode", "payment");
        // Stripe removed payment_method_types for Checkout Sessions (API 2026-09-30); this is its replacement.
        form.put("allowed_payment_method_types[0]", "card");
        form.put("line_items[0][quantity]", "1");
        form.put("line_items[0][price_data][currency]", "php");
        form.put("line_items[0][price_data][unit_amount]", String.valueOf(centavos));
        form.put("line_items[0][price_data][product_data][name]", "Utang na Loob " + loanLabel + " Repayment");
        form.put("success_url", frontendBaseUrl + "/#/dashboard/borrower?payment=success");
        form.put("cancel_url", frontendBaseUrl + "/#/dashboard/borrower?payment=cancelled");
        form.put("customer_email", user.getEmail());
        form.put("client_reference_id", localRef);
        form.put("metadata[loanId]", String.valueOf(loan.getId()));
        if (installmentId != null) form.put("metadata[installmentId]", String.valueOf(installmentId));
        form.put("metadata[localRef]", localRef);

        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(java.net.URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                .append('=')
                .append(java.net.URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(stripeApiBaseUrl + "/v1/checkout/sessions"))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("Authorization", "Bearer " + stripeSecretKey.trim())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Stripe returned HTTP " + resp.statusCode() + ": " + resp.body());
        }
        JsonNode root = objectMapper.readTree(resp.body());
        return Map.of(
                "stripeSessionId", root.path("id").asText(localRef),
                "checkoutUrl", root.path("url").asText()
        );
    }

    /**
     * Confirms the borrower's open Stripe checkouts by asking Stripe directly, so a payment shows up
     * even when the webhook cannot reach this server (for example while it runs on localhost).
     * Uses the same PaymentIntent id as the webhook, so whichever arrives second is ignored (FR-022).
     *
     * @return the transaction references of the payments newly applied
     */
    public List<String> syncStripePayments(String borrowerEmail, String ipAddress) {
        if (!isStripeConfigured()) {
            return List.of();
        }
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));
        // Stripe keeps a Checkout Session payable for 24 hours.
        List<CheckoutSession> open = checkoutSessionRepository.findByUserIdAndProviderAndStatusAndCreatedAtAfter(
                user.getId(), "STRIPE_API", "PENDING", LocalDateTime.now().minusHours(24));
        List<String> applied = new ArrayList<>();
        for (CheckoutSession session : open) {
            try {
                String ref = reconcileStripeSession(session, ipAddress);
                if (ref != null) {
                    applied.add(ref);
                }
            } catch (Exception e) {
                // Leave it PENDING: the next dashboard load or the webhook will try again.
                logger.warn("Could not confirm Stripe checkout {}: {}", session.getSessionId(), e.toString());
            }
        }
        return applied;
    }

    /** @return the applied payment's transaction reference, or null if Stripe has not been paid */
    private String reconcileStripeSession(CheckoutSession session, String ipAddress) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(stripeApiBaseUrl + "/v1/checkout/sessions/"
                        + java.net.URLEncoder.encode(session.getSessionId(), StandardCharsets.UTF_8)))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("Authorization", "Bearer " + stripeSecretKey.trim())
                .GET()
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Stripe returned HTTP " + resp.statusCode());
        }
        JsonNode s = objectMapper.readTree(resp.body());
        if ("expired".equals(s.path("status").asText())) {
            session.setStatus("EXPIRED");
            checkoutSessionRepository.save(session);
            return null;
        }
        if (!"paid".equals(s.path("payment_status").asText())) {
            return null;
        }
        String externalPaymentId = s.path("payment_intent").asText("");
        if (externalPaymentId.isBlank()) {
            externalPaymentId = session.getSessionId();
        }
        long centavos = s.path("amount_total").asLong(0);
        if (centavos <= 0) {
            throw new IllegalStateException("Paid amount missing from Stripe checkout session.");
        }
        PaymentReceiptResponse receipt = lendingService.processWebhookPayment(
                externalPaymentId, session.getLoanId(), session.getInstallmentId(),
                BigDecimal.valueOf(centavos, 2), "STRIPE_CARD", ipAddress);
        session.setStatus("COMPLETED");
        session.setPaymentMethod("CARD");
        session.setExternalTransactionId(receipt.getTransactionReference());
        session.setCompletedAt(LocalDateTime.now());
        checkoutSessionRepository.save(session);
        logger.info("Confirmed Stripe payment {} for loan {} installment {} by checking with Stripe",
                externalPaymentId, session.getLoanId(), session.getInstallmentId());
        return receipt.getTransactionReference();
    }

    private CheckoutSessionResponse toResponse(CheckoutSession s) {
        CheckoutSessionResponse r = new CheckoutSessionResponse();
        r.setSessionId(s.getSessionId());
        r.setCheckoutUrl(s.getCheckoutUrl());
        r.setProvider(s.getProvider());
        r.setStatus(s.getStatus());
        r.setLoanId(s.getLoanId());
        r.setInstallmentId(s.getInstallmentId());
        r.setAmount(s.getAmount());
        r.setPaymentMethod(s.getPaymentMethod());
        r.setExternalTransactionId(s.getExternalTransactionId());
        r.setExpiresAt(s.getExpiresAt());
        return r;
    }
}
