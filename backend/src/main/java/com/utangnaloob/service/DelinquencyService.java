package com.utangnaloob.service;

import com.utangnaloob.util.AppTime;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.entity.AmortizationSchedule;
import com.utangnaloob.entity.CreditLine;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.AmortizationScheduleRepository;
import com.utangnaloob.repository.CreditLineRepository;
import com.utangnaloob.repository.LoanDisbursementRepository;
import com.utangnaloob.repository.SystemParameterRepository;
import com.utangnaloob.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class DelinquencyService {

    @Autowired
    private AmortizationScheduleRepository amortizationScheduleRepository;

    @Autowired
    private LoanDisbursementRepository loanDisbursementRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private SystemParameterRepository systemParameterRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private EmailNotificationService emailNotificationService;

    @Autowired
    private TwilioSmsService twilioSmsService;

    private int getGracePeriodDays() {
        return systemParameterRepository.findByParamKey("GRACE_PERIOD_DAYS")
                .map(p -> {
                    try {
                        return Integer.parseInt(p.getParamValue().trim());
                    } catch (Exception e) {
                        return 3;
                    }
                })
                .orElse(3);
    }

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
     * FR-023/024/025/029/030: Daily scheduled cron (00:01:00 UTC+8) that evaluates unpaid installments
     * past their due date + grace period, marks them OVERDUE, flags parent loan, borrower & credit line DELINQUENT,
     * applies late penalties (Appendix A floor + daily accrual), and dispatches urgent email & SMS alerts.
     */
    @Scheduled(cron = "0 1 0 * * *", zone = "Asia/Manila")
    @Transactional
    public Map<String, Object> evaluateOverdueAndPenalties() {
        int graceDays = getGracePeriodDays();
        BigDecimal dailyRate = getDecimalParam("DAILY_LATE_PENALTY_RATE", new BigDecimal("0.005"));
        BigDecimal fixedLateFee = getDecimalParam("FIXED_LATE_FEE", new BigDecimal("150.00"));
        BigDecimal latePenaltyRate = getDecimalParam("LATE_PENALTY_RATE", new BigDecimal("0.05"));
        LocalDate today = AppTime.today();

        List<AmortizationSchedule> candidates = amortizationScheduleRepository
                .findByStatusInAndDueDateBefore(Arrays.asList("UNPAID", "PENDING", "PARTIALLY_PAID", "OVERDUE"), today);

        int markedOverdueCount = 0;
        int penaltiesAppliedCount = 0;

        for (AmortizationSchedule inst : candidates) {
            long daysPastDue = ChronoUnit.DAYS.between(inst.getDueDate(), today);
            if (daysPastDue <= graceDays) {
                continue;
            }

            long penaltyDays = daysPastDue - graceDays;
            BigDecimal alreadyPaid = inst.getAmountPaid() != null ? inst.getAmountPaid() : BigDecimal.ZERO;
            BigDecimal unpaidPrincipal = inst.getPrincipalDue().subtract(alreadyPaid).max(BigDecimal.ZERO);

            BigDecimal appendixFloor = fixedLateFee
                    .max(unpaidPrincipal.multiply(latePenaltyRate))
                    .setScale(2, RoundingMode.HALF_EVEN);
            BigDecimal dailyAccrual = inst.getTotalDue()
                    .multiply(dailyRate)
                    .multiply(BigDecimal.valueOf(penaltyDays))
                    .setScale(2, RoundingMode.HALF_EVEN);
            BigDecimal computedPenalty = appendixFloor.max(dailyAccrual);

            BigDecimal existingPenalty = inst.getPenaltyFee();
            boolean statusChanged = !"OVERDUE".equals(inst.getStatus());

            LoanDisbursement loan = inst.getLoan();
            User borrower = loan.getUser();

            if (statusChanged) {
                inst.setStatus("OVERDUE");
                markedOverdueCount++;

                if (!"OVERDUE".equalsIgnoreCase(loan.getStatus()) && !"PAID".equalsIgnoreCase(loan.getStatus())) {
                    String priorLoanStatus = loan.getStatus();
                    loan.setStatus("OVERDUE");
                    loanDisbursementRepository.save(loan);
                    auditLogService.logChange(
                            "LOAN_STATUS_CHANGED",
                            "SYSTEM_SCHEDULER",
                            borrower.getEmail(),
                            "Loan #" + loan.getId() + " flagged OVERDUE due to past-due Installment #" + inst.getInstallmentNumber(),
                            priorLoanStatus,
                            "OVERDUE",
                            "LOAN_DISBURSEMENT",
                            "127.0.0.1"
                    );
                }

                // FR-025: Flag borrower profile and credit line as DELINQUENT
                if (!"DELINQUENT".equalsIgnoreCase(borrower.getAccountStatus())) {
                    borrower.setAccountStatus("DELINQUENT");
                    userRepository.save(borrower);
                }
                creditLineRepository.findByUserId(borrower.getId()).ifPresent(cl -> {
                    if (!"DELINQUENT".equalsIgnoreCase(cl.getStatus())) {
                        cl.setStatus("DELINQUENT");
                        cl.setUpdatedAt(LocalDateTime.now());
                        creditLineRepository.save(cl);
                    }
                });
            }

            if (computedPenalty.compareTo(existingPenalty) > 0) {
                BigDecimal delta = computedPenalty.subtract(existingPenalty);
                inst.setPenaltyFee(computedPenalty);

                loan.setOutstandingBalance(loan.getOutstandingBalance().add(delta));
                loanDisbursementRepository.save(loan);

                penaltiesAppliedCount++;
                auditLogService.logChange(
                        "PENALTY_APPLIED",
                        "SYSTEM_SCHEDULER",
                        borrower.getEmail(),
                        "Overdue penalty of PHP " + computedPenalty + " (+PHP " + delta + ") applied to Loan #" + loan.getId() + " Installment #" + inst.getInstallmentNumber() + " (" + daysPastDue + " days past due)",
                        "PHP " + existingPenalty,
                        "PHP " + computedPenalty,
                        "AMORTIZATION_SCHEDULE",
                        "127.0.0.1"
                );
            }

            if (statusChanged) {
                // FR-029: Urgent overdue email alert
                emailNotificationService.sendOverdueAlertEmail(
                        borrower.getEmail(),
                        borrower.getFirstName(),
                        loan.getId(),
                        inst.getInstallmentNumber(),
                        inst.getDueDate(),
                        inst.getTotalDue(),
                        inst.getPenaltyFee()
                );
                // FR-030 (Could Have): Optional SMS alert
                BigDecimal totalPayable = inst.getTotalDue().add(inst.getPenaltyFee());
                twilioSmsService.sendOverdueSms(borrower, loan.getId(), inst.getInstallmentNumber(), totalPayable.toPlainString());
            }

            amortizationScheduleRepository.save(inst);
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("evaluatedAt", AppTime.today().toString());
        summary.put("gracePeriodDays", graceDays);
        summary.put("dailyPenaltyRate", dailyRate);
        summary.put("fixedLateFee", fixedLateFee);
        summary.put("markedOverdue", markedOverdueCount);
        summary.put("penaltiesApplied", penaltiesAppliedCount);
        return summary;
    }

    /**
     * FR-028: Daily notification routine sending due-date reminders (email + SMS) 3 days and 1 day prior.
     * Returns the number of installments for which at least one reminder was delivered.
     */
    @Scheduled(cron = "0 0 8 * * *", zone = "Asia/Manila")
    @Transactional
    public int dispatchDueDateReminders() {
        LocalDate today = AppTime.today();
        List<LocalDate> targetDates = Arrays.asList(today.plusDays(1), today.plusDays(3));
        List<AmortizationSchedule> upcoming = amortizationScheduleRepository
                .findByStatusInAndDueDateIn(Arrays.asList("UNPAID", "PENDING"), targetDates);

        int sent = 0;
        for (AmortizationSchedule inst : upcoming) {
            User borrower = inst.getLoan().getUser();
            long daysRemaining = ChronoUnit.DAYS.between(today, inst.getDueDate());
            boolean ok = emailNotificationService.sendDueDateReminderEmail(
                    borrower.getEmail(),
                    borrower.getFirstName(),
                    inst.getLoan().getId(),
                    inst.getInstallmentNumber(),
                    inst.getDueDate(),
                    inst.getTotalDue(),
                    daysRemaining
            );
            String loanRef = inst.getLoan().getLoanReferenceNo() != null
                    ? inst.getLoan().getLoanReferenceNo() : "Loan #" + inst.getLoan().getId();
            boolean smsOk = twilioSmsService.sendDueReminderSms(borrower, loanRef, inst.getInstallmentNumber(),
                    inst.getDueDate(), inst.getTotalDue(), daysRemaining);
            if (ok || smsOk) {
                sent++;
            }
        }
        return sent;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getDelinquentAccounts() {
        List<AmortizationSchedule> overdueList = amortizationScheduleRepository.findByStatusOrderByDueDateAsc("OVERDUE");
        LocalDate today = AppTime.today();
        List<Map<String, Object>> result = new ArrayList<>();

        for (AmortizationSchedule inst : overdueList) {
            LoanDisbursement loan = inst.getLoan();
            User borrower = loan.getUser();
            long daysOverdue = Math.max(0, ChronoUnit.DAYS.between(inst.getDueDate(), today));
            BigDecimal penalty = inst.getPenaltyFee();
            BigDecimal totalWithPenalty = inst.getTotalDue().add(penalty);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("installmentId", inst.getId());
            item.put("loanId", loan.getId());
            item.put("loanReferenceNo", loan.getLoanReferenceNo());
            item.put("installmentNumber", inst.getInstallmentNumber());
            item.put("borrowerId", borrower.getId());
            item.put("borrowerName", borrower.getFirstName() + " " + borrower.getLastName());
            item.put("borrowerEmail", borrower.getEmail());
            item.put("dueDate", inst.getDueDate().toString());
            item.put("daysOverdue", daysOverdue);
            item.put("baseDue", inst.getTotalDue());
            item.put("penaltyFee", penalty);
            item.put("totalDueWithPenalty", totalWithPenalty);
            item.put("loanOutstandingBalance", loan.getOutstandingBalance());
            result.add(item);
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getBorrowerBillingAlerts(String borrowerEmail) {
        User user = userRepository.findByEmail(borrowerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + borrowerEmail));

        List<AmortizationSchedule> unpaid = amortizationScheduleRepository
                .findByLoanUserIdAndStatusInOrderByDueDateAsc(
                        user.getId(),
                        Arrays.asList("UNPAID", "PENDING", "PARTIALLY_PAID", "OVERDUE"));

        LocalDate today = AppTime.today();
        LocalDate reminderCutoff = today.plusDays(7);
        List<Map<String, Object>> alerts = new ArrayList<>();

        for (AmortizationSchedule inst : unpaid) {
            if (inst.getDueDate().isAfter(reminderCutoff)) {
                continue;
            }

            long daysDiff = ChronoUnit.DAYS.between(today, inst.getDueDate());
            String severity;
            String title;
            if ("OVERDUE".equals(inst.getStatus()) || daysDiff < 0) {
                severity = "CRITICAL";
                title = "Overdue Installment (" + Math.abs(daysDiff) + " day(s) past due)";
            } else if (daysDiff == 0) {
                severity = "WARNING";
                title = "Payment Due Today";
            } else {
                severity = "INFO";
                title = "Upcoming Due in " + daysDiff + " day(s)";
            }

            BigDecimal totalWithPenalty = inst.getTotalDue().add(inst.getPenaltyFee());
            Map<String, Object> alert = new LinkedHashMap<>();
            alert.put("installmentId", inst.getId());
            alert.put("loanId", inst.getLoan().getId());
            alert.put("installmentNumber", inst.getInstallmentNumber());
            alert.put("dueDate", inst.getDueDate().toString());
            alert.put("severity", severity);
            alert.put("title", title);
            alert.put("baseDue", inst.getTotalDue());
            alert.put("penaltyFee", inst.getPenaltyFee());
            alert.put("totalDueWithPenalty", totalWithPenalty);
            alert.put("status", inst.getStatus());
            alerts.add(alert);
        }
        return alerts;
    }
}
