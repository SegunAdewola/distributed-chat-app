package com.chatflow.server.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe circuit breaker protecting the RabbitMQ publish path.
 *
 * <p>State machine:
 * <pre>
 *   CLOSED ──(N consecutive failures)──► OPEN ──(recoveryTimeoutMs elapsed)──► HALF_OPEN
 *     ▲                                                                              │
 *     └────────────────(probe succeeds)────────────────────────────────────────────┘
 *                                        OPEN ◄──(probe fails)──────────────────────┘
 * </pre>
 *
 * <p>Singleton {@code @Component}: the failure counter must be shared across all
 * WebSocket handler threads. A per-publisher instance would multiply the threshold
 * by thread count before tripping.
 */
@Component
public class PublisherCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(PublisherCircuitBreaker.class);

    @Value("${circuit.breaker.failure.threshold:5}")
    private int failureThreshold;

    @Value("${circuit.breaker.recovery.timeout.ms:10000}")
    private long recoveryTimeoutMs;

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final AtomicReference<State> state        = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger          failureCount  = new AtomicInteger(0);
    private volatile long                openedAt      = 0L;

    @FunctionalInterface
    public interface PublishAction {
        void execute() throws Exception;
    }

    /**
     * Execute a publish action through the circuit breaker.
     *
     * @param action The publish operation to attempt.
     * @throws PublishException if the breaker is OPEN (fast-fail) or the action throws.
     */
    public void call(PublishAction action) throws PublishException {
        State current = state.get();

        if (current == State.OPEN) {
            boolean elapsed = System.currentTimeMillis() - openedAt >= recoveryTimeoutMs;
            if (!elapsed) {
                throw new PublishException(
                        "Circuit breaker OPEN fast-failing. Failures: " + failureCount.get()
                        + ", recovering in " + remainingRecoveryMs() + "ms");
            }
            if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                log.info("CircuitBreaker: OPEN → HALF_OPEN (probe attempt)");
            }
        }

        try {
            action.execute();
            onSuccess();
        } catch (Exception e) {
            onFailure();
            throw new PublishException("Publish failed: " + e.getMessage(), e);
        }
    }

    public State getState()        { return state.get(); }
    public int   getFailureCount() { return failureCount.get(); }

    private void onSuccess() {
        if (state.get() == State.HALF_OPEN) {
            state.set(State.CLOSED);
            failureCount.set(0);
            log.info("CircuitBreaker: HALF_OPEN → CLOSED (probe succeeded)");
        } else {
            failureCount.set(0);
        }
    }

    private void onFailure() {
        if (state.get() == State.HALF_OPEN) {
            openedAt = System.currentTimeMillis();
            state.set(State.OPEN);
            log.warn("CircuitBreaker: HALF_OPEN → OPEN (probe failed)");
            return;
        }
        int failures = failureCount.incrementAndGet();
        log.warn("CircuitBreaker: failure {}/{}", failures, failureThreshold);
        if (failures >= failureThreshold && state.compareAndSet(State.CLOSED, State.OPEN)) {
            openedAt = System.currentTimeMillis();
            log.error("CircuitBreaker: CLOSED → OPEN after {} failures", failures);
        }
    }

    private long remainingRecoveryMs() {
        return Math.max(0, recoveryTimeoutMs - (System.currentTimeMillis() - openedAt));
    }
}
