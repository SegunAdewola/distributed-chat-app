package com.chatflow.server.analytics;

import com.chatflow.server.analytics.dto.*;
import com.chatflow.server.analytics.dto.TopRoomsResponse.RoomStatsDTO;
import com.chatflow.server.analytics.dto.TopUsersResponse.UserStatsDTO;
import com.chatflow.server.analytics.dto.UserRoomsResponse.RoomParticipation;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Service layer for metrics queries against Cassandra.
 *
 * <p>Implements all 4 core queries + 2 analytics queries. CQL statements
 * are prepared once during bean initialization (not per request). Results
 * are cached in Redis via Spring's {@code @Cacheable} to eliminate redundant
 * Cassandra queries under concurrent JMeter load.
 *
 * <p>Cache zones:
 * <ul>
 *   <li>{@code analytics} (5s TTL): top rooms, top users, active users</li>
 *   <li>default (10s TTL): room messages, user history, user rooms</li>
 * </ul>
 */
@Service
public class MetricsService {

    private static final Logger log = LoggerFactory.getLogger(MetricsService.class);

    private final CqlSession session;

    private final PreparedStatement selectRoomMessages;
    private final PreparedStatement selectUserHistoryWithRange;
    private final PreparedStatement selectUserHistoryNoRange;
    private final PreparedStatement selectActiveUsersByBucket;
    private final PreparedStatement selectUserRoomActivity;
    private final PreparedStatement selectUserRoomParticipation;
    private final PreparedStatement selectRoomStats;

    public MetricsService(CqlSession metricsSession) {
        this.session = metricsSession;

        log.info("Preparing metrics query statements...");

        this.selectRoomMessages = session.prepare(
                "SELECT * FROM messages_by_room " +
                "WHERE room_id = ? AND server_timestamp >= ? AND server_timestamp <= ? " +
                "LIMIT ?");

        this.selectUserHistoryWithRange = session.prepare(
                "SELECT * FROM messages_by_user " +
                "WHERE user_id = ? AND server_timestamp >= ? AND server_timestamp <= ? " +
                "LIMIT ?");

        this.selectUserHistoryNoRange = session.prepare(
                "SELECT * FROM messages_by_user WHERE user_id = ? LIMIT ?");

        this.selectActiveUsersByBucket = session.prepare(
                "SELECT user_id FROM active_users_by_time WHERE time_bucket = ?");

        this.selectUserRoomActivity = session.prepare(
                "SELECT room_id, last_activity FROM user_room_activity WHERE user_id = ?");

        this.selectUserRoomParticipation = session.prepare(
                "SELECT room_id, message_count FROM user_room_participation WHERE user_id = ?");

        this.selectRoomStats = session.prepare(
                "SELECT message_count FROM room_stats WHERE room_id = ? AND time_bucket IN ?");

        log.info("Metrics query statements prepared (7 statements)");
    }

    /**
     * Core Query 1: Get messages for a room in time range.
     * Performance target: <100ms for 1000 messages.
     */
    @Cacheable(cacheNames = "roomMessages",
               key = "#roomId + ':' + #startTime + ':' + #endTime + ':' + #limit")
    public RoomMessagesResponse getRoomMessages(String roomId, String startTime,
                                                 String endTime, int limit) {
        long queryStart = System.currentTimeMillis();

        Instant start = Instant.parse(startTime);
        Instant end = Instant.parse(endTime);

        ResultSet rs = session.execute(
                selectRoomMessages.bind(roomId, start, end, limit));

        List<MessageDTO> messages = new ArrayList<>();
        for (Row row : rs) {
            MessageDTO msg = mapRowToMessage(row);
            msg.setRoomId(roomId);
            messages.add(msg);
        }

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getRoomMessages({}, {}, {}) -> {} messages in {}ms",
                roomId, startTime, endTime, messages.size(), queryTime);

