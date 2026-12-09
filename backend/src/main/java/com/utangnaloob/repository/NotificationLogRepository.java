package com.utangnaloob.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.utangnaloob.entity.NotificationLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {
    List<NotificationLog> findByUserIdOrderByCreatedAtDesc(Long userId);
    Page<NotificationLog> findByUserId(Long userId, Pageable pageable);
    List<NotificationLog> findByDispatchStatusAndRetryCountLessThanOrderByCreatedAtAsc(String dispatchStatus, int maxRetries);
    List<NotificationLog> findTop50ByOrderByCreatedAtDesc();
}
