package com.chatflow.server.messaging;

import com.chatflow.server.model.QueueMessage;

/**
 * Contract for publishing a validated chat message to the distribution layer.
 *
 * <p>Decouples {@code ChatWebSocketHandler} from any specific queue technology.
 * {@link RabbitMQPublisher} is the production implementation; a no-op stub can
 * be injected in tests.
 *
 * <p>Implementations MUST be thread-safe this method is called from multiple
 * WebSocket handler threads concurrently.
 */
public interface MessagePublisher {

    /**
     * Publish a validated, fully-formed message to the queue.
     *
     * <p>If publishing fails after all internal retries, a {@link PublishException}
     * is thrown so the caller can send an error response to the client.
     *
     * @param message The message to publish, including all server metadata.
     * @throws PublishException if the message could not be delivered to the queue.
     */
    void publish(QueueMessage message) throws PublishException;
}
