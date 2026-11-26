package com.DocSystem.agent.controller;

import com.DocSystem.agent.monitoring.AgentMetrics;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Real admin endpoint, process-local meter lifecycle, and bounded snapshot labels. */
public class TestAgentMetricsController {
    private static int passed;

    public static void main(String[] args) throws Exception {
        try (TestRegistry registry = new TestRegistry()) {
            registry.config().commonTags("user", "PRIVATE_USER", "endpoint", "PRIVATE_ENDPOINT", "apiKey", "PRIVATE_KEY");
            CountingMetrics metrics = new CountingMetrics(registry);
            registry.counter("unrelated.PRIVATE_METER", "token", "PRIVATE_TOKEN").increment();
            testRunGauge(metrics, registry);
            metrics.recordExecution("PRIVATE_INTENT", 15, true);
            metrics.recordExecution("tool_loop", 25, false);
            metrics.incrementCounter("agent.tool.call", "tool", "PRIVATE_TOOL", "user", "PRIVATE_OTHER_USER", "write", "true", "success", "false");
            metrics.incrementCounter("agent.tool.loop", "turns", "123456789", "success", "true", "streaming", "true");
            metrics.incrementCounter("agent.tool.truncated", "reason", "PRIVATE_REASON", "path", "PRIVATE_PATH");
            metrics.recordLlmRequest(TimeUnit.MILLISECONDS.toNanos(20), "success");
            metrics.recordLlmRequest(TimeUnit.MILLISECONDS.toNanos(10), "http_error");
            metrics.recordLlmRequest(1, "PRIVATE_OUTCOME");
            int meterCount = registry.getMeters().size();
            for (int i = 0; i < 40; i++) {
                metrics.recordExecution("user-input-" + i, 1, true);
                metrics.incrementCounter("agent.tool.call", "tool", "user-skill-" + i, "userId", "user-" + i, "write", "true", "success", "false");
                metrics.recordLlmRequest(1, "invalid-" + i);
            }
            check("untrusted labels do not create more metric series", registry.getMeters().size() == meterCount);

            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentMetricsController(metrics)).build();
            MockHttpSession wrongType = new MockHttpSession();
            wrongType.setAttribute("login_user", "admin");
            for (MockHttpSession invalid : new MockHttpSession[]{null, new MockHttpSession(), wrongType,
                    session(null, 2), session("  ", 2)}) {
                JSONObject denied = request(mvc, invalid, 401);
                check("anonymous response contains only an error", denied.keySet().equals(new HashSet<>(Arrays.asList("error"))));
            }
            for (Integer type : Arrays.asList(null, 0, -1)) {
                MockHttpSession ordinary = session("ordinary", type);
                ((User) ordinary.getAttribute("login_user")).setRole(2);
                request(mvc, ordinary, 403);
            }
            check("denied requests never inspect metrics", metrics.snapshots == 0);

            for (int type : new int[]{1, 2}) {
                JSONObject response = request(mvc, session("admin", type), 200);
                check("endpoint states process-local scope and seconds", "current_process_since_start".equals(response.getString("scope"))
                        && "seconds".equals(response.getString("timeUnit")));
                check("endpoint states exact request timing and outcome boundaries", response.getString("llmRequestTiming").contains("response headers")
                        && response.getString("llmRequestTiming").contains("excludes body")
                        && response.getString("llmRequestOutcome").contains("later body"));
                check("snapshot never exposes private registry values or labels", !response.toJSONString().contains("PRIVATE")
                        && !response.toJSONString().contains("user-input-") && !response.toJSONString().contains("user-skill-"));
                JSONArray meters = response.getJSONArray("meters");
                check("snapshot includes only supported meters", meters.size() == meterCount - 1);
                boolean runs = false, timer = false, counter = false;
                for (int i = 0; i < meters.size(); i++) {
                    JSONObject meter = meters.getJSONObject(i);
                    check("meter schema has name tags type measurements", meter.keySet().equals(new HashSet<>(Arrays.asList("name", "tags", "type", "measurements"))));
                    JSONObject tags = meter.getJSONObject("tags");
                    check("no identifying or unbounded tag names are exposed", !tags.containsKey("user") && !tags.containsKey("endpoint")
                            && !tags.containsKey("apiKey") && !tags.containsKey("model") && !tags.containsKey("tool") && !tags.containsKey("turns"));
                    JSONArray measurements = meter.getJSONArray("measurements");
                    check("measurements contain numeric statistics", !measurements.isEmpty());
                    for (int j = 0; j < measurements.size(); j++) {
                        JSONObject value = measurements.getJSONObject(j);
                        check("measurement schema is explicit", value.keySet().equals(new HashSet<>(Arrays.asList("statistic", "value")))
                                && value.get("value") instanceof Number);
                    }
                    runs |= "agent.active.runs".equals(meter.getString("name")) && "GAUGE".equals(meter.getString("type"));
                    timer |= "llm.request".equals(meter.getString("name")) && "TIMER".equals(meter.getString("type"));
                    counter |= "agent.tool.call".equals(meter.getString("name")) && "COUNTER".equals(meter.getString("type"));
                }
                check("run gauge request timer and tool counter are visible", runs && timer && counter);
                check("obsolete session gauge and model call timer are absent", !response.toJSONString().contains("agent.active.sessions")
                        && !response.toJSONString().contains("llm.call"));
            }
            check("both administrator roles may inspect metrics", metrics.snapshots == 2);
        }
        System.out.println("TestAgentMetricsController: " + passed + " passed, 0 failed");
    }

    private static void testRunGauge(AgentMetrics metrics, SimpleMeterRegistry registry) throws Exception {
        metrics.runStarted("PRIVATE_RUN_A");
        metrics.runStarted("PRIVATE_RUN_A");
        metrics.runStarted("PRIVATE_RUN_B");
        metrics.runFinished("unknown");
        check("duplicate start and unknown finish preserve exact active count", registry.get("agent.active.runs").gauge().value() == 2);
        metrics.runFinished("PRIVATE_RUN_A");
        metrics.runFinished("PRIVATE_RUN_A");
        metrics.sessionClosed();
        check("duplicate finish and legacy session close cannot consume another run", registry.get("agent.active.runs").gauge().value() == 1);
        metrics.runFinished("PRIVATE_RUN_B");
        metrics.runFinished("PRIVATE_RUN_B");
        check("gauge cannot become negative", registry.get("agent.active.runs").gauge().value() == 0);
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 40; i++) {
                final String id = "concurrent-" + i;
                futures.add(workers.submit(() -> {
                    metrics.runStarted(id); metrics.runStarted(id);
                    metrics.runFinished(id); metrics.runFinished(id);
                }));
            }
            for (Future<?> future : futures) future.get(2, TimeUnit.SECONDS);
            check("concurrent lifecycle returns gauge to zero", registry.get("agent.active.runs").gauge().value() == 0);
        } finally { workers.shutdownNow(); }
    }

    private static MockHttpSession session(String name, Integer type) {
        User user = new User(); user.setName(name); user.setType(type);
        MockHttpSession session = new MockHttpSession(); session.setAttribute("login_user", user); return session;
    }

    private static JSONObject request(MockMvc mvc, MockHttpSession session, int status) throws Exception {
        MockHttpServletRequestBuilder request = get("/agent/metrics").param("role", "admin").param("type", "2")
                .header("X-API-Key", "PRIVATE_KEY").header("X-User-Id", "admin");
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andReturn();
        check("metrics HTTP status " + status, result.getResponse().getStatus() == status);
        check("metrics response is not cacheable", "no-store".equals(result.getResponse().getHeader("Cache-Control")));
        if (session == null) check("anonymous metrics request does not create a session", result.getRequest().getSession(false) == null);
        return JSON.parseObject(result.getResponse().getContentAsString());
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static final class CountingMetrics extends AgentMetrics {
        int snapshots;
        CountingMetrics(SimpleMeterRegistry registry) { super(registry); }
        @Override public java.util.List<Map<String, Object>> snapshot() { snapshots++; return super.snapshot(); }
    }
    /** Micrometer 1.5 exposes close() without implementing AutoCloseable. */
    private static final class TestRegistry extends SimpleMeterRegistry implements AutoCloseable { }

}
