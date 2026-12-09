package com.utangnaloob.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.utangnaloob.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findTop50ByOrderByTimestampDesc();
    List<AuditLog> findByPerformedByOrderByTimestampDesc(String performedBy);
    List<AuditLog> findByActionOrderByTimestampDesc(String action);
    Page<AuditLog> findByAction(String action, Pageable pageable);
}
