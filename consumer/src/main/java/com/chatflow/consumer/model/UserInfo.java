package com.chatflow.consumer.model;

/**
 * Immutable snapshot of a user's last-known state, derived from consumed queue messages.
 *
 * <p>The consumer app has no direct access to server-side WebSocket sessions, so
 * it infers user presence from the stream of JOIN/LEAVE messages it receives.
 * Each {@code UserInfo} instance represents the most recently observed state of
 * a given userId across all rooms.
 *
 * <p>Stored in {@link com.chatflow.consumer.state.RoomManager}, keyed by
 * {@code userId}. Updated on every message via
 * {@link com.chatflow.consumer.state.RoomManager#recordDelivery}.
 *
 * <p>Uses Java 16+ record syntax immutable by default, equals/hashCode/toString
 * are generated automatically.
 *
 * @param userId    From {@link QueueMessage#getUserId()} unique user identifier.
 * @param username  From {@link QueueMessage#getUsername()} display name.
 * @param lastSeen  Server timestamp ({@link QueueMessage#getServerTimestamp()}) of the
 *                  most recent message from this user. ISO-8601 string.
 * @param roomId    Room the user was last active in ({@link QueueMessage#getRoomId()}).
 */
public record UserInfo(String userId, String username, String lastSeen, String roomId) {}
