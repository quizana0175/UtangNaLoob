package com.utangnaloob.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public class LoanSimulationResponse {

    private BigDecimal principalAmount;
    private Integer installmentTermMonths;
    private String repaymentFrequency;
    private Integer totalInstallments;
    private BigDecimal monthlyInterestRate;
    private BigDecimal totalInterestAmount;
    private BigDecimal processingFee;
    private BigDecimal totalRepaymentAmount;
    private List<SimulatedInstallment> schedule;

    public static class SimulatedInstallment {
        private int installmentNumber;
        private LocalDate dueDate;
        private BigDecimal principalDue;
        private BigDecimal interestDue;
        private BigDecimal feeDue;
        private BigDecimal totalDue;
        private BigDecimal remainingPrincipalBalance;

        public SimulatedInstallment() {
        }

        public SimulatedInstallment(int installmentNumber, LocalDate dueDate, BigDecimal principalDue,
                                    BigDecimal interestDue, BigDecimal feeDue, BigDecimal totalDue,
                                    BigDecimal remainingPrincipalBalance) {
            this.installmentNumber = installmentNumber;
            this.dueDate = dueDate;
            this.principalDue = principalDue;
            this.interestDue = interestDue;
            this.feeDue = feeDue;
            this.totalDue = totalDue;
            this.remainingPrincipalBalance = remainingPrincipalBalance;
        }

        public int getInstallmentNumber() { return installmentNumber; }
        public void setInstallmentNumber(int installmentNumber) { this.installmentNumber = installmentNumber; }
        public LocalDate getDueDate() { return dueDate; }
        public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }
        public BigDecimal getPrincipalDue() { return principalDue; }
        public void setPrincipalDue(BigDecimal principalDue) { this.principalDue = principalDue; }
        public BigDecimal getInterestDue() { return interestDue; }
        public void setInterestDue(BigDecimal interestDue) { this.interestDue = interestDue; }
        public BigDecimal getFeeDue() { return feeDue; }
        public void setFeeDue(BigDecimal feeDue) { this.feeDue = feeDue; }
        public BigDecimal getTotalDue() { return totalDue; }
        public void setTotalDue(BigDecimal totalDue) { this.totalDue = totalDue; }
        public BigDecimal getRemainingPrincipalBalance() { return remainingPrincipalBalance; }
        public void setRemainingPrincipalBalance(BigDecimal remainingPrincipalBalance) { this.remainingPrincipalBalance = remainingPrincipalBalance; }
    }

    public LoanSimulationResponse() {
    }

    public BigDecimal getPrincipalAmount() { return principalAmount; }
    public void setPrincipalAmount(BigDecimal principalAmount) { this.principalAmount = principalAmount; }
    public Integer getInstallmentTermMonths() { return installmentTermMonths; }
    public void setInstallmentTermMonths(Integer installmentTermMonths) { this.installmentTermMonths = installmentTermMonths; }
    public String getRepaymentFrequency() { return repaymentFrequency; }
    public void setRepaymentFrequency(String repaymentFrequency) { this.repaymentFrequency = repaymentFrequency; }
    public Integer getTotalInstallments() { return totalInstallments; }
    public void setTotalInstallments(Integer totalInstallments) { this.totalInstallments = totalInstallments; }
    public BigDecimal getMonthlyInterestRate() { return monthlyInterestRate; }
    public void setMonthlyInterestRate(BigDecimal monthlyInterestRate) { this.monthlyInterestRate = monthlyInterestRate; }
    public BigDecimal getTotalInterestAmount() { return totalInterestAmount; }
    public void setTotalInterestAmount(BigDecimal totalInterestAmount) { this.totalInterestAmount = totalInterestAmount; }
    public BigDecimal getProcessingFee() { return processingFee; }
    public void setProcessingFee(BigDecimal processingFee) { this.processingFee = processingFee; }
    public BigDecimal getTotalRepaymentAmount() { return totalRepaymentAmount; }
    public void setTotalRepaymentAmount(BigDecimal totalRepaymentAmount) { this.totalRepaymentAmount = totalRepaymentAmount; }
    public List<SimulatedInstallment> getSchedule() { return schedule; }
    public void setSchedule(List<SimulatedInstallment> schedule) { this.schedule = schedule; }
}
