package com.chatflow.server.subscription;

import com.chatflow.server.websocket.SessionRegistry;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages the lifecycle of subscriber threads that broadcast RabbitMQ messages
 * to locally-connected WebSocket sessions.
 *
 * <p><b>A4 optimization:</b> Broadcast can be disabled entirely via
 * {@code server.subscription.enabled=false}. During load tests, broadcast
 * traffic (26 outbound writes per inbound message) adds massive I/O with
 * no benefit since the load test client does not consume broadcast payloads.
 * Disabling broadcast removes 338K+ unnecessary WebSocket writes/sec at
 * 13K msg/s inbound throughput.
 *
 * <p>Room assignment with 4 threads and 20 rooms:
 * <pre>
 *   subscriber-0 -> room.1, room.5, room.9,  room.13, room.17
 *   subscriber-1 -> room.2, room.6, room.10, room.14, room.18
 *   subscriber-2 -> room.3, room.7, room.11, room.15, room.19
 *   subscriber-3 -> room.4, room.8, room.12, room.16, room.20
 * </pre>
 */
@Component
public class RoomSubscriptionPool {

    private static final Logger log = LoggerFactory.getLogger(RoomSubscriptionPool.class);

    private final Connection      connection;
    private final SessionRegistry sessionRegistry;

    @Value("${server.subscription.enabled:true}")
    private boolean subscriptionEnabled;

    @Value("${server.subscription.threads:4}")
    private int subscriberThreadCount;

    @Value("${server.subscription.prefetch:20}")
    private int prefetchCount;

    @Value("${rabbitmq.room.count:20}")
    private int roomCount;

    private final List<RoomSubscriberThread> subscriberThreads  = new ArrayList<>();
    private final List<Thread>               javaThreads        = new ArrayList<>();
    private final List<Channel>              subscriberChannels = new ArrayList<>();

    public RoomSubscriptionPool(Connection connection, SessionRegistry sessionRegistry) {
        this.connection      = connection;
        this.sessionRegistry = sessionRegistry;
    }

    @PostConstruct
    public void start() throws IOException {
        if (!subscriptionEnabled) {
            log.info("RoomSubscriptionPool DISABLED (server.subscription.enabled=false). "
                    + "No broadcast traffic will be generated. "
                    + "Enable for production or when broadcast delivery is required.");
            return;
        }

        log.info("RoomSubscriptionPool starting - {} threads for {} rooms",
                subscriberThreadCount, roomCount);

        List<List<String>> assignments = buildQueueAssignments();

        for (int i = 0; i < subscriberThreadCount; i++) {
            Channel channel = openSubscriberChannel(i);
            subscriberChannels.add(channel);

            RoomSubscriberThread subscriber = new RoomSubscriberThread(
                    "subscriber-" + i,
                    assignments.get(i),
                    channel,
                    sessionRegistry,
                    prefetchCount
            );
            subscriberThreads.add(subscriber);

            Thread thread = new Thread(subscriber, "subscriber-" + i);
            thread.setDaemon(false);
            javaThreads.add(thread);
            thread.start();
        }

        log.info("RoomSubscriptionPool started - {} subscriber threads running",
                subscriberThreadCount);
    }

    @PreDestroy
    public void stop() {
        if (!subscriptionEnabled) return;

        log.info("RoomSubscriptionPool shutting down {} subscriber threads...",
                subscriberThreadCount);

        subscriberThreads.forEach(RoomSubscriberThread::stop);

        for (Thread t : javaThreads) {
            try {
                t.join(5_000);
                if (t.isAlive()) {
                    log.warn("Thread {} did not terminate within 5s", t.getName());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        for (Channel ch : subscriberChannels) {
            closeChannelSilently(ch);
        }

        log.info("RoomSubscriptionPool shutdown complete");
    }

    public int getActiveThreadCount() {
        return (int) javaThreads.stream().filter(Thread::isAlive).count();
    }

    public boolean isEnabled() {
        return subscriptionEnabled;
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private List<List<String>> buildQueueAssignments() {
        List<List<String>> assignments = new ArrayList<>();
        for (int i = 0; i < subscriberThreadCount; i++) {
            assignments.add(new ArrayList<>());
        }

        for (int roomId = 1; roomId <= roomCount; roomId++) {
            int idx = (roomId - 1) % subscriberThreadCount;
            assignments.get(idx).add("room." + roomId);
        }

        for (int i = 0; i < subscriberThreadCount; i++) {
            log.info("subscriber-{} assigned queues: {}", i, assignments.get(i));
        }

        return assignments;
    }

    private Channel openSubscriberChannel(int index) throws IOException {
        Channel channel = connection.createChannel();
        log.debug("Opened dedicated subscriber channel #{} for subscriber-{}",
                channel.getChannelNumber(), index);
        return channel;
    }

    private void closeChannelSilently(Channel channel) {
        if (channel != null && channel.isOpen()) {
            try { channel.close(); } catch (Exception ignored) {}
        }
    }
}
