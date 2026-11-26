package com.DocSystem.agent.controller;

import com.DocSystem.agent.evolution.ExperienceMemory;
import com.DocSystem.agent.evolution.SelfDiagnostics;
import com.DocSystem.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Exercises the production controller with two users and fake in-memory diagnostic services. */
public class TestEvolutionControllerUserBoundary {
    private static final String BASE = "/agent/api/evolution";
    private static final String[] ADMIN_READS = {"/patterns", "/patterns/search",
            "/patterns/missing", "/performance", "/health", "/failures"};
    private static final ObjectMapper JSON = new ObjectMapper();
    private static int checks;

    public static void main(String[] args) throws Exception {
        FakeExperienceMemory memory = new FakeExperienceMemory();
        FakeDiagnostics diagnostics = new FakeDiagnostics();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new EvolutionController(memory, diagnostics)).build();
        MockHttpSession alice = session(101, "alice", 0);
        MockHttpSession bob = session(202, "bob", 0);

        testAuthentication(mvc, memory, diagnostics);
        testOrdinaryUsers(mvc, memory, diagnostics, alice, bob);
        testAdministrators(mvc, memory, diagnostics);
        JsonNode afterAdmin = response(mvc, get(BASE + "/stats"), bob, 200);
        check(!afterAdmin.toString().contains("PRIVATE")
                && !afterAdmin.path("diagnostics").has("recommendations"),
                "administrator requests cannot contaminate subsequent ordinary-user responses");
        System.out.println("TestEvolutionControllerUserBoundary: " + checks + " checks passed");
    }

    private static void testAuthentication(MockMvc mvc, FakeExperienceMemory memory,
                                           FakeDiagnostics diagnostics) throws Exception {
        MockHttpSession wrongType = new MockHttpSession();
        wrongType.setAttribute("login_user", "admin");
        for (MockHttpSession unauthenticated : new MockHttpSession[] {null, new MockHttpSession(),
                wrongType, session(1, null, 2), session(1, "  ", 2)}) {
            int before = memory.calls + diagnostics.calls;
            response(mvc, get(BASE + "/stats").header("X-User-Id", "admin")
                    .header("X-API-Key", "offline-key"), unauthenticated, 401);
            for (String path : ADMIN_READS) {
                response(mvc, get(BASE + path), unauthenticated, 401);
            }
            response(mvc, post(BASE + "/alerts/clear"), unauthenticated, 401);
            check(memory.calls + diagnostics.calls == before && diagnostics.clearCalls == 0,
                    "unauthenticated requests cannot read or mutate global services");
        }
    }

    private static void testOrdinaryUsers(MockMvc mvc, FakeExperienceMemory memory, FakeDiagnostics diagnostics,
                                          MockHttpSession alice, MockHttpSession bob) throws Exception {
        for (MockHttpSession current : new MockHttpSession[] {alice, bob, session(303, "untyped", null)}) {
            ((User) current.getAttribute("login_user")).setRole(2);
            int before = memory.calls + diagnostics.calls;
            for (String path : ADMIN_READS) {
                JsonNode denied = response(mvc, get(BASE + path).param("userId", "admin")
                        .param("role", "admin").param("type", "2").header("X-Role", "admin"), current, 403);
                check(!denied.toString().contains("PRIVATE"), "denials do not contain private diagnostics");
            }
            response(mvc, post(BASE + "/alerts/clear").param("role", "admin").param("type", "2"), current, 403);
            check(memory.calls + diagnostics.calls == before && diagnostics.clearCalls == 0,
                    "ordinary users are rejected before any global service call");

            JsonNode stats = response(mvc, get(BASE + "/stats").param("userId", "admin")
                    .param("role", "admin").param("tenantId", "other-tenant"), current, 200);
            check(keys(stats).equals(new HashSet<>(Arrays.asList("experience", "diagnostics",
                    "evolutionLevel", "evolutionProgress"))), "stats retains the frontend top-level contract");
            check(keys(stats.path("experience")).equals(new HashSet<>(Arrays.asList("intentPatterns",
                    "totalExecutions", "recentSuccessRate"))), "experience stats has only frontend-required aggregates");
            check(keys(stats.path("diagnostics")).equals(new HashSet<>(Arrays.asList("health", "healthScore"))),
                    "diagnostic stats has no alerts, operations or recommendations");
            check(stats.path("experience").path("intentPatterns").asInt() == 6
                    && stats.path("experience").path("totalExecutions").asInt() == 12
                    && stats.path("experience").path("recentSuccessRate").asDouble() == 0.75
                    && "degraded".equals(stats.path("diagnostics").path("health").asText())
                    && stats.path("diagnostics").path("healthScore").asDouble() == 0.70
                    && stats.path("evolutionLevel").asInt() == 3
                    && stats.path("evolutionProgress").asInt() == 30, "public aggregates preserve actual values and formulas");
            check(!stats.toString().contains("PRIVATE"), "two users cannot see queries, results or new private service fields");
            check(memory.stats.containsKey("privateResults") && diagnostics.health.containsKey("recentAlerts"),
                    "public projection does not mutate service data");
        }
        memory.stats.remove("recentSuccessRate");
        JsonNode emptyRate = response(mvc, get(BASE + "/stats"), alice, 200);
        check(emptyRate.path("experience").path("recentSuccessRate").isNull(),
                "an empty execution window keeps the frontend optional success rate");
        memory.stats.put("recentSuccessRate", 0.75);
    }

    private static void testAdministrators(MockMvc mvc, FakeExperienceMemory memory,
                                            FakeDiagnostics diagnostics) throws Exception {
        for (int type : new int[] {1, 2}) {
            MockHttpSession admin = session(type, "admin-" + type, type);
            ((User) admin.getAttribute("login_user")).setRole(0);
            JsonNode stats = response(mvc, get(BASE + "/stats"), admin, 200);
            check(stats.path("experience").path("privateResults").asText().contains("PRIVATE")
                    && stats.path("diagnostics").has("recentAlerts"), "administrators retain complete stats");
            for (String path : ADMIN_READS) {
                JsonNode detail = response(mvc, get(BASE + path), admin, 200);
                if (path.endsWith("missing")) {
                    check(detail.path("error").asText().contains("Pattern not found"),
                            "administrator missing-pattern response is unchanged");
                } else {
                    check(detail.toString().contains("PRIVATE"), "administrators can inspect " + path);
                }
            }
            int before = diagnostics.clearCalls;
            JsonNode cleared = response(mvc, post(BASE + "/alerts/clear"), admin, 200);
            check(cleared.path("success").asBoolean() && cleared.has("timestamp")
                    && diagnostics.clearCalls == before + 1, "authorized clear executes exactly once");
        }
        check(memory.calls > 0 && diagnostics.clearCalls == 2, "both administrator types reach the actual controller services");
    }

    private static MockHttpSession session(int id, String name, Integer type) {
        User user = new User();
        user.setId(id);
        user.setName(name);
        user.setType(type);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user);
        return session;
    }

    private static JsonNode response(MockMvc mvc, MockHttpServletRequestBuilder request,
                                     MockHttpSession session, int status) throws Exception {
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andReturn();
        MockHttpServletResponse response = result.getResponse();
        check(response.getStatus() == status, result.getRequest().getRequestURI() + " expected HTTP " + status
                + ", got " + response.getStatus());
        if (session == null) check(result.getRequest().getSession(false) == null, "authentication never creates a session");
        return JSON.readTree(response.getContentAsString());
    }

    private static Set<String> keys(JsonNode node) {
        Set<String> fields = new HashSet<>();
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) fields.add(names.next());
        return fields;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class FakeExperienceMemory extends ExperienceMemory {
        int calls;
        final Map<String, Object> stats = new HashMap<>();
        final IntentPattern pattern = new IntentPattern("search");

        FakeExperienceMemory() {
            stats.put("intentPatterns", 6);
            stats.put("totalExecutions", 12);
            stats.put("recentSuccessRate", 0.75);
            stats.put("successStrategies", 3);
            stats.put("privateResults", "PRIVATE-bob-result");
            stats.put("futurePrivateField", Collections.singletonMap("query", "PRIVATE-alice-query"));
            pattern.pattern = "PRIVATE-alice-pattern";
            pattern.sampleQueries.add("PRIVATE-bob-query");
            pattern.keywords.add("PRIVATE-keyword");
        }

        @Override
        public void init() {
            // Suppress disk reads and executor creation in the superclass constructor.
        }

        @Override
        public Map<String, Object> getStats() {
            calls++;
            return stats;
        }

        @Override
        public Collection<IntentPattern> getAllPatterns() {
            calls++;
            return Collections.singletonList(pattern);
        }

        @Override
        public IntentPattern getPattern(String intent) {
            calls++;
            return "search".equals(intent) ? pattern : null;
        }

        @Override
        public Map<String, Object> analyzeFailures() {
            calls++;
            return Collections.singletonMap("failureDetails", "PRIVATE-bob-query-and-result");
        }
    }

    private static class FakeDiagnostics extends SelfDiagnostics {
        int calls, clearCalls;
        final Map<String, Object> health = new HashMap<>();

        FakeDiagnostics() {
            health.put("health", "degraded");
            health.put("healthScore", "0.70");
            health.put("recentAlerts", Arrays.asList("PRIVATE-bob-error"));
            health.put("operations", Collections.singletonMap("PRIVATE-alice-operation", 5));
            health.put("futurePrivateField", "PRIVATE-result");
        }

        @Override
        public void init() {
            // The fixture provides all diagnostic state.
        }

        @Override
        public Map<String, Object> getHealthStatus() {
            calls++;
            return health;
        }

        @Override
        public Map<String, Object> getPerformanceReport() {
            calls++;
            Map<String, Object> report = new HashMap<>();
            report.put("topOperations", Arrays.asList("PRIVATE-bob-operation"));
            return report;
        }

        @Override
        public List<String> getRecommendations() {
            calls++;
            return Arrays.asList("PRIVATE-alice-diagnostic-recommendation");
        }

        @Override
        public void clearAlerts() {
            calls++;
            clearCalls++;
        }
    }
}
