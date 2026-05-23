package com.chatflow.server.analytics.dto;

import java.util.List;

/**
 * Response DTO for GET /api/metrics/analytics/top-users
 */
public class TopUsersResponse {
    private List<UserStatsDTO> users;
    private long queryTimeMs;

    public TopUsersResponse() {}

    public TopUsersResponse(List<UserStatsDTO> users, long queryTimeMs) {
        this.users = users;
        this.queryTimeMs = queryTimeMs;
    }

    public List<UserStatsDTO> getUsers() { return users; }
    public void setUsers(List<UserStatsDTO> users) { this.users = users; }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }

    /**
     * Single user statistics entry.
     */
    public static class UserStatsDTO {
        private String userId;
        private long messageCount;
        private int rank;

        public UserStatsDTO() {}

        public UserStatsDTO(String userId, long messageCount, int rank) {
            this.userId = userId;
            this.messageCount = messageCount;
            this.rank = rank;
        }

        public String getUserId() { return userId; }
        public void setUserId(String userId) { this.userId = userId; }

        public long getMessageCount() { return messageCount; }
        public void setMessageCount(long messageCount) { this.messageCount = messageCount; }

        public int getRank() { return rank; }
        public void setRank(int rank) { this.rank = rank; }
    }
}
