package com.chatflow.server.websocket;

import com.chatflow.server.metrics.ServerThroughputMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry of active WebSocket sessions indexed by room ID.
 *
 * <p>Every session is wrapped in a {@link ConcurrentWebSocketSessionDecorator}
 * at registration time for thread-safe sends without external synchronized blocks.
 *
 * <p>Tracks delivery throughput via {@link ServerThroughputMetrics}: each
 * broadcast call records how many sessions were successfully reached.
 */
@Component
public class SessionRegistry {

    private static final Logger log = LoggerFactory.getLogger(SessionRegistry.class);

    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int BUFFER_SIZE_LIMIT = 1024 * 1024;

    private final Map<String, Set<WebSocketSession>> roomSessions = new ConcurrentHashMap<>();
    private final Map<String, ConcurrentWebSocketSessionDecorator> decoratorMap =
            new ConcurrentHashMap<>();

    private final ServerThroughputMetrics throughputMetrics;

    public SessionRegistry(ServerThroughputMetrics throughputMetrics) {
        this.throughputMetrics = throughputMetrics;
    }

    public void register(String roomId, WebSocketSession session) {
        ConcurrentWebSocketSessionDecorator decorated = new ConcurrentWebSocketSessionDecorator(
                session, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT);
        decoratorMap.put(session.getId(), decorated);
        roomSessions.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(decorated);
        log.debug("Registered session {} to room {}", session.getId(), roomId);
    }

    public void deregister(String roomId, WebSocketSession session) {
        ConcurrentWebSocketSessionDecorator decorated = decoratorMap.remove(session.getId());
        if (decorated != null) {
            Set<WebSocketSession> sessions = roomSessions.get(roomId);
            if (sessions != null) {
                sessions.remove(decorated);
            }
        }
        log.debug("Deregistered session {} from room {}", session.getId(), roomId);
    }

    public WebSocketSession getDecorated(String sessionId) {
        return decoratorMap.get(sessionId);
    }

    public Set<WebSocketSession> getSessionsForRoom(String roomId) {
        return roomSessions.getOrDefault(roomId, ConcurrentHashMap.newKeySet());
    }

    public int getTotalSessionCount() {
        return roomSessions.values().stream().mapToInt(Set::size).sum();
    }

    /**
     * Broadcast a message to all sessions in a room.
     * Tracks delivery throughput: counts messages delivered and sessions reached.
     */
    public void broadcast(String roomId, String payload) {
        Set<WebSocketSession> sessions = getSessionsForRoom(roomId);
        if (sessions.isEmpty()) {
            return;
        }

        TextMessage message = new TextMessage(payload);
        int sent = 0;
        int failed = 0;

        for (WebSocketSession session : sessions) {
            try {
                if (session.isOpen()) {
                    session.sendMessage(message);
                    sent++;
                }
            } catch (Exception e) {
                log.warn("Failed to broadcast to session {}: {}", session.getId(), e.getMessage());
                failed++;
            }
        }

        // Track delivery throughput (1 delivery event, N sessions reached)
        if (sent > 0) {
            throughputMetrics.recordDelivery(sent);
        }

        if (failed > 0) {
            log.debug("Broadcast to room {} - sent: {}, failed: {}", roomId, sent, failed);
        }
    }
}
