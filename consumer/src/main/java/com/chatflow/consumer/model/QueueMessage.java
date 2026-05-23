package com.chatflow.consumer.model;

/**
 * Mirrors the QueueMessage published by server-v2.
 *
 * Both server and consumer must agree on this schema exactly.
 * If a field is added to the server's QueueMessage, add it here too.
 *
 * Jackson deserializes the AMQP message body JSON into this POJO inside
 * RoomConsumerThread before handing it to the MessageProcessor.
 */
public class QueueMessage {

    private String userId;
    private String username;
    private String message;
    private String timestamp;
    private String messageType;
    private String messageId;
    private String roomId;
    private String serverId;
    private String clientIp;
    private String serverTimestamp;

    public QueueMessage() {}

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

    public String getServerTimestamp()     { return serverTimestamp; }
    public void setServerTimestamp(String v) { this.serverTimestamp = v; }

    @Override
    public String toString() {
        return "QueueMessage{messageId='" + messageId + "', roomId='" + roomId
                + "', userId='" + userId + "', messageType='" + messageType + "'}";
    }
}
