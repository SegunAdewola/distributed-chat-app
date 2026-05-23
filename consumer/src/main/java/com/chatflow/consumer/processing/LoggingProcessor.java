package com.chatflow.consumer.processing;

import com.chatflow.consumer.metrics.ConsumerMetrics;
import com.chatflow.consumer.model.QueueMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@link MessageProcessor} implementation responsible for metrics recording and debug logging.
 *
 * <p>Thread safety: {@code process()} is called concurrently by multiple consumer threads.
 * {@link ConsumerMetrics} uses {@code AtomicLong} counters no synchronisation needed here.
 */
@Component
public class LoggingProcessor implements MessageProcessor {

    private static final Logger log = LoggerFactory.getLogger(LoggingProcessor.class);

    private final ConsumerMetrics metrics;

    public LoggingProcessor(ConsumerMetrics metrics) {
        this.metrics = metrics;
    }

    /**
     * Record the message in metrics and log at DEBUG level.
     * Must not throw catches all exceptions internally.
     */
    @Override
    public void process(QueueMessage message, String queueName) {
        try {
            metrics.recordProcessed(message.getMessageType(), message.getRoomId());
            log.debug("Processed [queue={}] [type={}] [room={}] [msgId={}] [server={}]",
                    queueName, message.getMessageType(), message.getRoomId(),
                    message.getMessageId(), message.getServerId());
        } catch (Exception e) {
            log.error("Unexpected error processing message from {}: {}", queueName, e.getMessage());
        }
    }
}
