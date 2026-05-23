package com.chatflow.server.analytics.dto;

/**
 * DTO for a single message in query responses.
 */
public class MessageDTO {
    private String messageId;
    private String userId;
    private String username;
    private String message;
    private String messageType;
    private String roomId;
    private String clientTimestamp;
    private String serverTimestamp;

    public MessageDTO() {}

    public MessageDTO(String messageId, String userId, String username, String message,
                      String messageType, String roomId, String clientTimestamp, String serverTimestamp) {
        this.messageId = messageId;
        this.userId = userId;
        this.username = username;
        this.message = message;
        this.messageType = messageType;
        this.roomId = roomId;
        this.clientTimestamp = clientTimestamp;
        this.serverTimestamp = serverTimestamp;
    }

    // Getters and setters
    public String getMessageId() { return messageId; }
    public void setMessageId(String messageId) { this.messageId = messageId; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getMessageType() { return messageType; }
    public void setMessageType(String messageType) { this.messageType = messageType; }

    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }

    public String getClientTimestamp() { return clientTimestamp; }
    public void setClientTimestamp(String clientTimestamp) { this.clientTimestamp = clientTimestamp; }

    public String getServerTimestamp() { return serverTimestamp; }
    public void setServerTimestamp(String serverTimestamp) { this.serverTimestamp = serverTimestamp; }
}
