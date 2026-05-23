package com.chatflow.server.metrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Server-side throughput tracker for response and delivery rates.
 *
 * <p>Tracks two independent throughput streams:
 * <ul>
 *   <li><b>Response (publish) throughput:</b> Messages received from clients,
 *       published to RabbitMQ, and ACK'd back. One increment per successful
 *       handleTextMessage cycle.</li>
 *   <li><b>Delivery (broadcast) throughput:</b> Messages pulled from RabbitMQ
 *       by subscriber threads and broadcast to at least one session. One
 *       increment per broadcast call (not per session reached).</li>
 * </ul>
 *
 * <p>Thread-safe: all counters are {@link AtomicLong}.
 */
@Component
public class ServerThroughputMetrics {

    private static final Logger log = LoggerFactory.getLogger(ServerThroughputMetrics.class);

    private final AtomicLong responseCount         = new AtomicLong(0);
    private final AtomicLong responseSnapshotCount  = new AtomicLong(0);
    private final AtomicLong responseSnapshotTimeMs = new AtomicLong(System.currentTimeMillis());

    private final AtomicLong deliveryCount         = new AtomicLong(0);
    private final AtomicLong deliverySnapshotCount  = new AtomicLong(0);
    private final AtomicLong deliverySnapshotTimeMs = new AtomicLong(System.currentTimeMillis());

    private final AtomicLong deliverySendsCount = new AtomicLong(0);

    private final AtomicLong startTimeMs = new AtomicLong(System.currentTimeMillis());

    /** Called after a message is published to RabbitMQ and ACK sent to client. */
    public void recordResponse() {
        responseCount.incrementAndGet();
    }

    /** Called after a message is broadcast to a room (once per message, not per session). */
    public void recordDelivery(int sessionsReached) {
        deliveryCount.incrementAndGet();
        deliverySendsCount.addAndGet(sessionsReached);
    }

    /**
     * Get a full throughput snapshot for the health endpoint.
     * Computes both instantaneous rate (since last call) and cumulative average.
     */
    public Map<String, Object> getSnapshot() {
        long now = System.currentTimeMillis();

        long respTotal = responseCount.get();
        long respPrev  = responseSnapshotCount.getAndSet(respTotal);
        long respPrevT = responseSnapshotTimeMs.getAndSet(now);
        long respDelta = now - respPrevT;
        double respInstantRate = respDelta > 0 ? (respTotal - respPrev) * 1000.0 / respDelta : 0;
        double respAvgRate     = (now - startTimeMs.get()) > 0
                ? respTotal * 1000.0 / (now - startTimeMs.get()) : 0;

        long delTotal = deliveryCount.get();
        long delPrev  = deliverySnapshotCount.getAndSet(delTotal);
        long delPrevT = deliverySnapshotTimeMs.getAndSet(now);
        long delDelta = now - delPrevT;
        double delInstantRate = delDelta > 0 ? (delTotal - delPrev) * 1000.0 / delDelta : 0;
        double delAvgRate     = (now - startTimeMs.get()) > 0
                ? delTotal * 1000.0 / (now - startTimeMs.get()) : 0;

        Map<String, Object> snapshot = new LinkedHashMap<>();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("totalMessages", respTotal);
        response.put("instantRate", String.format("%.0f msg/s", respInstantRate));
        response.put("avgRate", String.format("%.0f msg/s", respAvgRate));
        snapshot.put("responseThroughput", response);

        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("totalMessages", delTotal);
        delivery.put("totalSessionSends", deliverySendsCount.get());
        delivery.put("instantRate", String.format("%.0f msg/s", delInstantRate));
        delivery.put("avgRate", String.format("%.0f msg/s", delAvgRate));
        snapshot.put("deliveryThroughput", delivery);

        return snapshot;
    }

    public long getResponseCount() { return responseCount.get(); }
    public long getDeliveryCount() { return deliveryCount.get(); }
}
