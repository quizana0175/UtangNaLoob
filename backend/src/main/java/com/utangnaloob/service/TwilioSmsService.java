package com.utangnaloob.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.NotificationLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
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
import java.util.Base64;
import java.util.List;

/**
 * FR-030: SMS notifications via the Twilio Programmable Messaging REST API.
 *
 * Sends password reset codes, due-date reminders, payment receipts, loan disbursal notices,
 * KYC decisions, credit limit upgrades and overdue alerts to the borrower's PH mobile number.
 * Every SMS is recorded in notification_logs (channel SMS). Without Twilio credentials the SMS is
 * only logged (SANDBOX_LOGGED). Temporary failures are retried every 5 minutes (NFR-R3), and an
 * SMS failure never rolls back the financial transaction that triggered it.
 *
 * Amounts are written as "PHP" rather than the peso sign: a non-GSM character such as the peso sign
 * switches the whole SMS to UCS-2 encoding, which cuts a segment from 160 to 70 characters.
 */
@Service
public class TwilioSmsService {

    private static final Logger logger = LoggerFactory.getLogger(TwilioSmsService.class);
    private static final String PREFIX = "[Utang na Loob] ";
    private static final int MAX_RETRIES = 3;

    @Value("${twilio.account.sid:}")
    private String accountSid;

    @Value("${twilio.auth.token:}")
    private String authToken;

    @Value("${twilio.from.number:}")
    private String fromNumber;

    @Autowired
    private NotificationLogRepository notificationLogRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HttpClient httpClient;

    @Autowired
    private AfterCommitDispatcher afterCommitDispatcher;

    @Value("${twilio.api.base-url:https://api.twilio.com}")
    private String twilioApiBaseUrl;

    /** Per-request (read) timeout for calls to the external API. */
    @Value("${external.http.read-timeout-ms:10000}")
    private long readTimeoutMs;

    public boolean isConfigured() {
        return accountSid != null && !accountSid.isBlank()
                && authToken != null && !authToken.isBlank()
                && fromNumber != null && !fromNumber.isBlank();
    }

    /**
     * Startup self-check: confirms the Twilio credentials work and warns about trial-account limits,
     * so a broken SMS setup shows up in the console instead of SMS silently never arriving. Non-fatal.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void verifySmsConfigurationOnStartup() {
        if (!isConfigured()) {
            logger.warn("SMS DISABLED: TWILIO_ACCOUNT_SID, TWILIO_AUTH_TOKEN and TWILIO_FROM_NUMBER are not all set. "
                    + "SMS notifications will only be logged (see backend/.env.example).");
            return;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(twilioApiBaseUrl + "/2010-04-01/Accounts/" + accountSid.trim() + ".json"))
                    .timeout(Duration.ofMillis(readTimeoutMs))
                    .header("Authorization", basicAuth())
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 401) {
                logger.error("SMS BROKEN: Twilio rejected TWILIO_ACCOUNT_SID / TWILIO_AUTH_TOKEN (HTTP 401). "
                        + "Copy both again from the Twilio Console > Account Info.");
                return;
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                logger.warn("Twilio account check returned HTTP {}: {}", resp.statusCode(), resp.body());
                return;
            }
            JsonNode account = objectMapper.readTree(resp.body());
            String type = account.path("type").asText("");
            if ("Trial".equalsIgnoreCase(type)) {
                logger.warn("Twilio SMS is ready on a TRIAL account, sending from {}. Trial accounts only deliver to phone numbers "
                        + "you have verified in Twilio (Phone Numbers > Verified Caller IDs), the Philippines must be enabled under "
                        + "Messaging > Settings > Geo permissions, and every SMS starts with 'Sent from your Twilio trial account'.",
                        fromNumber.trim());
            } else {
                logger.info("Twilio SMS is ready, sending from {}.", fromNumber.trim());
            }
        } catch (Exception e) {
            logger.warn("Could not reach Twilio to verify SMS configuration: {}", e.getMessage());
        }
    }

    /**
     * Sends one SMS and records it in notification_logs. Returns true only if Twilio accepted it.
     * Never throws: notification problems must not break the caller's transaction.
     */
    public boolean sendSms(User user, String toPhone, String notificationType, String messageText) {
        if (toPhone == null || toPhone.isBlank()) {
            return false;
        }
        NotificationLog log = new NotificationLog();
        log.setUser(user);
        log.setChannel("SMS");
        log.setNotificationType(notificationType);
        log.setRecipientAddress(normalizePhPhone(toPhone));
        log.setSubject("SMS: " + notificationType);
        log.setMessageBody(messageText);

        if (!isConfigured()) {
            log.setDispatchStatus("SANDBOX_LOGGED");
            log.setSentAt(LocalDateTime.now());
            saveQuietly(log);
            logger.info("Twilio not configured; logged sandbox SMS [{}] to {}", notificationType, log.getRecipientAddress());
            return false;
        }

        if (!"PASSWORD_RESET".equals(notificationType) && afterCommitDispatcher.canDefer()) {
            // Deliver after the surrounding transaction commits, off the request thread.
            log.setDispatchStatus("QUEUED");
            NotificationLog saved = notificationLogRepository.save(log);
            afterCommitDispatcher.afterCommit("sms " + notificationType,
                    () -> notificationLogRepository.findById(saved.getId()).ifPresent(l -> {
                        dispatch(l);
                        saveQuietly(l);
                    }));
            return true;
        }

        boolean sent = dispatch(log);
        saveQuietly(log);
        return sent;
    }

