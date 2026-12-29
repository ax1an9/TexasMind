package com.texasholdem.server.session;

import com.texasholdem.common.protocol.SessionReplacedMessage;
import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Optional;
import java.util.function.Supplier;

@Component
public class UserInterceptor implements ChannelInterceptor {
    private static final Logger log = LoggerFactory.getLogger(UserInterceptor.class);
    private static final String ROOM_TOPIC_PREFIX = "/topic/room/";

    private final AuthService authService;
    private final Supplier<RoomManager> roomManagerSupplier;
    private final Supplier<SimpMessagingTemplate> messagingTemplateSupplier;

    public UserInterceptor(AuthService authService) {
        this(authService, (Supplier<RoomManager>) null, (Supplier<SimpMessagingTemplate>) null);
    }

    public UserInterceptor(AuthService authService, RoomManager roomManager) {
        this(authService, () -> roomManager, (Supplier<SimpMessagingTemplate>) null);
    }

    public UserInterceptor(AuthService authService, RoomManager roomManager,
                           SimpMessagingTemplate messagingTemplate) {
        this(authService, () -> roomManager, () -> messagingTemplate);
    }

    @Autowired
    public UserInterceptor(AuthService authService,
                           ObjectProvider<RoomManager> roomManagerProvider,
                           ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider) {
        this(authService,
                roomManagerProvider != null ? roomManagerProvider::getIfAvailable : null,
                messagingTemplateProvider != null ? messagingTemplateProvider::getIfAvailable : null);
    }

    private UserInterceptor(AuthService authService,
                            Supplier<RoomManager> roomManagerSupplier,
                            Supplier<SimpMessagingTemplate> messagingTemplateSupplier) {
        this.authService = authService;
        this.roomManagerSupplier = roomManagerSupplier;
        this.messagingTemplateSupplier = messagingTemplateSupplier;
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
            String sessionId = accessor.getSessionId();
            String previousSessionId = authService.replaceOnlineSession(userId, sessionId);
            accessor.setUser(() -> userId);

            if (previousSessionId != null && !previousSessionId.equals(sessionId)) {
                notifyReplacedSession(userId, previousSessionId);
            }
        } else if (StompCommand.SEND.equals(command)) {
            String destination = accessor.getDestination();
            if (destination == null || !destination.startsWith("/app/")) {
                throw new IllegalArgumentException("Forbidden STOMP SEND destination: " + destination);
            }
        } else if (StompCommand.SUBSCRIBE.equals(command)) {
            String destination = accessor.getDestination();
            RoomManager roomManager = roomManagerSupplier != null ? roomManagerSupplier.get() : null;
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

    private void notifyReplacedSession(String userId, String previousSessionId) {
        SimpMessagingTemplate template = messagingTemplateSupplier != null ? messagingTemplateSupplier.get() : null;
        if (template == null) {
            return;
        }
        try {
            SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(previousSessionId);
            headers.setLeaveMutable(true);
            template.convertAndSendToUser(
                    previousSessionId,
                    "/queue/session-replaced",
                    new SessionReplacedMessage("Session replaced by another tab or device"),
                    headers.getMessageHeaders());
            log.info("Notified replaced STOMP session {} for user {}", previousSessionId, userId);
        } catch (Exception e) {
            log.warn("Failed to send SESSION_REPLACED to old session {} for user {}: {}",
                    previousSessionId, userId, e.getMessage());
        }
    }
}
