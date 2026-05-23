package com.chatflow.server.config;

import com.chatflow.server.messaging.ChannelPool;
import com.chatflow.server.messaging.MessagePublisher;
import com.chatflow.server.messaging.PublisherCircuitBreaker;
import com.chatflow.server.messaging.RabbitMQPublisher;
import com.rabbitmq.client.BuiltinExchangeType;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.RecoveryListener;
import com.rabbitmq.client.Recoverable;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * Spring configuration for RabbitMQ infrastructure.
 */
@Configuration
public class RabbitMQConfig {

    private static final Logger log = LoggerFactory.getLogger(RabbitMQConfig.class);

    @Value("${rabbitmq.host}")
    private String host;

    @Value("${rabbitmq.port:5672}")
    private int port;

    @Value("${rabbitmq.username}")
    private String username;

    @Value("${rabbitmq.password}")
    private String password;

    @Value("${rabbitmq.exchange:chat.exchange}")
    private String exchange;

    @Value("${rabbitmq.channel.pool.size:100}")
    private int channelPoolSize;

    @Value("${rabbitmq.room.count:20}")
    private int roomCount;

    @Value("${rabbitmq.persistent:true}")
    private boolean persistent;

    private Connection  connection;
    private ChannelPool channelPool;

    @Bean
    public Connection rabbitConnection() throws IOException, TimeoutException {
        ConnectionFactory factory = buildConnectionFactory();
        connection = factory.newConnection("chatflow-server");

        log.info("Connected to RabbitMQ at {}:{} (autoRecovery=true, topologyRecovery=true)",
                host, port);

        declareTopology(connection);
        return connection;
    }

    @Bean
    public ChannelPool channelPool(Connection rabbitConnection) {
        channelPool = new ChannelPool(rabbitConnection, channelPoolSize);

        if (rabbitConnection instanceof Recoverable recoverable) {
            recoverable.addRecoveryListener(new RecoveryListener() {
                @Override
                public void handleRecovery(Recoverable recoverable) {
                    log.warn("RabbitMQ connection recovered - rebuilding publisher channel pool");
                    channelPool.rebuildPool();
                }
                @Override
                public void handleRecoveryStarted(Recoverable recoverable) {
                    log.warn("RabbitMQ connection recovery started");
                }
            });
        }

        return channelPool;
    }

    @Bean
    public MessagePublisher messagePublisher(ChannelPool channelPool,
                                            PublisherCircuitBreaker circuitBreaker) {
        return new RabbitMQPublisher(channelPool, circuitBreaker, exchange, persistent);
    }

    @PreDestroy
    public void shutdown() {
        log.info("Shutting down RabbitMQ resources...");
        if (channelPool != null) channelPool.shutdown();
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

    private void declareTopology(Connection conn) throws IOException, TimeoutException {
        try (Channel adminChannel = conn.createChannel()) {
            adminChannel.exchangeDeclare(exchange, BuiltinExchangeType.TOPIC, true);
            log.info("Declared exchange: '{}' (type=topic, durable=true)", exchange);

            Map<String, Object> queueArgs = buildQueueArguments();
            for (int i = 1; i <= roomCount; i++) {
                String name = "room." + i;
                adminChannel.queueDeclare(name, true, false, false, queueArgs);
                adminChannel.queueBind(name, exchange, name);
            }
            log.info("Declared and bound {} room queues (room.1 .. room.{})", roomCount, roomCount);
        }
    }

    private Map<String, Object> buildQueueArguments() {
        Map<String, Object> args = new HashMap<>();
        args.put("x-message-ttl", 60_000);
        args.put("x-max-length",  100_000);
        args.put("x-overflow",    "reject-publish");
        return args;
    }
}
