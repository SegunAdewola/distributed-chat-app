package com.chatflow.client.connection;

import com.chatflow.client.model.GeneratedMessage;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Facade combining {@link WebSocketConnection} + {@link CircuitBreaker} into a
 * single borrowable unit for {@link RoomAwareConnectionPool}.
 */
public class PooledWebSocketClient {

    private final WebSocketConnection connection;
    private final CircuitBreaker      circuitBreaker;
    private final ObjectMapper        objectMapper;

    public PooledWebSocketClient(String serverHost, int serverPort) {
        this.connection     = new WebSocketConnection(serverHost, serverPort);
        this.circuitBreaker = new CircuitBreaker();
        this.objectMapper   = new ObjectMapper();
    }

    /**
     * Connect to a specific room.
     *
     * @param roomId Target room (1–20).
     * @return true if successfully connected.
     */
    public boolean connectToRoom(int roomId) {
        if (!circuitBreaker.allowRequest()) return false;
        boolean connected = connection.connect(roomId);
        if (connected) {
            circuitBreaker.recordSuccess();
        } else {
            circuitBreaker.recordFailure();
        }
        return connected;
    }

    /**
     * Serialize and send a {@link GeneratedMessage}, returning the full send result.
     *
     * @param generatedMessage Message envelope with payload and routing metadata.
     * @return {@link WebSocketConnection.SendResult} with success flag and latency.
     */
    public WebSocketConnection.SendResult sendMessage(GeneratedMessage generatedMessage) {
        if (!connection.isConnected())      return WebSocketConnection.SendResult.error();
        if (!circuitBreaker.allowRequest()) return WebSocketConnection.SendResult.error();

        try {
            String json = objectMapper.writeValueAsString(generatedMessage.getMessage());
            WebSocketConnection.SendResult result = connection.send(json);
            if (result.isSuccess()) circuitBreaker.recordSuccess();
            else                    circuitBreaker.recordFailure();
            return result;
        } catch (Exception e) {
            System.err.println("Serialization error: " + e.getMessage());
            circuitBreaker.recordFailure();
            return WebSocketConnection.SendResult.error();
        }
    }

    public boolean isConnected()            { return connection.isConnected(); }
    public int     getCurrentRoomId()       { return connection.getCurrentRoomId(); }
    public CircuitBreaker.State getCBState(){ return circuitBreaker.getState(); }

    public void close() {
        connection.close();
    }
}
