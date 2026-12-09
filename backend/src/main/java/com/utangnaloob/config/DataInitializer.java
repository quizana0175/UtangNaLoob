package com.utangnaloob.config;

import com.utangnaloob.util.AppTime;
import com.utangnaloob.entity.*;
import com.utangnaloob.repository.*;
import com.utangnaloob.service.DelinquencyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

@Component
public class DataInitializer implements CommandLineRunner {

    private static final Logger logger = LoggerFactory.getLogger(DataInitializer.class);

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private SystemParameterRepository systemParameterRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private LoanDisbursementRepository loanDisbursementRepository;

    @Autowired
    private DelinquencyService delinquencyService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Override
    public void run(String... args) throws Exception {
        logger.info("Initializing Utang na Loob seed data and role-based records...");

        // 1. Initialize Roles
        Role borrowerRole = roleRepository.findByName(ERole.ROLE_BORROWER).orElseGet(() ->
                roleRepository.save(new Role(ERole.ROLE_BORROWER)));

        Role underwriterRole = roleRepository.findByName(ERole.ROLE_UNDERWRITER).orElseGet(() ->
                roleRepository.save(new Role(ERole.ROLE_UNDERWRITER)));

        Role adminRole = roleRepository.findByName(ERole.ROLE_ADMIN).orElseGet(() ->
                roleRepository.save(new Role(ERole.ROLE_ADMIN)));

        // 2. Initialize System Financial Parameters
        initSystemParameter("ANNUAL_INTEREST_RATE", "0.24", "Platform annual nominal interest rate (24% p.a.)", "SYSTEM");
        initSystemParameter("MONTHLY_INTEREST_RATE", "0.02", "Platform standard monthly amortized interest rate (2.0% / mo)", "SYSTEM");
        initSystemParameter("PROCESSING_FEE_RATE", "0.015", "Loan processing fee rate (1.5% of principal, min PHP 150.00)", "SYSTEM");
        initSystemParameter("GRACE_PERIOD_DAYS", "3", "Standard grace period before overdue delinquency penalty kicks in", "SYSTEM");
        initSystemParameter("FIXED_LATE_FEE", "150.00", "Minimum fixed late fee per overdue installment (PHP)", "SYSTEM");
        initSystemParameter("LATE_PENALTY_RATE", "0.05", "Overdue installment principal penalty rate (5%)", "SYSTEM");
        initSystemParameter("DAILY_LATE_PENALTY_RATE", "0.005", "Daily overdue delinquency penalty surcharge (0.5% daily)", "SYSTEM");
        initSystemParameter("MIN_LOAN_AMOUNT", "1000.00", "Minimum installment loan drawdown disbursement amount (PHP)", "SYSTEM");
        initSystemParameter("MAX_INITIAL_CREDIT_LIMIT", "10000.00", "Maximum algorithmic revolving credit limit ceiling for first-time applicants (PHP)", "SYSTEM");
        correctLegacyCreditCap();
        initSystemParameter("MAX_DTI_RATIO", "0.30", "Maximum Debt-to-Income ratio for algorithmic credit limit calculation (30%)", "SYSTEM");
        initSystemParameter("CREDIT_LIMIT_UPGRADE_PERCENT", "0.10", "Automatic credit limit tier increase after 2 consecutive on-time paid loans (10%)", "SYSTEM");

        // 3. Seed System Administrator
        if (!userRepository.existsByEmail("admin@utangnaloob.ph")) {
            User admin = new User(
                    "System",
                    "Administrator",
                    "admin@utangnaloob.ph",
                    passwordEncoder.encode("Admin@123"),
                    "09170000001",
                    "1990-01-15",
                    "Fintech Tower, BGC, Taguig City, Metro Manila",
                    "EMPLOYED",
                    120000.0
            );
            Set<Role> roles = new HashSet<>();
            roles.add(adminRole);
            admin.setRoles(roles);
            userRepository.save(admin);
            logger.info("Created default System Administrator: admin@utangnaloob.ph / Admin@123");

            auditLogRepository.save(new AuditLog(
                    "SYSTEM_INIT",
                    "SYSTEM",
                    "admin@utangnaloob.ph",
                    "Seeded System Administrator account",
                    "127.0.0.1"
            ));
        }

        // 4. Seed Credit Underwriter / Loan Officer
        if (!userRepository.existsByEmail("underwriter@utangnaloob.ph")) {
            User underwriter = new User(
                    "Clara",
                    "Santos",
                    "underwriter@utangnaloob.ph",
                    passwordEncoder.encode("Underwriter@123"),
                    "09170000002",
                    "1992-06-20",
                    "Ortigas Center, Pasig City, Metro Manila",
                    "EMPLOYED",
                    65000.0
            );
            Set<Role> roles = new HashSet<>();
            roles.add(underwriterRole);
            underwriter.setRoles(roles);
            userRepository.save(underwriter);
            logger.info("Created default Credit Underwriter: underwriter@utangnaloob.ph / Underwriter@123");

            auditLogRepository.save(new AuditLog(
                    "SYSTEM_INIT",
                    "SYSTEM",
                    "underwriter@utangnaloob.ph",
                    "Seeded Credit Underwriter account",
                    "127.0.0.1"
            ));
        }

        // 5. Seed Active Borrower with Approved Revolving Credit Line
        if (!userRepository.existsByEmail("borrower@utangnaloob.ph")) {
            User borrower = new User(
                    "Juan",
                    "Dela Cruz",
                    "borrower@utangnaloob.ph",
                    passwordEncoder.encode("Borrower@123"),
                    "09170000003",
                    "1996-11-28",
                    "123 Sampaguita Street, Barangay San Antonio, Makati City",
                    "EMPLOYED",
                    38000.0
            );
            Set<Role> roles = new HashSet<>();
            roles.add(borrowerRole);
            borrower.setRoles(roles);
            User savedBorrower = userRepository.save(borrower);

            // Active KYC Profile
            KycProfile kyc = new KycProfile(savedBorrower);
            kyc.setIdType("UMID");
            kyc.setIdNumber("CRN-0111-2345678-9");
            kyc.setIdDocumentUrl("https://images.unsplash.com/photo-1589829545856-d10d557cf95f?auto=format&fit=crop&w=600&q=80");
            kyc.setProofOfIncomeType("PAYSLIP");
            kyc.setProofOfIncomeUrl("https://images.unsplash.com/photo-1554224155-8d04cb21cd6c?auto=format&fit=crop&w=600&q=80");
            kyc.setKycStatus("VERIFIED");
            kyc.setVerifiedMonthlyIncome(38000.0);
            kyc.setRecommendedCreditLimit(15000.0);
            kyc.setReviewedBy("underwriter@utangnaloob.ph");
            kyc.setReviewedAt(LocalDateTime.now().minusDays(5));
            kycProfileRepository.save(kyc);

            // Active Revolving Credit Line: PHP 30,000 limit, PHP 22,500 available, PHP 7,500 drawn
            CreditLine creditLine = new CreditLine();
            creditLine.setUser(savedBorrower);
            creditLine.setApprovedCreditLimit(new BigDecimal("30000.00"));
            creditLine.setAvailableBalance(new BigDecimal("22500.00"));
            creditLine.setDrawnBalance(new BigDecimal("7500.00"));
            creditLine.setStatus("ACTIVE");
            creditLine.setUpdatedAt(LocalDateTime.now().minusDays(5));
            creditLineRepository.save(creditLine);

            // Seed matching active loan for PHP 7,500 drawn balance with upcoming due reminder
            LoanDisbursement loan = new LoanDisbursement();
            loan.setUser(savedBorrower);
            loan.setLoanReferenceNo("UNL-2026-0001");
            loan.setPrincipalAmount(new BigDecimal("7500.00"));
            loan.setInstallmentTermMonths(3);
            loan.setRepaymentFrequency("MONTHLY");
            loan.setMonthlyInterestRate(new BigDecimal("0.02"));
            loan.setTotalInterestAmount(new BigDecimal("450.00"));
            loan.setProcessingFee(new BigDecimal("150.00"));
            loan.setTotalRepaymentAmount(new BigDecimal("8100.00"));
            loan.setOutstandingBalance(new BigDecimal("8100.00"));
            loan.setStatus("ACTIVE");
            loan.setLoanPurpose("Home Appliance & Utility Advance");
            loan.setDisbursementChannel("GCASH");
            loan.setDisbursementAccount("09170000003");
            loan.setDisbursementReference("DISB-2026-SEED0001");
            loan.setDisbursedAt(LocalDateTime.now().minusDays(27));

            for (int i = 1; i <= 3; i++) {
                AmortizationSchedule inst = new AmortizationSchedule();
                inst.setInstallmentNumber(i);
                inst.setDueDate(AppTime.today().plusDays(3L + (i - 1) * 30L));
                inst.setPrincipalDue(new BigDecimal("2500.00"));
                inst.setInterestDue(new BigDecimal("150.00"));
                inst.setFeeDue(new BigDecimal("50.00"));
                inst.setRemainingPrincipalBalance(BigDecimal.valueOf(7500.00 - (i * 2500.00)));
                inst.setTotalDue(new BigDecimal("2700.00"));
                inst.setAmountPaid(BigDecimal.ZERO);
                inst.setStatus("UNPAID");
                loan.addInstallment(inst);
            }
            loanDisbursementRepository.save(loan);

            logger.info("Created default Active Borrower: borrower@utangnaloob.ph / Borrower@123");
        }

        // 6. Seed Applicant Borrower with PENDING KYC (Ready for Underwriter Review demo!)
        if (!userRepository.existsByEmail("applicant@utangnaloob.ph")) {
            User applicant = new User(
                    "Maria",
                    "Clara",
                    "applicant@utangnaloob.ph",
                    passwordEncoder.encode("Borrower@123"),
                    "09180000004",
                    "1998-04-12",
                    "45 Rizal Avenue, Sta. Cruz, Manila",
                    "SELF_EMPLOYED",
                    45000.0
            );
            Set<Role> roles = new HashSet<>();
            roles.add(borrowerRole);
            applicant.setRoles(roles);
            User savedApplicant = userRepository.save(applicant);

            // Pending KYC submission
            KycProfile pendingKyc = new KycProfile(savedApplicant);
            pendingKyc.setIdType("DRIVERS_LICENSE");
            pendingKyc.setIdNumber("N02-18-999888");
            pendingKyc.setIdDocumentUrl("https://images.unsplash.com/photo-1557804506-669a67965ba0?auto=format&fit=crop&w=600&q=80");
            pendingKyc.setProofOfIncomeType("CERTIFICATE_OF_EMPLOYMENT");
            pendingKyc.setProofOfIncomeUrl("https://images.unsplash.com/photo-1450133064473-71024230f91b?auto=format&fit=crop&w=600&q=80");
            pendingKyc.setKycStatus("PENDING_REVIEW");
            pendingKyc.setVerifiedMonthlyIncome(null);
            pendingKyc.setRecommendedCreditLimit(11000.0); // 45,000 * 0.30 * 0.80 rounded to 500
            pendingKyc.setSubmittedAt(LocalDateTime.now().minusHours(3));
            kycProfileRepository.save(pendingKyc);

            // Pending Credit Line
            CreditLine pendingCredit = new CreditLine();
            pendingCredit.setUser(savedApplicant);
            pendingCredit.setApprovedCreditLimit(BigDecimal.ZERO);
            pendingCredit.setAvailableBalance(BigDecimal.ZERO);
            pendingCredit.setDrawnBalance(BigDecimal.ZERO);
            pendingCredit.setStatus("PENDING");
            creditLineRepository.save(pendingCredit);

            logger.info("Created default Pending Applicant: applicant@utangnaloob.ph / Borrower@123");
        }

        // 7. Seed Borrower with an Overdue Loan for Underwriter Delinquency & Penalty Demo
        if (!userRepository.existsByEmail("delinquent@utangnaloob.ph")) {
            User delinquent = new User(
                    "Ramon",
                    "Bautista",
                    "delinquent@utangnaloob.ph",
                    passwordEncoder.encode("Borrower@123"),
                    "09190000005",
                    "1991-08-21",
                    "78 Taft Avenue, Malate, Manila",
                    "FREELANCER",
                    28000.0
            );
            Set<Role> roles = new HashSet<>();
            roles.add(borrowerRole);
            delinquent.setRoles(roles);
            User savedDelinquent = userRepository.save(delinquent);

            KycProfile kyc = new KycProfile(savedDelinquent);
            kyc.setIdType("SSS");
            kyc.setIdNumber("34-5678901-2");
            kyc.setIdDocumentUrl("https://images.unsplash.com/photo-1589829545856-d10d557cf95f?auto=format&fit=crop&w=600&q=80");
            kyc.setProofOfIncomeType("ITR");
            kyc.setProofOfIncomeUrl("https://images.unsplash.com/photo-1554224155-8d04cb21cd6c?auto=format&fit=crop&w=600&q=80");
            kyc.setKycStatus("VERIFIED");
            kyc.setVerifiedMonthlyIncome(28000.0);
            kyc.setRecommendedCreditLimit(11000.0);
            kyc.setReviewedBy("underwriter@utangnaloob.ph");
            kyc.setReviewedAt(LocalDateTime.now().minusDays(40));
            kycProfileRepository.save(kyc);

            CreditLine cl = new CreditLine(savedDelinquent, new BigDecimal("11000.00"));
            cl.setAvailableBalance(new BigDecimal("6000.00"));
            cl.setDrawnBalance(new BigDecimal("5000.00"));
            cl.setStatus("ACTIVE");
            creditLineRepository.save(cl);

            LoanDisbursement overdueLoan = new LoanDisbursement();
            overdueLoan.setUser(savedDelinquent);
            overdueLoan.setLoanReferenceNo("UNL-2026-0002");
            overdueLoan.setPrincipalAmount(new BigDecimal("5000.00"));
            overdueLoan.setInstallmentTermMonths(2);
            overdueLoan.setRepaymentFrequency("MONTHLY");
            overdueLoan.setMonthlyInterestRate(new BigDecimal("0.02"));
            overdueLoan.setTotalInterestAmount(new BigDecimal("200.00"));
            overdueLoan.setProcessingFee(new BigDecimal("150.00"));
            overdueLoan.setTotalRepaymentAmount(new BigDecimal("5350.00"));
            overdueLoan.setOutstandingBalance(new BigDecimal("5350.00"));
            overdueLoan.setStatus("ACTIVE");
            overdueLoan.setLoanPurpose("Medical & Emergency Expense");
            overdueLoan.setDisbursementChannel("MAYA");
            overdueLoan.setDisbursementAccount("09190000005");
            overdueLoan.setDisbursementReference("DISB-2026-SEED0002");
            overdueLoan.setDisbursedAt(LocalDateTime.now().minusDays(40));

            AmortizationSchedule inst1 = new AmortizationSchedule();
            inst1.setInstallmentNumber(1);
            inst1.setDueDate(AppTime.today().minusDays(10)); // 10 days past due (> 3 day grace)
            inst1.setPrincipalDue(new BigDecimal("2500.00"));
            inst1.setInterestDue(new BigDecimal("100.00"));
            inst1.setFeeDue(new BigDecimal("75.00"));
            inst1.setRemainingPrincipalBalance(new BigDecimal("2500.00"));
            inst1.setTotalDue(new BigDecimal("2675.00"));
            inst1.setAmountPaid(BigDecimal.ZERO);
            inst1.setStatus("UNPAID");
            overdueLoan.addInstallment(inst1);

            AmortizationSchedule inst2 = new AmortizationSchedule();
            inst2.setInstallmentNumber(2);
            inst2.setDueDate(AppTime.today().plusDays(20));
            inst2.setPrincipalDue(new BigDecimal("2500.00"));
            inst2.setInterestDue(new BigDecimal("100.00"));
            inst2.setFeeDue(new BigDecimal("75.00"));
            inst2.setRemainingPrincipalBalance(BigDecimal.ZERO);
            inst2.setTotalDue(new BigDecimal("2675.00"));
            inst2.setAmountPaid(BigDecimal.ZERO);
            inst2.setStatus("UNPAID");
            overdueLoan.addInstallment(inst2);

            loanDisbursementRepository.save(overdueLoan);
        }

        // Evaluate overdue installments and apply automated penalties at startup
        delinquencyService.evaluateOverdueAndPenalties();

        logger.info("Utang na Loob seed data initialization complete.");
    }

    /** Databases seeded before the SRS Tier 1 cap was applied still hold the old 50,000 default: correct it once. */
    private void correctLegacyCreditCap() {
        systemParameterRepository.findByParamKey("MAX_INITIAL_CREDIT_LIMIT")
                .filter(p -> "50000.00".equals(p.getParamValue()) && "SYSTEM".equals(p.getUpdatedBy()))
                .ifPresent(p -> {
                    p.setParamValue("10000.00");
                    systemParameterRepository.save(p);
                });
    }

    private void initSystemParameter(String key, String value, String description, String updatedBy) {
        if (!systemParameterRepository.existsByParamKey(key)) {
            systemParameterRepository.save(new SystemParameter(key, value, description, updatedBy));
        }
    }
}
