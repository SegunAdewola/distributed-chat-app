package com.chatflow.consumer.persistence;

import com.chatflow.consumer.model.QueueMessage;
import java.util.List;

/**
 * Strategy interface for persisting messages to a database.
 *
 * <p>Implementations handle the actual database writes, which may include:
 * - Batching multiple messages for efficiency
 * - Retry logic with exponential backoff
 * - Circuit breaker for database failures
 * - Dead letter queue publishing for permanent failures
 *
 * <p>Thread-safe: Implementations must be safe for concurrent use by multiple
 * {@link BatchWriter} threads.
 */
public interface MessagePersister {

    /**
     * Persist a batch of messages to the database.
     *
     * <p>This method blocks until all messages in the batch are written or
     * until a permanent failure occurs (after retries exhausted).
     *
     * @param messages List of messages to persist (typically 100-5000 messages)
     * @throws Exception if persistence fails after all retry attempts
     */
    void persistBatch(List<QueueMessage> messages) throws Exception;

    /**
     * Get the name of this persister implementation for logging.
     */
    default String getName() {
        return this.getClass().getSimpleName();
    }
}
