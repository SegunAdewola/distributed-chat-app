package com.chatflow.server.health;

import com.chatflow.server.messaging.ChannelPool;
import com.chatflow.server.messaging.PublisherCircuitBreaker;
import com.chatflow.server.metrics.ServerThroughputMetrics;
import com.chatflow.server.subscription.RoomSubscriptionPool;
import com.chatflow.server.websocket.SessionRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Health and throughput endpoint for the server.
 *
 * <p>GET /health returns operational status (for ALB health checks).
 * <p>GET /throughput returns response and delivery throughput rates
 * (for comparing the 3 throughput types across the system).
 *
 * <p>The 3 throughput types measured across the system:
 * <ol>
 *   <li><b>Response</b> (this server, /throughput): messages received, published
 *       to RabbitMQ, and ACK'd back to client per second.</li>
 *   <li><b>Delivery</b> (this server, /throughput): messages broadcast from
 *       RabbitMQ subscriber threads to room sessions per second.</li>
 *   <li><b>Write</b> (consumer, /health): messages persisted to Cassandra
 *       per second.</li>
 * </ol>
 */
@RestController
public class HealthController {

    private final SessionRegistry         sessionRegistry;
    private final ChannelPool             channelPool;
    private final RoomSubscriptionPool    subscriptionPool;
    private final PublisherCircuitBreaker circuitBreaker;
    private final ServerThroughputMetrics  throughputMetrics;

    @Value("${server.instance.id:unknown}")
    private String serverId;

    private final Instant startTime = Instant.now();

    public HealthController(SessionRegistry sessionRegistry,
                            ChannelPool channelPool,
                            RoomSubscriptionPool subscriptionPool,
                            PublisherCircuitBreaker circuitBreaker,
                            ServerThroughputMetrics throughputMetrics) {
        this.sessionRegistry   = sessionRegistry;
        this.channelPool       = channelPool;
        this.subscriptionPool  = subscriptionPool;
        this.circuitBreaker    = circuitBreaker;
        this.throughputMetrics = throughputMetrics;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status",                  "UP");
        response.put("serverId",                serverId);
        response.put("activeSessions",          sessionRegistry.getTotalSessionCount());
        response.put("uptime",                  computeUptime());
        response.put("channelPoolAvailable",    channelPool.availableChannels());
        response.put("subscriberThreads",       subscriptionPool.getActiveThreadCount());
        response.put("broadcastEnabled",        subscriptionPool.isEnabled());
        response.put("publisherCircuitBreaker", circuitBreaker.getState().name());
        response.put("cbFailureCount",          circuitBreaker.getFailureCount());
        return ResponseEntity.ok(response);
    }

    /**
     * Throughput endpoint. Returns response and delivery rates.
     *
     * <p>Call this during or after a load test to see:
     * <ul>
     *   <li>responseThroughput: how fast the server publishes to RabbitMQ and ACKs clients</li>
     *   <li>deliveryThroughput: how fast subscriber threads broadcast to sessions</li>
     * </ul>
     *
     * <p>Compare with the consumer's /health endpoint which shows write throughput
     * (Cassandra persistence rate).
     *
     * <pre>
     * GET /throughput
     * {
     *   "serverId": "server-1",
     *   "responseThroughput": {
     *     "totalMessages": 487234,
     *     "instantRate": "14521 msg/s",
     *     "avgRate": "13200 msg/s"
     *   },
     *   "deliveryThroughput": {
     *     "totalMessages": 487000,
     *     "totalSessionSends": 12662000,
     *     "instantRate": "14100 msg/s",
     *     "avgRate": "13100 msg/s"
     *   }
     * }
     * </pre>
     */
    @GetMapping("/throughput")
    public ResponseEntity<Map<String, Object>> throughput() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("serverId", serverId);
        response.putAll(throughputMetrics.getSnapshot());
        return ResponseEntity.ok(response);
    }

    private String computeUptime() {
        return Duration.between(startTime, Instant.now()).toString();
    }
}
