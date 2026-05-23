package com.chatflow.consumer.pipeline;

import com.chatflow.consumer.model.QueueMessage;
import com.chatflow.consumer.processing.MessageProcessor;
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

/**
 * A single consumer thread that registers RabbitMQ push consumers for a subset
 * of room queues, then parks on a latch until shutdown is requested.
 *
 * <p>Push model: after {@code basicConsume} is registered for each queue, this thread
 * parks. All delivery is driven by RabbitMQ calling the registered
 * {@link DeliverCallback}s the run thread only wakes when {@link #stop()} is called.
 *
 * <p>Topology recovery: with {@code TopologyRecoveryEnabled=true} on the
 * {@code ConnectionFactory}, {@code basicConsume} registrations survive reconnections
 * automatically. No manual recovery logic is needed here.
 */
public class RoomConsumerThread implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(RoomConsumerThread.class);

    private final String           threadName;
    private final List<String>     assignedQueues;
    private final Channel          channel;
    private final MessageProcessor processor;
    private final ObjectMapper     objectMapper;
    private final int              prefetchCount;

    private final CountDownLatch shutdownLatch = new CountDownLatch(1);

    /**
     * @param threadName     Name used in logs (e.g. {@code "consumer-0"}).
     * @param assignedQueues Queue names this thread subscribes to.
     * @param channel        Dedicated AMQP channel must NOT be shared between threads.
     * @param processor      Strategy for processing each deserialized message.
     * @param prefetchCount  Max unacked messages RabbitMQ will push before waiting for acks.
     */
    public RoomConsumerThread(String threadName,
                              List<String> assignedQueues,
                              Channel channel,
                              MessageProcessor processor,
                              int prefetchCount) {
        this.threadName     = threadName;
        this.assignedQueues = List.copyOf(assignedQueues);
        this.channel        = channel;
        this.processor      = processor;
        this.prefetchCount  = prefetchCount;
        this.objectMapper   = buildObjectMapper();
    }

    @Override
    public void run() {
        log.info("{} starting queues: {}", threadName, assignedQueues);
        try {
            channel.basicQos(prefetchCount);
            for (String queue : assignedQueues) {
                channel.basicConsume(queue, false, buildDeliverCallback(queue),
                        tag -> log.warn("{} consumer cancelled on '{}' topology recovery should re-register",
                                threadName, queue));
            }
            log.info("{} registered on {} queues parked", threadName, assignedQueues.size());
            shutdownLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("{} interrupted shutting down", threadName);
        } catch (IOException e) {
            log.error("{} failed to register consumers: {}", threadName, e.getMessage());
        }
        log.info("{} stopped", threadName);
    }

    public void stop() {
        shutdownLatch.countDown();
    }

    private DeliverCallback buildDeliverCallback(String queueName) {
        return (consumerTag, delivery) -> {
            long deliveryTag = delivery.getEnvelope().getDeliveryTag();
            try {
                QueueMessage message = objectMapper.readValue(delivery.getBody(), QueueMessage.class);
                processor.process(message, queueName);
                channel.basicAck(deliveryTag, false);
            } catch (Exception e) {
                log.error("{} DeliverCallback error on '{}' (tag {}): {}",
                        threadName, queueName, deliveryTag, e.getMessage());
                safeAck(deliveryTag);
            }
        };
    }

    private void safeAck(long deliveryTag) {
        try {
            channel.basicAck(deliveryTag, false);
        } catch (IOException e) {
            log.error("{} failed to ack tag {} after error: {}", threadName, deliveryTag, e.getMessage());
        }
    }

    private ObjectMapper buildObjectMapper() {
        return JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }
}
