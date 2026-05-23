package com.chatflow.server.subscription;

import com.chatflow.server.model.QueueMessage;
import com.chatflow.server.websocket.SessionRegistry;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.DeliverCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A single subscriber thread that registers RabbitMQ push consumers for a subset
 * of room queues, then parks on a latch until shutdown is requested.
 */
public class RoomSubscriberThread implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(RoomSubscriberThread.class);

    private static final int BROADCAST_THREADS = 4;

    private final String          threadName;
    private final List<String>    assignedQueues;
    private final Channel         channel;
    private final SessionRegistry sessionRegistry;
    private final ObjectMapper    objectMapper;
    private final int             prefetchCount;

    private final CountDownLatch shutdownLatch = new CountDownLatch(1);
    private final ExecutorService broadcastExecutor;

    public RoomSubscriberThread(String threadName,
                                List<String> assignedQueues,
                                Channel channel,
                                SessionRegistry sessionRegistry,
                                int prefetchCount) {
        this.threadName      = threadName;
        this.assignedQueues  = List.copyOf(assignedQueues);
        this.channel         = channel;
        this.sessionRegistry = sessionRegistry;
        this.prefetchCount   = prefetchCount;
        this.objectMapper    = buildObjectMapper();
        this.broadcastExecutor = Executors.newFixedThreadPool(BROADCAST_THREADS, r -> {
            Thread t = new Thread(r, threadName + "-broadcast-" + System.nanoTime());
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void run() {
        log.info("{} starting queues: {}", threadName, assignedQueues);

        try {
            channel.basicQos(prefetchCount);

            for (String queue : assignedQueues) {
                channel.basicConsume(
                        queue,
                        false,
                        buildDeliverCallback(queue),
                        consumerTag -> log.warn("{} consumer cancelled on '{}'", threadName, queue)
                );
            }

            log.info("{} registered on {} queues parked", threadName, assignedQueues.size());
            shutdownLatch.await();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("{} interrupted shutting down", threadName);
        } catch (IOException e) {
            log.error("{} failed to register consumers: {}", threadName, e.getMessage());
        }

        shutdownBroadcastExecutor();
        log.info("{} stopped", threadName);
    }

    public void stop() {
        shutdownLatch.countDown();
    }

    private DeliverCallback buildDeliverCallback(String queueName) {
        return (consumerTag, delivery) -> {
            long deliveryTag = delivery.getEnvelope().getDeliveryTag();
            try {
                QueueMessage message = deserialize(delivery.getBody());
                String payload = serializeForClient(message);

                if (payload != null) {
                    // Use SessionRegistry's broadcast method (handles Spring WebSocketSession)
                    broadcastExecutor.submit(() -> 
                            sessionRegistry.broadcast(message.getRoomId(), payload));
                }

                channel.basicAck(deliveryTag, false);

            } catch (Exception e) {
                log.error("{} DeliverCallback error on '{}' (tag {}): {}",
                        threadName, queueName, deliveryTag, e.getMessage());
                safeAck(deliveryTag);
            }
        };
    }

    private QueueMessage deserialize(byte[] body) throws Exception {
        return objectMapper.readValue(body, QueueMessage.class);
    }

    private String serializeForClient(QueueMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            log.error("{} failed to serialize message {}: {}", threadName, message.getMessageId(), e.getMessage());
            return null;
        }
    }

    private void safeAck(long deliveryTag) {
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException e) {
            log.error("{} failed to ack tag {} after error: {}", threadName, deliveryTag, e.getMessage());
        }
    }

    private void shutdownBroadcastExecutor() {
        broadcastExecutor.shutdown();
        try {
            if (!broadcastExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                broadcastExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            broadcastExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private ObjectMapper buildObjectMapper() {
        return JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }
}
