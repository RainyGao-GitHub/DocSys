package com.DocSystem.agent.llm;

import com.DocSystem.agent.monitoring.AgentMetrics;
import com.DocSystem.agent.run.RunCancellation;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;

/** Actual local HTTP attempts, including response headers before a delayed stream body. */
public class TestLLMMetrics {
    private static int passed;
    private static final List<Map<String, String>> MESSAGES = Collections.singletonList(Collections.singletonMap("content", "test"));
    private static final List<Map<String, Object>> NATIVE = Collections.singletonList(Collections.<String, Object>singletonMap("content", "test"));
    private static final JSONArray TOOLS = JSON.parseArray("[{\"type\":\"function\",\"function\":{\"name\":\"test\",\"parameters\":{\"type\":\"object\"}}}]");

    public static void main(String[] args) throws Exception {
        testEveryHttpEntry();
        testHttpFailureAndRetry();
        testTransportFailure();
        testCancellation();
        testHeadersTiming(false);
        testHeadersTiming(true);
        System.out.println("TestLLMMetrics: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }

    private static LLMService service(String endpoint, AgentMetrics metrics) throws Exception {
        LLMService service = new LLMService();
        set(service, "endpoint", endpoint);
        set(service, "defaultModel", "PRIVATE_MODEL");
        set(service, "apiKey", "PRIVATE_API_KEY");
        set(service, "maxTokens", 128);
        set(service, "openAiCompatible", true);
        set(service, "backupEndpoint", "");
        set(service, "backupModel", "");
        set(service, "agentMetrics", metrics);
        set(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).readTimeout(5, TimeUnit.SECONDS).build());
        return service;
    }

    private static ResolvedLlmConfig config(String endpoint) {
        return new ResolvedLlmConfig(endpoint, "PRIVATE_SELECTED_MODEL", "PRIVATE_SELECTED_KEY", "selected");
    }

    private static long count(SimpleMeterRegistry registry, String outcome) {
        Timer timer = registry.find("llm.request").tag("outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    private static long total(SimpleMeterRegistry registry) {
        long count = 0;
        for (Timer timer : registry.find("llm.request").timers()) count += timer.count();
        return count;
    }

    private static void invoke(LLMService service, ResolvedLlmConfig config, String entry) throws Exception {
        if ("chat".equals(entry)) {
            check("chat result remains unchanged", "ok".equals(service.chat(MESSAGES, config)));
        } else if ("native".equals(entry)) {
            check("native result remains unchanged", "ok".equals(service.chatNative(NATIVE, config, TOOLS, "auto").text));
        } else if ("legacy".equals(entry)) {
            Iterator<String> stream = service.streamChat("test", "PRIVATE_SESSION", config);
            check("legacy stream has output", stream.hasNext());
            while (stream.hasNext()) stream.next();
        } else if ("models".equals(entry)) {
            check("models result remains unchanged", service.getAvailableModels().equals(Collections.singletonList("local-model")));
        } else if ("availability".equals(entry)) {
            check("availability result remains unchanged", service.isAvailable());
        } else {
            Iterator<StreamChunk> stream = "stream".equals(entry) ? service.streamChatChunks(MESSAGES, config)
                    : service.streamChatChunksNative(NATIVE, config, TOOLS, "auto");
            boolean done = false;
            while (stream.hasNext()) if (stream.next().isDone()) done = true;
            check("stream completes normally", done);
        }
    }

    private static void testEveryHttpEntry() throws Exception {
        try (TestRegistry registry = new TestRegistry(); LocalHttp server = new LocalHttp()) {
            AgentMetrics metrics = new AgentMetrics(registry);
            LLMService service = service(server.endpoint(), metrics);
            for (String entry : Arrays.asList("chat", "native", "legacy", "models", "availability", "stream", "nativeStream")) {
                long before = total(registry);
                int requests = server.requests.get();
                invoke(service, config(server.endpoint()), entry);
                check(entry + " records one actual HTTP attempt", total(registry) == before + 1 && server.requests.get() == requests + 1);
                check(entry + " records HTTP success", count(registry, "success") == before + 1);
            }
            Timer timer = registry.get("llm.request").tag("outcome", "success").timer();
            check("real HTTP timer has positive elapsed time", timer.totalTime(TimeUnit.NANOSECONDS) > 0 && timer.max(TimeUnit.NANOSECONDS) > 0);
            String snapshot = JSON.toJSONString(metrics.snapshot());
            check("model endpoint key and session are absent from metrics", !snapshot.contains("PRIVATE") && !snapshot.contains("127.0.0.1")
                    && !snapshot.contains("model") && !snapshot.contains("endpoint") && !snapshot.contains("session"));
            LLMService noMetrics = service(server.endpoint(), null);
            check("non-injected service retains normal behavior", "ok".equals(noMetrics.chat(MESSAGES, config(server.endpoint()))));
        }
    }

    private static void testHttpFailureAndRetry() throws Exception {
        try (TestRegistry registry = new TestRegistry(); LocalHttp server = new LocalHttp()) {
            LLMService service = service(server.endpoint(), new AgentMetrics(registry));
            server.status = 503;
            for (String entry : Arrays.asList("chat", "native", "stream", "nativeStream")) {
                long before = total(registry);
                try {
                    invoke(service, config(server.endpoint()), entry);
                    throw new AssertionError("Expected HTTP failure");
                } catch (LlmHttpException expected) {
                    check("HTTP exception status and body retained", expected.getStatusCode() == 503 && expected.getMessage().contains("PRIVATE_ERROR_BODY"));
                }
                check(entry + " records HTTP error once", total(registry) == before + 1 && count(registry, "http_error") == before + 1);
            }
            server.status = 200;
            server.rejectTools = true;
            for (String entry : Arrays.asList("native", "nativeStream")) {
                long before = total(registry), errors = count(registry, "http_error"), successes = count(registry, "success");
                int requests = server.requests.get();
                invoke(service, config(server.endpoint()), entry);
                check("each tools retry HTTP attempt has its own sample", total(registry) == before + 2 && server.requests.get() == requests + 2
                        && count(registry, "http_error") == errors + 1 && count(registry, "success") == successes + 1);
            }
        }
    }

    private static void testTransportFailure() throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0)) { port = closed.getLocalPort(); }
        try (TestRegistry registry = new TestRegistry()) {
            String endpoint = "http://127.0.0.1:" + port + "/v1/proxy";
            LLMService service = service(endpoint, new AgentMetrics(registry));
            try { service.chat(MESSAGES, config(endpoint)); throw new AssertionError("Expected connection failure"); }
            catch (IOException expected) { check("connection failure remains an IOException", true); }
            check("connection failure is counted separately from HTTP status", count(registry, "io_error") == 1 && total(registry) == 1);
        }
        try (TestRegistry registry = new TestRegistry(); LocalHttp server = new LocalHttp()) {
            LLMService service = service(server.endpoint(), new AgentMetrics(registry));
            server.delayHeaders = true;
            set(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).readTimeout(100, TimeUnit.MILLISECONDS).build());
            try { service.chat(MESSAGES, config(server.endpoint())); throw new AssertionError("Expected read timeout"); }
            catch (IOException expected) { check("response-header timeout remains an IOException", true); }
            check("header timeout records I/O failure", count(registry, "io_error") == 1 && total(registry) == 1);
        }
    }

    private static void testCancellation() throws Exception {
        try (TestRegistry registry = new TestRegistry(); LocalHttp server = new LocalHttp()) {
            LLMService service = service(server.endpoint(), new AgentMetrics(registry));
            server.delayHeaders = true;
            ExecutorService worker = Executors.newSingleThreadExecutor();
            RunCancellation run = new RunCancellation();
            try {
                Future<?> request = worker.submit(() -> {
                    run.bind();
                    try { return service.chat(MESSAGES, config(server.endpoint())); }
                    finally { run.unbind(); }
                });
                check("server receives the cancellable request", server.entered.await(2, TimeUnit.SECONDS));
                run.cancel();
                try { request.get(2, TimeUnit.SECONDS); throw new AssertionError("Cancellation swallowed"); }
                catch (ExecutionException expected) { check("request cancellation remains CancellationException", expected.getCause() instanceof CancellationException); }
                check("blocked HTTP cancellation records one cancelled attempt", count(registry, "cancelled") == 1 && total(registry) == 1);
            } finally { run.cancel(); worker.shutdownNow(); }
            RunCancellation cancelled = new RunCancellation();
            cancelled.cancel(); cancelled.bind();
            int requests = server.requests.get();
            try {
                try { service.chat(MESSAGES, config(server.endpoint())); throw new AssertionError("Pre-cancel started request"); }
                catch (CancellationException expected) { check("pre-cancelled call is not an HTTP attempt", server.requests.get() == requests && total(registry) == 1); }
            } finally { cancelled.unbind(); }
        }
    }

    private static void testHeadersTiming(boolean cancelBody) throws Exception {
        try (TestRegistry registry = new TestRegistry(); LocalHttp server = new LocalHttp()) {
            server.delayBody = true;
            LLMService service = service(server.endpoint(), new AgentMetrics(registry));
            RunCancellation run = new RunCancellation();
            run.bind();
            try {
                Iterator<StreamChunk> stream = service.streamChatChunks(MESSAGES, config(server.endpoint()));
                check("request sample is recorded before stream body completes", count(registry, "success") == 1 && server.release.getCount() == 1);
                Timer timer = registry.get("llm.request").tag("outcome", "success").timer();
                double measured = timer.totalTime(TimeUnit.NANOSECONDS);
                ExecutorService worker = Executors.newSingleThreadExecutor();
                try {
                    CountDownLatch reading = new CountDownLatch(1);
                    Future<Boolean> first = worker.submit(() -> { reading.countDown(); return stream.hasNext(); });
                    check("stream body read is started", reading.await(1, TimeUnit.SECONDS));
                    Thread.sleep(150);
                    check("HTTP headers do not imply first token or full generation", !first.isDone());
                    if (cancelBody) {
                        run.cancel();
                        try { first.get(2, TimeUnit.SECONDS); throw new AssertionError("Body cancellation swallowed"); }
                        catch (ExecutionException expected) { check("body cancellation still propagates", expected.getCause() instanceof CancellationException); }
                    } else {
                        server.release.countDown();
                        check("body can continue after request timer finishes", first.get(2, TimeUnit.SECONDS));
                        while (stream.hasNext()) stream.next();
                    }
                    check("body wait or cancellation does not alter header timing", measured == timer.totalTime(TimeUnit.NANOSECONDS)
                            && count(registry, "success") == 1 && total(registry) == 1);
                } finally { worker.shutdownNow(); }
            } finally { run.unbind(); }
        }
    }

    private static final class LocalHttp implements AutoCloseable {
        final AtomicInteger requests = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ExecutorService handlers = Executors.newCachedThreadPool();
        final HttpServer server;
        volatile int status = 200;
        volatile boolean rejectTools;
        volatile boolean delayHeaders;
        volatile boolean delayBody;

        LocalHttp() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(handlers);
            server.createContext("/", exchange -> {
                try {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = exchange.getRequestBody().read(buffer)) != -1) body.write(buffer, 0, n);
                    JSONObject payload = body.size() == 0 ? new JSONObject() : JSON.parseObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                    requests.incrementAndGet(); entered.countDown();
                    if (delayHeaders && !release.await(5, TimeUnit.SECONDS)) return;
                    int code = rejectTools && payload.containsKey("tools") ? 400 : status;
                    String output;
                    if (code != 200) output = "{\"error\":\"PRIVATE_ERROR_BODY\"}";
                    else if (exchange.getRequestURI().getPath().endsWith("/models")) output = "{\"data\":[{\"id\":\"local-model\"}]}";
                    else if (payload.getBooleanValue("stream")) output = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"
                            + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
                    else output = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}";
                    byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(code, 0);
                    if (delayBody) {
                        // A blank SSE line flushes headers without delivering a token.
                        exchange.getResponseBody().write('\n'); exchange.getResponseBody().flush();
                        if (!release.await(5, TimeUnit.SECONDS)) return;
                    }
                    exchange.getResponseBody().write(bytes);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException cancelled) {
                    // Cancellation and header timeout close the socket before the delayed reply.
                } finally { exchange.close(); }
            });
            server.start();
        }
        String endpoint() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/proxy"; }
        @Override public void close() { release.countDown(); server.stop(0); handlers.shutdownNow(); }
    }
    /** Micrometer 1.5 exposes close() without implementing AutoCloseable. */
    private static final class TestRegistry extends SimpleMeterRegistry implements AutoCloseable { }

}
