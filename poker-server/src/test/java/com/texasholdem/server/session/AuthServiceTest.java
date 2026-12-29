package com.texasholdem.server.session;

import com.texasholdem.common.protocol.SessionReplacedMessage;
import com.texasholdem.server.handler.AuthController;
import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.room.RoomStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AuthServiceTest {

    @Test
    void loginIssuesTokenPreventsOnlineSpoofingAndSupportsRefresh() {
        AuthService auth = new AuthService();

        AuthService.AuthSession s1 = auth.login("alice", null);
        assertEquals("alice", s1.getUserId());
        assertNotNull(s1.getToken());
        assertEquals("alice", auth.resolveUser("Bearer " + s1.getToken()).orElse(null));

        // While alice is online, another client without her token cannot spoof her nickname
        auth.markOnline("alice");
        assertThrows(IllegalStateException.class, () -> auth.login("alice", null));

        // Same client refreshing with valid token succeeds
        AuthService.AuthSession refreshed = auth.login("alice", s1.getToken());
        assertEquals(s1.getToken(), refreshed.getToken());

        // Logout invalidates token and releases online status
        auth.logout(s1.getToken());
        assertFalse(auth.resolveUser(s1.getToken()).isPresent());
        AuthService.AuthSession relogin = auth.login("alice", null);
        assertNotEquals(s1.getToken(), relogin.getToken());
    }

    @Test
    void sessionGenerationAntiRacePreventsStaleDisconnectFromEvictingNewSession() {
        AuthService auth = new AuthService();

        assertNull(auth.replaceOnlineSession("alice", "sess-1"));
        assertTrue(auth.isOnline("alice"));
        assertEquals("sess-1", auth.getActiveSessionId("alice"));

        // Second tab or refresh connects before old disconnect arrives
        String previous = auth.replaceOnlineSession("alice", "sess-2");
        assertEquals("sess-1", previous);
        assertEquals("sess-2", auth.getActiveSessionId("alice"));

        // Late disconnect from sess-1 MUST NOT mark alice offline
        assertFalse(auth.markOfflineIfCurrent("alice", "sess-1"));
        assertTrue(auth.isOnline("alice"));
        assertEquals("sess-2", auth.getActiveSessionId("alice"));

        // Disconnect from current sess-2 marks alice offline
        assertTrue(auth.markOfflineIfCurrent("alice", "sess-2"));
        assertFalse(auth.isOnline("alice"));
        assertEquals(0, auth.getOnlineUserCount());
    }

    @Test
    void userInterceptorNotifiesPreviousSessionWhenReplacedBySecondTab() {
        AuthService auth = new AuthService();
        AuthService.AuthSession session = auth.login("alice", null);
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        UserInterceptor interceptor = new UserInterceptor(auth, null, template);

        Message<?> connect1 = buildConnectMessage("sess-1", session.getToken());
        interceptor.preSend(connect1, mock(MessageChannel.class));
        verifyNoInteractions(template);

        Message<?> connect2 = buildConnectMessage("sess-2", session.getToken());
        interceptor.preSend(connect2, mock(MessageChannel.class));

        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<MessageHeaders> headersCaptor = ArgumentCaptor.forClass(MessageHeaders.class);
        verify(template).convertAndSendToUser(
                eq("sess-1"),
                eq("/queue/session-replaced"),
                payloadCaptor.capture(),
                headersCaptor.capture());

        assertInstanceOf(SessionReplacedMessage.class, payloadCaptor.getValue());
        assertEquals("sess-1", SimpMessageHeaderAccessor.getSessionId(headersCaptor.getValue()));
    }

    @Test
    void authControllerProtectsGracePeriodSeatAndReturnsActiveRoomInMe() {
        AuthService auth = new AuthService();
        AuthService.AuthSession alice = auth.login("alice", null);

        RoomManager roomManager = mock(RoomManager.class);
        GameRoom activeRoom = mock(GameRoom.class);
        when(roomManager.getUserRoomId("alice")).thenReturn("room_1");
        when(roomManager.getRoom("room_1")).thenReturn(activeRoom);
        when(activeRoom.getRoomId()).thenReturn("room_1");
        when(activeRoom.getName()).thenReturn("VIP Table");
        when(activeRoom.getStatus()).thenReturn(RoomStatus.PLAYING);
        when(activeRoom.getPlayerIds()).thenReturn(Set.of("alice", "Bot_1"));

        AuthController controller = new AuthController(auth, roomManager);

        // Stranger without token during Alice's 120s grace period (Alice is offline) MUST get 409 Conflict
        assertFalse(auth.isOnline("alice"));
        ResponseEntity<Map<String, String>> spoofResp =
                controller.login(Collections.singletonMap("nickname", "alice"), null);
        assertEquals(HttpStatus.CONFLICT, spoofResp.getStatusCode());

        // Alice herself with her valid token succeeds
        ResponseEntity<Map<String, String>> selfResp =
                controller.login(Collections.singletonMap("nickname", "alice"), "Bearer " + alice.getToken());
        assertEquals(HttpStatus.OK, selfResp.getStatusCode());
        assertEquals(alice.getToken(), selfResp.getBody().get("token"));

        // GET /api/auth/me includes activeRoomId and activeRoomName
        ResponseEntity<Map<String, String>> meResp = controller.me("Bearer " + alice.getToken());
        assertEquals(HttpStatus.OK, meResp.getStatusCode());
        assertEquals("alice", meResp.getBody().get("userId"));
        assertEquals("room_1", meResp.getBody().get("activeRoomId"));
        assertEquals("VIP Table", meResp.getBody().get("activeRoomName"));

        // Once room is CLOSED, /api/auth/me omits activeRoomId
        when(activeRoom.getStatus()).thenReturn(RoomStatus.CLOSED);
        ResponseEntity<Map<String, String>> meClosedResp = controller.me("Bearer " + alice.getToken());
        assertEquals(HttpStatus.OK, meClosedResp.getStatusCode());
        assertNull(meClosedResp.getBody().get("activeRoomId"));
    }

    private static Message<?> buildConnectMessage(String sessionId, String token) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setSessionId(sessionId);
        accessor.setNativeHeader("token", token);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
