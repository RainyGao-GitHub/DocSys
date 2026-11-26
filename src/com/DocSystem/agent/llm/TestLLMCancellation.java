package com.DocSystem.agent.llm;

import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.run.TestRunCancellation.DelayedServer;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;

import java.io.File;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.DocSystem.agent.run.TestRunCancellation.*;

/** Cancellation must escape every LLM path without a retry, backup, or done marker. */
public class TestLLMCancellation {
    private static final String CHAT = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}";
    private static final String STREAM = "data: {\"choices\":[{\"delta\":{\"content\":\"first\"}}]}\n\n"
            + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
    private static final List<Map<String, String>> MESSAGES =
            Collections.singletonList(Collections.singletonMap("content", "test"));
    private static final List<Map<String, Object>> NATIVE_MESSAGES =
            Collections.singletonList(Collections.<String, Object>singletonMap("content", "test"));
    private static final JSONArray TOOLS = JSON.parseArray(
            "[{\"type\":\"function\",\"function\":{\"name\":\"test\",\"parameters\":{\"type\":\"object\"}}}]");

    public static void main(String[] args) throws Exception {
        // BaseFunction needs a servlet path and ReadProperties expects getResource("/").
        if (args.length == 0) {
            Path environment = Files.createTempDirectory("docsys-llm-cancel-env-");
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
                isolated.loadClass(TestLLMCancellation.class.getName()).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[]{environment.resolve("webapps/DocSystem").toString()});
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
                try (java.util.stream.Stream<Path> files = Files.walk(environment)) {
                    for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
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
            Class.forName("com.DocSystem.common.BaseFunction");
            runTests();
        } finally {
            loader.closeWebApplicationContext(servletContext);
        }
    }

    private static void runTests() throws Exception {
        for (String operation : new String[]{"chat", "native", "chunks", "nativeChunks", "legacy", "models", "availability"}) {
            testDelayedCall(operation, false);
            if (!"availability".equals(operation)) testDelayedCall(operation, true);
        }
        testConcurrentIsolation();
        testPreCancelledBackup();
        for (boolean nativeStream : new boolean[]{false, true}) {
            testBufferedIterator(nativeStream);
            testIteratorKeepsOrigin(nativeStream);
            testCancelledErrorBody(nativeStream);
        }
        testCancelledNativeChatRejection();
        testCancelAtResponseCompletion(false);
        testCancelAtResponseCompletion(true);
        testExceptionIdentityWithoutContext();
        testNoContext();
        testTruncatedChat();
        System.out.println("TestLLMCancellation: all scenarios passed");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static LLMService service(String baseUrl) throws Exception {
        LLMService service = new LLMService();
        setField(service, "endpoint", baseUrl + "/v1/proxy");
        setField(service, "defaultModel", "test-model");
        setField(service, "apiKey", "");
        setField(service, "temperature", 0.7);
        setField(service, "maxTokens", 128);
        setField(service, "openAiCompatible", true);
        setField(service, "backupEndpoint", baseUrl + "/backup/v1/proxy");
        setField(service, "backupModel", "backup-model");
        setField(service, "hasBackup", true);
        setField(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .readTimeout(30, TimeUnit.SECONDS).build());
        return service;
    }

    private static ResolvedLlmConfig config(String baseUrl) {
        return new ResolvedLlmConfig(baseUrl + "/v1/proxy", "test-model", "", "test");
    }

    private static Iterator<StreamChunk> stream(LLMService service, ResolvedLlmConfig config, boolean nativeStream)
            throws Exception {
        return nativeStream ? service.streamChatChunksNative(NATIVE_MESSAGES, config, TOOLS, "auto")
                : service.streamChatChunks(MESSAGES, config);
    }

    private static String consume(Iterator<StreamChunk> iterator) {
        StringBuilder text = new StringBuilder();
        boolean done = false;
        while (iterator.hasNext()) {
            StreamChunk chunk = iterator.next();
            if (chunk.isText()) text.append(chunk.content);
            if (chunk.isDone()) done = true;
        }
        if (!done) throw new AssertionError("Expected normal stream completion");
        return text.toString();
    }

    private static void testDelayedCall(String operation, boolean delayBody) throws Exception {
        boolean streaming = "chunks".equals(operation) || "nativeChunks".equals(operation) || "legacy".equals(operation);
        String body = streaming ? STREAM : "models".equals(operation) ? "{\"data\":[{\"id\":\"test\"}]}" : CHAT;
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        CountDownLatch bodyReadStarted = new CountDownLatch(1);
        try (DelayedServer server = new DelayedServer(200, body, delayBody)) {
            LLMService service = service(server.url());
            ResolvedLlmConfig config = config(server.url());
            Future<?> future = submit(workers, run, () -> {
                switch (operation) {
                    case "native": return service.chatNative(NATIVE_MESSAGES, config, TOOLS, "auto");
                    case "chunks":
                    case "nativeChunks":
                        Iterator<StreamChunk> iterator = stream(service, config, "nativeChunks".equals(operation));
                        if (!iterator.next().isText()) throw new AssertionError("Expected first text chunk");
                        bodyReadStarted.countDown();
                        return consume(iterator);
                    case "legacy": return service.streamChat("test", "legacy", config);
                    case "models": return service.getAvailableModels();
                    case "availability": return service.isAvailable();
                    default: return service.chat(MESSAGES, config);
                }
            });
            server.awaitRequest();
            if (delayBody && ("chunks".equals(operation) || "nativeChunks".equals(operation))) await(bodyReadStarted);
            cancelBlocked("LLM " + operation + (delayBody ? " body" : " headers"), run, future);
            check("LLM " + operation + ": no retry or backup request", server.requests.get() == 1);
            check("LLM POST is not a business write", !run.hasUnconfirmedWrite());
        } finally {
            run.cancel();
            workers.shutdownNow();
        }
    }

    private static void testConcurrentIsolation() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        RunCancellation first = new RunCancellation();
        RunCancellation second = new RunCancellation();
        try (DelayedServer server = new DelayedServer(200, CHAT, true)) {
            LLMService service = service(server.url());
            ResolvedLlmConfig config = config(server.url());
            Future<String> one = submit(workers, first, () -> service.chat(MESSAGES, config));
            Future<String> two = submit(workers, second, () -> service.chat(MESSAGES, config));
            server.awaitRequest();
            server.awaitRequest();
            cancelBlocked("first concurrent LLM run", first, one);
            check("second concurrent LLM run still waits", !two.isDone());
            server.release.countDown();
            check("shared LLM service keeps other run alive", "ok".equals(two.get(2, TimeUnit.SECONDS)));
        } finally {
            first.cancel();
            second.cancel();
            workers.shutdownNow();
        }
    }

    private static void testPreCancelledBackup() throws Exception {
        try (DelayedServer server = new DelayedServer(200, CHAT, false)) {
            LLMService service = service(server.url());
            ResolvedLlmConfig config = config(server.url());
            CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
            registry.circuitBreaker("llm").transitionToOpenState();
            setField(service, "circuitBreakerRegistry", registry);
            RunCancellation run = new RunCancellation();
            run.cancel();
            run.bind();
            try {
                expectCancellation("cancelled chat cannot choose backup", () -> service.chat(MESSAGES, config));
                expectCancellation("cancelled session chat cannot choose backup", () -> service.chat("test", "session", config));
                expectCancellation("cancelled native chat cannot choose backup", () -> service.chatNative(NATIVE_MESSAGES, config, TOOLS, "auto"));
                expectCancellation("cancelled stream cannot choose backup", () -> stream(service, config, false));
                expectCancellation("cancelled native stream cannot choose backup", () -> stream(service, config, true));
                expectCancellation("cancelled legacy stream cannot choose backup", () -> service.streamChat("test", "session", config));
                expectCancellation("cancelled model listing cannot fall back", service::getAvailableModels);
                expectCancellation("cancelled availability cannot return false", service::isAvailable);
                check("pre-cancel with open circuit sends zero requests", server.requests.get() == 0);
            } finally {
                run.unbind();
            }
        }
    }

    private static void testBufferedIterator(boolean nativeStream) throws Exception {
        try (DelayedServer server = new DelayedServer(200, STREAM, true)) {
            RunCancellation run = new RunCancellation();
            run.bind();
            try {
                Iterator<StreamChunk> iterator = stream(service(server.url()), config(server.url()), nativeStream);
                check("hasNext caches a text chunk", iterator.hasNext());
                run.cancel();
                expectCancellation("cached next throws (native=" + nativeStream + ")", iterator::next);
                expectCancellation("cancelled iterator never reports normal done", iterator::hasNext);
            } finally {
                run.unbind();
            }
        }
    }

    private static void testIteratorKeepsOrigin(boolean nativeStream) throws Exception {
        try (DelayedServer server = new DelayedServer(200, STREAM, true)) {
            RunCancellation run = new RunCancellation();
            Iterator<StreamChunk> iterator;
            run.bind();
            try {
                iterator = stream(service(server.url()), config(server.url()), nativeStream);
                check("origin iterator caches first chunk", iterator.hasNext());
            } finally {
                run.unbind();
            }
            run.cancel();
            check("origin iterator test has no current context", RunCancellation.current() == null);
            expectCancellation("iterator retains originating run (native=" + nativeStream + ")", iterator::next);
        }
    }

    private static void testCancelledErrorBody(boolean nativeStream) throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        try (DelayedServer server = new DelayedServer(400, "{\"error\":\"tools unsupported\"}", true)) {
            LLMService service = service(server.url());
            Future<?> future = submit(workers, run, () -> stream(service, config(server.url()), nativeStream));
            server.awaitRequest();
            cancelBlocked("HTTP 400 error body (native=" + nativeStream + ")", run, future);
            check("cancelled error body triggers no tools retry", server.requests.get() == 1);
        } finally {
            run.cancel();
            workers.shutdownNow();
        }
    }

    private static void testCancelledNativeChatRejection() throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        try (DelayedServer server = new DelayedServer(400, "{\"error\":\"tools unsupported\"}", true)) {
            LLMService service = service(server.url());
            Future<?> future = submit(workers, run,
                    () -> service.chatNative(NATIVE_MESSAGES, config(server.url()), TOOLS, "auto"));
            server.awaitRequest();
            cancelBlocked("native chat rejection body", run, future);
            check("cancelled native chat rejection triggers no retry", server.requests.get() == 1);
        } finally {
            run.cancel();
            workers.shutdownNow();
        }
    }

    private static void testCancelAtResponseCompletion(boolean streaming) throws Exception {
        try (DelayedServer server = new DelayedServer(400, "{\"error\":\"tools unsupported\"}", false)) {
            server.release.countDown();
            RunCancellation run = new RunCancellation();
            LLMService service = service(server.url());
            setField(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                    .eventListener(new EventListener() {
                        @Override public void responseBodyEnd(Call call, long byteCount) { run.cancel(); }
                    }).build());
            run.bind();
            try {
                expectCancellation("cancel during completed 400 body (stream=" + streaming + ")", () -> streaming
                        ? stream(service, config(server.url()), true)
                        : service.chatNative(NATIVE_MESSAGES, config(server.url()), TOOLS, "auto"));
                check("completed 400 cancellation prevents retry", server.requests.get() == 1);
            } finally {
                run.unbind();
            }
        }
    }

    private static void testExceptionIdentityWithoutContext() throws Exception {
        LLMService service = service("http://127.0.0.1:1");
        CancellationException original = new CancellationException("transport cancelled");
        setField(service, "httpClient", new OkHttpClient.Builder().addInterceptor(chain -> { throw original; }).build());
        ResolvedLlmConfig config = config("http://127.0.0.1:1");
        for (String operation : new String[]{"chunks", "nativeChunks", "legacy", "models", "availability"}) {
            try {
                switch (operation) {
                    case "chunks": stream(service, config, false); break;
                    case "nativeChunks": stream(service, config, true); break;
                    case "legacy": service.streamChat("test", "identity", config); break;
                    case "models": service.getAvailableModels(); break;
                    default: service.isAvailable();
                }
                throw new AssertionError("Cancellation swallowed by " + operation);
            } catch (CancellationException e) {
                check(operation + " preserves original CancellationException without context", e == original);
            }
        }
    }

    private static void testTruncatedChat() throws Exception {
        for (String content : new String[]{"", "{\"complete\":true,\"missing\":[]}"}) {
            String body="{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":"+JSON.toJSONString(content)+"}}]}";
            try (DelayedServer server = new DelayedServer(200, body, false)) {
                server.release.countDown();
                try { service(server.url()).chat(MESSAGES,config(server.url()));throw new AssertionError("Truncated output accepted"); }
                catch(LLMService.OutputTruncatedException expected) { check("truncated output is explicit",true); }
            }
        }
    }

    private static void testNoContext() throws Exception {
        check("LLM normal tests have no context", RunCancellation.current() == null);
        try (DelayedServer server = new DelayedServer(200, CHAT, false)) {
            server.release.countDown();
            LLMService service = service(server.url());
            check("chat without context works", "ok".equals(service.chat(MESSAGES, config(server.url()))));
            check("native chat without context works", "ok".equals(service.chatNative(NATIVE_MESSAGES, config(server.url()), TOOLS, "auto").text));
        }
        try (DelayedServer server = new DelayedServer(200, STREAM, false)) {
            server.release.countDown();
            LLMService service = service(server.url());
            check("stream without context works", "first".equals(consume(stream(service, config(server.url()), false))));
            check("native stream without context works", "first".equals(consume(stream(service, config(server.url()), true))));
            Iterator<String> legacy = service.streamChat("test", "normal", config(server.url()));
            check("legacy stream without context works", "first".equals(legacy.next()) && "[DONE]".equals(legacy.next()) && !legacy.hasNext());
        }
        try (DelayedServer server = new DelayedServer(200, STREAM, false)) {
            server.release.countDown();
            RunCancellation run = new RunCancellation();
            run.bind();
            try {
                Iterator<String> legacy = service(server.url()).streamChat("test", "buffered", config(server.url()));
                run.cancel();
                expectCancellation("buffered legacy iterator observes cancellation", legacy::next);
            } finally {
                run.unbind();
            }
        }
    }
}
