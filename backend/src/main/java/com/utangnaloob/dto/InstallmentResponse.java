package com.utangnaloob.dto;

import com.utangnaloob.entity.AmortizationSchedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** One row of a loan's amortization schedule, as returned to the borrower. */
public record InstallmentResponse(
        Long id,
        Integer installmentNumber,
        LocalDate dueDate,
        BigDecimal principalDue,
        BigDecimal interestDue,
        BigDecimal feeDue,
        BigDecimal remainingPrincipalBalance,
        BigDecimal totalDue,
        BigDecimal amountPaid,
        BigDecimal penaltyFee,
        String status,
        LocalDateTime paidAt) {

    public static InstallmentResponse from(AmortizationSchedule s) {
        return new InstallmentResponse(s.getId(), s.getInstallmentNumber(), s.getDueDate(), s.getPrincipalDue(),
                s.getInterestDue(), s.getFeeDue(), s.getRemainingPrincipalBalance(), s.getTotalDue(),
                s.getAmountPaid(), s.getPenaltyFee(), s.getStatus(), s.getPaidAt());
    }
}
