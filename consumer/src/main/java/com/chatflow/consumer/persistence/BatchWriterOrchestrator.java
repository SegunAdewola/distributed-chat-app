package com.chatflow.consumer.persistence;

import com.chatflow.consumer.config.ConsumerConfig;
import com.chatflow.consumer.model.QueueMessage;
import com.chatflow.consumer.persistence.resilience.DatabaseCircuitBreaker;
import com.chatflow.consumer.persistence.resilience.DeadLetterPublisher;
import com.chatflow.consumer.persistence.resilience.ExponentialBackoff;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Manages the lifecycle of {@link BatchWriter} threads.
 *
 * <p>Responsibilities:
 * <ol>
 *   <li>Create shared {@link BlockingQueue} for messages awaiting persistence</li>
 *   <li>Start N {@link BatchWriter} threads (configurable)</li>
 *   <li>On shutdown, signal all threads to stop and join them</li>
 * </ol>
 *
 * <p>Thread pool sizing:
 * - 4 threads (default) → handles ~8,000 msg/s with batch=1000
 * - 8 threads → handles ~16,000 msg/s
 * - 16 threads → handles ~32,000 msg/s (likely overkill for assignment)
 */
@Component
public class BatchWriterOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(BatchWriterOrchestrator.class);

    private final ConsumerConfig config;
    private final MessagePersister persister;
    private final DatabaseCircuitBreaker circuitBreaker;
    private final ExponentialBackoff exponentialBackoff;
    private final DeadLetterPublisher dlqPublisher;
    private final PersistenceMetrics metrics;

    private final List<BatchWriter> batchWriters = new ArrayList<>();
    private final List<Thread> writerThreads = new ArrayList<>();
    private BlockingQueue<QueueMessage> batchWriterQueue;

    public BatchWriterOrchestrator(ConsumerConfig config,
                                   MessagePersister persister,
                                   DatabaseCircuitBreaker circuitBreaker,
                                   ExponentialBackoff exponentialBackoff,
                                   DeadLetterPublisher dlqPublisher,
                                   PersistenceMetrics metrics) {
        this.config = config;
        this.persister = persister;
        this.circuitBreaker = circuitBreaker;
        this.exponentialBackoff = exponentialBackoff;
        this.dlqPublisher = dlqPublisher;
        this.metrics = metrics;
    }

    /**
     * Expose the queue as a Spring bean so DeliveryProcessor can inject it.
     */
    @Bean
    public BlockingQueue<QueueMessage> batchWriterQueue() {
        if (batchWriterQueue == null) {
            batchWriterQueue = new LinkedBlockingQueue<>(config.persistenceQueueCapacity);
            log.info("Created BatchWriter queue with capacity: {}", config.persistenceQueueCapacity);
        }
        return batchWriterQueue;
    }

    @PostConstruct
    public void start() {
        log.info("BatchWriterOrchestrator starting {} threads, batch size: {}, flush: {}ms",
                config.persistenceWriterThreads,
                config.persistenceBatchSize,
                config.persistenceFlushIntervalMs);

        batchWriterQueue(); // Ensure queue is created

        for (int i = 0; i < config.persistenceWriterThreads; i++) {
            BatchWriter writer = new BatchWriter(
                    "batch-writer-" + i,
                    batchWriterQueue,
                    persister,
                    circuitBreaker,
                    exponentialBackoff,
                    dlqPublisher,
                    metrics,
                    config.persistenceBatchSize,
                    config.persistenceFlushIntervalMs
            );

            batchWriters.add(writer);

            Thread thread = new Thread(writer, "batch-writer-" + i);
            thread.setDaemon(false);
            writerThreads.add(thread);
            thread.start();
        }

        log.info("BatchWriterOrchestrator started {} threads running", config.persistenceWriterThreads);
    }

    @PreDestroy
    public void stop() {
        log.info("BatchWriterOrchestrator shutting down {} threads...", config.persistenceWriterThreads);

        // Signal all threads to stop
        batchWriters.forEach(BatchWriter::shutdown);

        // Wait for threads to drain remaining messages
        for (Thread thread : writerThreads) {
            try {
                thread.join(10_000);  // 10 second timeout per thread
                
                if (thread.isAlive()) {
                    log.warn("Thread {} did not terminate within 10s", thread.getName());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // Log final metrics
        metrics.logFinalSummary();

        log.info("BatchWriterOrchestrator shutdown complete");
    }

    /**
     * Get current queue size for monitoring.
     */
    public int getQueueSize() {
        return batchWriterQueue != null ? batchWriterQueue.size() : 0;
    }

    /**
     * Get queue capacity for health checks.
     */
    public int getQueueCapacity() {
        return config.persistenceQueueCapacity;
    }
}
