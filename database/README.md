# Database schema

Cassandra schema for ChatFlow. The schema is shaped around the read
patterns the metrics API needs to serve, not around normalization.

## Files

- `schema.cql` Cassandra DDL for all six tables.
- `setup.sh` Applies `schema.cql` to a Cassandra node over `cqlsh`.

## Tables

| Table                      | Partition key            | Read pattern                              |
|----------------------------|--------------------------|-------------------------------------------|
| `messages_by_room`         | `room_id`                | Messages in a room over a time window     |
| `messages_by_user`         | `user_id`                | A user's message history                   |
| `active_users_by_time`     | `time_bucket` (hourly)   | Active users in a window                   |
| `user_room_activity`       | `user_id`                | Rooms a user has participated in           |
| `user_room_participation`  | `user_id`                | Per-room message counter for a user        |
| `room_stats`               | `room_id`                | Per-hour message counter for a room        |
| `user_stats`               | `user_id`                | Lifetime message counter for a user        |

Each message produces six to seven writes, one per table. Cassandra
absorbs that comfortably and every read stays single-partition.

## Apply

```bash
bash database/setup.sh <cassandra-host>
```

## Verify

```bash
cqlsh <cassandra-host>
USE chatflow;
DESCRIBE TABLES;
```

## Notes

Counter tables can only hold primary-key columns and counter columns.
That is why per-user-per-room activity is split into a regular
`user_room_activity` table (which keeps the `last_activity` timestamp)
and a counter `user_room_participation` table (which keeps the message
count).

`LeveledCompactionStrategy` is set on the message tables to keep
range-read latency consistent.
