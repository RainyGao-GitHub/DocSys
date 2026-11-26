package com.DocSystem.agent.llm;

import com.DocSystem.agent.attachment.AgentAttachmentSupport;
import com.DocSystem.agent.attachment.AttachmentVision;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.OkHttpClient;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Captures actual local HTTP JSON and compares decoded image fields to uploaded bytes. */
public class TestVisionRequests {
    private static int passed;
    private static final JSONArray TOOLS = JSON.parseArray(
            "[{\"type\":\"function\",\"function\":{\"name\":\"test\",\"parameters\":{\"type\":\"object\"}}}]");

    public static void main(String[] args) throws Exception {
        String previousTmp = System.getProperty("java.io.tmpdir");
        Path environment = Files.createTempDirectory("docsys-vision-http-");
        System.setProperty("java.io.tmpdir", environment.toString());
        try (CaptureServer server = new CaptureServer()) {
            byte[] png = TestAttachmentVision.image("png", 0x884422);
            byte[] jpeg = TestAttachmentVision.image("jpeg", 0x223355);
            AgentAttachmentSupport.Item first = TestAttachmentVision.save("alice", "session", "first.png", png);
            AgentAttachmentSupport.Item second = TestAttachmentVision.save("alice", "session", "second.jpg", jpeg);
            LLMService service = service(server.url());
            for (boolean openAi : new boolean[]{true, false}) {
                for (String mode : new String[]{"chat", "native", "stream", "nativeStream"}) {
                    ResolvedLlmConfig vision = config(server.url(), openAi, true, "vision-" + mode);
                    AttachmentVision.Result built = AttachmentVision.buildUserMessage("compare these images", "alice", "session",
                            Arrays.asList(first, second), vision);
                    List<Map<String, Object>> messages = Arrays.asList(message("system", "system instructions"), built.userMessage);
                    String original = JSON.toJSONString(messages);
                    call(service, messages, vision, mode);
                    Captured captured = server.take();
                    verifyImageRequest(captured, vision, openAi, png, jpeg);
                    check(mode + " leaves input parts unchanged", original.equals(JSON.toJSONString(messages)));

                    ResolvedLlmConfig textModel = config(server.url(), openAi, false, "text-" + mode);
                    call(service, messages, textModel, mode);
                    Captured textRequest = server.take();
                    check(mode + " switches to text model", textModel.model.equals(textRequest.json.getString("model")));
                    assertNoBytes(mode + " does not send images to non-vision model", textRequest.json, png, jpeg);
                    JSONObject user = textRequest.json.getJSONArray("messages").getJSONObject(1);
                    check("non-vision request keeps question and explains omission", user.getString("content").contains("compare these images")
                            && user.getString("content").contains("当前接入未启用图片输入")
                            && !user.getString("content").contains("未声明视觉能力"));
                    check("capability gating never mutates reusable input", original.equals(JSON.toJSONString(messages)));
                }
            }
            testHistory(service, server, first, second, png, jpeg);
            testCompletionReviewImages(service, server, png, jpeg);
            testCurrentTurnMarker(service, server, first, png);
            testConcurrentModels(service, server, first, png, jpeg);
            testInvalidAndEmpty(service, server, png);
            testToolsRetry(service, server, first, png);
            testBackup(service, server, first, png);
            testEndpointPaths(service, server, first, png);
        } finally {
            System.setProperty("java.io.tmpdir", previousTmp);
            try (java.util.stream.Stream<Path> paths = Files.walk(environment)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
        System.out.println("TestVisionRequests: " + passed + " passed, 0 failed");
    }

    private static void testCompletionReviewImages(LLMService service, CaptureServer server, byte[] png, byte[] jpeg) throws Exception {
        JSONArray evidence = new JSONArray();
        for (byte[] image : new byte[][]{png, jpeg}) {
            com.DocSystem.agent.tool.ToolResult result = com.DocSystem.agent.tool.ToolResult.ok("Screenshot", JSON.parseObject("{page:1}"));
            result.imageDataUrl = "data:image/" + (image == png ? "png" : "jpeg") + ";base64," + Base64.getEncoder().encodeToString(image);
            evidence.add(com.DocSystem.agent.run.TaskCompletionReview.evidence(
                    new com.DocSystem.agent.tool.ToolCall("office_screenshot", new JSONObject(), ""), result));
        }
        server.review = true;
        for (boolean openAi : new boolean[]{true, false}) for (boolean enabled : new boolean[]{true, false}) {
            com.DocSystem.agent.core.AgentResponse response = com.DocSystem.agent.core.AgentResponse.ok("Screenshots checked");
            com.DocSystem.agent.run.TaskCompletionReview.apply(response, JSON.parseObject("{query:'Check both pages',steps:[]}"),
                    evidence, null, "alice", service, config(server.url(), openAi, enabled, "review"));
            Captured captured = server.take();
            check("completion review assembles a streamed verdict", captured.json.getBooleanValue("stream")
                    && "MODEL_REVIEWED".equals(((JSONObject)response.getMetadata().get("completionReview")).getString("status")));
            String body = captured.json.toJSONString();
            for (byte[] image : new byte[][]{png, jpeg})
                check("completion review image bytes reach actual HTTP " + openAi + " " + enabled,
                        body.contains(Base64.getEncoder().encodeToString(image)) == enabled);
            check("review image markers do not leak into HTTP", !body.contains(AttachmentVision.CURRENT_TURN) && !body.contains(AttachmentVision.TOOL_IMAGE));
            check("review image count matches outbound images", ((JSONObject)response.getMetadata().get("completionReview")).getIntValue("toolImageCount") == (enabled ? 2 : 0));
        }
        server.review = false;
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static LLMService service(String endpoint) throws Exception {
        LLMService service = new LLMService();
        setField(service, "endpoint", endpoint + "/v1");
        setField(service, "defaultModel", "default-text");
        setField(service, "apiKey", "");
        setField(service, "maxTokens", 128);
        setField(service, "temperature", 0.2);
        setField(service, "hasBackup", false);
        setField(service, "backupModel", "backup-text");
        setField(service, "backupEndpoint", endpoint + "/backup/v1");
        setField(service, "httpClient", new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build());
        return service;
    }

    private static ResolvedLlmConfig config(String base, boolean openAi, boolean vision, String model) {
        return new ResolvedLlmConfig(base + (openAi ? "/v1" : ""), model, "", model, vision, 256);
    }

    private static Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    private static void call(LLMService service, List<Map<String, Object>> messages, ResolvedLlmConfig resolved,
            String mode) throws Exception {
        if ("chat".equals(mode)) {
            check("non-stream chat response", "ok".equals(service.chat(messages, resolved)));
        } else if ("native".equals(mode)) {
            check("native chat response", "ok".equals(service.chatNative(messages, resolved, TOOLS, "auto").text));
        } else {
            Iterator<StreamChunk> iterator = "stream".equals(mode) ? service.streamChatChunks(messages, resolved)
                    : service.streamChatChunksNative(messages, resolved, TOOLS, "auto");
            StringBuilder text = new StringBuilder();
            boolean done = false;
            while (iterator.hasNext()) {
                StreamChunk chunk = iterator.next();
                if (chunk.isText()) text.append(chunk.content);
                if (chunk.isDone()) done = true;
            }
            check("stream response completed", done && "ok".equals(text.toString()));
        }
    }

    private static void verifyImageRequest(Captured captured, ResolvedLlmConfig config, boolean openAi,
            byte[]... images) {
        check("current-turn marker is absent from HTTP JSON", !captured.json.toJSONString().contains(AttachmentVision.CURRENT_TURN));
        check("request path matches protocol", (openAi ? "/v1/chat/completions" : "/api/chat").equals(captured.path));
        check("selected model and max tokens reach server", config.model.equals(captured.json.getString("model"))
                && captured.json.getIntValue("max_tokens") == 256);
        check("no cookie is sent to model", captured.cookie == null);
        JSONObject user = captured.json.getJSONArray("messages").getJSONObject(1);
        check("user text retained on wire", JSON.toJSONString(user.get("content")).contains("compare these images"));
        if (openAi) {
            check("OpenAI content is a parts array", user.get("content") instanceof JSONArray && !user.containsKey("images"));
            JSONArray parts = user.getJSONArray("content");
            check("all OpenAI images present", parts.size() == images.length + 1);
            for (int i = 0; i < images.length; i++) {
                JSONObject part = parts.getJSONObject(i + 1);
                String url = part.getJSONObject("image_url").getString("url");
                check("OpenAI inline image type " + i, "image_url".equals(part.getString("type")) && url.startsWith("data:image/"));
                check("OpenAI byte-for-byte uploaded image " + i,
                        Arrays.equals(images[i], Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1))));
            }
        } else {
            check("Ollama content is text and images is a sibling array", user.get("content") instanceof String
                    && user.get("images") instanceof JSONArray);
            check("all Ollama images present", user.getJSONArray("images").size() == images.length);
            for (int i = 0; i < images.length; i++) {
                String encoded = user.getJSONArray("images").getString(i);
                check("Ollama byte-for-byte base64 without data prefix " + i,
                        !encoded.startsWith("data:") && Arrays.equals(images[i], Base64.getDecoder().decode(encoded)));
            }
        }
    }

    private static void assertNoBytes(String name, JSONObject json, byte[]... images) {
        String serialized = json.toJSONString();
        boolean absent = !serialized.contains("image_url") && !serialized.contains("\"images\"") && !serialized.contains("data:image/");
        for (byte[] image : images) absent &= !serialized.contains(Base64.getEncoder().encodeToString(image));
        check(name, absent);
    }

    private static void testHistory(LLMService service, CaptureServer server, AgentAttachmentSupport.Item first,
            AgentAttachmentSupport.Item second, byte[] png, byte[] jpeg) throws Exception {
        ResolvedLlmConfig config = config(server.url(), true, true, "history");
        Map<String, Object> old = AttachmentVision.buildUserMessage("old question", "alice", "session", Arrays.asList(first), config).userMessage;
        old.remove(AttachmentVision.CURRENT_TURN);
        Map<String, Object> current = AttachmentVision.buildUserMessage("current question", "alice", "session", Arrays.asList(second), config).userMessage;
        List<Map<String, Object>> messages = Arrays.asList(old, message("assistant", "old answer"), current);
        call(service, messages, config, "native");
        JSONObject request = server.take().json;
        JSONObject history = request.getJSONArray("messages").getJSONObject(0);
        check("historical user image becomes text metadata", history.get("content") instanceof String
                && history.getString("content").contains("first.png"));
        check("historical image bytes never sent again", !request.toJSONString().contains(Base64.getEncoder().encodeToString(png)));
        check("current image bytes remain", request.toJSONString().contains(Base64.getEncoder().encodeToString(jpeg)));
        check("history conversion does not mutate input", old.get("content") instanceof List);
        call(service, Arrays.asList(old, message("assistant", "answer"), message("user", "new turn without files")), config, "stream");
        assertNoBytes("new user turn without attachments sends no historical image", server.take().json, png, jpeg);
        List<Map<String, Object>> toolTurn = Arrays.asList(current, message("assistant", "using a tool"), message("tool", "tool result"));
        call(service, toolTurn, config, "nativeStream");
        check("tool continuation retains current user image", server.take().json.toJSONString().contains(Base64.getEncoder().encodeToString(jpeg)));
    }

    private static void testCurrentTurnMarker(LLMService service, CaptureServer server,
            AgentAttachmentSupport.Item first, byte[] png) throws Exception {
        for (boolean openAi : new boolean[]{true, false}) {
            ResolvedLlmConfig config = config(server.url(), openAi, true, "marked-current-turn");
            Map<String, Object> current = AttachmentVision.buildUserMessage("inspect current image", "alice", "session",
                    Arrays.asList(first), config).userMessage;
            List<Map<String, Object>> internalMessages = Arrays.asList(
                    message("user", "[SYSTEM] Empty answer; provide a conclusion."),
                    message("user", "[TOOL_RESULT tool=list_repos] one repo [/TOOL_RESULT]"),
                    message("tool", "native tool result"),
                    message("user", "[SYSTEM] Budget exhausted; summarize existing evidence."),
                    message("user", "[TOOL_RESULT_SUMMARY] compressed tool evidence"));
            for (String mode : new String[]{"chat", "native", "stream", "nativeStream"}) {
                for (Map<String, Object> internal : internalMessages) {
                    List<Map<String, Object>> messages = Arrays.asList(current, message("assistant", "working"), internal);
                    String original = JSON.toJSONString(messages);
                    call(service, messages, config, mode);
                    JSONObject wire = server.take().json;
                    JSONObject user = wire.getJSONArray("messages").getJSONObject(0);
                    String encoded;
                    if (openAi) {
                        String url = user.getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url");
                        encoded = url.substring(url.indexOf(',') + 1);
                    } else {
                        encoded = user.getJSONArray("images").getString(0);
                    }
                    check(mode + " keeps bytes through internal " + internal.get("role") + " (openAi=" + openAi + ")",
                            Arrays.equals(png, Base64.getDecoder().decode(encoded)));
                    check("wire removes internal current-turn marker", !wire.toJSONString().contains(AttachmentVision.CURRENT_TURN));
                    check("serialization retains in-memory marker for later loop turns", original.equals(JSON.toJSONString(messages)));
                }
            }

            String storedText = AttachmentVision.textOnlyContent(current.get("content"));
            Map<String, Object> history = message("user", storedText);
            Map<String, Object> next = AttachmentVision.buildUserMessage("next request without attachments", "alice", "session",
                    Collections.emptyList(), config).userMessage;
            call(service, Arrays.asList(history, message("assistant", "previous answer"), next), config, "nativeStream");
            JSONObject nextRequest = server.take().json;
            assertNoBytes("next request with persisted text history never resends old image", nextRequest, png);
            check("next request preserves image metadata", nextRequest.toJSONString().contains("first.png"));
            check("next request wire contains no marker", !nextRequest.toJSONString().contains(AttachmentVision.CURRENT_TURN));

            // A new builder output supersedes an older marked message even if kept in memory.
            call(service, Arrays.asList(current, message("assistant", "answer"), next), config, "chat");
            assertNoBytes("new marked text turn supersedes old marked image", server.take().json, png);

            Map<String, Object> legacyImage = new LinkedHashMap<>(current);
            legacyImage.remove(AttachmentVision.CURRENT_TURN);
            call(service, Arrays.asList(legacyImage), config, "chat");
            check("unmarked public API still supports the last user image", server.take().json.toJSONString().contains(Base64.getEncoder().encodeToString(png)));
            call(service, Arrays.asList(legacyImage, message("user", "next unmarked user")), config, "stream");
            assertNoBytes("unmarked public API strips earlier user images", server.take().json, png);

            // String values copied by legacy transcripts must not reactivate a marker.
            legacyImage.put(AttachmentVision.CURRENT_TURN, "true");
            call(service, Arrays.asList(legacyImage, message("user", "another request")), config, "native");
            assertNoBytes("stringified history marker cannot reactivate an image", server.take().json, png);
        }
    }

    private static void testConcurrentModels(LLMService service, CaptureServer server, AgentAttachmentSupport.Item first,
            byte[] png, byte[] jpeg) throws Exception {
        ResolvedLlmConfig aliceConfig = config(server.url(), true, true, "alice-vision");
        ResolvedLlmConfig bobConfig = config(server.url(), false, false, "bob-text");
        AgentAttachmentSupport.Item bob = TestAttachmentVision.save("bob", "session", "bob.jpg", jpeg);
        Map<String, Object> alice = AttachmentVision.buildUserMessage("alice", "alice", "session", Arrays.asList(first), aliceConfig).userMessage;
        Map<String, Object> bobMessage = AttachmentVision.buildUserMessage("bob", "bob", "session", Arrays.asList(bob), bobConfig).userMessage;
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<String> one = workers.submit(() -> service.chat(Arrays.asList(alice), aliceConfig));
            Future<String> two = workers.submit(() -> service.chat(Arrays.asList(bobMessage), bobConfig));
            check("concurrent model requests complete", "ok".equals(one.get(5, TimeUnit.SECONDS)) && "ok".equals(two.get(5, TimeUnit.SECONDS)));
            for (int i = 0; i < 2; i++) {
                JSONObject captured = server.take().json;
                if ("alice-vision".equals(captured.getString("model"))) {
                    check("alice request contains only alice image", captured.toJSONString().contains(Base64.getEncoder().encodeToString(png))
                            && !captured.toJSONString().contains(Base64.getEncoder().encodeToString(jpeg)));
                } else {
                    check("other concurrent model remains bob-text", "bob-text".equals(captured.getString("model")));
                    assertNoBytes("other concurrent model has no image bytes", captured, png, jpeg);
                }
            }
        } finally {
            workers.shutdownNow();
        }
    }

