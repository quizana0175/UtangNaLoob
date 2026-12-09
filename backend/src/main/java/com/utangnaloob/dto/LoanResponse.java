package com.utangnaloob.dto;

import com.utangnaloob.entity.LoanDisbursement;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** A loan as returned to its borrower: the loan terms and schedule, without the owning user record. */
public record LoanResponse(
        Long id,
        String loanReferenceNo,
        BigDecimal principalAmount,
        Integer installmentTermMonths,
        String repaymentFrequency,
        BigDecimal monthlyInterestRate,
        BigDecimal totalInterestAmount,
        BigDecimal processingFee,
        BigDecimal totalRepaymentAmount,
        BigDecimal outstandingBalance,
        String status,
        String loanPurpose,
        String disbursementChannel,
        String disbursementAccount,
        String disbursementReference,
        LocalDateTime disbursedAt,
        List<InstallmentResponse> installments) {

    public static LoanResponse from(LoanDisbursement l) {
        return new LoanResponse(l.getId(), l.getLoanReferenceNo(), l.getPrincipalAmount(), l.getInstallmentTermMonths(),
                l.getRepaymentFrequency(), l.getMonthlyInterestRate(), l.getTotalInterestAmount(), l.getProcessingFee(),
                l.getTotalRepaymentAmount(), l.getOutstandingBalance(), l.getStatus(), l.getLoanPurpose(),
                l.getDisbursementChannel(), l.getDisbursementAccount(), l.getDisbursementReference(), l.getDisbursedAt(),
                l.getInstallments().stream().map(InstallmentResponse::from).toList());
    }
}
