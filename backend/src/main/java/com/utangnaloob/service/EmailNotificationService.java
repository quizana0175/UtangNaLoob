package com.utangnaloob.service;

import com.utangnaloob.dto.NotificationResponse;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.repository.NotificationLogRepository;
import com.utangnaloob.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import jakarta.mail.internet.MimeMessage;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * FR-020 / FR-027 to FR-029 / NFR-R3: transactional email notifications.
 *
 * Provider: SMTP (e.g. Gmail with an App Password) when SMTP_USERNAME and SMTP_PASSWORD are set,
 * otherwise Resend (https://resend.com) when RESEND_API_KEY is set, otherwise Brevo when
 * BREVO_API_KEY and BREVO_SENDER_EMAIL are set. With neither, emails are only logged
 * (SANDBOX_LOGGED) in notification_logs. Every email is recorded in notification_logs, and
 * temporary failures are retried every 5 minutes without affecting financial transactions.
 */
@Service
public class EmailNotificationService {

    private static final Logger logger = LoggerFactory.getLogger(EmailNotificationService.class);
    /** Resend's shared test sender: works without verifying a domain, but only delivers to your own Resend account email. */
    private static final String RESEND_TEST_SENDER = "onboarding@resend.dev";

    @Value("${smtp.host:smtp.gmail.com}")
    private String smtpHost;

    @Value("${smtp.port:587}")
    private int smtpPort;

    @Value("${smtp.username:}")
    private String smtpUsername;

    @Value("${smtp.password:}")
    private String smtpPassword;

    @Value("${smtp.from.email:}")
    private String smtpFromEmail;

    @Value("${smtp.starttls:true}")
    private boolean smtpStartTls;

    /** Connect timeout for SMTP, shared with the other external calls. */
    @Value("${external.http.connect-timeout-ms:5000}")
    private long connectTimeoutMs;

    private volatile JavaMailSenderImpl mailSender;

    @Value("${resend.api.key:}")
    private String resendApiKey;

    @Value("${resend.from.email:}")
    private String resendFromEmail;

    @Value("${brevo.api.key:}")
    private String brevoApiKey;

    // Must be a sender address you have verified in Brevo (Senders, Domains & Dedicated IPs).
    // Brevo rejects or silently drops mail sent from unverified addresses.
    @Value("${brevo.sender.email:}")
    private String senderEmail;

    @Value("${brevo.sender.name:Utang na Loob}")
    private String senderName;

    @Value("${utangnaloob.app.frontendResetUrl:http://localhost:3000/standalone.html#/reset-password}")
    private String frontendResetUrl;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NotificationLogRepository notificationLogRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private HttpClient httpClient;

    @Autowired
    private AfterCommitDispatcher afterCommitDispatcher;

    @Value("${resend.api.base-url:https://api.resend.com}")
    private String resendApiBaseUrl;

    @Value("${brevo.api.base-url:https://api.brevo.com}")
    private String brevoApiBaseUrl;

    /** Per-request (read) timeout for calls to the external API. */
    @Value("${external.http.read-timeout-ms:10000}")
    private long readTimeoutMs;

    /** True when an email provider (SMTP, Resend or Brevo) is set up, so emails are actually delivered. */
    public boolean isConfigured() {
        return isSmtpConfigured() || isResendConfigured() || isBrevoConfigured();
    }

    /** True when both the SMTP username and password are set. */
    public boolean isSmtpConfigured() {
        return smtpUsername != null && !smtpUsername.isBlank()
                && smtpPassword != null && !smtpPassword.isBlank();
    }

    public boolean isResendConfigured() {
        return resendApiKey != null && !resendApiKey.isBlank();
    }

    /** True only when both the Brevo API key and a sender address are set. */
    public boolean isBrevoConfigured() {
        return brevoApiKey != null && !brevoApiKey.isBlank()
                && senderEmail != null && !senderEmail.isBlank();
    }

    /** "SMTP", "RESEND", "BREVO" or "NONE", in that order of preference. */
    public String activeProvider() {
        return isSmtpConfigured() ? "SMTP" : isResendConfigured() ? "RESEND" : isBrevoConfigured() ? "BREVO" : "NONE";
    }

    private String smtpSender() {
        return (smtpFromEmail != null && !smtpFromEmail.isBlank()) ? smtpFromEmail.trim() : smtpUsername.trim();
    }

    /** Built on first use from the smtp.* settings, with timeouts so a slow server cannot hang a request. */
    private JavaMailSenderImpl mailSender() {
        JavaMailSenderImpl sender = mailSender;
        if (sender == null) {
            synchronized (this) {
                if (mailSender == null) {
                    JavaMailSenderImpl impl = new JavaMailSenderImpl();
                    impl.setHost(smtpHost.trim());
                    impl.setPort(smtpPort);
                    impl.setUsername(smtpUsername.trim());
                    // Google shows App Passwords in groups of four; the spaces are not part of the password.
                    impl.setPassword(smtpPassword.replace(" ", ""));
                    impl.setDefaultEncoding("UTF-8");
                    Properties props = impl.getJavaMailProperties();
                    props.put("mail.transport.protocol", "smtp");
                    props.put("mail.smtp.auth", "true");
                    props.put("mail.smtp.starttls.enable", String.valueOf(smtpStartTls));
                    props.put("mail.smtp.starttls.required", String.valueOf(smtpStartTls));
                    props.put("mail.smtp.connectiontimeout", String.valueOf(connectTimeoutMs));
                    props.put("mail.smtp.timeout", String.valueOf(readTimeoutMs));
                    props.put("mail.smtp.writetimeout", String.valueOf(readTimeoutMs));
                    mailSender = impl;
                }
                sender = mailSender;
            }
        }
        return sender;
    }

    private String resendSender() {
        return (resendFromEmail != null && !resendFromEmail.isBlank()) ? resendFromEmail.trim() : RESEND_TEST_SENDER;
    }

    /**
     * Startup self-check so a misconfigured mail setup shows up in the console right away,
     * instead of users silently never receiving their password reset emails.
     * Non-fatal: the application keeps running whatever the result.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void verifyEmailConfigurationOnStartup() {
        if (isSmtpConfigured()) {
            try {
                mailSender().testConnection();
                logger.info("Email is sent via SMTP ({}:{}) from {}. Reset links point to {}",
                        smtpHost, smtpPort, smtpSender(), frontendResetUrl);
            } catch (MailAuthenticationException e) {
                logger.error("EMAIL BROKEN: the SMTP server rejected SMTP_USERNAME/SMTP_PASSWORD. For Gmail, SMTP_PASSWORD must be "
                        + "a Google App Password (Google Account > Security > App passwords), not your normal password.");
            } catch (Exception e) {
                logger.warn("Could not connect to SMTP server {}:{} to verify email configuration: {}", smtpHost, smtpPort, e.getMessage());
            }
            return;
        }
        if (isResendConfigured()) {
            if (RESEND_TEST_SENDER.equals(resendSender())) {
                logger.warn("Email is sent via Resend from the test sender {}: Resend only delivers these to the email address "
                        + "of your own Resend account. To email other people, verify a domain in Resend and set RESEND_FROM_EMAIL.",
                        RESEND_TEST_SENDER);
            } else {
                logger.info("Email is sent via Resend from {}. Reset links point to {}", resendSender(), frontendResetUrl);
            }
            return;
        }
        if (brevoApiKey == null || brevoApiKey.isBlank()) {
            logger.warn("EMAIL DISABLED: no email provider is configured. Password reset links and notifications will NOT be emailed. "
                    + "Set RESEND_API_KEY (or BREVO_API_KEY and BREVO_SENDER_EMAIL); see backend/.env.example.");
            return;
        }
        if (senderEmail == null || senderEmail.isBlank()) {
            logger.warn("EMAIL DISABLED: BREVO_SENDER_EMAIL is not set. Use an address you have verified as a sender in Brevo.");
            return;
        }
        try {
            HttpResponse<String> account = brevoGet("/account");
            if (account.statusCode() == 401) {
                logger.error("EMAIL BROKEN: Brevo rejected BREVO_API_KEY (HTTP 401). Create a new API key (v3) in Brevo > SMTP & API > API Keys.");
                return;
            }
            if (account.statusCode() == 403) {
                // A restricted key that can send but not read the account: fine, just nothing to verify here.
                logger.info("Email is sent via Brevo from {}. The API key is restricted (no account/sender read access), "
                        + "so the startup check is skipped; sending is unaffected. Reset links point to {}",
                        senderEmail, frontendResetUrl);
                return;
            }
            if (account.statusCode() < 200 || account.statusCode() >= 300) {
                logger.warn("Brevo account check returned HTTP {}: {}", account.statusCode(), account.body());
                return;
            }
            HttpResponse<String> senders = brevoGet("/senders");
            if (senders.statusCode() >= 200 && senders.statusCode() < 300) {
                boolean verified = false;
                for (var node : objectMapper.readTree(senders.body()).path("senders")) {
                    if (senderEmail.trim().equalsIgnoreCase(node.path("email").asText())
                            && node.path("active").asBoolean(false)) {
                        verified = true;
                        break;
                    }
                }
                if (verified) {
                    logger.info("Brevo email is ready: API key valid, sender '{}' is verified. Reset links point to {}",
                            senderEmail, frontendResetUrl);
                } else {
                    logger.warn("CHECK EMAIL SETUP: sender '{}' is not listed as an active sender in your Brevo account, so Brevo may reject "
                            + "or drop your emails. Add and verify it in Brevo > Senders, Domains & Dedicated IPs, or change BREVO_SENDER_EMAIL. "
                            + "(You can ignore this if you authenticated the whole domain instead.)", senderEmail);
                }
            }
        } catch (Exception e) {
            logger.warn("Could not reach Brevo to verify email configuration: {}", e.getMessage());
        }
    }

    private HttpResponse<String> brevoGet(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(brevoApiBaseUrl + "/v3" + path))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("accept", "application/json")
                .header("api-key", brevoApiKey.trim())
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Core helper to dispatch an HTML email via the active provider (Resend or Brevo).
     * Persists every notification in NotificationLog and queues failures for retry (NFR-R3).
     */
    public boolean sendHtmlEmail(String toEmail, String toName, String subject, String htmlContent) {
        return sendHtmlEmail(toEmail, toName, subject, htmlContent, "TRANSACTIONAL");
    }

    public boolean sendHtmlEmail(String toEmail, String toName, String subject, String htmlContent, String notificationType) {
        if (toEmail == null || toEmail.isBlank()) {
            return false;
        }

        NotificationLog log = new NotificationLog();
        userRepository.findByEmail(toEmail.trim().toLowerCase()).ifPresent(log::setUser);
        log.setChannel("EMAIL");
        log.setNotificationType(notificationType != null ? notificationType : "TRANSACTIONAL");
        log.setRecipientAddress(toEmail.trim().toLowerCase());
        log.setSubject(subject);
        log.setMessageBody(htmlContent);

        if (!isConfigured()) {
            logger.warn("No email provider is configured. Logged sandbox email '{}' for {}", subject, toEmail);
            log.setDispatchStatus("SANDBOX_LOGGED");
            log.setSentAt(LocalDateTime.now());
            notificationLogRepository.save(log);
            return false;
        }

        if (isRetryable(log) && afterCommitDispatcher.canDefer()) {
            // Deliver after the loan/payment transaction commits, off the request thread (NFR-R3).
            log.setDispatchStatus("QUEUED");
            Long logId = notificationLogRepository.save(log).getId();
            afterCommitDispatcher.afterCommit("email " + log.getNotificationType(),
                    () -> deliverQueued(logId, toEmail, toName, subject, htmlContent));
            return true;
        }

        boolean sent = dispatch(toEmail, toName, subject, htmlContent, log);
        notificationLogRepository.save(log);
        return sent;
    }

    private void deliverQueued(Long logId, String toEmail, String toName, String subject, String htmlContent) {
        notificationLogRepository.findById(logId).ifPresent(log -> {
            dispatch(toEmail, toName, subject, htmlContent, log);
            notificationLogRepository.save(log);
        });
    }

    private boolean dispatch(String toEmail, String toName, String subject, String htmlContent, NotificationLog log) {
        if (isSmtpConfigured()) {
            return dispatchViaSmtp(toEmail, toName, subject, htmlContent, log);
        }
        return isResendConfigured()
                ? dispatchViaResend(toEmail, subject, htmlContent, log)
                : dispatchViaBrevo(toEmail, toName, subject, htmlContent, log);
    }

    private boolean dispatchViaSmtp(String toEmail, String toName, String subject, String htmlContent, NotificationLog log) {
        try {
            JavaMailSenderImpl sender = mailSender();
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(smtpSender(), senderName);
            if (toName != null && !toName.isBlank()) {
                helper.setTo(new jakarta.mail.internet.InternetAddress(toEmail, toName, "UTF-8"));
            } else {
                helper.setTo(toEmail);
            }
            helper.setSubject(subject);
            // Plain-text alternative first, HTML second: clients show the richest part they support.
            helper.setText(htmlToText(htmlContent), htmlContent);
            sender.send(message);

            logger.info("SMTP email '{}' sent successfully to {}", subject, toEmail);
            log.setDispatchStatus("SENT");
            log.setSentAt(LocalDateTime.now());
            log.setErrorMessage(null);
            return true;
        } catch (MailAuthenticationException e) {
            // Wrong username/App Password: retrying will not help.
            logger.error("SMTP login failed sending '{}' to {}: {}. For Gmail, SMTP_PASSWORD must be a Google App Password.",
                    subject, toEmail, e.getMessage());
            log.setDispatchStatus("FAILED");
            String msg = "SMTP authentication failed: " + e.getMessage();
            log.setErrorMessage(msg.substring(0, Math.min(450, msg.length())));
            return false;
        } catch (MailException | jakarta.mail.MessagingException | java.io.UnsupportedEncodingException e) {
            return recordNetworkFailure("SMTP", e, subject, toEmail, log);
        }
    }

    private boolean dispatchViaResend(String toEmail, String subject, String htmlContent, NotificationLog log) {
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("from", senderName + " <" + resendSender() + ">");
            payload.put("to", List.of(toEmail));
            payload.put("subject", subject);
            payload.put("html", htmlContent);
            payload.put("text", htmlToText(htmlContent));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(resendApiBaseUrl + "/emails"))
                    .timeout(Duration.ofMillis(readTimeoutMs))
                    .header("Authorization", "Bearer " + resendApiKey.trim())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return recordProviderResponse("Resend", response, subject, toEmail, log);
        } catch (Exception e) {
            return recordNetworkFailure("Resend", e, subject, toEmail, log);
        }
    }

    /** Shared result handling: 2xx = SENT; 429/5xx = retry later; other 4xx (bad key, unverified sender) = FAILED. */
    private boolean recordProviderResponse(String provider, HttpResponse<String> response, String subject,
                                           String toEmail, NotificationLog log) {
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            logger.info("{} email '{}' sent successfully to {} (status {})", provider, subject, toEmail, response.statusCode());
            log.setDispatchStatus("SENT");
            log.setSentAt(LocalDateTime.now());
            log.setErrorMessage(null);
            return true;
        }
        logger.error("{} API returned error status {} for '{}' to {}: {}", provider, response.statusCode(), subject, toEmail, response.body());
        boolean retryable = response.statusCode() == 429 || response.statusCode() >= 500;
        log.setDispatchStatus(retryable && isRetryable(log) ? "QUEUED_RETRY" : "FAILED");
        String err = provider + " HTTP " + response.statusCode() + " " + (response.body() != null ? response.body() : "");
        log.setErrorMessage(err.substring(0, Math.min(450, err.length())));
        return false;
    }

    private boolean recordNetworkFailure(String provider, Exception e, String subject, String toEmail, NotificationLog log) {
        logger.error("Failed to send {} email '{}' to {}: {}", provider, subject, toEmail, e.getMessage());
        log.setDispatchStatus(isRetryable(log) ? "QUEUED_RETRY" : "FAILED");
        String msg = e.getMessage() != null ? e.getMessage() : "Network error";
        log.setErrorMessage(msg.substring(0, Math.min(450, msg.length())));
        return false;
    }

    private boolean dispatchViaBrevo(String toEmail, String toName, String subject, String htmlContent, NotificationLog log) {
        try {
            String safeName = (toName != null && !toName.isBlank()) ? toName : "Valued Borrower";

            Map<String, Object> payload = new HashMap<>();
            payload.put("sender", Map.of("name", senderName, "email", senderEmail));
            payload.put("to", List.of(Map.of("email", toEmail, "name", safeName)));
            payload.put("subject", subject);
            payload.put("htmlContent", htmlContent);
            // A plain-text alternative improves inbox placement (HTML-only mail is more often flagged as spam).
            payload.put("textContent", htmlToText(htmlContent));

            String jsonBody = objectMapper.writeValueAsString(payload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(brevoApiBaseUrl + "/v3/smtp/email"))
                    .timeout(Duration.ofMillis(readTimeoutMs))
                    .header("accept", "application/json")
                    .header("content-type", "application/json")
                    .header("api-key", brevoApiKey.trim())
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            return recordProviderResponse("Brevo", response, subject, toEmail, log);
        } catch (Exception e) {
            return recordNetworkFailure("Brevo", e, subject, toEmail, log);
        }
    }

    /**
     * Password reset emails are not retried in the background: the user is told right away that sending
     * failed and can ask again, and a link that shows up minutes later could already be expired or replaced.
     */
    private boolean isRetryable(NotificationLog log) {
        return !"PASSWORD_RESET".equals(log.getNotificationType());
    }

    private static final Pattern TAGS = Pattern.compile("<[^>]+>");

    private String htmlToText(String html) {
        String text = html.replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|h[1-6])>", "\n\n")
                .replaceAll("(?i)<a [^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", "$2: $1");
        text = TAGS.matcher(text).replaceAll("");
        return text.replace("&mdash;", "-").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&rarr;", "->")
                .replaceAll("[ \t]+", " ").replaceAll("\n\\s*\n\\s*\n+", "\n\n").trim();
    }

    /**
     * NFR-R3: Retry queued failed email notifications every 5 minutes without impacting financial commits.
     */
    @Scheduled(fixedDelay = 300000)
    public void retryQueuedNotifications() {
        if (!isConfigured()) {
            return;
        }
        List<NotificationLog> queued = new java.util.ArrayList<>(notificationLogRepository
                .findByDispatchStatusAndRetryCountLessThanOrderByCreatedAtAsc("QUEUED_RETRY", 3));
        // Deferred sends that never ran (e.g. the server stopped right after the commit).
        notificationLogRepository.findByDispatchStatusAndRetryCountLessThanOrderByCreatedAtAsc("QUEUED", 3).stream()
                .filter(l -> l.getCreatedAt().isBefore(LocalDateTime.now().minusMinutes(10)))
                .forEach(queued::add);
        for (NotificationLog log : queued) {
            if (!"EMAIL".equalsIgnoreCase(log.getChannel())) continue;
            log.setRetryCount(log.getRetryCount() + 1);
            boolean ok = dispatch(log.getRecipientAddress(), null, log.getSubject(), log.getMessageBody(), log);
            if (!ok && log.getRetryCount() >= 3) {
                log.setDispatchStatus("FAILED");
            }
            notificationLogRepository.save(log);
        }
    }

    public Page<NotificationResponse> getUserNotificationsPage(Long userId, Pageable pageable) {
        return notificationLogRepository.findByUserId(userId, pageable).map(NotificationResponse::from);
    }

    public List<NotificationLog> getUserNotifications(Long userId) {
        return notificationLogRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public boolean sendPasswordResetEmail(String toEmail, String toName, String token, int expiryMinutes) {
        String resetLink = buildResetLink(token);
        String body = "<h2 style=\"color: #10b981; margin-top: 0;\">Utang na Loob &mdash; Password Reset</h2>"
                + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                + "<p>We received a request to reset your password. Click the button below to set a new password (valid for <strong>" + expiryMinutes + " minutes</strong>):</p>"
                + "<p style=\"margin: 24px 0;\"><a href=\"" + resetLink + "\" style=\"background: #10b981; color: #020617; padding: 12px 20px; text-decoration: none; font-weight: bold; border-radius: 8px; display: inline-block;\">Reset Password</a></p>"
                + "<p style=\"font-size: 13px; color: #94a3b8;\">Or copy and paste this verification token into the Reset Password form:</p>"
                + "<p style=\"background: #020617; padding: 10px 14px; border-radius: 6px; font-family: monospace; color: #fbbf24; word-break: break-all;\">" + escapeHtml(token) + "</p>"
                + "<p style=\"font-size: 12px; color: #64748b; margin-top: 24px;\">If you did not request this, you can safely ignore this email.</p>";
        return sendHtmlEmail(toEmail, toName, "Reset Your Utang na Loob Password", wrapLayout(body), "PASSWORD_RESET");
    }

    /** The reset page link with the token, shared by the email and the SMS. */
    public String buildResetLink(String token) {
        return frontendResetUrl + "?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    /**
     * FR-027: Automated transactional email receipt immediately following installment repayment.
     */
    /** Everything a payment receipt shows. Amounts in PHP; installmentNumber is null for a payment not tied to one. */
    public record PaymentReceipt(String toEmail, String toName, String txRef, String loanRef, Integer installmentNumber,
                                 java.time.LocalDateTime paidAt, BigDecimal amountPaid, String paymentMethod,
                                 BigDecimal principal, BigDecimal interest, BigDecimal fee, BigDecimal penalty,
                                 BigDecimal remainingLoanBalance, BigDecimal availableCredit) {
    }

    /**
     * FR-027: itemised payment receipt: what was paid, for which loan and installment, and how it was applied.
     */
    public boolean sendPaymentReceiptEmail(PaymentReceipt r) {
        String paidAt = r.paidAt().format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, yyyy h:mm a"));
        String appliedTo = escapeHtml(r.loanRef())
                + (r.installmentNumber() != null ? " &bull; Installment #" + r.installmentNumber() : "");
        String body = "<h2 style=\"color: #d4a853; margin-top: 0;\">Official Payment Receipt</h2>"
                + "<p>Hi " + escapeHtml(safeName(r.toName())) + ",</p>"
                + "<p>We received your payment. Thank you! Here is your receipt.</p>"
                + "<table style=\"width: 100%; border-collapse: collapse; background: #020617; border-radius: 8px; font-size: 14px; margin: 16px 0;\">"
                + receiptRow("Reference No.", "<span style=\"font-family: monospace;\">" + escapeHtml(r.txRef()) + "</span>")
                + receiptRow("Date Paid", escapeHtml(paidAt))
                + receiptRow("Applied To", appliedTo)
                + receiptRow("Payment Method", escapeHtml(r.paymentMethod()))
                + receiptRow("Principal", peso(r.principal()))
                + receiptRow("Interest", peso(r.interest()))
                + receiptRow("Processing Fee", peso(r.fee()))
                + (r.penalty() != null && r.penalty().signum() > 0 ? receiptRow("Penalty", peso(r.penalty())) : "")
                + "<tr><td style=\"padding: 12px; border-top: 1px solid #334155; font-weight: bold;\">Total Paid</td>"
                + "<td style=\"padding: 12px; border-top: 1px solid #334155; text-align: right; font-weight: bold; font-size: 16px; color: #d4a853;\">"
                + peso(r.amountPaid()) + "</td></tr>"
                + "</table>"
                + "<table style=\"width: 100%; border-collapse: collapse; font-size: 13px;\">"
                + receiptRow("Remaining Loan Balance", peso(r.remainingLoanBalance()))
                + receiptRow("Available Credit Limit", peso(r.availableCredit()))
                + "</table>"
                + "<p style=\"font-size: 12px; color: #64748b; margin-top: 16px;\">You can view and print this receipt any time under "
                + "Repayment History in your Utang na Loob dashboard.</p>";
        return sendHtmlEmail(r.toEmail(), r.toName(), "Payment Receipt (" + r.txRef() + ") - Utang na Loob",
                wrapLayout(body), "PAYMENT_RECEIPT");
    }

    private String receiptRow(String label, String valueHtml) {
        return "<tr><td style=\"padding: 8px 12px; color: #94a3b8;\">" + label + "</td>"
                + "<td style=\"padding: 8px 12px; text-align: right;\">" + valueHtml + "</td></tr>";
    }

    private String peso(BigDecimal amount) {
        BigDecimal v = amount != null ? amount : BigDecimal.ZERO;
        return "PHP " + new java.text.DecimalFormat("#,##0.00").format(v);
    }

    /**
     * FR-028: Daily due-date reminder email (3 days and 1 day prior to due date).
     */
    public boolean sendDueDateReminderEmail(String toEmail, String toName, Long loanId, int installmentNumber,
                                            LocalDate dueDate, BigDecimal totalDue, long daysRemaining) {
        String body = "<h2 style=\"color: #38bdf8; margin-top: 0;\">Upcoming Payment Reminder</h2>"
                + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                + "<p>This is a friendly reminder that Installment #" + installmentNumber + " for Loan #" + loanId
                + " is due in <strong>" + daysRemaining + " day(s)</strong> (on <strong>" + dueDate + "</strong>).</p>"
                + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; margin: 16px 0; font-size: 14px;\">"
                + "<div><strong>Installment Due:</strong> PHP " + totalDue + "</div>"
                + "<div><strong>Due Date:</strong> " + dueDate + "</div>"
                + "</div>"
                + "<p>Please settle on or before the due date to avoid late penalties and keep your credit standing active.</p>";
        return sendHtmlEmail(toEmail, toName, "Payment Due in " + daysRemaining + " Day(s) - Utang na Loob", wrapLayout(body), "DUE_REMINDER");
    }

    /**
     * FR-029: Urgent overdue alert email when an installment enters OVERDUE status.
     */
    public boolean sendOverdueAlertEmail(String toEmail, String toName, Long loanId, int installmentNumber,
                                         LocalDate dueDate, BigDecimal principalAndInterestDue, BigDecimal penaltyFee) {
        BigDecimal totalPayable = principalAndInterestDue.add(penaltyFee);
        String body = "<h2 style=\"color: #f43f5e; margin-top: 0;\">Urgent: Overdue Installment Notice</h2>"
                + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                + "<p>Installment #" + installmentNumber + " for Loan #" + loanId + " (originally due on <strong>" + dueDate + "</strong>) is now <strong>OVERDUE</strong>.</p>"
                + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; border: 1px solid #f43f5e; margin: 16px 0; font-size: 14px;\">"
                + "<div><strong>Installment Balance:</strong> PHP " + principalAndInterestDue + "</div>"
                + "<div><strong>Late Penalty Applied:</strong> PHP " + penaltyFee + "</div>"
                + "<div><strong>Total Amount to Settle:</strong> PHP " + totalPayable + "</div>"
                + "</div>"
                + "<p>Your revolving credit line is temporarily suspended for new drawdowns until overdue balances and penalties are settled in full. Please log in to your Borrower Portal to pay via GCash, Maya, or Card.</p>";
        return sendHtmlEmail(toEmail, toName, "URGENT: Overdue Payment Notice (Loan #" + loanId + ") - Utang na Loob", wrapLayout(body), "OVERDUE_ALERT");
    }

    /**
     * Activity Diagram: Dispatch KYC approval or rejection notification email.
     */
    public boolean sendKycDecisionEmail(String toEmail, String toName, boolean approved, BigDecimal creditLimit, String reason) {
        String body;
        String subject;
        if (approved) {
            subject = "KYC Verified & Credit Line Activated - Utang na Loob";
            body = "<h2 style=\"color: #10b981; margin-top: 0;\">KYC Verification Approved!</h2>"
                    + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                    + "<p>Your identity and income documents have been verified. Your revolving credit line is now active!</p>"
                    + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; margin: 16px 0; font-size: 14px;\">"
                    + "<div><strong>Assigned Revolving Credit Limit:</strong> PHP " + creditLimit + "</div>"
                    + "</div>"
                    + "<p>You can now simulate and request cash advance drawdowns directly from your Borrower Dashboard.</p>";
        } else {
            subject = "KYC Application Update - Utang na Loob";
            body = "<h2 style=\"color: #f59e0b; margin-top: 0;\">KYC Application Requires Resubmission</h2>"
                    + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                    + "<p>Your KYC submission was not approved at this time.</p>"
                    + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; margin: 16px 0; font-size: 14px;\">"
                    + "<div><strong>Underwriter Feedback:</strong> " + escapeHtml(reason != null ? reason : "Please submit clearer documents.") + "</div>"
                    + "</div>"
                    + "<p>Please log in to your Borrower Dashboard to update and resubmit your documents.</p>";
        }
        return sendHtmlEmail(toEmail, toName, subject, wrapLayout(body), "KYC_DECISION");
    }

    /**
     * Sequence Diagram: Dispatch Loan Disbursal Statement email.
     */
    public boolean sendLoanDisbursalEmail(String toEmail, String toName, Long loanId, BigDecimal principal,
                                          BigDecimal totalRepayment, String frequency, int terms) {
        String body = "<h2 style=\"color: #10b981; margin-top: 0;\">Loan Disbursed Successfully</h2>"
                + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                + "<p>Your cash advance request (Loan #" + loanId + ") has been disbursed.</p>"
                + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; margin: 16px 0; font-size: 14px;\">"
                + "<div><strong>Principal Disbursed:</strong> PHP " + principal + "</div>"
                + "<div><strong>Total Repayment (incl. interest &amp; fees):</strong> PHP " + totalRepayment + "</div>"
                + "<div><strong>Schedule:</strong> " + terms + " term(s) (" + escapeHtml(frequency) + ")</div>"
                + "</div>"
                + "<p>Log in anytime to view your itemized amortization schedule or make early repayments.</p>";
        return sendHtmlEmail(toEmail, toName, "Loan Disbursal Statement (Loan #" + loanId + ") - Utang na Loob", wrapLayout(body), "LOAN_DISBURSAL");
    }

    /**
     * FR-013: Notify borrower when their credit limit is automatically upgraded after consecutive on-time loans.
     */
    public boolean sendCreditLimitUpgradeEmail(String toEmail, String toName, BigDecimal oldLimit, BigDecimal newLimit) {
        String body = "<h2 style=\"color: #10b981; margin-top: 0;\">Credit Limit Upgraded!</h2>"
                + "<p>Hi " + escapeHtml(safeName(toName)) + ",</p>"
                + "<p>Congratulations on completing two consecutive installment loans on time! As a reward for your strong repayment history, your revolving credit limit has been automatically increased.</p>"
                + "<div style=\"background: #020617; padding: 16px; border-radius: 8px; margin: 16px 0; font-size: 14px;\">"
                + "<div><strong>Previous Limit:</strong> PHP " + oldLimit + "</div>"
                + "<div><strong>New Credit Limit:</strong> PHP " + newLimit + "</div>"
                + "</div>";
        return sendHtmlEmail(toEmail, toName, "Your Credit Limit Has Increased! - Utang na Loob", wrapLayout(body), "LIMIT_UPGRADE");
    }

    private String wrapLayout(String innerHtml) {
        return "<div style=\"font-family: Arial, sans-serif; max-width: 560px; margin: 0 auto; padding: 24px; background: #0f172a; color: #e2e8f0; border-radius: 12px;\">"
                + innerHtml
                + "</div>";
    }

    private String safeName(String toName) {
        return (toName != null && !toName.isBlank()) ? toName : "Valued Borrower";
    }

    private String escapeHtml(String input) {
        return input.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
