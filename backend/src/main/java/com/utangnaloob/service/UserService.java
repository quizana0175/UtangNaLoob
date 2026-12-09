package com.utangnaloob.service;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.utangnaloob.exception.ResourceNotFoundException;
import com.utangnaloob.repository.RefreshTokenRepository;
import com.utangnaloob.dto.RoleUpdateRequest;
import com.utangnaloob.dto.UpdateProfileRequest;
import com.utangnaloob.dto.UserDto;
import com.utangnaloob.dto.UserProfileResponse;
import com.utangnaloob.entity.*;
import com.utangnaloob.repository.CreditLineRepository;
import com.utangnaloob.repository.KycProfileRepository;
import com.utangnaloob.repository.RoleRepository;
import com.utangnaloob.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class UserService {

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private KycProfileRepository kycProfileRepository;

    @Autowired
    private CreditLineRepository creditLineRepository;

    @Autowired
    private AuditLogService auditLogService;

    public UserProfileResponse getUserProfileByEmail(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + email));

        UserProfileResponse response = new UserProfileResponse();
        response.setId(user.getId());
        response.setFirstName(user.getFirstName());
        response.setLastName(user.getLastName());
        response.setEmail(user.getEmail());
        response.setPhoneNumber(user.getPhoneNumber());
        response.setDateOfBirth(user.getDateOfBirth());
        response.setAddress(user.getAddress());
        response.setEmploymentStatus(user.getEmploymentStatus());
        response.setMonthlyIncome(user.getMonthlyIncome());
        response.setAccountStatus(user.getAccountStatus());
        response.setCreatedAt(user.getCreatedAt());
        response.setRoles(user.getRoles().stream()
                .map(r -> r.getName().name())
                .collect(Collectors.toList()));

        // Attach KYC details if present
        Optional<KycProfile> kycOpt = kycProfileRepository.findByUserId(user.getId());
        if (kycOpt.isPresent()) {
            KycProfile kyc = kycOpt.get();
            response.setKycStatus(kyc.getKycStatus());
            response.setIdType(kyc.getIdType());
            response.setIdNumber(kyc.getIdNumber());
            response.setIdDocumentUrl(kyc.getIdDocumentUrl());
            response.setIdDocumentPublicId(kyc.getIdDocumentPublicId());
            response.setProofOfIncomeType(kyc.getProofOfIncomeType());
            response.setProofOfIncomeUrl(kyc.getProofOfIncomeUrl());
            response.setProofOfIncomePublicId(kyc.getProofOfIncomePublicId());
            response.setVerifiedMonthlyIncome(kyc.getVerifiedMonthlyIncome());
            response.setRecommendedCreditLimit(kyc.getRecommendedCreditLimit());
            response.setNotesOrRejectionReason(kyc.getNotesOrRejectionReason());
            response.setSubmittedAt(kyc.getSubmittedAt());
        }

        // Attach Credit Line details if present
        Optional<CreditLine> creditOpt = creditLineRepository.findByUserId(user.getId());
        if (creditOpt.isPresent()) {
            CreditLine credit = creditOpt.get();
            response.setApprovedCreditLimit(credit.getApprovedCreditLimit());
            response.setAvailableBalance(credit.getAvailableBalance());
            response.setDrawnBalance(credit.getDrawnBalance());
            response.setCreditLineStatus(credit.getStatus());
        }

        return response;
    }

    @Transactional
    public UserProfileResponse updateUserProfile(String email, UpdateProfileRequest request, String ipAddress) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + email));

        if (request.getFirstName() != null && !request.getFirstName().trim().isEmpty()) {
            user.setFirstName(request.getFirstName().trim());
        }
        if (request.getLastName() != null && !request.getLastName().trim().isEmpty()) {
            user.setLastName(request.getLastName().trim());
        }
        if (request.getPhoneNumber() != null) {
            user.setPhoneNumber(request.getPhoneNumber().trim());
        }
        if (request.getDateOfBirth() != null) {
            user.setDateOfBirth(request.getDateOfBirth().trim());
        }
        if (request.getAddress() != null) {
            user.setAddress(request.getAddress().trim());
        }
        if (request.getEmploymentStatus() != null) {
            user.setEmploymentStatus(request.getEmploymentStatus().trim());
        }
        if (request.getMonthlyIncome() != null) {
            user.setMonthlyIncome(request.getMonthlyIncome());
        }

        userRepository.save(user);

        auditLogService.log(
                "USER_PROFILE_UPDATED",
                user.getEmail(),
                user.getEmail(),
                "User profile updated successfully by account owner",
                ipAddress
        );

        return getUserProfileByEmail(email);
    }

    public List<UserDto> getAllUsers() {
        return userRepository.findAll().stream().map(this::toUserDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public Page<UserDto> getUsersPage(Pageable pageable) {
        return userRepository.findAll(pageable).map(this::toUserDto);
    }

    private UserDto toUserDto(User u) {
        return new UserDto(
                u.getId(),
                u.getFirstName(),
                u.getLastName(),
                u.getEmail(),
                u.getPhoneNumber(),
                u.getEmploymentStatus(),
                u.getMonthlyIncome(),
                u.getAccountStatus(),
                u.getRoles().stream().map(r -> r.getName().name()).collect(Collectors.toList()),
                u.getCreatedAt()
        );
    }

    @Transactional
    public UserDto updateUserRoles(Long userId, RoleUpdateRequest request, String adminEmail, String ipAddress) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        Set<Role> roles = new HashSet<>();
        for (String roleStr : request.getRoles()) {
            String formattedRole = roleStr.startsWith("ROLE_") ? roleStr : "ROLE_" + roleStr.toUpperCase();
            try {
                ERole eRole = ERole.valueOf(formattedRole);
                Role role = roleRepository.findByName(eRole)
                        .orElseThrow(() -> new IllegalArgumentException("Invalid role specified: " + formattedRole));
                roles.add(role);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid role specified: " + roleStr);
            }
        }

        String priorRoles = user.getRoles().stream().map(r -> r.getName().name()).collect(Collectors.joining(", "));
        user.setRoles(roles);
        User updated = userRepository.save(user);
        String newRoles = roles.stream().map(r -> r.getName().name()).collect(Collectors.joining(", "));

        auditLogService.logChange(
                "ROLE_UPDATED",
                adminEmail,
                user.getEmail(),
                "Roles updated to: " + newRoles,
                priorRoles,
                newRoles,
                "USER",
                ipAddress
        );

        return new UserDto(
                updated.getId(),
                updated.getFirstName(),
                updated.getLastName(),
                updated.getEmail(),
                updated.getPhoneNumber(),
                updated.getEmploymentStatus(),
                updated.getMonthlyIncome(),
                updated.getAccountStatus(),
                updated.getRoles().stream().map(r -> r.getName().name()).collect(Collectors.toList()),
                updated.getCreatedAt()
        );
    }

    @Transactional
    public UserDto toggleUserStatus(Long userId, String adminEmail, String ipAddress) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        String priorStatus = user.getAccountStatus();
        String newStatus = "ACTIVE".equalsIgnoreCase(priorStatus) ? "LOCKED" : "ACTIVE";
        user.setAccountStatus(newStatus);
        User updated = userRepository.save(user);
        if ("LOCKED".equals(newStatus)) {
            // End the user's sessions now: no new access tokens from their refresh token.
            refreshTokenRepository.deleteByUser(user);
        }

        auditLogService.logChange(
                "USER_STATUS_TOGGLED",
                adminEmail,
                user.getEmail(),
                "Account status changed to: " + newStatus,
                priorStatus,
                newStatus,
                "USER",
                ipAddress
        );

        return new UserDto(
                updated.getId(),
                updated.getFirstName(),
                updated.getLastName(),
                updated.getEmail(),
                updated.getPhoneNumber(),
                updated.getEmploymentStatus(),
                updated.getMonthlyIncome(),
                updated.getAccountStatus(),
                updated.getRoles().stream().map(r -> r.getName().name()).collect(Collectors.toList()),
                updated.getCreatedAt()
        );
    }
}
