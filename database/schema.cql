-- =============================================================================
-- ChatFlow Cassandra schema
-- =============================================================================
-- Six tables, each shaped around exactly one read pattern. Cassandra forbids
-- mixing counter and non-counter columns in a single table, which is why
-- per-user-per-room activity is split into user_room_activity (regular) and
-- user_room_participation (counter).
-- =============================================================================
-- Create keyspace (single-node, replication factor = 1)
CREATE KEYSPACE IF NOT EXISTS chatflow 
WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1};

USE chatflow;

-- =============================================================================
-- Table 1: messages_by_room
-- Query Pattern: Get messages for a room in a time range
-- Performance Target: <100ms for 1000 messages
-- =============================================================================
CREATE TABLE IF NOT EXISTS messages_by_room (
    room_id text,
    server_timestamp timestamp,
    message_id uuid,
    user_id text,
    username text,
    message text,
    message_type text,
    client_timestamp timestamp,
    server_id text,
    client_ip text,
    PRIMARY KEY ((room_id), server_timestamp, message_id)
) WITH CLUSTERING ORDER BY (server_timestamp DESC)
  AND comment = 'Messages partitioned by room, sorted by timestamp descending'
  AND compaction = {'class': 'LeveledCompactionStrategy'};

-- =============================================================================
-- Table 2: messages_by_user
-- Query Pattern: Get user's message history across all rooms
-- Performance Target: <200ms
-- =============================================================================
CREATE TABLE IF NOT EXISTS messages_by_user (
    user_id text,
    server_timestamp timestamp,
    message_id uuid,
    room_id text,
    username text,
    message text,
    message_type text,
    PRIMARY KEY ((user_id), server_timestamp, message_id)
) WITH CLUSTERING ORDER BY (server_timestamp DESC)
  AND comment = 'Messages partitioned by user, sorted by timestamp descending'
  AND compaction = {'class': 'LeveledCompactionStrategy'};

-- =============================================================================
-- Table 3: active_users_by_time
-- Query Pattern: Count active users in a time window
-- Performance Target: <500ms
-- Time Bucketing: Hourly (e.g., "2026-03-26T14")
-- =============================================================================
CREATE TABLE IF NOT EXISTS active_users_by_time (
    time_bucket text,
    user_id text,
    last_seen timestamp,
    PRIMARY KEY ((time_bucket), user_id)
) WITH comment = 'Active users bucketed by hour for fast counting';

-- =============================================================================
-- Table 4a: user_room_activity (REGULAR table)
-- Query Pattern: Get rooms a user has participated in (with last activity)
-- Performance Target: <50ms
--
-- Cassandra INSERT is an upsert: each new message for the same (user, room)
-- overwrites last_activity with the most recent timestamp automatically.
-- =============================================================================
CREATE TABLE IF NOT EXISTS user_room_activity (
    user_id text,
    room_id text,
    last_activity timestamp,
    PRIMARY KEY ((user_id), room_id)
) WITH comment = 'User room participation with last activity timestamp';

-- =============================================================================
-- Table 4b: user_room_participation (COUNTER table)
-- Query Pattern: Message count per user per room
--
-- NOTE: Counter tables can only contain primary key + counter columns.
-- last_activity lives in user_room_activity (Table 4a) instead.
-- =============================================================================
CREATE TABLE IF NOT EXISTS user_room_participation (
    user_id text,
    room_id text,
    message_count counter,
    PRIMARY KEY ((user_id), room_id)
) WITH comment = 'User participation message counts per room';

-- =============================================================================
-- Table 5: room_stats
-- Query Pattern: Most active rooms (top N)
-- Analytics: Messages per room per time bucket
-- =============================================================================
CREATE TABLE IF NOT EXISTS room_stats (
    room_id text,
    time_bucket text,
    message_count counter,
    PRIMARY KEY ((room_id), time_bucket)
) WITH CLUSTERING ORDER BY (time_bucket DESC)
  AND comment = 'Room activity statistics bucketed by hour';

-- =============================================================================
-- Table 6: user_stats
-- Query Pattern: Most active users (top N)
-- Analytics: Total message count per user
-- =============================================================================
CREATE TABLE IF NOT EXISTS user_stats (
    user_id text,
    message_count counter,
    PRIMARY KEY (user_id)
) WITH comment = 'Global user activity statistics';

-- =============================================================================
-- Verification Queries (run after schema is applied)
-- =============================================================================
-- DESCRIBE TABLES;
-- DESCRIBE TABLE messages_by_room;
-- SELECT * FROM messages_by_room LIMIT 1;
