package com.chatflow.client.metrics;

/**
 * Immutable record of a single message send outcome.
 *
 * <p>CSV format: {@code timestamp,messageType,latency,statusCode,roomId}
 * <ul>
 *   <li>Status 200 = success</li>
 *   <li>Status 0   = timeout</li>
 *   <li>Status -1  = error</li>
 * </ul>
 */
public class LatencyRecord {

    private final long   timestamp;
    private final String messageType;
    private final long   latencyMs;
    private final int    statusCode;
    private final int    roomId;

    public LatencyRecord(long timestamp, String messageType,
                         long latencyMs, int statusCode, int roomId) {
        this.timestamp   = timestamp;
        this.messageType = messageType;
        this.latencyMs   = latencyMs;
        this.statusCode  = statusCode;
        this.roomId      = roomId;
    }

    public static LatencyRecord success(long ts, String type, long latencyMs, int roomId) {
        return new LatencyRecord(ts, type, latencyMs, 200, roomId);
    }

    public static LatencyRecord timeout(long ts, String type, int roomId) {
        return new LatencyRecord(ts, type, -1, 0, roomId);
    }

    public static LatencyRecord error(long ts, String type, int roomId) {
        return new LatencyRecord(ts, type, -1, -1, roomId);
    }

    public long    getTimestamp()   { return timestamp; }
    public String  getMessageType() { return messageType; }
    public long    getLatencyMs()   { return latencyMs; }
    public int     getStatusCode()  { return statusCode; }
    public int     getRoomId()      { return roomId; }
    public boolean isSuccess()      { return statusCode == 200; }

    public String toCsvRow() {
        return timestamp + "," + messageType + "," + latencyMs + "," + statusCode + "," + roomId;
    }

    public static String csvHeader() {
        return "timestamp,messageType,latency,statusCode,roomId";
    }
}
