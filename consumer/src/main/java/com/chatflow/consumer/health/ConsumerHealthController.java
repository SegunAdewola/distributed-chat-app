package com.chatflow.consumer.health;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.chatflow.consumer.metrics.ConsumerMetrics;
import com.chatflow.consumer.persistence.BatchWriterOrchestrator;
import com.chatflow.consumer.persistence.PersistenceMetrics;
import com.chatflow.consumer.persistence.resilience.DatabaseCircuitBreaker;
import com.chatflow.consumer.state.RoomManager;

/**
 * Health endpoint for the consumer application.
 *
 * <p>GET /health returns operational status + throughput metrics.
 *
 * <p>The response includes three throughput-relevant sections:
 * <ul>
 *   <li><b>Consumer throughput</b> (totalProcessed, avgThroughput): rate at which
 *       messages are consumed from RabbitMQ.</li>
 *   <li><b>Write throughput</b> (writeThroughput): rate at which messages are
 *       persisted to Cassandra. This is the "write throughput" metric, distinct
 *       from response throughput (server) and delivery throughput (server).</li>
 *   <li><b>Persistence details</b>: latency percentiles, DLQ, circuit breaker.</li>
 * </ul>
 */
@RestController
public class ConsumerHealthController {

    private final ConsumerMetrics metrics;
    private final RoomManager roomManager;

    @Autowired(required = false)
    private BatchWriterOrchestrator batchWriterOrchestrator;

    @Autowired(required = false)
    private PersistenceMetrics persistenceMetrics;

    @Autowired(required = false)
    private DatabaseCircuitBreaker circuitBreaker;

    private final Instant startTime = Instant.now();

    public ConsumerHealthController(ConsumerMetrics metrics, RoomManager roomManager) {
        this.metrics = metrics;
        this.roomManager = roomManager;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        long totalProcessed = metrics.getTotalProcessed();
        long elapsedMs = Duration.between(startTime, Instant.now()).toMillis();
        double avgConsumeThroughput = elapsedMs > 0 ? totalProcessed * 1000.0 / elapsedMs : 0;

        Map<String, Object> response = new LinkedHashMap<>();

        // Core consumer metrics
        response.put("status", "UP");
        response.put("totalProcessed", totalProcessed);
        response.put("avgConsumeThroughput", String.format("%.0f msg/s", avgConsumeThroughput));
        response.put("activeRooms", roomManager.getActiveRoomCount());
        response.put("activeUsers", roomManager.getActiveUserCount());
        response.put("consumerLagMs", roomManager.getMaxLagMs());
        response.put("uptime", Duration.between(startTime, Instant.now()).toString());

        // Write throughput (Cassandra persistence rate)
        if (persistenceMetrics != null) {
            Map<String, Object> persistStats = persistenceMetrics.getStats();

            long writesSucceeded = 0;
            Object ws = persistStats.get("writesSucceeded");
            if (ws instanceof Number) writesSucceeded = ((Number) ws).longValue();

            double avgWriteThroughput = elapsedMs > 0 ? writesSucceeded * 1000.0 / elapsedMs : 0;

            Map<String, Object> writeTP = new LinkedHashMap<>();
            writeTP.put("totalWritten", writesSucceeded);
            writeTP.put("avgRate", String.format("%.0f msg/s", avgWriteThroughput));
            response.put("writeThroughput", writeTP);

            response.put("persistenceMetrics", persistStats);
        }

        // Batch writer queue status
        if (batchWriterOrchestrator != null) {
            Map<String, Object> queueInfo = new LinkedHashMap<>();
            int queueSize = batchWriterOrchestrator.getQueueSize();
            int capacity = batchWriterOrchestrator.getQueueCapacity();
            double utilization = capacity > 0 ? (queueSize * 100.0 / capacity) : 0;

            queueInfo.put("size", queueSize);
            queueInfo.put("capacity", capacity);
            queueInfo.put("utilization", String.format("%.1f%%", utilization));
            response.put("batchWriterQueue", queueInfo);
        }

        // Circuit breaker state
        if (circuitBreaker != null) {
            response.put("databaseCircuitBreaker", circuitBreaker.getStateInfo());
        }

        return ResponseEntity.ok(response);
    }
}