    private static void testInvalidAndEmpty(LLMService service, CaptureServer server, byte[] png) throws Exception {
        ResolvedLlmConfig config = config(server.url(), true, true, "invalid-input");
        AgentAttachmentSupport.Item bad = TestAttachmentVision.save("alice", "session", "bad.png", new byte[]{1, 2, 3});
        for (List<AgentAttachmentSupport.Item> files : Arrays.asList(Collections.<AgentAttachmentSupport.Item>emptyList(), Arrays.asList(bad))) {
            AttachmentVision.Result result = AttachmentVision.buildUserMessage("text remains", "alice", "session", files, config);
            call(service, Arrays.asList(result.userMessage), config, "chat");
            JSONObject captured = server.take().json;
            assertNoBytes("empty or invalid images send text only", captured, png);
            check("text retained for empty or invalid images", captured.getJSONArray("messages").getJSONObject(0).getString("content").contains("text remains"));
        }
        Map<String, Object> remote = message("user", "");
        remote.put("content", JSON.parseArray("[{\"type\":\"image_url\",\"image_url\":{\"url\":\"http://localhost/private?cookie=secret\"}}]"));
        int before = server.count.get();
        try {
            service.chat(Arrays.asList(remote), config);
            throw new AssertionError("Remote image URL accepted");
        } catch (IllegalArgumentException expected) {
            check("cookie-bearing file URL rejected before HTTP", server.count.get() == before);
        }
    }

