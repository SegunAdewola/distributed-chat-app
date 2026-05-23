package com.chatflow.consumer.state;

import com.chatflow.consumer.model.QueueMessage;
import com.chatflow.consumer.model.UserInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Thread-safe state manager for active rooms, user sessions, and delivery tracking.
 *
 * <p>The consumer app runs on a separate EC2 from the WebSocket servers and has no
 * access to real {@code WebSocketSession} objects. Instead, it infers room and user
 * state from the stream of messages it consumes. This satisfies the assignment's
 * state tracking requirement ({@code roomSessions}, {@code activeUsers},
 * {@code messagesProcessed}) without requiring cross-server session access.
 *
 * <p>State structures (mirroring the assignment spec):
 * <ul>
 *   <li>{@code roomSessions} tracks which user IDs are known to be present in each
 *       room, derived from JOIN/LEAVE events in the message stream.</li>
 *   <li>{@code activeUsers} maps each userId to the most recently observed
 *       {@link UserInfo} (username, last-seen timestamp, last-active room).</li>
 *   <li>{@code messagesProcessed} rolling total of all messages processed,
 *       matching the spec's {@code AtomicLong messagesProcessed} field.</li>
 * </ul>
 *
 * <p>Consumer lag ({@link #getLagMs}) is approximated from the time elapsed since the
 * last delivery to a given room. This provides a useful upper-bound estimate for the
 * health endpoint and assignment report, even without clock synchronisation with servers.
 *
 * <p>All public methods are safe to call concurrently from any number of
 * {@link com.chatflow.consumer.pipeline.RoomConsumerThread} callback threads.
 */
@Component
public class RoomManager {

    private static final Logger log = LoggerFactory.getLogger(RoomManager.class);

    /**
     * roomId → set of userIds known to be in the room.
     *
     * <p>Populated on JOIN, pruned on LEAVE. The set represents the consumer's
     * best-effort view of room occupancy derived from the message stream.
     * Because the consumer may miss messages (e.g. during a restart), this is
     * an approximation, not a ground truth. Satisfies the spec's
     * {@code ConcurrentHashMap<String, Set<WebSocketSession>> roomSessions}.
     */
    private final ConcurrentHashMap<String, Set<String>> roomSessions = new ConcurrentHashMap<>();

    /**
     * userId → most-recently-seen {@link UserInfo}.
     *
     * <p>Updated on every message type (JOIN, TEXT, LEAVE) so the last-seen
     * timestamp and room reflect the user's most recent activity.
     * Satisfies the spec's {@code ConcurrentHashMap<String, UserInfo> activeUsers}.
     */
    private final ConcurrentHashMap<String, UserInfo> activeUsers = new ConcurrentHashMap<>();

    /**
     * Rolling total of all messages processed since startup.
     * Satisfies the spec's {@code AtomicLong messagesProcessed}.
     */
    private final AtomicLong messagesProcessed = new AtomicLong(0);

    /**
     * Per-room message counts used to compute per-room throughput in {@link #getRoomSummary()}.
     * roomId → count of messages processed from that room.
     */
    private final ConcurrentHashMap<String, AtomicLong> roomCounts = new ConcurrentHashMap<>();

    /**
     * Per-room last-delivery wall-clock timestamp (epoch ms).
     * Used to compute consumer lag in {@link #getLagMs(String)}.
     */
    private final ConcurrentHashMap<String, Long> roomLastDeliveryMs = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // State update
    // -------------------------------------------------------------------------

    /**
     * Update all state maps from a single delivered message.
     *
     * <p>Called from {@link com.chatflow.consumer.processing.DeliveryProcessor#process}
     * after {@code LoggingProcessor} has recorded metrics. Must not throw any
     * exception here would propagate to the AMQP delivery callback and prevent
     * acknowledgement.
     *
     * <p>State transitions by message type:
     * <ul>
     *   <li>{@code JOIN}  add userId to room's session set; upsert activeUsers.</li>
     *   <li>{@code TEXT}  upsert activeUsers only (no session set change).</li>
     *   <li>{@code LEAVE} remove userId from room's session set; keep activeUsers
     *                        (user may rejoin; last-seen record is still useful).</li>
     * </ul>
     *
     * @param message The fully-deserialized message just consumed from RabbitMQ.
     */
    public void recordDelivery(QueueMessage message) {
        try {
            String roomId      = message.getRoomId();
            String userId      = message.getUserId();
            String messageType = message.getMessageType();

            // Always: increment total and per-room counts, update last-delivery timestamp
            messagesProcessed.incrementAndGet();
            roomCounts.computeIfAbsent(roomId, k -> new AtomicLong(0)).incrementAndGet();
            roomLastDeliveryMs.put(roomId, System.currentTimeMillis());

            // Always: upsert activeUsers with the latest snapshot
            activeUsers.put(userId, new UserInfo(
                    userId,
                    message.getUsername(),
                    message.getServerTimestamp(),
                    roomId
            ));

            // Session set transitions (JOIN/LEAVE only)
            updateRoomSessions(roomId, userId, messageType);

        } catch (Exception e) {
            log.error("RoomManager.recordDelivery failed for message {}: {}",
                    message.getMessageId(), e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Queries
    // -------------------------------------------------------------------------

    /**
     * Consumer lag for a specific room.
     *
     * <p>Defined as the elapsed time since the last message was delivered from
     * that room. This is an approximation it measures silence rather than true
     * queue lag but provides a useful upper-bound estimate suitable for the
     * health endpoint and assignment report.
     *
     * <p>Returns 0 if no message has been delivered from the room yet.
     *
     * @param roomId Room ID string (e.g. {@code "5"}).
     * @return Milliseconds since the last delivery from this room, or 0 if unknown.
     */
    public long getLagMs(String roomId) {
        Long lastDelivery = roomLastDeliveryMs.get(roomId);
        return lastDelivery == null ? 0L : System.currentTimeMillis() - lastDelivery;
    }

    /**
     * Maximum consumer lag across all rooms that have received at least one message.
     *
     * <p>Used by {@link com.chatflow.consumer.health.ConsumerHealthController} to
     * provide a single worst-case lag figure in the health response.
     *
     * @return Maximum lag in milliseconds across all active rooms, or 0 if no rooms active.
     */
    public long getMaxLagMs() {
        return roomLastDeliveryMs.keySet().stream()
                .mapToLong(this::getLagMs)
                .max()
                .orElse(0L);
    }

    /**
     * Snapshot of per-room message counts.
     *
     * @return Unmodifiable map of roomId → message count.
     */
    public Map<String, Long> getRoomSummary() {
        return roomCounts.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(
                        Map.Entry::getKey,
                        e -> e.getValue().get()
                ));
    }

    /**
     * Number of rooms that have received at least one message since startup.
     *
     * @return Count of active rooms.
     */
    public int getActiveRoomCount() {
        return roomCounts.size();
    }

    /**
     * Number of unique users observed in the message stream since startup.
     *
     * @return Size of the {@code activeUsers} map.
     */
    public int getActiveUserCount() {
        return activeUsers.size();
    }

    /**
     * Total messages processed since startup.
     * Mirrors the spec's {@code AtomicLong messagesProcessed}.
     *
     * @return Rolling message count.
     */
    public long getMessagesProcessed() {
        return messagesProcessed.get();
    }

    /**
     * Current known occupants (by userId) of a specific room.
     *
     * @param roomId Room ID to query.
     * @return Unmodifiable set of userId strings in the room, or empty set if unknown.
     */
    public Set<String> getUsersInRoom(String roomId) {
        Set<String> users = roomSessions.get(roomId);
        return users == null ? Collections.emptySet() : Collections.unmodifiableSet(users);
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /**
     * Update the {@code roomSessions} set based on the message type.
     *
     * <p>JOIN adds the userId; LEAVE removes it; TEXT leaves the set unchanged.
     * Uses {@code computeIfAbsent} to lazily create room sets and
     * {@code ConcurrentHashMap.newKeySet()} for a thread-safe set implementation.
     *
     * @param roomId      Room to update.
     * @param userId      User to add or remove.
     * @param messageType {@code "JOIN"}, {@code "TEXT"}, or {@code "LEAVE"}.
     */
    private void updateRoomSessions(String roomId, String userId, String messageType) {
        switch (messageType) {
            case "JOIN" -> roomSessions
                    .computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet())
                    .add(userId);

            case "LEAVE" -> {
                Set<String> sessions = roomSessions.get(roomId);
                if (sessions != null) sessions.remove(userId);
            }

            // TEXT no session set change; activeUsers already updated above
            default -> { /* no-op */ }
        }
    }
}
