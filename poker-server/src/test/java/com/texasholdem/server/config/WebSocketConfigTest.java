package com.texasholdem.server.config;

import com.texasholdem.server.session.AuthService;
import com.texasholdem.server.session.UserInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.SubscribableChannel;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.config.SimpleBrokerRegistration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class WebSocketConfigTest {

    @Test
    void configuresBidirectionalHeartbeatAndDaemonScheduler() {
        UserInterceptor interceptor = new UserInterceptor(new AuthService());
        WebSocketConfig config = new WebSocketConfig(interceptor, 5000L);

        assertEquals(5000L, config.getHeartbeatMs());

        ThreadPoolTaskScheduler scheduler = config.stompHeartbeatTaskScheduler();
        assertEquals("stomp-heartbeat-", scheduler.getThreadNamePrefix());
        assertTrue(scheduler.isDaemon());

        MessageBrokerRegistry registry = new MessageBrokerRegistry(
                mock(SubscribableChannel.class),
                mock(MessageChannel.class));
        config.configureMessageBroker(registry);

        SimpleBrokerRegistration simpleBroker =
                (SimpleBrokerRegistration) ReflectionTestUtils.getField(registry, "simpleBrokerRegistration");
        assertNotNull(simpleBroker, "Simple broker must be configured");

        long[] heartbeat = (long[]) ReflectionTestUtils.getField(simpleBroker, "heartbeat");
        assertArrayEquals(new long[]{5000L, 5000L}, heartbeat);

        Object attachedScheduler = ReflectionTestUtils.getField(simpleBroker, "taskScheduler");
        assertInstanceOf(ThreadPoolTaskScheduler.class, attachedScheduler);
        ThreadPoolTaskScheduler attached = (ThreadPoolTaskScheduler) attachedScheduler;
        assertEquals("stomp-heartbeat-", attached.getThreadNamePrefix());
        assertTrue(attached.isDaemon());
    }

    @Test
    void fallsBackToDefaultHeartbeatWhenNonPositive() {
        UserInterceptor interceptor = new UserInterceptor(new AuthService());
        WebSocketConfig config = new WebSocketConfig(interceptor, 0L);
        assertEquals(WebSocketConfig.DEFAULT_HEARTBEAT_MS, config.getHeartbeatMs());
    }
}
