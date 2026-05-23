package com.chatflow.server.messaging;

/**
 * Thrown when a message cannot be published to RabbitMQ.
 *
 * <p>Lives in {@code messaging/} because it is exclusively thrown by
 * {@link ChannelPool}, {@link RabbitMQPublisher}, and {@link PublisherCircuitBreaker},
 * and caught by {@code ChatWebSocketHandler} the boundary between the messaging
 * layer and the WebSocket layer.
 *
 * <p>{@code ChatWebSocketHandler} catches this and sends an error ACK to the client
 * rather than silently dropping the message.
 */
public class PublishException extends Exception {

    public PublishException(String message) {
        super(message);
    }

    public PublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
