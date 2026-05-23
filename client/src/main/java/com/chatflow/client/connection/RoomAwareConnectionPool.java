package com.chatflow.client.connection;

import com.chatflow.client.Config;
import com.chatflow.client.metrics.PerformanceMetrics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-room WebSocket connection pool with shared access support.
 *
 * <p><b>A4 optimization: Shared (non-exclusive) access.</b>
 *
 * <p>Previously, worker threads exclusively borrowed a connection (removing it
 * from the pool), sent one message, then returned it. With the pipelining
 * support in {@link WebSocketConnection}, multiple threads can safely use the
 * same connection concurrently (sends are serialized internally; ACK waits
 * happen in parallel).
 *
 * <p>{@link #getShared(int)} returns a connection via round-robin without
 * removing it from the pool. This eliminates pool contention and allows all
 * 512 worker threads to send simultaneously across 520 connections, with
 * multiple in-flight messages per connection.
 *
 * <p>The exclusive borrow/return API is retained for backward compatibility
 * and reconnection handling.
 */
public class RoomAwareConnectionPool {

    private static final int BORROW_TIMEOUT_SECONDS = 10;

    /** Pool-based storage (for borrow/return and initial connection management). */
    private final Map<Integer, BlockingQueue<PooledWebSocketClient>> roomPools;

    /** Array-based storage for shared round-robin access. */
    private final Map<Integer, List<PooledWebSocketClient>> roomConnections;
    private final Map<Integer, AtomicInteger> roomCounters;

    private final int              connectionsPerRoom;
    private final PerformanceMetrics metrics;
    private final String           serverHost;
    private final int              serverPort;

    public RoomAwareConnectionPool(PerformanceMetrics metrics, int connectionsPerRoom,
                                   String serverHost, int serverPort) {
        this.metrics             = metrics;
        this.connectionsPerRoom  = connectionsPerRoom;
        this.serverHost          = serverHost;
        this.serverPort          = serverPort;
        this.roomPools           = new HashMap<>();
        this.roomConnections     = new HashMap<>();
        this.roomCounters        = new HashMap<>();
        initAllRooms();
    }

    // -------------------------------------------------------------------------
    // Shared (non-exclusive) access (A4 primary path)
    // -------------------------------------------------------------------------

    /**
     * Get a connection for the given room via round-robin, without removing
     * it from the pool. Multiple threads may hold references to the same
     * connection simultaneously.
     *
     * <p>If the selected connection is dead, attempts the next one in the
     * ring. After a full cycle with no live connection, creates an emergency
     * connection.
     *
     * @param roomId Target room (1-20).
     * @return A connected PooledWebSocketClient (shared, not exclusive).
     */
    public PooledWebSocketClient getShared(int roomId) {
        List<PooledWebSocketClient> connections = roomConnections.get(roomId);
        if (connections == null || connections.isEmpty()) {
            return createConnectedClient(roomId);
        }

        AtomicInteger counter = roomCounters.get(roomId);
        int size = connections.size();

        for (int attempt = 0; attempt < size; attempt++) {
            int idx = Math.abs(counter.getAndIncrement() % size);
            PooledWebSocketClient client = connections.get(idx);
            if (client != null && client.isConnected()) {
                return client;
            }
        }

        // All connections dead; create emergency connection and add to the list
        PooledWebSocketClient fresh = createConnectedClient(roomId);
        if (fresh != null) {
            synchronized (connections) {
                connections.add(fresh);
            }
            metrics.recordReconnection();
        }
        return fresh;
    }

    // -------------------------------------------------------------------------
    // Exclusive borrow/return (backward compatibility)
    // -------------------------------------------------------------------------

    public PooledWebSocketClient borrow(int roomId) throws InterruptedException {
        BlockingQueue<PooledWebSocketClient> pool = roomPools.get(roomId);
        if (pool == null) throw new IllegalArgumentException("No pool for roomId: " + roomId);

        PooledWebSocketClient client = pool.poll(BORROW_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (client == null) {
            System.err.println("Pool for room " + roomId + " exhausted - creating emergency connection");
            return createConnectedClient(roomId);
        }

        if (!client.isConnected()) {
            boolean reconnected = client.connectToRoom(roomId);
            if (reconnected) {
                metrics.recordReconnection();
            } else {
                client.close();
                client = createConnectedClient(roomId);
            }
        }

        return client;
    }

    public void returnOrReplace(int roomId, PooledWebSocketClient client) {
        if (client == null) return;
        BlockingQueue<PooledWebSocketClient> pool = roomPools.get(roomId);
        if (pool == null) { client.close(); return; }

        if (client.isConnected()) {
            try { pool.put(client); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                client.close();
            }
        } else {
            client.close();
            PooledWebSocketClient fresh = createConnectedClient(roomId);
            if (fresh != null) {
                try {
                    pool.put(fresh);
                    metrics.recordReconnection();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fresh.close();
                }
            }
        }
    }

    /** Close all connections. Call when the load test completes. */
    public void shutdown() {
        System.out.println("RoomAwareConnectionPool: shutting down...");
        for (BlockingQueue<PooledWebSocketClient> pool : roomPools.values()) {
            PooledWebSocketClient client;
            while ((client = pool.poll()) != null) {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
        // Also close shared connections
        for (List<PooledWebSocketClient> conns : roomConnections.values()) {
            for (PooledWebSocketClient client : conns) {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
        System.out.println("RoomAwareConnectionPool: shutdown complete");
    }

    // -------------------------------------------------------------------------
    // Initialization
    // -------------------------------------------------------------------------

    private void initAllRooms() {
        System.out.printf("RoomAwareConnectionPool: initialising %d rooms x %d connections%n",
                Config.NUM_ROOMS, connectionsPerRoom);
        int totalCreated = 0;

        for (int roomId = Config.MIN_ROOM_ID; roomId <= Config.MAX_ROOM_ID; roomId++) {
            BlockingQueue<PooledWebSocketClient> pool = new LinkedBlockingQueue<>(connectionsPerRoom);
            List<PooledWebSocketClient> sharedList = new ArrayList<>(connectionsPerRoom);
            roomPools.put(roomId, pool);
            roomConnections.put(roomId, sharedList);
            roomCounters.put(roomId, new AtomicInteger(0));

            for (int i = 0; i < connectionsPerRoom; i++) {
                PooledWebSocketClient client = createConnectedClient(roomId);
                if (client != null) {
                    try {
                        pool.put(client);
                        sharedList.add(client);
                        totalCreated++;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        client.close();
                    }
                }
            }
        }

        System.out.printf("RoomAwareConnectionPool: %d/%d connections established%n",
                totalCreated, Config.NUM_ROOMS * connectionsPerRoom);
    }

    private PooledWebSocketClient createConnectedClient(int roomId) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            PooledWebSocketClient client = new PooledWebSocketClient(serverHost, serverPort);
            if (client.connectToRoom(roomId)) {
                metrics.recordConnection();
                return client;
            }
            client.close();
            if (attempt < 3) {
                try {
                    Thread.sleep(200L * attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        System.err.println("Failed to create connection for room " + roomId + " after 3 attempts");
        return null;
    }
}
