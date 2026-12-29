package com.texasholdem.server.session;

import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Optional;

@Component
public class UserInterceptor implements ChannelInterceptor {
    private static final String ROOM_TOPIC_PREFIX = "/topic/room/";

    private final AuthService authService;
    private final RoomManager roomManager;

    public UserInterceptor(AuthService authService) {
        this(authService, null);
    }

    @Autowired
    public UserInterceptor(AuthService authService, RoomManager roomManager) {
        this.authService = authService;
        this.roomManager = roomManager;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command)) {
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
        } else if (StompCommand.SEND.equals(command)) {
            String destination = accessor.getDestination();
            if (destination == null || !destination.startsWith("/app/")) {
                throw new IllegalArgumentException("Forbidden STOMP SEND destination: " + destination);
            }
        } else if (StompCommand.SUBSCRIBE.equals(command)) {
            String destination = accessor.getDestination();
            if (destination != null && destination.startsWith(ROOM_TOPIC_PREFIX) && roomManager != null) {
                Principal user = accessor.getUser();
                String roomId = destination.substring(ROOM_TOPIC_PREFIX.length());
                GameRoom room = roomManager.getRoom(roomId);
                if (user == null || room == null || !room.getPlayerIds().contains(user.getName())) {
                    throw new IllegalArgumentException("Unauthorized room subscription: " + roomId);
                }
            }
        }
        return message;
    }
}
