package com.chatflow.server.analytics;

import com.chatflow.server.analytics.dto.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * REST API controller for metrics queries.
 *
 * <p>Provides 6 endpoints for the earlier iteration:
 * <ol>
 *   <li>GET /api/metrics/room/{roomId}/messages - Core Query 1</li>
 *   <li>GET /api/metrics/user/{userId}/history - Core Query 2</li>
 *   <li>GET /api/metrics/analytics/active-users - Core Query 3</li>
 *   <li>GET /api/metrics/user/{userId}/rooms - Core Query 4</li>
 *   <li>GET /api/metrics/analytics/top-rooms - Analytics Query</li>
 *   <li>GET /api/metrics/analytics/top-users - Analytics Query</li>
 * </ol>
 *
 * <p>All responses include {@code queryTimeMs} for performance validation.
 *
 * <p>Called by client after test completion. Client logs JSON responses for
 * submission screenshot.
 */
@RestController
@RequestMapping("/api/metrics")
public class MetricsController {

    private static final Logger log = LoggerFactory.getLogger(MetricsController.class);

    private final MetricsService metricsService;

    public MetricsController(MetricsService metricsService) {
        this.metricsService = metricsService;
    }

    /**
     * Core Query 1: Get messages for a room in time range.
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/room/5/messages?start=2026-03-26T14:00:00Z&amp;end=2026-03-26T17:00:00Z&amp;limit=1000
     * </pre>
     *
     * @param roomId Room identifier (1-20)
     * @param start ISO-8601 timestamp (required)
     * @param end ISO-8601 timestamp (required)
     * @param limit Maximum messages to return (default: 1000)
     * @return Room messages with query time
     */
    @GetMapping("/room/{roomId}/messages")
    public ResponseEntity<RoomMessagesResponse> getRoomMessages(
            @PathVariable String roomId,
            @RequestParam String start,
            @RequestParam String end,
            @RequestParam(defaultValue = "1000") int limit) {

        log.info("GET /api/metrics/room/{}/messages (start={}, end={}, limit={})",
                roomId, start, end, limit);

        try {
            RoomMessagesResponse response = metricsService.getRoomMessages(roomId, start, end, limit);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error fetching room messages: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Core Query 2: Get user's message history.
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/user/12345/history?start=2026-03-26T00:00:00Z&amp;limit=500
     * </pre>
     *
     * @param userId User identifier
     * @param start Optional ISO-8601 timestamp
     * @param end Optional ISO-8601 timestamp
     * @param limit Maximum messages to return (default: 1000)
     * @return User history with query time
     */
    @GetMapping("/user/{userId}/history")
    public ResponseEntity<UserHistoryResponse> getUserHistory(
            @PathVariable String userId,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(defaultValue = "1000") int limit) {

        log.info("GET /api/metrics/user/{}/history (start={}, end={}, limit={})",
                userId, start, end, limit);

        try {
            UserHistoryResponse response = metricsService.getUserHistory(userId, start, end, limit);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error fetching user history: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Core Query 3: Count active users in time window.
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/analytics/active-users?start=2026-03-26T14:00:00Z&amp;end=2026-03-26T17:00:00Z
     * </pre>
     *
     * @param start ISO-8601 timestamp (required)
     * @param end ISO-8601 timestamp (required)
     * @return Active user count with hourly breakdown
     */
    @GetMapping("/analytics/active-users")
    public ResponseEntity<ActiveUsersResponse> getActiveUsers(
            @RequestParam String start,
            @RequestParam String end) {

        log.info("GET /api/metrics/analytics/active-users (start={}, end={})", start, end);

        try {
            ActiveUsersResponse response = metricsService.getActiveUsers(start, end);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error counting active users: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Core Query 4: Get rooms a user has participated in.
     *
     * <p>Returns list of room IDs with last activity timestamp and message count.
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/user/12345/rooms
     * </pre>
     *
     * <p>Performance target: <50ms (two single-partition reads + app-side join)
     *
     * @param userId User identifier
     * @return List of rooms with last activity and message count
     */
    @GetMapping("/user/{userId}/rooms")
    public ResponseEntity<UserRoomsResponse> getUserRooms(@PathVariable String userId) {

        log.info("GET /api/metrics/user/{}/rooms", userId);

        try {
            UserRoomsResponse response = metricsService.getUserRooms(userId);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error fetching user rooms: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Analytics Query: Most active rooms (top N).
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/analytics/top-rooms?limit=10&amp;start=2026-03-26T00:00:00Z&amp;end=2026-03-26T23:59:59Z
     * </pre>
     *
     * @param limit Number of top rooms to return (default: 10)
     * @param start Optional ISO-8601 timestamp
     * @param end Optional ISO-8601 timestamp
     * @return Top rooms ranked by message count
     */
    @GetMapping("/analytics/top-rooms")
    public ResponseEntity<TopRoomsResponse> getTopRooms(
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {

        log.info("GET /api/metrics/analytics/top-rooms (limit={}, start={}, end={})",
                limit, start, end);

        try {
            TopRoomsResponse response = metricsService.getTopRooms(limit, start, end);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error fetching top rooms: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Analytics Query: Most active users (top N).
     *
     * <p>Example:
     * <pre>
     * GET /api/metrics/analytics/top-users?limit=10
     * </pre>
     *
     * @param limit Number of top users to return (default: 10)
     * @return Top users ranked by message count
     */
    @GetMapping("/analytics/top-users")
    public ResponseEntity<TopUsersResponse> getTopUsers(
            @RequestParam(defaultValue = "10") int limit) {

        log.info("GET /api/metrics/analytics/top-users (limit={})", limit);

        try {
            TopUsersResponse response = metricsService.getTopUsers(limit);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error fetching top users: {}", e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }
}
