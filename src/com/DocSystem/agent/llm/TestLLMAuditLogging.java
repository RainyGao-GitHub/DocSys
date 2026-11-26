package com.DocSystem.agent.llm;

import com.DocSystem.agent.audit.AuditLogSanitizer;
import com.DocSystem.agent.tool.ToolCall;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.WriterAppender;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Captures real LLMService log events while keeping HTTP errors and tool outputs intact. */
public class TestLLMAuditLogging {
    private static final String BODY = "LLM_PRIVATE_RESPONSE_BODY";
    private static final String KEY = "LLM_PRIVATE_CREDENTIAL";
    private static final String INPUT = "LLM_PRIVATE_USER_MESSAGE";
    private static final String RESULT = "LLM_PRIVATE_MODEL_ANSWER";
    private static final String ARGS = "not-json-LLM_PRIVATE_TOOL_ARGUMENTS";
    private static final String ERROR = "LLM_PRIVATE_EXCEPTION_MESSAGE";
    private static final String CAUSE = "LLM_PRIVATE_EXCEPTION_CAUSE";
    private static final String ENDPOINT = "LLM_PRIVATE_ENDPOINT";
    private static final String MODEL = "LLM_PRIVATE_MODEL";
    private static final String PROXY = "llm-private-proxy.invalid";
    private static final String IMAGE = "data:image/png;base64,TE9HX1BSSVZBVEVfSU1BR0U=";
    private static final List<Map<String, String>> MESSAGES = Collections.singletonList(
            Collections.singletonMap("content", INPUT));
    private static final List<Map<String, Object>> NATIVE_MESSAGES = Collections.singletonList(
            Collections.<String, Object>singletonMap("content", INPUT));
    private static final JSONArray TOOLS = JSON.parseArray(
            "[{\"type\":\"function\",\"function\":{\"name\":\"test_tool\",\"parameters\":{\"type\":\"object\"}}}]");
    private static int passed;

    public static void main(String[] args) throws Exception {
        Logger logger = Logger.getLogger(LLMService.class);
        Level previousLevel = logger.getLevel();
        boolean previousAdditivity = logger.getAdditivity();
        StringWriter captured = new StringWriter();
        WriterAppender appender = new WriterAppender(new PatternLayout("%p %c %m%n"), captured);
        logger.setLevel(Level.DEBUG);
        logger.setAdditivity(false);
        logger.addAppender(appender);
        try {
            testHttpErrors();
            testToolRejection();
            testMalformedArguments();
            testTransportExceptions();
            testStreamReadFailure();
            testBackupFailure();
            testErrorAdapters();
            testInitialization();

            String logs = captured.toString();
            for (String marker : Arrays.asList(
                    "LLM doChat returned status 503", "LLM chatNative returned status 503",
                    "LLM streaming returned status 503", "LLM native streaming returned status 503",
                    "LLM chatNative tools rejected: status=400", "LLM native streaming tools rejected (HTTP 400)",
                    "LLM native tool_call arguments not JSON",
                    "Failed to get models", "LLM availability check failed", "LLM streaming failed, propagating",
                    "LLM streaming (chunks) failed", "LLM native streaming failed", "LLM SSE stream read error",
                    "Backup LLM also failed", "LLM call failed", "LLM streaming failed:",
                    "Proxy for", "Could not set system proxy", "LLMService initialized", "LLM backup configured")) {
                check("actual logger executed: " + marker, logs.contains(marker));
            }
            for (String secret : Arrays.asList(BODY, KEY, INPUT, RESULT, ARGS, ERROR, CAUSE, ENDPOINT, MODEL, PROXY, IMAGE)) {
                check("captured log excludes private fixture " + Arrays.asList(BODY, KEY, INPUT, RESULT, ARGS, ERROR,
                        CAUSE, ENDPOINT, MODEL, PROXY, IMAGE).indexOf(secret), !logs.contains(secret));
            }
            check("response body is hashed without a plaintext prefix", logs.contains(AuditLogSanitizer.summary(errorBody())));
            check("malformed arguments are hashed without a plaintext prefix", logs.contains(AuditLogSanitizer.summary(ARGS)));
            check("exception type and code location remain available", logs.contains("java.lang.IllegalStateException at=")
                    && logs.contains("java.io.IOException at="));
            check("status length and retry diagnostics remain available", logs.contains("status=200, bodyLen=")
                    && logs.contains("status=400") && logs.contains("retrying once without tools"));
            check("transport timeout diagnostics remain available", logs.contains("chatTimeout=60s") && logs.contains("hasApiKey=true"));
            check("no raw Throwable cause dump is attached", !logs.contains("Caused by:"));
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previousLevel);
            logger.setAdditivity(previousAdditivity);
            appender.close();
        }
        System.out.println("TestLLMAuditLogging: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static LLMService service(String endpoint) throws Exception {
        LLMService service = new LLMService();
        setField(service, "endpoint", endpoint);
        setField(service, "defaultModel", MODEL);
        setField(service, "apiKey", KEY);
        setField(service, "maxTokens", 128);
        setField(service, "connectTimeout", 30);
        setField(service, "chatTimeout", 60);
        setField(service, "embeddingTimeout", 10);
        setField(service, "backupEndpoint", "");
        setField(service, "backupModel", "");
        setField(service, "openAiCompatible", true);
        setField(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build());
        return service;
    }

