package com.texasholdem.server.config;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.ai.algo.IsMctsAgent;
import com.texasholdem.ai.algo.MccfrAgent;
import com.texasholdem.ai.algo.MccfrBlueprint;
import com.texasholdem.ai.algo.MccfrTrainer;
import com.texasholdem.ai.algo.MonteCarloAgent;
import com.texasholdem.ai.grpc.GrpcAgentBridge;
import com.texasholdem.ai.grpc.GrpcAgentConfig;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import jakarta.annotation.PreDestroy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class AppConfig {
    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    @Value("${agent.type:simple}")
    private String agentType;

    @Value("${agent.grpc.host:localhost}")
    private String grpcHost;

    @Value("${agent.grpc.port:9090}")
    private int grpcPort;

    @Value("${agent.grpc.timeout-ms:30000}")
    private int grpcTimeoutMs;

    @Value("${agent.mccfr.iterations:3000}")
    private int mccfrIterations;

    @Value("${poker.virtual-threads.enabled:false}")
    private boolean virtualThreadsEnabled;

    @Value("${poker.virtual-threads.ai-max-concurrency:64}")
    private int virtualThreadAiMaxConcurrency = 64;

    @Value("${poker.virtual-threads.io-max-concurrency:64}")
    private int virtualThreadIoMaxConcurrency = 64;

    @Value("${poker.room.disconnect-grace-ms:120000}")
    private long disconnectGraceMs = RoomTimeoutConfig.DEFAULT_DISCONNECT_GRACE_MS;

    @Value("${poker.room.human-turn-timeout-ms:30000}")
    private long humanTurnTimeoutMs = RoomTimeoutConfig.DEFAULT_HUMAN_TURN_TIMEOUT_MS;

    @Value("${poker.room.disconnected-turn-timeout-ms:10000}")
    private long disconnectedTurnTimeoutMs = RoomTimeoutConfig.DEFAULT_DISCONNECTED_TURN_TIMEOUT_MS;

    private ManagedChannel grpcChannel;
    private ExecutorService aiExecutor;
    private ExecutorService ioExecutor;
    private ScheduledExecutorService turnScheduler;

    @Bean
    public RoomTimeoutConfig roomTimeoutConfig() {
        return new RoomTimeoutConfig(disconnectGraceMs, humanTurnTimeoutMs, disconnectedTurnTimeoutMs);
    }

    @Bean
    public BuiltinAgent simpleAgent() {
        log.info("Creating SimpleHoldemAgent");
        return new SimpleHoldemAgent();
    }

    @Bean(name = "grpcAgent")
    public BuiltinAgent grpcAgent() {
        if (!"grpc".equals(agentType)) {
            return null;
        }
        log.info("Creating GrpcAgentBridge -> {}:{}", grpcHost, grpcPort);
        GrpcAgentConfig config = new GrpcAgentConfig();
        config.setHost(grpcHost);
        config.setPort(grpcPort);
        config.setTimeoutMs(grpcTimeoutMs);
        config.setFallbackAgent(new SimpleHoldemAgent());

        grpcChannel = ManagedChannelBuilder.forAddress(grpcHost, grpcPort)
                .usePlaintext()
                .build();
        return new GrpcAgentBridge(config, grpcChannel);
    }

    @Bean
    public AgentRegistry agentRegistry(
            @Qualifier("simpleAgent") BuiltinAgent simpleAgent,
            @Autowired(required = false) @Qualifier("grpcAgent") BuiltinAgent grpcAgent) {
        Map<String, BuiltinAgent> map = new LinkedHashMap<>();
        map.put(SimpleHoldemAgent.AGENT_TYPE, simpleAgent);
        map.put(MonteCarloAgent.AGENT_TYPE, new MonteCarloAgent());
        map.put(IsMctsAgent.AGENT_TYPE, new IsMctsAgent());

        long t0 = System.currentTimeMillis();
        MccfrBlueprint blueprint = new MccfrTrainer().train(mccfrIterations, 42L);
        log.info("Pre-warmed MCCFR blueprint ({} iterations, {} infosets) in {}ms",
                mccfrIterations, blueprint.size(), System.currentTimeMillis() - t0);
        map.put(MccfrAgent.AGENT_TYPE, new MccfrAgent(blueprint));

        if (grpcAgent != null) {
            map.put("react", grpcAgent);
        }
        log.info("Registered AI agents: {}", map.keySet());
        return new AgentRegistry(map, SimpleHoldemAgent.AGENT_TYPE);
    }

    @Bean(name = "aiExecutor")
    public ExecutorService aiExecutor() {
        if (virtualThreadsEnabled) {
            if (virtualThreadAiMaxConcurrency > 0) {
                log.info("Creating bounded virtual-thread aiExecutor (maxConcurrency={})",
                        virtualThreadAiMaxConcurrency);
                this.aiExecutor = new BoundedVirtualThreadExecutor("poker-ai-vt-", virtualThreadAiMaxConcurrency);
            } else {
                log.info("Creating unbounded virtual-thread aiExecutor");
                this.aiExecutor = Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("poker-ai-vt-", 1).factory());
            }
            return this.aiExecutor;
        }
        AtomicInteger counter = new AtomicInteger(1);
        this.aiExecutor = new ThreadPoolExecutor(
                4, 16, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(256),
                r -> {
                    Thread t = new Thread(r, "poker-ai-" + counter.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        return this.aiExecutor;
    }

    @Bean(name = "ioExecutor")
    public ExecutorService ioExecutor() {
        if (virtualThreadsEnabled) {
            if (virtualThreadIoMaxConcurrency > 0) {
                log.info("Creating bounded virtual-thread ioExecutor (maxConcurrency={})",
                        virtualThreadIoMaxConcurrency);
                this.ioExecutor = new BoundedVirtualThreadExecutor("poker-io-vt-", virtualThreadIoMaxConcurrency);
            } else {
                log.info("Creating unbounded virtual-thread ioExecutor");
                this.ioExecutor = Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("poker-io-vt-", 1).factory());
            }
            return this.ioExecutor;
        }
        AtomicInteger counter = new AtomicInteger(1);
        this.ioExecutor = new ThreadPoolExecutor(
                2, 8, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(512),
                r -> {
                    Thread t = new Thread(r, "poker-io-" + counter.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
        return this.ioExecutor;
    }

    @Bean(name = "turnScheduler")
    public ScheduledExecutorService turnScheduler() {
        AtomicInteger counter = new AtomicInteger(1);
        this.turnScheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "poker-timer-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        return this.turnScheduler;
    }

    @PreDestroy
    public void cleanup() {
        if (grpcChannel != null && !grpcChannel.isShutdown()) {
            grpcChannel.shutdown();
            try {
                if (!grpcChannel.awaitTermination(5, TimeUnit.SECONDS)) {
                    grpcChannel.shutdownNow();
                }
            } catch (InterruptedException e) {
                grpcChannel.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        shutdownExecutor(aiExecutor);
        shutdownExecutor(ioExecutor);
        shutdownExecutor(turnScheduler);
    }

    private void shutdownExecutor(ExecutorService executor) {
        if (executor == null) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
