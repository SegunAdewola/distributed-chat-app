package com.chatflow.client.metrics;

import com.chatflow.client.Config;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe performance metrics collector for the load test.
 *
 * <p>All mutating methods are safe to call concurrently from worker threads.
 * Uses atomic types throughout no synchronized blocks.
 */
public class PerformanceMetrics {

    private final AtomicInteger successCount       = new AtomicInteger(0);
    private final AtomicInteger failCount          = new AtomicInteger(0);
    private final AtomicInteger retryCount         = new AtomicInteger(0);
    private final AtomicInteger totalConnections   = new AtomicInteger(0);
    private final AtomicInteger reconnections      = new AtomicInteger(0);
    private final AtomicInteger warmupSuccessCount = new AtomicInteger(0);

    private final AtomicLong startTime     = new AtomicLong(0);
    private final AtomicLong warmupEndTime = new AtomicLong(0);
    private final AtomicLong endTime       = new AtomicLong(0);

    private final AtomicLong lastSnapshotSuccessCount = new AtomicLong(0);
    private final AtomicLong lastSnapshotTimeMs       = new AtomicLong(0);

    private final ConcurrentLinkedQueue<LatencyRecord>        latencyRecords    = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Integer, AtomicInteger>   roomSuccessCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,  AtomicInteger>   messageTypeCounts = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    public void start() {
        long now = System.currentTimeMillis();
        startTime.set(now);
        lastSnapshotTimeMs.set(now);
        lastSnapshotSuccessCount.set(0);
    }

    public void markWarmupComplete() {
        warmupEndTime.set(System.currentTimeMillis());
        warmupSuccessCount.set(successCount.get());
    }

    public void end() { endTime.set(System.currentTimeMillis()); }

    // -------------------------------------------------------------------------
    // Mutators
    // -------------------------------------------------------------------------

    public void recordSuccess()      { successCount.incrementAndGet(); }
    public void recordFailure()      { failCount.incrementAndGet(); }
    public void recordRetry()        { retryCount.incrementAndGet(); }
    public void recordConnection()   { totalConnections.incrementAndGet(); }
    public void recordReconnection() { reconnections.incrementAndGet(); }

    public void recordLatency(LatencyRecord record) {
        latencyRecords.add(record);
        roomSuccessCounts
                .computeIfAbsent(record.getRoomId(),      k -> new AtomicInteger(0))
                .incrementAndGet();
        messageTypeCounts
                .computeIfAbsent(record.getMessageType(), k -> new AtomicInteger(0))
                .incrementAndGet();
    }

    // -------------------------------------------------------------------------
    // Real-time snapshot
    // -------------------------------------------------------------------------

    /**
     * Return a one-line throughput snapshot for the current interval.
     * Computes the delta since the last call not a cumulative average.
     */
    public String logSnapshot() {
        long now             = System.currentTimeMillis();
        long currentSuccess  = successCount.get();
        long intervalMs      = now - lastSnapshotTimeMs.getAndSet(now);
        long intervalSuccess = currentSuccess - lastSnapshotSuccessCount.getAndSet(currentSuccess);
        double rate          = intervalMs > 0 ? intervalSuccess * 1000.0 / intervalMs : 0;
        long elapsedSecs     = (now - startTime.get()) / 1000;

        return String.format("[+%ds]  throughput: %,.0f msg/s | total: %,d | failed: %,d | retries: %,d",
                elapsedSecs, rate, currentSuccess, failCount.get(), retryCount.get());
    }

    // -------------------------------------------------------------------------
    // CSV output
    // -------------------------------------------------------------------------