    private static ResolvedLlmConfig config(String endpoint) {
        return new ResolvedLlmConfig(endpoint, MODEL, KEY, "test");
    }

    private static String errorBody() {
        JSONObject error = new JSONObject();
        error.put("message", BODY);
        error.put("echo", INPUT);
        error.put("apiKey", KEY);
        error.put("image", IMAGE);
        return error.toJSONString();
    }

    private static void expectHttpError(Callable<?> action, String prefix) throws Exception {
        try {
            action.call();
            throw new AssertionError("HTTP error was swallowed");
        } catch (LlmHttpException error) {
            check("HTTP status reaches caller unchanged", error.getStatusCode() == 503);
            check("original error body reaches caller unchanged", (prefix + errorBody()).equals(error.getMessage()));
        }
    }

    private static void testHttpErrors() throws Exception {
        try (LocalReplies server = new LocalReplies(503, errorBody(), null)) {
            LLMService service = service(server.endpoint());
            ResolvedLlmConfig config = config(server.endpoint());
            expectHttpError(() -> service.chat(MESSAGES, config), "LLM returned HTTP 503: ");
            expectHttpError(() -> service.chatNative(NATIVE_MESSAGES, config, null, null), "LLM returned HTTP 503: ");
            expectHttpError(() -> service.streamChatChunks(MESSAGES, config), "LLM streaming returned HTTP 503: ");
            expectHttpError(() -> service.streamChatChunksNative(NATIVE_MESSAGES, config, null, null), "LLM streaming returned HTTP 503: ");
            check("all HTTP error paths reached the server", server.requests.get() == 4);
        }
    }

    private static void testToolRejection() throws Exception {
        String reply = "{\"choices\":[{\"message\":{\"content\":\"" + RESULT + "\"}}]}";
        try (LocalReplies server = new LocalReplies(400, errorBody(), reply)) {
            LlmTurnResult result = service(server.endpoint()).chatNative(NATIVE_MESSAGES, config(server.endpoint()), TOOLS, "auto");
            check("tools rejection still retries once", result.toolsRejected && server.requests.get() == 2);
            check("tools retry answer reaches caller unchanged", RESULT.equals(result.text));
        }
        String stream = "data: {\"choices\":[{\"delta\":{\"content\":\"" + RESULT + "\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
        try (LocalReplies server = new LocalReplies(400, errorBody(), stream)) {
            Iterator<StreamChunk> iterator = service(server.endpoint()).streamChatChunksNative(
                    NATIVE_MESSAGES, config(server.endpoint()), TOOLS, "auto");
            StringBuilder text = new StringBuilder();
            while (iterator.hasNext()) {
                StreamChunk chunk = iterator.next();
                if (chunk.isText()) text.append(chunk.content);
            }
            check("stream tools rejection still retries once", server.requests.get() == 2);
            check("stream retry answer reaches caller unchanged", RESULT.equals(text.toString()));
        }
    }

