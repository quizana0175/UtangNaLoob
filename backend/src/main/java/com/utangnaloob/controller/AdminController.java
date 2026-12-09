package com.utangnaloob.controller;

import com.utangnaloob.dto.ParameterUpdateRequest;
import com.utangnaloob.util.Paging;
import org.springframework.data.domain.Sort;
import com.utangnaloob.dto.*;
import com.utangnaloob.service.AdminService;
import com.utangnaloob.service.AuditLogService;
import com.utangnaloob.service.UserService;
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
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    @Autowired
    private AdminService adminService;

    @Autowired
    private UserService userService;

    @Autowired
    private AuditLogService auditLogService;

    @GetMapping("/metrics")
    public ResponseEntity<Map<String, Object>> getPortfolioMetrics() {
        return ResponseEntity.ok(adminService.getPortfolioMetrics());
    }

    @GetMapping("/users")
    public ResponseEntity<List<UserDto>> getAllUsers(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(userService.getUsersPage(Paging.of(page, size, Sort.by("id"))));
    }

    @PutMapping("/users/{userId}/roles")
    public ResponseEntity<UserDto> updateUserRoles(
            @PathVariable Long userId,
            @Valid @RequestBody RoleUpdateRequest request,
            Authentication authentication,
            HttpServletRequest servletRequest) {
        String clientIp = servletRequest.getRemoteAddr();
        UserDto updated = userService.updateUserRoles(userId, request, authentication.getName(), clientIp);
        return ResponseEntity.ok(updated);
    }

    @PatchMapping("/users/{userId}/toggle-status")
    public ResponseEntity<UserDto> toggleUserStatus(
            @PathVariable Long userId,
            Authentication authentication,
            HttpServletRequest servletRequest) {
        String clientIp = servletRequest.getRemoteAddr();
        UserDto updated = userService.toggleUserStatus(userId, authentication.getName(), clientIp);
        return ResponseEntity.ok(updated);
    }

    @GetMapping("/parameters")
    public ResponseEntity<List<SystemParameterDto>> getSystemParameters() {
        return ResponseEntity.ok(adminService.getAllSystemParameters());
    }

    @PutMapping("/parameters/{paramKey}")
    public ResponseEntity<SystemParameterDto> updateParameter(
            @PathVariable String paramKey,
            @Valid @RequestBody ParameterUpdateRequest body,
            Authentication authentication,
            HttpServletRequest servletRequest) {
        String newValue = body.getParamValue();
        String clientIp = servletRequest.getRemoteAddr();
        SystemParameterDto updated = adminService.updateParameter(paramKey, newValue, authentication.getName(), clientIp);
        return ResponseEntity.ok(updated);
    }

    @GetMapping("/audit-logs")
    public ResponseEntity<List<AuditLogDto>> getAuditLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return Paging.ok(auditLogService.getLogsPage(
                Paging.of(page, size, Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id")))));
    }
}
