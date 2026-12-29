package com.texasholdem.server.session;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Lightweight session-token authentication service (no Spring Security overhead).
 * Prevents nickname spoofing on both STOMP WebSocket and REST endpoints, and tracks
 * the active STOMP session ID per user to prevent disconnect/reconnect race conditions.
 */
@Service
public class AuthService {
    private static final Pattern VALID_NICKNAME = Pattern.compile("^[\\p{L}\\p{N}_\\- ]{1,24}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String LEGACY_SESSION_ID = "__legacy__";

    private final Map<String, String> tokenToUser = new ConcurrentHashMap<>();
    private final Map<String, String> userToToken = new ConcurrentHashMap<>();
    private final Map<String, String> activeSessionByUser = new ConcurrentHashMap<>();

    public AuthSession login(String rawNickname, String existingToken) {
        if (rawNickname == null || rawNickname.trim().isEmpty()) {
            throw new IllegalArgumentException("Nickname is required");
        }
        String nickname = rawNickname.trim();
        if (!VALID_NICKNAME.matcher(nickname).matches()) {
            throw new IllegalArgumentException("Nickname must be 1-24 letters, digits, spaces, '_' or '-'");
        }

        // Reuse existing valid session for the same user (e.g., page refresh)
        String normalizedExisting = normalizeToken(existingToken);
        if (normalizedExisting != null) {
            String owner = tokenToUser.get(normalizedExisting);
            if (nickname.equals(owner)) {
                return new AuthSession(nickname, normalizedExisting);
            }
        }

        synchronized (this) {
            if (activeSessionByUser.containsKey(nickname)) {
                throw new IllegalStateException("Nickname is currently online in another session");
            }
            // Invalidate any stale offline token for this nickname
            String previousToken = userToToken.remove(nickname);
            if (previousToken != null) {
                tokenToUser.remove(previousToken);
            }
            String token = generateToken();
            tokenToUser.put(token, nickname);
            userToToken.put(nickname, token);
            return new AuthSession(nickname, token);
        }
    }

    public Optional<String> resolveUser(String token) {
        String normalized = normalizeToken(token);
        return normalized == null ? Optional.empty() : Optional.ofNullable(tokenToUser.get(normalized));
    }

    public static String normalizeToken(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            trimmed = trimmed.substring(7).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Atomically replaces the active STOMP session for {@code userId} with {@code newSessionId}.
     *
     * @return the previous distinct STOMP session ID if one was active (excluding legacy markers),
     *         or {@code null} if none existed or it matched {@code newSessionId}.
     */
    public String replaceOnlineSession(String userId, String newSessionId) {
        if (userId == null) {
            return null;
        }
        String effectiveId = (newSessionId != null && !newSessionId.isBlank())
                ? newSessionId
                : LEGACY_SESSION_ID;
        String previous = activeSessionByUser.put(userId, effectiveId);
        if (previous == null || previous.equals(effectiveId) || LEGACY_SESSION_ID.equals(previous)) {
            return null;
        }
        return previous;
    }

    /**
     * Atomically marks {@code userId} offline only if {@code sessionId} matches the current active session.
     * Prevents late disconnect events from an old connection from evicting a newer reconnected session.
     */
    public boolean markOfflineIfCurrent(String userId, String sessionId) {
        if (userId == null) {
            return false;
        }
        if (sessionId == null || sessionId.isBlank()) {
            return activeSessionByUser.remove(userId) != null;
        }
        return activeSessionByUser.remove(userId, sessionId);
    }

    public boolean isOnline(String userId) {
        return userId != null && activeSessionByUser.containsKey(userId);
    }

    public String getActiveSessionId(String userId) {
        return userId != null ? activeSessionByUser.get(userId) : null;
    }

    public void markOnline(String userId) {
        if (userId != null) {
            activeSessionByUser.put(userId, LEGACY_SESSION_ID);
        }
    }

    public void markOffline(String userId) {
        if (userId != null) {
            activeSessionByUser.remove(userId);
        }
    }

    public int getOnlineUserCount() {
        return activeSessionByUser.size();
    }

    public void logout(String token) {
        String normalized = normalizeToken(token);
        if (normalized == null) return;
        synchronized (this) {
            String userId = tokenToUser.remove(normalized);
            if (userId != null) {
                userToToken.remove(userId, normalized);
                activeSessionByUser.remove(userId);
            }
        }
    }

    private String generateToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static final class AuthSession {
        private final String userId;
        private final String token;

        public AuthSession(String userId, String token) {
            this.userId = userId;
            this.token = token;
        }

        public String getUserId() { return userId; }
        public String getToken() { return token; }
    }
}
