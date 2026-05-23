package com.chatflow.client.load;

import com.chatflow.client.Config;
import com.chatflow.client.connection.PooledWebSocketClient;
import com.chatflow.client.connection.RoomAwareConnectionPool;
import com.chatflow.client.connection.WebSocketConnection;
import com.chatflow.client.metrics.LatencyRecord;
import com.chatflow.client.metrics.PerformanceMetrics;
import com.chatflow.client.model.GeneratedMessage;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Pulls {@link GeneratedMessage}s from the shared queue and sends them through
 * the per-room connection pool.
 *
 * <p><b>A4 optimization: Shared connections.</b>
 *
 * <p>Previously, each send cycle exclusively borrowed a connection, sent one
 * message, waited for the ACK, and returned the connection. This meant at most
 * 520 concurrent in-flight messages across all threads.
 *
 * <p>Now, connections are accessed via {@code getShared(roomId)} (non-exclusive,
 * round-robin). Multiple worker threads can hold references to the same
 * connection simultaneously. The pipelined {@code send()} in
 * {@link WebSocketConnection} serializes only the actual write; ACK waits
 * happen concurrently. This allows all 512 threads to have messages in flight
 * at the same time, with effective pipelining on shared connections.
 */
public class WorkerThread implements Runnable {

    private final BlockingQueue<GeneratedMessage> messageQueue;
    private final RoomAwareConnectionPool         connectionPool;
    private final PerformanceMetrics              metrics;
    private final int                             messagesToSend;

    public WorkerThread(BlockingQueue<GeneratedMessage> messageQueue,
                        RoomAwareConnectionPool connectionPool,
                        PerformanceMetrics metrics,
                        int messagesToSend,
                        String threadName) {
        this.messageQueue   = messageQueue;
        this.connectionPool = connectionPool;
        this.metrics        = metrics;
        this.messagesToSend = messagesToSend;
    }

    @Override
    public void run() {
        int sentCount = 0;
        while (sentCount < messagesToSend) {
            if (Thread.currentThread().isInterrupted()) break;

            GeneratedMessage message = pollMessage();
            if (message == null) continue;

            SendAttemptResult result = sendWithRetry(message);

            if (result.isSuccess()) {
                sentCount++;
                metrics.recordSuccess();
                metrics.recordLatency(LatencyRecord.success(
                        result.getSendTimestamp(),
                        message.getMessage().getMessageType(),
                        result.getLatencyMs(),
                        message.getRoomId()));
            } else {
                metrics.recordFailure();
                metrics.recordLatency(result.isTimeout()
                        ? LatencyRecord.timeout(result.getSendTimestamp(),
                                message.getMessage().getMessageType(),
                                message.getRoomId())
                        : LatencyRecord.error(result.getSendTimestamp(),
                                message.getMessage().getMessageType(),
                                message.getRoomId()));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Retry loop using shared connections
    // -------------------------------------------------------------------------

    private SendAttemptResult sendWithRetry(GeneratedMessage message) {
        long    sendTimestamp  = 0;
        boolean lastWasTimeout = false;

        for (int attempt = 0; attempt < Config.MAX_RETRIES; attempt++) {
            sendTimestamp = System.currentTimeMillis();
            if (attempt > 0) metrics.recordRetry();

            // Use shared (non-exclusive) connection access
            PooledWebSocketClient client = connectionPool.getShared(message.getRoomId());
            if (client == null) break;

            WebSocketConnection.SendResult sendResult = client.sendMessage(message);

            if (sendResult.isSuccess()) {
                // No return needed; connection is shared, not borrowed
                return SendAttemptResult.success(sendTimestamp, sendResult.getLatencyMs());
            }

            lastWasTimeout = sendResult.isTimeout();
            if (hasMoreRetries(attempt)) sleepBackoff(attempt + 1);
        }

        return lastWasTimeout
                ? SendAttemptResult.timeout(sendTimestamp)
                : SendAttemptResult.error(sendTimestamp);
    }

    private GeneratedMessage pollMessage() {
        try {
            return messageQueue.poll(100, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private boolean hasMoreRetries(int attempt) { return attempt < Config.MAX_RETRIES - 1; }

    private void sleepBackoff(int attempt) {
        try {
            Thread.sleep(Config.INITIAL_BACKOFF_MS * (1L << (attempt - 1)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------------------
    // Value object
    // -------------------------------------------------------------------------

    private static class SendAttemptResult {
        private final boolean success;
        private final long    sendTimestamp;
        private final long    latencyMs;
        private final boolean timeout;

        private SendAttemptResult(boolean success, long sendTimestamp,
                                  long latencyMs, boolean timeout) {
            this.success       = success;
            this.sendTimestamp = sendTimestamp;
            this.latencyMs     = latencyMs;
            this.timeout       = timeout;
        }

        static SendAttemptResult success(long ts, long lat) { return new SendAttemptResult(true,  ts, lat, false); }
        static SendAttemptResult timeout(long ts)           { return new SendAttemptResult(false, ts, -1,  true);  }
        static SendAttemptResult error(long ts)             { return new SendAttemptResult(false, ts, -1,  false); }

        boolean isSuccess()        { return success; }
        long    getSendTimestamp() { return sendTimestamp; }
        long    getLatencyMs()     { return latencyMs; }
        boolean isTimeout()        { return timeout; }
    }
}
