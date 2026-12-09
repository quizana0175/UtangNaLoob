package com.utangnaloob.dto;

import com.utangnaloob.entity.NotificationLog;

import java.time.LocalDateTime;

/**
 * A notification in the borrower's inbox. The message body (which can hold a password-reset link), provider
 * error text and retry counters stay on the server.
 */
public record NotificationResponse(
        Long id,
        String notificationType,
        String channel,
        String recipientAddress,
        String subject,
        String dispatchStatus,
        LocalDateTime createdAt,
        LocalDateTime sentAt) {

    public static NotificationResponse from(NotificationLog n) {
        return new NotificationResponse(n.getId(), n.getNotificationType(), n.getChannel(), n.getRecipientAddress(),
                n.getSubject(), n.getDispatchStatus(), n.getCreatedAt(), n.getSentAt());
    }
}
