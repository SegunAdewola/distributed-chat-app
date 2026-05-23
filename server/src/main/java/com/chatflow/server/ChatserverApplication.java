package com.chatflow.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ChatFlow Server v2 Spring Boot application.
 * 
 * WebSocket handling is done via Spring WebSocket (same as an earlier iteration).
 * RabbitMQ integration for message distribution is added.
 */
@SpringBootApplication
public class ChatserverApplication {

    private static final Logger log = LoggerFactory.getLogger(ChatserverApplication.class);

    @Value("${server.instance.id:server-local}")
    private String serverId;

    public static void main(String[] args) {
        SpringApplication.run(ChatserverApplication.class, args);
    }
}
