package com.chatflow.consumer.persistence.resilience;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Circuit breaker pattern for database write operations.
 *
 * <p>State machine:
 * <pre>
 * CLOSED (normal) → [5 consecutive failures] → OPEN (fail fast)
 *                                                  ↓
 *                                            [30s timeout]
 *                                                  ↓
 *                                             HALF_OPEN (probe)
 *                                              ↙        ↘
 *                                    [success]          [failure]
 *                                        ↓                  ↓
 *                                     CLOSED              OPEN
 * </pre>
 *
 * <p>When OPEN: All write attempts fail immediately with {@link CircuitBreakerOpenException}.
 * This prevents cascading failures and gives Cassandra time to recover.
 *
 * <p>Thread-safe: All state updates use atomic operations.
 */
@Component
public class DatabaseCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(DatabaseCircuitBreaker.class);

    public enum State {
        CLOSED,      // Normal operation
        OPEN,        // Failing fast, no DB calls
        HALF_OPEN    // Testing recovery with probe
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger failureCount = new AtomicInteger(0);
    private final AtomicLong lastFailureTime = new AtomicLong(0);

    private static final int FAILURE_THRESHOLD = 5;
    private static final long RECOVERY_TIMEOUT_MS = 30_000;  // 30 seconds

    /**
     * Functional interface for circuit breaker action.
     */
    @FunctionalInterface
    public interface Action {
        void execute() throws Exception;
    }

    /**
     * Exception thrown when circuit breaker is OPEN.
     */
    public static class CircuitBreakerOpenException extends Exception {
        public CircuitBreakerOpenException(String message) {
            super(message);
        }
    }

    /**
     * Execute an action through the circuit breaker.
     *
     * @param action Database write operation to protect
     * @throws CircuitBreakerOpenException if circuit breaker is OPEN
     * @throws Exception if action fails (and breaker is CLOSED or HALF_OPEN)
     */
    public void execute(Action action) throws Exception {
        State currentState = checkAndUpdateState();
        
        if (currentState == State.OPEN) {
            throw new CircuitBreakerOpenException(
                    "Database circuit breaker is OPEN - writes are failing fast");
        }
        
        try {
            action.execute();
            onSuccess();
        } catch (Exception e) {
            onFailure();
            throw e;
        }
    }

    /**
     * Called when action succeeds.
     * Resets failure count and transitions HALF_OPEN → CLOSED.
     */
    private void onSuccess() {
        int previousFailures = failureCount.getAndSet(0);
        State previousState = state.get();
        
        if (previousState == State.HALF_OPEN) {
            state.set(State.CLOSED);
            log.info("Circuit breaker recovered: HALF_OPEN → CLOSED (after {} failures)",
                    previousFailures);
        }
    }

    /**
     * Called when action fails.
     * Increments failure count and may trip breaker: CLOSED → OPEN.
     */
    private void onFailure() {
        lastFailureTime.set(System.currentTimeMillis());
        int failures = failureCount.incrementAndGet();
        
        State currentState = state.get();
        
        if (failures >= FAILURE_THRESHOLD && currentState == State.CLOSED) {
            state.set(State.OPEN);
            log.error("Circuit breaker tripped: CLOSED → OPEN ({} consecutive failures)", failures);
        } else if (currentState == State.HALF_OPEN) {
            state.set(State.OPEN);
            log.warn("Circuit breaker probe failed: HALF_OPEN → OPEN");
        }
    }

    /**
     * Check if recovery timeout has elapsed and transition OPEN → HALF_OPEN if so.
     *
     * @return Current state after any transitions
     */
    private State checkAndUpdateState() {
        State current = state.get();
        
        if (current == State.OPEN) {
            long elapsed = System.currentTimeMillis() - lastFailureTime.get();
            
            if (elapsed >= RECOVERY_TIMEOUT_MS) {
                if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                    log.info("Circuit breaker attempting recovery: OPEN → HALF_OPEN ({}ms elapsed)",
                            elapsed);
                    return State.HALF_OPEN;
                }
            }
        }
        
        return current;
    }

    /**
     * Get current circuit breaker state for monitoring/health checks.
     */
    public Map<String, Object> getStateInfo() {
        Map<String, Object> info = new HashMap<>();
        info.put("state", state.get().toString());
        info.put("failureCount", failureCount.get());
        
        long lastFailure = lastFailureTime.get();
        info.put("lastFailureTime", lastFailure > 0 ? lastFailure : null);
        
        if (state.get() == State.OPEN) {
            long elapsed = System.currentTimeMillis() - lastFailure;
            long remaining = Math.max(0, RECOVERY_TIMEOUT_MS - elapsed);
            info.put("recoveryTimeRemainingMs", remaining);
        }
        
        return info;
    }

    /**
     * Get current state (for logging).
     */
    public State getState() {
        return state.get();
    }

    /**
     * Manual reset (for testing/debugging only).
     */
    public void reset() {
        state.set(State.CLOSED);
        failureCount.set(0);
        lastFailureTime.set(0);
        log.warn("Circuit breaker manually reset to CLOSED");
    }
}
