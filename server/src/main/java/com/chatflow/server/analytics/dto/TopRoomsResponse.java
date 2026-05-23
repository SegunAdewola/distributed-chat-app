package com.chatflow.server.analytics.dto;

import java.util.List;

/**
 * Response DTO for GET /api/metrics/analytics/top-rooms
 */
public class TopRoomsResponse {
    private List<RoomStatsDTO> rooms;
    private long queryTimeMs;

    public TopRoomsResponse() {}

    public TopRoomsResponse(List<RoomStatsDTO> rooms, long queryTimeMs) {
        this.rooms = rooms;
        this.queryTimeMs = queryTimeMs;
    }

    public List<RoomStatsDTO> getRooms() { return rooms; }
    public void setRooms(List<RoomStatsDTO> rooms) { this.rooms = rooms; }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }

    /**
     * Single room statistics entry.
     */
    public static class RoomStatsDTO {
        private String roomId;
        private long messageCount;
        private int rank;

        public RoomStatsDTO() {}

        public RoomStatsDTO(String roomId, long messageCount, int rank) {
            this.roomId = roomId;
            this.messageCount = messageCount;
            this.rank = rank;
        }

        public String getRoomId() { return roomId; }
        public void setRoomId(String roomId) { this.roomId = roomId; }

        public long getMessageCount() { return messageCount; }
        public void setMessageCount(long messageCount) { this.messageCount = messageCount; }

        public int getRank() { return rank; }
        public void setRank(int rank) { this.rank = rank; }
    }
}
