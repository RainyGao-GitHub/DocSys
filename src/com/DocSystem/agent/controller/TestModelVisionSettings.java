package com.DocSystem.agent.controller;

import com.DocSystem.agent.learning.entity.UserCustomLlmModel;
import com.DocSystem.agent.learning.repository.UserCustomLlmModelRepository;
import com.DocSystem.agent.llm.UserLlmModelService;
import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.entity.LLMConfig;
import com.DocSystem.common.entity.SystemLLMConfig;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Run with scripts/dev.py test; tests the actual HTTP mappings and JSON binding without a database. */
public class TestModelVisionSettings {
    private static final String BASE = "/agent/models";
    private static final String PRIVATE_KEY = "PRIVATE_API_KEY_FIXTURE";
    private static final String PRIVATE_SETTING = "PRIVATE_SETTING_FIXTURE";
    private static int passed;

    public static void main(String[] args) throws Exception {
        SystemLLMConfig previous = BaseFunction.systemLLMConfig;
        SystemLLMConfig system = new SystemLLMConfig();
        system.enabled = true;
        LLMConfig shared = new LLMConfig();
        shared.name = "shared-model";
        shared.modelName = "shared-model-id";
        shared.url = "http://127.0.0.1:1/v1";
        shared.apikey = PRIVATE_KEY + "_SYSTEM";
        shared.settings = JSON.parseObject("{\"supportsVision\":true,\"maxTokens\":8192,\"private\":\""
                + PRIVATE_SETTING + "_SYSTEM\"}");
        system.llmConfigList.add(shared);
        for (String settings : new String[]{null, "{\"supportsVision\":false}", "{\"supportsVision\":\"true\"}"}) {
            LLMConfig other = new LLMConfig();
            other.name = "shared-" + system.llmConfigList.size();
            other.modelName = "deepseek-flash";
            other.settings = settings == null ? null : JSON.parseObject(settings);
            system.llmConfigList.add(other);
        }
        BaseFunction.systemLLMConfig = system;
        try {
            FakeModels models = new FakeModels();
            AgentController controller = new AgentController();
            ReflectionTestUtils.setField(controller, "userLlmModelService", models);
            MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
            MockHttpSession alice = session("alice");
            MockHttpSession bob = session("bob");
            testAuthentication(mvc, models);
            testCreate(mvc, models, alice);
            testUpdate(mvc, models, alice, bob);
            testList(mvc, models, alice, bob);
            testSettingsEdges(alice);
        } finally {
            BaseFunction.systemLLMConfig = previous;
        }
        System.out.println("TestModelVisionSettings: " + passed + " passed, 0 failed");
    }

    private static void testAuthentication(MockMvc mvc, FakeModels models) throws Exception {
        int calls = models.calls;
        for (MockHttpServletRequestBuilder request : Arrays.asList(
                get(BASE + "/list"), post(BASE + "/custom").content(JSON.toJSONString(form("anonymous", true))),
                post(BASE + "/custom/1").content(JSON.toJSONString(form("anonymous", false))))) {
            JSONObject response = request(mvc, request.header("X-User-Id", "alice"), null);
            check("anonymous model requests are denied", !response.getBooleanValue("success")
                    && "NOT_LOGGED_IN".equals(response.getString("message")));
        }
        check("anonymous requests never reach model service", models.calls == calls);
    }

