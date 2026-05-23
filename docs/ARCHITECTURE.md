# Architecture

## Components

The system is five processes: a Spring Boot **server** that owns the
WebSocket layer, a **consumer** that drains RabbitMQ into Cassandra, a
**client** used for load generation, RabbitMQ, Cassandra, and Redis. The
server and consumer are independently deployable. Multiple server
instances can run behind a load balancer; the consumer runs as one
process per environment.

## Write path

1. The client opens a WebSocket connection to `/chat/{roomId}` through the
   load balancer. Sticky sessions are required so a connection stays on
   one server for its lifetime.
2. `ChatWebSocketHandler` receives the JSON payload. `ChatMessageValidator`
   checks the user id range, username pattern, body length, ISO-8601
   timestamp, and message type.
3. The handler wraps the validated message in `QueueMessage`, adding a
   generated id, the server id, the client ip, and a server-side
   timestamp.
4. `RabbitMQPublisher` borrows a channel from `ChannelPool`, publishes to
   the topic exchange with routing key `room.{roomId}`, and returns the
   channel. `PublisherCircuitBreaker` short-circuits the call after
   repeated failures.
5. The handler sends an ACK back to the client. Client-measured latency
   spans from `send()` to ACK receipt.
6. `RoomSubscriberThread` on the same server (and on every other server
   bound to that queue) picks up the message and asks `SessionRegistry`
   to broadcast it to every session currently in the room.
7. `RoomConsumerThread` on the consumer picks up the same message on its
   own AMQP consumer. `DeliveryProcessor` records metrics, updates room
   state, and enqueues the message into the write-behind buffer
   (`BlockingQueue<QueueMessage>`). The RabbitMQ ACK is sent at enqueue
   time.
8. One of the `BatchWriter` threads drains the buffer. It accumulates
   until the configured batch size or flush interval is hit, then calls
   `CassandraPersister.persistBatch()`.
9. `CassandraPersister` fires one async write per target table. Regular
   tables (`messages_by_room`, `messages_by_user`, `active_users_by_time`,
   `user_room_activity`) and counter tables (`user_room_participation`,
   `room_stats`, `user_stats`) are written separately because Cassandra
   does not allow counter and non-counter columns in the same statement.
   All futures are joined before the batch returns. Failures retry with
   exponential backoff and ultimately land in the dead letter queue.

## Read path

1. An HTTP request hits `/api/metrics/...` through the load balancer.
2. `MetricsController` dispatches to `MetricsService`.
3. Spring's cache layer derives a cache key from the endpoint and
   arguments and checks Redis. A hit returns the cached JSON immediately.
4. On a miss the corresponding `PreparedStatement` runs against
   Cassandra. Prepared statements are built once at service construction
   and reused for the lifetime of the application.
5. The result is serialized to JSON, stored in Redis with the cache zone
   TTL, and returned to the caller.

## Component breakdown

### server

| Package         | Responsibility                                                |
|-----------------|---------------------------------------------------------------|
| `websocket`     | Connection lifecycle, message routing, session registry        |
| `validation`    | Field-level validation of inbound messages                     |
| `messaging`     | RabbitMQ channel pool, publisher, circuit breaker              |
| `subscription`  | Server-side AMQP consumer for the broadcast path               |
| `analytics`     | REST API, metrics service, DTOs, Cassandra prepared statements |
| `config`        | RabbitMQ topology, Redis cache manager, WebSocket configuration|
| `metrics`       | Throughput counters exposed at `/throughput`                   |

The server-side subscription is the key shape decision. Each server
binds to the same room queues it might receive sends for. When one
server publishes, every server consumes; each broadcasts to whatever
sessions it locally holds. There is no separate broadcaster process and
no cross-server discovery.

### consumer

| Package                    | Responsibility                                       |
|----------------------------|------------------------------------------------------|
| `pipeline`                 | AMQP consumer threads, round-robin queue assignment  |
| `processing`               | Per-message pipeline (metrics, state, persist)       |
| `persistence`              | Write-behind buffer, batch writers, CQL execution    |
| `persistence/resilience`   | Circuit breaker, exponential backoff, DLQ publisher  |
| `state`                    | Room session and active user tracking                |

The consumer ACKs RabbitMQ at enqueue time. That decouples consumption
rate from database throughput, but it also means a crash between enqueue
and persist loses messages. The dead letter queue catches Cassandra
failures; an outright process crash with messages in flight is the
trade-off.

### client

The load client opens a fixed pool of persistent WebSocket connections
sharded across rooms, then spins up worker threads that pull pre-generated
messages from a queue and send them through round-robin connection
selection. Latency is measured from `send` to ACK on each message. CSV
output and percentile summaries are produced at the end.

## Cassandra schema

Six tables, eight query patterns. Each table is shaped around exactly
one read.

| Table                      | Partition key            | Cluster key                 | Query                                   |
|----------------------------|--------------------------|-----------------------------|------------------------------------------|
| `messages_by_room`         | `room_id`                | `server_timestamp, msg_id`  | Messages in a room over a time window    |
| `messages_by_user`         | `user_id`                | `server_timestamp, msg_id`  | A user's message history                  |
| `active_users_by_time`     | `time_bucket` (hourly)   | `user_id`                   | Active users in a window                  |
| `user_room_activity`       | `user_id`                | `room_id`                   | Rooms a user has participated in          |
| `user_room_participation`  | `user_id`                | `room_id`                   | Messages a user has sent per room (counter)|
| `room_stats`               | `room_id`                | `time_bucket DESC`          | Activity per room per hour (counter)      |
| `user_stats`               | `user_id`                | (none)                      | Lifetime messages per user (counter)      |

Counter tables and regular tables are split because Cassandra forbids
mixing counter and non-counter columns in a single table or batch. Writes
go out as individual async statements rather than multi-partition
batches: token-aware routing sends each write directly to its partition
owner without any coordinator overhead.

## Threading model

### server (per instance)
- One Spring main thread (Tomcat HTTP + WebSocket worker pool).
- A pool of AMQP channels (default 100) shared across publish calls.
- A pool of subscriber threads (default 4) each binding to a slice of
  the room queues.

### consumer
- A pool of room consumer threads (default 80) each holding one AMQP
  channel.
- A pool of writer threads (default 16) draining a shared bounded queue.
- One metrics logger thread.

### client
- One generator thread that pre-builds every message off the hot path.
- A warmup pool that opens initial connections and primes them.
- A main worker pool that sends from the pre-generated queue until the
  target message count is hit.

## Failure handling

| Failure                  | Behavior                                                                   |
|--------------------------|----------------------------------------------------------------------------|
| RabbitMQ unavailable     | Publisher circuit breaker trips, callers get retryable errors              |
| Cassandra unavailable    | Database circuit breaker trips, messages go to the dead letter queue       |
| Cassandra slow           | Exponential backoff retries on the write path before failing               |
| Write-behind queue full  | Inbound delivery is dropped and counted in metrics                         |
| Redis unavailable        | Cache lookups fall through, Cassandra serves every request                 |
| Client disconnect        | The client reconnects through the connection pool's retry logic            |
| AMQP connection drop     | Auto-recovery rebuilds the channels and re-registers consumers             |
