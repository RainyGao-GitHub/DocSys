package com.DocSystem.agent;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.orchestrator.MainAgent;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Agent beans for the merged DocSys WAR.
 * Root and MVC XML contexts own scanning, the shared DataSource, MyBatis and MVC.
 * Async and scheduled Agent services run in the root context.
 */
@Configuration
@EnableAsync
@EnableScheduling
public class DocSysAgentApplication {

    private static final Logger log = LoggerFactory.getLogger(DocSysAgentApplication.class);

    /** Reference to the streaming executor so it can be shut down gracefully */
    private ExecutorService streamingExecutor;

    @org.springframework.beans.factory.annotation.Value("${docsys.url:http://localhost:8100/DocSystem}")
    private String docsysUrl;

    @PostConstruct
    public void init() {
        log.info("DocSysAgent initialized via native Spring configuration");
    }

    @PreDestroy
    public void onShutdown() {
        log.info("DocSysAgent shutting down gracefully...");
        if (streamingExecutor != null) {
            streamingExecutor.shutdown();
            try {
                if (!streamingExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                    log.warn("streamingExecutor did not terminate in 30s, forcing shutdown");
                    streamingExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                log.warn("Shutdown interrupted, forcing now");
                streamingExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        log.info("DocSysAgent shutdown complete");
    }

    /**
     * Allow AgentController to inject the streaming executor for shutdown.
     */
    public void setStreamingExecutor(ExecutorService executor) {
        this.streamingExecutor = executor;
    }

    @Bean
    public DocSysClient docSysClient() {
        log.info("Creating DocSysClient with URL: {}", docsysUrl);
        return new DocSysClient(docsysUrl);
    }

    @Bean
    public MainAgent mainAgent(DocSysClient docSysClient, LLMService llmService,
            com.DocSystem.agent.learning.service.CollaborativeFilteringService learningService,
            com.DocSystem.agent.learning.service.BehaviorTrackingService behaviorTrackingService,
            com.DocSystem.agent.evolution.EvolutionTrigger evolutionTrigger) {
        MainAgent agent = new MainAgent(docSysClient);
        agent.setLlmService(llmService);
        agent.setLearningService(learningService);
        agent.setBehaviorTrackingService(behaviorTrackingService);
        agent.setEvolutionTrigger(evolutionTrigger);
        log.info("MainAgent configured with LLMService, Learning Services, and EvolutionTrigger");
        return agent;
    }

    @Bean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    /**
     * Micrometer MeterRegistry for AgentMetrics and any other monitoring
     * components. Uses SimpleMeterRegistry (in-memory) so the WAR runs
     * without a Prometheus pushgateway endpoint. Production deployments
     * may override this bean to expose metrics to Prometheus.
     */
    @Bean
    public MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    /**
     * Global exception handler for better error reporting
     */
    @RestController
    public static class GlobalExceptionHandler {

        private static final Logger errorLog = LoggerFactory.getLogger(GlobalExceptionHandler.class);

        @ExceptionHandler(Exception.class)
        public Map<String, Object> handleException(Exception e) {
            errorLog.error("Global exception handler caught: ", e);
            Map<String, Object> response = new HashMap<>();
            response.put("error", e.getMessage());
            response.put("type", e.getClass().getName());
            response.put("cause", e.getCause() != null ? e.getCause().getMessage() : null);
            return response;
        }
    }
}
