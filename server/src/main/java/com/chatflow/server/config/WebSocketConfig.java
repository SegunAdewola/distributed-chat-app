package com.chatflow.server.config;

import com.chatflow.server.websocket.ChatWebSocketHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/**
 * WebSocket configuration for the ChatFlow server.
 *
 * <p>Configures both the handler registration and critical Tomcat container settings.
 * The {@link #createWebSocketContainer()} bean is essential without it, Tomcat uses
 * a default {@code asyncSendTimeout} of only 50ms, which causes sessions to be dropped
 * under high load before messages can be written.
 *
 * <p>Timeout settings:
 * <ul>
 *   <li>{@code asyncSendTimeout = 30,000ms} allows async writes to complete under load.
 *       Tomcat's 50ms default is far too aggressive for sustained high throughput.</li>
 *   <li>{@code maxSessionIdleTimeout = 3,600,000ms} (1 hour) prevents idle timeout
 *       during load tests where connections may go quiet between message bursts.</li>
 * </ul>
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler chatWebSocketHandler;

    public WebSocketConfig(ChatWebSocketHandler chatWebSocketHandler) {
        this.chatWebSocketHandler = chatWebSocketHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(chatWebSocketHandler, "/chat/{roomId}").setAllowedOrigins("*");
    }

    /**
     * Configure the underlying Tomcat WebSocket container.
     *
     * <p><b>Critical fix for zero throughput under load:</b> Tomcat's default
     * {@code asyncSendTimeout} is 50ms. Under high message volume, async writes
     * cannot complete in 50ms, causing Tomcat to close sessions before any
     * messages are delivered. Setting this to 30 seconds eliminates the issue.
     *
     * @return Configured container factory bean.
     */
    @Bean
    public ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setAsyncSendTimeout(30_000L);       // 30 seconds (Tomcat default: 50ms)
        container.setMaxSessionIdleTimeout(3_600_000L); // 1 hour
        return container;
    }
}
