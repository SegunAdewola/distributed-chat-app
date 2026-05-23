package com.chatflow.server.analytics.dto;

import java.util.List;
import java.util.Map;

/**
 * Response DTO for GET /api/metrics/analytics/active-users
 */
public class ActiveUsersResponse {
    private String startTime;
    private String endTime;
    private int activeUsers;
    private List<Map<String, Object>> hourlyBreakdown;
    private long queryTimeMs;

    public ActiveUsersResponse() {}

    public ActiveUsersResponse(String startTime, String endTime, int activeUsers,
                               List<Map<String, Object>> hourlyBreakdown, long queryTimeMs) {
        this.startTime = startTime;
        this.endTime = endTime;
        this.activeUsers = activeUsers;
        this.hourlyBreakdown = hourlyBreakdown;
        this.queryTimeMs = queryTimeMs;
    }

    public String getStartTime() { return startTime; }
    public void setStartTime(String startTime) { this.startTime = startTime; }

    public String getEndTime() { return endTime; }
    public void setEndTime(String endTime) { this.endTime = endTime; }

    public int getActiveUsers() { return activeUsers; }
    public void setActiveUsers(int activeUsers) { this.activeUsers = activeUsers; }

    public List<Map<String, Object>> getHourlyBreakdown() { return hourlyBreakdown; }
    public void setHourlyBreakdown(List<Map<String, Object>> hourlyBreakdown) {
        this.hourlyBreakdown = hourlyBreakdown;
    }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }
}
