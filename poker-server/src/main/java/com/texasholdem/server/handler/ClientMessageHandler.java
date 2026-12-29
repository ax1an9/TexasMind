package com.texasholdem.server.handler;

import com.texasholdem.ai.HintResult;
import com.texasholdem.common.protocol.*;
import com.texasholdem.core.model.*;
import com.texasholdem.server.replay.HandAnalysisService;
import com.texasholdem.server.room.GameRoom;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.room.RoomStatus;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import com.texasholdem.server.stats.PlayerProfile;
import com.texasholdem.server.stats.PlayerStatsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

@Controller
public class ClientMessageHandler {
    private static final Logger log = LoggerFactory.getLogger(ClientMessageHandler.class);
    private static final int MAX_ROOM_PLAYERS = 9;
    private static final int MAX_ROOM_NAME_LEN = 64;

    private final RoomManager roomManager;
    private final BroadcastService broadcastService;
    private final PlayerStatsService statsService;

    public ClientMessageHandler(RoomManager roomManager, BroadcastService broadcastService,
                                PlayerStatsService statsService) {
        this.roomManager = roomManager;
        this.broadcastService = broadcastService;
        this.statsService = statsService;
    }

    @MessageExceptionHandler
    public void handleException(Exception ex, Principal principal) {
        log.warn("Unhandled STOMP error for {}: {}", principal != null ? principal.getName() : "anonymous", ex.getMessage());
        if (principal != null) {
            broadcastService.sendToUser(principal.getName(), "/queue/error",
                    new ErrorMessage("Invalid request: " + ex.getMessage(), "BAD_REQUEST"));
        }
    }

    @MessageMapping("/lobby/rooms")
    public void requestRoomList(Principal principal) {
        broadcastService.sendToUser(principal.getName(), "/queue/room-list",
                new RoomListMessage(roomManager.listRooms()));
    }

