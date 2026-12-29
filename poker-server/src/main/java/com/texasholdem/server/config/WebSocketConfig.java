package com.texasholdem.server.config;

import com.texasholdem.server.session.UserInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
    public static final long DEFAULT_HEARTBEAT_MS = 5000L;

    private final UserInterceptor userInterceptor;
    private final long heartbeatMs;

    public WebSocketConfig(UserInterceptor userInterceptor) {
        this(userInterceptor, DEFAULT_HEARTBEAT_MS);
    }

    @Autowired
    public WebSocketConfig(
            UserInterceptor userInterceptor,
            @Value("${poker.ws.heartbeat-ms:5000}") long heartbeatMs) {
        this.userInterceptor = userInterceptor;
        this.heartbeatMs = heartbeatMs > 0 ? heartbeatMs : DEFAULT_HEARTBEAT_MS;
    }

    @Bean(name = "stompHeartbeatTaskScheduler")
    public ThreadPoolTaskScheduler stompHeartbeatTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stomp-heartbeat-");
        scheduler.setDaemon(true);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }

    public long getHeartbeatMs() {
        return heartbeatMs;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue")
                .setTaskScheduler(stompHeartbeatTaskScheduler())
                .setHeartbeatValue(new long[]{heartbeatMs, heartbeatMs});
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws/poker").setAllowedOriginPatterns("*").withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(userInterceptor);
    }
}
