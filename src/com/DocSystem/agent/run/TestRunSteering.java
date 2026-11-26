package com.DocSystem.agent.run;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.session.ContinuationStore;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises steering and handoffs through real session metadata persistence. */
public class TestRunSteering {
    private static int passed;
    public static void main(String[] args) throws Exception {
        testInputs(); testPersistenceFailures(); testQueueAndRestart(); testHandoffFailures(); testShutdown(); testSkippedTool();
        testPausedHandoff(false); testPausedHandoff(true);
        testQueuedContinuation(); testQueuedOfficeUndo(); testFailedPartialClearsQueue();
        testSteerBeforeToolDispatch(); testSteerAfterToolStarted();
        for (int i = 0; i < 30; i++) { testCloseRace(); testStopHandoffRace(); }
        System.out.println("TestRunSteering: " + passed + " passed, 0 failed");
    }

    private static void testInputs() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run run = f.start();
        reject(IllegalArgumentException.class, () -> f.service.submitInput("a", "bob", run.id, "s", "steer", "correct"));
        reject(IllegalArgumentException.class, () -> f.service.submitInput("a", "alice", "old", "s", "queue", "next"));
        reject(IllegalArgumentException.class, () -> f.input(run, "s", "invalid", "next"));
        reject(IllegalArgumentException.class, () -> f.input(run, "s", "queue", " "));
        reject(IllegalStateException.class, () -> f.input(run, "s", "steer", "correct"));
        f.service.attachWorker(run);
        try {
            AgentRunService.enableSteering();
            JSONObject accepted = f.input(run, "s", "steer", "correct");
            JSONObject retried = f.input(run, "s", "steer", "correct");
            check("duplicate input is idempotent", accepted.getLongValue("version") == retried.getLongValue("version")
                    && retried.getJSONArray("inputs").size() == 1);
            reject(IllegalArgumentException.class, () -> f.input(run, "s", "steer", "different"));
            check("pending steer prevents closing", !AgentRunService.closeSteering());
            JSONArray applied = AgentRunService.takeSteering();
            check("steer is applied once", applied.size() == 1 && AgentRunService.takeSteering().isEmpty());
            check("applied input remains available for history", AgentRunService.appliedSteering().size() == 1);
            check("original query retained", "original".equals(f.snapshot().getString("originalQuery"))
                    && f.snapshot().getString("query").contains("correct"));
            f.service.event(run, event("text", "content", "old partial"));
            f.service.event(run, event("reasoning", "content", "old reasoning"));
            f.service.event(run, event("tool_call", "name", "get_doc"));
            f.service.event(run, event("tool_result", "success", true));
            f.service.event(run, event("steering", "inputs", applied));
            f.service.event(run, event("text", "content", "new answer"));
            JSONObject state = f.snapshot();
            check("interrupted output does not concatenate", "new answer".equals(state.getString("answer"))
                    && state.getString("reasoning").isEmpty());
            check("interrupted output retained separately", "old partial".equals(state.getJSONArray("interruptedOutputs")
                    .getJSONObject(0).getString("answer")));
            check("tool receipts and inputs retained", state.getJSONArray("steps").size() == 1
                    && state.getJSONArray("inputs").size() == 1);
            check("steering closes after application", AgentRunService.closeSteering());
            reject(IllegalStateException.class, () -> f.input(run, "late", "steer", "too late"));
            f.input(run, "q", "queue", "next"); f.service.cancel("a", "alice", run.id);
            check("stop clears pending queue", "cancelled".equals(f.snapshot().getJSONArray("inputs").getJSONObject(1).getString("status")));
        } finally { f.service.detachWorker(run); }
        f.service.finish(run, AgentResponse.ok("done"));
        check("stop does not start next", f.service.startNext(run) == null);
    }

    private static void testPersistenceFailures() throws Exception {
        for (String scenario : new String[]{"submit", "take", "close", "throw"}) {
            Fixture f = new Fixture(); AgentRunService.Run run = f.start(); f.service.attachWorker(run);
            try {
                AgentRunService.enableSteering();
                if ("take".equals(scenario)) f.input(run, "s", "steer", "correct");
                f.repo.dropWrites = !"throw".equals(scenario); f.repo.throwWrites = "throw".equals(scenario);
                reject(IllegalStateException.class, () -> {
                    if ("take".equals(scenario)) AgentRunService.takeSteering();
                    else if ("close".equals(scenario)) AgentRunService.closeSteering();
                    else f.input(run, "s", "steer", "correct");
                });
                check(scenario + " persistence failure stops execution", run.cancellation.isCancelled());
                JSONArray inputs = f.service.inputs(run);
                if ("take".equals(scenario)) {
                    check("failed take retains pending input and signal", inputs.size() == 1
                            && "pending".equals(inputs.getJSONObject(0).getString("status")) && run.cancellation.hasSteer());
                    check("failed take restores query", "original".equals(f.snapshot().getString("query")));
                } else if (!"close".equals(scenario)) {
                    check("failed acceptance does not claim input or signal", inputs.isEmpty() && !run.cancellation.hasSteer());
                }
            } finally { f.service.detachWorker(run); }
        }
    }

    private static void testSkippedTool() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run run = f.start();
        run.registry = new com.DocSystem.agent.tool.ToolRegistry();
        run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                args -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
        f.service.event(run, event("tool_call", "name", "write_file"));
        JSONObject data = new JSONObject(); data.put("steered", true);
        f.service.event(run, event("tool_result", "name", "write_file", "success", false,
                "data", data, "summary", "用户已纠偏，此工具未执行", "rejectedByUser", false));
        JSONObject step = f.snapshot().getJSONArray("steps").getJSONObject(0);
        check("steered tool is not executed", "not_executed".equals(step.getString("status"))
                && !step.getBooleanValue("rejectedByUser"));
        f.service.finish(run, AgentResponse.ok("done"));
        check("steered tool does not make run incomplete", "completed".equals(f.snapshot().getString("status")));
    }

    private static void testSteerBeforeToolDispatch() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run run = f.start();
        f.service.attachWorker(run);
        try { AgentRunService.enableSteering(); } finally { f.service.detachWorker(run); }
        f.service.event(run, event("tool_call", "name", "write_file"));
        f.service.event(run, event("confirm", "confirmToken", "test-token"));
        CountDownLatch saving = new CountDownLatch(1), release = new CountDownLatch(1), checked = new CountDownLatch(1);
        f.repo.entered = saving; f.repo.release = release;
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Boolean> steered = new AtomicReference<>(false);
        AtomicInteger dispatches = new AtomicInteger();
        Thread input = new Thread(() -> {
            try { f.input(run, "s", "steer", "correct before dispatch"); }
            catch (Throwable error) { failure.set(error); }
        });
        Thread dispatch = new Thread(() -> {
            f.service.attachWorker(run);
            try {
                run.cancellation.checkSteer();
                checked.countDown();
                AgentRunService.toolStarted();
                dispatches.incrementAndGet();
            } catch (RunCancellation.SteeredException expected) { steered.set(true); }
            catch (Throwable error) { failure.set(error); }
            finally { f.service.detachWorker(run); }
        });
        input.start(); await(saving); dispatch.start();
        try {
            await(checked);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (dispatch.isAlive() && dispatch.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield();
            check("dispatch waits on run lock after passing outer steer check", dispatch.getState() == Thread.State.BLOCKED);
        } finally { release.countDown(); join(input, dispatch); }
        if (failure.get() != null) throw new AssertionError(failure.get());
        check("steer accepted under run lock prevents tool dispatch", steered.get() && dispatches.get() == 0);
        JSONObject state = f.snapshot();
        check("blocked dispatch preserves confirmation and pending input", state.containsKey("confirmation")
                && "waiting_confirmation".equals(state.getString("status"))
                && "pending".equals(state.getJSONArray("inputs").getJSONObject(0).getString("status")));
        f.service.cancel("a", "alice", run.id); f.service.finish(run, AgentResponse.ok("done"));
    }

    private static void testSteerAfterToolStarted() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run run = f.start();
        f.service.attachWorker(run);
        try { AgentRunService.enableSteering(); } finally { f.service.detachWorker(run); }
        f.service.event(run, event("tool_call", "name", "write_file"));
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread tool = new Thread(() -> {
            f.service.attachWorker(run);
            try {
                AgentRunService.toolStarted(); started.countDown(); await(release);
                run.cancellation.check();
                f.service.event(run, event("tool_result", "name", "write_file", "success", true, "summary", "Written"));
            } catch (Throwable error) { failure.set(error); }
            finally { f.service.detachWorker(run); }
        });
        tool.start();
        try { await(started); f.input(run, "s", "steer", "correct after dispatch"); }
        finally { release.countDown(); join(tool); }
        if (failure.get() != null) throw new AssertionError(failure.get());
        check("already started tool finishes with its receipt", "success".equals(
                f.snapshot().getJSONArray("steps").getJSONObject(0).getString("status")) && !run.cancellation.isCancelled());
        f.service.attachWorker(run);
        try { check("steer remains available after tool finishes", AgentRunService.takeSteering().size() == 1); }
        finally { f.service.detachWorker(run); }
        f.service.finish(run, AgentResponse.ok("done"));
    }

    private static void testQueueAndRestart() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run first = f.start();
        f.input(first, "q1", "queue", "first queued"); f.input(first, "q2", "queue", "second queued");
        f.service.finish(first, AgentResponse.ok("done"));
        check("live handoff snapshot is not restart", "pending".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")));
        reject(IllegalStateException.class, () -> f.service.start("a", "alice", "overtake"));
        reject(IllegalArgumentException.class, () -> f.service.cancel("a", "bob", first.id));
        AgentRunService.Run second = f.service.startNext(first);
        check("queue starts in order", "first queued".equals(f.snapshot().getString("originalQuery")));
        check("run identity advances", f.service.isCurrent(second) && !f.service.isCurrent(first));
        f.service.finish(first, AgentResponse.error("late"));
        check("old finish cannot overwrite next", second.id.equals(f.snapshot().getString("id")));
        check("queue source recorded", "q1".equals(f.snapshot().getString("sourceInputId"))
                && "started".equals(f.service.inputs(first).getJSONObject(0).getString("status")));
        check("duplicate handoff does not start twice", f.service.startNext(first) == null);
        f.service.finish(second, AgentResponse.ok("done")); AgentRunService.Run third = f.service.startNext(second);
        check("second queued input starts", third != null && "second queued".equals(f.snapshot().getString("originalQuery")));
        f.service.finish(third, AgentResponse.ok("done"));
        check("empty queue ends", f.service.startNext(third) == null);
        for (boolean finished : new boolean[]{false, true}) {
            Fixture r = new Fixture(); AgentRunService.Run old = r.start(); r.input(old, "q", "queue", "must not replay");
            if (finished) r.service.finish(old, AgentResponse.ok("done"));
            AgentRunService restarted = service(r.sessions); JSONObject restored = restarted.snapshot("a", "alice");
            check("restart cancels queue (finished=" + finished + ")", "cancelled".equals(restored.getJSONArray("inputs").getJSONObject(0).getString("status")));
            check("restart does not replay old handle", restarted.startNext(old) == null && !restarted.hasActive("a"));
        }
    }

    private static void testQueuedContinuation() throws Exception {
        for (String query : new String[]{"继续", "Create unrelated file"}) {
            Fixture f = new Fixture(); AgentRunService.Run old = f.start();
            old.registry = new ToolRegistry();
            old.registry.register(ToolDefinition.builder("write_file", "Write",
                    args -> { throw new AssertionError("Inherited writes must not execute"); }).isWrite(true).build());
            ToolRegistry registry = old.registry;
            JSONObject written = JSON.parseObject("{vid:1,path:'',name:'written.txt',content:'expected'}");
            JSONObject unknown = JSON.parseObject("{vid:1,path:'',name:'unknown.txt',content:'uncertain'}");
            f.service.event(old, event("tool_call", "name", "write_file", "arguments", written));
            f.service.event(old, event("tool_result", "success", true, "summary", "Written", "verification",
                    JSON.parseObject("{status:'UNVERIFIED',writeAcknowledged:true,reason:'READ_FAILED'}")));
            f.service.event(old, event("tool_call", "name", "write_file", "arguments", unknown));
            f.input(old, "q1", "queue", query);
            f.input(old, "q2", "queue", query);
            AgentResponse response = AgentResponse.ok("Reached turn budget"); response.addMetadata("truncated", true);
            f.service.finish(old, response);
            check("successful partial permits queue", "partial".equals(f.snapshot().getString("status"))
                    && "pending".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")));
            String expectedContext = f.service.continuationContext("a", "alice");
            AgentRunService.Run next = f.service.startNext(old);
            for (int round = 0; round < 2; round++) {
                check("queued turn starts", next != null);
                boolean continuation = "继续".equals(query);
                check("only explicit continuation inherits context", continuation
                        ? expectedContext.equals(next.resumeContext) && next.resumeContext.contains("unknown.txt")
                        : next.resumeContext == null);
                check("only explicit continuation inherits receipts", f.snapshot().getJSONArray("inheritedWriteReceipts").size()
                        == (continuation ? 2 : 0));
                next.registry = registry;
                f.service.attachWorker(next); AgentRunService.beginSegment();
                try {
                    ToolResult cached = AgentRunService.previousWrite("write_file", written);
                    ToolResult blocked = AgentRunService.previousWrite("write_file", unknown);
                    if (continuation) {
                        check("queued continuation reuses successful receipt", cached != null && cached.success);
                        check("queued continuation refuses unknown write", blocked != null && !blocked.success
                                && "WRITE_RECEIPT_UNKNOWN".equals(blocked.verification.getString("reason")));
                        check("registry does not replay successful write", next.registry.execute("write_file", written).success);
                        check("registry does not replay unknown write", !next.registry.execute("write_file", unknown).success);
                        if (round == 0) {
                            check("queued continuation keeps readback debt", "UNVERIFIED".equals(cached.verification.getString("status")));
                            AtomicInteger reads = new AtomicInteger();
                            f.service.verifyInheritedText(next, new com.DocSystem.agent.client.DocSysClient("http://127.0.0.1:1/DocSystem") {
                                @Override public Map<String, Object> getDoc(Integer vid, Long id, String path, String name) {
                                    reads.incrementAndGet();
                                    check("readback targets acknowledged write only", "written.txt".equals(name));
                                    JSONObject data = JSON.parseObject("{vid:1,path:'',name:'written.txt',type:1,docText:'expected'}");
                                    JSONObject result = new JSONObject(); result.put("status", "ok"); result.put("data", data); return result;
                                }
                            });
                            check("queued readback performs one read", reads.get() == 1);
                        }
                        check("readback updates inherited receipt and cache", "VERIFIED".equals(
                                AgentRunService.previousWrite("write_file", written).verification.getString("status"))
                                && "VERIFIED".equals(f.snapshot().getJSONArray("inheritedWriteReceipts").getJSONObject(0)
                                .getJSONObject("verification").getString("status")));
                    } else check("new queued task gets no continuation cache", cached == null && blocked == null);
                } finally { f.service.detachWorker(next); }
                f.service.finish(next, AgentResponse.ok("Done"));
                if (round == 0) {
                    expectedContext = f.service.continuationContext("a", "alice");
                    next = f.service.startNext(next);
                }
            }
        }
    }

    private static void testQueuedOfficeUndo() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run original = f.start();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_edit", "Edit",
                args -> { throw new AssertionError("Undone Office edit must not execute"); }).isWrite(true).build());
        original.registry = registry;
        JSONObject arguments = JSON.parseObject("{vid:1,path:'',name:'one.docx',ops:[{op:'set_paragraph_text',paragraph:0,text:'after'}]}");
        f.service.event(original, event("tool_call", "name", "office_edit", "arguments", arguments));
        f.service.event(original, event("tool_result", "success", true, "verification", JSON.parseObject("{status:'VERIFIED'}")));
        f.service.finish(original, AgentResponse.ok("Edited"));
        f.service.markOfficeRoundUndone("a", "alice", original.id);
        AgentRunService.Run resumed = f.service.start("a", "alice", "继续");
        f.input(resumed, "q", "queue", "继续");
        AgentResponse partial = AgentResponse.ok("Reached turn budget"); partial.addMetadata("status", "partial");
        f.service.finish(resumed, partial);
        AgentRunService.Run queued = f.service.startNext(resumed);
        check("queued continuation retains Office undo context", queued != null && queued.resumeContext.contains("用户已撤销")
                && f.snapshot().getJSONArray("undoneOfficeEdits").size() == 1);
        queued.registry = registry; f.service.attachWorker(queued); AgentRunService.beginSegment();
        try {
            ToolResult blocked = AgentRunService.previousWrite("office_edit", arguments);
            check("queued continuation blocks undone Office edit", blocked != null && !blocked.success
                    && "UNDONE".equals(blocked.verification.getString("status")));
            check("registry never replays undone Office edit", !queued.registry.execute("office_edit", arguments).success);
        } finally { f.service.detachWorker(queued); }
        f.service.finish(queued, AgentResponse.ok("Done"));
    }

    private static void testFailedPartialClearsQueue() throws Exception {
        for (String outcome : new String[]{"fail", "null", "failed", "rejected", "cancelled", "partial", "truncated"}) {
            Fixture f = new Fixture(); AgentRunService.Run run = f.start();
            run.registry = new ToolRegistry();
            run.registry.register(ToolDefinition.builder("write_file", "Write", args -> ToolResult.ok("Written")).isWrite(true).build());
            f.service.event(run, event("tool_call", "name", "write_file", "arguments", JSON.parseObject("{name:'written.txt'}")));
            f.service.event(run, event("tool_result", "success", true, "summary", "Written"));
            f.input(run, "q1", "queue", "继续"); f.input(run, "q2", "queue", "next");
            AgentResponse response = AgentResponse.ok("Done");
            if ("truncated".equals(outcome)) response.addMetadata("truncated", true);
            else response.addMetadata("status", outcome);
            if ("fail".equals(outcome)) f.service.fail(run, "Execution crashed after a successful write");
            else f.service.finish(run, "null".equals(outcome) ? null : response);
            JSONObject state = f.snapshot();
            boolean canContinue = "partial".equals(outcome) || "truncated".equals(outcome);
            if ("fail".equals(outcome) || "failed".equals(outcome) || "null".equals(outcome)) {
                check(outcome + " still reports prior successful work as partial", "partial".equals(state.getString("status")));
            }
            for (Object item : state.getJSONArray("inputs")) {
                check(outcome + " queue matches original execution outcome", (canContinue ? "pending" : "cancelled")
                        .equals(((JSONObject) item).getString("status")));
            }
            AgentRunService.Run next = f.service.startNext(run);
            check(outcome + " starts only successful partial", canContinue == (next != null));
            if (next != null) { f.service.cancel("a", "alice", next.id); f.service.finish(next, AgentResponse.ok("done")); }
        }
    }

    private static void testHandoffFailures() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run first = f.start();
        f.input(first, "q", "queue", "next"); f.service.finish(first, AgentResponse.ok("done")); f.repo.dropWrites = true;
        reject(IllegalStateException.class, () -> f.service.startNext(first));
        check("failed next save releases slot", !f.service.hasActive("a"));
        check("failed next save retains handoff", "pending".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")));
        f.repo.dropWrites = false; AgentRunService.Run retry = f.service.startNext(first);
        check("failed next save can retry", retry != null && "next".equals(f.snapshot().getString("originalQuery")));
        f.service.finish(retry, AgentResponse.ok("done"));
        for (String scenario : new String[]{"finish", "stop"}) {
            Fixture r = new Fixture(); AgentRunService.Run run = r.start(); r.input(run, "q", "queue", "must not start");
            if ("stop".equals(scenario)) r.service.finish(run, AgentResponse.ok("done"));
            r.repo.dropWrites = true;
            reject(IllegalStateException.class, () -> {
                if ("stop".equals(scenario)) r.service.cancel("a", "alice", run.id);
                else r.service.finish(run, AgentResponse.ok("done"));
            });
            check(scenario + " failure blocks queued execution", r.service.startNext(run) == null);
            r.repo.dropWrites = false; JSONObject state = r.snapshot();
            if ("stop".equals(scenario)) state = r.service.cancel("a", "alice", run.id);
            check(scenario + " failure leaves no replayable queue", "cancelled".equals(state.getJSONArray("inputs").getJSONObject(0).getString("status")));
        }
    }

    private static void testShutdown() throws Exception {
        for (boolean fail : new boolean[]{false, true}) {
            Fixture f = new Fixture(); AgentRunService.Run run = f.start();
            f.input(run, "q", "queue", "must not start"); f.service.finish(run, AgentResponse.ok("done"));
            f.repo.dropWrites = fail; f.service.shutdown(); f.repo.dropWrites = false;
            check("shutdown prevents next (save fails=" + fail + ")", f.service.startNext(run) == null && !f.service.hasActive("a"));
            check("shutdown cancels waiting inputs", "cancelled".equals(f.service.inputs(run).getJSONObject(0).getString("status")));
            check("shutdown snapshot never replays", "cancelled".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")));
            reject(IllegalStateException.class, () -> f.service.start("a", "alice", "new"));
        }
    }

    private static void testCloseRace() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run run = f.start(); f.service.attachWorker(run);
        try { AgentRunService.enableSteering(); } finally { f.service.detachWorker(run); }
        CountDownLatch go = new CountDownLatch(1); AtomicReference<Boolean> closed = new AtomicReference<>(), accepted = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread close = new Thread(() -> {
            f.service.attachWorker(run);
            try { await(go); closed.set(AgentRunService.closeSteering()); }
            catch (Throwable error) { failure.set(error); } finally { f.service.detachWorker(run); }
        });
        Thread input = new Thread(() -> {
            try { await(go); f.input(run, "s", "steer", "correct"); accepted.set(true); }
            catch (IllegalStateException expected) { accepted.set(false); } catch (Throwable error) { failure.set(error); }
        });
        close.start(); input.start(); go.countDown(); join(close, input);
        if (failure.get() != null) throw new AssertionError(failure.get());
        check("close/input accepts or closes, never both", accepted.get() != closed.get());
        if (accepted.get()) {
            f.service.attachWorker(run);
            try { check("racing input remains consumable", AgentRunService.hasSteering() && AgentRunService.takeSteering().size() == 1 && AgentRunService.closeSteering()); }
            finally { f.service.detachWorker(run); }
        } else check("rejected input not retained", f.service.inputs(run).isEmpty());
        f.service.finish(run, AgentResponse.ok("done"));
    }

    private static void testPausedHandoff(boolean shutdown) throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run old = f.start();
        f.input(old, "q", "queue", "next"); f.input(old, "q2", "queue", "later");
        f.service.finish(old, AgentResponse.ok("done"));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        f.repo.entered = entered; f.repo.release = release;
        AtomicReference<AgentRunService.Run> next = new AtomicReference<>();
        AtomicReference<JSONObject> snapshot = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread handoff = new Thread(() -> {
            try { next.set(f.service.startNext(old)); } catch (Throwable error) { failure.set(error); }
        });
        Thread observer = new Thread(() -> {
            try { if (shutdown) f.service.shutdown(); else snapshot.set(f.snapshot()); }
            catch (Throwable error) { failure.set(error); }
        });
        handoff.start(); await(entered); observer.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (observer.isAlive() && observer.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield();
            check("observer waits for durable handoff (shutdown=" + shutdown + ")", observer.getState() == Thread.State.WAITING);
        } finally { release.countDown(); join(handoff, observer); }
        if (failure.get() != null) throw new AssertionError(failure.get());
        if (shutdown) {
            check("shutdown during save prevents dispatch", next.get() == null && !f.service.hasActive("a"));
            check("shutdown during save cancels remaining inputs", "cancelled".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")));
        } else {
            check("snapshot sees committed next identity", next.get().id.equals(snapshot.get().getString("id")));
            check("snapshot does not cancel next queue", "pending".equals(snapshot.get().getJSONArray("inputs").getJSONObject(0).getString("status")));
            f.service.cancel("a", "alice", next.get().id); f.service.finish(next.get(), AgentResponse.ok("done"));
        }
    }

    private static void testStopHandoffRace() throws Exception {
        Fixture f = new Fixture(); AgentRunService.Run old = f.start();
        f.input(old, "q", "queue", "next"); f.service.finish(old, AgentResponse.ok("done"));
        CountDownLatch go = new CountDownLatch(1); AtomicReference<AgentRunService.Run> next = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>(); AtomicReference<Boolean> staleStop = new AtomicReference<>(false);
        Thread start = new Thread(() -> { try { await(go); next.set(f.service.startNext(old)); } catch (Throwable error) { failure.set(error); } });
        Thread stop = new Thread(() -> {
            try { await(go); f.service.cancel("a", "alice", old.id); }
            catch (IllegalArgumentException expected) { staleStop.set(true); } catch (Throwable error) { failure.set(error); }
        });
        start.start(); stop.start(); go.countDown(); join(start, stop);
        if (failure.get() != null) throw new AssertionError(failure.get());
        check("stop/handoff preserves identity", (next.get() == null && !staleStop.get()
                && "cancelled".equals(f.snapshot().getJSONArray("inputs").getJSONObject(0).getString("status")))
                || (next.get() != null && staleStop.get() && f.service.isCurrent(next.get()) && !next.get().cancellation.isCancelled()));
        if (next.get() != null) f.service.finish(next.get(), AgentResponse.ok("done"));
    }

    private static class Fixture {
        final Repo repo = new Repo(); final SessionService sessions = new SessionService(); final AgentRunService service;
        Fixture() throws Exception { sessions.setRepository(repo); sessions.createSession("a", "alice", "Test"); service = service(sessions); }
        AgentRunService.Run start() { return service.start("a", "alice", "original"); }
        JSONObject snapshot() { return service.snapshot("a", "alice"); }
        JSONObject input(AgentRunService.Run run, String id, String mode, String text) { return service.submitInput("a", "alice", run.id, id, mode, text); }
    }
    private static AgentRunService service(SessionService sessions) throws Exception {
        AgentRunService service = new AgentRunService(); ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        for (String name : new String[]{"sessions", "continuations"}) {
            Field field = AgentRunService.class.getDeclaredField(name); field.setAccessible(true);
            field.set(service, "sessions".equals(name) ? sessions : continuation);
        }
        return service;
    }
    private static JSONObject event(String type, Object... pairs) {
        JSONObject event = new JSONObject(); event.put("type", type);
        for (int i = 0; i < pairs.length; i += 2) event.put((String) pairs[i], pairs[i + 1]); return event;
    }
    private static void reject(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); } catch (Throwable error) {
            if (!type.isInstance(error)) throw new AssertionError("Unexpected exception", error);
            passed++; return;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
    private static void check(String message, boolean condition) { if (!condition) throw new AssertionError(message); passed++; }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(3, TimeUnit.SECONDS)) throw new AssertionError("Latch timed out"); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }
    private static void join(Thread... threads) throws InterruptedException {
        for (Thread thread : threads) { thread.join(4000); if (thread.isAlive()) throw new AssertionError("Thread timed out"); }
    }
    private static class Repo implements SessionRepository {
        final Map<String, SessionEntity> sessions = new ConcurrentHashMap<>(); volatile boolean dropWrites, throwWrites;
        volatile CountDownLatch entered, release;
        @Override public SessionEntity selectBySessionId(String id) {
            SessionEntity saved = sessions.get(id); if (saved == null) return null;
            SessionEntity copy = new SessionEntity(id, saved.getUsername(), saved.getJsessionid()); copy.setMetadata(saved.getMetadata()); return copy;
        }
        @Override public List<SessionEntity> selectByUsername(String username) { return Collections.emptyList(); }
        @Override public int insert(SessionEntity session) { sessions.put(session.getSessionId(), session); return 1; }
        @Override public int updateLastActive(String id, LocalDateTime time) { return 1; }
        @Override public int updateMetadata(String id, String metadata) {
            CountDownLatch gate = entered;
            if (gate != null) { entered = null; gate.countDown(); await(release); }
            if (throwWrites) throw new IllegalStateException("Injected storage failure");
            if (!dropWrites) sessions.get(id).setMetadata(metadata); return 0;
        }
        @Override public int deleteBySessionId(String id) { sessions.remove(id); return 1; }
        @Override public int deleteInactiveBefore(LocalDateTime time) { return 0; }
        @Override public long count() { return sessions.size(); }
    }
}
