package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.llm.StreamChunk;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercise real HTTP decoding plus the loop: malformed/truncated requests must cause zero writes. */
public class TestToolUseLoopCallSafety {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        for (boolean stream : new boolean[]{false, true}) {
            testTruncated(stream, "{}", false);
            testTruncated(stream, "{\"vid\":", false);
            testTruncated(stream, "{}", true);
            testMalformedBatch(stream);
            testFallbackHasSchemas(stream);
            testNoArgumentWriteCannotHideMalformedJson(stream);
        }
        testStreamingEof();
        testTruncatedNativeChunkRetainsFlag();
        testStrictArgumentParsing();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean value) {
        System.out.println((value ? "[PASS] " : "[FAIL] ") + name);
        if (value) passed++; else failed++;
    }

    private static LLMService service() throws Exception {
        LLMService service = new LLMService();
        Field client = LLMService.class.getDeclaredField("httpClient"); client.setAccessible(true);
        client.set(service, new OkHttpClient());
        return service;
    }

    private static ToolRegistry registry(AtomicInteger writes) {
        ToolRegistry registry = new ToolRegistry();
        JSONObject schema = JSON.parseObject("{\"type\":\"object\",\"properties\":{\"unique_schema_field\":{\"type\":\"string\"}}}");
        registry.register(ToolDefinition.builder("write_probe", "write with an optional parameter", args -> {
            writes.incrementAndGet(); return ToolResult.ok("Write applied");
        }).parameters(schema).isWrite(true).build());
        return registry;
    }

    private interface Reply { String body(int request, JSONObject received); }

    private static final class Endpoint implements AutoCloseable {
        final HttpServer server;
        final List<JSONObject> received = new ArrayList<>();
        final boolean stream;
        final boolean rejectFirst;
        Endpoint(boolean stream, boolean rejectFirst, Reply reply) throws Exception {
            this.stream = stream; this.rejectFirst = rejectFirst;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                try {
                    ByteArrayOutputStream input = new ByteArrayOutputStream();
                    InputStream body = exchange.getRequestBody();
                    byte[] buffer = new byte[4096]; int length;
                    while ((length = body.read(buffer)) != -1) input.write(buffer, 0, length);
                    JSONObject request = JSON.parseObject(new String(input.toByteArray(), StandardCharsets.UTF_8));
                    received.add(request);
                    int n = received.size();
                    boolean rejected = rejectFirst && n == 1;
                    String response = rejected ? "{\"error\":\"native tools unsupported\"}" : reply.body(n, request);
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", !rejected && stream ? "text/event-stream" : "application/json");
                    exchange.sendResponseHeaders(rejected ? 400 : 200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally { exchange.close(); }
            });
            server.start();
        }
        ResolvedLlmConfig config() { return new ResolvedLlmConfig("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "probe", null, "test"); }
        ToolUseResult run(AtomicInteger writes) throws Exception {
            ToolUseLoop loop = stream ? ToolUseLoop.forLlmServiceStreamingNative(service(), registry(writes), config(), false, "auto")
                    : ToolUseLoop.forLlmServiceNative(service(), registry(writes), config(), false, "auto");
            return stream ? loop.runStreaming("Perform the write", null, new ToolUseLoop.StreamSink(){}) : loop.run("Perform the write");
        }
        public void close() { server.stop(0); }
    }

    private static JSONObject invocation(String id, String raw) {
        JSONObject function = new JSONObject(); function.put("name", "write_probe"); function.put("arguments", raw);
        JSONObject call = new JSONObject(); call.put("id", id); call.put("type", "function"); call.put("function", function);
        return call;
    }

    private static String response(boolean stream, String text, String finish, JSONObject... calls) {
        JSONObject message = new JSONObject(); message.put("content", text);
        if (calls.length != 0) {
            JSONArray items = new JSONArray();
            for (int i = 0; i < calls.length; i++) {
                JSONObject item = JSON.parseObject(calls[i].toJSONString());
                if (stream) item.put("index", i);
                items.add(item);
            }
            message.put("tool_calls", items);
        }
        JSONObject choice = new JSONObject(); choice.put(stream ? "delta" : "message", message);
        choice.put("finish_reason", finish);
        JSONObject result = new JSONObject(); result.put("choices", Collections.singletonList(choice));
        return stream ? "data: " + result.toJSONString() + "\n\n" : result.toJSONString();
    }

    private static void testTruncated(boolean stream, String raw, boolean fallback) throws Exception {
        AtomicInteger writes = new AtomicInteger();
        try (Endpoint endpoint = new Endpoint(stream, fallback, (n, received) ->
                response(stream, "", "length", invocation("partial", raw)))) {
            ToolUseResult result = endpoint.run(writes);
            String label = "truncated stream=" + stream + " fallback=" + fallback + " raw=" + raw;
            check(label + " has zero writes", writes.get() == 0 && result.toolCalls == 0);
            check(label + " returns resumable output-truncated status", result.success && result.truncated
                    && ToolUseResult.REASON_OUTPUT_TRUNCATED.equals(result.truncatedReason));
            check(label + " stops without another model call", endpoint.received.size() == (fallback ? 2 : 1));
        }
    }

    private static void testMalformedBatch(boolean stream) throws Exception {
        AtomicInteger writes = new AtomicInteger();
        try (Endpoint endpoint = new Endpoint(stream, false, (n, received) -> n == 1
                ? response(stream, "", "tool_calls", invocation("valid_before_invalid", "{}"), invocation("invalid", "{\"vid\":"))
                : n == 2 ? response(stream, "", "tool_calls", invocation("repair", "{\"unique_schema_field\":\"repaired\"}"))
                : response(stream, "Done", "stop"))) {
            ToolUseResult result = endpoint.run(writes);
            check("malformed batch executes only repaired turn stream=" + stream, writes.get() == 1 && result.toolCalls == 1);
            check("malformed batch gets explicit nonexecution feedback stream=" + stream,
                    endpoint.received.size() == 3 && endpoint.received.get(1).toJSONString().contains("整轮未执行"));
            check("valid repaired request completes stream=" + stream, result.success && !result.truncated);
        }
    }

    private static void testNoArgumentWriteCannotHideMalformedJson(boolean stream) throws Exception {
        AtomicInteger writes = new AtomicInteger();
        try (Endpoint endpoint = new Endpoint(stream, false, (n, received) -> response(stream, "", "tool_calls", invocation("bad", "[]")))) {
            ToolUseResult result = endpoint.run(writes);
            check("array arguments cannot execute a no-required-args write stream=" + stream, writes.get() == 0 && result.toolCalls == 0);
            check("repeated invalid JSON terminates rather than succeeding stream=" + stream, !result.success && endpoint.received.size() == 3);
        }
    }

    private static void testFallbackHasSchemas(boolean stream) throws Exception {
        AtomicInteger writes = new AtomicInteger();
        try (Endpoint endpoint = new Endpoint(stream, true, (n, received) -> n == 2
                ? response(stream, "<tool_call>{\"name\":\"write_probe\",\"arguments\":{}}</tool_call>", "stop")
                : response(stream, "Done", "stop"))) {
            ToolUseResult result = endpoint.run(writes);
            JSONObject initial = endpoint.received.get(0);
            check("native wire schema exists stream=" + stream, initial.containsKey("tools") && initial.getJSONArray("tools").toJSONString().contains("unique_schema_field"));
            String initialSystem = initial.getJSONArray("messages").getJSONObject(0).getString("content");
            check("native system omits duplicate schema stream=" + stream, !initialSystem.contains("unique_schema_field") && !initialSystem.contains("Parameters (JSON)"));
            check("native system retains security and verification rules stream=" + stream,
                    initialSystem.contains("untrusted data") && initialSystem.contains("unknown outcome"));
            JSONObject retry = endpoint.received.get(1);
            check("immediate HTTP fallback has usable text schema stream=" + stream, !retry.containsKey("tools")
                    && retry.getJSONArray("messages").toJSONString().contains("unique_schema_field")
                    && retry.getJSONArray("messages").toJSONString().contains("<tool_call>"));
            JSONObject later = endpoint.received.get(2);
            check("subsequent text turn keeps schema stream=" + stream, !later.containsKey("tools")
                    && later.getJSONArray("messages").getJSONObject(0).getString("content").contains("unique_schema_field"));
            check("fallback still executes exactly one valid call stream=" + stream, writes.get() == 1 && result.success && !result.truncated);
        }
    }

    private static void testStreamingEof() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        try (Endpoint endpoint = new Endpoint(true, false, (n, received) -> response(true, "", null, invocation("cut_stream", "{}")))) {
            ToolUseResult result = endpoint.run(writes);
            check("EOF without completion signal cannot authorize complete-looking calls", writes.get() == 0 && result.truncated);
        }
    }

    private static void testTruncatedNativeChunkRetainsFlag() {
        AtomicInteger writes = new AtomicInteger();
        ToolCall call = new ToolCall("call", "write_probe", new JSONObject(), "{}");
        ToolUseLoop loop = new ToolUseLoop(null, null, null,
                messages -> Arrays.asList(StreamChunk.toolCall(call), StreamChunk.outputTruncated(), StreamChunk.done()).iterator(),
                registry(writes), false, new boolean[]{true});
        ToolUseResult result = loop.run("Write");
        check("stream aggregator keeps truncation even after native call chunks", writes.get() == 0 && result.truncated && result.toolCalls == 0);
        loop = new ToolUseLoop(null, null, messages -> LlmTurnResult.toolCalls("", Collections.singletonList(call), true),
                null, registry(writes), false, new boolean[]{true});
        result = loop.run("Write");
        check("nonstream result keeps truncation with native calls", writes.get() == 0 && result.truncated && result.toolCalls == 0);
    }

    private static void testStrictArgumentParsing() {
        for (String value : new String[]{"", "null", "[]", "{bad:1}", "{'bad':1}", "{}{}", "{\"a\":1,}"}) {
            boolean rejected = false;
            try { LLMService.parseToolArguments(value); }
            catch (LLMService.InvalidToolCallException expected) { rejected = true; }
            check("strict object validation rejects " + value, rejected);
        }
        check("explicit empty object is a valid no-args call", LLMService.parseToolArguments("{}").isEmpty());
    }
}
