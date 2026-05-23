package com.chatflow.consumer.config;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.Recoverable;
import com.rabbitmq.client.RecoveryListener;

import jakarta.annotation.PreDestroy;

/**
 * Spring configuration for RabbitMQ connections.
 *
 * <p>Produces:
 * <ul>
 *   <li>{@link Connection} bean for RoomConsumerThread push consumption </li>
 *   <li>{@link RabbitTemplate} bean for DeadLetterPublisher </li>
 *   <li>{@link Queue} bean chatflow.dlq dead letter queue </li>
 * </ul>
 *
 * <p>Recovery settings:
 * - AutomaticRecoveryEnabled: reconnects after network interruptions
 * - TopologyRecoveryEnabled: re-registers basicConsume subscriptions automatically
 */
@Configuration
public class RabbitMQConsumerConfig {

    private static final Logger log = LoggerFactory.getLogger(RabbitMQConsumerConfig.class);

    @Value("${rabbitmq.host}")
    private String host;

    @Value("${rabbitmq.port:5672}")
    private int port;

    @Value("${rabbitmq.username}")
    private String username;

    @Value("${rabbitmq.password}")
    private String password;

    private Connection connection;

    /**
     * Singleton AMQP connection for RoomConsumerThread push consumption.
     */
    @Bean
    public Connection rabbitConnection() throws IOException, TimeoutException {
        ConnectionFactory factory = buildConnectionFactory();
        connection = factory.newConnection("chatflow-consumer");

        log.info("Connected to RabbitMQ at {}:{} (autoRecovery=true, topologyRecovery=true)",
                host, port);

        registerRecoveryListener(connection);
        return connection;
    }

    /**
     * Spring AMQP connection factory for RabbitTemplate (DLQ publishing).
     *
     * <p>A3: Separate connection factory for DeadLetterPublisher.
     * Uses Spring's abstraction layer instead of raw AMQP client.
     */
    @Bean
    public org.springframework.amqp.rabbit.connection.ConnectionFactory springConnectionFactory() {
        CachingConnectionFactory factory = new CachingConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername(username);
        factory.setPassword(password);
        
        log.info("Created Spring AMQP connection factory for DLQ publishing");
        return factory;
    }

    /**
     * RabbitTemplate for publishing to dead letter queue.
     *
     * <p>A3: Used by DeadLetterPublisher when persistence fails.
     */
    @Bean
    public RabbitTemplate rabbitTemplate(
            org.springframework.amqp.rabbit.connection.ConnectionFactory springConnectionFactory) {
        return new RabbitTemplate(springConnectionFactory);
    }

    /**
     * Dead letter queue declaration.
     *
     * <p>A3: Stores messages that failed to persist after all retry attempts.
     * <p>TTL: 24 hours (messages auto-expire after 1 day)
     */
    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable("chatflow.dlq")
                .withArgument("x-message-ttl", 86400000)  // 24 hours in milliseconds
                .build();
    }

    @PreDestroy
    public void closeConnection() {
        if (connection != null && connection.isOpen()) {
            try {
                connection.close();
                log.info("RabbitMQ connection closed");
            } catch (IOException e) {
                log.warn("Error closing RabbitMQ connection: {}", e.getMessage());
            }
        }
    }

    private ConnectionFactory buildConnectionFactory() {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setAutomaticRecoveryEnabled(true);
        factory.setTopologyRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(5_000);
        factory.setConnectionTimeout(10_000);
        factory.setRequestedHeartbeat(60);
        return factory;
    }

    private void registerRecoveryListener(Connection conn) {
        if (conn instanceof Recoverable recoverable) {
            recoverable.addRecoveryListener(new RecoveryListener() {
                @Override
                public void handleRecovery(Recoverable r) {
                    log.info("RabbitMQ connection recovered");
                }

                @Override
                public void handleRecoveryStarted(Recoverable r) {
                    log.warn("RabbitMQ connection recovery in progress...");
                }
            });
        }
    }
}