    public void writeLatencyRecordsToCsv() {
        Path outputPath = Paths.get(Config.CSV_OUTPUT_PATH);
        try {
            Files.createDirectories(outputPath.getParent());
            try (BufferedWriter writer = new BufferedWriter(new FileWriter(outputPath.toFile()))) {
                writer.write(LatencyRecord.csvHeader());
                writer.newLine();
                for (LatencyRecord record : latencyRecords) {
                    writer.write(record.toCsvRow());
                    writer.newLine();
                }
            }
            System.out.println("Latency records written to: " + outputPath.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Failed to write CSV: " + e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Summaries
    // -------------------------------------------------------------------------

    public void printWarmupSummary() {
        long d = warmupEndTime.get() - startTime.get();
        int  m = warmupSuccessCount.get();
        System.out.println("\n" + "=".repeat(60));
        System.out.println("WARMUP PHASE COMPLETE");
        System.out.println("=".repeat(60));
        System.out.printf("  Messages sent:  %,d%n",           m);
        System.out.printf("  Duration:       %,d ms (%.2f s)%n", d, d / 1000.0);
        System.out.printf("  Throughput:     %.2f msg/s%n",    m * 1000.0 / d);
        System.out.println("=".repeat(60) + "\n");
    }

    public void printFinalSummary() {
        long totalDuration  = endTime.get() - startTime.get();
        long mainDuration   = endTime.get() - warmupEndTime.get();
        int  totalSuccess   = successCount.get();
        int  mainSuccess    = totalSuccess - warmupSuccessCount.get();

        System.out.println("\n" + "=".repeat(60));
        System.out.println("FINAL RESULTS CLIENT V2"
                + (Config.STRESS_MODE ? " [STRESS]" : ""));
        System.out.println("=".repeat(60));

        System.out.println("\nOVERALL:");
        System.out.printf("  Messages sent:    %,d%n",  totalSuccess);
        System.out.printf("  Failed:           %,d%n",  failCount.get());
        System.out.printf("  Retries:          %,d%n",  retryCount.get());
        System.out.printf("  Runtime:          %,d ms (%.2f s)%n", totalDuration, totalDuration / 1000.0);
        System.out.printf("  Throughput:       %.2f msg/s%n", totalSuccess * 1000.0 / totalDuration);

        System.out.println("\nCONNECTIONS:");
        System.out.printf("  Total:            %,d%n", totalConnections.get());
        System.out.printf("  Reconnections:    %,d%n", reconnections.get());

        long wd = warmupEndTime.get() - startTime.get();
        System.out.println("\nPHASES:");
        System.out.printf("  Warmup: %,d msgs in %,d ms (%.2f msg/s)%n",
                warmupSuccessCount.get(), wd, warmupSuccessCount.get() * 1000.0 / wd);
        System.out.printf("  Main:   %,d msgs in %,d ms (%.2f msg/s)%n",
                mainSuccess, mainDuration, mainDuration > 0 ? mainSuccess * 1000.0 / mainDuration : 0);

        printLatencyStatistics();
        printThroughputPerRoom(totalDuration);
        printMessageTypeDistribution();
        System.out.println("=".repeat(60) + "\n");
    }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public int getSuccessCount()     { return successCount.get(); }
    public int getFailCount()        { return failCount.get(); }
    public int getRetryCount()       { return retryCount.get(); }
    public int getTotalConnections() { return totalConnections.get(); }
    public int getReconnections()    { return reconnections.get(); }

    // -------------------------------------------------------------------------
    // Private statistics
    // -------------------------------------------------------------------------

    private void printLatencyStatistics() {
        long[] latencies = latencyRecords.stream()
                .filter(LatencyRecord::isSuccess)
                .mapToLong(LatencyRecord::getLatencyMs)
                .toArray();

        System.out.println("\nLATENCY:");
        if (latencies.length == 0) { System.out.println("  No successful messages"); return; }

        Arrays.sort(latencies);
        System.out.printf("  Mean:   %.2f ms%n", Arrays.stream(latencies).average().orElse(0));
        System.out.printf("  Median: %d ms%n",   percentile(latencies, 50));
        System.out.printf("  p95:    %d ms%n",   percentile(latencies, 95));
        System.out.printf("  p99:    %d ms%n",   percentile(latencies, 99));
        System.out.printf("  Min:    %d ms%n",   latencies[0]);
        System.out.printf("  Max:    %d ms%n",   latencies[latencies.length - 1]);
    }

    private long percentile(long[] sorted, int pct) {
        int index = (int) Math.ceil((pct / 100.0) * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    private void printThroughputPerRoom(long durationMs) {
        System.out.println("\nPER ROOM:");
        double secs = durationMs / 1000.0;
        List<Integer> rooms = new ArrayList<>(roomSuccessCounts.keySet());
        rooms.sort(Integer::compareTo);
        for (int roomId : rooms) {
            int count = roomSuccessCounts.get(roomId).get();
            System.out.printf("  Room %2d: %,6d msgs (%.2f msg/s)%n", roomId, count, count / secs);
        }
    }

    private void printMessageTypeDistribution() {
        System.out.println("\nMESSAGE TYPES:");
        int total = messageTypeCounts.values().stream().mapToInt(AtomicInteger::get).sum();
        for (String type : new String[]{"TEXT", "JOIN", "LEAVE"}) {
            AtomicInteger c = messageTypeCounts.get(type);
            int n = c == null ? 0 : c.get();
            System.out.printf("  %-5s %,6d (%.1f%%)%n", type + ":", n,
                    total > 0 ? n * 100.0 / total : 0);
        }
    }
}
