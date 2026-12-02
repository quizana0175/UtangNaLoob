package com.utangnaloob;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.utangnaloob.dto.*;
import com.utangnaloob.entity.*;
import com.utangnaloob.repository.*;
import com.utangnaloob.service.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
@Transactional
public class CoreFeaturesIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private KycProfileRepository kycProfileRepository;
    @Autowired private CreditLineRepository creditLineRepository;
    @Autowired private LoanDisbursementRepository loanDisbursementRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private NotificationLogRepository notificationLogRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private KycService kycService;
    @Autowired private LendingService lendingService;
    @Autowired private DelinquencyService delinquencyService;
    @Autowired private PaymentGatewayService paymentGatewayService;
    @Autowired private AdminService adminService;

    private String loginAndGetToken(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertNotNull(json.get("token").asText());
        assertNotNull(json.get("refreshToken").asText());
        return json.get("token").asText();
    }

    @Test
    @DisplayName("FR-001 to FR-004: Registration, Refresh Token, and RBAC Enforcement")
    public void testRegistrationRefreshAndRbac() throws Exception {
        // Invalid PH phone number rejected
        RegisterRequest badPhone = new RegisterRequest();
        badPhone.setFirstName("Ana");
        badPhone.setLastName("Reyes");
        badPhone.setEmail("ana.badphone@utangnaloob.ph");
        badPhone.setPassword("Pass@123");
        badPhone.setPhoneNumber("12345");
        badPhone.setAddress("Cebu City");
        badPhone.setEmploymentStatus("EMPLOYED");
        badPhone.setMonthlyIncome(30000.0);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badPhone)))
                .andExpect(status().isBadRequest());

        // Valid PH +63 mobile registration succeeds
        badPhone.setEmail("ana.reyes@utangnaloob.ph");
        badPhone.setPhoneNumber("+639171234567");
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badPhone)))
                .andExpect(status().isOk());

        // Login returns access & refresh token, refresh endpoint issues new access token
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", "ana.reyes@utangnaloob.ph", "password", "Pass@123"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode loginJson = objectMapper.readTree(loginRes.getResponse().getContentAsString());
        String borrowerToken = loginJson.get("token").asText();
        String refreshToken = loginJson.get("refreshToken").asText();

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken))))
                .andExpect(status().isOk());

        // RBAC check: Borrower cannot access Admin or Underwriter endpoints (403 Forbidden), unauthenticated gets 401
        mockMvc.perform(get("/api/admin/metrics"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/admin/metrics")
                        .header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/underwriter/queue")
                        .header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("FR-005 to FR-010, FR-031 to FR-033, NFR-S5: KYC Upload, Access Control, Rejection Reason & Limit Override")
    public void testKycUploadAccessAndUnderwriting() throws Exception {
        String applicantToken = loginAndGetToken("applicant@utangnaloob.ph", "Borrower@123");
        String borrowerToken = loginAndGetToken("borrower@utangnaloob.ph", "Borrower@123");
        String underwriterToken = loginAndGetToken("underwriter@utangnaloob.ph", "Underwriter@123");

        // Reject unsupported file type
        MockMultipartFile badFile = new MockMultipartFile("file", "script.exe", "application/octet-stream", "bad".getBytes());
        mockMvc.perform(multipart("/api/borrower/kyc/upload")
                        .file(badFile)
                        .param("docCategory", "ID_DOCUMENT")
                        .header("Authorization", "Bearer " + applicantToken))
                .andExpect(status().isBadRequest());

        // Upload valid PNG ID document and PDF proof of income
        MockMultipartFile idFile = new MockMultipartFile("file", "umid.png", "image/png", new byte[]{1, 2, 3, 4});
        MvcResult idUploadRes = mockMvc.perform(multipart("/api/borrower/kyc/upload")
                        .file(idFile)
                        .param("docCategory", "ID_DOCUMENT")
                        .header("Authorization", "Bearer " + applicantToken))
                .andExpect(status().isOk())
                .andReturn();
        String idUrl = objectMapper.readTree(idUploadRes.getResponse().getContentAsString()).get("url").asText();
        assertTrue(idUrl.startsWith("/api/kyc/documents/"));

        MockMultipartFile incomeFile = new MockMultipartFile("file", "payslip.pdf", "application/pdf", "%PDF-1.4 test".getBytes());
        MvcResult incomeUploadRes = mockMvc.perform(multipart("/api/borrower/kyc/upload")
                        .file(incomeFile)
                        .param("docCategory", "INCOME_PROOF")
                        .header("Authorization", "Bearer " + applicantToken))
                .andExpect(status().isOk())
                .andReturn();
        String incomeUrl = objectMapper.readTree(incomeUploadRes.getResponse().getContentAsString()).get("url").asText();

        // NFR-S5: Other borrower cannot view applicant's KYC document (403), owner and underwriter can (200)
        mockMvc.perform(get(idUrl).header("Authorization", "Bearer " + borrowerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(idUrl).header("Authorization", "Bearer " + applicantToken))
                .andExpect(status().isOk());
        mockMvc.perform(get(idUrl).header("Authorization", "Bearer " + underwriterToken))
                .andExpect(status().isOk());

        // Multi-step KYC submit
        KycSubmissionDto kycDto = new KycSubmissionDto();
        kycDto.setIdType("UMID");
        kycDto.setIdNumber("CRN-0001-9999999-1");
        kycDto.setIdDocumentUrl(idUrl);
        kycDto.setProofOfIncomeType("PAYSLIP");
        kycDto.setProofOfIncomeUrl(incomeUrl);
        kycDto.setMonthlyIncome(40000.0);
        kycDto.setEmploymentStatus("GOVERNMENT_MULTINATIONAL");
        kycDto.setAddress("100 Osmena Blvd, Cebu City");

        kycService.submitKyc("applicant@utangnaloob.ph", kycDto, "127.0.0.1");

        User applicant = userRepository.findByEmail("applicant@utangnaloob.ph").orElseThrow();
        KycProfile kyc = kycProfileRepository.findByUserId(applicant.getId()).orElseThrow();
        assertEquals("PENDING_REVIEW", kyc.getKycStatus());
        // Appendix A: 40,000 * 0.30 * 1.2 = 14,400 -> nearest 500 = 14,500.0
        assertEquals(14500.0, kyc.getRecommendedCreditLimit());

        // FR-009: Rejection without reason must fail
        KycReviewDto blankReject = new KycReviewDto();
        blankReject.setDecision("REJECTED");
        blankReject.setNotesOrRejectionReason("   ");
        assertThrows(IllegalArgumentException.class, () ->
                kycService.reviewKyc(applicant.getId(), blankReject, "underwriter@utangnaloob.ph", "127.0.0.1"));

        // Approve with manual override (14,500 -> 18,000) and verify CREDIT_LIMIT_OVERRIDDEN audit log with prior/new values
        KycReviewDto approveOverride = new KycReviewDto();
        approveOverride.setDecision("VERIFIED");
        approveOverride.setVerifiedMonthlyIncome(40000.0);
        approveOverride.setApprovedCreditLimit(new BigDecimal("18000.00"));
        approveOverride.setNotesOrRejectionReason("Verified stable government tenure");
        kycService.reviewKyc(applicant.getId(), approveOverride, "underwriter@utangnaloob.ph", "127.0.0.1");

        CreditLine cl = creditLineRepository.findByUserId(applicant.getId()).orElseThrow();
        assertEquals(0, new BigDecimal("18000.00").compareTo(cl.getApprovedCreditLimit()));

        List<AuditLog> overrideLogs = auditLogRepository.findByActionOrderByTimestampDesc("CREDIT_LIMIT_OVERRIDDEN");
        assertFalse(overrideLogs.isEmpty());
        assertEquals("PHP 14500.00", overrideLogs.get(0).getPriorValue());
        assertEquals("PHP 18000.00", overrideLogs.get(0).getNewValue());
    }

    @Test
    @DisplayName("FR-012 to FR-022: Simulation, Loan Disbursement, Hosted Checkout, HMAC Webhook, Idempotency & Principal Replenishment")
    public void testLoanCheckoutWebhookAndRevolvingReplenishment() throws Exception {
        // 1. Simulate 3,000 PHP loan over 3 months monthly
        LoanRequestDto req = new LoanRequestDto();
        req.setAmount(new BigDecimal("3000.00"));
        req.setInstallmentTermMonths(3);
        req.setRepaymentFrequency("MONTHLY");
        req.setDisbursementChannel("GCASH");
        req.setLoanPurpose("Test Micro-Business Working Capital");

        LoanSimulationResponse sim = lendingService.simulateLoan(req);
        assertEquals(3, sim.getTotalInstallments());
        assertEquals(0, new BigDecimal("180.00").compareTo(sim.getTotalInterestAmount())); // 3000 * 0.02 * 3
        assertEquals(0, new BigDecimal("150.00").compareTo(sim.getProcessingFee()));
        assertEquals(0, new BigDecimal("3330.00").compareTo(sim.getTotalRepaymentAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(sim.getSchedule().get(2).getRemainingPrincipalBalance()));

        // 2. FR-012: Cannot borrow exceeding available balance
        LoanRequestDto tooBig = new LoanRequestDto();
        tooBig.setAmount(new BigDecimal("99000.00"));
        tooBig.setInstallmentTermMonths(3);
        tooBig.setRepaymentFrequency("MONTHLY");
        assertThrows(IllegalArgumentException.class, () ->
                lendingService.requestLoan("borrower@utangnaloob.ph", tooBig, "127.0.0.1"));

        // 3. Request valid loan
        User borrower = userRepository.findByEmail("borrower@utangnaloob.ph").orElseThrow();
        CreditLine clBefore = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        BigDecimal availBefore = clBefore.getAvailableBalance();

        LoanDisbursement loan = lendingService.requestLoan("borrower@utangnaloob.ph", req, "127.0.0.1");
        assertNotNull(loan.getLoanReferenceNo());
        assertNotNull(loan.getDisbursementReference());
        assertEquals("ACTIVE", loan.getStatus());

        CreditLine clAfterDraw = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        BigDecimal availAfterDraw = clAfterDraw.getAvailableBalance();
        assertEquals(0, availBefore.subtract(new BigDecimal("3000.00")).compareTo(availAfterDraw));

        // 4. Reject invalid HMAC signature on webhook (NFR-S4)
        String webhookPayload = "{\"event\":\"checkout.session.completed\",\"data\":{\"externalTransactionId\":\"TX-BAD-SIG\",\"loanId\":" + loan.getId() + ",\"amount\":1110.00,\"paymentMethod\":\"GCASH\"}}";
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "invalid-signature")
                        .content(webhookPayload))
                .andExpect(status().isBadRequest());

        // 5. Hosted Checkout Session + Sandbox Completion (FR-018/019/020/021)
        AmortizationSchedule firstInst = loan.getInstallments().get(0); // Principal=1000, Interest=60, Fee=50, Total=1110
        PaymentRequestDto payDto = new PaymentRequestDto();
        payDto.setLoanId(loan.getId());
        payDto.setInstallmentId(firstInst.getId());
        payDto.setAmount(firstInst.getTotalDue());
        payDto.setPaymentMethod("GCASH");

        CheckoutSessionResponse session = paymentGatewayService.createCheckoutSession("borrower@utangnaloob.ph", payDto);
        assertEquals("PENDING", session.getStatus());

        Map<String, Object> completed = paymentGatewayService.completeSandboxCheckout(session.getSessionId(), "MAYA", "127.0.0.1");
        assertEquals(true, completed.get("webhookVerified"));
        PaymentReceiptResponse receipt = (PaymentReceiptResponse) completed.get("receipt");

        // FR-021: Available credit replenished strictly by principal portion (1000.00), NOT gross 1110.00
        CreditLine clAfterPay = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        BigDecimal availAfterPay = clAfterPay.getAvailableBalance();
        assertEquals(0, availAfterDraw.add(new BigDecimal("1000.00")).compareTo(availAfterPay));

        // 6. Idempotency (FR-022 / NFR-R2): Replaying same externalTransactionId via signed webhook does not double-credit
        String extTxId = receipt.getTransactionReference();
        String replayBody = objectMapper.writeValueAsString(Map.of(
                "event", "payment.paid",
                "data", Map.of(
                        "externalTransactionId", extTxId,
                        "loanId", loan.getId(),
                        "installmentId", firstInst.getId(),
                        "amount", firstInst.getTotalDue(),
                        "paymentMethod", "MAYA"
                )
        ));
        String validSig = paymentGatewayService.computeHmacSha256(replayBody);
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", validSig)
                        .content(replayBody))
                .andExpect(status().isOk());

        CreditLine clAfterReplay = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        assertEquals(0, availAfterPay.compareTo(clAfterReplay.getAvailableBalance()));
    }

    @Test
    @DisplayName("FR-023 to FR-029, FR-034 to FR-036, NFR-R3: Delinquency Blocking, Settlement Clearing, Notifications & Admin Analytics")
    public void testDelinquencyBlockingClearingAndAdminAnalytics() {
        User delinquent = userRepository.findByEmail("delinquent@utangnaloob.ph").orElseThrow();
        assertEquals("DELINQUENT", delinquent.getAccountStatus());

        // FR-026: DELINQUENT borrower cannot request a new loan
        LoanRequestDto blockedReq = new LoanRequestDto();
        blockedReq.setAmount(new BigDecimal("1500.00"));
        blockedReq.setInstallmentTermMonths(2);
        blockedReq.setRepaymentFrequency("MONTHLY");
        assertThrows(IllegalStateException.class, () ->
                lendingService.requestLoan("delinquent@utangnaloob.ph", blockedReq, "127.0.0.1"));

        // Verify notification logs persisted for overdue email & SMS (NFR-R3 / FR-029 / FR-030)
        List<NotificationLog> notifs = notificationLogRepository.findByUserIdOrderByCreatedAtDesc(delinquent.getId());
        assertTrue(notifs.stream().anyMatch(n -> "EMAIL".equals(n.getChannel()) && "OVERDUE_ALERT".equals(n.getNotificationType())));
        assertTrue(notifs.stream().anyMatch(n -> "SMS".equals(n.getChannel()) && "OVERDUE_ALERT".equals(n.getNotificationType())));

        // Settle the overdue installment in full (including penalty)
        List<LoanDisbursement> loans = lendingService.getLoansByUser("delinquent@utangnaloob.ph");
        LoanDisbursement overdueLoan = loans.get(0);
        AmortizationSchedule overdueInst = overdueLoan.getInstallments().stream()
                .filter(s -> "OVERDUE".equals(s.getStatus()))
                .findFirst()
                .orElseThrow();
        assertTrue(overdueInst.getPenaltyFee().compareTo(BigDecimal.ZERO) > 0);

        PaymentRequestDto settleDto = new PaymentRequestDto();
        settleDto.setLoanId(overdueLoan.getId());
        settleDto.setInstallmentId(overdueInst.getId());
        settleDto.setAmount(overdueInst.getTotalDue().add(overdueInst.getPenaltyFee()));
        settleDto.setPaymentMethod("GCASH");
        lendingService.processPayment("delinquent@utangnaloob.ph", settleDto, "127.0.0.1");

        // Delinquency cleared -> borrower & credit line restored to ACTIVE
        User updatedUser = userRepository.findByEmail("delinquent@utangnaloob.ph").orElseThrow();
        assertEquals("ACTIVE", updatedUser.getAccountStatus());

        // Admin parameter update logs prior & new value (FR-034 / FR-036)
        adminService.updateParameter("GRACE_PERIOD_DAYS", "5", "admin@utangnaloob.ph", "127.0.0.1");
        List<AuditLog> paramLogs = auditLogRepository.findByActionOrderByTimestampDesc("SYSTEM_PARAMETER_UPDATED");
        assertFalse(paramLogs.isEmpty());
        assertEquals("3", paramLogs.get(0).getPriorValue());
        assertEquals("5", paramLogs.get(0).getNewValue());

        // Admin Executive Portfolio Analytics returns all FR-035 keys
        Map<String, Object> metrics = adminService.getPortfolioMetrics();
        assertTrue(metrics.containsKey("totalActiveBorrowers"));
        assertTrue(metrics.containsKey("totalDisbursedFunds"));
        assertTrue(metrics.containsKey("totalCollectedPayments"));
        assertTrue(metrics.containsKey("totalOutstandingBalance"));
        assertTrue(metrics.containsKey("nonPerformingLoanRatio"));
    }

    @Test
    @DisplayName("FR-013 & FR-033: Dynamic Credit Limit Auto-Upgrade after 2 Consecutive On-Time Paid Loans & Manual Override")
    public void testDynamicUpgradeAndManualOverride() {
        User borrower = userRepository.findByEmail("borrower@utangnaloob.ph").orElseThrow();
        CreditLine cl = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        BigDecimal initialLimit = cl.getApprovedCreditLimit(); // 30,000.00

        // Complete 2 consecutive on-time loans of PHP 1,000 each
        for (int k = 0; k < 2; k++) {
            LoanRequestDto req = new LoanRequestDto();
            req.setAmount(new BigDecimal("1000.00"));
            req.setInstallmentTermMonths(1);
            req.setRepaymentFrequency("MONTHLY");
            LoanDisbursement l = lendingService.requestLoan("borrower@utangnaloob.ph", req, "127.0.0.1");
            AmortizationSchedule inst = l.getInstallments().get(0);

            PaymentRequestDto pay = new PaymentRequestDto();
            pay.setLoanId(l.getId());
            pay.setInstallmentId(inst.getId());
            pay.setAmount(inst.getTotalDue());
            pay.setPaymentMethod("GCASH");
            lendingService.processPayment("borrower@utangnaloob.ph", pay, "127.0.0.1");
        }

        // 10% upgrade on 30,000 = +3,000 -> 33,000.00
        CreditLine upgradedCl = creditLineRepository.findByUserId(borrower.getId()).orElseThrow();
        assertEquals(0, initialLimit.add(new BigDecimal("3000.00")).compareTo(upgradedCl.getApprovedCreditLimit()));

        // Underwriter manual credit limit override with justification
        CreditLimitOverrideDto overrideDto = new CreditLimitOverrideDto();
        overrideDto.setNewCreditLimit(new BigDecimal("35000.00"));
        overrideDto.setJustification("Approved repeat VIP borrower limit increase");
        kycService.overrideCreditLimit(borrower.getId(), overrideDto, "underwriter@utangnaloob.ph", "127.0.0.1");

        assertEquals(0, new BigDecimal("35000.00").compareTo(
                creditLineRepository.findByUserId(borrower.getId()).orElseThrow().getApprovedCreditLimit()));
    }
}
