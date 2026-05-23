package com.chatflow.server.analytics.dto;

import java.util.List;

/**
 * Response DTO for GET /api/metrics/user/{userId}/rooms
 *
 * <p>Core Query 4: Get rooms a user has participated in.
 * Performance target: <50ms
 */
public class UserRoomsResponse {
    private String userId;
    private List<RoomParticipation> rooms;
    private int count;
    private long queryTimeMs;

    public UserRoomsResponse() {}

    public UserRoomsResponse(String userId, List<RoomParticipation> rooms, long queryTimeMs) {
        this.userId = userId;
        this.rooms = rooms;
        this.count = rooms != null ? rooms.size() : 0;
        this.queryTimeMs = queryTimeMs;
    }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public List<RoomParticipation> getRooms() { return rooms; }
    public void setRooms(List<RoomParticipation> rooms) { this.rooms = rooms; }

    public int getCount() { return count; }
    public void setCount(int count) { this.count = count; }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }

    /**
     * Single room participation entry for a user.
     */
    public static class RoomParticipation {
        private String roomId;
        private String lastActivity;
        private long messageCount;

        public RoomParticipation() {}

        public RoomParticipation(String roomId, String lastActivity, long messageCount) {
            this.roomId = roomId;
            this.lastActivity = lastActivity;
            this.messageCount = messageCount;
        }

        public String getRoomId() { return roomId; }
        public void setRoomId(String roomId) { this.roomId = roomId; }

        public String getLastActivity() { return lastActivity; }
        public void setLastActivity(String lastActivity) { this.lastActivity = lastActivity; }

        public long getMessageCount() { return messageCount; }
        public void setMessageCount(long messageCount) { this.messageCount = messageCount; }
    }
}
