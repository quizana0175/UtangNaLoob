package com.utangnaloob.repository;

import java.time.LocalDateTime;
import com.utangnaloob.entity.CheckoutSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CheckoutSessionRepository extends JpaRepository<CheckoutSession, Long> {
    Optional<CheckoutSession> findBySessionId(String sessionId);

    /** An open checkout for the same installment, reused so a double click does not start a second payment. */
    Optional<CheckoutSession> findFirstByUserIdAndLoanIdAndInstallmentIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
            Long userId, Long loanId, Long installmentId, String status, LocalDateTime now);

    /** A borrower's recent gateway checkouts still waiting for confirmation, checked against the gateway directly. */
    List<CheckoutSession> findByUserIdAndProviderAndStatusAndCreatedAtAfter(
            Long userId, String provider, String status, LocalDateTime after);
}
