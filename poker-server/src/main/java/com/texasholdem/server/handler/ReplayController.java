package com.texasholdem.server.handler;

import com.texasholdem.server.replay.GameSessionRecord;
import com.texasholdem.server.replay.HandAnalysisResult;
import com.texasholdem.server.replay.HandAnalysisService;
import com.texasholdem.server.replay.HandRecord;
import com.texasholdem.server.replay.ReplayStore;
import com.texasholdem.server.session.AuthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/replays")
public class ReplayController {
    private final ReplayStore replayStore;
    private final AuthService authService;
    private final HandAnalysisService handAnalysisService;

    public ReplayController(ReplayStore replayStore, AuthService authService) {
        this(replayStore, authService, null);
    }

    @Autowired
    public ReplayController(ReplayStore replayStore, AuthService authService,
                            HandAnalysisService handAnalysisService) {
        this.replayStore = replayStore;
        this.authService = authService;
        this.handAnalysisService = handAnalysisService;
    }

    @GetMapping("/sessions")
    public ResponseEntity<?> listSessions(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<String> userOpt = authService.resolveUser(authHeader);
        if (!userOpt.isPresent()) {
            return unauthorized();
        }
        String userId = userOpt.get();
        List<GameSessionRecord> sessions = replayStore.listSessions();
        List<Map<String, Object>> summaries = new ArrayList<>();
        for (GameSessionRecord s : sessions) {
            if (!isParticipant(s, userId)) continue;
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
        Optional<String> userOpt = authService.resolveUser(authHeader);
        if (!userOpt.isPresent()) {
            return unauthorized();
        }
        String userId = userOpt.get();
        Optional<GameSessionRecord> sessionOpt = replayStore.getSession(sessionId);
        if (!sessionOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Replay session not found"));
        }
        GameSessionRecord s = sessionOpt.get();
        if (!isParticipant(s, userId)) {
            return forbidden();
        }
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
        Optional<String> userOpt = authService.resolveUser(authHeader);
        if (!userOpt.isPresent()) {
            return unauthorized();
        }
        String userId = userOpt.get();
        Optional<GameSessionRecord> sessionOpt = replayStore.getSession(sessionId);
        if (!sessionOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Replay session not found"));
        }
        if (!isParticipant(sessionOpt.get(), userId)) {
            return forbidden();
        }
        Optional<HandRecord> handOpt = replayStore.getHand(sessionId, handNumber);
        if (!handOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Hand replay not found"));
        }
        HandRecord hand = handOpt.get();
        if (!isHandParticipant(hand, userId)) {
            return forbidden();
        }
        return ResponseEntity.ok(hand);
    }

    @GetMapping("/sessions/{sessionId}/hands/{handNumber}/analyze")
    public ResponseEntity<?> analyzeHand(
            @PathVariable String sessionId,
            @PathVariable int handNumber,
            @RequestParam(value = "agentType", defaultValue = "monte_carlo") String agentType,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Optional<String> userOpt = authService.resolveUser(authHeader);
        if (!userOpt.isPresent()) {
            return unauthorized();
        }
        if (handAnalysisService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Collections.singletonMap("error", "Hand analysis service unavailable"));
        }
        if (!handAnalysisService.isAllowedCoachType(agentType)) {
            return ResponseEntity.badRequest()
                    .body(Collections.singletonMap("error", "Unsupported coach agentType: " + agentType));
        }
        String userId = userOpt.get();
        Optional<GameSessionRecord> sessionOpt = replayStore.getSession(sessionId);
        if (!sessionOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Replay session not found"));
        }
        if (!isParticipant(sessionOpt.get(), userId)) {
            return forbidden();
        }
        Optional<HandRecord> handOpt = replayStore.getHand(sessionId, handNumber);
        if (!handOpt.isPresent()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Collections.singletonMap("error", "Hand replay not found"));
        }
        HandRecord hand = handOpt.get();
        if (!isHandParticipant(hand, userId)) {
            return forbidden();
        }
        try {
            // Strictly lock analysis target to the authenticated caller's own seat
            HandAnalysisResult analysis = handAnalysisService.analyzeHand(
                    sessionId, hand, userId, agentType);
            return ResponseEntity.ok(analysis);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Collections.singletonMap("error", e.getMessage()));
        }
    }

    private boolean isParticipant(GameSessionRecord session, String userId) {
        if (session == null || userId == null) {
            return false;
        }
        if (session.getPlayers() != null) {
            for (com.texasholdem.server.replay.PlayerRecord pr : session.getPlayers()) {
                if (!pr.isAiAgent() && userId.equals(pr.getSeatId())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isHandParticipant(HandRecord hand, String userId) {
        if (hand == null || userId == null) {
            return false;
        }
        if (hand.getStartingChips() != null && !hand.getStartingChips().isEmpty()) {
            return hand.getStartingChips().containsKey(userId);
        }
        if (hand.getHoleCards() != null && !hand.getHoleCards().isEmpty()) {
            return hand.getHoleCards().containsKey(userId);
        }
        return false;
    }

    private ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Collections.singletonMap("error", "Valid session token required"));
    }

    private ResponseEntity<Map<String, String>> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Collections.singletonMap("error", "Access denied: you did not participate in this session"));
    }
}