    private static void testCreate(MockMvc mvc, FakeModels models, MockHttpSession alice) throws Exception {
        for (boolean checked : new boolean[]{true, false}) {
            Map<String, String> body = form("created-" + checked, checked);
            body.put("apiKey", PRIVATE_KEY + "_CREATE_" + checked);
            body.put("userId", "bob");
            JSONObject supplied = privateSettings(2048);
            supplied.put("supportsVision", !checked);
            body.put("settings", supplied.toJSONString());
            JSONObject response = request(mvc, post(BASE + "/custom").content(JSON.toJSONString(body)), alice);
            check("create checkbox request succeeds: " + checked, response.getBooleanValue("success"));
            check("create owner comes from authenticated session", "alice".equals(models.lastOwner));
            JSONObject received = JSON.parseObject(models.lastSettings);
            check("create checkbox overrides nested setting with a JSON boolean", Boolean.valueOf(checked).equals(received.get("supportsVision")));
            JSONObject expected = JSON.parseObject(supplied.toJSONString());
            expected.put("supportsVision", checked);
            check("create preserves maxTokens and other supplied settings", expected.equals(received) && received.getIntValue("maxTokens") == 2048);
            check("create passes API key to service unchanged", body.get("apiKey").equals(models.lastApiKey));
            Long id = response.getJSONObject("data").getLong("id");
            check("create returns only the model identity", response.getJSONObject("data").keySet().equals(keys("id", "selector"))
                    && ("user:" + id).equals(response.getJSONObject("data").getString("selector")));
            check("created model stores the Controller-produced settings", models.rows.get(id).getSettings().equals(models.lastSettings));
            assertNoPrivateData(response);
        }
        Map<String, String> body = form("created-without-advanced-settings", true);
        JSONObject response = request(mvc, post(BASE + "/custom").content(JSON.toJSONString(body)), alice);
        check("checkbox create works without a settings field", response.getBooleanValue("success")
                && Boolean.TRUE.equals(JSON.parseObject(models.lastSettings).get("supportsVision")));
    }

    private static void testUpdate(MockMvc mvc, FakeModels models, MockHttpSession alice,
            MockHttpSession bob) throws Exception {
        JSONObject original = privateSettings(8192);
        original.put("supportsVision", false);
        UserCustomLlmModel saved = models.add("alice", "existing", PRIVATE_KEY + "_EXISTING", original.toJSONString());
        for (boolean checked : new boolean[]{true, false, true}) {
            Map<String, String> body = form("renamed-" + checked, checked);
            body.put("apiKey", "");
            body.put("userId", "bob");
            check("update fixture matches UI: checkbox without full settings", !body.containsKey("settings"));
            JSONObject response = request(mvc, post(BASE + "/custom/" + saved.getId()).content(JSON.toJSONString(body)), alice);
            check("checkbox update succeeds: " + checked, response.getBooleanValue("success"));
            check("update scopes existing settings and mutation to the same owner", "alice".equals(models.lastOwner)
                    && "alice".equals(models.lastGetOwner) && saved.getId().equals(models.lastUpdatedId));
            JSONObject received = JSON.parseObject(models.lastSettings);
            JSONObject expected = JSON.parseObject(original.toJSONString());
            expected.put("supportsVision", checked);
            check("update changes only supportsVision inside settings", expected.equals(received));
            check("update preserves stored maxTokens", received.getIntValue("maxTokens") == 8192);
            check("update checkbox is stored as a boolean", Boolean.valueOf(checked).equals(received.get("supportsVision")));
            check("blank edit key is passed as blank", "".equals(models.lastApiKey));
            check("stored settings match actual update argument", saved.getSettings().equals(models.lastSettings));
            assertNoPrivateData(response);
        }
        for (String absent : new String[]{null, ""}) {
            UserCustomLlmModel legacy = models.add("alice", "legacy", PRIVATE_KEY, absent);
            JSONObject response = request(mvc, post(BASE + "/custom/" + legacy.getId())
                    .content(JSON.toJSONString(form("legacy", true))), alice);
            check("checkbox update initializes absent advanced settings", response.getBooleanValue("success")
                    && Boolean.TRUE.equals(JSON.parseObject(models.lastSettings).get("supportsVision")));
        }
        String before = saved.getSettings();
        for (String field : Arrays.asList("name", "modelName", "endpoint")) {
            for (String invalid : new String[]{null, "", "   "}) {
                Map<String, String> body = form("invalid-update", false);
                if (invalid == null) body.remove(field);
                else body.put(field, invalid);
                models.lastUpdatedId = null;
                JSONObject rejected = request(mvc, post(BASE + "/custom/" + saved.getId())
                        .content(JSON.toJSONString(body)), alice);
                check("missing or blank required update field returns INVALID_PARAM: " + field,
                        !rejected.getBooleanValue("success") && "INVALID_PARAM".equals(rejected.getString("errorCode")));
                check("invalid update does not reach mutation", models.lastUpdatedId == null && before.equals(saved.getSettings()));
            }
        }
        models.lastUpdatedId = null;
        JSONObject toggleOnly = request(mvc, post(BASE + "/custom/" + saved.getId())
                .content("{\"supportsVision\":true}"), alice);
        check("toggle-only request explains required fields without a server error",
                !toggleOnly.getBooleanValue("success") && "INVALID_PARAM".equals(toggleOnly.getString("errorCode"))
                && models.lastUpdatedId == null);
        JSONObject denied = request(mvc, post(BASE + "/custom/" + saved.getId())
                .content(JSON.toJSONString(form("foreign", false))), bob);
        check("foreign update does not alter another user's settings", !denied.getBooleanValue("success") && before.equals(saved.getSettings()));
        check("foreign update uses authenticated owner before mutation", "bob".equals(models.lastGetOwner));
        assertNoPrivateData(denied);
    }

