package com.utangnaloob.dto;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public class LoanRequestDto {

    @NotNull(message = "Requested loan disbursement amount is required")
    @DecimalMin(value = "1000.00", message = "Minimum loan disbursement is PHP 1,000.00")
    private BigDecimal amount;

    @NotNull(message = "Installment duration is required")
    @Min(value = 1, message = "Installment duration must be at least 1 month")
    @Max(value = 6, message = "Installment duration can be at most 6 months")
    private Integer installmentTermMonths; // FR-014: 2 to 6 installments in total (checked in LendingService)

    @NotBlank(message = "Repayment frequency is required (BI_WEEKLY or MONTHLY)")
    @Pattern(regexp = "(?i)BI_WEEKLY|MONTHLY", message = "Repayment frequency must be BI_WEEKLY or MONTHLY")
    private String repaymentFrequency; // BI_WEEKLY, MONTHLY

    @Size(max = 255, message = "Loan purpose must be at most 255 characters")
    private String loanPurpose;

    @Pattern(regexp = "(?i)GCASH|MAYA|BANK_TRANSFER", message = "Disbursement channel must be GCASH, MAYA or BANK_TRANSFER")
    private String disbursementChannel; // GCASH, MAYA, BANK_TRANSFER

    @Size(max = 100, message = "Disbursement account must be at most 100 characters")
    private String disbursementAccount;

    public LoanRequestDto() {
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public Integer getInstallmentTermMonths() {
        return installmentTermMonths;
    }

    public void setInstallmentTermMonths(Integer installmentTermMonths) {
        this.installmentTermMonths = installmentTermMonths;
    }

    public String getRepaymentFrequency() {
        return repaymentFrequency;
    }

    public void setRepaymentFrequency(String repaymentFrequency) {
        this.repaymentFrequency = repaymentFrequency;
    }

    public String getLoanPurpose() {
        return loanPurpose;
    }

    public void setLoanPurpose(String loanPurpose) {
        this.loanPurpose = loanPurpose;
    }

    public String getDisbursementChannel() {
        return disbursementChannel;
    }

    public void setDisbursementChannel(String disbursementChannel) {
        this.disbursementChannel = disbursementChannel;
    }

    public String getDisbursementAccount() {
        return disbursementAccount;
    }

    public void setDisbursementAccount(String disbursementAccount) {
        this.disbursementAccount = disbursementAccount;
    }
}
