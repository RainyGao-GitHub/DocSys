package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.LlmHttpException;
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
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Real loop and MainAgent tests with deterministic executors and model transport. */
public class TestToolUseLoopFailureBoundaries {
    private static int passed;

    public static void main(String[] args) {
        for (boolean nativeCalls : new boolean[]{false, true}) {
            for (boolean structured : new boolean[]{false, true}) testRejectedCall(nativeCalls, structured);
            testMissingArgument(nativeCalls);
            testRecoverableFailure(nativeCalls, false);
            testRecoverableFailure(nativeCalls, true);
        }
        for (boolean streaming : new boolean[]{false, true}) testMainAgentDoesNotReplay(streaming);
        testCapabilityScopeAndBatch();
        testRejectionEvidence();
        testTransportRetryBeforeTools();
        testLlmConfigFailure();
        System.out.println("TestToolUseLoopFailureBoundaries: " + passed + " passed, 0 failed");
    }

    /**
     * 大模型接入配置类失败（API Key 无效/积分不足/限流）：
     * 必须给出可操作的提示（而不是“工具推理中断”）并标记 llmUnavailable（调用方跳过注定失败的收尾复核）；
     * 普通传输故障保持原有通用文案、不标记。
     */
    private static void testLlmConfigFailure() {
        AtomicInteger attempts = new AtomicInteger();
        ToolUseResult apiKey = loop(new ToolRegistry(), messages -> {
            attempts.incrementAndGet();
            throw new LlmHttpException(401,
                    "LLM streaming returned HTTP 401: {\"error\":{\"message\":\"Invalid API key provided\"}}");
        }).run("Summarize the request");
        check("api key failure returns actionable hint without retry",
                !apiKey.success && apiKey.llmUnavailable && attempts.get() == 1
                        && apiKey.message.contains("API Key") && apiKey.message.contains("重试"));
        ToolUseResult quota = loop(new ToolRegistry(), messages -> {
            throw new LlmHttpException(429,
                    "LLM streaming returned HTTP 429: {\"error\":{\"message\":\"Insufficient balance\"}}");
        }).run("Summarize the request");
        check("quota failure classified as model config error",
                !quota.success && quota.llmUnavailable && quota.message.contains("积分/余额不足"));
        ToolUseResult streamLevel = loop(new ToolRegistry(), messages -> {
            throw new LlmHttpException(LlmHttpException.STREAM_ERROR,
                    "LLM stream error: 余额不足，请充值后重试");
        }).run("Summarize the request");
        check("http-200 in-stream quota error classified by message text",
                !streamLevel.success && streamLevel.llmUnavailable
                        && streamLevel.message.contains("积分/余额不足"));
        ToolUseResult transport = loop(new ToolRegistry(), messages -> {
            throw new java.net.SocketTimeoutException("read timeout");
        }).run("Summarize the request");
        check("plain transport failure keeps generic wording",
                !transport.success && !transport.llmUnavailable
                        && transport.message.contains("工具推理中断"));
    }

