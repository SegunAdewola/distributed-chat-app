package com.chatflow.server.messaging;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe pool of AMQP channels over a single shared RabbitMQ connection.
 *
 * <p>Design rationale:
 * <ul>
 *   <li>One AMQP Connection per server process (TCP-level, expensive to create).</li>
 *   <li>Many channels per connection (multiplexed, cheap to create).</li>
 *   <li>Channels are NOT thread-safe; a channel must only be used by one thread
 *       at a time. This pool enforces that via borrow/return semantics.</li>
 * </ul>
 *
 * <p>Recovery:
 * If the connection recovers after a network interruption, all existing channel
 * objects are invalidated. Call {@link #rebuildPool()} from the
 * {@code ConnectionRecoveryListener} registered in {@code RabbitMQConfig}.
 */
public class ChannelPool {

    private static final Logger log = LoggerFactory.getLogger(ChannelPool.class);
    private static final int BORROW_TIMEOUT_SECONDS = 5;

    private final Connection             connection;
    private final int                    poolSize;
    private final BlockingQueue<Channel> pool;

    /**
     * Creates the pool and pre-fills it with open channels.
     *
     * @param connection Live AMQP connection (should have auto-recovery enabled).
     * @param poolSize   Number of channels to maintain.
     */
    public ChannelPool(Connection connection, int poolSize) {
        this.connection = connection;
        this.poolSize   = poolSize;
        this.pool       = new LinkedBlockingQueue<>(poolSize);
        initPool();
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Borrow a channel from the pool. Blocks up to {@code BORROW_TIMEOUT_SECONDS}.
     *
     * <p>The caller MUST return or replace the channel after use never discard
     * a borrowed channel without calling {@link #returnChannel} or {@link #replaceChannel}.
     *
     * @return An open AMQP channel.
     * @throws PublishException if no channel becomes available within the timeout.
     */
    public Channel borrowChannel() throws PublishException {
        try {
            Channel channel = pool.poll(BORROW_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (channel == null) {
                throw new PublishException(
                        "Channel pool exhausted no channel available after "
                        + BORROW_TIMEOUT_SECONDS + "s. Pool size: " + poolSize);
            }
            if (!channel.isOpen()) {
                log.warn("Borrowed channel was closed replacing transparently");
                return openFreshChannel();
            }
            return channel;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PublishException("Interrupted while waiting for a channel", e);
        }
    }

    /**
     * Return a channel to the pool after successful use.
     *
     * <p>If the channel is no longer open, it is replaced with a fresh channel
     * automatically rather than returning a dead channel to the pool.
     *
     * @param channel The channel to return.
     */
    public void returnChannel(Channel channel) {
        if (channel == null) return;

        if (!channel.isOpen()) {
            log.warn("Returned channel is closed replacing with a fresh one");
            replaceWithFreshChannel();
            return;
        }

        try {
            pool.put(channel);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while returning channel channel will not be reused");
        }
    }

    /**
     * Discard a broken channel and add a replacement to the pool.
     *
     * <p>Call this instead of {@link #returnChannel} when the channel has failed
     * (e.g. an IOException was thrown during {@code basicPublish}).
     *
     * @param broken The channel that failed (will be closed if still open).
     */
    public void replaceChannel(Channel broken) {
        closeSilently(broken);
        replaceWithFreshChannel();
    }

    /**
     * Drain the pool and rebuild all channels from the current connection.
     *
     * <p>Called by the {@code ConnectionRecoveryListener} after the AMQP connection
     * recovers all old channel objects are invalid after recovery.
     */
    public void rebuildPool() {
        log.info("Rebuilding channel pool after connection recovery...");
        while (!pool.isEmpty()) {
            closeSilently(pool.poll());
        }
        initPool();
        log.info("Channel pool rebuilt with {} channels", pool.size());
    }

    /**
     * Close all channels in the pool. Called by Spring on application shutdown.
     */
    public void shutdown() {
        log.info("Shutting down ChannelPool ({} channels)...", pool.size());
        Channel channel;
        while ((channel = pool.poll()) != null) {
            closeSilently(channel);
        }
    }

    /** Number of immediately available channels (for health/metrics endpoints). */
    public int availableChannels() {
        return pool.size();
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private void initPool() {
        int created = 0;
        for (int i = 0; i < poolSize; i++) {
            try {
                pool.put(connection.createChannel());
                created++;
            } catch (Exception e) {
                log.error("Failed to create channel {}/{}: {}", i + 1, poolSize, e.getMessage());
            }
        }
        log.info("ChannelPool initialized with {}/{} channels", created, poolSize);
    }

    private Channel openFreshChannel() throws PublishException {
        try {
            return connection.createChannel();
        } catch (IOException e) {
            throw new PublishException("Failed to open replacement channel", e);
        }
    }

    private void replaceWithFreshChannel() {
        try {
            pool.put(connection.createChannel());
        } catch (Exception e) {
            log.error("Failed to create replacement channel pool will be one short: {}",
                    e.getMessage());
        }
    }

    private void closeSilently(Channel channel) {
        if (channel != null && channel.isOpen()) {
            try { channel.close(); } catch (Exception ignored) {}
        }
    }
}