    private static JSONObject toolFragment() {
        JSONObject function = new JSONObject();
        function.put("name", "test_tool");
        function.put("arguments", ARGS);
        JSONObject call = new JSONObject();
        call.put("id", "call-1");
        call.put("index", 0);
        call.put("type", "function");
        call.put("function", function);
        return call;
    }

    private static void testMalformedArguments() throws Exception {
        JSONObject message = new JSONObject();
        message.put("tool_calls", Arrays.asList(toolFragment()));
        String before = message.toJSONString();
        boolean invalid = false;
        try { LLMService.parseNativeToolCalls(message); }
        catch (LLMService.InvalidToolCallException expected) { invalid = true; }
        check("malformed nonstream arguments are rejected instead of becoming empty arguments", invalid);
        check("logging does not alter native message", before.equals(message.toJSONString()));

        JSONObject delta = new JSONObject();
        delta.put("tool_calls", Arrays.asList(toolFragment()));
        JSONObject choice = new JSONObject();
        choice.put("delta", delta);
        JSONObject chunk = new JSONObject();
        chunk.put("choices", Arrays.asList(choice));
        String stream = "data: " + chunk.toJSONString() + "\n\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n";
        try (LocalReplies server = new LocalReplies(200, stream, null)) {
            Iterator<StreamChunk> iterator = service(server.endpoint()).streamChatChunksNative(
                    NATIVE_MESSAGES, config(server.endpoint()), TOOLS, "auto");
            List<ToolCall> streamed = new ArrayList<>();
            invalid = false;
            try {
                while (iterator.hasNext()) {
                    StreamChunk next = iterator.next();
                    if (next.isToolCall()) streamed.add(next.toolCall);
                }
            } catch (LLMService.InvalidToolCallException expected) { invalid = true; }
            check("malformed stream arguments never become executable calls", invalid && streamed.isEmpty());
        }
    }

    private static void testTransportExceptions() throws Exception {
        LLMService service = service("http://127.0.0.1:1/" + ENDPOINT + "/v1/proxy");
        IllegalStateException error = new IllegalStateException(ERROR, new IOException(CAUSE));
        setField(service, "httpClient", new OkHttpClient.Builder().addInterceptor(chain -> { throw error; }).build());
        ResolvedLlmConfig config = config("http://127.0.0.1:1/" + ENDPOINT + "/v1/proxy");
        List<Callable<?>> actions = Arrays.asList(
                () -> service.streamChat(INPUT, "session", config),
                () -> service.streamChatChunks(MESSAGES, config),
                () -> service.streamChatChunksNative(NATIVE_MESSAGES, config, TOOLS, "auto"));
        for (Callable<?> action : actions) {
            try {
                action.call();
                throw new AssertionError("Transport error was swallowed");
            } catch (RuntimeException thrown) {
                check("transport exception message to caller is unchanged", thrown.getMessage().contains(ERROR));
                check("transport exception and nested cause are preserved for caller", thrown.getCause() == error
                        && CAUSE.equals(thrown.getCause().getCause().getMessage()));
            }
        }
        check("model-list fallback remains unchanged", service.getAvailableModels().equals(Collections.singletonList(MODEL)));
        check("availability fallback remains unchanged", !service.isAvailable());
    }

