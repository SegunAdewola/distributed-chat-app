package com.chatflow.server.websocket;

import com.chatflow.server.messaging.MessagePublisher;
import com.chatflow.server.messaging.PublishException;
import com.chatflow.server.metrics.ServerThroughputMetrics;
import com.chatflow.server.model.ChatMessage;
import com.chatflow.server.model.QueueMessage;
import com.chatflow.server.validation.ChatMessageValidator;
import com.chatflow.server.validation.ValidationResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * WebSocket message handler (v2, A4-optimized).
 *
 * <p>Optimizations:
 * <ol>
 *   <li>Fast UUID via ThreadLocalRandom (zero contention)</li>
 *   <li>Pre-built ACK JSON (no Jackson on hot path)</li>
 *   <li>Decorated session writes (thread-safe send queue)</li>
 *   <li>Response throughput tracking via ServerThroughputMetrics</li>
 * </ol>
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    private final ChatMessageValidator    validator;
    private final ObjectMapper            objectMapper;
    private final MessagePublisher        publisher;
    private final SessionRegistry         sessionRegistry;
    private final ServerThroughputMetrics  throughputMetrics;

    private final ConcurrentHashMap<String, Set<String>> sessionUserJoins = new ConcurrentHashMap<>();
    private final AtomicLong messageCount = new AtomicLong(0);

    @Value("${server.instance.id:unknown}")
    private String serverId;

    public ChatWebSocketHandler(MessagePublisher publisher,
                                SessionRegistry sessionRegistry,
                                ServerThroughputMetrics throughputMetrics) {
        this.publisher          = publisher;
        this.sessionRegistry    = sessionRegistry;
        this.throughputMetrics  = throughputMetrics;
        this.validator          = new ChatMessageValidator();
        this.objectMapper       = new ObjectMapper();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String roomId = extractRoomId(session);
        sessionUserJoins.put(session.getId(), ConcurrentHashMap.newKeySet());
        sessionRegistry.register(roomId, session);
        log.info("Session {} connected to room {} (total: {})",
                session.getId(), roomId, sessionRegistry.getTotalSessionCount());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String roomId = extractRoomId(session);
        sessionUserJoins.remove(session.getId());
        sessionRegistry.deregister(roomId, session);
        log.info("Session {} closed (room: {}, status: {})", session.getId(), roomId, status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("Transport error on session {}: {}", session.getId(), exception.getMessage());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        long count = messageCount.incrementAndGet();
        if (count <= 10 || count % 50000 == 0) {
            log.info("handleTextMessage #{} from session {}", count, session.getId());
        }

        // 1. Deserialize
        ChatMessage chatMessage;
        try {
            chatMessage = objectMapper.readValue(message.getPayload(), ChatMessage.class);
        } catch (Exception e) {
            log.warn("Invalid JSON from {}: {}", session.getId(), e.getMessage());
            sendErrorResponse(session, "Invalid JSON: " + e.getMessage());
            return;
        }

        // 2. Validate
        ValidationResult validation = validator.validate(chatMessage);
        if (!validation.isValid()) {
            log.warn("Validation failed from {}: {}", session.getId(), validation.getErrors());
            sendErrorResponse(session, validation.getErrors());
            return;
        }

        // 3. State update
        validateAndUpdateSessionState(
                session.getId(), chatMessage.getUserId(), chatMessage.getMessageType());

        // 4. Build queue envelope
        String messageId = fastUUID();
        QueueMessage queued = buildQueueMessage(chatMessage, session, messageId);

        // 5. Publish to RabbitMQ
        try {
            publisher.publish(queued);
        } catch (PublishException e) {
            log.error("Failed to publish {}: {}", messageId, e.getMessage());
            sendErrorResponse(session, "Message could not be queued - please retry");
            return;
        }

        // 6. ACK
        sendAckResponse(session, messageId);

        // 7. Track response throughput
        throughputMetrics.recordResponse();
    }

    // -------------------------------------------------------------------------
    // Fast UUID v4 (ThreadLocalRandom, zero contention)
    // -------------------------------------------------------------------------

    private static String fastUUID() {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        long msb = rng.nextLong();
        long lsb = rng.nextLong();
        msb = (msb & 0xFFFFFFFFFFFF0FFFL) | 0x0000000000004000L;
        lsb = (lsb & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(msb, lsb).toString();
    }

    // -------------------------------------------------------------------------
    // Pre-built ACK (string concat, no Jackson)
    // -------------------------------------------------------------------------

    private void sendAckResponse(WebSocketSession session, String messageId) throws Exception {
        WebSocketSession decorated = sessionRegistry.getDecorated(session.getId());
        WebSocketSession target = (decorated != null) ? decorated : session;
        String ack = "{\"status\":\"ok\",\"messageId\":\"" + messageId + "\"}";
        target.sendMessage(new TextMessage(ack));
    }

    private void sendErrorResponse(WebSocketSession session, String error) throws Exception {
        WebSocketSession decorated = sessionRegistry.getDecorated(session.getId());
        WebSocketSession target = (decorated != null) ? decorated : session;
        String json = objectMapper.writeValueAsString(
                java.util.Map.of("status", "error", "message", error));
        target.sendMessage(new TextMessage(json));
    }

    private void sendErrorResponse(WebSocketSession session, List<String> errors) throws Exception {
        WebSocketSession decorated = sessionRegistry.getDecorated(session.getId());
        WebSocketSession target = (decorated != null) ? decorated : session;
        String json = objectMapper.writeValueAsString(
                java.util.Map.of("status", "error", "errors", errors));
        target.sendMessage(new TextMessage(json));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private QueueMessage buildQueueMessage(ChatMessage chatMessage,
                                           WebSocketSession session,
                                           String messageId) {
        return new QueueMessage(
                chatMessage.getUserId(),
                chatMessage.getUsername(),
                chatMessage.getMessage(),
                chatMessage.getTimestamp(),
                chatMessage.getMessageType(),
                messageId,
                extractRoomId(session),
                serverId,
                extractClientIp(session),
                Instant.now().toString()
        );
    }

    private String extractRoomId(WebSocketSession session) {
        try {
            String path = session.getUri().getPath();
            return path.substring(path.lastIndexOf('/') + 1);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String extractClientIp(WebSocketSession session) {
        try {
            return session.getRemoteAddress().getAddress().getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private void validateAndUpdateSessionState(String sessionId, String userId, String messageType) {
        Set<String> joinedUsers = sessionUserJoins.computeIfAbsent(sessionId, k -> ConcurrentHashMap.newKeySet());
        if ("JOIN".equals(messageType) || "TEXT".equals(messageType)) {
            joinedUsers.add(userId);
        } else if ("LEAVE".equals(messageType)) {
            joinedUsers.add(userId);
            joinedUsers.remove(userId);
        }
    }
}
