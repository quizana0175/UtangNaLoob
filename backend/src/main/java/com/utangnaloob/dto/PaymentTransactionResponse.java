package com.utangnaloob.dto;

import com.utangnaloob.entity.PaymentTransaction;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A payment receipt line: amounts and allocation, with the loan referenced by id and reference number only. */
public record PaymentTransactionResponse(
        Long id,
        Long loanId,
        String loanReferenceNo,
        Long installmentId,
        Integer installmentNumber,
        BigDecimal amount,
        BigDecimal principalCredited,
        BigDecimal interestCredited,
        BigDecimal feeCredited,
        BigDecimal penaltyCredited,
        String paymentMethod,
        String transactionReference,
        String status,
        LocalDateTime paidAt) {

    public static PaymentTransactionResponse from(PaymentTransaction p) {
        return new PaymentTransactionResponse(p.getId(),
                p.getLoan() != null ? p.getLoan().getId() : null,
                p.getLoan() != null ? p.getLoan().getLoanReferenceNo() : null,
                p.getInstallmentId(),
                p.getLoan() == null || p.getInstallmentId() == null ? null : p.getLoan().getInstallments().stream()
                        .filter(i -> p.getInstallmentId().equals(i.getId()))
                        .map(i -> i.getInstallmentNumber()).findFirst().orElse(null),
                p.getAmount(), p.getPrincipalCredited(), p.getInterestCredited(),
                p.getFeeCredited(), p.getPenaltyCredited(), p.getPaymentMethod(), p.getTransactionReference(),
                p.getStatus(), p.getPaidAt());
    }
}
