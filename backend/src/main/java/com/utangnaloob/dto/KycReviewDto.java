package com.utangnaloob.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;

public class KycReviewDto {

    @NotBlank(message = "Decision status is required (VERIFIED or REJECTED)")
    @Pattern(regexp = "(?i)VERIFIED|APPROVED|REJECTED", message = "Decision must be VERIFIED or REJECTED")
    private String decision; // VERIFIED, REJECTED

    @PositiveOrZero(message = "Verified monthly income cannot be negative")
    @DecimalMax(value = "10000000", message = "Verified monthly income is too large")
    private Double verifiedMonthlyIncome;

    @PositiveOrZero(message = "Approved credit limit cannot be negative")
    @DecimalMax(value = "10000000", message = "Approved credit limit is too large")
    private BigDecimal approvedCreditLimit; // Custom or adjusted limit decided by Underwriter

    @Size(max = 500, message = "Notes must be at most 500 characters")
    private String notesOrRejectionReason;

    public KycReviewDto() {
    }

    public String getDecision() {
        return decision;
    }

    public void setDecision(String decision) {
        this.decision = decision;
    }

    public Double getVerifiedMonthlyIncome() {
        return verifiedMonthlyIncome;
    }

    public void setVerifiedMonthlyIncome(Double verifiedMonthlyIncome) {
        this.verifiedMonthlyIncome = verifiedMonthlyIncome;
    }

    public BigDecimal getApprovedCreditLimit() {
        return approvedCreditLimit;
    }

    public void setApprovedCreditLimit(BigDecimal approvedCreditLimit) {
        this.approvedCreditLimit = approvedCreditLimit;
    }

    public String getNotesOrRejectionReason() {
        return notesOrRejectionReason;
    }

    public void setNotesOrRejectionReason(String notesOrRejectionReason) {
        this.notesOrRejectionReason = notesOrRejectionReason;
    }
}