    private static void testToolsRetry(LLMService service, CaptureServer server,
            AgentAttachmentSupport.Item first, byte[] png) throws Exception {
        ResolvedLlmConfig config = config(server.url(), true, true, "tools-retry");
        Map<String, Object> user = AttachmentVision.buildUserMessage("retry tools", "alice", "session", Arrays.asList(first), config).userMessage;
        for (String mode : new String[]{"native", "nativeStream"}) {
            server.rejectTools = true;
            call(service, Arrays.asList(user), config, mode);
            JSONObject initial = server.take().json;
            JSONObject retried = server.take().json;
            check("existing tools-only retry preserves image parts", initial.containsKey("tools") && !retried.containsKey("tools")
                    && retried.toJSONString().contains(Base64.getEncoder().encodeToString(png)));
            server.rejectTools = false;
        }
    }

    private static void testBackup(LLMService service, CaptureServer server,
            AgentAttachmentSupport.Item first, byte[] png) throws Exception {
        ResolvedLlmConfig config = config(server.url(), true, true, "primary-vision");
        Map<String, Object> user = AttachmentVision.buildUserMessage("keep question", "alice", "session", Arrays.asList(first), config).userMessage;
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("llm").transitionToOpenState();
        setField(service, "hasBackup", true);
        setField(service, "circuitBreakerRegistry", registry);
        try {
            for (String mode : new String[]{"chat", "native", "stream", "nativeStream"}) {
                call(service, Arrays.asList(user), config, mode);
                Captured request = server.take();
                check("backup model selected without inherited vision capability", "backup-text".equals(request.json.getString("model")));
                assertNoBytes("primary images never leak to backup", request.json, png);
                check("backup keeps question and explicit text-only notice", request.json.toJSONString().contains("keep question")
                        && request.json.toJSONString().contains("当前接入未启用图片输入"));
            }
        } finally {
            setField(service, "hasBackup", false);
            setField(service, "circuitBreakerRegistry", null);
        }
    }

