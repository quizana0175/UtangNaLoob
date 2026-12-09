package com.utangnaloob.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Runs notification delivery (email/SMS calls to external providers) on a small background pool after the
 * current database transaction commits. A loan or payment is therefore saved and answered right away even
 * when Resend or Twilio is slow or down, and nothing is sent for a transaction that rolls back.
 */
@Component
public class AfterCommitDispatcher {

    private static final Logger logger = LoggerFactory.getLogger(AfterCommitDispatcher.class);

    private final ThreadPoolTaskExecutor executor;
    private final boolean asyncEnabled;

    public AfterCommitDispatcher(@Value("${notifications.async.enabled:true}") boolean asyncEnabled) {
        this.asyncEnabled = asyncEnabled;
        this.executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("notify-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        // Queue full: deliver on the caller's thread rather than drop the notification.
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        executor.initialize();
    }

    /** True when the caller is inside a transaction, so delivery can be deferred until after it commits. */
    public boolean canDefer() {
        return asyncEnabled && TransactionSynchronizationManager.isSynchronizationActive();
    }

    /** Runs task on the background pool after the current transaction commits. Call only when canDefer() is true. */
    public void afterCommit(String description, Runnable task) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                executor.execute(() -> {
                    try {
                        task.run();
                    } catch (RuntimeException e) {
                        logger.error("Background delivery failed ({}): {}", description, e.toString());
                    }
                });
            }
        });
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
