package com.utangnaloob.service;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.utangnaloob.dto.AuditLogDto;
import com.utangnaloob.entity.AuditLog;
import com.utangnaloob.repository.AuditLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class AuditLogService {

    @Autowired
    private AuditLogRepository auditLogRepository;

    public void log(String action, String performedBy, String targetUser, String details, String ipAddress) {
        AuditLog auditLog = new AuditLog(action, performedBy, targetUser, details, ipAddress);
        auditLogRepository.save(auditLog);
    }

    public void logChange(String action, String performedBy, String targetUser, String details,
                          String priorValue, String newValue, String affectedEntity, String ipAddress) {
        AuditLog auditLog = new AuditLog(action, performedBy, targetUser, details, priorValue, newValue, affectedEntity, ipAddress);
        auditLogRepository.save(auditLog);
    }

    public List<AuditLogDto> getRecentLogs() {
        return auditLogRepository.findTop50ByOrderByTimestampDesc().stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    public List<AuditLogDto> getLogsByAction(String action) {
        return auditLogRepository.findByActionOrderByTimestampDesc(action).stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    public Page<AuditLogDto> getLogsPage(Pageable pageable) {
        return auditLogRepository.findAll(pageable).map(this::toDto);
    }

    public Page<AuditLogDto> getLogsByActionPage(String action, Pageable pageable) {
        return auditLogRepository.findByAction(action, pageable).map(this::toDto);
    }

    private AuditLogDto toDto(AuditLog log) {
        return new AuditLogDto(
                log.getId(),
                log.getAction(),
                log.getPerformedBy(),
                log.getTargetUser(),
                log.getDetails(),
                log.getPriorValue(),
                log.getNewValue(),
                log.getAffectedEntity(),
                log.getIpAddress(),
                log.getTimestamp()
        );
    }
}
