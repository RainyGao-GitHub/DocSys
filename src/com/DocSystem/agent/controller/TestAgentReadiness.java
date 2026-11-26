package com.DocSystem.agent.controller;

import com.DocSystem.agent.config.AgentConfigService;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.llm.UserLlmModelService;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.entity.User;
import java.lang.reflect.Field;
import java.util.Map;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;

/** Checks that dependency/configuration failures are visible and do not disclose internals. */
public class TestAgentReadiness {
    public static void main(String[] args) throws Exception {
        AgentController controller = new AgentController();
        MockHttpServletRequest request = new MockHttpServletRequest(new MockServletContext());
        MockHttpServletResponse response = new MockHttpServletResponse();
        inject(controller, "sessionService", new SessionService() {
            @Override public long countActiveSessions() { throw new IllegalStateException("private-database-url"); }
        });
        AgentResponse result = controller.health(request, response);
        Map<?, ?> health = (Map<?, ?>) result.getData();
        if (response.getStatus() != 503 || !"DOWN".equals(health.get("status"))
                || health.toString().contains("private-database-url")) throw new AssertionError("Database readiness is misleading");
        inject(controller, "sessionService", new SessionService() {
            @Override public long countActiveSessions() { return 2; }
        });
        inject(controller, "userLlmModelService", new UserLlmModelService() {
            @Override public ResolvedLlmConfig resolve(String selector, String user) {
                return new ResolvedLlmConfig("http://private-model/v1", "example", "secret-model-key", "model");
            }
        });
        result = controller.health(request, new MockHttpServletResponse());
        health = (Map<?, ?>) result.getData();
        if (!"DEGRADED".equals(health.get("status")) || Boolean.TRUE.equals(health.get("ready"))) {
            throw new AssertionError("Missing Office/browser dependencies are not ready");
        }
        if (health.toString().contains("private-model") || health.toString().contains("secret-model-key")) {
            throw new AssertionError("Readiness exposes model configuration");
        }
        User admin = new User(); admin.setName("admin"); admin.setType(1);
        MockHttpSession session = new MockHttpSession(); session.setAttribute("login_user", admin); request.setSession(session);
        inject(controller, "agentConfigService", new AgentConfigService() {
            @Override public boolean setGlobal(String key, String value) { return false; }
        });
        AgentController.SystemPromptConfigRequest body = new AgentController.SystemPromptConfigRequest();
        body.setOverride("example");
        if (controller.saveSystemPromptConfig(body, request).isSuccess()) throw new AssertionError("Configuration failure reported success");
        System.out.println("TestAgentReadiness: dependency status, redaction and config failure passed");
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field declared = target.getClass().getDeclaredField(field); declared.setAccessible(true); declared.set(target, value);
    }
}
