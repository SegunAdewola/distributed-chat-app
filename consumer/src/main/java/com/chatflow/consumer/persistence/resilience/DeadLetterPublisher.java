package com.chatflow.consumer.persistence.resilience;

import com.chatflow.consumer.model.QueueMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Publishes failed persistence messages to the dead letter queue.
 *
 * <p>Dead letter queue: {@code chatflow.dlq}
 *
 * <p>Each message includes metadata headers:
 * - {@code x-original-room}: Original room ID
 * - {@code x-failure-reason}: Why persistence failed
 * - {@code x-failure-timestamp}: When failure occurred
 * - {@code x-retry-count}: How many retry attempts were made
 *
 * <p>DLQ messages can be replayed manually or analyzed for debugging.
 */
@Component
public class DeadLetterPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterPublisher.class);

    private static final String DLQ_NAME = "chatflow.dlq";
    
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public DeadLetterPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Publish a message to the dead letter queue with failure metadata.
     *
     * @param queueMessage Original message that failed to persist
     * @param reason Why persistence failed (exception message)
     * @param retryCount How many retry attempts were made before giving up
     */
    public void publish(QueueMessage queueMessage, String reason, int retryCount) {
        try {
            // Serialize message to JSON
            byte[] body = objectMapper.writeValueAsBytes(queueMessage);
            
            // Create message with metadata headers
            MessageProperties props = new MessageProperties();
            props.setHeader("x-original-room", queueMessage.getRoomId());
            props.setHeader("x-failure-reason", reason);
            props.setHeader("x-failure-timestamp", Instant.now().toString());
            props.setHeader("x-retry-count", retryCount);
            props.setHeader("x-message-id", queueMessage.getMessageId());
            props.setHeader("x-user-id", queueMessage.getUserId());
            props.setContentType("application/json");
            
            Message message = new Message(body, props);
            
            // Publish to DLQ
            rabbitTemplate.send(DLQ_NAME, message);
            
            log.warn("Published to DLQ: {} (room: {}, reason: {}, retries: {})",
                    queueMessage.getMessageId(),
                    queueMessage.getRoomId(),
                    reason,
                    retryCount);
                    
        } catch (Exception e) {
            log.error("CRITICAL: Failed to publish to DLQ for message {}: {}",
                    queueMessage.getMessageId(), e.getMessage());
            // Don't throw - DLQ publish failure should not crash consumer thread
        }
    }

    /**
     * Convenience method with default retry count.
     */
    public void publish(QueueMessage queueMessage, String reason) {
        publish(queueMessage, reason, 3);
    }
}
