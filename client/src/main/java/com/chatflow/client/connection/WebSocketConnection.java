package com.chatflow.client.connection;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manages a single WebSocket connection with pipelined send support.
 *
 * <p><b>A4 optimization: Send pipelining.</b>
 *
 * <p>Previously, {@code send()} was fully {@code synchronized}, allowing only
 * 1 in-flight message per connection. Thread A had to complete its entire
 * send-wait-for-ACK cycle before Thread B could begin. This capped throughput
 * at {@code connections / RTT}.
 *
 * <p>Now, the send lock ({@code sendLock}) only covers the actual
 * {@code session.sendMessage()} call (required because Spring's
 * WebSocketSession is not thread-safe for concurrent writes). The ACK wait
 * happens outside the lock. A queue of {@link CountDownLatch}es tracks
 * pending ACKs. The response handler polls from the queue in FIFO order
 * (WebSocket guarantees ordered delivery).
 *
 * <p>This allows multiple threads to have messages in-flight on the same
 * connection simultaneously:
 * <ol>
 *   <li>Thread A acquires sendLock, sends message, releases sendLock, awaits latch A</li>
 *   <li>Thread B acquires sendLock, sends message, releases sendLock, awaits latch B</li>
 *   <li>Server ACK for A arrives, handler polls and counts down latch A</li>
 *   <li>Server ACK for B arrives, handler polls and counts down latch B</li>
 * </ol>
 */
public class WebSocketConnection {

    private static final int CONNECTION_TIMEOUT_SECONDS = 10;
    private static final int MESSAGE_ACK_TIMEOUT_SECONDS = 5;

    private final WebSocketClient client;
    private volatile WebSocketSession session;
    private final AtomicBoolean isConnected;
    private final AtomicLong lastActivity;
    private int currentRoomId;

    private CountDownLatch connectLatch;

    /** Ordered queue of pending ACK latches. FIFO matches WebSocket message ordering. */
    private final ConcurrentLinkedQueue<CountDownLatch> pendingAcks = new ConcurrentLinkedQueue<>();

    /** Lock that serializes only the session.sendMessage() call, not the ACK wait. */
    private final Object sendLock = new Object();

    private final String serverHost;
    private final int serverPort;

    public WebSocketConnection(String serverHost, int serverPort) {
        this.serverHost = serverHost;
        this.serverPort = serverPort;
        this.client = new StandardWebSocketClient();
        this.isConnected = new AtomicBoolean(false);
        this.lastActivity = new AtomicLong(System.currentTimeMillis());
        this.currentRoomId = -1;
    }

    /**
     * Connect to a specific chat room.
     */
    public boolean connect(int roomId) {
        closeSession();

        try {
            String url = "ws://" + serverHost + ":" + serverPort + "/chat/" + roomId;
            connectLatch = new CountDownLatch(1);
            WebSocketHandler handler = new WebSocketHandler();

            session = client.execute(handler, url).get(CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            boolean connected = connectLatch.await(CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (connected && session != null && session.isOpen()) {
                currentRoomId = roomId;
                return true;
            } else {
                return false;
            }

        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Send a message with pipelined ACK wait.
     *
     * <p>The sendLock is held only during the actual session write. The ACK
     * wait happens outside the lock, allowing other threads to pipeline
     * their sends on this connection.
     */
    public SendResult send(String json) {
        if (!isConnected.get() || session == null || !session.isOpen()) {
            return SendResult.error();
        }

        CountDownLatch latch = new CountDownLatch(1);
        pendingAcks.offer(latch);

        long sendTime = System.currentTimeMillis();

        try {
            synchronized (sendLock) {
                session.sendMessage(new TextMessage(json));
            }
            updateActivity();
        } catch (Exception e) {
            // Remove our latch since the send failed
            pendingAcks.remove(latch);
            return SendResult.error();
        }

        // Wait for ACK outside the send lock (allows pipelining)
        try {
            boolean acknowledged = latch.await(MESSAGE_ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (acknowledged) {
                long latency = System.currentTimeMillis() - sendTime;
                return SendResult.success(latency);
            } else {
                // Timeout: remove stale latch to prevent queue buildup
                pendingAcks.remove(latch);
                return SendResult.timeout();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pendingAcks.remove(latch);
            return SendResult.error();
        }
    }

    public boolean isConnected() {
        return isConnected.get() && session != null && session.isOpen();
    }

    public int getCurrentRoomId() {
        return currentRoomId;
    }

    public void close() {
        closeSession();
    }

    private void closeSession() {
        isConnected.set(false);

        // Drain any pending latches so blocked threads wake up
        CountDownLatch stale;
        while ((stale = pendingAcks.poll()) != null) {
            stale.countDown();
        }

        if (session != null && session.isOpen()) {
            try {
                session.close();
            } catch (Exception e) {
                // Ignore close errors
            }
        }

        session = null;
    }

    private void updateActivity() {
        lastActivity.set(System.currentTimeMillis());
    }

    public long getTimeSinceLastActivity() {
        return System.currentTimeMillis() - lastActivity.get();
    }

    /**
     * Result of a send operation.
     */
    public static class SendResult {
        private final boolean success;
        private final long latencyMs;
        private final boolean timeout;

        private SendResult(boolean success, long latencyMs, boolean timeout) {
            this.success = success;
            this.latencyMs = latencyMs;
            this.timeout = timeout;
        }

        public static SendResult success(long latencyMs) {
            return new SendResult(true, latencyMs, false);
        }

        public static SendResult timeout() {
            return new SendResult(false, -1, true);
        }

        public static SendResult error() {
            return new SendResult(false, -1, false);
        }

        public boolean isSuccess()    { return success; }
        public long    getLatencyMs() { return latencyMs; }
        public boolean isTimeout()    { return timeout; }
    }

    /**
     * Handles WebSocket lifecycle events and ACK resolution.
     *
     * <p>On each incoming text message (server ACK), polls the oldest pending
     * latch from the queue and counts it down. WebSocket guarantees ordered
     * delivery, so the FIFO latch queue always matches the correct ACK to
     * the correct send.
     */
    private class WebSocketHandler extends TextWebSocketHandler {
        @Override
        public void afterConnectionEstablished(WebSocketSession session) {
            isConnected.set(true);
            updateActivity();
            connectLatch.countDown();
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            updateActivity();
            CountDownLatch latch = pendingAcks.poll();
            if (latch != null) {
                latch.countDown();
            }
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            isConnected.set(false);
            // Wake all blocked senders
            CountDownLatch stale;
            while ((stale = pendingAcks.poll()) != null) {
                stale.countDown();
            }
        }

        @Override
        public void handleTransportError(WebSocketSession session, Throwable exception) {
            isConnected.set(false);
            CountDownLatch stale;
            while ((stale = pendingAcks.poll()) != null) {
                stale.countDown();
            }
        }
    }
}
