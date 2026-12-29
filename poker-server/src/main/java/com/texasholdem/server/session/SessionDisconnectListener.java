package com.texasholdem.server.session;

import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.service.BroadcastService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;

@Component
public class SessionDisconnectListener {
    private static final Logger log = LoggerFactory.getLogger(SessionDisconnectListener.class);

    private final RoomManager roomManager;
    private final BroadcastService broadcastService;
    private final AuthService authService;

    public SessionDisconnectListener(RoomManager roomManager, BroadcastService broadcastService,
                                     AuthService authService) {
        this.roomManager = roomManager;
        this.broadcastService = broadcastService;
        this.authService = authService;
    }

    @EventListener
    public void handleDisconnect(SessionDisconnectEvent event) {
        Principal user = event.getUser();
        if (user == null || user.getName() == null) {
            return;
        }
        String userId = user.getName();
        String sessionId = event.getSessionId();
        if (!authService.markOfflineIfCurrent(userId, sessionId)) {
            log.debug("Ignoring stale disconnect event for user {} (session={})", userId, sessionId);
            return;
        }
        String roomId = roomManager.getUserRoomId(userId);
        if (roomId == null) {
            return;
        }
        GameRoom room = roomManager.getRoom(roomId);
        if (room != null) {
            log.info("User {} disconnected (session={}); entering disconnect grace period in room {}",
                    userId, sessionId, roomId);
            room.markDisconnected(userId);
        }
    }
}
