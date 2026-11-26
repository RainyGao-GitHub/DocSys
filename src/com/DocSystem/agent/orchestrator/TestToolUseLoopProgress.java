package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSONObject;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/** Progress, rather than task length, controls automatic execution. */
public class TestToolUseLoopProgress {
    public static void main(String[] args) {
        longTask(false);
        longTask(true);
        repeatedResults();
        alternatingResults();
        failuresAndRecovery();
        changingReads();
        repeatedWrites();
        System.out.println("TestToolUseLoopProgress passed");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static String call(String name, int index) {
        return "<tool_call>{\"name\":\"" + name + "\",\"arguments\":{\"index\":" + index + "}}</tool_call>";
    }

    private static void longTask(boolean nativeChannel) {
        ToolRegistry registry = new ToolRegistry();
        AtomicInteger executed = new AtomicInteger(), models = new AtomicInteger(), checkpoints = new AtomicInteger();
        registry.register(ToolDefinition.builder("read", "Read", a -> {
            executed.incrementAndGet();
            return ToolResult.ok("Document " + a.getIntValue("index"));
        }).build());
        ToolUseLoop loop;
        if (nativeChannel) {
            loop = new ToolUseLoop(null, null, (ToolUseLoop.LlmTurnCaller) messages -> {
                int index = models.incrementAndGet();
                if (messages.toString().contains(ToolUseLoop.CHECKPOINT_HINT)) checkpoints.incrementAndGet();
                check(!messages.toString().contains(ToolUseLoop.BUDGET_WRAPUP_HINT), "No forced summary");
                if (index > 80) {
                    check(messages.toString().contains("Document 1") && messages.toString().contains("Document 80"),
                            "All earlier observations remain available after compaction");
                    return LlmTurnResult.text("All 80 documents checked");
                }
                JSONObject arguments = new JSONObject(); arguments.put("index", index);
                return LlmTurnResult.toolCalls("", Collections.singletonList(
                        new ToolCall("call_" + index, "read", arguments, null)));
            }, null, registry, false, new boolean[]{true});
        } else {
            loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
                int index = models.incrementAndGet();
                if (messages.toString().contains(ToolUseLoop.CHECKPOINT_HINT)) checkpoints.incrementAndGet();
                check(!messages.toString().contains(ToolUseLoop.BUDGET_WRAPUP_HINT), "No forced summary");
                if (index > 80) {
                    check(messages.toString().contains("Document 1") && messages.toString().contains("Document 80"),
                            "All earlier observations remain available after compaction");
                    return "All 80 documents checked";
                }
                return call("read", index);
            }, registry, false);
        }
        ToolUseResult result = loop.run("Check the full document chain");
        check(result.success && !result.truncated && result.turns == 81, "Long task finishes beyond old cap");
        check(executed.get() == 80 && checkpoints.get() == 3, "Checkpoints retain tools and do not replay");
    }

    private static void repeatedResults() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.ok("Unchanged")).build());
        AtomicInteger notices = new AtomicInteger();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> call("read", 1), registry, false);
        ToolUseResult result = loop.runStreaming("Read", null, new ToolUseLoop.StreamSink() {
            @Override public void onNotice(String message) { notices.incrementAndGet(); }
        });
        check(result.truncated && ToolUseResult.REASON_STALLED.equals(result.truncatedReason), "Repetition pauses");
        check(result.turns == 9 && notices.get() == 1, "One useful round plus eight stalled rounds");
    }

    private static void alternatingResults() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.ok("Same page")).build());
        AtomicInteger models = new AtomicInteger();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> call("read", models.incrementAndGet() % 2), registry, false);
        ToolUseResult result = loop.run("Read");
        check(result.truncated && result.turns == 10, "Alternating calls do not evade stall detection");
    }

    private static void failuresAndRecovery() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("read", "Read", a -> a.getIntValue("index") == 7
                ? ToolResult.ok("New evidence") : ToolResult.error("Not found")).build());
        AtomicInteger models = new AtomicInteger();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> {
            int n = models.incrementAndGet();
            return n > 12 ? "Done" : call("read", n);
        }, registry, false);
        ToolUseResult result = loop.run("Find the source");
        check(result.success && !result.truncated && result.turns == 13, "Real progress resets stalled rounds");
        registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.error("Missing " + a)).build());
        models.set(0);
        loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> call("read", models.incrementAndGet()), registry, false);
        result = loop.run("Find the source");
        check(result.truncated && result.turns == 8, "Changing failed arguments is not progress");
    }

    private static void changingReads() {
        ToolRegistry registry = new ToolRegistry();
        AtomicInteger reads = new AtomicInteger();
        registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.ok("Revision " + reads.incrementAndGet())).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> reads.get() < 40 ? call("read", 1) : "Done", registry, false);
        ToolUseResult result = loop.run("Observe changes");
        check(result.success && !result.truncated && reads.get() == 40, "Same arguments with changed results make progress");
    }

    private static void repeatedWrites() {
        ToolRegistry registry = new ToolRegistry();
        AtomicInteger writes = new AtomicInteger();
        registry.register(ToolDefinition.builder("write", "Write", a -> ToolResult.ok("Receipt " + writes.incrementAndGet()))
                .isWrite(true).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> call("write", 1), registry, false);
        ToolUseResult result = loop.run("Write");
        check(result.truncated && writes.get() == 2, "Repeated mutations stay blocked and changing receipt IDs do not reset progress");
    }
}
