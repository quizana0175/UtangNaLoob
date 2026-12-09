package com.utangnaloob.controller;

import com.utangnaloob.util.Paging;
import org.springframework.data.domain.Sort;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.dto.*;
import com.utangnaloob.entity.LoanDisbursement;
import com.utangnaloob.entity.User;
import com.utangnaloob.repository.UserRepository;
import com.utangnaloob.service.EmailNotificationService;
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
    private EmailNotificationService emailNotificationService;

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
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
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
    public ResponseEntity<LoanResponse> requestLoan(
            @Valid @RequestBody LoanRequestDto requestDto,
            Authentication authentication,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();
        LoanDisbursement loan = lendingService.requestLoan(authentication.getName(), requestDto, clientIp);
        return ResponseEntity.ok(LoanResponse.from(loan));
    }

    @GetMapping("/loans")
    public ResponseEntity<List<LoanResponse>> getMyLoans(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(lendingService.getLoansPage(authentication.getName(),
                Paging.of(page, size, Sort.by(Sort.Order.desc("disbursedAt"), Sort.Order.desc("id")))));
    }

    @PostMapping("/payments/checkout-session")
    public ResponseEntity<CheckoutSessionResponse> createCheckoutSession(
            @Valid @RequestBody PaymentRequestDto paymentDto,
            Authentication authentication) {
        return ResponseEntity.ok(paymentGatewayService.createCheckoutSession(authentication.getName(), paymentDto));
    }

    @GetMapping("/loans/payments")
    public ResponseEntity<List<PaymentTransactionResponse>> getPaymentHistory(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(lendingService.getPaymentHistoryPage(authentication.getName(),
                Paging.of(page, size, Sort.by(Sort.Order.desc("paidAt"), Sort.Order.desc("id")))));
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
    public ResponseEntity<List<NotificationResponse>> getNotifications(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        User user = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return Paging.ok(emailNotificationService.getUserNotificationsPage(user.getId(),
                Paging.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")))));
    }
}
