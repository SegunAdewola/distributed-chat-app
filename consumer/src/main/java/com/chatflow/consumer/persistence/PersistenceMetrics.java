package com.chatflow.consumer.persistence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe metrics tracking for database persistence operations.
 *
 * <p>Tracks write successes, failures, latency distribution (p50, p95, p99),
 * dead letter queue publishes, and circuit breaker trips.
 *
 * <p>All counters use {@link AtomicLong} for lock-free thread safety.
 * Latency samples use a fixed-size ring buffer (O(1) writes, no allocations)
 * instead of a growable list, avoiding the O(n) copy overhead that
 * CopyOnWriteArrayList incurs on every mutation.
 */
@Component
public class PersistenceMetrics {

    private static final Logger log = LoggerFactory.getLogger(PersistenceMetrics.class);

    private final AtomicLong writesSucceeded = new AtomicLong(0);
    private final AtomicLong writesFailed    = new AtomicLong(0);
    private final AtomicLong dlqPublished    = new AtomicLong(0);
    private final AtomicLong cbTrips         = new AtomicLong(0);

    /**
     * Ring buffer for latency samples. Fixed size, O(1) writes, no allocations.
     *
     * <p>The write counter ({@code writeIndex}) is an AtomicLong that increments
     * without bound. The actual array position is {@code writeIndex % capacity}.
     * Concurrent writers may overwrite each other's samples, which is acceptable
     * for approximate percentile tracking.
     */
    private static final int MAX_LATENCY_SAMPLES = 10_000;
    private final long[] latencyRing = new long[MAX_LATENCY_SAMPLES];
    private final AtomicLong writeIndex = new AtomicLong(0);

    public void recordSuccess(long latencyMs) {
        writesSucceeded.incrementAndGet();
        recordLatency(latencyMs);
    }

    public void recordFailure() {
        writesFailed.incrementAndGet();
    }

    public void recordDLQPublish() {
        dlqPublished.incrementAndGet();
    }

    public void recordCircuitBreakerTrip() {
        cbTrips.incrementAndGet();
    }

    private void recordLatency(long latencyMs) {
        long idx = writeIndex.getAndIncrement();
        latencyRing[(int) (idx % MAX_LATENCY_SAMPLES)] = latencyMs;
    }

    /**
     * Calculate percentile from latency samples.
     *
     * @param percentile Value between 0.0 and 1.0 (e.g., 0.95 for p95)
     */
    private long getPercentile(double percentile) {
        List<Long> snapshot = getLatencySnapshot();
        if (snapshot.isEmpty()) return 0;

        snapshot.sort(Long::compareTo);

        int index = (int) Math.ceil(percentile * snapshot.size()) - 1;
        index = Math.max(0, Math.min(index, snapshot.size() - 1));

        return snapshot.get(index);
    }

    /**
     * Take a point-in-time snapshot of the ring buffer for percentile calculation.
     * Excludes unwritten slots (value 0) to avoid skewing results.
     */
    private List<Long> getLatencySnapshot() {
        long totalWrites = writeIndex.get();
        int sampleCount = (int) Math.min(totalWrites, MAX_LATENCY_SAMPLES);

        List<Long> snapshot = new ArrayList<>(sampleCount);
        for (int i = 0; i < sampleCount; i++) {
            long val = latencyRing[i];
            if (val > 0) {
                snapshot.add(val);
            }
        }
        return snapshot;
    }

    /**
     * Get comprehensive stats for health endpoint.
     */
    public Map<String, Object> getStats() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("writesSucceeded", writesSucceeded.get());
        stats.put("writesFailed", writesFailed.get());
        stats.put("dlqPublished", dlqPublished.get());
        stats.put("circuitBreakerTrips", cbTrips.get());

        long totalWrites = writeIndex.get();
        if (totalWrites > 0) {
            stats.put("averageWriteLatencyMs", getAverageLatency());
            stats.put("p50WriteLatencyMs", getPercentile(0.50));
            stats.put("p95WriteLatencyMs", getPercentile(0.95));
            stats.put("p99WriteLatencyMs", getPercentile(0.99));
            stats.put("maxWriteLatencyMs", getPercentile(1.0));
        }

        return stats;
    }

    private double getAverageLatency() {
        List<Long> snapshot = getLatencySnapshot();
        if (snapshot.isEmpty()) return 0.0;
        long sum = snapshot.stream().mapToLong(Long::longValue).sum();
        return (double) sum / snapshot.size();
    }

    /**
     * Log current metrics snapshot (called periodically).
     */
    public void logSnapshot() {
        long succeeded = writesSucceeded.get();
        long failed = writesFailed.get();
        long total = succeeded + failed;

        if (total > 0) {
            double successRate = (double) succeeded / total * 100.0;
            log.info("Persistence: {} writes ({}% success), {} DLQ, p95={}ms",
                    total, String.format("%.1f", successRate),
                    dlqPublished.get(), getPercentile(0.95));
        }
    }

    public void logFinalSummary() {
        log.info("=== Final Persistence Metrics ===");
        log.info("  Writes succeeded: {}", writesSucceeded.get());
        log.info("  Writes failed: {}", writesFailed.get());
        log.info("  DLQ published: {}", dlqPublished.get());
        log.info("  CB trips: {}", cbTrips.get());

        long totalWrites = writeIndex.get();
        if (totalWrites > 0) {
            log.info("  Write latency p50: {}ms", getPercentile(0.50));
            log.info("  Write latency p95: {}ms", getPercentile(0.95));
            log.info("  Write latency p99: {}ms", getPercentile(0.99));
        }
    }
}