    @MessageMapping("/room/create")
    public void createRoom(CreateRoomRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Invalid room configuration", "INVALID_ROOM_CONFIG"));
            return;
        }
        String rawName = request.getRoomName() != null ? request.getRoomName().trim() : "";
        String roomName = rawName.isEmpty() ? (userId + "'s Table")
                : (rawName.length() > MAX_ROOM_NAME_LEN ? rawName.substring(0, MAX_ROOM_NAME_LEN) : rawName);
        int maxPlayers = request.getMaxPlayers();
        int smallBlind = request.getSmallBlind();
        int bigBlind = request.getBigBlind();
        int startingChips = request.getStartingChips();
        int ante = request.getAnte();
        RoomMode mode = RoomMode.fromString(request.getGameMode());
        if (maxPlayers < 2 || maxPlayers > MAX_ROOM_PLAYERS
                || smallBlind <= 0 || bigBlind < smallBlind
                || startingChips < bigBlind || startingChips > GameConfig.MAX_STARTING_CHIPS
                || ante < 0 || ante > startingChips) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Invalid room configuration", "INVALID_ROOM_CONFIG"));
            return;
        }

        leaveExistingRoomIfAny(userId, null);

        GameRoom room = roomManager.createRoom(roomName, maxPlayers, smallBlind, bigBlind, startingChips, mode, ante);

        room.join(new PlayerConnection(userId, userId, false));
        roomManager.registerUserRoom(userId, room.getRoomId());

        broadcastService.sendToLobby(new RoomListMessage(roomManager.listRooms()));
        RoomCreatedMessage createdMsg = new RoomCreatedMessage(room.getRoomId(), room.getName());
        room.fillRoomCreatedMessage(createdMsg);
        broadcastService.sendToUser(userId, "/queue/room-created", createdMsg);
    }

    @MessageMapping("/room/state")
    public void requestRoomState(JoinRoomRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null || !room.getPlayerIds().contains(userId)) return;
        room.sendRoomStateToUser(userId);
    }

    @MessageMapping("/room/resume")
    public void resumeRoom(Principal principal) {
        String userId = principal.getName();
        String roomId = roomManager.getUserRoomId(userId);
        if (roomId == null) {
            broadcastService.sendToUser(userId, "/queue/room-resume",
                    new RoomResumeMessage(false, null, null, "NOT_IN_ROOM"));
            return;
        }
        GameRoom room = roomManager.getRoom(roomId);
        if (room == null || room.getStatus() == RoomStatus.CLOSED) {
            roomManager.unregisterUserRoom(userId, roomId);
            broadcastService.sendToUser(userId, "/queue/room-resume",
                    new RoomResumeMessage(false, roomId, null, "GRACE_EXPIRED_OR_CLOSED"));
            return;
        }
        boolean resumed = room.reconnectPlayer(userId);
        if (!resumed) {
            roomManager.unregisterUserRoom(userId, roomId);
        }
    }

    @MessageMapping("/room/join")
    public void joinRoom(JoinRoomRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Room not found", "ROOM_NOT_FOUND"));
            return;
        }
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Room not found", "ROOM_NOT_FOUND"));
            return;
        }

        leaveExistingRoomIfAny(userId, room.getRoomId());

        boolean joined = room.join(new PlayerConnection(userId, userId, false));
        if (!joined) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Cannot join room", "JOIN_FAILED"));
            return;
        }
        roomManager.registerUserRoom(userId, room.getRoomId());

        broadcastService.sendToLobby(new RoomListMessage(roomManager.listRooms()));
        room.sendRoomStateToUser(userId);
    }

    private void leaveExistingRoomIfAny(String userId, String targetRoomId) {
        String existingRoomId = roomManager.getUserRoomId(userId);
        if (existingRoomId != null && !existingRoomId.equals(targetRoomId)) {
            GameRoom existing = roomManager.getRoom(existingRoomId);
            if (existing != null) {
                existing.removePlayer(userId);
            }
            roomManager.unregisterUserRoom(userId, existingRoomId);
        }
    }

    @MessageMapping("/room/leave")
    public void leaveRoom(LeaveRoomRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;

        room.removePlayer(userId);
        roomManager.unregisterUserRoom(userId, room.getRoomId());
        broadcastService.sendToLobby(new RoomListMessage(roomManager.listRooms()));
    }

    @MessageMapping("/room/ready")
    public void setReady(ReadyRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;
        room.setReady(userId, true);
    }

    @MessageMapping("/room/unready")
    public void setUnready(ReadyRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;
        room.setReady(userId, false);
    }

    @MessageMapping("/room/add-bot")
    public void addBot(AddBotRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;
        room.addBot(userId, request.getAgentType());
    }

    @MessageMapping("/room/remove-bot")
    public void removeBot(RemoveBotRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;
        room.removeBot(userId, request.getBotId());
    }

    @MessageMapping("/room/start")
    public void startGame(JoinRoomRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;
        room.startNewHand(userId);
    }

    @MessageMapping("/game/action")
    public void playerAction(PlayerActionRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;

        Action action = HandAnalysisService.parseAction(userId, request.getAction(), request.getAmount());
        if (action == null) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Invalid action: " + request.getAction(), "INVALID_ACTION"));
            return;
        }

        room.applyAction(userId, action);
    }

    @MessageMapping("/game/hint")
    public void requestHint(HintRequest request, Principal principal) {
        String userId = principal.getName();
        if (request == null || request.getRoomId() == null) return;
        GameRoom room = roomManager.getRoom(request.getRoomId());
        if (room == null) return;

        HintResult result = room.getHint(userId);
        if (result != null) {
            HintResultMessage msg = new HintResultMessage();
            msg.setGameId(request.getRoomId());
            msg.setSuggestedAction(result.getSuggestedAction());
            msg.setHandStrength(result.getHandStrength());
            msg.setPotOdds(result.getPotOdds());
            msg.setReasoning(result.getReasoning());
            msg.setHandRankName(result.getHandRankName());
            msg.setSimpleReasoning(result.getSimpleReasoning());
            msg.setToCall(result.getToCall());
            msg.setTotalPot(result.getTotalPot());
            msg.setStrengthFactors(result.getStrengthFactors().stream()
                    .map(f -> new HintResultMessage.StrengthFactorDto(
                            f.getLabel(), f.getValue(), f.getDescription()))
                    .collect(Collectors.toList()));
            broadcastService.sendToUser(userId, "/queue/hint-result", msg);
        }
    }

    @MessageMapping("/player/stats")
    public void requestPlayerStats(PlayerStatsRequest request, Principal principal) {
        String userId = principal.getName();
        String targetId = (request != null && request.getPlayerId() != null) ? request.getPlayerId() : userId;
        PlayerProfile profile;
        try {
            profile = statsService.getProfile(targetId);
        } catch (Exception e) {
            log.warn("Failed to load stats profile for {}: {}", targetId, e.getMessage());
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Stats service unavailable", "STATS_UNAVAILABLE"));
            return;
        }
        if (profile == null) {
            broadcastService.sendToUser(userId, "/queue/error",
                    new ErrorMessage("Player not found", "PLAYER_NOT_FOUND"));
            return;
        }

        PlayerStatsMessage msg = new PlayerStatsMessage();
        msg.setPlayerId(profile.getId());
        msg.setDisplayName(profile.getDisplayName());
        msg.setAllTimeHands(profile.getAllTime().getHandsPlayed());
        msg.setRecentHands(profile.getRecent().getHandsPlayed());
        msg.setSessionHands(profile.getCurrentSession().getHandsPlayed());

        PlayerProfile.StatsWindow selectedWindow = selectWindow(profile, request != null ? request.getWindow() : null);

        Map<String, Double> publicStats = new HashMap<>();
        publicStats.put("vpip", selectedWindow.getVpip().getValue());
        publicStats.put("pfr", selectedWindow.getPfr().getValue());
        publicStats.put("handsPlayed", (double) selectedWindow.getHandsPlayed());
        msg.setPublicStats(publicStats);

        if (userId.equals(targetId)) {
            Map<String, Double> privateStats = new HashMap<>();
            privateStats.put("threeBet", selectedWindow.getThreeBet().getValue());
            privateStats.put("af", selectedWindow.getAf().getValue());
            privateStats.put("wtsd", selectedWindow.getWtsd().getValue());
            privateStats.put("wsd", selectedWindow.getWsd().getValue());
            privateStats.put("foldToCbet", selectedWindow.getFoldToCbet().getValue());
            msg.setPrivateStats(privateStats);
        }

        broadcastService.sendToUser(userId, "/queue/player-stats", msg);
    }

    @MessageMapping("/player/style")
    public void requestPlayerStyle(PlayerStatsRequest request, Principal principal) {
        String userId = principal.getName();
        String targetId = (request != null && request.getPlayerId() != null) ? request.getPlayerId() : userId;
        PlayerProfile profile;
        try {
            profile = statsService.getProfile(targetId);
        } catch (Exception e) {
            log.warn("Failed to load player style for {}: {}", targetId, e.getMessage());
            return;
        }
        if (profile == null) return;

        double vpip = profile.getAllTime().getVpip().getValue();
        double pfr = profile.getAllTime().getPfr().getValue();

        PlayerStyleMessage msg = new PlayerStyleMessage();
        msg.setPlayerId(targetId);

        String tightness = vpip < 0.14 ? "tight" : vpip < 0.23 ? "medium" : "loose";
        double pfrVpipRatio = vpip > 0 ? pfr / vpip : 0;
        String aggressiveness = pfrVpipRatio > 0.75 ? "aggressive" : "passive";

        msg.setTightness(tightness);
        msg.setAggressiveness(aggressiveness);
        msg.setPrimaryStyle(classifyStyle(tightness, aggressiveness));
        msg.setConfidence(Math.min(1.0, profile.getAllTime().getHandsPlayed() / 100.0));

        broadcastService.sendToUser(userId, "/queue/player-style", msg);
    }

    private PlayerProfile.StatsWindow selectWindow(PlayerProfile profile, String window) {
        if ("recent".equalsIgnoreCase(window)) {
            return profile.getRecent();
        }
        if ("currentSession".equalsIgnoreCase(window) || "session".equalsIgnoreCase(window)) {
            return profile.getCurrentSession();
        }
        return profile.getAllTime();
    }

    private String classifyStyle(String tightness, String aggressiveness) {
        if (("tight".equals(tightness) || "medium".equals(tightness)) && "aggressive".equals(aggressiveness)) return "TAG";
        if ("tight".equals(tightness) && "passive".equals(aggressiveness)) return "Rock";
        if ("loose".equals(tightness) && "aggressive".equals(aggressiveness)) return "LAG";
        if (("loose".equals(tightness) || "medium".equals(tightness)) && "passive".equals(aggressiveness)) return "Calling Station";
        return "Unknown";
    }
}
