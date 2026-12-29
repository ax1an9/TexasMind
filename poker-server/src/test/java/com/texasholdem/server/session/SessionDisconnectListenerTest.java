package com.texasholdem.server.session;

import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.service.BroadcastService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class SessionDisconnectListenerTest {

    @Test
    void ignoresStaleSessionDisconnectWhenNewerSessionIsActive() {
        AuthService authService = new AuthService();
        authService.replaceOnlineSession("alice", "sess-1");
        authService.replaceOnlineSession("alice", "sess-2");

        RoomManager roomManager = mock(RoomManager.class);
        BroadcastService broadcastService = mock(BroadcastService.class);
        SessionDisconnectListener listener =
                new SessionDisconnectListener(roomManager, broadcastService, authService);

        SessionDisconnectEvent staleEvent = disconnectEvent("alice", "sess-1");
        listener.handleDisconnect(staleEvent);

        assertTrue(authService.isOnline("alice"));
        verifyNoInteractions(roomManager);
        verifyNoInteractions(broadcastService);
    }

    @Test
    void marksPlayerDisconnectedInsteadOfImmediatelyRemovingSeatForCurrentSession() {
        AuthService authService = new AuthService();
        authService.replaceOnlineSession("alice", "sess-2");

        RoomManager roomManager = mock(RoomManager.class);
        GameRoom room = mock(GameRoom.class);
        BroadcastService broadcastService = mock(BroadcastService.class);
        when(roomManager.getUserRoomId("alice")).thenReturn("room_1");
        when(roomManager.getRoom("room_1")).thenReturn(room);

        SessionDisconnectListener listener =
                new SessionDisconnectListener(roomManager, broadcastService, authService);

        listener.handleDisconnect(disconnectEvent("alice", "sess-2"));

        assertFalse(authService.isOnline("alice"));
        verify(room).markDisconnected("alice");
        verify(room, never()).removePlayer(anyString());
        verify(roomManager, never()).unregisterUserRoom(anyString(), anyString());
    }

    private static SessionDisconnectEvent disconnectEvent(String userId, String sessionId) {
        Message<byte[]> msg = MessageBuilder.withPayload(new byte[0]).build();
        Principal principal = () -> userId;
        return new SessionDisconnectEvent(new Object(), msg, sessionId, CloseStatus.NORMAL, principal);
    }
}
