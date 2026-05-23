package com.chatflow.consumer.pipeline;

import com.chatflow.consumer.config.ConsumerConfig;
import com.chatflow.consumer.metrics.ConsumerMetrics;
import com.chatflow.consumer.processing.MessageProcessor;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Manages the lifecycle of {@link RoomConsumerThread}s.
 *
 * <p>Responsibilities:
 * <ol>
 *   <li>Distribute room queues evenly across N consumer threads (round-robin).</li>
 *   <li>Open a dedicated AMQP channel for each thread from the shared connection.</li>
 *   <li>Start a periodic metrics logger.</li>
 *   <li>On shutdown, signal all threads to stop, join them, close channels, and
 *       print a final metrics summary.</li>
 * </ol>
 *
 * <p>Room assignment example with 10 threads and 20 rooms:
 * <pre>
 *   consumer-0 → room.1,  room.11
 *   consumer-1 → room.2,  room.12
 *   ...
 *   consumer-9 → room.10, room.20
 * </pre>
 */
@Component
public class ConsumerOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(ConsumerOrchestrator.class);

    private final Connection        connection;
    private final ConsumerConfig    config;
    private final MessageProcessor  processor;
    private final ConsumerMetrics   metrics;

    private final List<RoomConsumerThread> consumerThreads = new ArrayList<>();
    private final List<Thread>             javaThreads     = new ArrayList<>();
    private final List<Channel>            channels        = new ArrayList<>();
    private ScheduledExecutorService       metricsExecutor;

    /**
     * @param connection Shared AMQP connection from {@code RabbitMQConsumerConfig}.
     * @param config     Consumer tuning parameters (thread count, prefetch, intervals).
     * @param processor  Strategy for processing each consumed message Spring injects
     *                   {@code DeliveryProcessor} because it is {@code @Primary}.
     * @param metrics    Thread-safe metrics tracker.
     */
    public ConsumerOrchestrator(Connection connection,
                                ConsumerConfig config,
                                MessageProcessor processor,
                                ConsumerMetrics metrics) {
        this.connection = connection;
        this.config     = config;
        this.processor  = processor;
        this.metrics    = metrics;
    }

    @PostConstruct
    public void start() throws IOException {
        log.info("ConsumerOrchestrator starting {} threads, {} rooms, prefetch={}",
                config.threadCount, config.roomCount, config.prefetchCount);

        List<List<String>> assignments = buildQueueAssignments();

        for (int i = 0; i < config.threadCount; i++) {
            Channel channel = connection.createChannel();
            channels.add(channel);

            RoomConsumerThread consumer = new RoomConsumerThread(
                    "consumer-" + i, assignments.get(i), channel, processor, config.prefetchCount);
            consumerThreads.add(consumer);

            Thread thread = new Thread(consumer, "consumer-" + i);
            thread.setDaemon(false);
            javaThreads.add(thread);
            thread.start();
        }

        startMetricsLogger();
        log.info("ConsumerOrchestrator started {} threads running", config.threadCount);
    }

    @PreDestroy
    public void stop() {
        log.info("ConsumerOrchestrator shutting down {} threads...", config.threadCount);

        if (metricsExecutor != null) metricsExecutor.shutdownNow();
        consumerThreads.forEach(RoomConsumerThread::stop);

        for (Thread t : javaThreads) {
            try {
                t.join(5_000);
                if (t.isAlive()) log.warn("Thread {} did not terminate within 5s", t.getName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        channels.forEach(this::closeChannelSilently);
        metrics.logFinalSummary();
        log.info("ConsumerOrchestrator shutdown complete");
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private List<List<String>> buildQueueAssignments() {
        List<List<String>> assignments = new ArrayList<>();
        for (int i = 0; i < config.threadCount; i++) assignments.add(new ArrayList<>());
        for (int roomId = 1; roomId <= config.roomCount; roomId++) {
            assignments.get((roomId - 1) % config.threadCount).add("room." + roomId);
        }
        for (int i = 0; i < config.threadCount; i++) {
            log.info("consumer-{} assigned: {}", i, assignments.get(i));
        }
        return assignments;
    }

    private void startMetricsLogger() {
        metricsExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metrics-logger");
            t.setDaemon(true);
            return t;
        });
        metricsExecutor.scheduleAtFixedRate(metrics::logSnapshot,
                config.metricsLogIntervalMs, config.metricsLogIntervalMs, TimeUnit.MILLISECONDS);
        log.info("Metrics logger started interval: {}ms", config.metricsLogIntervalMs);
    }

    private void closeChannelSilently(Channel channel) {
        try {
            if (channel != null && channel.isOpen()) channel.close();
        } catch (Exception ignored) {}
    }
}
