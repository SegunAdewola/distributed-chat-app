package com.chatflow.server.analytics;

import com.datastax.oss.driver.api.core.CqlSession;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.InetSocketAddress;

/**
 * Cassandra connection for Metrics API queries.
 *
 * <p>Creates a separate {@link CqlSession} bean for read operations.
 * This session is used by {@link MetricsService} to query message history
 * and analytics data.
 *
 * <p>Read-only session (no prepared statements for writes).
 */
@Configuration
public class MetricsConfig {

    private static final Logger log = LoggerFactory.getLogger(MetricsConfig.class);

    @Value("${cassandra.contact-points}")
    private String contactPoints;

    @Value("${cassandra.port:9042}")
    private int port;

    @Value("${cassandra.local-datacenter:datacenter1}")
    private String localDatacenter;

    @Value("${cassandra.keyspace:chatflow}")
    private String keyspace;

    private CqlSession session;

    /**
     * Cassandra session for metrics queries.
     *
     * <p>Configuration:
     * - Read-only operations (no prepared statements for writes)
     * - Connection pool: default (1-2 connections sufficient)
     * - Timeout: 10 seconds
     */
    @Bean
    public CqlSession metricsSession() {
        log.info("Connecting to Cassandra for metrics at {}:{} (keyspace: {})",
                contactPoints, port, keyspace);

        session = CqlSession.builder()
                .addContactPoint(new InetSocketAddress(contactPoints, port))
                .withLocalDatacenter(localDatacenter)
                .withKeyspace(keyspace)
                .build();

        log.info("Metrics Cassandra session established");

        return session;
    }

    @PreDestroy
    public void closeSession() {
        if (session != null && !session.isClosed()) {
            log.info("Closing metrics Cassandra session...");
            session.close();
            log.info("Metrics Cassandra session closed");
        }
    }
}
