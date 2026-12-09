package com.utangnaloob.service;

import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.config.JwtUtils;
import com.utangnaloob.config.UserDetailsImpl;
import com.utangnaloob.dto.AuthResponse;
import com.utangnaloob.dto.ChangePasswordRequest;
import com.utangnaloob.dto.ForgotPasswordRequest;
import com.utangnaloob.dto.ForgotPasswordResponse;
import com.utangnaloob.dto.LoginRequest;
import com.utangnaloob.dto.MessageResponse;
import com.utangnaloob.dto.RegisterRequest;
import com.utangnaloob.dto.ResetPasswordRequest;
import com.utangnaloob.entity.*;
import com.utangnaloob.repository.CreditLineRepository;
import com.utangnaloob.repository.KycProfileRepository;
import com.utangnaloob.repository.PasswordResetTokenRepository;
import com.utangnaloob.repository.RefreshTokenRepository;
import com.utangnaloob.repository.RoleRepository;
import com.utangnaloob.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AuthService {

    @Autowired
    private AuthenticationManager authenticationManager;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordEncoder encoder;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private EmailNotificationService emailNotificationService;

    @Autowired
    private TwilioSmsService twilioSmsService;

    private static final Logger logger = LoggerFactory.getLogger(AuthService.class);

    /**
     * Local development only. When true and email is not configured, the reset token is returned
     * in the API response instead of being emailed. Never enable this on a shared or deployed server:
     * it lets anyone reset any account's password.
     */
    @Value("${utangnaloob.app.exposeResetTokenForDev:false}")
    private boolean exposeResetTokenForDev;

    @Transactional
    public ResponseEntity<?> registerUser(RegisterRequest registerRequest, String ipAddress) {
        if (userRepository.existsByEmail(registerRequest.getEmail())) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: An account with email '" + registerRequest.getEmail() + "' already exists! Please log in or use a different email.", false));
        }

        // Create new user entity with securely hashed password
        User user = new User(
                registerRequest.getFirstName().trim(),
                registerRequest.getLastName().trim(),
                registerRequest.getEmail().trim().toLowerCase(),
                encoder.encode(registerRequest.getPassword()),
                registerRequest.getPhoneNumber(),
                registerRequest.getDateOfBirth(),
                registerRequest.getAddress(),
                registerRequest.getEmploymentStatus(),
                registerRequest.getMonthlyIncome()
        );

        // All public registrations strictly create standard consumer accounts (ROLE_BORROWER)
        Role borrowerRole = roleRepository.findByName(ERole.ROLE_BORROWER)
                .orElseThrow(() -> new RuntimeException("Error: Default ROLE_BORROWER is not initialized in the database."));
        Set<Role> roles = new HashSet<>();
        roles.add(borrowerRole);

        user.setRoles(roles);
        User savedUser = userRepository.save(user);

        // Initialize empty KYC Profile and Credit Line for borrower
        boolean isBorrower = roles.stream().anyMatch(r -> r.getName() == ERole.ROLE_BORROWER);
        if (isBorrower) {
            KycProfile kycProfile = new KycProfile(savedUser);
            kycProfileRepository.save(kycProfile);

            CreditLine creditLine = new CreditLine(savedUser, BigDecimal.ZERO);
            creditLineRepository.save(creditLine);
        }

        auditLogService.log(
                "USER_REGISTERED",
                savedUser.getEmail(),
                savedUser.getEmail(),
                "New user registered with roles: " + roles.stream().map(r -> r.getName().name()).collect(Collectors.joining(", ")),
                ipAddress
        );

        return ResponseEntity.ok(new MessageResponse("User account created successfully! You can now log in.", true));
    }

    @Transactional
    public ResponseEntity<?> authenticateUser(LoginRequest loginRequest, String ipAddress) {
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                        loginRequest.getEmail().trim().toLowerCase(),
                        loginRequest.getPassword()
                )
        );

        SecurityContextHolder.getContext().setAuthentication(authentication);
        String jwt = jwtUtils.generateJwtToken(authentication);

        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        List<String> roles = userDetails.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toList());

        User user = userRepository.findByEmail(userDetails.getUsername()).orElse(null);
        String refreshTokenStr = null;
        if (user != null) {
            refreshTokenRepository.deleteByUser(user);
            refreshTokenStr = UUID.randomUUID().toString();
            refreshTokenRepository.save(new RefreshToken(refreshTokenStr, user, 7));
        }

        auditLogService.log(
                "USER_LOGIN",
                userDetails.getUsername(),
                userDetails.getUsername(),
                "Successful login authentication",
                ipAddress
        );

        return ResponseEntity.ok(new AuthResponse(
                jwt,
                refreshTokenStr,
                userDetails.getId(),
                userDetails.getUsername(),
                userDetails.getFirstName(),
                userDetails.getLastName(),
                userDetails.getAccountStatus(),
                roles
        ));
    }

    @Transactional
    public ResponseEntity<?> refreshAccessToken(String refreshTokenStr, String ipAddress) {
        if (refreshTokenStr == null || refreshTokenStr.isBlank()) {
            return ResponseEntity.badRequest().body(new MessageResponse("Refresh token is required.", false));
        }

        Optional<RefreshToken> rtOpt = refreshTokenRepository.findByToken(refreshTokenStr.trim());
        if (rtOpt.isEmpty()) {
            return ResponseEntity.status(401).body(new MessageResponse("Invalid refresh token.", false));
        }

        RefreshToken rt = rtOpt.get();
        if (rt.isRevoked() || rt.isExpired()) {
            return ResponseEntity.status(401).body(new MessageResponse("Refresh token is expired or revoked. Please sign in again.", false));
        }

        User user = rt.getUser();
        if ("LOCKED".equalsIgnoreCase(user.getAccountStatus())) {
            refreshTokenRepository.deleteByUser(user);
            return ResponseEntity.status(401).body(new MessageResponse("This account is deactivated. Please contact support.", false));
        }
        String newAccessToken = jwtUtils.generateTokenFromEmail(user.getEmail());
        List<String> roles = user.getRoles().stream()
                .map(r -> r.getName().name())
                .collect(Collectors.toList());

        return ResponseEntity.ok(new AuthResponse(
                newAccessToken,
                rt.getToken(),
                user.getId(),
                user.getEmail(),
                user.getFirstName(),
                user.getLastName(),
                user.getAccountStatus(),
                roles
        ));
    }

    @Transactional
    public ResponseEntity<?> logoutUser(String email, String ipAddress) {
        if (email != null) {
            userRepository.findByEmail(email).ifPresent(u -> refreshTokenRepository.deleteByUser(u));
        }
        SecurityContextHolder.clearContext();
        auditLogService.log(
                "USER_LOGOUT",
                email != null ? email : "Anonymous",
                email,
                "User logged out successfully and session terminated",
                ipAddress
        );
        return ResponseEntity.ok(new MessageResponse("User session terminated successfully.", true));
    }

    @Transactional
    public ResponseEntity<?> forgotPassword(ForgotPasswordRequest request, String ipAddress) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        int expiryMinutes = 15;

        boolean emailAvailable = emailNotificationService.isConfigured();
        boolean smsAvailable = twilioSmsService.isConfigured();

        // Check the delivery setup before looking the user up, so the response never reveals
        // whether an email address is registered.
        if (!emailAvailable && !smsAvailable && !exposeResetTokenForDev) {
            logger.error("Password reset requested but neither email (RESEND_API_KEY or BREVO_API_KEY) nor SMS (TWILIO_*) is configured.");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new MessageResponse(
                    "Password reset is not available right now. Please contact support.", false));
        }

        // Same answer whether or not the account exists (prevents email enumeration).
        // It depends only on which channels are configured, never on the account.
        String channels = emailAvailable && smsAvailable
                ? "a password reset link to it, and a reset code by SMS to the mobile number on file"
                : emailAvailable ? "a password reset link to it" : "a reset code by SMS to the mobile number on file";
        String genericMessage = "If an account exists for " + request.getEmail().trim()
                + ", we've sent " + channels + ". It expires in " + expiryMinutes + " minutes."
                + (emailAvailable ? " Check your spam or promotions folder if you don't see the email." : "");

        Optional<User> userOpt = userRepository.findByEmail(cleanEmail);
        if (userOpt.isEmpty()) {
            auditLogService.log("PASSWORD_RESET_UNKNOWN_EMAIL", cleanEmail, cleanEmail,
                    "Password reset requested for an email with no account", ipAddress);
            return ResponseEntity.ok(new ForgotPasswordResponse(true, genericMessage, null, expiryMinutes, true));
        }

        User user = userOpt.get();

        // Invalidate or remove existing active tokens for this user
        passwordResetTokenRepository.deleteByUser(user);

        // Generate a cryptographically secure, expiring single-use reset token
        String token = UUID.randomUUID().toString();
        PasswordResetToken resetToken = new PasswordResetToken(token, user, expiryMinutes);
        passwordResetTokenRepository.save(resetToken);

        if (!emailAvailable && !smsAvailable) {
            // Local development only (utangnaloob.app.exposeResetTokenForDev=true): show the token on screen.
            auditLogService.log("PASSWORD_RESET_REQUESTED", user.getEmail(), user.getEmail(),
                    "Email and SMS not configured; reset token returned to client (development mode)", ipAddress);
            return ResponseEntity.ok(new ForgotPasswordResponse(true,
                    "Development mode: email and SMS are not configured, so your reset token is shown below.",
                    token, expiryMinutes, false));
        }

        boolean hasPhone = user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank();
        boolean smsAttempted = smsAvailable && hasPhone;

        boolean emailSent = emailAvailable && emailNotificationService.sendPasswordResetEmail(
                user.getEmail(), user.getFirstName(), token, expiryMinutes);
        boolean smsSent = smsAttempted && twilioSmsService.sendPasswordResetSms(
                user, token, emailNotificationService.buildResetLink(token), expiryMinutes);

        if (emailAvailable) {
            auditLogService.log(emailSent ? "PASSWORD_RESET_EMAIL_SENT" : "PASSWORD_RESET_EMAIL_FAILED",
                    user.getEmail(), user.getEmail(),
                    emailSent ? "Password reset email dispatched via " + emailNotificationService.activeProvider()
                                    + " (valid for " + expiryMinutes + " minutes)"
                              : "Password reset email failed to send; see notification_logs for the error",
                    ipAddress);
        }
        if (smsAttempted) {
            auditLogService.log(smsSent ? "PASSWORD_RESET_SMS_SENT" : "PASSWORD_RESET_SMS_FAILED",
                    user.getEmail(), user.getEmail(),
                    smsSent ? "Password reset code sent by SMS via Twilio (valid for " + expiryMinutes + " minutes)"
                            : "Password reset SMS failed to send; see notification_logs for the error",
                    ipAddress);
        }

        if (!emailSent && !smsSent) {
            // Don't leave a usable token behind that the user never received.
            passwordResetTokenRepository.deleteByUser(user);
            if (!emailAvailable && !smsAttempted) {
                // SMS is the only channel and this account has no mobile number. Answer like any other
                // request so the response doesn't reveal that the account exists.
                auditLogService.log("PASSWORD_RESET_NO_CHANNEL", user.getEmail(), user.getEmail(),
                        "Password reset requested, but only SMS is configured and the account has no mobile number", ipAddress);
                return ResponseEntity.ok(new ForgotPasswordResponse(true, genericMessage, null, expiryMinutes, true));
            }
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new MessageResponse(
                    "We couldn't send the reset link just now. Please try again in a few minutes.", false));
        }

        return ResponseEntity.ok(new ForgotPasswordResponse(true, genericMessage, null, expiryMinutes, true));
    }

    @Transactional
    public ResponseEntity<?> resetPassword(ResetPasswordRequest request, String ipAddress) {
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: New password and confirmation password do not match.", false));
        }

        Optional<PasswordResetToken> tokenOpt = passwordResetTokenRepository.findByToken(request.getToken().trim());
        if (tokenOpt.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: Invalid or unrecognized password reset token.", false));
        }

        PasswordResetToken resetToken = tokenOpt.get();

        if (resetToken.isUsed()) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: This password reset token has already been used. Please request a new one.", false));
        }

        if (resetToken.isExpired()) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: This password reset token has expired. Tokens are valid for 15 minutes. Please request a new one.", false));
        }

        User user = resetToken.getUser();

        // Securely hash the new password using BCrypt
        user.setPassword(encoder.encode(request.getNewPassword()));
        userRepository.save(user);

        // Invalidate the token immediately so it cannot be reused (single-use token)
        resetToken.setUsed(true);
        passwordResetTokenRepository.save(resetToken);

        auditLogService.log(
                "PASSWORD_RESET_COMPLETED",
                user.getEmail(),
                user.getEmail(),
                "Password was successfully reset using single-use verification token",
                ipAddress
        );

        return ResponseEntity.ok(new MessageResponse("Your password has been reset successfully! You can now log in with your new password.", true));
    }

    @Transactional
    public ResponseEntity<?> changePassword(String email, ChangePasswordRequest request, String ipAddress) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + email));

        // 1. Verify current password
        if (!encoder.matches(request.getCurrentPassword(), user.getPassword())) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: The current password you entered is incorrect.", false));
        }

        // 2. Validate new password and confirmation match
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: New password and confirmation password do not match.", false));
        }

        // 3. Prevent reusing the exact same password
        if (encoder.matches(request.getNewPassword(), user.getPassword())) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse("Error: New password cannot be identical to your current password. Please choose a different password.", false));
        }

        // 4. Securely hash and update
        user.setPassword(encoder.encode(request.getNewPassword()));
        userRepository.save(user);

        auditLogService.log(
                "PASSWORD_CHANGED",
                user.getEmail(),
                user.getEmail(),
                "Authenticated user updated their account password",
                ipAddress
        );

        return ResponseEntity.ok(new MessageResponse("Your password has been changed successfully. Your previous password can no longer be used for authentication.", true));
    }
}
