package com.texasholdem.server.session;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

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
}
