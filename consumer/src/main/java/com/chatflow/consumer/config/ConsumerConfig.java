package com.chatflow.consumer.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Centralises all consumer tuning parameters in one place.
 *
 * <p>Any class that needs a configuration value injects {@code ConsumerConfig}
 * rather than scattering {@code @Value} annotations throughout the codebase.
 * This makes it easy to see all tuneable parameters at a glance and reason
 * about their interactions.
 *
 * <p>an earlier iteration tuning: thread count (10, 20, 40, 80), prefetch count
 * <p>the earlier iteration tuning: batch size (100, 500, 1000, 5000), flush interval, writer threads
 */
@Component
public class ConsumerConfig {

    // =========================================================================
    // RabbitMQ Configuration ()
    // =========================================================================

    /** Number of room queues to consume from. Must match {@code rabbitmq.room.count} on server-v2. */
    @Value("${rabbitmq.room.count:20}")
    public int roomCount;

    /**
     * Number of consumer threads.
     *
     * <p>Each thread is assigned {@code roomCount / threadCount} queues (round-robin).
     * an earlier iteration required testing: 10, 20, 40, 80.
     */
    @Value("${consumer.thread.count:10}")
    public int threadCount;

    /**
     * RabbitMQ prefetch count per consumer channel.
     *
     * <p>Controls how many unacknowledged messages RabbitMQ pushes to each channel
     * before waiting for acknowledgements. Target: flat plateau queue depth.
     */
    @Value("${consumer.prefetch.count:20}")
    public int prefetchCount;

    /**
     * How often (ms) the metrics logger prints a throughput snapshot to the log.
     */
    @Value("${consumer.metrics.log.interval.ms:10000}")
    public long metricsLogIntervalMs;

    // =========================================================================
    // Persistence Configuration ()
    // =========================================================================

    /**
     * Batch size for database writes.
     *
     * <p>the earlier iteration requires testing: 100, 500, 1000, 5000
     * <p>Larger batches = higher throughput, higher latency
     * <p>Smaller batches = lower latency, lower throughput
     * <p>Target: 1000 (balances both)
     */
    @Value("${consumer.persistence.batch-size:1000}")
    public int persistenceBatchSize;

    /**
     * Maximum time (ms) to wait before flushing a partial batch.
     *
     * <p>the earlier iteration requires testing: 100ms, 500ms, 1000ms
     * <p>Ensures messages are persisted even when batch is not full.
     */
    @Value("${consumer.persistence.flush-interval-ms:500}")
    public long persistenceFlushIntervalMs;

    /**
     * Number of BatchWriter threads.
     *
     * <p>Each thread drains from the shared BatchWriterQueue and writes to Cassandra.
     * <p>Recommended: 4-16 threads depending on Cassandra write capacity.
     */
    @Value("${consumer.persistence.writer-threads:4}")
    public int persistenceWriterThreads;

    /**
     * Capacity of the BlockingQueue between RabbitMQ consumers and BatchWriters.
     *
     * <p>If full, DeliveryProcessor will drop messages (logged as warning).
     * <p>Size guideline: ~10-20 seconds of message buffer at peak throughput.
     * <p>Example: 8,000 msg/s × 10s = 80,000 capacity
     */
    @Value("${consumer.persistence.queue-capacity:10000}")
    public int persistenceQueueCapacity;
}
