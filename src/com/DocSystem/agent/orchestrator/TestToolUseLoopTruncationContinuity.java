package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.llm.StreamChunk;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** Same-execution recovery through production callers, with deterministic model responses. */
public class TestToolUseLoopTruncationContinuity {
    private static int passed;

    public static void main(String[] args) throws Exception {
        for (boolean streaming : new boolean[]{false, true}) {
            testCheckpoint(streaming, false);
            testCheckpoint(streaming, true);
            testRetryStops(streaming, false);
            testRetryStops(streaming, true);
            testCancelBeforeRetry(streaming);
            testMainAgentWiring(streaming);
        }
        System.out.println("TestToolUseLoopTruncationContinuity: " + passed + " passed, 0 failed");
    }

    private static void check(String label, boolean value) {
        if (!value) throw new AssertionError(label);
        passed++;
    }

    private static ResolvedLlmConfig config() {
        return new ResolvedLlmConfig("http://unused/v1", "test", null, "test", false, 8192);
    }

    private static ToolCall call(String id, String name, JSONObject args) {
        return new ToolCall(id, name, args, args.toJSONString());
    }

    private static LlmTurnResult invoke(String id, String name, JSONObject args) {
        return LlmTurnResult.toolCalls("", Collections.singletonList(call(id, name, args)));
    }