    private static void testStreamReadFailure() throws Exception {
        LLMService service = service("http://127.0.0.1:1/v1/proxy");
        ResponseBody body = new ResponseBody() {
            final BufferedSource source = Okio.buffer(new Source() {
                @Override public long read(Buffer sink, long byteCount) throws IOException { throw new IOException(ERROR, new IOException(CAUSE)); }
                @Override public Timeout timeout() { return Timeout.NONE; }
                @Override public void close() { }
            });
            @Override public MediaType contentType() { return MediaType.parse("text/event-stream"); }
            @Override public long contentLength() { return -1; }
            @Override public BufferedSource source() { return source; }
        };
        setField(service, "httpClient", new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()).build());
        Iterator<StreamChunk> iterator = service.streamChatChunks(MESSAGES, config("http://127.0.0.1:1/v1/proxy"));
        StreamChunk ended = iterator.next();
        check("read error has a terminal chunk without provider completion", ended.isDone() && !ended.streamComplete && !iterator.hasNext());
    }

    private static void testBackupFailure() throws Exception {
        try (LocalReplies server = new LocalReplies(503, errorBody(), null)) {
            LLMService service = service(server.endpoint());
            setField(service, "hasBackup", true);
            setField(service, "backupEndpoint", server.endpoint());
            setField(service, "backupModel", MODEL);
            CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
            registry.circuitBreaker("llm").transitionToOpenState();
            setField(service, "circuitBreakerRegistry", registry);
            expectHttpError(() -> service.chat(INPUT, "backup-session", MODEL), "LLM returned HTTP 503: ");
        }
    }

    private static void testErrorAdapters() throws Exception {
        LLMService service = service("http://127.0.0.1:1/v1/proxy");
        IllegalStateException error = new IllegalStateException(ERROR, new IOException(CAUSE));
        Method normal = LLMService.class.getDeclaredMethod("handleLLMError", String.class, String.class, String.class, Exception.class);
        normal.setAccessible(true);
        check("legacy error adapter text is unchanged", "抱歉，AI 服务暂时不可用（IllegalStateException），请稍后重试。"
                .equals(normal.invoke(service, INPUT, "session", MODEL, error)));
        for (boolean withModel : new boolean[]{false, true}) {
            Method streaming = withModel
                    ? LLMService.class.getDeclaredMethod("handleStreamError", String.class, String.class, String.class, Exception.class)
                    : LLMService.class.getDeclaredMethod("handleStreamError", String.class, String.class, Exception.class);
            streaming.setAccessible(true);
            Iterator<?> result = (Iterator<?>) (withModel
                    ? streaming.invoke(service, INPUT, "session", MODEL, error)
                    : streaming.invoke(service, INPUT, "session", error));
            check("legacy stream error adapter text is unchanged", result.hasNext()
                    && "[ERROR] 抱歉，AI 服务暂时不可用（IllegalStateException），请稍后重试。".equals(result.next()) && !result.hasNext());
        }
    }

    private static void testInitialization() throws Exception {
        ProxySelector previous = ProxySelector.getDefault();
        try {
            ProxySelector.setDefault(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) {
                    return Collections.singletonList(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(PROXY, 1234)));
                }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
            });
            String endpoint = "http://user:" + KEY + "@127.0.0.1:1/" + ENDPOINT + "/v1/?credential=" + KEY;
            LLMService service = service(endpoint);
            setField(service, "backupEndpoint", endpoint);
            setField(service, "backupModel", MODEL);
            service.init();
            ProxySelector.setDefault(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) { throw new IllegalStateException(ERROR, new IOException(CAUSE)); }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
            });
            service(endpoint).init();
        } finally {
            ProxySelector.setDefault(previous);
        }
    }

    private static final class LocalReplies implements AutoCloseable {
        final AtomicInteger requests = new AtomicInteger();
        final HttpServer server;
        final ExecutorService executor = Executors.newCachedThreadPool();

        LocalReplies(int firstStatus, String firstBody, String retryBody) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try {
                    byte[] discard = new byte[4096];
                    while (exchange.getRequestBody().read(discard) != -1) { }
                    boolean retried = requests.incrementAndGet() > 1 && retryBody != null;
                    byte[] bytes = (retried ? retryBody : firstBody).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(retried ? 200 : firstStatus, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally {
                    exchange.close();
                }
            });
            server.start();
        }

        String endpoint() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + ENDPOINT + "/v1/proxy"; }
        @Override public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