    private boolean dispatch(NotificationLog log) {
        try {
            String form = "To=" + URLEncoder.encode(log.getRecipientAddress(), StandardCharsets.UTF_8)
                    + "&From=" + URLEncoder.encode(fromNumber.trim(), StandardCharsets.UTF_8)
                    + "&Body=" + URLEncoder.encode(log.getMessageBody(), StandardCharsets.UTF_8);

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(twilioApiBaseUrl + "/2010-04-01/Accounts/" + accountSid.trim() + "/Messages.json"))
                    .timeout(Duration.ofMillis(readTimeoutMs))
                    .header("Authorization", basicAuth())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                log.setDispatchStatus("SENT");
                log.setSentAt(LocalDateTime.now());
                log.setErrorMessage(null);
                logger.info("Twilio SMS [{}] sent to {}", log.getNotificationType(), log.getRecipientAddress());
                return true;
            }

            // Twilio errors look like {"code": 21608, "message": "...", "more_info": "https://www.twilio.com/docs/errors/21608"}
            String detail = resp.body();
            try {
                JsonNode err = objectMapper.readTree(resp.body());
                detail = "Twilio error " + err.path("code").asText("?") + ": " + err.path("message").asText("");
            } catch (Exception ignored) {
            }
            logger.error("Twilio SMS [{}] to {} failed with HTTP {}: {}",
                    log.getNotificationType(), log.getRecipientAddress(), resp.statusCode(), detail);
            // 4xx (unverified trial number, blocked country, invalid number, bad credentials) won't fix themselves.
            boolean retryable = resp.statusCode() == 429 || resp.statusCode() >= 500;
            log.setDispatchStatus(retryable && isRetryable(log) ? "QUEUED_RETRY" : "FAILED");
            log.setErrorMessage(truncate("HTTP " + resp.statusCode() + " " + detail));
            return false;
        } catch (Exception e) {
            logger.error("Twilio SMS [{}] to {} failed: {}", log.getNotificationType(), log.getRecipientAddress(), e.getMessage());
            log.setDispatchStatus(isRetryable(log) ? "QUEUED_RETRY" : "FAILED");
            log.setErrorMessage(truncate(e.getMessage() != null ? e.getMessage() : "Network error"));
            return false;
        }
    }

    /** Reset codes are not retried later: the user is told right away and a late code may already be expired. */
    private boolean isRetryable(NotificationLog log) {
        return !"PASSWORD_RESET".equals(log.getNotificationType());
    }

    /** NFR-R3: retry queued SMS every 5 minutes, at most 3 times. */
    @Scheduled(fixedDelay = 300000, initialDelay = 60000)
    public void retryQueuedSms() {
        if (!isConfigured()) {
            return;
        }
        List<NotificationLog> queued = new java.util.ArrayList<>(notificationLogRepository
                .findByDispatchStatusAndRetryCountLessThanOrderByCreatedAtAsc("QUEUED_RETRY", MAX_RETRIES));
        // Deferred sends that never ran (e.g. the server stopped right after the commit).
        notificationLogRepository.findByDispatchStatusAndRetryCountLessThanOrderByCreatedAtAsc("QUEUED", MAX_RETRIES).stream()
                .filter(l -> l.getCreatedAt().isBefore(LocalDateTime.now().minusMinutes(10)))
                .forEach(queued::add);
        for (NotificationLog log : queued) {
            if (!"SMS".equalsIgnoreCase(log.getChannel())) continue;
            log.setRetryCount(log.getRetryCount() + 1);
            boolean ok = dispatch(log);
            if (!ok && log.getRetryCount() >= MAX_RETRIES) {
                log.setDispatchStatus("FAILED");
            }
            saveQuietly(log);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Message templates. Each returns false (and sends nothing) when the borrower has no mobile number.
    // ---------------------------------------------------------------------------------------------

    /** FR-030: one-time security code (password reset). */
    public boolean sendPasswordResetSms(User user, String token, String resetLink, int expiryMinutes) {
        if (!hasPhone(user)) return false;
        String msg = PREFIX + "Password reset requested. Your reset code (valid " + expiryMinutes + " min): "
                + token + " . Reset here: " + resetLink + " . If this wasn't you, ignore this message.";
        return sendSms(user, user.getPhoneNumber(), "PASSWORD_RESET", msg);
    }

    /** FR-028: due-date reminder (3 days and 1 day before). */
    public boolean sendDueReminderSms(User user, String loanRef, int installmentNumber, LocalDate dueDate,
                                      BigDecimal totalDue, long daysRemaining) {
        if (!hasPhone(user)) return false;
        String msg = PREFIX + "Reminder: Installment #" + installmentNumber + " of " + loanRef + " (PHP " + money(totalDue)
                + ") is due in " + daysRemaining + " day(s) on " + dueDate + ". Pay on time to avoid late fees.";
        return sendSms(user, user.getPhoneNumber(), "DUE_REMINDER", msg);
    }

    /** FR-027: payment receipt. */
    public boolean sendPaymentReceiptSms(User user, String txRef, BigDecimal amountPaid,
                                         BigDecimal remainingLoanBalance, BigDecimal availableCredit) {
        if (!hasPhone(user)) return false;
        String msg = PREFIX + "Payment received: PHP " + money(amountPaid) + " (Ref " + txRef + "). Remaining loan balance: PHP "
                + money(remainingLoanBalance) + ". Available credit: PHP " + money(availableCredit) + ". Salamat!";
        return sendSms(user, user.getPhoneNumber(), "PAYMENT_RECEIPT", msg);
    }

    /** Loan disbursal notice (sequence diagram: disbursal statement). */
    public boolean sendLoanDisbursalSms(User user, String loanRef, BigDecimal principal, BigDecimal totalRepayment,
                                        int installments, String frequency) {
        if (!hasPhone(user)) return false;
        String msg = PREFIX + "Loan " + loanRef + " of PHP " + money(principal) + " has been disbursed. Total repayment PHP "
                + money(totalRepayment) + " over " + installments + " " + frequency.toLowerCase().replace('_', '-')
                + " installment(s). See your schedule in the app.";
        return sendSms(user, user.getPhoneNumber(), "LOAN_DISBURSAL", msg);
    }

    /** KYC approval or rejection (activity diagram). */
    public boolean sendKycDecisionSms(User user, boolean approved, BigDecimal creditLimit) {
        if (!hasPhone(user)) return false;
        String msg = approved
                ? PREFIX + "Your KYC is verified! Your revolving credit limit is PHP " + money(creditLimit)
                        + ". You can now request a cash loan in the app."
                : PREFIX + "Your KYC application needs attention. Please log in to see the reason and resubmit your documents.";
        return sendSms(user, user.getPhoneNumber(), "KYC_DECISION", msg);
    }

    /** FR-013: automatic credit limit upgrade. */
    public boolean sendCreditLimitUpgradeSms(User user, BigDecimal oldLimit, BigDecimal newLimit) {
        if (!hasPhone(user)) return false;
        String msg = PREFIX + "Congratulations! For paying 2 loans on time, your credit limit went up from PHP "
                + money(oldLimit) + " to PHP " + money(newLimit) + ".";
        return sendSms(user, user.getPhoneNumber(), "LIMIT_UPGRADE", msg);
    }

    /** FR-029 / FR-030: overdue alert. */
    public boolean sendOverdueSms(User borrower, Long loanId, int installmentNumber, String totalDueStr) {
        if (!hasPhone(borrower)) return false;
        String msg = PREFIX + "URGENT: Loan #" + loanId + " Installment #" + installmentNumber
                + " is OVERDUE. Total payable incl. penalty: PHP " + totalDueStr
                + ". New loans are on hold until this is settled. Pay in the app to restore your credit line.";
        return sendSms(borrower, borrower.getPhoneNumber(), "OVERDUE_ALERT", msg);
    }

    // ---------------------------------------------------------------------------------------------

    private boolean hasPhone(User user) {
        return user != null && user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank();
    }

    private String basicAuth() {
        return "Basic " + Base64.getEncoder().encodeToString(
                (accountSid.trim() + ":" + authToken.trim()).getBytes(StandardCharsets.UTF_8));
    }

    private void saveQuietly(NotificationLog log) {
        try {
            notificationLogRepository.save(log);
        } catch (Exception e) {
            logger.warn("Could not record SMS notification log: {}", e.getMessage());
        }
    }

    private static String money(BigDecimal amount) {
        return amount == null ? "0.00" : String.format("%,.2f", amount);
    }

    private static String truncate(String s) {
        return s.length() > 450 ? s.substring(0, 450) : s;
    }

    /** Converts PH mobile formats (09XXXXXXXXX, 639XXXXXXXXX, 9XXXXXXXXX, +639XXXXXXXXX) to E.164 (+639XXXXXXXXX). */
    static String normalizePhPhone(String phone) {
        String p = phone.trim().replaceAll("[\\s()-]", "");
        if (p.startsWith("+")) return p;
        if (p.startsWith("09") && p.length() == 11) return "+63" + p.substring(1);
        if (p.startsWith("639") && p.length() == 12) return "+" + p;
        if (p.startsWith("9") && p.length() == 10) return "+63" + p;
        return p;
    }
}
