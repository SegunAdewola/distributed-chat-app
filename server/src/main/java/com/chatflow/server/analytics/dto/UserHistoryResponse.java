package com.chatflow.server.analytics.dto;

import java.util.List;

/**
 * Response DTO for GET /api/metrics/user/{userId}/history
 */
public class UserHistoryResponse {
    private String userId;
    private List<MessageDTO> messages;
    private int count;
    private long queryTimeMs;

    public UserHistoryResponse() {}

    public UserHistoryResponse(String userId, List<MessageDTO> messages, long queryTimeMs) {
        this.userId = userId;
        this.messages = messages;
        this.count = messages != null ? messages.size() : 0;
        this.queryTimeMs = queryTimeMs;
    }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public List<MessageDTO> getMessages() { return messages; }
    public void setMessages(List<MessageDTO> messages) { this.messages = messages; }

    public int getCount() { return count; }
    public void setCount(int count) { this.count = count; }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }
}
