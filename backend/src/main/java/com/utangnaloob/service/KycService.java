package com.utangnaloob.service;

import com.utangnaloob.exception.ConflictException;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.dto.CreditLimitOverrideDto;
import com.utangnaloob.dto.KycReviewDto;
import com.utangnaloob.dto.KycSubmissionDto;
import com.utangnaloob.dto.MessageResponse;
import com.utangnaloob.dto.UserProfileResponse;
import com.utangnaloob.entity.CreditLine;
import com.utangnaloob.entity.KycProfile;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.CreditLineRepository;
import com.utangnaloob.repository.KycProfileRepository;
import com.utangnaloob.repository.SystemParameterRepository;
import com.utangnaloob.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class KycService {

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private SystemParameterRepository systemParameterRepository;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private EmailNotificationService emailNotificationService;

    @Autowired
    private TwilioSmsService twilioSmsService;

    /**
     * SRS Appendix A: L_initial = min(L_max_tier, I_verified * DTI_max * mu_tier)
     * rounded to the nearest PHP 500.00. L_max_tier is MAX_INITIAL_CREDIT_LIMIT (Tier 1: PHP 10,000).
     */
    public double computeAlgorithmicLimit(double monthlyIncome, String employmentStatus) {
        double maxInitialLimit = systemParameterRepository.findByParamKey("MAX_INITIAL_CREDIT_LIMIT")
                .map(p -> {
                    try { return Double.parseDouble(p.getParamValue().trim()); }
                    catch (Exception e) { return 10000.0; }
                })
                .orElse(10000.0);

        double dtiMax = systemParameterRepository.findByParamKey("MAX_DTI_RATIO")
                .map(p -> {
                    try { return Double.parseDouble(p.getParamValue().trim()); }
                    catch (Exception e) { return 0.30; }
                })
                .orElse(0.30);

        double muTier = 1.0;
        if (employmentStatus != null) {
            String emp = employmentStatus.toUpperCase();
            if (emp.contains("GOV") || emp.contains("MULTINATIONAL")) {
                muTier = 1.2;
            } else if (emp.contains("SELF") || emp.contains("FREELANCE")) {
                muTier = 0.8;
            }
        }

        double raw = monthlyIncome * dtiMax * muTier;
        double recommended = Math.min(Math.round(raw / 500.0) * 500.0, maxInitialLimit);
        return Math.max(recommended, 0.0);
    }

    @Transactional
    public MessageResponse submitKyc(String email, KycSubmissionDto dto, String ipAddress) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + email));

        if (dto.getPhoneNumber() != null && !dto.getPhoneNumber().isBlank()) {
            user.setPhoneNumber(dto.getPhoneNumber().trim());
        }
        if (dto.getDateOfBirth() != null && !dto.getDateOfBirth().isBlank()) {
            user.setDateOfBirth(dto.getDateOfBirth().trim());
        }
        if (dto.getAddress() != null && !dto.getAddress().isBlank()) {
            user.setAddress(dto.getAddress().trim());
        }
        if (dto.getEmploymentStatus() != null && !dto.getEmploymentStatus().isBlank()) {
            user.setEmploymentStatus(dto.getEmploymentStatus().trim());
        }
        if (dto.getMonthlyIncome() != null) {
            user.setMonthlyIncome(dto.getMonthlyIncome());
        }
        userRepository.save(user);

        KycProfile profile = kycProfileRepository.findByUserId(user.getId())
                .orElseGet(() -> new KycProfile(user));

        String priorStatus = profile.getKycStatus();
        profile.setIdType(dto.getIdType());
        profile.setIdNumber(dto.getIdNumber().trim());
        profile.setIdDocumentUrl(dto.getIdDocumentUrl().trim());
        if (dto.getIdDocumentPublicId() != null) {
            profile.setIdDocumentPublicId(dto.getIdDocumentPublicId().trim());
        }
        profile.setProofOfIncomeType(dto.getProofOfIncomeType());
        profile.setProofOfIncomeUrl(dto.getProofOfIncomeUrl().trim());
        if (dto.getProofOfIncomePublicId() != null) {
            profile.setProofOfIncomePublicId(dto.getProofOfIncomePublicId().trim());
        }
        profile.setKycStatus("PENDING_REVIEW");
        profile.setSubmittedAt(LocalDateTime.now());
        profile.setNotesOrRejectionReason(null);

        double income = dto.getMonthlyIncome() != null ? dto.getMonthlyIncome() : 0.0;
        double recommended = computeAlgorithmicLimit(income, user.getEmploymentStatus());
        profile.setRecommendedCreditLimit(recommended);

        kycProfileRepository.save(profile);

        auditLogService.logChange(
                "KYC_SUBMITTED",
                email,
                email,
                "Submitted KYC documents (" + dto.getIdType() + ", " + dto.getProofOfIncomeType() + ") with declared income: PHP " + income + ", algorithmic limit: PHP " + recommended,
                priorStatus,
                "PENDING_REVIEW",
                "KYC_PROFILE",
                ipAddress
        );

        return new MessageResponse("KYC documents submitted successfully! Your application is now in the underwriter review queue.", true);
    }

    /**
     * FR-031: Returns pending KYC queue sorted chronologically (oldest submission first).
     */
    public List<UserProfileResponse> getPendingKycQueue() {
        List<KycProfile> pending = kycProfileRepository
                .findByKycStatusInOrderBySubmittedAtAsc(Arrays.asList("PENDING_REVIEW", "PENDING"));
        return pending.stream().map(this::mapKycToProfileResponse).collect(Collectors.toList());
    }

    public List<UserProfileResponse> getVerifiedBorrowers() {
        List<KycProfile> verified = kycProfileRepository
                .findByKycStatusInOrderBySubmittedAtAsc(List.of("VERIFIED"));
        return verified.stream().map(this::mapKycToProfileResponse).collect(Collectors.toList());
    }

    private UserProfileResponse mapKycToProfileResponse(KycProfile k) {
        User u = k.getUser();
        UserProfileResponse resp = new UserProfileResponse();
        resp.setId(u.getId());
        resp.setFirstName(u.getFirstName());
        resp.setLastName(u.getLastName());
        resp.setEmail(u.getEmail());
        resp.setPhoneNumber(u.getPhoneNumber());
        resp.setDateOfBirth(u.getDateOfBirth());
        resp.setAddress(u.getAddress());
        resp.setEmploymentStatus(u.getEmploymentStatus());
        resp.setMonthlyIncome(u.getMonthlyIncome());
        resp.setAccountStatus(u.getAccountStatus());
        resp.setCreatedAt(k.getSubmittedAt());
        resp.setSubmittedAt(k.getSubmittedAt());

        resp.setKycStatus(k.getKycStatus());
        resp.setIdType(k.getIdType());
        resp.setIdNumber(k.getIdNumber());
        resp.setIdDocumentUrl(k.getIdDocumentUrl());
        resp.setIdDocumentPublicId(k.getIdDocumentPublicId());
        resp.setProofOfIncomeType(k.getProofOfIncomeType());
        resp.setProofOfIncomeUrl(k.getProofOfIncomeUrl());
        resp.setProofOfIncomePublicId(k.getProofOfIncomePublicId());
        resp.setVerifiedMonthlyIncome(k.getVerifiedMonthlyIncome());
        double rec = k.getRecommendedCreditLimit() != null
                ? k.getRecommendedCreditLimit()
                : computeAlgorithmicLimit(u.getMonthlyIncome() != null ? u.getMonthlyIncome() : 0.0, u.getEmploymentStatus());
        resp.setRecommendedCreditLimit(rec);
        resp.setNotesOrRejectionReason(k.getNotesOrRejectionReason());

        creditLineRepository.findByUserId(u.getId()).ifPresent(cl -> {
            resp.setApprovedCreditLimit(cl.getApprovedCreditLimit());
            resp.setAvailableBalance(cl.getAvailableBalance());
            resp.setDrawnBalance(cl.getDrawnBalance());
            resp.setCreditLineStatus(cl.getStatus());
        });

        return resp;
    }

    @Transactional
    public MessageResponse reviewKyc(Long userId, KycReviewDto dto, String underwriterEmail, String ipAddress) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        KycProfile profile = kycProfileRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("KYC profile not found for user: " + userId));

        String decision = dto.getDecision().toUpperCase();
        String priorStatus = profile.getKycStatus();

        if (!"PENDING_REVIEW".equals(priorStatus)) {
            // A decided submission cannot be decided again; limits are changed with the credit-limit override.
            throw new ConflictException("This KYC submission is " + priorStatus
                    + " and cannot be reviewed. Only submissions pending review can be approved or rejected.");
        }

        if ("VERIFIED".equals(decision) || "APPROVED".equals(decision)) {
            profile.setKycStatus("VERIFIED");
            profile.setReviewedBy(underwriterEmail);
            profile.setReviewedAt(LocalDateTime.now());
            if (dto.getVerifiedMonthlyIncome() != null) {
                profile.setVerifiedMonthlyIncome(dto.getVerifiedMonthlyIncome());
            } else if (profile.getVerifiedMonthlyIncome() == null) {
                profile.setVerifiedMonthlyIncome(user.getMonthlyIncome());
            }

            double incomeForAlgo = profile.getVerifiedMonthlyIncome() != null ? profile.getVerifiedMonthlyIncome()
                    : (user.getMonthlyIncome() != null ? user.getMonthlyIncome() : 0.0);
            BigDecimal algorithmicLimit = BigDecimal.valueOf(computeAlgorithmicLimit(incomeForAlgo, user.getEmploymentStatus()))
                    .setScale(2, RoundingMode.HALF_EVEN);
            profile.setRecommendedCreditLimit(algorithmicLimit.doubleValue());

            BigDecimal limitToAssign = dto.getApprovedCreditLimit();
            if (limitToAssign == null || limitToAssign.compareTo(BigDecimal.ZERO) <= 0) {
                limitToAssign = algorithmicLimit;
            } else {
                limitToAssign = limitToAssign.setScale(2, RoundingMode.HALF_EVEN);
            }

            boolean wasOverridden = limitToAssign.compareTo(algorithmicLimit) != 0;

            CreditLine creditLine = creditLineRepository.findByUserId(userId)
                    .orElseGet(() -> new CreditLine(user, BigDecimal.ZERO));
            BigDecimal priorLimit = creditLine.getApprovedCreditLimit() != null ? creditLine.getApprovedCreditLimit() : BigDecimal.ZERO;

            creditLine.setApprovedCreditLimit(limitToAssign);
            creditLine.setAvailableBalance(limitToAssign.subtract(creditLine.getDrawnBalance()).max(BigDecimal.ZERO));
            creditLine.setStatus("ACTIVE");
            creditLine.setUpdatedAt(LocalDateTime.now());
            creditLineRepository.save(creditLine);

            if (dto.getNotesOrRejectionReason() != null && !dto.getNotesOrRejectionReason().isBlank()) {
                profile.setNotesOrRejectionReason(dto.getNotesOrRejectionReason().trim());
            }
            kycProfileRepository.save(profile);

            auditLogService.logChange(
                    "KYC_APPROVED",
                    underwriterEmail,
                    user.getEmail(),
                    "KYC approved with revolving credit line limit: PHP " + limitToAssign,
                    priorStatus + " (Limit: PHP " + priorLimit + ")",
                    "VERIFIED (Limit: PHP " + limitToAssign + ")",
                    "KYC_PROFILE",
                    ipAddress
            );

            if (wasOverridden) {
                String justification = (dto.getNotesOrRejectionReason() != null && !dto.getNotesOrRejectionReason().isBlank())
                        ? dto.getNotesOrRejectionReason().trim()
                        : "Underwriter manual adjustment from algorithmic recommendation";
                auditLogService.logChange(
                        "CREDIT_LIMIT_OVERRIDDEN",
                        underwriterEmail,
                        user.getEmail(),
                        "Underwriter overrode algorithmic credit limit. Justification: " + justification,
                        "PHP " + algorithmicLimit,
                        "PHP " + limitToAssign,
                        "CREDIT_LINE",
                        ipAddress
                );
            }

            emailNotificationService.sendKycDecisionEmail(user.getEmail(), user.getFirstName(), true, limitToAssign, null);
            twilioSmsService.sendKycDecisionSms(user, true, limitToAssign);

            return new MessageResponse("Applicant KYC approved and revolving credit line of PHP " + limitToAssign + " activated successfully!", true);

        } else if ("REJECTED".equals(decision)) {
            // FR-009: Require underwriter to provide an itemized rejection reason
            if (dto.getNotesOrRejectionReason() == null || dto.getNotesOrRejectionReason().isBlank()) {
                throw new IllegalArgumentException("An itemized rejection reason is required when marking a KYC submission as REJECTED.");
            }

            profile.setKycStatus("REJECTED");
            profile.setReviewedBy(underwriterEmail);
            profile.setReviewedAt(LocalDateTime.now());
            profile.setNotesOrRejectionReason(dto.getNotesOrRejectionReason().trim());

            kycProfileRepository.save(profile);

            auditLogService.logChange(
                    "KYC_REJECTED",
                    underwriterEmail,
                    user.getEmail(),
                    "KYC rejected. Reason: " + profile.getNotesOrRejectionReason(),
                    priorStatus,
                    "REJECTED",
                    "KYC_PROFILE",
                    ipAddress
            );

            emailNotificationService.sendKycDecisionEmail(user.getEmail(), user.getFirstName(), false, null, profile.getNotesOrRejectionReason());
            twilioSmsService.sendKycDecisionSms(user, false, null);

            return new MessageResponse("Applicant KYC marked as REJECTED.", true);
        } else {
            throw new IllegalArgumentException("Invalid review decision: " + dto.getDecision());
        }
    }

    /**
     * FR-033 / FR-036: Underwriter manual credit limit override for an existing verified borrower
     * with mandatory justification and immutable prior/new audit log entry.
     */
    @Transactional
    public MessageResponse overrideCreditLimit(Long userId, CreditLimitOverrideDto dto, String staffEmail, String ipAddress) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
        CreditLine creditLine = creditLineRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Credit line not found for user: " + userId));

        BigDecimal newLimit = dto.getNewCreditLimit().setScale(2, RoundingMode.HALF_EVEN);
        if (newLimit.compareTo(creditLine.getDrawnBalance()) < 0) {
            throw new IllegalArgumentException("New credit limit (PHP " + newLimit + ") cannot be lower than currently drawn balance (PHP " + creditLine.getDrawnBalance() + ").");
        }

        BigDecimal priorLimit = creditLine.getApprovedCreditLimit();
        creditLine.setApprovedCreditLimit(newLimit);
        creditLine.setAvailableBalance(newLimit.subtract(creditLine.getDrawnBalance()).max(BigDecimal.ZERO));
        creditLine.setUpdatedAt(LocalDateTime.now());
        creditLineRepository.save(creditLine);

        auditLogService.logChange(
                "CREDIT_LIMIT_OVERRIDDEN",
                staffEmail,
                user.getEmail(),
                "Manual credit limit override. Justification: " + dto.getJustification().trim(),
                "PHP " + priorLimit,
                "PHP " + newLimit,
                "CREDIT_LINE",
                ipAddress
        );

        return new MessageResponse("Credit limit updated from PHP " + priorLimit + " to PHP " + newLimit + ".", true);
    }
}
