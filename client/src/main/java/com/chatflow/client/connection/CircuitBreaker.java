package com.chatflow.client.connection;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-connection circuit breaker.
 *
 * <p>Unlike the server-side {@code PublisherCircuitBreaker} (which is a shared singleton),
 * this one is per-{@link PooledWebSocketClient} it tracks failures on a single
 * WebSocket connection and opens only that connection's circuit, not the entire pool.
 */
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private static final int  FAILURE_THRESHOLD  = 10;
    private static final int  SUCCESS_THRESHOLD  = 2;
    private static final long COOLDOWN_PERIOD_MS = 5_000;

    private final AtomicReference<State> state         = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger          failureCount   = new AtomicInteger(0);
    private final AtomicInteger          successCount   = new AtomicInteger(0);
    private final AtomicLong             lastFailureTime = new AtomicLong(0);

    public boolean allowRequest() {
        State s = state.get();
        if (s == State.CLOSED || s == State.HALF_OPEN) return true;
        // OPEN check cooldown
        if (System.currentTimeMillis() - lastFailureTime.get() >= COOLDOWN_PERIOD_MS) {
            if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                successCount.set(0);
                failureCount.set(0);
            }
            return true;
        }
        return false;
    }

    public void recordSuccess() {
        State s = state.get();
        if (s == State.HALF_OPEN && successCount.incrementAndGet() >= SUCCESS_THRESHOLD) {
            state.set(State.CLOSED);
            failureCount.set(0);
            successCount.set(0);
        } else if (s == State.CLOSED) {
            failureCount.set(0);
        }
    }

    public void recordFailure() {
        lastFailureTime.set(System.currentTimeMillis());
        State s = state.get();
        if (s == State.HALF_OPEN) {
            state.set(State.OPEN);
            successCount.set(0);
        } else if (s == State.CLOSED && failureCount.incrementAndGet() >= FAILURE_THRESHOLD) {
            state.set(State.OPEN);
        }
    }

    public State getState() { return state.get(); }
}
