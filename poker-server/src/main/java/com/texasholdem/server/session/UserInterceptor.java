package com.texasholdem.server.session;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class UserInterceptor implements ChannelInterceptor {
    private final AuthService authService;

    public UserInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
            String token = accessor.getFirstNativeHeader("token");
            if (token == null || token.trim().isEmpty()) {
                token = accessor.getFirstNativeHeader("Authorization");
            }
            Optional<String> resolved = authService.resolveUser(token);
            if (!resolved.isPresent()) {
                throw new IllegalArgumentException("Unauthorized WebSocket connection: valid token required");
            }
            final String userId = resolved.get();
            authService.markOnline(userId);
            accessor.setUser(() -> userId);
        }
        return message;
    }
}