    private static JSONObject target() {
        return JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}");
    }

    private static String contents(List<Map<String, Object>> messages) {
        return JSON.toJSONString(messages);
    }

    private abstract static class Model extends LLMService {
        final List<Integer> budgets = new ArrayList<>();
        abstract LlmTurnResult next(List<Map<String, Object>> messages, JSONArray tools) throws IOException;

        @Override public LlmTurnResult chatNative(List<Map<String, Object>> messages, ResolvedLlmConfig resolved,
                                                  JSONArray tools, String choice) throws IOException {
            budgets.add(resolved.maxTokens);
            return next(messages, tools);
        }

        @Override public Iterator<StreamChunk> streamChatChunksNative(List<Map<String, Object>> messages,
                ResolvedLlmConfig resolved, JSONArray tools, String choice) throws IOException {
            LlmTurnResult turn = chatNative(messages, resolved, tools, choice);
            List<StreamChunk> chunks = new ArrayList<>();
            if (!turn.text.isEmpty()) chunks.add(StreamChunk.text(turn.text));
            if (turn.hasNativeCalls()) for (ToolCall call : turn.nativeToolCalls) chunks.add(StreamChunk.toolCall(call));
            if (turn.toolsRejected) chunks.add(StreamChunk.toolsRejected());
            if (turn.outputTruncated) chunks.add(StreamChunk.outputTruncated());
            chunks.add(StreamChunk.done());
            return chunks.iterator();
        }
    }

    private static ToolUseLoop loop(Model model, ToolRegistry registry, boolean streaming, Runnable retry) {
        ToolUseLoop loop = streaming
                ? ToolUseLoop.forLlmServiceStreamingNative(model, registry, config(), false, "auto")
                : ToolUseLoop.forLlmServiceNative(model, registry, config(), false, "auto");
        loop.setOutputTruncationRetry(config().withMaxTokens(32768), retry);
        return loop;
    }

    private static ToolUseResult run(ToolUseLoop loop, boolean streaming, AtomicInteger retries) {
        return streaming ? loop.runStreaming("Original task", null, new ToolUseLoop.StreamSink() {
            @Override public void onRetry() { retries.incrementAndGet(); }
        }) : loop.run("Original task");
    }

    private static void testCheckpoint(boolean streaming, boolean fallback) {
        AtomicInteger edits = new AtomicInteger();
        AtomicInteger screenshots = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger notices = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_edit", "Edit", args -> {
            edits.incrementAndGet();
            return ToolResult.ok("INSERT_APPLIED_RECEIPT", JSON.parseObject(
                    "{receipt:'INSERT_APPLIED_RECEIPT',document:{full:true,slideCount:14,slides:[{id:'inserted-slide',index:1,shapes:[]}]}}"));
        }).parameters(JSON.parseObject("{type:'object',properties:{unique_schema_field:{type:'string'}}}"))
                .isWrite(true).build());
        registry.register(ToolDefinition.builder("office_screenshot", "Screenshot", args -> {
            screenshots.incrementAndGet(); return ToolResult.ok("SCREENSHOT_RECEIPT");
        }).build());
        Model model = new Model() {
            @Override LlmTurnResult next(List<Map<String, Object>> messages, JSONArray tools) {
                int turn = budgets.size();
                if (turn == 1) {
                    check("native schema sent once", tools != null && tools.toJSONString().contains("unique_schema_field")
                            && !String.valueOf(messages.get(0).get("content")).contains("unique_schema_field"));
                    return invoke("insert", "office_edit", target());
                }
                if (turn == 2) return invoke("image", "office_screenshot", target());
                if (turn == 3) {
                    LlmTurnResult cut = LlmTurnResult.toolCalls("DISCARDED_TRUNCATED_TEXT",
                            Collections.singletonList(call("never-execute", "office_edit", target())), true);
                    return fallback ? cut.withToolsRejected() : cut;
                }
                String state = contents(messages);
                JSONObject current = null;
                for (Map<String, Object> message : messages) {
                    String content = String.valueOf(message.get("content"));
                    if (content.startsWith("[OFFICE_WORKING_SET]")) {
                        JSONObject entry = JSON.parseArray(content.substring(content.indexOf('\n') + 1)).getJSONObject(0);
                        current = entry.getJSONObject("document");
                        String reference = entry.getString("currentDocument");
                        if (current == null && reference != null) {
                            // The receipt that carries the document is referenced by its observation marker.
                            java.util.regex.Matcher marker = java.util.regex.Pattern.compile("\\[/OFFICE_OBSERVATION #\\d+\\]").matcher(reference);
                            if (marker.find()) current = TestToolUseLoopOfficeMemory.observation(messages, marker.group());
                        }
                    }
                }
                check("checkpoint keeps live Office document", current != null && current.getIntValue("slideCount") == 14
                        && current.toJSONString().contains("inserted-slide"));
                check("checkpoint keeps completed receipts", state.contains("INSERT_APPLIED_RECEIPT")
                        && state.contains("SCREENSHOT_RECEIPT"));
                check("truncated output never becomes model context", !state.contains("DISCARDED_TRUNCATED_TEXT")
                        && !state.contains("never-execute"));
                check("task is not rewritten as retry prompt", !state.contains("上一轮尝试")
                        && messages.stream().filter(m -> "Original task".equals(m.get("content"))).count() == 1);
                check("fallback choice retained across retry", fallback ? tools == null
                        && String.valueOf(messages.get(0).get("content")).contains("unique_schema_field")
                        : tools != null && !String.valueOf(messages.get(0).get("content")).contains("unique_schema_field"));
                return LlmTurnResult.text("Done from checkpoint");
            }
        };
        ToolUseResult result = run(loop(model, registry, streaming, notices::incrementAndGet), streaming, retries);
        check("same task finishes without replay", result.success && !result.truncated && edits.get() == 1
                && screenshots.get() == 1 && result.toolCalls == 2 && result.turns == 4);
        check("only retry budget increases", model.budgets.equals(Arrays.asList(8192, 8192, 8192, 32768)));
        check("one retry notification", notices.get() == 1 && retries.get() == (streaming ? 1 : 0));
        check("native receipt IDs remain paired", contentsFromResult(result).contains("tool_call_id=insert")
                && contentsFromResult(result).contains("tool_call_id=image"));
    }

    private static String contentsFromResult(ToolUseResult result) { return result.transcript.toString(); }

    private static void testRetryStops(boolean streaming, boolean failure) {
        Model model = new Model() {
            @Override LlmTurnResult next(List<Map<String, Object>> messages, JSONArray tools) throws IOException {
                if (budgets.size() == 2 && failure) throw new IOException("Retry rejected");
                return LlmTurnResult.toolCalls("", Collections.singletonList(call("cut", "unused", new JSONObject())), true);
            }
        };
        ToolUseResult result = run(loop(model, new ToolRegistry(), streaming, () -> {}), streaming, new AtomicInteger());
        check("second truncation or retry failure preserves partial", result.success && result.truncated
                && ToolUseResult.REASON_OUTPUT_TRUNCATED.equals(result.truncatedReason) && result.toolCalls == 0);
        check("at most one automatic output retry", model.budgets.equals(Arrays.asList(8192, 32768)));
    }

    private static void testCancelBeforeRetry(boolean streaming) {
        RunCancellation cancellation = new RunCancellation();
        cancellation.bind();
        try {
            Model model = new Model() {
                @Override LlmTurnResult next(List<Map<String, Object>> messages, JSONArray tools) {
                    return LlmTurnResult.text("", true);
                }
            };
            boolean cancelled = false;
            try { run(loop(model, new ToolRegistry(), streaming, cancellation::cancel), streaming, new AtomicInteger()); }
            catch (CancellationException expected) { cancelled = true; }
            check("cancellation prevents retry model call", cancelled && model.budgets.size() == 1);
        } finally { cancellation.unbind(); }
    }

    private static void testMainAgentWiring(boolean streaming) {
        AtomicInteger reads = new AtomicInteger();
        DocSysClient client = new DocSysClient("http://127.0.0.1:1/DocSystem") {
            @Override public Map<String, Object> getReposList() {
                reads.incrementAndGet();
                return JSON.parseObject("{status:'error',msg:'READ_RECEIPT'}");
            }
        };
        Model model = new Model() {
            @Override LlmTurnResult next(List<Map<String, Object>> messages, JSONArray tools) {
                if (budgets.size() == 1) return invoke("read", "list_repos", new JSONObject());
                if (budgets.size() == 2) return LlmTurnResult.text("", true);
                check("MainAgent retains original read receipt", contents(messages).contains("READ_RECEIPT"));
                return LlmTurnResult.text("Done");
            }
        };
        MainAgent agent = new MainAgent(client);
        agent.setLlmService(model);
        try {
            AgentContext context = AgentContext.builder().withSessionId("test").build();
            AgentResponse response = streaming
                    ? agent.runToolUseLoopStreaming("Original task", context, client, config(), null, null, null, new ToolUseLoop.StreamSink(){})
                    : agent.runToolUseLoop("Original task", context, client, config(), null, null, null);
            check("MainAgent executes one loop with cumulative counts", response != null && response.isSuccess()
                    && reads.get() == 1 && String.valueOf(response.getMetadata().get("toolLoop")).contains("turns=3, toolCalls=1"));
            check("MainAgent wires local budget upgrade", model.budgets.equals(Arrays.asList(8192, 8192, 32768)));
        } finally { agent.shutdown(); }
    }
}
