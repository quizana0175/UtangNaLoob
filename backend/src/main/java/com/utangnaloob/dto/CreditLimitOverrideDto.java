package com.utangnaloob.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public class CreditLimitOverrideDto {

    @NotNull(message = "New credit limit is required")
    @DecimalMin(value = "1000.00", message = "Credit limit must be at least PHP 1,000.00")
    private BigDecimal newCreditLimit;

    @NotBlank(message = "Administrative justification is required when overriding credit limits")
    private String justification;

    public CreditLimitOverrideDto() {
    }

    public BigDecimal getNewCreditLimit() {
        return newCreditLimit;
    }

    public void setNewCreditLimit(BigDecimal newCreditLimit) {
        this.newCreditLimit = newCreditLimit;
    }

    public String getJustification() {
        return justification;
    }

    public void setJustification(String justification) {
        this.justification = justification;
    }
}
