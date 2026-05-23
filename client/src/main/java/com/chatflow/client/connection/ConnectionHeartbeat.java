package com.chatflow.client.connection;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends periodic WebSocket pings and detects stale connections.
 *
 * <p>Runs as a daemon thread. Calls {@code onStaleCallback} when the connection
 * has been silent longer than {@code STALE_THRESHOLD_MS}, allowing
 * {@link PooledWebSocketClient} to close and replace the connection.
 */
public class ConnectionHeartbeat {

    private static final long PING_INTERVAL_MS   = 30_000;
    private static final long STALE_THRESHOLD_MS = 60_000;

    private final ActivityTracker activityTracker;
    private final PingSender      pingSender;
    private final Runnable        onStaleCallback;
    private final AtomicBoolean   running = new AtomicBoolean(false);
    private Thread heartbeatThread;

    public ConnectionHeartbeat(ActivityTracker activityTracker,
                               PingSender pingSender,
                               Runnable onStaleCallback) {
        this.activityTracker = activityTracker;
        this.pingSender      = pingSender;
        this.onStaleCallback = onStaleCallback;
    }

    public void start(int roomId) {
        stop();
        running.set(true);
        heartbeatThread = new Thread(this::runHeartbeat, "Heartbeat-Room-" + roomId);
        heartbeatThread.setDaemon(true);
        heartbeatThread.start();
    }

    public void stop() {
        running.set(false);
        if (heartbeatThread != null && heartbeatThread.isAlive()) {
            heartbeatThread.interrupt();
            try { heartbeatThread.join(1_000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runHeartbeat() {
        while (running.get()) {
            try {
                // Intentional: this is a timer loop sleep IS the mechanism.
                // InterruptedException is caught and used as the clean exit path.
                Thread.sleep(PING_INTERVAL_MS);
                if (!running.get()) break;
                if (activityTracker.getTimeSinceLastActivity() > STALE_THRESHOLD_MS) {
                    if (onStaleCallback != null) onStaleCallback.run();
                    break;
                }
                pingSender.sendPing();
            } catch (InterruptedException e) {
                break;  // stop() interrupted us exit cleanly
            } catch (Exception e) {
                running.set(false);
            }
        }
    }

    /** Tracks time since last WebSocket activity on the connection. */
    public interface ActivityTracker {
        long getTimeSinceLastActivity();
    }

    /** Sends a WebSocket ping frame. */
    public interface PingSender {
        void sendPing() throws Exception;
    }
}
