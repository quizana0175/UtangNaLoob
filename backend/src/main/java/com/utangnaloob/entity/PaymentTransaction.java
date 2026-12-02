package com.utangnaloob.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "payment_transactions")
public class PaymentTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "loan_id", nullable = false)
    private LoanDisbursement loan;

    @Column(name = "installment_id")
    private Long installmentId;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "principal_credited", precision = 12, scale = 2)
    private BigDecimal principalCredited = BigDecimal.ZERO;

    @Column(name = "interest_credited", precision = 12, scale = 2)
    private BigDecimal interestCredited = BigDecimal.ZERO;

    @Column(name = "fee_credited", precision = 12, scale = 2)
    private BigDecimal feeCredited = BigDecimal.ZERO;

    @Column(name = "penalty_credited", precision = 12, scale = 2)
    private BigDecimal penaltyCredited = BigDecimal.ZERO;

    @Column(name = "payment_method", length = 50, nullable = false)
    private String paymentMethod; // GCASH, MAYA, BANK_CARD, STRIPE, PAYMONGO

    @Column(name = "transaction_reference", length = 100, nullable = false, unique = true)
    private String transactionReference;

    @Column(length = 30, nullable = false)
    private String status = "SUCCESS";

    @Column(name = "paid_at", nullable = false)
    private LocalDateTime paidAt = LocalDateTime.now();

    public PaymentTransaction() {
    }

    public PaymentTransaction(User user, LoanDisbursement loan, Long installmentId, BigDecimal amount, String paymentMethod, String transactionReference) {
        this.user = user;
        this.loan = loan;
        this.installmentId = installmentId;
        this.amount = amount;
        this.paymentMethod = paymentMethod;
        this.transactionReference = transactionReference;
        this.status = "SUCCESS";
        this.paidAt = LocalDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public LoanDisbursement getLoan() {
        return loan;
    }

    public void setLoan(LoanDisbursement loan) {
        this.loan = loan;
    }

    public Long getInstallmentId() {
        return installmentId;
    }

    public void setInstallmentId(Long installmentId) {
        this.installmentId = installmentId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public BigDecimal getPrincipalCredited() {
        return principalCredited != null ? principalCredited : BigDecimal.ZERO;
    }

    public void setPrincipalCredited(BigDecimal principalCredited) {
        this.principalCredited = principalCredited;
    }

    public BigDecimal getInterestCredited() {
        return interestCredited != null ? interestCredited : BigDecimal.ZERO;
    }

    public void setInterestCredited(BigDecimal interestCredited) {
        this.interestCredited = interestCredited;
    }

    public BigDecimal getFeeCredited() {
        return feeCredited != null ? feeCredited : BigDecimal.ZERO;
    }

    public void setFeeCredited(BigDecimal feeCredited) {
        this.feeCredited = feeCredited;
    }

    public BigDecimal getPenaltyCredited() {
        return penaltyCredited != null ? penaltyCredited : BigDecimal.ZERO;
    }

    public void setPenaltyCredited(BigDecimal penaltyCredited) {
        this.penaltyCredited = penaltyCredited;
    }

    public String getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(String paymentMethod) {
        this.paymentMethod = paymentMethod;
    }

    public String getTransactionReference() {
        return transactionReference;
    }

    public void setTransactionReference(String transactionReference) {
        this.transactionReference = transactionReference;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getPaidAt() {
        return paidAt;
    }

    public void setPaidAt(LocalDateTime paidAt) {
        this.paidAt = paidAt;
    }
}
