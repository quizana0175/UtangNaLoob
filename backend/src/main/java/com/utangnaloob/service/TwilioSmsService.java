package com.utangnaloob.service;

import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.NotificationLogRepository;
import com.utangnaloob.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;

/**
 * FR-030 (Could Have): Optional SMS dispatch via Twilio REST API for critical overdue notices,
 * with persistent NotificationLog audit & graceful degradation.
 */
@Service
public class TwilioSmsService {

    private static final Logger logger = LoggerFactory.getLogger(TwilioSmsService.class);

    @Value("${twilio.account.sid:}")
    private String accountSid;

    @Value("${twilio.auth.token:}")
    private String authToken;

    @Value("${twilio.from.number:}")
    private String fromNumber;

    @Autowired
    private NotificationLogRepository notificationLogRepository;

    @Autowired
    private UserRepository userRepository;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public boolean isConfigured() {
        return accountSid != null && !accountSid.isBlank()
                && authToken != null && !authToken.isBlank()
                && fromNumber != null && !fromNumber.isBlank();
    }

    public boolean sendSms(User user, String toPhone, String notificationType, String messageText) {
        if (toPhone == null || toPhone.isBlank()) {
            return false;
        }
        String normalizedPhone = normalizePhPhone(toPhone.trim());

        NotificationLog log = new NotificationLog();
        log.setUser(user);
        log.setChannel("SMS");
        log.setNotificationType(notificationType);
        log.setRecipientAddress(normalizedPhone);
        log.setSubject("SMS Alert: " + notificationType);
        log.setMessageBody(messageText);

        if (!isConfigured()) {
            log.setDispatchStatus("SANDBOX_LOGGED");
            log.setSentAt(LocalDateTime.now());
            notificationLogRepository.save(log);
            logger.info("Twilio not configured; logged sandbox SMS [{}] to {}", notificationType, normalizedPhone);
            return false;
        }

        try {
            String form = "To=" + URLEncoder.encode(normalizedPhone, StandardCharsets.UTF_8)
                    + "&From=" + URLEncoder.encode(fromNumber.trim(), StandardCharsets.UTF_8)
                    + "&Body=" + URLEncoder.encode(messageText, StandardCharsets.UTF_8);

            String basicAuth = Base64.getEncoder().encodeToString((accountSid.trim() + ":" + authToken.trim()).getBytes(StandardCharsets.UTF_8));
            String url = "https://api.twilio.com/2010-04-01/Accounts/" + accountSid.trim() + "/Messages.json";

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Basic " + basicAuth)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                log.setDispatchStatus("SENT");
                log.setSentAt(LocalDateTime.now());
                notificationLogRepository.save(log);
                return true;
            }
            log.setDispatchStatus("QUEUED_RETRY");
            log.setErrorMessage("Twilio HTTP " + resp.statusCode());
            notificationLogRepository.save(log);
            return false;
        } catch (Exception e) {
            log.setDispatchStatus("QUEUED_RETRY");
            log.setErrorMessage(e.getMessage());
            notificationLogRepository.save(log);
            return false;
        }
    }

    public boolean sendOverdueSms(User borrower, Long loanId, int installmentNumber, String totalDueStr) {
        if (borrower == null || borrower.getPhoneNumber() == null || borrower.getPhoneNumber().isBlank()) {
            return false;
        }
        String msg = "[Utang na Loob] URGENT: Loan #" + loanId + " Installment #" + installmentNumber
                + " is OVERDUE. Total payable incl. penalty: PHP " + totalDueStr
                + ". Settle online via GCash/Maya to restore your credit line.";
        return sendSms(borrower, borrower.getPhoneNumber(), "OVERDUE_ALERT", msg);
    }

    private String normalizePhPhone(String phone) {
        if (phone.startsWith("09") && phone.length() == 11) {
            return "+63" + phone.substring(1);
        }
        if (phone.startsWith("639") && phone.length() == 12) {
            return "+" + phone;
        }
        return phone;
    }
}
