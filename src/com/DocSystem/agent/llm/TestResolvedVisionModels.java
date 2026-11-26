package com.DocSystem.agent.llm;

import com.DocSystem.agent.learning.entity.UserCustomLlmModel;
import com.DocSystem.agent.learning.repository.UserCustomLlmModelRepository;
import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.entity.LLMConfig;
import com.DocSystem.common.entity.SystemLLMConfig;
import com.alibaba.fastjson.JSON;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;

import java.io.File;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Exercises the production resolve entry point with isolated system settings and a scoped repository. */
public class TestResolvedVisionModels {
    private static int passed;

    public static void main(String[] args) throws Exception {
        // BaseFunction expects a servlet root and ReadProperties.getResource("/").
        if (args.length == 0) {
            Path environment = Files.createTempDirectory("docsys-resolve-vision-");
            Path resources = Files.createDirectories(environment.resolve("webapps/DocSystem/WEB-INF/classes"));
            Files.createDirectories(environment.resolve("logs"));
            String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
            URL[] urls = new URL[entries.length];
            for (int i = 0; i < entries.length; i++) urls[i] = new File(entries[i]).toURI().toURL();
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try (URLClassLoader isolated = new URLClassLoader(urls, null) {
                @Override public URL getResource(String name) {
                    try {
                        return "/".equals(name) ? resources.toUri().toURL() : super.getResource(name);
                    } catch (Exception e) { throw new IllegalStateException(e); }
                }
            }) {
                Thread.currentThread().setContextClassLoader(isolated);
                isolated.loadClass(TestResolvedVisionModels.class.getName()).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[]{environment.resolve("webapps/DocSystem").toString()});
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
                try (java.util.stream.Stream<Path> paths = Files.walk(environment)) {
                    for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
                }
            }
            return;
        }
        MockServletContext servletContext = new MockServletContext() {
            @Override public String getRealPath(String path) { return args[0] + "/"; }
        };
        StaticWebApplicationContext context = new StaticWebApplicationContext();
        context.setServletContext(servletContext);
        ContextLoader loader = new ContextLoader(context);
        loader.initWebApplicationContext(servletContext);
        try {
            runTests();
        } finally {
            loader.closeWebApplicationContext(servletContext);
        }
        System.out.println("TestResolvedVisionModels: " + passed + " passed, 0 failed");
    }

    private static void runTests() throws Exception {
        SystemLLMConfig previous = BaseFunction.systemLLMConfig;
        SystemLLMConfig system = new SystemLLMConfig();
        system.enabled = true;
        LLMConfig text = systemModel("default-text", "{\"supportsVision\":false,\"maxTokens\":128}");
        LLMConfig vision = systemModel("system-vision", "{\"supportsVision\":true,\"maxTokens\":512}");
        LLMConfig missing = systemModel("missing-capability", "{}");
        system.llmConfigList = Arrays.asList(text, vision, missing);
        BaseFunction.systemLLMConfig = system;
        UserLlmModelService service = new UserLlmModelService();
        ScopedModels repository = new ScopedModels();
        UserCustomLlmModel alice = userModel(11L, "alice", "alice-vision", "{\"supportsVision\":true,\"maxTokens\":1024}");
        UserCustomLlmModel bob = userModel(22L, "bob", "bob-text", "{\"supportsVision\":false}");
        repository.models.put(alice.getId(), alice);
        repository.models.put(bob.getId(), bob);
        Field field = UserLlmModelService.class.getDeclaredField("repository");
        field.setAccessible(true);
        field.set(service, repository);
        try {
            ResolvedLlmConfig defaultModel = service.resolve(null, "alice");
            check("default system model remains text-only", "default-text".equals(defaultModel.model) && !defaultModel.supportsVision);
            check("numeric selector zero resolves configured default", "default-text".equals(service.resolve("sys:0", "alice").model));
            ResolvedLlmConfig selected = service.resolve("sys:1", "alice");
            check("numeric selector selects requested model, not default", "system-vision".equals(selected.model));
            check("system vision capability and token budget resolve together", selected.supportsVision && selected.maxTokens == 512);
            check("system endpoint and key stay with selected model", vision.url.equals(selected.endpoint) && vision.apikey.equals(selected.apiKey));
            check("system name selector resolves vision", service.resolve("sys:system-vision", "alice").supportsVision);
            check("missing system capability remains false", !service.resolve("sys:2", "alice").supportsVision);
            check("max-token copy keeps selected vision capability", selected.withMaxTokens(2048).supportsVision);

            ResolvedLlmConfig selectedUser = service.resolve("user:11", "alice");
            check("user selector calls repository with authenticated owner", Long.valueOf(11L).equals(repository.lastId) && "alice".equals(repository.lastOwner));
            check("user vision capability is resolved", "alice-vision".equals(selectedUser.model) && selectedUser.supportsVision);
            check("user model endpoint key and token budget remain intact", alice.getEndpoint().equals(selectedUser.endpoint)
                    && alice.getApiKey().equals(selectedUser.apiKey) && selectedUser.maxTokens == 1024);
            check("other user text model does not inherit vision", !service.resolve("user:22", "bob").supportsVision);
            expectSelectionError(service, "user:11", "bob");
            check("foreign model lookup keeps authenticated owner", "bob".equals(repository.lastOwner));
            expectSelectionError(service, "user:11", null);
            for (String selector : Arrays.asList("user:404", "user:", "user:invalid", "user:0", "user:-1",
                    "user:999999999999999999999", "sys:", "sys:404", "sys:missing",
                    "sys:999999999999999999999", "other:model")) {
                expectSelectionError(service, selector, "alice");
            }
            check("blank selector intentionally uses default", "default-text".equals(service.resolve("  ", "alice").model));

            for (String settings : new String[]{null, "", "{}", "{broken", "{\"supportsVision\":1}", "{\"supportsVision\":false}"}) {
                alice.setSettings(settings);
                ResolvedLlmConfig resolved = service.resolve("user:11", "alice");
                check("invalid or absent capability retains user model but disables vision: " + settings,
                        "alice-vision".equals(resolved.model) && !resolved.supportsVision);
            }
            alice.setSettings("{\"supportsVision\":\"true\",\"maxTokens\":2048}");
            check("user string boolean is resolved", service.resolve("user:11", "alice").supportsVision);
            vision.settings = JSON.parseObject("{\"supportsVision\":false}");
            check("later setting change is observed on next resolve", !service.resolve("sys:1", "alice").supportsVision);
            check("previous resolved value remains immutable", selected.supportsVision);
            text.settings = JSON.parseObject("{\"supportsVision\":true}");
            check("default system model can explicitly enable vision", service.resolve(null, "alice").supportsVision);
            system.enabled = false;
            check("no default model remains null", service.resolve(null, "alice") == null && service.resolve("", "alice") == null);
            expectSelectionError(service, "sys:0", "alice");
            check("explicit personal model works without a system default", service.resolve("user:11", "alice").supportsVision);
            repository.failure = new IllegalStateException("repository unavailable");
            try {
                service.resolve("user:11", "alice");
                throw new AssertionError("Repository failure silently selected another model");
            } catch (IllegalStateException expected) {
                check("repository failure is not hidden by model switching", expected == repository.failure);
            }
        } finally {
            BaseFunction.systemLLMConfig = previous;
        }
    }

    private static void expectSelectionError(UserLlmModelService service, String selector, String owner) {
        try {
            service.resolve(selector, owner);
            throw new AssertionError("Explicit model selection silently fell back: " + selector);
        } catch (IllegalArgumentException expected) {
            check("explicit invalid or foreign selection fails: " + selector,
                    expected.getMessage() != null && expected.getMessage().contains("模型"));
        }
    }

    private static LLMConfig systemModel(String name, String settings) {
        LLMConfig model = new LLMConfig();
        model.name = name;
        model.modelName = name;
        model.url = "http://127.0.0.1:1/" + name + "/v1";
        model.apikey = "test-" + name;
        model.settings = JSON.parseObject(settings);
        return model;
    }

    private static UserCustomLlmModel userModel(Long id, String owner, String name, String settings) {
        UserCustomLlmModel model = new UserCustomLlmModel();
        model.setId(id);
        model.setUserId(owner);
        model.setName(name);
        model.setModelName(name);
        model.setEndpoint("http://127.0.0.1:1/" + name + "/v1");
        model.setApiKey("test-" + name);
        model.setSettings(settings);
        return model;
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static final class ScopedModels implements UserCustomLlmModelRepository {
        final Map<Long, UserCustomLlmModel> models = new HashMap<>();
        Long lastId;
        String lastOwner;
        IllegalStateException failure;

        @Override public UserCustomLlmModel findByIdAndUserId(Long id, String userId) {
            if (failure != null) throw failure;
            lastId = id;
            lastOwner = userId;
            UserCustomLlmModel model = models.get(id);
            return model != null && model.getUserId().equals(userId) ? model : null;
        }
        @Override public List<UserCustomLlmModel> findByUserId(String userId) { return Collections.emptyList(); }
        @Override public int insert(UserCustomLlmModel model) { throw new UnsupportedOperationException(); }
        @Override public int updateByIdAndUserId(UserCustomLlmModel model) { throw new UnsupportedOperationException(); }
        @Override public int deleteByIdAndUserId(Long id, String userId) { throw new UnsupportedOperationException(); }
    }
}
