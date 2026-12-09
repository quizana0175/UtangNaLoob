package com.utangnaloob.service;

import com.utangnaloob.util.AppTime;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.dto.SystemParameterDto;
import com.utangnaloob.entity.ERole;
import com.utangnaloob.entity.SystemParameter;
import com.utangnaloob.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class AdminService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private SystemParameterRepository systemParameterRepository;

    @Autowired
    private LoanDisbursementRepository loanDisbursementRepository;

    @Autowired
    private PaymentTransactionRepository paymentTransactionRepository;

    @Autowired
    private AmortizationScheduleRepository amortizationScheduleRepository;

    @Autowired
    private AuditLogService auditLogService;

    public Map<String, Object> getPortfolioMetrics() {
        Map<String, Object> metrics = new HashMap<>();

        long totalUsers = userRepository.count();
        long totalBorrowers = userRepository.findByRoleName(ERole.ROLE_BORROWER).size();
        long totalUnderwriters = userRepository.findByRoleName(ERole.ROLE_UNDERWRITER).size();
        long pendingKycCount = kycProfileRepository.countByKycStatusIn(Arrays.asList("PENDING_REVIEW", "PENDING"));
        long verifiedKycCount = kycProfileRepository.countByKycStatus("VERIFIED");

        BigDecimal totalApprovedCredit = creditLineRepository.sumTotalApprovedCredit();
        BigDecimal totalDrawnBalance = creditLineRepository.sumTotalDrawnBalance();
        long activeCreditLines = creditLineRepository.countByStatusIn(Arrays.asList("ACTIVE", "DELINQUENT"));
        long totalActiveBorrowers = verifiedKycCount;

        BigDecimal totalDisbursedFunds = loanDisbursementRepository.sumTotalDisbursedPrincipal();
        BigDecimal totalOutstandingBalance = loanDisbursementRepository.sumTotalOutstandingBalance();
        BigDecimal totalCollectedPayments = paymentTransactionRepository.sumTotalCollected();
        long activeLoansCount = loanDisbursementRepository.countByStatusIn(Arrays.asList("ACTIVE", "OVERDUE"));
        long overdueLoansCount = loanDisbursementRepository.countByStatusIn(List.of("OVERDUE"));
        long overdueInstallmentsCount = amortizationScheduleRepository.findByStatusOrderByDueDateAsc("OVERDUE").size();
        long totalInstallmentsCount = amortizationScheduleRepository.count();

        // FR-035: NPL Ratio (% of loans past due >30 days, or overdue installments ratio when >30d is 0)
        long loansPastDue30 = loanDisbursementRepository.findAll().stream()
                .filter(l -> !"PAID".equalsIgnoreCase(l.getStatus()) && l.getInstallments().stream()
                        .anyMatch(s -> !"PAID".equalsIgnoreCase(s.getStatus())
                                && s.getDueDate() != null
                                && s.getDueDate().isBefore(AppTime.today().minusDays(30))))
                .count();
        long totalLoansCount = loanDisbursementRepository.count();

        double nplRatio = 0.0;
        double npl30PlusRatio = 0.0;
        double recoveryRate = 100.0;
        if (totalInstallmentsCount > 0) {
            nplRatio = BigDecimal.valueOf(overdueInstallmentsCount * 100.0 / totalInstallmentsCount)
                    .setScale(1, RoundingMode.HALF_EVEN).doubleValue();
            recoveryRate = BigDecimal.valueOf(100.0 - nplRatio)
                    .setScale(1, RoundingMode.HALF_EVEN).doubleValue();
        }
        if (totalLoansCount > 0) {
            npl30PlusRatio = BigDecimal.valueOf(loansPastDue30 * 100.0 / totalLoansCount)
                    .setScale(1, RoundingMode.HALF_EVEN).doubleValue();
        }

        metrics.put("totalUsers", totalUsers);
        metrics.put("totalBorrowers", totalBorrowers);
        metrics.put("totalActiveBorrowers", totalActiveBorrowers);
        metrics.put("totalUnderwriters", totalUnderwriters);
        metrics.put("pendingKycCount", pendingKycCount);
        metrics.put("verifiedKycCount", verifiedKycCount);
        metrics.put("totalApprovedCredit", totalApprovedCredit);
        metrics.put("totalDrawnBalance", totalDrawnBalance);
        metrics.put("activeCreditLines", activeCreditLines);
        metrics.put("totalDisbursedFunds", totalDisbursedFunds);
        metrics.put("totalOutstandingBalance", totalOutstandingBalance);
        metrics.put("totalCollectedPayments", totalCollectedPayments);
        metrics.put("activeLoansCount", activeLoansCount);
        metrics.put("overdueLoansCount", overdueLoansCount);
        metrics.put("overdueInstallmentsCount", overdueInstallmentsCount);
        metrics.put("repaymentRecoveryRate", recoveryRate);
        metrics.put("nonPerformingLoanRatio", nplRatio);
        metrics.put("npl30PlusRatio", npl30PlusRatio);

        return metrics;
    }

    public List<SystemParameterDto> getAllSystemParameters() {
        return systemParameterRepository.findAll().stream()
                .map(p -> new SystemParameterDto(
                        p.getId(),
                        p.getParamKey(),
                        p.getParamValue(),
                        p.getDescription(),
                        p.getUpdatedBy(),
                        p.getUpdatedAt()))
                .collect(Collectors.toList());
    }

    @Transactional
    public SystemParameterDto updateParameter(String paramKey, String newValue, String adminEmail, String ipAddress) {
        SystemParameter param = systemParameterRepository.findByParamKey(paramKey)
                .orElseThrow(() -> new ResourceNotFoundException("System parameter not found: " + paramKey));

        validateParameterValue(paramKey, newValue.trim());
        String oldValue = param.getParamValue();
        param.setParamValue(newValue.trim());
        param.setUpdatedBy(adminEmail);
        param.setUpdatedAt(LocalDateTime.now());
        SystemParameter saved = systemParameterRepository.save(param);

        auditLogService.logChange(
                "SYSTEM_PARAMETER_UPDATED",
                adminEmail,
                paramKey,
                "Updated parameter '" + paramKey + "' from '" + oldValue + "' to '" + newValue.trim() + "'",
                oldValue,
                newValue.trim(),
                "SYSTEM_PARAMETER",
                ipAddress
        );

        return new SystemParameterDto(
                saved.getId(),
                saved.getParamKey(),
                saved.getParamValue(),
                saved.getDescription(),
                saved.getUpdatedBy(),
                saved.getUpdatedAt()
        );
    }

    /**
     * Business rules for system parameters: rates are fractions between 0 and 1 (0.02 = 2%), money amounts are
     * between 0 and 10,000,000, and GRACE_PERIOD_DAYS is a whole number of days from 0 to 60.
     */
    private void validateParameterValue(String key, String value) {
        if ("GRACE_PERIOD_DAYS".equals(key)) {
            try {
                int days = Integer.parseInt(value);
                if (days < 0 || days > 60) {
                    throw new IllegalArgumentException("GRACE_PERIOD_DAYS must be between 0 and 60.");
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("GRACE_PERIOD_DAYS must be a whole number of days.");
            }
            return;
        }
        boolean isRate = key.endsWith("_RATE") || key.endsWith("_PERCENT") || key.endsWith("_RATIO");
        boolean isAmount = key.endsWith("_FEE") || key.endsWith("_AMOUNT") || key.endsWith("_LIMIT");
        if (!isRate && !isAmount) {
            return;
        }
        BigDecimal number;
        try {
            number = new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a number.");
        }
        if (number.signum() < 0) {
            throw new IllegalArgumentException(key + " cannot be negative.");
        }
        if (isRate && number.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException(key + " is a fraction between 0 and 1 (for example 0.02 for 2%).");
        }
        if (isAmount && number.compareTo(new BigDecimal("10000000")) > 0) {
            throw new IllegalArgumentException(key + " cannot exceed 10,000,000.");
        }
    }
}
