package com.texasholdem.server.handler;

import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.room.RoomStatus;
import com.texasholdem.server.session.AuthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final RoomManager roomManager;

    public AuthController(AuthService authService) {
        this(authService, null);
    }

    @Autowired
    public AuthController(AuthService authService, RoomManager roomManager) {
        this.authService = authService;
        this.roomManager = roomManager;
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        String nickname = body != null ? body.get("nickname") : null;
        if (roomManager != null && nickname != null && !nickname.trim().isEmpty()) {
            String trimmed = nickname.trim();
            Optional<String> tokenOwner = authService.resolveUser(authHeader);
            boolean isOwnValidToken = tokenOwner.isPresent() && trimmed.equals(tokenOwner.get());
            if (!isOwnValidToken) {
                String activeRoomId = roomManager.getUserRoomId(trimmed);
                if (activeRoomId != null) {
                    GameRoom activeRoom = roomManager.getRoom(activeRoomId);
                    if (activeRoom == null || activeRoom.getStatus() != RoomStatus.CLOSED) {
                        return ResponseEntity.status(HttpStatus.CONFLICT)
                                .body(Collections.singletonMap("error",
                                        "Nickname is currently reserved in an active room"));
                    }
                }
            }
        }
        try {
            AuthService.AuthSession session = authService.login(nickname, authHeader);
            Map<String, String> resp = new HashMap<>();
            resp.put("userId", session.getUserId());
            resp.put("token", session.getToken());
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Collections.singletonMap("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Collections.singletonMap("error", e.getMessage()));
        }
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, String>> me(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<String> userIdOpt = authService.resolveUser(authHeader);
        if (!userIdOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Collections.singletonMap("error", "Invalid or missing session token"));
        }
        String userId = userIdOpt.get();
        Map<String, String> resp = new HashMap<>();
        resp.put("userId", userId);
        if (roomManager != null) {
            String roomId = roomManager.getUserRoomId(userId);
            if (roomId != null) {
                GameRoom room = roomManager.getRoom(roomId);
                if (room != null && room.getStatus() != RoomStatus.CLOSED
                        && room.getPlayerIds().contains(userId)) {
                    resp.put("activeRoomId", room.getRoomId());
                    resp.put("activeRoomName", room.getName());
                }
            }
        }
        return ResponseEntity.ok(resp);
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        authService.logout(authHeader);
        return ResponseEntity.ok(Collections.singletonMap("status", "logged_out"));
    }
}
