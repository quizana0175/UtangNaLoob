package com.utangnaloob.controller;

import com.utangnaloob.util.Paging;
import org.springframework.data.domain.Sort;
import com.utangnaloob.dto.AuditLogDto;
import com.utangnaloob.dto.CreditLimitOverrideDto;
import com.utangnaloob.dto.KycReviewDto;
import com.utangnaloob.dto.MessageResponse;
import com.utangnaloob.dto.UserProfileResponse;
import com.utangnaloob.service.AuditLogService;
import com.utangnaloob.service.DelinquencyService;
import com.utangnaloob.service.KycService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/underwriter")
@PreAuthorize("hasRole('UNDERWRITER') or hasRole('ADMIN')")
public class UnderwriterController {

    @Autowired
    private KycService kycService;

    @Autowired
    private DelinquencyService delinquencyService;

    @Autowired
    private AuditLogService auditLogService;

    @GetMapping("/queue")
    public ResponseEntity<List<UserProfileResponse>> getPendingKycQueue(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(Paging.slice(kycService.getPendingKycQueue(), Paging.of(page, size, Sort.unsorted())));
    }

    @PostMapping("/review/{userId}")
    public ResponseEntity<MessageResponse> reviewKyc(
            @PathVariable Long userId,
            @Valid @RequestBody KycReviewDto reviewDto,
            Authentication authentication,
            HttpServletRequest request) {
        String clientIp = request.getRemoteAddr();
        MessageResponse response = kycService.reviewKyc(userId, reviewDto, authentication.getName(), clientIp);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/delinquencies")
    public ResponseEntity<List<Map<String, Object>>> getDelinquentAccounts(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(Paging.slice(delinquencyService.getDelinquentAccounts(), Paging.of(page, size, Sort.unsorted())));
    }

    @GetMapping("/penalty-logs")
    public ResponseEntity<List<AuditLogDto>> getPenaltyLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(auditLogService.getLogsByActionPage("PENALTY_APPLIED",
                Paging.of(page, size, Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id")))));
    }

    @PostMapping("/delinquencies/run-check")
    public ResponseEntity<Map<String, Object>> runDelinquencyCheck() {
        return ResponseEntity.ok(delinquencyService.evaluateOverdueAndPenalties());
    }

    @GetMapping("/borrowers")
    public ResponseEntity<List<UserProfileResponse>> getVerifiedBorrowers(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(Paging.slice(kycService.getVerifiedBorrowers(), Paging.of(page, size, Sort.unsorted())));
    }

    @PostMapping("/credit-limit/{userId}")
    public ResponseEntity<MessageResponse> overrideCreditLimit(
            @PathVariable Long userId,
            @Valid @RequestBody CreditLimitOverrideDto overrideDto,
            Authentication authentication,
            HttpServletRequest request) {
        return ResponseEntity.ok(kycService.overrideCreditLimit(
                userId, overrideDto, authentication.getName(), request.getRemoteAddr()));
    }

    @PostMapping("/reminders/dispatch")
    public ResponseEntity<Map<String, Object>> dispatchReminders() {
        int sent = delinquencyService.dispatchDueDateReminders();
        return ResponseEntity.ok(Map.of("remindersDispatched", sent));
    }
}
