package com.chatflow.consumer.metrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe metrics tracker for the consumer application.
 *
 * Tracks:
 *   - Total messages processed
 *   - Per-message-type counts (TEXT, JOIN, LEAVE)
 *   - Per-room counts (room.1 .. room.20)
 *   - Instantaneous and average throughput rates
 *
 * A scheduled thread in ConsumerOrchestrator calls logSnapshot() every
 * consumer.metrics.log.interval.ms milliseconds during the run.
 * logFinalSummary() is called once on shutdown.
 */
@Component
public class ConsumerMetrics {

    private static final Logger log = LoggerFactory.getLogger(ConsumerMetrics.class);

    private final AtomicLong totalProcessed    = new AtomicLong(0);
    private final AtomicLong lastSnapshotCount = new AtomicLong(0);
    private final AtomicLong lastSnapshotTime  = new AtomicLong(System.currentTimeMillis());
    private final AtomicLong startTime         = new AtomicLong(System.currentTimeMillis());

    private final ConcurrentHashMap<String, AtomicLong> roomCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> typeCounts = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // Recording
    // -------------------------------------------------------------------------

    /**
     * Record one successfully processed message.
     *
     * Called concurrently from multiple consumer threads all operations
     * are lock-free via AtomicLong.
     *
     * @param messageType TEXT | JOIN | LEAVE
     * @param roomId      Room ID string (e.g. "5")
     */
    public void recordProcessed(String messageType, String roomId) {
        totalProcessed.incrementAndGet();
        roomCounts.computeIfAbsent(roomId,      k -> new AtomicLong(0)).incrementAndGet();
        typeCounts.computeIfAbsent(messageType, k -> new AtomicLong(0)).incrementAndGet();
    }

    // -------------------------------------------------------------------------
    // Reporting
    // -------------------------------------------------------------------------

    /**
     * Log a periodic throughput snapshot.
     *
     * Shows the instantaneous rate since last snapshot and the cumulative
     * average since startup. Called by the metrics-logger scheduled thread.
     */
    public void logSnapshot() {
        long now        = System.currentTimeMillis();
        long current    = totalProcessed.get();
        long prev       = lastSnapshotCount.getAndSet(current);
        long prevTime   = lastSnapshotTime.getAndSet(now);

        long deltaMs    = now - prevTime;
        double rate     = deltaMs > 0 ? ((current - prev) * 1000.0 / deltaMs) : 0;
        double avgRate  = (now - startTime.get()) > 0
                ? (current * 1000.0 / (now - startTime.get())) : 0;

        log.info("Consumer | processed={} | rate={} msg/s | avg={} msg/s",
                current,
                String.format("%.0f", rate),
                String.format("%.0f", avgRate));
    }

    /**
     * Log a comprehensive final summary at shutdown.
     * Includes totals by message type and by room.
     */
    public void logFinalSummary() {
        long total   = totalProcessed.get();
        long elapsed = System.currentTimeMillis() - startTime.get();
        double avg   = elapsed > 0 ? (total * 1000.0 / elapsed) : 0;

        log.info("=== Consumer Final Summary ===");
        log.info("Total processed : {}", total);
        log.info("Total runtime   : {} ms ({} s)", elapsed, elapsed / 1000);
        log.info("Avg throughput  : {} msg/s", String.format("%.2f", avg));

        log.info("--- By message type ---");
        for (String type : new String[]{"TEXT", "JOIN", "LEAVE"}) {
            AtomicLong c = typeCounts.get(type);
            log.info("  {} : {}", type, c == null ? 0 : c.get());
        }

        log.info("--- By room (room.1 .. room.20) ---");
        roomCounts.entrySet().stream()
                .sorted((a, b) -> {
                    try {
                        return Integer.compare(
                                Integer.parseInt(a.getKey()),
                                Integer.parseInt(b.getKey()));
                    } catch (NumberFormatException e) {
                        return a.getKey().compareTo(b.getKey());
                    }
                })
                .forEach(e -> log.info("  room.{} : {}", e.getKey(), e.getValue().get()));
    }

    /** Total messages processed since startup. */
    public long getTotalProcessed() {
        return totalProcessed.get();
    }
}
