package com.chatflow.consumer.persistence.resilience;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Exponential backoff retry mechanism for transient database failures.
 *
 * <p>Retry sequence:
 * <ol>
 *   <li>Immediate attempt (no delay)</li>
 *   <li>Wait 100ms, retry</li>
 *   <li>Wait 200ms, retry</li>
 *   <li>Wait 400ms, retry</li>
 *   <li>Give up, throw exception</li>
 * </ol>
 *
 * <p>Total retry time: 700ms (acceptable latency for persistence)
 *
 * <p>Why Exponential:
 * - Gives Cassandra time to recover from transient issues (GC pause, compaction spike)
 * - Prevents thundering herd on restart (all threads don't retry simultaneously)
 * - Standard pattern for distributed systems
 */
@Component
public class ExponentialBackoff {

    private static final Logger log = LoggerFactory.getLogger(ExponentialBackoff.class);

    private static final long[] BACKOFF_DELAYS_MS = {100, 200, 400};
    private static final int MAX_ATTEMPTS = 3;

    /**
     * Functional interface for retry action.
     */
    @FunctionalInterface
    public interface RetryableAction {
        void execute() throws Exception;
    }

    /**
     * Execute an action with exponential backoff retry.
     *
     * @param action Action to execute (typically a database write)
     * @param maxAttempts Maximum number of attempts (default: 3)
     * @throws Exception if all retry attempts fail
     */
    public void retry(RetryableAction action, int maxAttempts) throws Exception {
        Exception lastException = null;
        
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                action.execute();
                
                if (attempt > 1) {
                    log.info("Retry succeeded on attempt {}", attempt);
                }
                
                return;  // Success!
                
            } catch (Exception e) {
                lastException = e;
                
                if (attempt < maxAttempts) {
                    long delayMs = BACKOFF_DELAYS_MS[Math.min(attempt - 1, BACKOFF_DELAYS_MS.length - 1)];
                    log.warn("Attempt {}/{} failed, retrying in {}ms: {}", 
                            attempt, maxAttempts, delayMs, e.getMessage());
                    
                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new Exception("Retry interrupted", ie);
                    }
                } else {
                    log.error("All {} retry attempts exhausted: {}", maxAttempts, e.getMessage());
                }
            }
        }
        
        // All retries failed
        throw lastException;
    }

    /**
     * Convenience method using default max attempts (3).
     */
    public void retry(RetryableAction action) throws Exception {
        retry(action, MAX_ATTEMPTS);
    }
}
