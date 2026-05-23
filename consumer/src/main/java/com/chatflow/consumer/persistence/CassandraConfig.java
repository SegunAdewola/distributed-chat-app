package com.chatflow.consumer.persistence;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.InetSocketAddress;
import java.time.Duration;

/**
 * Cassandra session and prepared statement configuration. Builds a {@link CqlSession}
 * with a connection pool sized for high-concurrency async writes, and prepares the
 * seven CQL statements used by the persistence layer (four against the regular
 * tables, three against the counter tables).
 *
 * <p>Pool sizing assumes a writer thread pool that flushes batched async writes.
 * The total request capacity (connections per host multiplied by the per-connection
 * max requests) should exceed the peak number of in-flight writes across all
 * writer threads.
 */
@Configuration
public class CassandraConfig {

    private static final Logger log = LoggerFactory.getLogger(CassandraConfig.class);

    @Value("${cassandra.contact-points}")
    private String contactPoints;

    @Value("${cassandra.port:9042}")
    private int port;

    @Value("${cassandra.local-datacenter:datacenter1}")
    private String localDatacenter;

    @Value("${cassandra.keyspace:chatflow}")
    private String keyspace;

    private CqlSession session;

    @Bean
    public CqlSession cassandraSession() {
        log.info("Connecting to Cassandra at {}:{} (keyspace: {}, datacenter: {})",
                contactPoints, port, keyspace, localDatacenter);

        DriverConfigLoader configLoader = DriverConfigLoader.programmaticBuilder()
                .withInt(DefaultDriverOption.CONNECTION_POOL_LOCAL_SIZE, 8)
                .withInt(DefaultDriverOption.CONNECTION_MAX_REQUESTS, 4096)
                .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .build();

        session = CqlSession.builder()
                .addContactPoint(new InetSocketAddress(contactPoints, port))
                .withLocalDatacenter(localDatacenter)
                .withKeyspace(keyspace)
                .withConfigLoader(configLoader)
                .build();

        log.info("Cassandra session established - pool: 8 connections x 4096 max requests = 32768 capacity");

        return session;
    }

    @PreDestroy
    public void closeSession() {
        if (session != null && !session.isClosed()) {
            log.info("Closing Cassandra session...");
            session.close();
            log.info("Cassandra session closed");
        }
    }

    // =========================================================================
    // Regular (non-counter) prepared statements
    // =========================================================================

    @Bean
    public PreparedStatement insertMessagesByRoom(CqlSession session) {
        return session.prepare(
                "INSERT INTO messages_by_room " +
                "(room_id, server_timestamp, message_id, user_id, username, message, " +
                "message_type, client_timestamp, server_id, client_ip) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
    }

    @Bean
    public PreparedStatement insertMessagesByUser(CqlSession session) {
        return session.prepare(
                "INSERT INTO messages_by_user " +
                "(user_id, server_timestamp, message_id, room_id, username, message, message_type) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)");
    }

    @Bean
    public PreparedStatement insertActiveUsers(CqlSession session) {
        return session.prepare(
                "INSERT INTO active_users_by_time " +
                "(time_bucket, user_id, last_seen) " +
                "VALUES (?, ?, ?)");
    }

    @Bean
    public PreparedStatement insertUserRoomActivity(CqlSession session) {
        return session.prepare(
                "INSERT INTO user_room_activity " +
                "(user_id, room_id, last_activity) " +
                "VALUES (?, ?, ?)");
    }

    // =========================================================================
    // Counter prepared statements
    // =========================================================================

    @Bean
    public PreparedStatement updateUserRoomParticipation(CqlSession session) {
        return session.prepare(
                "UPDATE user_room_participation " +
                "SET message_count = message_count + 1 " +
                "WHERE user_id = ? AND room_id = ?");
    }

    @Bean
    public PreparedStatement incrementRoomStats(CqlSession session) {
        return session.prepare(
                "UPDATE room_stats " +
                "SET message_count = message_count + 1 " +
                "WHERE room_id = ? AND time_bucket = ?");
    }

    @Bean
    public PreparedStatement incrementUserStats(CqlSession session) {
        return session.prepare(
                "UPDATE user_stats " +
                "SET message_count = message_count + 1 " +
                "WHERE user_id = ?");
    }
}
