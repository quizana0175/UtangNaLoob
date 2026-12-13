package com.utangnaloob.service;

import com.utangnaloob.util.AppTime;
import com.utangnaloob.exception.ConflictException;
import com.utangnaloob.dto.PaymentTransactionResponse;
import com.utangnaloob.dto.LoanResponse;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.dto.LoanRequestDto;
import com.utangnaloob.dto.LoanSimulationResponse;
import com.utangnaloob.dto.PaymentReceiptResponse;
import com.utangnaloob.dto.PaymentRequestDto;
import com.utangnaloob.entity.*;
import com.utangnaloob.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.*;

@Service
public class LendingService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private LoanDisbursementRepository loanDisbursementRepository;

    @Autowired
    private AmortizationScheduleRepository amortizationScheduleRepository;

    @Autowired
    private PaymentTransactionRepository paymentTransactionRepository;

    @Autowired
    private SystemParameterRepository systemParameterRepository;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private EmailNotificationService emailNotificationService;

    @Autowired
    private TwilioSmsService twilioSmsService;

    private BigDecimal getDecimalParam(String key, BigDecimal fallback) {
        return systemParameterRepository.findByParamKey(key)
                .map(p -> {
                    try {
                        return new BigDecimal(p.getParamValue().trim());
                    } catch (Exception e) {
                        return fallback;
                    }
                })
                .orElse(fallback);
    }

    /**
     * FR-014 / FR-015 / NFR-P2 / SRS Section 2.4:
     * Deterministic amortization simulator using BigDecimal Banker's Rounding (RoundingMode.HALF_EVEN)
     * with exact centavo reconciliation on the final installment.
     */
    public LoanSimulationResponse simulateLoan(LoanRequestDto requestDto) {
        if (requestDto == null || requestDto.getAmount() == null) {
            throw new IllegalArgumentException("Requested loan amount is required.");
        }
        BigDecimal requestedAmount = requestDto.getAmount().setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal minLoanAmount = getDecimalParam("MIN_LOAN_AMOUNT", BigDecimal.valueOf(1000.00));
        if (requestedAmount.compareTo(minLoanAmount) < 0) {
            throw new IllegalArgumentException("Minimum cash loan disbursement is PHP " + minLoanAmount + ".");
        }

        BigDecimal monthlyRate = getDecimalParam("MONTHLY_INTEREST_RATE", new BigDecimal("0.02"));
        BigDecimal processingFeeRate = getDecimalParam("PROCESSING_FEE_RATE", new BigDecimal("0.015"));

        int termMonths = requestDto.getInstallmentTermMonths() != null ? requestDto.getInstallmentTermMonths() : 3;
        String frequency = "BI_WEEKLY".equalsIgnoreCase(requestDto.getRepaymentFrequency()) ? "BI_WEEKLY" : "MONTHLY";
        int totalInstallments = "BI_WEEKLY".equals(frequency) ? termMonths * 2 : termMonths;
        // FR-014: a loan is repaid in 2 to 6 installments (monthly: 2-6 months; bi-weekly: 1-3 months).
        if (termMonths < 1 || totalInstallments < MIN_INSTALLMENTS || totalInstallments > MAX_INSTALLMENTS) {
            throw new IllegalArgumentException("BI_WEEKLY".equals(frequency)
                    ? "Bi-weekly loans run 1 to 3 months (2 to 6 installments)."
                    : "Monthly loans run 2 to 6 months (2 to 6 installments).");
        }

        BigDecimal totalInterest = requestedAmount.multiply(monthlyRate)
                .multiply(BigDecimal.valueOf(termMonths))
                .setScale(2, RoundingMode.HALF_EVEN);

        BigDecimal processingFee = requestedAmount.multiply(processingFeeRate)
                .max(new BigDecimal("150.00"))
                .setScale(2, RoundingMode.HALF_EVEN);

        BigDecimal totalRepayment = requestedAmount.add(totalInterest).add(processingFee);

        BigDecimal basePrincipal = requestedAmount.divide(BigDecimal.valueOf(totalInstallments), 2, RoundingMode.HALF_EVEN);
        BigDecimal baseInterest = totalInterest.divide(BigDecimal.valueOf(totalInstallments), 2, RoundingMode.HALF_EVEN);
        BigDecimal baseFee = processingFee.divide(BigDecimal.valueOf(totalInstallments), 2, RoundingMode.HALF_EVEN);

        BigDecimal accumulatedPrincipal = BigDecimal.ZERO;
        BigDecimal accumulatedInterest = BigDecimal.ZERO;
        BigDecimal accumulatedFee = BigDecimal.ZERO;
        BigDecimal remainingPrincipal = requestedAmount;

        List<LoanSimulationResponse.SimulatedInstallment> rows = new ArrayList<>();
        LocalDate startDate = AppTime.today();

        for (int i = 1; i <= totalInstallments; i++) {
            boolean isLast = (i == totalInstallments);
            BigDecimal pDue = isLast ? requestedAmount.subtract(accumulatedPrincipal) : basePrincipal;
            BigDecimal iDue = isLast ? totalInterest.subtract(accumulatedInterest) : baseInterest;
            BigDecimal fDue = isLast ? processingFee.subtract(accumulatedFee) : baseFee;

            accumulatedPrincipal = accumulatedPrincipal.add(pDue);
            accumulatedInterest = accumulatedInterest.add(iDue);
            accumulatedFee = accumulatedFee.add(fDue);
            remainingPrincipal = remainingPrincipal.subtract(pDue).max(BigDecimal.ZERO);

            BigDecimal tDue = pDue.add(iDue).add(fDue);
            LocalDate dueDate = "BI_WEEKLY".equals(frequency)
                    ? startDate.plusDays(i * 15L)
                    : startDate.plusMonths(i);

            rows.add(new LoanSimulationResponse.SimulatedInstallment(
                    i, dueDate, pDue, iDue, fDue, tDue, remainingPrincipal
            ));
        }

        LoanSimulationResponse sim = new LoanSimulationResponse();
        sim.setPrincipalAmount(requestedAmount);
        sim.setInstallmentTermMonths(termMonths);
        sim.setRepaymentFrequency(frequency);
        sim.setTotalInstallments(totalInstallments);
        sim.setMonthlyInterestRate(monthlyRate);
        sim.setTotalInterestAmount(totalInterest);
        sim.setProcessingFee(processingFee);
        sim.setTotalRepaymentAmount(totalRepayment);
        sim.setSchedule(rows);
        return sim;
    }

    static final long DUPLICATE_LOAN_WINDOW_SECONDS = 60;
    static final int MIN_INSTALLMENTS = 2;
    static final int MAX_INSTALLMENTS = 6;

    @Transactional
    public LoanDisbursement requestLoan(String borrowerEmail, LoanRequestDto requestDto, String ipAddress) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Borrower not found: " + borrowerEmail));

        // 1. Verify KYC status
        KycProfile kyc = kycProfileRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("KYC Profile not found. Please submit your verification documents."));

        if (!"VERIFIED".equalsIgnoreCase(kyc.getKycStatus())) {
            throw new IllegalStateException("Your KYC status is " + kyc.getKycStatus() + ". You must be VERIFIED by an underwriter before cash loan disbursements can be processed.");
        }

        // 2. Verify Account & Credit Line status (FR-026: suspend drawdowns if DELINQUENT)
        if ("DELINQUENT".equalsIgnoreCase(user.getAccountStatus())) {
            throw new IllegalStateException("Your account is flagged as DELINQUENT. Please settle all overdue balances and penalties before requesting a new loan.");
        }

        CreditLine creditLine = creditLineRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Credit Line not found for user."));

        if (!"ACTIVE".equalsIgnoreCase(creditLine.getStatus())) {
            throw new IllegalStateException("Your credit line is currently " + creditLine.getStatus() + ". Disbursements are disabled until overdue balances are settled.");
        }

        LoanSimulationResponse sim = simulateLoan(requestDto);
        BigDecimal requestedAmount = sim.getPrincipalAmount();
        BigDecimal availableBalance = creditLine.getAvailableBalance();

        // 3. Duplicate submission guard: the same amount again within a minute, while the first loan is
        //    still unpaid, is a repeated click or resubmitted form, not a new loan.
        if (loanDisbursementRepository.existsByUserIdAndPrincipalAmountAndStatusAndDisbursedAtAfter(
                user.getId(), requestedAmount, "ACTIVE", LocalDateTime.now().minusSeconds(DUPLICATE_LOAN_WINDOW_SECONDS))) {
            throw new ConflictException("A loan for PHP " + requestedAmount + " was just disbursed to you. "
                    + "Check My Loans before submitting again.");
        }

        if (requestedAmount.compareTo(availableBalance) > 0) {
            throw new IllegalArgumentException("Requested amount (PHP " + requestedAmount + ") exceeds your available revolving credit balance (PHP " + availableBalance + ").");
        }

        // 4. Update Credit Line: deduct available balance, add drawn balance
        BigDecimal priorAvailable = creditLine.getAvailableBalance();
        creditLine.setAvailableBalance(priorAvailable.subtract(requestedAmount));
        creditLine.setDrawnBalance(creditLine.getDrawnBalance().add(requestedAmount));
        creditLine.setUpdatedAt(LocalDateTime.now());
        creditLineRepository.save(creditLine);

        // 5. Create Loan Disbursement with simulated disbursement reference (FR-017)
        String channel = (requestDto.getDisbursementChannel() != null && !requestDto.getDisbursementChannel().isBlank())
                ? requestDto.getDisbursementChannel().trim().toUpperCase()
                : "GCASH";
        String account = (requestDto.getDisbursementAccount() != null && !requestDto.getDisbursementAccount().isBlank())
                ? requestDto.getDisbursementAccount().trim()
                : (user.getPhoneNumber() != null ? user.getPhoneNumber() : user.getEmail());
        String disbRef = "DISB-" + Year.now().getValue() + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        LoanDisbursement loan = new LoanDisbursement();
        loan.setUser(user);
        loan.setPrincipalAmount(requestedAmount);
        loan.setInstallmentTermMonths(sim.getInstallmentTermMonths());
        loan.setRepaymentFrequency(sim.getRepaymentFrequency());
        loan.setMonthlyInterestRate(sim.getMonthlyInterestRate());
        loan.setTotalInterestAmount(sim.getTotalInterestAmount());
        loan.setProcessingFee(sim.getProcessingFee());
        loan.setTotalRepaymentAmount(sim.getTotalRepaymentAmount());
        loan.setOutstandingBalance(sim.getTotalRepaymentAmount());
        loan.setStatus("ACTIVE");
        loan.setLoanPurpose(requestDto.getLoanPurpose() != null && !requestDto.getLoanPurpose().isBlank()
                ? requestDto.getLoanPurpose().trim()
                : "Personal / Emergency Cash Advance");
        loan.setDisbursementChannel(channel);
        loan.setDisbursementAccount(account);
        loan.setDisbursementReference(disbRef);
        loan.setDisbursedAt(LocalDateTime.now());

        // 6. Generate Binding Amortization Schedule (FR-016: UNPAID state)
        for (LoanSimulationResponse.SimulatedInstallment row : sim.getSchedule()) {
            AmortizationSchedule schedule = new AmortizationSchedule();
            schedule.setInstallmentNumber(row.getInstallmentNumber());
            schedule.setDueDate(row.getDueDate());
            schedule.setPrincipalDue(row.getPrincipalDue());
            schedule.setInterestDue(row.getInterestDue());
            schedule.setFeeDue(row.getFeeDue());
            schedule.setRemainingPrincipalBalance(row.getRemainingPrincipalBalance());
            schedule.setTotalDue(row.getTotalDue());
            schedule.setAmountPaid(BigDecimal.ZERO);
            schedule.setStatus("UNPAID");
            loan.addInstallment(schedule);
        }

        LoanDisbursement savedLoan = loanDisbursementRepository.save(loan);
        savedLoan.setLoanReferenceNo(String.format("UNL-%d-%04d", Year.now().getValue(), savedLoan.getId()));
        savedLoan = loanDisbursementRepository.save(savedLoan);

        auditLogService.logChange(
                "LOAN_DISBURSED",
                borrowerEmail,
                borrowerEmail,
                "Disbursed loan " + savedLoan.getLoanReferenceNo() + " of PHP " + requestedAmount + " via " + channel + " (" + disbRef + ").",
                "Available: PHP " + priorAvailable,
                "Available: PHP " + creditLine.getAvailableBalance(),
                "LOAN_DISBURSEMENT",
                ipAddress
        );

        emailNotificationService.sendLoanDisbursalEmail(
                user.getEmail(),
                user.getFirstName(),
                savedLoan.getId(),
                requestedAmount,
                sim.getTotalRepaymentAmount(),
                sim.getRepaymentFrequency(),
                sim.getTotalInstallments()
        );
        twilioSmsService.sendLoanDisbursalSms(user, savedLoan.getLoanReferenceNo(), requestedAmount,
                sim.getTotalRepaymentAmount(), sim.getTotalInstallments(), sim.getRepaymentFrequency());

        return savedLoan;
    }

    public List<LoanDisbursement> getLoansByUser(String borrowerEmail) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));
        return loanDisbursementRepository.findByUserIdOrderByDisbursedAtDesc(user.getId());
    }

    @Transactional(readOnly = true)
    public Page<LoanResponse> getLoansPage(String borrowerEmail, Pageable pageable) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));
        return loanDisbursementRepository.findByUserId(user.getId(), pageable).map(LoanResponse::from);
    }

    public List<LoanDisbursement> getAllLoans() {
        return loanDisbursementRepository.findAll();
    }

    /**
     * Records a payment without going through the payment gateway. Not exposed over HTTP:
     * borrower repayments must go through a checkout session and the signed webhook (FR-018 to FR-022).
     * Kept for internal use and tests.
     */
    @Transactional
    public PaymentReceiptResponse processPayment(String borrowerEmail, PaymentRequestDto dto, String ipAddress) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));

        LoanDisbursement loan = loanDisbursementRepository.findById(dto.getLoanId())
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found with id: " + dto.getLoanId()));

        if (!loan.getUser().getId().equals(user.getId())) {
            throw new SecurityException("Unauthorized payment attempt for another user's loan.");
        }

        String txRef = "UNL-PAY-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        return reconcilePayment(user, loan, dto.getInstallmentId(), dto.getAmount(), dto.getPaymentMethod(), txRef, ipAddress);
    }

    /**
     * FR-019/020/022: Idempotent webhook payment reconciliation using externalTransactionId.
     */
    @Transactional
    public PaymentReceiptResponse processWebhookPayment(
            String externalTransactionId,
            Long loanId,
            Long installmentId,
            BigDecimal amount,
            String paymentMethod,
            String ipAddress) {

        if (externalTransactionId == null || externalTransactionId.isBlank()) {
            throw new IllegalArgumentException("externalTransactionId is required.");
        }

        // Idempotency check (FR-022 / NFR-R2)
        if (paymentTransactionRepository.existsByTransactionReference(externalTransactionId)) {
            LoanDisbursement loan = loanDisbursementRepository.findById(loanId)
                    .orElseThrow(() -> new ResourceNotFoundException("Loan not found with id: " + loanId));
            CreditLine creditLine = creditLineRepository.findByUserId(loan.getUser().getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Credit Line not found for user."));
            return new PaymentReceiptResponse(
                    externalTransactionId,
                    amount,
                    paymentMethod != null ? paymentMethod : "GATEWAY_WEBHOOK",
                    LocalDateTime.now(),
                    creditLine.getAvailableBalance(),
                    creditLine.getDrawnBalance(),
                    loan.getOutstandingBalance(),
                    "Duplicate webhook event ignored idempotently.",
                    true
            );
        }

        LoanDisbursement loan = loanDisbursementRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found with id: " + loanId));
        return reconcilePayment(
                loan.getUser(),
                loan,
                installmentId,
                amount,
                paymentMethod != null ? paymentMethod : "PAYMONGO_WEBHOOK",
                externalTransactionId,
                ipAddress
        );
    }

    private PaymentReceiptResponse reconcilePayment(
            User user,
            LoanDisbursement loan,
            Long installmentId,
            BigDecimal paymentAmount,
            String paymentMethod,
            String txRef,
            String ipAddress) {

        if (paymentAmount == null || paymentAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Payment amount must be greater than zero.");
        }
        paymentAmount = paymentAmount.setScale(2, RoundingMode.HALF_EVEN);

        CreditLine creditLine = creditLineRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Credit Line not found for user."));

        BigDecimal principalCredited = BigDecimal.ZERO;
        BigDecimal interestCredited = BigDecimal.ZERO;
        BigDecimal feeCredited = BigDecimal.ZERO;
        BigDecimal penaltyCredited = BigDecimal.ZERO;
        Integer installmentNumber = null;

        if (installmentId != null) {
            AmortizationSchedule installment = amortizationScheduleRepository.findById(installmentId)
                    .orElse(null);
            if (installment != null && installment.getLoan().getId().equals(loan.getId())) {
                installmentNumber = installment.getInstallmentNumber();
                BigDecimal alreadyPaid = installment.getAmountPaid() != null ? installment.getAmountPaid() : BigDecimal.ZERO;
                BigDecimal penalty = installment.getPenaltyFee();
                BigDecimal fullRequired = installment.getTotalDue().add(penalty);
                BigDecimal updatedPaid = alreadyPaid.add(paymentAmount);

                // Allocate payment portion: penalty -> fee -> interest -> principal (FR-021 exact principal tracking)
                BigDecimal remainingToAllocate = paymentAmount;
                BigDecimal unpaidPenalty = penalty.subtract(alreadyPaid).max(BigDecimal.ZERO);
                penaltyCredited = remainingToAllocate.min(unpaidPenalty);
                remainingToAllocate = remainingToAllocate.subtract(penaltyCredited);

                BigDecimal feeDue = installment.getFeeDue();
                BigDecimal paidPastPenalty = alreadyPaid.subtract(penalty).max(BigDecimal.ZERO);
                BigDecimal unpaidFee = feeDue.subtract(paidPastPenalty).max(BigDecimal.ZERO);
                feeCredited = remainingToAllocate.min(unpaidFee);
                remainingToAllocate = remainingToAllocate.subtract(feeCredited);

                BigDecimal paidPastFee = paidPastPenalty.subtract(feeDue).max(BigDecimal.ZERO);
                BigDecimal unpaidInterest = installment.getInterestDue().subtract(paidPastFee).max(BigDecimal.ZERO);
                interestCredited = remainingToAllocate.min(unpaidInterest);
                remainingToAllocate = remainingToAllocate.subtract(interestCredited);

                BigDecimal paidPastInterest = paidPastFee.subtract(installment.getInterestDue()).max(BigDecimal.ZERO);
                BigDecimal unpaidPrincipal = installment.getPrincipalDue().subtract(paidPastInterest).max(BigDecimal.ZERO);
                principalCredited = remainingToAllocate.min(unpaidPrincipal);

                installment.setAmountPaid(updatedPaid);
                if (updatedPaid.compareTo(fullRequired) >= 0) {
                    installment.setStatus("PAID");
                    installment.setPaidAt(LocalDateTime.now());
                } else {
                    installment.setStatus("PARTIALLY_PAID");
                }
                amortizationScheduleRepository.save(installment);
            }
        } else {
            // Ad-hoc loan payment: credit up to remaining drawn balance capped by payment
            principalCredited = paymentAmount.min(creditLine.getDrawnBalance());
        }

        // Deduct from outstanding loan balance
        String priorLoanStatus = loan.getStatus();
        BigDecimal newOutstanding = loan.getOutstandingBalance().subtract(paymentAmount);
        if (newOutstanding.compareTo(BigDecimal.ZERO) <= 0) {
            loan.setOutstandingBalance(BigDecimal.ZERO);
            loan.setStatus("PAID");
        } else {
            loan.setOutstandingBalance(newOutstanding);
            boolean hasOverdue = loan.getInstallments().stream()
                    .anyMatch(s -> "OVERDUE".equalsIgnoreCase(s.getStatus()));
            if (!hasOverdue && "OVERDUE".equalsIgnoreCase(loan.getStatus())) {
                loan.setStatus("ACTIVE");
            }
        }
        loanDisbursementRepository.save(loan);

        // FR-021: REVOLVING CREDIT REPLENISHMENT strictly by principal portion paid
        BigDecimal principalReplenished = principalCredited.min(creditLine.getDrawnBalance()).max(BigDecimal.ZERO);
        BigDecimal priorAvailable = creditLine.getAvailableBalance();
        creditLine.setAvailableBalance(priorAvailable.add(principalReplenished).min(creditLine.getApprovedCreditLimit()));
        creditLine.setDrawnBalance(creditLine.getDrawnBalance().subtract(principalReplenished).max(BigDecimal.ZERO));
        creditLine.setUpdatedAt(LocalDateTime.now());
        creditLineRepository.save(creditLine);

        // Record Payment Transaction (Double-entry split)
        PaymentTransaction tx = new PaymentTransaction(
                user,
                loan,
                installmentId,
                paymentAmount,
                paymentMethod,
                txRef
        );
        tx.setPrincipalCredited(principalReplenished);
        tx.setInterestCredited(interestCredited);
        tx.setFeeCredited(feeCredited);
        tx.setPenaltyCredited(penaltyCredited);
        paymentTransactionRepository.save(tx);

        String borrowerEmail = user.getEmail();
        auditLogService.logChange(
                "PAYMENT_RECONCILED",
                borrowerEmail,
                borrowerEmail,
                "Repayment of PHP " + paymentAmount + " via " + paymentMethod + " (Principal credited: PHP " + principalReplenished + ").",
                "Available: PHP " + priorAvailable,
                "Available: PHP " + creditLine.getAvailableBalance(),
                "PAYMENT_TRANSACTION",
                ipAddress
        );

        if (!priorLoanStatus.equalsIgnoreCase(loan.getStatus())) {
            auditLogService.logChange(
                    "LOAN_STATUS_CHANGED",
                    "SYSTEM_ENGINE",
                    borrowerEmail,
                    "Loan #" + loan.getId() + " status updated upon payment.",
                    priorLoanStatus,
                    loan.getStatus(),
                    "LOAN_DISBURSEMENT",
                    ipAddress
            );
        }

        // FR-026: Restore ACTIVE status if borrower has no remaining OVERDUE installments
        if (("DELINQUENT".equalsIgnoreCase(user.getAccountStatus()) || "DELINQUENT".equalsIgnoreCase(creditLine.getStatus()))
                && !amortizationScheduleRepository.existsByLoanUserIdAndStatus(user.getId(), "OVERDUE")) {
            user.setAccountStatus("ACTIVE");
            userRepository.save(user);
            creditLine.setStatus("ACTIVE");
            creditLine.setUpdatedAt(LocalDateTime.now());
            creditLineRepository.save(creditLine);
            auditLogService.logChange(
                    "DELINQUENCY_CLEARED",
                    borrowerEmail,
                    borrowerEmail,
                    "All overdue installments settled. Borrower profile and credit line restored to ACTIVE.",
                    "DELINQUENT",
                    "ACTIVE",
                    "CREDIT_LINE",
                    ipAddress
            );
        }

        // FR-013: Dynamic Credit Limit Adjustment Engine (upgrade after 2 consecutive on-time PAID loans)
        if ("PAID".equalsIgnoreCase(loan.getStatus())) {
            evaluateDynamicCreditLimitUpgrade(user, creditLine, ipAddress);
        }

        // FR-027: Automated email + SMS receipt (NFR-R3: non-fatal if delivery fails)
        emailNotificationService.sendPaymentReceiptEmail(new EmailNotificationService.PaymentReceipt(
                user.getEmail(),
                user.getFirstName(),
                txRef,
                loan.getLoanReferenceNo() != null ? loan.getLoanReferenceNo() : "Loan #" + loan.getId(),
                installmentNumber,
                tx.getPaidAt() != null ? tx.getPaidAt() : LocalDateTime.now(),
                paymentAmount,
                paymentMethod,
                principalReplenished,
                interestCredited,
                feeCredited,
                penaltyCredited,
                loan.getOutstandingBalance(),
                creditLine.getAvailableBalance()
        ));
        twilioSmsService.sendPaymentReceiptSms(user, txRef, paymentAmount,
                loan.getOutstandingBalance(), creditLine.getAvailableBalance());

        return new PaymentReceiptResponse(
                txRef,
                paymentAmount,
                paymentMethod,
                LocalDateTime.now(),
                creditLine.getAvailableBalance(),
                creditLine.getDrawnBalance(),
                loan.getOutstandingBalance(),
                "Payment successfully reconciled! Principal portion of PHP " + principalReplenished + " has been restored to your revolving credit limit.",
                true
        );
    }

    private void evaluateDynamicCreditLimitUpgrade(User user, CreditLine creditLine, String ipAddress) {
        List<LoanDisbursement> userLoans = loanDisbursementRepository.findByUserIdOrderByDisbursedAtDesc(user.getId());
        List<LoanDisbursement> paidLoans = userLoans.stream()
                .filter(l -> "PAID".equalsIgnoreCase(l.getStatus()) || "FULLY_SETTLED".equalsIgnoreCase(l.getStatus()))
                .toList();

        if (paidLoans.size() < 2 || paidLoans.size() % 2 != 0) {
            return;
        }

        boolean lastTwoOnTime = paidLoans.subList(0, 2).stream().allMatch(l ->
                l.getInstallments().stream().noneMatch(s ->
                        "OVERDUE".equalsIgnoreCase(s.getStatus())
                                || (s.getPenaltyFee() != null && s.getPenaltyFee().compareTo(BigDecimal.ZERO) > 0)
                )
        );
        if (!lastTwoOnTime) {
            return;
        }

        BigDecimal upgradePct = getDecimalParam("CREDIT_LIMIT_UPGRADE_PERCENT", new BigDecimal("0.10"));
        BigDecimal oldLimit = creditLine.getApprovedCreditLimit();
        BigDecimal increase = oldLimit.multiply(upgradePct);
        BigDecimal roundedIncrease = BigDecimal.valueOf(Math.max(500.0, Math.round(increase.doubleValue() / 500.0) * 500.0))
                .setScale(2, RoundingMode.HALF_EVEN);
        BigDecimal newLimit = oldLimit.add(roundedIncrease);

        creditLine.setApprovedCreditLimit(newLimit);
        creditLine.setAvailableBalance(creditLine.getAvailableBalance().add(roundedIncrease));
        creditLine.setUpdatedAt(LocalDateTime.now());
        creditLineRepository.save(creditLine);

        auditLogService.logChange(
                "CREDIT_LIMIT_AUTO_UPGRADED",
                "SYSTEM_ENGINE",
                user.getEmail(),
                "Auto-upgraded credit limit after 2 consecutive on-time paid loans.",
                "PHP " + oldLimit,
                "PHP " + newLimit,
                "CREDIT_LINE",
                ipAddress
        );

        emailNotificationService.sendCreditLimitUpgradeEmail(user.getEmail(), user.getFirstName(), oldLimit, newLimit);
        twilioSmsService.sendCreditLimitUpgradeSms(user, oldLimit, newLimit);
    }

    public List<PaymentTransaction> getPaymentHistory(String borrowerEmail) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));
        return paymentTransactionRepository.findByUserIdOrderByPaidAtDesc(user.getId());
    }

    @Transactional(readOnly = true)
    public Page<PaymentTransactionResponse> getPaymentHistoryPage(String borrowerEmail, Pageable pageable) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));
        return paymentTransactionRepository.findByUserId(user.getId(), pageable).map(PaymentTransactionResponse::from);
    }

    public Map<String, Object> getLoanConfig() {
        BigDecimal monthlyRate = getDecimalParam("MONTHLY_INTEREST_RATE", new BigDecimal("0.02"));
        BigDecimal processingFeeRate = getDecimalParam("PROCESSING_FEE_RATE", new BigDecimal("0.015"));
        BigDecimal minLoanAmount = getDecimalParam("MIN_LOAN_AMOUNT", new BigDecimal("1000.00"));
        int gracePeriodDays = systemParameterRepository.findByParamKey("GRACE_PERIOD_DAYS")
                .map(p -> {
                    try { return Integer.parseInt(p.getParamValue().trim()); }
                    catch (Exception e) { return 3; }
                }).orElse(3);
        BigDecimal dailyPenaltyRate = getDecimalParam("DAILY_LATE_PENALTY_RATE", new BigDecimal("0.005"));
        BigDecimal fixedLateFee = getDecimalParam("FIXED_LATE_FEE", new BigDecimal("150.00"));
        BigDecimal latePenaltyRate = getDecimalParam("LATE_PENALTY_RATE", new BigDecimal("0.05"));

        Map<String, Object> cfg = new HashMap<>();
        cfg.put("monthlyInterestRate", monthlyRate);
        cfg.put("processingFeeRate", processingFeeRate);
        cfg.put("minLoanAmount", minLoanAmount);
        cfg.put("gracePeriodDays", gracePeriodDays);
        cfg.put("dailyLatePenaltyRate", dailyPenaltyRate);
        cfg.put("fixedLateFee", fixedLateFee);
        cfg.put("latePenaltyRate", latePenaltyRate);
        return cfg;
    }
}
