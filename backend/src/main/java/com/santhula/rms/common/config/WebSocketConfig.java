package com.santhula.rms.common.config;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP over WebSocket at {@code /ws} (openapi.yaml x-websocket-events). An in-memory broker carries {@code /topic}
 * (e.g. {@code /topic/pos.orders}) and {@code /user/queue}. Authentication happens on CONNECT, in the channel
 * interceptors other modules provide (the auth module's StompAuthChannelInterceptor), so this class depends on none.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final RmsProperties properties;
    private final List<ChannelInterceptor> inboundInterceptors;

    public WebSocketConfig(RmsProperties properties, List<ChannelInterceptor> inboundInterceptors) {
        this.properties = properties;
        this.inboundInterceptors = inboundInterceptors;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        List<String> origins = properties.corsAllowedOrigins();
        registry.addEndpoint("/ws").setAllowedOriginPatterns(origins == null || origins.isEmpty()
                ? new String[] {"http://localhost:*"} : origins.toArray(String[]::new));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(inboundInterceptors.toArray(ChannelInterceptor[]::new));
    }
}