    /** Exercises Controller merging through the real service update and an in-memory repository. */
    private static void testSettingsEdges(MockHttpSession alice) throws Exception {
        StoredModels repository = new StoredModels();
        UserLlmModelService service = new UserLlmModelService();
        ReflectionTestUtils.setField(service, "repository", repository);
        AgentController controller = new AgentController();
        ReflectionTestUtils.setField(controller, "userLlmModelService", service);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        Map<String, String> body = form("actual-service", true);
        String initial = privateSettings(8192).toJSONString();
        body.put("settings", initial);
        body.put("apiKey", PRIVATE_KEY);
        JSONObject response = request(mvc, post(BASE + "/custom").content(JSON.toJSONString(body)), alice);
        check("create through actual service succeeds", response.getBooleanValue("success") && repository.inserts == 1);
        UserCustomLlmModel model = repository.model;
        String original = model.getSettings();
        String endpoint = model.getEndpoint();
        int writes = repository.updates;

        body = form("renamed-without-settings", false);
        body.remove("supportsVision");
        response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
        check("omitted settings preserve the original stored value exactly", response.getBooleanValue("success")
                && original.equals(model.getSettings()) && repository.updates == writes + 1);
        check("omitted settings retain resolved maxTokens and vision", service.resolve("user:1", "alice").maxTokens == 8192
                && service.resolve("user:1", "alice").supportsVision);

        JSONObject replacement = new JSONObject();
        replacement.put("maxTokens", 4096);
        replacement.put("supportsVision", true);
        replacement.put("newSetting", "new-value");
        body = form("explicit-replacement", false);
        body.put("settings", replacement.toJSONString());
        response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
        JSONObject expected = JSON.parseObject(replacement.toJSONString());
        expected.put("supportsVision", false);
        check("explicit settings replace old settings before checkbox merge", response.getBooleanValue("success")
                && expected.equals(JSON.parseObject(model.getSettings())));
        check("replacement removes old fields and resolves the new budget", !model.getSettings().contains("privateSetting")
                && service.resolve("user:1", "alice").maxTokens == 4096 && !service.resolve("user:1", "alice").supportsVision);

        body = form("explicit-without-checkbox", false);
        body.remove("supportsVision");
        body.put("settings", replacement.toJSONString());
        response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
        check("explicit settings without checkbox retain their own vision flag", response.getBooleanValue("success")
                && replacement.equals(JSON.parseObject(model.getSettings())) && service.resolve("user:1", "alice").supportsVision);
        body.put("settings", "{}");
        response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
        check("explicit empty object clears previous advanced settings", response.getBooleanValue("success")
                && JSON.parseObject(model.getSettings()).isEmpty());

        List<String> invalidValues = Arrays.asList(null, "", "   ", "null", "[]", "[{}]", "42", "true", "\"text\"",
                "{broken-" + PRIVATE_SETTING);
        for (String invalid : invalidValues) {
            model.setName("unchanged");
            model.setEndpoint(endpoint);
            model.setApiKey(PRIVATE_KEY);
            model.setSettings(original);
            writes = repository.updates;
            for (boolean checkbox : new boolean[]{false, true}) {
                body = form("must-not-save", false);
                if (!checkbox) body.remove("supportsVision");
                String encoded = JSON.toJSONString(body);
                JSONObject payload = JSON.parseObject(encoded);
                payload.put("settings", invalid);
                encoded = JSON.toJSONString(payload, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
                int creates = repository.inserts;
                JSONObject create = request(mvc, post(BASE + "/custom").content(encoded), alice);
                invalidSettings(create, "settings");
                check("invalid create never reaches persistence", repository.inserts == creates);
                JSONObject update = request(mvc, post(BASE + "/custom/1").content(encoded), alice);
                invalidSettings(update, "settings");
                check("invalid update leaves all persisted fields intact", repository.updates == writes
                        && "unchanged".equals(model.getName()) && endpoint.equals(model.getEndpoint())
                        && PRIVATE_KEY.equals(model.getApiKey()) && original.equals(model.getSettings()));
            }
        }

        for (String damaged : Arrays.asList("{broken-" + PRIVATE_SETTING, "null", "[]", "42")) {
            model.setSettings(damaged);
            writes = repository.updates;
            body = form("cannot-save-damaged", true);
            response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
            invalidSettings(response, "请提供新的合法 settings");
            check("bad stored settings are not silently replaced", damaged.equals(model.getSettings()) && repository.updates == writes);
            body.remove("supportsVision");
            response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
            invalidSettings(response, "请提供新的合法 settings");
            check("ordinary edit also explains damaged stored settings", damaged.equals(model.getSettings()) && repository.updates == writes);
            body.put("settings", "{\"maxTokens\":2048}");
            body.put("supportsVision", "true");
            response = request(mvc, post(BASE + "/custom/1").content(JSON.toJSONString(body)), alice);
            check("new valid settings repair damaged stored configuration", response.getBooleanValue("success")
                    && repository.updates == writes + 1 && service.resolve("user:1", "alice").supportsVision
                    && service.resolve("user:1", "alice").maxTokens == 2048);
        }

        // Other callers of the service must also preserve omission and reject invalid replacement atomically.
        model.setSettings(original);
        service.update(1L, "alice", "service-edit", "test-model", endpoint, "", null);
        check("direct service omission preserves settings and key", original.equals(model.getSettings()) && PRIVATE_KEY.equals(model.getApiKey()));
        for (String invalid : Arrays.asList("", "null", "[]", "42", "{broken")) {
            writes = repository.updates;
            String beforeName = model.getName();
            try {
                service.update(1L, "alice", "must-not-save", "changed", "changed", "changed", invalid);
                throw new AssertionError("Invalid service settings accepted");
            } catch (IllegalArgumentException rejected) {
                check("direct service rejects invalid settings before mutations", repository.updates == writes
                        && beforeName.equals(model.getName()) && original.equals(model.getSettings()) && PRIVATE_KEY.equals(model.getApiKey()));
            }
        }
        model.setSettings("{broken");
        try {
            service.update(1L, "alice", "must-not-save", "changed", endpoint, "", null);
            throw new AssertionError("Damaged old settings silently preserved");
        } catch (IllegalArgumentException rejected) {
            check("direct service explains how to repair old settings", rejected.getMessage().contains("请提供新的合法 settings"));
        }
        service.update(1L, "alice", "repaired", "test-model", endpoint, "", "{}");
        check("direct service accepts explicit repair", "{}".equals(model.getSettings()));
    }

    private static void invalidSettings(JSONObject response, String messagePart) {
        check("invalid settings return INVALID_PARAM without an HTTP 500", !response.getBooleanValue("success")
                && "INVALID_PARAM".equals(response.getString("errorCode")) && response.getString("message").contains(messagePart));
        assertNoPrivateData(response);
    }

    private static void testList(MockMvc mvc, FakeModels models, MockHttpSession alice,
            MockHttpSession bob) throws Exception {
        models.add("bob", "BOB_ONLY_MODEL", PRIVATE_KEY + "_BOB", privateSettings(4096).toJSONString());
        models.add("alice", "legacy-without-vision", PRIVATE_KEY, "{}");
        models.add("alice", "deepseek-flash", PRIVATE_KEY, null);
        models.add("alice", "invalid-legacy-settings", PRIVATE_KEY, "{broken");
        models.add("alice", "string-vision", PRIVATE_KEY, "{\"supportsVision\":\"true\"}");
        for (MockHttpSession current : Arrays.asList(alice, bob)) {
            String owner = ((User) current.getAttribute("login_user")).getName();
            JSONObject response = request(mvc, get(BASE + "/list").param("userId", "someone-else"), current);
            check("model list succeeds", response.getBooleanValue("success"));
            check("list uses authenticated identity", owner.equals(models.lastListedOwner));
            JSONObject data = response.getJSONObject("data");
            check("list response has only expected collections", data.keySet().equals(keys("systemModels", "userModels", "defaultSelector")));
            JSONArray userModels = data.getJSONArray("userModels");
            int expectedCount = 0;
            for (UserCustomLlmModel model : models.rows.values()) if (owner.equals(model.getUserId())) expectedCount++;
            check("list includes exactly the current user's models", userModels.size() == expectedCount);
            for (int i = 0; i < userModels.size(); i++) {
                JSONObject row = userModels.getJSONObject(i);
                UserCustomLlmModel saved = models.rows.get(row.getLong("id"));
                check("personal model exposes only safe fields plus supportsVision",
                        row.keySet().equals(keys("selector", "id", "name", "modelName", "endpoint", "system", "supportsVision")));
                check("listed model belongs to requester", saved != null && owner.equals(saved.getUserId()));
                check("supportsVision is a public JSON boolean", row.get("supportsVision") instanceof Boolean);
                boolean expected = saved.getName().equals("string-vision") || saved.getName().equals("created-true")
                        || saved.getName().equals("created-without-advanced-settings") || saved.getName().equals("renamed-true")
                        || saved.getName().equals("legacy");
                check("list reflects stored checkbox state", row.getBooleanValue("supportsVision") == expected);
                check("list preserves edit identity and endpoint", ("user:" + saved.getId()).equals(row.getString("selector"))
                        && saved.getEndpoint().equals(row.getString("endpoint")));
            }
            JSONArray systemModels = data.getJSONArray("systemModels");
            check("system list contains configured models", systemModels.size() == 4);
            for (int i = 0; i < systemModels.size(); i++) {
                JSONObject row = systemModels.getJSONObject(i);
                check("system list exposes only safe fields and image input state",
                        row.keySet().equals(keys("selector", "name", "modelName", "system", "supportsVision")));
                check("system list reports configured image input as JSON boolean",
                        row.get("supportsVision") instanceof Boolean && row.getBooleanValue("supportsVision") == (i == 0 || i == 3));
            }
            assertNoPrivateData(response);
            if ("alice".equals(owner)) check("another user's model name is not exposed", !response.toJSONString().contains("BOB_ONLY_MODEL"));
        }
    }

    private static Map<String, String> form(String name, boolean supportsVision) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("modelName", "test-model");
        body.put("endpoint", "http://127.0.0.1:1/v1");
        body.put("supportsVision", String.valueOf(supportsVision));
        return body;
    }

