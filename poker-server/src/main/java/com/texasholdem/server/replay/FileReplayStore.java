package com.texasholdem.server.replay;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Component
public class FileReplayStore implements ReplayStore {
    private static final Logger log = LoggerFactory.getLogger(FileReplayStore.class);
    private static final Pattern VALID_SESSION_ID = Pattern.compile("^[a-zA-Z0-9_-]{1,80}$");
    private static final Pattern HAND_FILE_PATTERN = Pattern.compile("^hand-(\\d+)\\.json$");

    private final ObjectMapper mapper;
    private final Path basePath;

    public FileReplayStore() {
        this("data/replays");
    }

    public FileReplayStore(String baseDir) {
        this.mapper = new ObjectMapper();
        this.mapper.enable(SerializationFeature.INDENT_OUTPUT);
        this.mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.basePath = Paths.get(baseDir).toAbsolutePath().normalize();
    }

    private Path resolveSessionDir(String sessionId) {
        if (sessionId == null || !VALID_SESSION_ID.matcher(sessionId).matches()) {
            throw new IllegalArgumentException("Invalid sessionId: " + sessionId);
        }
        Path resolved = basePath.resolve(sessionId).normalize();
        if (!resolved.startsWith(basePath)) {
            throw new IllegalArgumentException("Path traversal rejected: " + sessionId);
        }
        return resolved;
    }

    private void writeAtomically(Path target, Object payload) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString() + ".", ".tmp");
        try {
            mapper.writeValue(tmp.toFile(), payload);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public void saveHand(String sessionId, HandRecord hand) {
        try {
            Path dir = resolveSessionDir(sessionId);
            Path file = dir.resolve(String.format("hand-%03d.json", hand.getHandNumber()));
            writeAtomically(file, hand);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Failed to save hand replay {}/{}: {}", sessionId, hand.getHandNumber(), e.getMessage());
        }
    }

    @Override
    public void saveSession(GameSessionRecord session) {
        try {
            Path dir = resolveSessionDir(session.getSessionId());
            // Persist lightweight metadata without duplicating full hand payloads in session.json
            GameSessionRecord metadata = new GameSessionRecord();
            metadata.setSessionId(session.getSessionId());
            metadata.setRoomId(session.getRoomId());
            metadata.setStartTime(session.getStartTime());
            metadata.setEndTime(session.getEndTime());
            metadata.setPlayers(session.getPlayers());
            metadata.setFinalChips(session.getFinalChips());
            metadata.setHands(Collections.emptyList());
            writeAtomically(dir.resolve("session.json"), metadata);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Failed to save session replay {}: {}", session.getSessionId(), e.getMessage());
        }
    }

    @Override
    public List<GameSessionRecord> listSessions() {
        if (!Files.isDirectory(basePath)) {
            return Collections.emptyList();
        }
        List<GameSessionRecord> result = new ArrayList<>();
        try (Stream<Path> entries = Files.list(basePath)) {
            entries.filter(Files::isDirectory).forEach(dir -> {
                String sessionId = dir.getFileName().toString();
                if (!VALID_SESSION_ID.matcher(sessionId).matches()) return;
                getSession(sessionId).ifPresent(result::add);
            });
        } catch (IOException e) {
            log.warn("Failed to list replay sessions: {}", e.getMessage());
        }
        result.sort((a, b) -> {
            String t1 = a.getStartTime() != null ? a.getStartTime() : "";
            String t2 = b.getStartTime() != null ? b.getStartTime() : "";
            return t2.compareTo(t1);
        });
        return result;
    }

    @Override
    public Optional<GameSessionRecord> getSession(String sessionId) {
        try {
            Path dir = resolveSessionDir(sessionId);
            if (!Files.isDirectory(dir)) {
                return Optional.empty();
            }
            Path sessionFile = dir.resolve("session.json");
            if (Files.isRegularFile(sessionFile)) {
                GameSessionRecord record = mapper.readValue(sessionFile.toFile(), GameSessionRecord.class);
                if (record.getSessionId() == null) {
                    record.setSessionId(sessionId);
                }
                return Optional.of(record);
            }
            // Fallback for legacy directories that only contain hand-*.json files
            List<Integer> handNums = listHandNumbers(sessionId);
            if (handNums.isEmpty()) {
                return Optional.empty();
            }
            GameSessionRecord synthetic = new GameSessionRecord();
            synthetic.setSessionId(sessionId);
            synthetic.setRoomId(sessionId.contains("_") ? sessionId.substring(0, sessionId.lastIndexOf('_')) : sessionId);
            getHand(sessionId, handNums.get(0)).ifPresent(first -> {
                synthetic.setStartTime(first.getStartTime());
                List<PlayerRecord> players = new ArrayList<>();
                if (first.getHoleCards() != null) {
                    for (String seatId : first.getHoleCards().keySet()) {
                        PlayerRecord pr = new PlayerRecord();
                        pr.setSeatId(seatId);
                        pr.setPlayerName(seatId);
                        players.add(pr);
                    }
                }
                synthetic.setPlayers(players);
            });
            return Optional.of(synthetic);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Failed to read session {}: {}", sessionId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<HandRecord> getHand(String sessionId, int handNumber) {
        if (handNumber <= 0) {
            return Optional.empty();
        }
        try {
            Path dir = resolveSessionDir(sessionId);
            Path file = dir.resolve(String.format("hand-%03d.json", handNumber));
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            return Optional.of(mapper.readValue(file.toFile(), HandRecord.class));
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Failed to read hand {}/{}: {}", sessionId, handNumber, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public List<Integer> listHandNumbers(String sessionId) {
        try {
            Path dir = resolveSessionDir(sessionId);
            if (!Files.isDirectory(dir)) {
                return Collections.emptyList();
            }
            List<Integer> nums = new ArrayList<>();
            try (Stream<Path> files = Files.list(dir)) {
                files.filter(Files::isRegularFile).forEach(p -> {
                    Matcher m = HAND_FILE_PATTERN.matcher(p.getFileName().toString());
                    if (m.matches()) {
                        nums.add(Integer.parseInt(m.group(1)));
                    }
                });
            }
            Collections.sort(nums);
            return nums;
        } catch (IOException | IllegalArgumentException e) {
            return Collections.emptyList();
        }
    }
}
