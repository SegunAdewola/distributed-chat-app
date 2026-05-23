package com.chatflow.consumer.persistence;

import com.chatflow.consumer.model.QueueMessage;
import com.chatflow.consumer.persistence.resilience.DatabaseCircuitBreaker;
import com.chatflow.consumer.persistence.resilience.DeadLetterPublisher;
import com.chatflow.consumer.persistence.resilience.ExponentialBackoff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background thread that drains messages from a queue and persists them in batches.
 *
 * <p>Batching Strategy:
 * - Flush when: {@code batchSize} messages accumulated OR {@code flushIntervalMs} elapsed
 * - Whichever condition is met first triggers a write
 *
 * <p>Error Handling:
 * <ol>
 *   <li>Circuit breaker wraps all writes</li>
 *   <li>Exponential backoff retries failed writes (3 attempts)</li>
 *   <li>Permanent failures → dead letter queue</li>
 * </ol>
 *
 * <p>Lifecycle:
 * - Start: {@code new Thread(batchWriter).start()}
 * - Stop: {@code batchWriter.shutdown()}, then {@code thread.join()}
 */
public class BatchWriter implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(BatchWriter.class);

    private final String threadName;
    private final BlockingQueue<QueueMessage> queue;
    private final MessagePersister persister;
    private final DatabaseCircuitBreaker circuitBreaker;
    private final ExponentialBackoff exponentialBackoff;
    private final DeadLetterPublisher dlqPublisher;
    private final PersistenceMetrics metrics;
    private final int batchSize;
    private final long flushIntervalMs;
    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    public BatchWriter(String threadName,
                       BlockingQueue<QueueMessage> queue,
                       MessagePersister persister,
                       DatabaseCircuitBreaker circuitBreaker,
                       ExponentialBackoff exponentialBackoff,
                       DeadLetterPublisher dlqPublisher,
                       PersistenceMetrics metrics,
                       int batchSize,
                       long flushIntervalMs) {
        this.threadName = threadName;
        this.queue = queue;
        this.persister = persister;
        this.circuitBreaker = circuitBreaker;
        this.exponentialBackoff = exponentialBackoff;
        this.dlqPublisher = dlqPublisher;
        this.metrics = metrics;
        this.batchSize = batchSize;
        this.flushIntervalMs = flushIntervalMs;
    }

    @Override
    public void run() {
        log.info("{} started - batch size: {}, flush interval: {}ms",
                threadName, batchSize, flushIntervalMs);

        List<QueueMessage> batch = new ArrayList<>(batchSize);
        long lastFlushTime = System.currentTimeMillis();

        while (!shutdown.get() || !queue.isEmpty()) {
            try {
                // Poll with timeout to allow periodic flush checks
                QueueMessage msg = queue.poll(100, TimeUnit.MILLISECONDS);

                if (msg != null) {
                    batch.add(msg);
                }

                long now = System.currentTimeMillis();
                boolean timeToFlush = (now - lastFlushTime) >= flushIntervalMs;
                boolean batchFull = batch.size() >= batchSize;

                if ((batchFull || timeToFlush) && !batch.isEmpty()) {
                    flushBatch(batch);
                    batch.clear();
                    lastFlushTime = now;
                }

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.info("{} interrupted - draining remaining messages", threadName);
                break;
            }
        }

        // Final flush on shutdown
        if (!batch.isEmpty()) {
            log.info("{} final flush: {} messages", threadName, batch.size());
            flushBatch(batch);
        }

        log.info("{} stopped", threadName);
    }

    /**
     * Flush batch to Cassandra with circuit breaker + retry + DLQ.
     */
    private void flushBatch(List<QueueMessage> batch) {
        long startTime = System.currentTimeMillis();

        try {
            // Wrap in circuit breaker
            circuitBreaker.execute(() -> {
                // Retry with exponential backoff
                exponentialBackoff.retry(() -> {
                    persister.persistBatch(batch);
                });
            });

            long latency = System.currentTimeMillis() - startTime;
            metrics.recordSuccess(latency);

            if (log.isDebugEnabled()) {
                log.debug("{} flushed {} messages in {}ms",
                        threadName, batch.size(), latency);
            }

        } catch (DatabaseCircuitBreaker.CircuitBreakerOpenException e) {
            // Circuit breaker is OPEN - send to DLQ immediately
            log.warn("{} circuit breaker OPEN - {} messages → DLQ", threadName, batch.size());
            metrics.recordCircuitBreakerTrip();
            
            for (QueueMessage msg : batch) {
                dlqPublisher.publish(msg, "Circuit breaker OPEN");
                metrics.recordDLQPublish();
            }

        } catch (Exception e) {
            // All retries exhausted - send to DLQ
            log.error("{} batch write failed after retries: {} - {} messages → DLQ",
                    threadName, e.getMessage(), batch.size());
            
            for (QueueMessage msg : batch) {
                dlqPublisher.publish(msg, "Write failed: " + e.getMessage());
                metrics.recordDLQPublish();
            }
            
            metrics.recordFailure();
        }
    }

    /**
     * Signal shutdown. Thread will drain remaining queue messages before stopping.
     */
    public void shutdown() {
        shutdown.set(true);
    }

    /**
     * Check if thread is still running.
     */
    public boolean isShutdown() {
        return shutdown.get();
    }
}
