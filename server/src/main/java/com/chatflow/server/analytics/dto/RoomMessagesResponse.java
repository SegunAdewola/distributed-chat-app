package com.chatflow.server.analytics.dto;

import java.util.List;

/**
 * Response DTO for GET /api/metrics/room/{roomId}/messages
 */
public class RoomMessagesResponse {
    private String roomId;
    private List<MessageDTO> messages;
    private int count;
    private long queryTimeMs;

    public RoomMessagesResponse() {}

    public RoomMessagesResponse(String roomId, List<MessageDTO> messages, long queryTimeMs) {
        this.roomId = roomId;
        this.messages = messages;
        this.count = messages != null ? messages.size() : 0;
        this.queryTimeMs = queryTimeMs;
    }

    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }

    public List<MessageDTO> getMessages() { return messages; }
    public void setMessages(List<MessageDTO> messages) { this.messages = messages; }

    public int getCount() { return count; }
    public void setCount(int count) { this.count = count; }

    public long getQueryTimeMs() { return queryTimeMs; }
    public void setQueryTimeMs(long queryTimeMs) { this.queryTimeMs = queryTimeMs; }
}
