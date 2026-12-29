package com.texasholdem.server;

import com.texasholdem.server.config.WebSocketConfig;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.session.UserInterceptor;
import com.texasholdem.server.stats.PlayerProfileRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "agent.mccfr.iterations=500",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.mongo.MongoRepositoriesAutoConfiguration"
        }
)
class PokerServerApplicationContextTest {

    @MockitoBean
    private PlayerProfileRepository playerProfileRepository;

    @Autowired
    private WebSocketConfig webSocketConfig;

    @Autowired
    private UserInterceptor userInterceptor;

    @Autowired
    private RoomManager roomManager;

    @Test
    void contextLoadsWithoutCircularDependencies() {
        assertNotNull(webSocketConfig);
        assertNotNull(userInterceptor);
        assertNotNull(roomManager);
    }
}
