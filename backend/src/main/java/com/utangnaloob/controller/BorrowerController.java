package com.utangnaloob.controller;

import com.utangnaloob.dto.*;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.NotificationLog;
import com.utangnaloob.entity.PaymentTransaction;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.UserRepository;
import com.utangnaloob.service.BrevoEmailService;
import com.utangnaloob.service.DelinquencyService;
import com.utangnaloob.service.DocumentStorageService;
import com.utangnaloob.service.KycService;
import com.utangnaloob.service.LendingService;
import com.utangnaloob.service.PaymentGatewayService;
import com.utangnaloob.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@CrossOrigin(originPatterns = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/borrower")
@PreAuthorize("hasRole('BORROWER') or hasRole('ADMIN')")
public class BorrowerController {

    @Autowired
    private UserService userService;

    @Autowired
    private KycService kycService;

    @Autowired
    private LendingService lendingService;

    @Autowired
    private DelinquencyService delinquencyService;

    @Autowired
    private DocumentStorageService documentStorageService;

    @Autowired
    private PaymentGatewayService paymentGatewayService;

    @Autowired
    private BrevoEmailService brevoEmailService;

    @Autowired
    private UserRepository userRepository;

    @GetMapping("/dashboard")
    public ResponseEntity<UserProfileResponse> getBorrowerDashboard(Authentication authentication) {
        UserProfileResponse profile = userService.getUserProfileByEmail(authentication.getName());
        return ResponseEntity.ok(profile);
    }

    @PostMapping(value = "/kyc/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> uploadKycDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "docCategory", defaultValue = "ID_DOCUMENT") String docCategory,
            Authentication authentication) {
        User user = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new RuntimeException("User not found"));
        return ResponseEntity.ok(documentStorageService.uploadKycDocument(file, user.getId(), docCategory));
    }

    @PostMapping("/kyc/submit")
    public ResponseEntity<MessageResponse> submitKyc(
            @Valid @RequestBody KycSubmissionDto kycSubmissionDto,
            Authentication authentication,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();
        MessageResponse response = kycService.submitKyc(authentication.getName(), kycSubmissionDto, clientIp);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/loans/simulate")
    public ResponseEntity<LoanSimulationResponse> simulateLoan(
            @Valid @RequestBody LoanRequestDto requestDto) {
        return ResponseEntity.ok(lendingService.simulateLoan(requestDto));
    }

    @PostMapping("/loans/request")
    public ResponseEntity<LoanDisbursement> requestLoan(
            @Valid @RequestBody LoanRequestDto requestDto,
            Authentication authentication,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();
        LoanDisbursement loan = lendingService.requestLoan(authentication.getName(), requestDto, clientIp);
        return ResponseEntity.ok(loan);
    }

    @GetMapping("/loans")
    public ResponseEntity<List<LoanDisbursement>> getMyLoans(Authentication authentication) {
        return ResponseEntity.ok(lendingService.getLoansByUser(authentication.getName()));
    }

    @PostMapping("/loans/pay")
    public ResponseEntity<PaymentReceiptResponse> payInstallment(
            @Valid @RequestBody PaymentRequestDto paymentDto,
            Authentication authentication,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();
        PaymentReceiptResponse receipt = lendingService.processPayment(authentication.getName(), paymentDto, clientIp);
        return ResponseEntity.ok(receipt);
    }

    @PostMapping("/payments/checkout-session")
    public ResponseEntity<CheckoutSessionResponse> createCheckoutSession(
            @Valid @RequestBody PaymentRequestDto paymentDto,
            Authentication authentication) {
        return ResponseEntity.ok(paymentGatewayService.createCheckoutSession(authentication.getName(), paymentDto));
    }

    @GetMapping("/loans/payments")
    public ResponseEntity<List<PaymentTransaction>> getPaymentHistory(Authentication authentication) {
        return ResponseEntity.ok(lendingService.getPaymentHistory(authentication.getName()));
    }

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getLoanConfig() {
        return ResponseEntity.ok(lendingService.getLoanConfig());
    }

    @GetMapping("/alerts")
    public ResponseEntity<List<Map<String, Object>>> getBillingAlerts(Authentication authentication) {
        return ResponseEntity.ok(delinquencyService.getBorrowerBillingAlerts(authentication.getName()));
    }

    @GetMapping("/notifications")
    public ResponseEntity<List<NotificationLog>> getNotifications(Authentication authentication) {
        User user = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new RuntimeException("User not found"));
        return ResponseEntity.ok(brevoEmailService.getUserNotifications(user.getId()));
    }
}
