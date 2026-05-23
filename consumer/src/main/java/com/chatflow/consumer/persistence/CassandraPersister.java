package com.chatflow.consumer.persistence;

import com.chatflow.consumer.model.QueueMessage;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.AsyncResultSet;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Cassandra implementation of {@link MessagePersister}.
 *
 * <p>Write Strategy (optimized):
 * Each message is written to 7 tables using 7 individual {@code executeAsync()}
 * calls. The DataStax driver is token-aware: each individual write routes directly
 * to the partition-owning node with zero coordinator overhead.
 *
 * <p>This replaces the previous approach of grouping writes into UNLOGGED and
 * COUNTER batch statements. Multi-partition UNLOGGED batches add coordinator
 * overhead (the coordinator must dispatch sub-batches to partition owners and
 * wait for all responses) without providing atomicity guarantees. Individual
 * async writes are both faster and simpler.
 *
 * <p>The 7 writes per message:
 * <ol>
 *   <li>messages_by_room (regular)</li>
 *   <li>messages_by_user (regular)</li>
 *   <li>active_users_by_time (regular)</li>
 *   <li>user_room_activity (regular)</li>
 *   <li>user_room_participation (counter)</li>
 *   <li>room_stats (counter)</li>
 *   <li>user_stats (counter)</li>
 * </ol>
 *
 * <p>All futures are collected and joined before returning. Partial failures
 * are aggregated and reported as a single exception.
 *
 * <p>Thread-safe: all operations use prepared statements and immutable bindings.
 */
@Component
public class CassandraPersister implements MessagePersister {

    private static final Logger log = LoggerFactory.getLogger(CassandraPersister.class);
    private static final int WRITES_PER_MESSAGE = 7;

    private final CqlSession session;
    private final PreparedStatement insertMessagesByRoom;
    private final PreparedStatement insertMessagesByUser;
    private final PreparedStatement insertActiveUsers;
    private final PreparedStatement insertUserRoomActivity;
    private final PreparedStatement updateUserRoomParticipation;
    private final PreparedStatement incrementRoomStats;
    private final PreparedStatement incrementUserStats;

    public CassandraPersister(CqlSession session,
                              PreparedStatement insertMessagesByRoom,
                              PreparedStatement insertMessagesByUser,
                              PreparedStatement insertActiveUsers,
                              PreparedStatement insertUserRoomActivity,
                              PreparedStatement updateUserRoomParticipation,
                              PreparedStatement incrementRoomStats,
                              PreparedStatement incrementUserStats) {
        this.session = session;
        this.insertMessagesByRoom = insertMessagesByRoom;
        this.insertMessagesByUser = insertMessagesByUser;
        this.insertActiveUsers = insertActiveUsers;
        this.insertUserRoomActivity = insertUserRoomActivity;
        this.updateUserRoomParticipation = updateUserRoomParticipation;
        this.incrementRoomStats = incrementRoomStats;
        this.incrementUserStats = incrementUserStats;
    }

    @Override
    public void persistBatch(List<QueueMessage> messages) throws Exception {
        if (messages == null || messages.isEmpty()) {
            return;
        }

        List<CompletionStage<AsyncResultSet>> futures =
                new ArrayList<>(messages.size() * WRITES_PER_MESSAGE);

        for (QueueMessage msg : messages) {
            Instant serverTimestamp = parseTimestamp(msg.getServerTimestamp());
            Instant clientTimestamp = parseTimestamp(msg.getTimestamp());
            UUID messageId = UUID.fromString(msg.getMessageId());
            String timeBucket = getHourBucket(serverTimestamp);

            // 4 regular writes (token-aware, direct to partition owner)
            futures.add(session.executeAsync(
                    insertMessagesByRoom.bind(
                            msg.getRoomId(), serverTimestamp, messageId,
                            msg.getUserId(), msg.getUsername(), msg.getMessage(),
                            msg.getMessageType(), clientTimestamp,
                            msg.getServerId(), msg.getClientIp())));

            futures.add(session.executeAsync(
                    insertMessagesByUser.bind(
                            msg.getUserId(), serverTimestamp, messageId,
                            msg.getRoomId(), msg.getUsername(), msg.getMessage(),
                            msg.getMessageType())));

            futures.add(session.executeAsync(
                    insertActiveUsers.bind(
                            timeBucket, msg.getUserId(), serverTimestamp)));

            futures.add(session.executeAsync(
                    insertUserRoomActivity.bind(
                            msg.getUserId(), msg.getRoomId(), serverTimestamp)));

            // 3 counter writes (token-aware, direct to partition owner)
            futures.add(session.executeAsync(
                    updateUserRoomParticipation.bind(
                            msg.getUserId(), msg.getRoomId())));

            futures.add(session.executeAsync(
                    incrementRoomStats.bind(
                            msg.getRoomId(), timeBucket)));

            futures.add(session.executeAsync(
                    incrementUserStats.bind(
                            msg.getUserId())));
        }

        // Wait for all async writes and collect errors
        List<Throwable> errors = new ArrayList<>();
        for (CompletionStage<AsyncResultSet> future : futures) {
            try {
                future.toCompletableFuture().join();
            } catch (Exception e) {
                errors.add(e);
            }
        }

        if (!errors.isEmpty()) {
            log.error("Batch persist: {} failures out of {} async writes. First: {}",
                    errors.size(), futures.size(), errors.get(0).getMessage());
            throw new Exception("Cassandra persist failed: " + errors.size()
                    + "/" + futures.size() + " writes failed: "
                    + errors.get(0).getMessage());
        }

        if (log.isDebugEnabled()) {
            log.debug("Persisted {} messages ({} async writes)",
                    messages.size(), futures.size());
        }
    }

    private String getHourBucket(Instant timestamp) {
        return timestamp
                .atZone(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH"));
    }

    private Instant parseTimestamp(String timestampStr) {
        try {
            return Instant.parse(timestampStr);
        } catch (Exception e) {
            log.error("Failed to parse timestamp: {}", timestampStr);
            throw new IllegalArgumentException("Invalid timestamp: " + timestampStr, e);
        }
    }
}