    private static JSONObject privateSettings(int tokens) {
        JSONObject settings = new JSONObject();
        settings.put("maxTokens", tokens);
        settings.put("temperature", 0.25);
        settings.put("privateSetting", PRIVATE_SETTING);
        settings.put("headers", JSON.parseObject("{\"Authorization\":\"" + PRIVATE_SETTING + "_HEADER\"}"));
        return settings;
    }

    private static MockHttpSession session(String name) {
        User user = new User();
        user.setName(name);
        user.setType(0);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user);
        return session;
    }

    private static JSONObject request(MockMvc mvc, MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)).andReturn();
        check("real MVC route returns JSON", result.getResponse().getStatus() == 200
                && result.getResponse().getContentType().startsWith("application/json"));
        if (session == null) check("unauthenticated request creates no session", result.getRequest().getSession(false) == null);
        return JSON.parseObject(result.getResponse().getContentAsString());
    }

    private static Set<String> keys(String... keys) { return new HashSet<>(Arrays.asList(keys)); }

    private static void assertNoPrivateData(JSONObject response) {
        String json = response.toJSONString();
        check("HTTP response contains no key or settings fields", !json.contains("\"apiKey\"") && !json.contains("\"settings\"")
                && !json.contains("\"maxTokens\"") && !json.contains("\"headers\""));
        check("HTTP response contains no private values", !json.contains(PRIVATE_KEY) && !json.contains(PRIVATE_SETTING));
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    /** Stores exactly the Controller's settings argument; no checkbox merging occurs here. */
    private static final class FakeModels extends UserLlmModelService {
        final Map<Long, UserCustomLlmModel> rows = new LinkedHashMap<>();
        long nextId = 1;
        int calls;
        String lastOwner;
        String lastListedOwner;
        String lastGetOwner;
        String lastSettings;
        String lastApiKey;
        Long lastUpdatedId;

        UserCustomLlmModel add(String owner, String name, String apiKey, String settings) {
            UserCustomLlmModel model = new UserCustomLlmModel();
            model.setId(nextId++);
            model.setUserId(owner);
            model.setName(name);
            model.setModelName("test-model");
            model.setEndpoint("http://127.0.0.1:1/v1");
            model.setApiKey(apiKey);
            model.setSettings(settings);
            rows.put(model.getId(), model);
            return model;
        }

        @Override public List<UserCustomLlmModel> listForUser(String userId) {
            calls++;
            lastListedOwner = userId;
            List<UserCustomLlmModel> result = new ArrayList<>();
            for (UserCustomLlmModel model : rows.values()) if (model.getUserId().equals(userId)) result.add(model);
            return result;
        }

        @Override public UserCustomLlmModel get(Long id, String userId) {
            calls++;
            lastGetOwner = userId;
            UserCustomLlmModel model = rows.get(id);
            return model != null && model.getUserId().equals(userId) ? model : null;
        }

        @Override public UserCustomLlmModel create(String userId, String tenantId, String name,
                String modelName, String endpoint, String apiKey, String settings) {
            calls++;
            lastOwner = userId;
            lastSettings = settings;
            lastApiKey = apiKey;
            UserCustomLlmModel model = add(userId, name, apiKey, settings);
            model.setModelName(modelName);
            model.setEndpoint(endpoint);
            return model;
        }

        @Override public UserCustomLlmModel update(Long id, String userId, String name,
                String modelName, String endpoint, String apiKey, String settings) {
            calls++;
            lastUpdatedId = id;
            lastOwner = userId;
            lastSettings = settings;
            lastApiKey = apiKey;
            UserCustomLlmModel model = rows.get(id);
            if (model == null || !model.getUserId().equals(userId)) return null;
            model.setName(name);
            model.setModelName(modelName);
            model.setEndpoint(endpoint);
            if (settings != null) model.setSettings(settings);
            if (apiKey != null && !apiKey.trim().isEmpty()) model.setApiKey(apiKey);
            return model;
        }
    }

    private static final class StoredModels implements UserCustomLlmModelRepository {
        UserCustomLlmModel model;
        int inserts;
        int updates;
        @Override public List<UserCustomLlmModel> findByUserId(String userId) {
            return model != null && model.getUserId().equals(userId) ? Arrays.asList(model) : new ArrayList<>();
        }
        @Override public UserCustomLlmModel findByIdAndUserId(Long id, String userId) {
            return model != null && model.getId().equals(id) && model.getUserId().equals(userId) ? model : null;
        }
        @Override public int insert(UserCustomLlmModel value) { value.setId(1L); model = value; inserts++; return 1; }
        @Override public int updateByIdAndUserId(UserCustomLlmModel value) { model = value; updates++; return 1; }
        @Override public int deleteByIdAndUserId(Long id, String userId) { throw new UnsupportedOperationException(); }
    }
}