    private static void testTransportRetryBeforeTools() {
        AtomicInteger attempts = new AtomicInteger();
        ToolUseResult result = loop(new ToolRegistry(), messages -> {
            if (attempts.incrementAndGet() == 1) throw new javax.net.ssl.SSLHandshakeException("Transient handshake failure");
            return LlmTurnResult.text("Finished");
        }).run("Summarize the request");
        check("retry one transient handshake before tools", result.success && attempts.get() == 2);
    }

    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        passed++;
    }

    private static JSONObject target() { return JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}"); }

    private static JSONObject edit(String operation) {
        JSONObject args = target();
        args.put("ops", JSON.parseArray("[{op:'" + operation + "',slide:0,expected:'STRUCTURE'}]"));
        return args;
    }

    private static LlmTurnResult call(boolean nativeCalls, String name, JSONObject args) {
        if (!nativeCalls) {
            JSONObject invocation = new JSONObject();
            invocation.put("name", name); invocation.put("arguments", args);
            return LlmTurnResult.text("<tool_call>" + invocation.toJSONString() + "</tool_call>");
        }
        return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall(
                "call-" + name, name, args, args.toJSONString())));
    }

    private static ToolUseLoop loop(ToolRegistry registry, ToolUseLoop.LlmTurnCaller caller) {
        return new ToolUseLoop(null, null, caller, null, registry, false, new boolean[]{true});
    }

    private static String context(List<Map<String, Object>> messages) { return JSON.toJSONString(messages); }

    private static ToolResult rejection(boolean structured) {
        return structured ? ToolResult.error("Unsupported slide operation", JSON.parseObject(
                "{sideEffect:'NONE_VALIDATION_REJECTION',capabilities:{operations:['insert_slide','set_shape_text']}}"))
                : ToolResult.error("操作与 Office 文档类型不匹配");
    }

    private static void testRejectedCall(boolean nativeCalls, boolean structured) {
        AtomicInteger edits = new AtomicInteger(), reads = new AtomicInteger(), audits = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "read", args -> {
            reads.incrementAndGet();
            JSONObject doc = JSON.parseObject("{full:true,slideCount:14,structureExpected:'STRUCTURE',slides:[]}");
            return ToolResult.ok("Read", doc);
        }).build());
        registry.register(ToolDefinition.builder("search_skills", "search", args ->
                ToolResult.ok(String.join("", Collections.nCopies(25000, "S")))).build());
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            edits.incrementAndGet();
            return "delete_slide".equals(args.getJSONArray("ops").getJSONObject(0).getString("op"))
                    ? rejection(structured) : ToolResult.ok("Valid alternative applied");
        }).isWrite(true).build());
        AtomicInteger turn = new AtomicInteger();
        ToolUseLoop loop = loop(registry, messages -> {
            switch (turn.incrementAndGet()) {
                case 1: return call(nativeCalls, "office_read", target());
                case 2: return call(nativeCalls, "office_edit", edit("delete_slide"));
                case 3:
                    check("validation rejection preserves document", context(messages).contains("CURRENT")
                            && context(messages).contains("STRUCTURE") && !context(messages).contains("INVALIDATED"));
                    if (structured) check("model receives current operations", context(messages).contains("capabilities"));
                    return call(nativeCalls, "search_skills", new JSONObject());
                case 4:
                    check("rejections survive compaction", context(messages).contains("REJECTED_CALLS")
                            && context(messages).contains("TOOL_RESULT_SUMMARY"));
                    JSONObject args = new JSONObject(true);
                    args.put("ops", JSON.parseArray("[{expected:'STRUCTURE',slide:0,op:'delete_slide'}]"));
                    if (structured) args.getJSONArray("ops").getJSONObject(0).put("slide", 7);
                    args.put("name", "deck.pptx"); args.put("path", ""); args.put("vid", 1);
                    return call(nativeCalls, "office_edit", args);
                case 5:
                    check("repeat returns explicit nonexecution", context(messages).contains("该调用已被执行前校验拒绝"));
                    return call(nativeCalls, "office_edit", edit("set_shape_text"));
                default: return LlmTurnResult.text("Only the valid alternative was applied");
            }
        });
        loop.setStepAuditSink((t, c, r, d) -> audits.incrementAndGet());
        ToolUseResult result = loop.run(String.join("", Collections.nCopies(ToolUseLoop.MAX_TRANSCRIPT_CHARS - 22861, "Q")));
        check("unsupported operation dispatched only once; corrected call runs", result.success && edits.get() == 2 && reads.get() == 1);
        check("suppressed attempts remain auditable", audits.get() == 5 && result.toolCalls == 5);
    }

    private static void testMissingArgument(boolean nativeCalls) {
        AtomicInteger executed = new AtomicInteger(), turn = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("probe", "probe", args -> { executed.incrementAndGet(); return ToolResult.ok("Done"); })
                .parameters(JSON.parseObject("{required:['name']}")).build());
        registry.register(ToolDefinition.builder("other", "other", args -> ToolResult.ok("Found")).build());
        ToolUseResult result = loop(registry, messages -> {
            int t = turn.incrementAndGet();
            if (t == 1 || t == 3) return call(nativeCalls, "probe", new JSONObject());
            if (t == 2) return call(nativeCalls, "other", new JSONObject());
            if (t == 4) {
                check("missing parameter repeated call suppressed", context(messages).contains("该调用已被执行前校验拒绝"));
                return call(nativeCalls, "probe", JSON.parseObject("{name:'fixed'}"));
            }
            return LlmTurnResult.text("Done");
        }).run("Fix parameters");
        check("missing parameter may be corrected", result.success && executed.get() == 1);
    }

    private static void testRecoverableFailure(boolean nativeCalls, boolean unknown) {
        AtomicInteger edits = new AtomicInteger(), turn = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "read", args ->
                ToolResult.ok("Current state", JSON.parseObject("{full:true,slides:[]}"))).build());
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            if (edits.incrementAndGet() > 1) return ToolResult.ok("Applied");
            return unknown ? ToolResult.error("Unknown write").withVerification(JSON.parseObject(
                    "{status:'UNVERIFIED',reason:'WRITE_RECEIPT_UNKNOWN'}")) : ToolResult.error("CONFLICT_OR_BUSY");
        }).isWrite(true).build());
        ToolUseResult result = loop(registry, messages -> {
            int t = turn.incrementAndGet();
            if (t == 1 || t == 3) return call(nativeCalls, "office_edit", edit("set_shape_text"));
            if (t == 2) {
                check("uncertain write invalidates old references", context(messages).contains("INVALIDATED"));
                return call(nativeCalls, "office_read", target());
            }
            return LlmTurnResult.text("Done");
        }).run("Recover from conflict");
        check("readback permits conflict/unknown recovery", result.success && edits.get() == 2);
    }

    private static void testMainAgentDoesNotReplay(boolean streaming) {
        AtomicInteger calls = new AtomicInteger(), reads = new AtomicInteger();
        DocSysClient client = new DocSysClient("http://127.0.0.1:1/DocSystem") {
            @Override public Map<String, Object> getReposList() { reads.incrementAndGet(); return JSON.parseObject("{status:'error',msg:'READ_RECEIPT'}"); }
        };
        LLMService model = new LLMService() {
            @Override public LlmTurnResult chatNative(List<Map<String, Object>> messages, ResolvedLlmConfig config, JSONArray tools, String choice) throws IOException {
                if (calls.incrementAndGet() == 1) return call(true, "list_repos", new JSONObject());
                throw new javax.net.ssl.SSLHandshakeException("Transport failure");
            }
            @Override public Iterator<StreamChunk> streamChatChunksNative(List<Map<String, Object>> messages, ResolvedLlmConfig config, JSONArray tools, String choice) throws IOException {
                LlmTurnResult turn = chatNative(messages, config, tools, choice);
                return Arrays.asList(StreamChunk.toolCall(turn.nativeToolCalls.get(0)), StreamChunk.done()).iterator();
            }
        };
        MainAgent agent = new MainAgent(client); agent.setLlmService(model);
        try {
            ResolvedLlmConfig config = new ResolvedLlmConfig("http://unused/v1", "test", null, "test", false, 8192);
            AgentContext context = AgentContext.builder().withSessionId("test").build();
            AgentResponse response = streaming ? agent.runToolUseLoopStreaming("Task", context, client, config, null, null, null, new ToolUseLoop.StreamSink(){})
                    : agent.runToolUseLoop("Task", context, client, config, null, null, null);
            check("transport failure returns partial without replay or legacy fallback", response != null && !response.isSuccess()
                    && "partial".equals(response.getMetadata().get("status")) && calls.get() == 2 && reads.get() == 1);
            check("partial retains receipt and cumulative counters", response.getMessage().contains("READ_RECEIPT")
                    && String.valueOf(response.getMetadata().get("toolLoop")).contains("turns=2, toolCalls=1"));
        } finally { agent.shutdown(); }
    }

    private static void testRejectionEvidence() {
        check("generic unsupported text is not a deterministic preflight error", !TranscriptCompactor.isDefinitiveRejection(
                "probe", new JSONObject(), ToolResult.error("Unsupported")));
        check("partial execution is never cached as invalid arguments", !TranscriptCompactor.isDefinitiveRejection(
                "office_edit", edit("delete_slide"), ToolResult.error("Invalid", JSON.parseObject(
                        "{sideEffect:'NONE_VALIDATION_REJECTION',results:[] }"))));
        check("user denial is not parameter invalidity", !TranscriptCompactor.isDefinitiveRejection(
                "office_edit", edit("delete_slide"), ToolResult.rejectedByUser()));
    }

    private static void testCapabilityScopeAndBatch() {
        AtomicInteger attempts = new AtomicInteger(), valid = new AtomicInteger(), turn = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            attempts.incrementAndGet(); return rejection(true);
        }).isWrite(true).build());
        registry.register(ToolDefinition.builder("valid_tool", "valid", args -> {
            valid.incrementAndGet(); return ToolResult.ok("Valid call completed");
        }).build());
        ToolUseLoop loop = loop(registry, messages -> {
            switch (turn.incrementAndGet()) {
                case 1: return call(true, "office_edit", edit("delete_slide"));
                case 2:
                    JSONObject args = edit("delete_slide");
                    args.getJSONArray("ops").getJSONObject(0).put("expected", "CHANGED");
                    return LlmTurnResult.toolCalls("", Arrays.asList(
                            new ToolCall("blocked", "office_edit", args, args.toJSONString()),
                            new ToolCall("valid", "valid_tool", new JSONObject(), "{}")));
                case 3:
                    check("same native batch continues after deterministic rejection", valid.get() == 1 && attempts.get() == 1);
                    JSONObject other = edit("delete_slide"); other.put("name", "other.pptx");
                    return call(true, "office_edit", other);
                default: return LlmTurnResult.text("Done");
            }
        });
        ToolUseResult result = loop.run("Task");
        check("unsupported boundary is scoped to the target document", result.success && attempts.get() == 2);
        turn.set(0); attempts.set(0); valid.set(0);
        loop.run("A new task");
        check("rejection memory resets for a new execution", attempts.get() == 2 && valid.get() == 1);
    }
}
