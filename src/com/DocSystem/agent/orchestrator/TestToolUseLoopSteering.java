package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.controller.AuditLogService;
import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.llm.StreamChunk;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.run.TestRunCancellation.DelayedServer;
import com.DocSystem.agent.session.ContinuationStore;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.tool.AuditWriteConfirmGate;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Deterministic same-run steering tests with local HTTP and in-memory session persistence. */
public class TestToolUseLoopSteering {
    private static int passed;

    public static void main(String[] args) throws Exception {
        testOldBatch(false);
        testOldBatch(true);
        testBlockingModel(false);
        testBlockingModel(true);
        testApprovalSteering();
        testNestedSteeringAndBudget();
        testWrapupSteering();
        testRejectionWrapupSteering();
        testFinalAnswerRace();
        testNativeAnswerRace();
        testAtomicClose();
        testTrimProtectsSteering();
        testPermanentCancel();
        testOutputRetrySteering(false);
        testOutputRetrySteering(true);
        System.out.println("TestToolUseLoopSteering: " + passed + " passed, 0 failed");
    }

    private static void testOutputRetrySteering(boolean streaming) throws Exception {
        Fixture f = new Fixture();
        AtomicInteger modelCalls = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("stale", "Stale", args -> {
            writes.incrementAndGet(); return ToolResult.ok("Unexpected write");
        }).isWrite(true).build());
        com.DocSystem.agent.llm.LLMService model = new com.DocSystem.agent.llm.LLMService() {
            @Override public LlmTurnResult chatNative(List<Map<String, Object>> messages,
                    com.DocSystem.agent.llm.ResolvedLlmConfig config, JSONArray tools, String choice) {
                if (modelCalls.incrementAndGet() == 1) return LlmTurnResult.toolCalls("Discard this output",
                        Collections.singletonList(call("truncated", "stale")), true);
                check("retry consumes pending steering", contains(messages, "Change during output retry"));
                check("retry excludes discarded model output", !contains(messages, "Discard this output"));
                check("retry uses upgraded request configuration", config.maxTokens == 32768);
                return LlmTurnResult.text("Adjusted after truncation");
            }
            @Override public Iterator<StreamChunk> streamChatChunksNative(List<Map<String, Object>> messages,
                    com.DocSystem.agent.llm.ResolvedLlmConfig config, JSONArray tools, String choice) {
                LlmTurnResult result = chatNative(messages, config, tools, choice);
                if (result.outputTruncated) return Arrays.asList(StreamChunk.toolCall(result.nativeToolCalls.get(0)),
                        StreamChunk.outputTruncated(), StreamChunk.done()).iterator();
                return Arrays.asList(StreamChunk.text(result.text), StreamChunk.done()).iterator();
            }
        };
        com.DocSystem.agent.llm.ResolvedLlmConfig config = new com.DocSystem.agent.llm.ResolvedLlmConfig(
                "http://unused/v1", "test", null, "test", false, 8192);
        ToolUseLoop loop = streaming ? ToolUseLoop.forLlmServiceStreamingNative(model, f.registry, config, false, "auto")
                : ToolUseLoop.forLlmServiceNative(model, f.registry, config, false, "auto");
        loop.setOutputTruncationRetry(config.withMaxTokens(32768), () -> f.steer("Change during output retry"));
        ToolUseResult result = f.run(loop);
        check("truncation retry remains same steering segment", f.ready.get() == 1 && f.applied.get() == 1);
        check("truncated write is never executed after steering", writes.get() == 0 && result.toolCalls == 0);
        check("steered retry finishes normally", result.success && !result.truncated && result.turns == 2);
    }

    private static void testOldBatch(boolean nativeChannel) throws Exception {
        Fixture f = new Fixture();
        AtomicInteger first = new AtomicInteger();
        AtomicInteger stale = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("first", "First", a -> {
            first.incrementAndGet();
            f.steer("Change direction");
            return ToolResult.ok("Previously executed receipt");
        }).isWrite(true).build());
        f.registry.register(ToolDefinition.builder("stale", "Stale", a -> {
            stale.incrementAndGet(); return ToolResult.ok("Must not execute");
        }).build());
        ToolUseLoop loop = new ToolUseLoop(null, null, messages -> {
            if (calls.incrementAndGet() == 1) {
                return nativeChannel ? LlmTurnResult.toolCalls("Original plan", Arrays.asList(
                        call("one", "first"), call("two", "stale")))
                        : LlmTurnResult.text(textCall("first") + textCall("stale"));
            }
            check("completed receipt retained", contains(messages, "Previously executed receipt"));
            check("new input retained", contains(messages, "Change direction"));
            check("old batch gets not-executed result", contains(messages, "未执行：用户已纠偏"));
            if (nativeChannel) {
                check("native first id paired", hasId(messages, "one"));
                check("native skipped id paired", hasId(messages, "two"));
            }
            return LlmTurnResult.text("Adjusted");
        }, null, f.registry, false, null);
        ToolUseResult result = f.run(loop);
        check("same run completes", result.success && "Adjusted".equals(result.message));
        check("completed write not reset or replayed", first.get() == 1);
        check("stale call skipped", stale.get() == 0);
        check("steering callback once", f.applied.get() == 1);
        check("input applied once", f.service.inputs(f.run).getJSONObject(0).getString("status").equals("applied"));
    }

    private static void testBlockingModel(boolean streaming) throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        OkHttpClient client = new OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY)
                .readTimeout(20, TimeUnit.SECONDS).build();
        try (DelayedServer server = new DelayedServer(200, "model body", streaming)) {
            Request request = new Request.Builder().url(server.url()).build();
            ToolUseLoop loop;
            if (streaming) {
                loop = new ToolUseLoop((ToolUseLoop.StreamingLlmCaller) messages -> {
                    if (calls.incrementAndGet() > 1) {
                        check("stream partial preserved", contains(messages, "Partial output"));
                        return Arrays.asList(StreamChunk.text("Adjusted"), StreamChunk.done()).iterator();
                    }
                    Response response = RunCancellation.execute(client, request);
                    return new Iterator<StreamChunk>() {
                        private boolean first = true;
                        public boolean hasNext() {
                            if (first) return true;
                            try (Response closing = response) { closing.body().string(); }
                            catch (Exception e) { throw new IllegalStateException(e); }
                            return false;
                        }
                        public StreamChunk next() { first = false; return StreamChunk.text("Partial output"); }
                    };
                }, f.registry, false);
            } else {
                loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
                    if (calls.incrementAndGet() > 1) return "Adjusted";
                    try (Response response = RunCancellation.execute(client, request)) {
                        return response.body().string();
                    }
                }, f.registry, false);
            }
            CountDownLatch partial = new CountDownLatch(1);
            AtomicReference<ToolUseResult> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try { result.set(f.run(loop, new ToolUseLoop.StreamSink() {
                    public void onText(String text) { partial.countDown(); }
                })); } catch (Throwable e) { failure.set(e); }
            });
            worker.start();
            try {
                server.awaitRequest();
                if (streaming) check("partial delivered before steering", partial.await(3, TimeUnit.SECONDS));
                long started = System.nanoTime();
                f.steer("Interrupt blocked model");
                worker.join(2500);
                check("model interrupted promptly", !worker.isAlive()
                        && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2500);
                check("steer never escapes to MainAgent", failure.get() == null);
                check("blocked call resumes same loop", result.get() != null && result.get().success
                        && "Adjusted".equals(result.get().message) && calls.get() == 2);
                check("run is not permanently cancelled", !f.run.cancellation.isCancelled());
            } finally {
                if (worker.isAlive()) { f.run.cancellation.cancel(); worker.interrupt(); worker.join(3000); }
            }
        }
    }

    private static void testApprovalSteering() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicReference<String> status = new AtomicReference<>("PENDING");
        AtomicReference<ToolResult> receipt = new AtomicReference<>();
        AuditLogService audit = new AuditLogService() {
            public String createPendingEntry(String user, String session, String operation,
                    Map<String, String> args, String ip, String trace, boolean force) { return "steer-token"; }
            public String getStatusByConfirmToken(String token) {
                f.steer("Do not write");
                return status.get();
            }
            public void markFailed(String token, String message) { status.set("FAILED"); }
            public boolean reject(String token) { rejected.incrementAndGet(); return true; }
        };
        AuditWriteConfirmGate gate = new AuditWriteConfirmGate(audit, "alice", "chat", "local", "run", 0);
        gate.setConfirmEventSink((tool, token, message) -> {});
        f.registry.setConfirmGate(gate);
        f.registry.register(ToolDefinition.builder("write_file", "Write", a -> {
            writes.incrementAndGet(); return ToolResult.ok("Must not execute");
        }).needsConfirm(true).isWrite(true).build());
        AtomicInteger calls = new AtomicInteger();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages ->
                calls.incrementAndGet() == 1 ? textCall("write_file") : "Adjusted", f.registry, false);
        ToolUseResult result = f.run(loop, new ToolUseLoop.StreamSink() {
            public void onToolResult(ToolCall call, ToolResult value) { receipt.set(value); }
        });
        check("approval token invalidated", "FAILED".equals(status.get()));
        check("steer is not user rejection", rejected.get() == 0 && !result.rejectedByUser);
        check("unexecuted approval has steering marker", receipt.get() != null
                && ((JSONObject) receipt.get().data).getBooleanValue("steered") && !receipt.get().rejectedByUser);
        check("unapproved write skipped", writes.get() == 0);
        check("approval slot released", AuditWriteConfirmGate.pendingConfirms() == 0);
    }

    private static void testNestedSteeringAndBudget() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.ok("Read receipt")).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            int n = calls.incrementAndGet();
            if (n <= 7) {
                f.steer("Correction " + n);
                throw new Exception(new RunCancellation.SteeredException());
            }
            if (n <= 11) return "<tool_call>{\"name\":\"read\",\"arguments\":{\"n\":" + n + "}}</tool_call>";
            check("interrupted models do not exhaust budget", !contains(messages, ToolUseLoop.BUDGET_WRAPUP_HINT));
            return "Adjusted";
        }, f.registry, false);
        loop.setMaxTurns(5);
        ToolUseResult result = f.run(loop);
        check("nested exceptions consumed locally", result.success && calls.get() == 12);
        check("interrupted calls do not force partial", !result.truncated);
        check("all accepted corrections applied", f.applied.get() == 7);
    }

    private static void testWrapupSteering() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger tools = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("read", "Read", a -> {
            tools.incrementAndGet(); return ToolResult.ok("Receipt");
        }).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            int n = calls.incrementAndGet();
            if (n == 6) {
                check("budget summary reached", contains(messages, ToolUseLoop.BUDGET_WRAPUP_HINT));
                f.steer("New direction at budget boundary");
                return "Stale summary";
            }
            if (n == 7) {
                check("old budget hint removed", !contains(messages, ToolUseLoop.BUDGET_WRAPUP_HINT));
                check("budget correction retained", contains(messages, "New direction at budget boundary"));
                return "Adjusted";
            }
            return "<tool_call>{\"name\":\"read\",\"arguments\":{\"n\":" + n + "}}</tool_call>";
        }, f.registry, false);
        loop.setMaxTurns(5);
        ToolUseResult result = f.run(loop);
        check("wrapup steering follows new input", result.success && "Adjusted".equals(result.message));
        check("previous tools not replayed", tools.get() == 5);
    }

    private static void testRejectionWrapupSteering() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        f.registry.setConfirmGate((name, args) -> false);
        f.registry.register(ToolDefinition.builder("write_file", "Write", a -> ToolResult.ok("Must not run"))
                .needsConfirm(true).isWrite(true).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            int n = calls.incrementAndGet();
            if (n == 1) return textCall("write_file");
            if (n == 2) { f.steer("Read instead"); return "Old rejection summary"; }
            check("old rejection instruction removed", !contains(messages, "本次请求到此为止"));
            check("actual rejection receipt retained", contains(messages, "用户拒绝了此操作"));
            return "Adjusted";
        }, f.registry, false);
        ToolUseResult result = f.run(loop);
        check("rejection summary steer resumes", result.success && !result.rejectedByUser && calls.get() == 3);
    }

    private static void testFinalAnswerRace() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.StreamingLlmCaller) messages -> {
            int n = calls.incrementAndGet();
            if (n == 2) check("previous text retained", contains(messages, "Old final answer"));
            return Arrays.asList(StreamChunk.text(n == 1 ? "Old final answer" : "Adjusted"), StreamChunk.done()).iterator();
        }, f.registry, false);
        ToolUseResult result = f.run(loop, new ToolUseLoop.StreamSink() {
            public void onText(String text) { if ("Old final answer".equals(text)) f.steer("Correct final answer"); }
        });
        check("final answer race uses correction", "Adjusted".equals(result.message) && calls.get() == 2);
        check("ready emitted exactly once", f.ready.get() == 1);
    }

    private static void testAtomicClose() throws Exception {
        Fixture f = new Fixture();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) m -> "Unused", f.registry, false);
        f.service.attachWorker(f.run);
        try {
            AgentRunService.enableSteering();
            f.steer("Arrived before completion");
            List<Map<String, Object>> messages = new ArrayList<>();
            Method complete = ToolUseLoop.class.getDeclaredMethod("complete", List.class, ToolUseResult.class);
            complete.setAccessible(true);
            try {
                complete.invoke(loop, messages, ToolUseResult.success("Old answer", Collections.emptyList(), 1, 0));
                throw new AssertionError("Accepted input lost at completion");
            } catch (InvocationTargetException e) {
                check("atomic close resumes pending steering", e.getCause() instanceof RunCancellation.SteeredException);
            }
            check("completion race retains old answer", contains(messages, "Old answer"));
            check("accepted input remains consumable", AgentRunService.takeSteering().size() == 1);
            check("empty pending queue closes", AgentRunService.closeSteering());
        } finally { f.service.detachWorker(f.run); }
    }

    private static void testNativeAnswerRace() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger executed = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("stale", "Stale", a -> {
            executed.incrementAndGet(); return ToolResult.ok("Must not execute");
        }).build());
        ToolUseLoop loop = new ToolUseLoop(null, null, messages -> {
            if (calls.incrementAndGet() == 1) {
                f.steer("Changed before native answer returned");
                return LlmTurnResult.toolCalls("Old plan", Arrays.asList(call("old-one", "stale"), call("old-two", "stale")));
            }
            check("native race retains every call id", hasId(messages, "old-one") && hasId(messages, "old-two"));
            check("native race preserves assistant plan", contains(messages, "Old plan"));
            return LlmTurnResult.text("Adjusted");
        }, null, f.registry, false, null);
        check("native answer race resumes same loop", f.run(loop).success);
        check("native answer race executes no stale calls", executed.get() == 0);
    }

    private static void testTrimProtectsSteering() throws Exception {
        Fixture f = new Fixture();
        AtomicInteger calls = new AtomicInteger();
        f.registry.register(ToolDefinition.builder("read", "Read", a -> ToolResult.ok("Receipt " + a.getIntValue("n"))).build());
        String correction = "[TOOL_RESULT user instruction must remain]";
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            int n = calls.incrementAndGet();
            if (n == 1) { f.steer(correction); return "Old answer"; }
            if (n == ToolUseLoop.MAX_TRANSCRIPT_SIZE / 2 + 4) {
                check("normal transcript limit preserved", messages.size() <= ToolUseLoop.MAX_TRANSCRIPT_SIZE);
                check("trimming occurred", messages.stream().anyMatch(m -> String.valueOf(m.get("content")).startsWith("[TOOL_RESULT_SUMMARY")));
                check("steering message survives trimming", messages.stream().anyMatch(m -> correction.equals(m.get("content"))));
                return "Adjusted";
            }
            return "<tool_call>{\"name\":\"read\",\"arguments\":{\"n\":" + n + "}}</tool_call>";
        }, f.registry, false);
        check("long steered run completes", f.run(loop).success);
    }

    private static void testPermanentCancel() throws Exception {
        Fixture f = new Fixture();
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            f.steer("Correction");
            f.run.cancellation.cancel();
            return "Must not complete";
        }, f.registry, false);
        try { f.run(loop); throw new AssertionError("Permanent cancellation swallowed"); }
        catch (CancellationException expected) { check("permanent cancellation wins", !(expected instanceof RunCancellation.SteeredException)); }
    }

    private static ToolCall call(String id, String name) { return new ToolCall(id, name, new JSONObject(), null); }
    private static String textCall(String name) { return "<tool_call>{\"name\":\"" + name + "\",\"arguments\":{}}</tool_call>"; }
    private static boolean contains(List<? extends Map<String, ?>> messages, String text) {
        return messages.stream().anyMatch(m -> String.valueOf(m.get("content")).contains(text));
    }
    private static boolean hasId(List<Map<String, Object>> messages, String id) {
        return messages.stream().anyMatch(m -> "tool".equals(m.get("role")) && id.equals(m.get("tool_call_id")));
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }

    private static class Fixture {
        final AgentRunService service = new AgentRunService();
        final AgentRunService.Run run;
        final ToolRegistry registry = new ToolRegistry();
        final AtomicInteger ready = new AtomicInteger();
        final AtomicInteger applied = new AtomicInteger();
        final AtomicInteger inputId = new AtomicInteger();

        Fixture() throws Exception {
            AtomicReference<SessionEntity> stored = new AtomicReference<>();
            SessionRepository repository = (SessionRepository) Proxy.newProxyInstance(
                    SessionRepository.class.getClassLoader(), new Class<?>[]{SessionRepository.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "insert": stored.set((SessionEntity) args[0]); return 1;
                    case "selectBySessionId":
                        SessionEntity value = stored.get();
                        if (value == null) return null;
                        SessionEntity copy = new SessionEntity(value.getSessionId(), value.getUsername(), value.getJsessionid());
                        copy.setMetadata(value.getMetadata()); return copy;
                    case "updateMetadata": stored.get().setMetadata((String) args[1]); return 1;
                    case "updateLastActive": return 1;
                    default: throw new AssertionError("Unexpected session method: " + method.getName());
                }
            });
            SessionService sessions = new SessionService(); sessions.setRepository(repository);
            sessions.createSession("chat", "alice", "Steering test");
            ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
            for (String name : new String[]{"sessions", "continuations"}) {
                Field field = AgentRunService.class.getDeclaredField(name); field.setAccessible(true);
                field.set(service, name.equals("sessions") ? sessions : continuation);
            }
            run = service.start("chat", "alice", "Original task");
            run.registry = registry;
        }

        void steer(String text) { service.submitInput("chat", "alice", run.id, "input-" + inputId.incrementAndGet(), "steer", text); }
        ToolUseResult run(ToolUseLoop loop) { return run(loop, new ToolUseLoop.StreamSink() {}); }
        ToolUseResult run(ToolUseLoop loop, ToolUseLoop.StreamSink observer) {
            service.attachWorker(run);
            try {
                return loop.runStreaming("Original task", null, new ToolUseLoop.StreamSink() {
                    public void onReady() {
                        check("ready follows enabling steering", service.snapshot("chat", "alice").getBooleanValue("steerable"));
                        ready.incrementAndGet(); observer.onReady();
                    }
                    public void onSteering(JSONArray inputs) { applied.addAndGet(inputs.size()); observer.onSteering(inputs); }
                    public void onText(String text) { observer.onText(text); }
                    public void onToolCall(ToolCall call) { observer.onToolCall(call); }
                    public void onToolResult(ToolCall call, ToolResult result) { observer.onToolResult(call, result); }
                });
            } finally { service.detachWorker(run); }
        }
    }
}
