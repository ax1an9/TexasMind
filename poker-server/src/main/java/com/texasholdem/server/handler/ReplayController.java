package com.texasholdem.server.handler;

import com.texasholdem.server.replay.GameSessionRecord;
import com.texasholdem.server.replay.HandRecord;
import com.texasholdem.server.replay.ReplayStore;
import com.texasholdem.server.session.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/replays")
public class ReplayController {
    private final ReplayStore replayStore;
    private final AuthService authService;

    public ReplayController(ReplayStore replayStore, AuthService authService) {
        this.replayStore = replayStore;
        this.authService = authService;
    }

    @GetMapping("/sessions")
    public ResponseEntity<?> listSessions(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        if (!authService.resolveUser(authHeader).isPresent()) {
            return unauthorized();
        }
        List<GameSessionRecord> sessions = replayStore.listSessions();
        List<Map<String, Object>> summaries = new ArrayList<>();
        for (GameSessionRecord s : sessions) {
            List<Integer> handNumbers = replayStore.listHandNumbers(s.getSessionId());
            if (handNumbers.isEmpty()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sessionId", s.getSessionId());
            item.put("roomId", s.getRoomId());
            item.put("startTime", s.getStartTime());
            item.put("endTime", s.getEndTime());
            item.put("players", s.getPlayers());
            item.put("finalChips", s.getFinalChips());
            item.put("handCount", handNumbers.size());
            item.put("handNumbers", handNumbers);
            summaries.add(item);
        }
        return ResponseEntity.ok(Collections.singletonMap("sessions", summaries));
    }

    @GetMapping("/sessions/{sessionId}")
    public ResponseEntity<?> getSession(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        if (!authService.resolveUser(authHeader).isPresent()) {
            return unauthorized();
        }
        Optional<GameSessionRecord> sessionOpt = replayStore.getSession(sessionId);
        if (!sessionOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Replay session not found"));
        }
        GameSessionRecord s = sessionOpt.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionId", s.getSessionId());
        body.put("roomId", s.getRoomId());
        body.put("startTime", s.getStartTime());
        body.put("endTime", s.getEndTime());
        body.put("players", s.getPlayers());
        body.put("finalChips", s.getFinalChips());
        body.put("handNumbers", replayStore.listHandNumbers(sessionId));
        return ResponseEntity.ok(body);
    }

    @GetMapping("/sessions/{sessionId}/hands/{handNumber}")
    public ResponseEntity<?> getHand(
            @PathVariable String sessionId,
            @PathVariable int handNumber,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        if (!authService.resolveUser(authHeader).isPresent()) {
            return unauthorized();
        }
        Optional<HandRecord> handOpt = replayStore.getHand(sessionId, handNumber);
        if (!handOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Hand replay not found"));
        }
        return ResponseEntity.ok(handOpt.get());
    }

    private ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Collections.singletonMap("error", "Valid session token required"));
    }
}
