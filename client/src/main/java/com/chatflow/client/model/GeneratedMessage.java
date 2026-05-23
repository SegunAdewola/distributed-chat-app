package com.chatflow.client.model;

/**
 * Pairs a {@link ChatMessage} with its routing metadata (roomId, messageId).
 *
 * <p>The {@link com.chatflow.client.load.MessageGenerator} produces these;
 * {@link com.chatflow.client.load.WorkerThread}s consume them.
 * The roomId is stored here so the worker knows which room pool to borrow from
 * without re-parsing the message content.
 */
public class GeneratedMessage {

    private final ChatMessage message;
    private final int         roomId;
    private final long        messageId;

    public GeneratedMessage(ChatMessage message, int roomId, long messageId) {
        this.message   = message;
        this.roomId    = roomId;
        this.messageId = messageId;
    }

    public ChatMessage getMessage()  { return message; }
    public int         getRoomId()   { return roomId; }
    public long        getMessageId(){ return messageId; }

    @Override public String toString() {
        return "GeneratedMessage{messageId=" + messageId + ", roomId=" + roomId
                + ", type=" + message.getMessageType() + "}";
    }
}
