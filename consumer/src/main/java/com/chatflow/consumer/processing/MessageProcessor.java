package com.chatflow.consumer.processing;

import com.chatflow.consumer.model.QueueMessage;

/**
 * Strategy interface for processing a single consumed queue message.
 *
 * <p>Lives in {@code processing/} alongside its implementations
 * ({@link DeliveryProcessor}, {@link LoggingProcessor}) so the interface and its
 * implementations are co-located. The consuming side ({@code pipeline/}) depends on
 * this package, which is the natural dependency direction: pipeline → processing.
 *
 * <p>Implementations must be thread-safe multiple
 * {@link com.chatflow.consumer.pipeline.RoomConsumerThread}s call
 * {@link #process} concurrently.
 */
public interface MessageProcessor {

    /**
     * Process a single message consumed from a RabbitMQ queue.
     *
     * <p>Must not throw implementations must catch and log all exceptions
     * internally to avoid crashing the calling consumer thread.
     *
     * @param message   The deserialized message from the queue.
     * @param queueName The queue the message was consumed from (e.g. {@code "room.5"}).
     */
    void process(QueueMessage message, String queueName);
}