        return new RoomMessagesResponse(roomId, messages, queryTime);
    }

    /**
     * Core Query 2: Get user's message history across all rooms.
     * Performance target: <200ms.
     */
    @Cacheable(cacheNames = "userHistory",
               key = "#userId + ':' + #startTime + ':' + #endTime + ':' + #limit")
    public UserHistoryResponse getUserHistory(String userId, String startTime,
                                               String endTime, int limit) {
        long queryStart = System.currentTimeMillis();

        ResultSet rs;
        if (startTime != null && endTime != null) {
            Instant start = Instant.parse(startTime);
            Instant end = Instant.parse(endTime);
            rs = session.execute(
                    selectUserHistoryWithRange.bind(userId, start, end, limit));
        } else {
            rs = session.execute(
                    selectUserHistoryNoRange.bind(userId, limit));
        }

        List<MessageDTO> messages = new ArrayList<>();
        for (Row row : rs) {
            MessageDTO msg = mapRowToMessage(row);
            msg.setRoomId(row.getString("room_id"));
            messages.add(msg);
        }

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getUserHistory({}) -> {} messages in {}ms",
                userId, messages.size(), queryTime);

        return new UserHistoryResponse(userId, messages, queryTime);
    }

    /**
     * Core Query 3: Count active users in time window.
     * Performance target: <500ms.
     */
    @Cacheable(cacheNames = "analytics",
               key = "'activeUsers:' + #startTime + ':' + #endTime")
    public ActiveUsersResponse getActiveUsers(String startTime, String endTime) {
        long queryStart = System.currentTimeMillis();

        Instant start = Instant.parse(startTime);
        Instant end = Instant.parse(endTime);

        List<String> timeBuckets = generateHourBuckets(start, end);

        Set<String> uniqueUsers = new HashSet<>();
        List<Map<String, Object>> hourlyBreakdown = new ArrayList<>();

        for (String bucket : timeBuckets) {
            ResultSet rs = session.execute(
                    selectActiveUsersByBucket.bind(bucket));

            int bucketCount = 0;
            for (Row row : rs) {
                uniqueUsers.add(row.getString("user_id"));
                bucketCount++;
            }

            Map<String, Object> bucketInfo = new LinkedHashMap<>();
            bucketInfo.put("hour", bucket);
            bucketInfo.put("count", bucketCount);
            hourlyBreakdown.add(bucketInfo);
        }

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getActiveUsers({}, {}) -> {} unique users in {}ms",
                startTime, endTime, uniqueUsers.size(), queryTime);

        return new ActiveUsersResponse(startTime, endTime, uniqueUsers.size(),
                hourlyBreakdown, queryTime);
    }

    /**
     * Core Query 4: Get rooms a user has participated in.
     * Performance target: <50ms.
     */
    @Cacheable(cacheNames = "userRooms", key = "#userId")
    public UserRoomsResponse getUserRooms(String userId) {
        long queryStart = System.currentTimeMillis();

        ResultSet activityRs = session.execute(
                selectUserRoomActivity.bind(userId));

        Map<String, Instant> lastActivityMap = new LinkedHashMap<>();
        for (Row row : activityRs) {
            lastActivityMap.put(row.getString("room_id"),
                    row.getInstant("last_activity"));
        }

        ResultSet countRs = session.execute(
                selectUserRoomParticipation.bind(userId));

        Map<String, Long> countMap = new HashMap<>();
        for (Row row : countRs) {
            countMap.put(row.getString("room_id"), row.getLong("message_count"));
        }

        Set<String> allRooms = new LinkedHashSet<>(lastActivityMap.keySet());
        allRooms.addAll(countMap.keySet());

        List<RoomParticipation> rooms = allRooms.stream()
                .map(roomId -> {
                    Instant activity = lastActivityMap.get(roomId);
                    String activityStr = activity != null ? activity.toString() : null;
                    long count = countMap.getOrDefault(roomId, 0L);
                    return new RoomParticipation(roomId, activityStr, count);
                })
                .sorted((a, b) -> {
                    if (a.getLastActivity() == null) return 1;
                    if (b.getLastActivity() == null) return -1;
                    return b.getLastActivity().compareTo(a.getLastActivity());
                })
                .collect(Collectors.toList());

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getUserRooms({}) -> {} rooms in {}ms",
                userId, rooms.size(), queryTime);

        return new UserRoomsResponse(userId, rooms, queryTime);
    }

    /**
     * Analytics Query: Most active rooms (top N).
     */
    @Cacheable(cacheNames = "analytics",
               key = "'topRooms:' + #limit + ':' + #startTime + ':' + #endTime")
    public TopRoomsResponse getTopRooms(int limit, String startTime, String endTime) {
        long queryStart = System.currentTimeMillis();

        Instant start = startTime != null ? Instant.parse(startTime) : Instant.EPOCH;
        Instant end = endTime != null ? Instant.parse(endTime) : Instant.now();

        List<String> timeBuckets = generateHourBuckets(start, end);
        Map<String, Long> roomTotals = new HashMap<>();

        for (int roomId = 1; roomId <= 20; roomId++) {
            String roomKey = String.valueOf(roomId);
            ResultSet rs = session.execute(
                    selectRoomStats.bind(roomKey, timeBuckets));

            long total = 0;
            for (Row row : rs) {
                total += row.getLong("message_count");
            }

            if (total > 0) {
                roomTotals.put(roomKey, total);
            }
        }

        List<RoomStatsDTO> topRooms = roomTotals.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit)
                .map(entry -> new RoomStatsDTO(entry.getKey(), entry.getValue(), 0))
                .collect(Collectors.toList());

        for (int i = 0; i < topRooms.size(); i++) {
            topRooms.get(i).setRank(i + 1);
        }

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getTopRooms(limit={}) -> {} rooms in {}ms",
                limit, topRooms.size(), queryTime);

        return new TopRoomsResponse(topRooms, queryTime);
    }

    /**
     * Analytics Query: Most active users (top N).
     * Full table scan of user_stats (~100K rows).
     */
    @Cacheable(cacheNames = "analytics", key = "'topUsers:' + #limit")
    public TopUsersResponse getTopUsers(int limit) {
        long queryStart = System.currentTimeMillis();

        ResultSet rs = session.execute("SELECT user_id, message_count FROM user_stats");

        List<UserStatsDTO> allUsers = new ArrayList<>();
        for (Row row : rs) {
            allUsers.add(new UserStatsDTO(
                    row.getString("user_id"),
                    row.getLong("message_count"), 0));
        }

        List<UserStatsDTO> topUsers = allUsers.stream()
                .sorted(Comparator.comparingLong(UserStatsDTO::getMessageCount).reversed())
                .limit(limit)
                .collect(Collectors.toList());

        for (int i = 0; i < topUsers.size(); i++) {
            topUsers.get(i).setRank(i + 1);
        }

        long queryTime = System.currentTimeMillis() - queryStart;
        log.debug("getTopUsers(limit={}) -> {} users in {}ms",
                limit, topUsers.size(), queryTime);

        return new TopUsersResponse(topUsers, queryTime);
    }

    // =========================================================================
    // Private Helpers
    // =========================================================================

    private MessageDTO mapRowToMessage(Row row) {
        MessageDTO dto = new MessageDTO();
        dto.setMessageId(row.getUuid("message_id").toString());
        dto.setUserId(row.getString("user_id"));
        dto.setUsername(row.getString("username"));
        dto.setMessage(row.getString("message"));
        dto.setMessageType(row.getString("message_type"));
        dto.setClientTimestamp(row.getInstant("client_timestamp").toString());
        dto.setServerTimestamp(row.getInstant("server_timestamp").toString());
        return dto;
    }

    private List<String> generateHourBuckets(Instant start, Instant end) {
        List<String> buckets = new ArrayList<>();

        Instant current = start.atZone(ZoneOffset.UTC)
                .withMinute(0)
                .withSecond(0)
                .withNano(0)
                .toInstant();

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH");

        while (!current.isAfter(end)) {
            buckets.add(current.atZone(ZoneOffset.UTC).format(formatter));
            current = current.plusSeconds(3600);
        }

        return buckets;
    }
}
