package com.chatflow.server.model;

import java.util.Objects;

/**
 * Inbound chat message POJO unchanged from v1.
 * Represents the JSON payload sent by WebSocket clients.
 */
public class ChatMessage {

    private String userId;
    private String username;
    private String message;
    private String timestamp;
    private String messageType;

    public ChatMessage() {}

    public ChatMessage(String userId, String username, String message,
                       String timestamp, String messageType) {
        this.userId = userId;
        this.username = username;
        this.message = message;
        this.timestamp = timestamp;
        this.messageType = messageType;
    }

    public String getUserId()          { return userId; }
    public void setUserId(String v)    { this.userId = v; }

    public String getUsername()        { return username; }
    public void setUsername(String v)  { this.username = v; }

    public String getMessage()         { return message; }
    public void setMessage(String v)   { this.message = v; }

    public String getTimestamp()       { return timestamp; }
    public void setTimestamp(String v) { this.timestamp = v; }

    public String getMessageType()       { return messageType; }
    public void setMessageType(String v) { this.messageType = v; }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        ChatMessage that = (ChatMessage) o;
        return Objects.equals(userId, that.userId)
                && Objects.equals(username, that.username)
                && Objects.equals(message, that.message)
                && Objects.equals(timestamp, that.timestamp)
                && Objects.equals(messageType, that.messageType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, username, message, timestamp, messageType);
    }

    @Override
    public String toString() {
        return "ChatMessage{userId='" + userId + "', username='" + username
                + "', messageType='" + messageType + "'}";
    }
}
