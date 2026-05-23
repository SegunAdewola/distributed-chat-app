package com.chatflow.server.model;

/**
 * The message envelope published to RabbitMQ after validation.
 *
 * Extends the inbound ChatMessage fields with server-side metadata:
 * messageId (UUID for deduplication), roomId (from URL path),
 * serverId (which server published it), clientIp, and serverTimestamp.
 *
 * This is the contract between the server and the consumer application.
 * Both sides must agree on this schema.
 */
public class QueueMessage {

    // --- Fields from the original client message ---
    private String userId;
    private String username;
    private String message;
    private String timestamp;       // original client timestamp
    private String messageType;     // TEXT | JOIN | LEAVE

    // --- Server-side metadata added on publish ---
    private String messageId;       // UUID unique per message
    private String roomId;          // extracted from WebSocket URL path
    private String serverId;        // which server instance handled this
    private String clientIp;        // remote address of the sender's WebSocket
    private String serverTimestamp; // ISO-8601 time the server processed the message

    public QueueMessage() {}

    /** Full constructor used by ChatWebSocketHandler when building the publish payload. */
    public QueueMessage(String userId, String username, String message, String timestamp,
                        String messageType, String messageId, String roomId,
                        String serverId, String clientIp, String serverTimestamp) {
        this.userId = userId;
        this.username = username;
        this.message = message;
        this.timestamp = timestamp;
        this.messageType = messageType;
        this.messageId = messageId;
        this.roomId = roomId;
        this.serverId = serverId;
        this.clientIp = clientIp;
        this.serverTimestamp = serverTimestamp;
    }

    // --- Getters and setters ---

    public String getUserId()              { return userId; }
    public void setUserId(String v)        { this.userId = v; }

    public String getUsername()            { return username; }
    public void setUsername(String v)      { this.username = v; }

    public String getMessage()             { return message; }
    public void setMessage(String v)       { this.message = v; }

    public String getTimestamp()           { return timestamp; }
    public void setTimestamp(String v)     { this.timestamp = v; }

    public String getMessageType()         { return messageType; }
    public void setMessageType(String v)   { this.messageType = v; }

    public String getMessageId()           { return messageId; }
    public void setMessageId(String v)     { this.messageId = v; }

    public String getRoomId()              { return roomId; }
    public void setRoomId(String v)        { this.roomId = v; }

    public String getServerId()            { return serverId; }
    public void setServerId(String v)      { this.serverId = v; }

    public String getClientIp()            { return clientIp; }
    public void setClientIp(String v)      { this.clientIp = v; }

    public String getServerTimestamp()           { return serverTimestamp; }
    public void setServerTimestamp(String v)     { this.serverTimestamp = v; }

    @Override
    public String toString() {
        return "QueueMessage{messageId='" + messageId + "', roomId='" + roomId
                + "', userId='" + userId + "', messageType='" + messageType + "'}";
    }
}
