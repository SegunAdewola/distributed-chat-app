package com.chatflow.consumer.processing;

import java.util.concurrent.BlockingQueue;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.chatflow.consumer.model.QueueMessage;
import com.chatflow.consumer.persistence.PersistenceMetrics;
import com.chatflow.consumer.state.RoomManager;

/**
 * Primary {@link MessageProcessor} a Decorator over {@link LoggingProcessor}.
 *
 * <p>Spring injects this wherever {@link MessageProcessor} is required because of
 * {@code @Primary}. {@link LoggingProcessor} is still a {@code @Component} and is
 * injected here explicitly, keeping it independently testable.
 *
 * <p>Pipeline per message (the earlier iteration):
 * <ol>
 *   <li>{@link LoggingProcessor#process} metrics + DEBUG log</li>
 *   <li>{@link RoomManager#recordDelivery} room sessions, active users, lag tracking</li>
 *   <li>Enqueue to {@code batchWriterQueue} non-blocking offer to persistence layer</li>
 * </ol>
 *
 * <p>Thread safety: all delegates are independently thread-safe; this class adds no
 * shared mutable state.
 */
@Component
@Primary
public class DeliveryProcessor implements MessageProcessor {

    private static final Logger log = LoggerFactory.getLogger(DeliveryProcessor.class);

    private final LoggingProcessor loggingProcessor;
    private final RoomManager roomManager;
    
    // A3: Optional injection - only present if persistence layer configured
    @Autowired(required = false)
    private BlockingQueue<QueueMessage> batchWriterQueue;
    
    @Autowired(required = false)
    private PersistenceMetrics persistenceMetrics;

    public DeliveryProcessor(LoggingProcessor loggingProcessor, RoomManager roomManager) {
        this.loggingProcessor = loggingProcessor;
        this.roomManager = roomManager;
    }

    /**
     * Process message through all stages.
     * Metrics first, then state update, then persistence enqueue.
     * Must not throw all delegates handle exceptions internally.
     */
    @Override
    public void process(QueueMessage message, String queueName) {
        // Stage 1: Metrics 
        loggingProcessor.process(message, queueName);
        
        // Stage 2: State tracking 
        roomManager.recordDelivery(message);
        
        // Stage 3: Persistence enqueue 
        if (batchWriterQueue != null) {
            boolean enqueued = batchWriterQueue.offer(message);
            
            if (!enqueued) {
                log.warn("BatchWriter queue full, dropping message {} (room: {})",
                        message.getMessageId(), message.getRoomId());
                
                if (persistenceMetrics != null) {
                    persistenceMetrics.recordFailure();
                }
            }
        }
    }
}
