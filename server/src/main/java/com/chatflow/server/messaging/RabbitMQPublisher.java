package com.chatflow.server.messaging;

import com.chatflow.server.model.QueueMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.MessageProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes validated chat messages to RabbitMQ via a managed channel pool.
 *
 * <p>A4 optimization: configurable message persistence. Non-persistent messages
 * skip the broker's disk write, reducing publish latency by ~50% under load.
 * Use {@code rabbitmq.persistent=false} for benchmarks where message durability
 * is not needed.
 */
public class RabbitMQPublisher implements MessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(RabbitMQPublisher.class);

    private final ChannelPool             channelPool;
    private final PublisherCircuitBreaker circuitBreaker;
    private final String                  exchange;
    private final ObjectMapper            objectMapper;
    private final AMQP.BasicProperties    messageProperties;

    /**
     * @param channelPool    Pool of AMQP channels.
     * @param circuitBreaker Shared singleton.
     * @param exchange       RabbitMQ topic exchange name.
     * @param persistent     If true, messages are marked as persistent (survives broker restart).
     *                       If false, messages are transient (faster, lost on broker restart).
     */
    public RabbitMQPublisher(ChannelPool channelPool,
                             PublisherCircuitBreaker circuitBreaker,
                             String exchange,
                             boolean persistent) {
        this.channelPool       = channelPool;
        this.circuitBreaker    = circuitBreaker;
        this.exchange          = exchange;
        this.objectMapper      = new ObjectMapper();
        this.messageProperties = persistent
                ? MessageProperties.PERSISTENT_TEXT_PLAIN
                : MessageProperties.TEXT_PLAIN;

        log.info("RabbitMQPublisher initialized: exchange='{}', persistent={}",
                exchange, persistent);
    }

    @Override
    public void publish(QueueMessage message) throws PublishException {
        byte[] body       = serialize(message);
        String routingKey = "room." + message.getRoomId();

        circuitBreaker.call(() -> {
            Channel channel = channelPool.borrowChannel();
            try {
                channel.basicPublish(exchange, routingKey, messageProperties, body);
                channelPool.returnChannel(channel);
                log.debug("Published {} to key '{}'", message.getMessageId(), routingKey);
            } catch (Exception e) {
                channelPool.replaceChannel(channel);
                throw e;
            }
        });
    }

    private byte[] serialize(QueueMessage message) throws PublishException {
        try {
            return objectMapper.writeValueAsBytes(message);
        } catch (Exception e) {
            throw new PublishException(
                    "Failed to serialize QueueMessage " + message.getMessageId()
                    + ": " + e.getMessage(), e);
        }
    }
}