    private static void testEndpointPaths(LLMService service, CaptureServer server,
            AgentAttachmentSupport.Item first, byte[] png) throws Exception {
        for (String suffix : new String[]{"/v1", "/v1/", "/v1/chat/completions", "/v1/proxy", "/api/chat"}) {
            ResolvedLlmConfig config = new ResolvedLlmConfig(server.url() + suffix, "path", "", "path", true);
            Map<String, Object> user = AttachmentVision.buildUserMessage("path", "alice", "session", Arrays.asList(first), config).userMessage;
            call(service, Arrays.asList(user), config, "chat");
            Captured request = server.take();
            String expected = "/v1/proxy".equals(suffix) ? "/v1/proxy/v1/chat/completions"
                    : "/api/chat".equals(suffix) ? "/api/chat" : "/v1/chat/completions";
            check("image protocol endpoint normalized: " + suffix, expected.equals(request.path));
            check("normalized endpoint still receives image", request.json.toJSONString().contains(Base64.getEncoder().encodeToString(png)));
        }
    }

    private static final class Captured {
        final String path;
        final JSONObject json;
        final String cookie;
        Captured(String path, JSONObject json, String cookie) {
            this.path = path;
            this.json = json;
            this.cookie = cookie;
        }
    }

    private static final class CaptureServer implements AutoCloseable {
        final AtomicInteger count = new AtomicInteger();
        volatile boolean rejectTools;
        volatile boolean review;
        private final BlockingQueue<Captured> requests = new LinkedBlockingQueue<>();
        private final ExecutorService handlers = Executors.newCachedThreadPool();
        private final HttpServer server;

        CaptureServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(handlers);
            server.createContext("/", exchange -> {
                try {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int size;
                    while ((size = exchange.getRequestBody().read(buffer)) != -1) body.write(buffer, 0, size);
                    JSONObject json = JSON.parseObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                    String path = exchange.getRequestURI().getPath();
                    count.incrementAndGet();
                    requests.add(new Captured(path, json, exchange.getRequestHeaders().getFirst("Cookie")));
                    boolean ollama = path.endsWith("/api/chat");
                    int status = rejectTools && json.containsKey("tools") ? 400 : 200;
                    String reply;
                    if (status == 400) reply = "{\"error\":\"tools unsupported\"}";
                    else if (review && json.getBooleanValue("stream")) {
                        String first = JSON.toJSONString("{\"complete\":true,");
                        String last = JSON.toJSONString("\"missing\":[]}");
                        reply = ollama ? "{\"message\":{\"reasoning\":\"working\",\"content\":" + first + "},\"done\":false}\n"
                                + "{\"message\":{\"content\":" + last + "},\"done\":true}\n"
                                : "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"working\",\"content\":" + first + "}}]}\n\n"
                                + "data: {\"choices\":[{\"delta\":{\"content\":" + last + "},\"finish_reason\":\"stop\"}]}\n\n";
                    } else if (json.getBooleanValue("stream")) {
                        reply = ollama ? "{\"message\":{\"content\":\"ok\"},\"done\":false}\n{\"done\":true}\n"
                                : "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"
                                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
                    } else {
                        reply = ollama ? "{\"message\":{\"content\":\"ok\"}}"
                                : "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}";
                    }
                    byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally {
                    exchange.close();
                }
            });
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        Captured take() throws Exception {
            Captured request = requests.poll(5, TimeUnit.SECONDS);
            if (request == null) throw new AssertionError("Missing captured HTTP request");
            return request;
        }
        @Override public void close() {
            server.stop(0);
            handlers.shutdownNow();
        }
    }
}
