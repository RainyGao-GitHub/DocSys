package com.DocSystem.agent.run;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.session.ContinuationStore;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Collections;
import com.DocSystem.agent.llm.StreamChunk;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

/** Uses the real session metadata persistence path with a detached in-memory repository. */
public class TestAgentRunService {
    private static int passed;

    public static void main(String[] args) throws Exception {
        Repo repo = new Repo();
        SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("a", "alice", "Run test");
        sessions.createSession("b", "bob", "Other user");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        try { service.start("a", "bob", "bad"); throw new AssertionError("Cross-user start"); }
        catch (IllegalArgumentException expected) { passed++; }
        AgentRunService.Run run = service.start("a", "alice", "Create and read a document");
        run.registry = new com.DocSystem.agent.tool.ToolRegistry();
        run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                arguments -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
        check("durable running state", "running".equals(service.snapshot("a", "alice").getString("status")));
        try { service.start("a", "alice", "duplicate"); throw new AssertionError("Concurrent same-chat run"); }
        catch (IllegalStateException expected) { passed++; }
        service.event(run, event("tool_call", "name", "write_file", "arguments", JSON.parseObject("{\"name\":\"one.txt\"}")));
        service.event(run, event("tool_result", "success", true, "summary", "Created one.txt"));
        service.event(run, event("tool_call", "name", "write_file", "arguments", JSON.parseObject("{\"name\":\"two.txt\"}")));
        service.event(run, event("confirm", "confirmToken", "private-token", "message", "Preview body"));
        JSONObject waiting = service.snapshot("a", "alice");
        check("waiting state", "waiting_confirmation".equals(waiting.getString("status")));
        check("confirmation preview restored", "Preview body".equals(waiting.getJSONObject("confirmation").getString("message")));
        try { service.snapshot("a", "bob"); throw new AssertionError("Cross-user snapshot"); }
        catch (IllegalArgumentException expected) { passed++; }
        try { service.cancel("a", "alice", "wrong-run"); throw new AssertionError("Stale cancellation"); }
        catch (IllegalArgumentException expected) { passed++; }
        service.cancel("a", "alice", run.id);
        check("cancel signal", run.cancellation.isCancelled());
        service.fail(run, "stopped");
        JSONObject stopped = service.snapshot("a", "alice");
        check("cancelled state", "cancelled".equals(stopped.getString("status")));
        check("completed step retained", "success".equals(stopped.getJSONArray("steps").getJSONObject(0).getString("status")));
        check("waiting approval was not executed", "not_executed".equals(stopped.getJSONArray("steps").getJSONObject(1).getString("status")));
        check("confirmation removed", !stopped.containsKey("confirmation"));
        check("cancellation releases active slot", !service.hasActive("a"));
        check("continuation retains exact targets", service.continuationContext("a", "alice").contains("two.txt"));
        check("continuation prevents successful writes repeating", service.continuationContext("a", "alice").contains("不得重复已成功写入"));
        AgentRunService.Run continued = service.start("a", "alice", "继续");
        service.attachWorker(continued); AgentRunService.beginSegment();
        check("explicit continuation does not replay successful write", AgentRunService.previousWrite("write_file",
                JSON.parseObject("{\"name\":\"one.txt\"}")) != null);
        service.detachWorker(continued); service.finish(continued, AgentResponse.ok("continued"));
        AgentRunService.Run bob = service.start("b", "bob", "Other task");
        check("other task not cancelled", !bob.cancellation.isCancelled());
        service.finish(bob, AgentResponse.ok("Finished"));
        check("success state", "completed".equals(service.snapshot("b", "bob").getString("status")));

        AgentRunService.Run approved = service.start("b", "bob", "Approve then execute");
        service.event(approved, event("tool_call", "name", "write_file", "arguments", new JSONObject()));
        service.event(approved, event("confirm", "confirmToken", "approved-token"));
        service.attachWorker(approved);
        AgentRunService.toolStarted();
        service.detachWorker(approved);
        JSONObject executing = service.snapshot("b", "bob");
        check("approved action clears stale confirmation before dispatch", !executing.containsKey("confirmation"));
        AgentRunService restartedWhileWriting = service(sessions, continuation);
        JSONObject unknownWrite = restartedWhileWriting.snapshot("b", "bob");
        check("restart after approval is unknown, not unexecuted", "unknown".equals(unknownWrite.getJSONArray("steps").getJSONObject(0).getString("status")));

        AgentRunService.Run restarted = service.start("a", "alice", "Interrupted task");
        service.event(restarted, event("tool_call", "name", "move_doc", "arguments", JSON.parseObject("{\"srcName\":\"one.txt\"}")));
        AgentRunService afterRestart = service(sessions, continuation);
        JSONObject interrupted = afterRestart.snapshot("a", "alice");
        check("restart reports interrupted", "interrupted".equals(interrupted.getString("status")));
        check("restart never replays", !afterRestart.hasActive("a"));
        check("restart marks in-flight unknown", "unknown".equals(interrupted.getJSONArray("steps").getJSONObject(0).getString("status")));
        check("restart status persisted", SessionService.metaValueOf(repo.sessions.get("a").getMetadata(), "agentRun").contains("interrupted"));
        check("title survives run updates", "Run test".equals(SessionService.titleFromMetadata(repo.sessions.get("a").getMetadata())));
        check("restart discards pending approval", !interrupted.containsKey("confirmation"));
        AgentRunService.Run next = afterRestart.start("a", "alice", "Continue after review");
        next.cancellation.bind();
        next.cancellation.cancel();
        try { afterRestart.attachWorker(next); throw new AssertionError("Cancelled queued run started"); }
        catch (CancellationException expected) { passed++; }
        finally { afterRestart.detachWorker(next); }
        check("worker context cleared", RunCancellation.current() == null);
        afterRestart.fail(next, "cancelled");
        AgentRunService.Run replay = afterRestart.start("a", "alice", "Retry a task");
        afterRestart.attachWorker(replay);
        AgentRunService.beginSegment();
        JSONObject argsA = JSON.parseObject("{\"vid\":1,\"name\":\"once.txt\"}");
        com.DocSystem.agent.tool.ToolResult receipt = com.DocSystem.agent.tool.ToolResult.ok("already written");
        AgentRunService.rememberWrite("write_file", argsA, receipt);
        check("same segment may intentionally repeat", AgentRunService.previousWrite("write_file", argsA) == null);
        AgentRunService.beginSegment();
        check("retry segment reuses completed write receipt", AgentRunService.previousWrite("write_file", argsA) == receipt);
        JSONObject changed = JSON.parseObject("{\"vid\":1,\"name\":\"new.txt\"}");
        check("changed arguments still execute", AgentRunService.previousWrite("write_file", changed) == null);
        AgentRunService.rememberUncertainWrite("write_file", changed);
        check("unknown receipt blocks repeated write in same segment", !AgentRunService.previousWrite("write_file", changed).success);
        AgentRunService.beginSegment();
        check("unknown receipt also blocks retry segment", !AgentRunService.previousWrite("write_file", changed).success);
        afterRestart.detachWorker(replay);
        afterRestart.finish(replay, AgentResponse.ok("done"));
        AgentRunService.Run fresh = afterRestart.start("a", "alice", "New task");
        afterRestart.attachWorker(fresh); AgentRunService.beginSegment();
        check("new task does not inherit replay receipts", AgentRunService.previousWrite("write_file", argsA) == null);
        afterRestart.detachWorker(fresh); afterRestart.finish(fresh, AgentResponse.ok("done"));

        repo.dropWrites = true;
        try { afterRestart.start("a", "alice", "Must not start"); throw new AssertionError("Ignored failed persistence"); }
        catch (IllegalStateException expected) { passed++; }
        check("failed persistence releases slot", !afterRestart.hasActive("a"));
        testRefreshCompletionRace();
        testInterruptedSnapshotAndNewRunRace();
        testLearningFailureKeepsResult();
        testReceiptCompletionStates();
        testResolvedWriteProgressNotice();
        testRecoveredReads();
        testUnknownWriteContinuation();
        testUnverifiedWriteContinuation();
        testReadOnlyContinuationVerification();
        testVerifiedWriteCannotHideEarlierEffects();
        testOfficeUndoContinuation();
        testInheritedOfficeUndo();
        testOfficeUndoAccessAndPersistence();
        testOfficePostconditionRecovery();
        testOfficeSettlementByTarget();
        testPresentationAcknowledgedRetry();
        testOfficeUnknownAndFormatRecovery();
        testOfficeInsertAndPartitions();
        testStructuredContinuation();
        testContinuationKeepsExplicitNulls();
        testOfficeValidationRejections();
        testOfficeReconcileBoundaries();
        testOfficeGeometryAndListRecovery();
        testOfficeDeleteRecovery();
        testOfficeUnappliedOutcomes();
        testPresentationMutationRecovery();
        testWordWorkingSetRecovery();
        testWordAcknowledgedRetry();
        testSpreadsheetWorkingSetRecovery();
        testSpreadsheetP1Readback();
        testSpreadsheetDrawingSupersession();
        testSpreadsheetSkippedInsertions();
        testSpreadsheetPreconditionRepair();
        testSpreadsheetRangeReadback();
        testSpreadsheetPivotReadback();
        testSpreadsheetTableFilterReadback();
        testSpreadsheetRejectedTargetAndNulls();
        testOfficeReceiptEvidence();
        testOfficePartialRepairEvidence();
        testPresentationExtendedPostconditions();
        testOfficeMediaAndDimensionEvidence();
        testOfficeReviewCorrections();
        testDetachedSpecialKeys();
        testWorkflowArrayResult();
        testFatalLifecycle();
        testOfficeHandoffGate();
        System.out.println("TestAgentRunService: " + passed + " passed, 0 failed");
    }

    private static void testFatalLifecycle() throws Exception {
        for (String phase : new String[]{"start", "prepare", "persist", "persist-error", "detach"}) {
            Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
            sessions.createSession("fatal", "alice", "Fatal lifecycle");
            ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
            AgentRunService service = service(sessions, continuation);
            com.DocSystem.agent.monitoring.AgentMetrics metrics = new com.DocSystem.agent.monitoring.AgentMetrics(
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            Field metricField = AgentRunService.class.getDeclaredField("metrics"); metricField.setAccessible(true);
            metricField.set(service, metrics);
            Error fatal = new AssertionError("Synthetic fatal lifecycle failure");
            if ("start".equals(phase)) {
                repo.failure = fatal;
                try { service.start("fatal", "alice", "must not start"); throw new IllegalStateException("Error hidden"); }
                catch (Error actual) { check("start propagates original Error", actual == fatal); }
                check("start Error releases active slot", !service.hasActive("fatal"));
                continue;
            }
            AgentRunService.Run run = service.start("fatal", "alice", "one action");
            service.submitInput("fatal", "alice", run.id, "q", "queue", "must not execute");
            run.registry = new com.DocSystem.agent.tool.ToolRegistry();
            service.attachWorker(run);
            try {
                if ("detach".equals(phase)) {
                    run.cancellation.register(new Process() {
                        @Override public java.io.OutputStream getOutputStream() { return null; }
                        @Override public java.io.InputStream getInputStream() { return null; }
                        @Override public java.io.InputStream getErrorStream() { return null; }
                        @Override public int waitFor() { return 0; }
                        @Override public int exitValue() { return 0; }
                        @Override public void destroy() { }
                        @Override public Process destroyForcibly() { throw fatal; }
                    });
                    service.detachWorker(run);
                } else {
                    if ("persist-error".equals(phase)) repo.failure = fatal;
                    if ("persist".equals(phase)) repo.dropWrites = true;
                    service.finish(run, "prepare".equals(phase) ? new AgentResponse() {
                        @Override public boolean isSuccess() { throw fatal; }
                    } : AgentResponse.ok("completed action"));
                }
                throw new IllegalStateException("Failure hidden");
            } catch (Error actual) {
                check(phase + ": original Error propagates", actual == fatal);
            } catch (IllegalStateException actual) {
                check(phase + ": persistence failure propagates", "persist".equals(phase)
                        && actual.getMessage().contains("无法保存任务进度"));
            } finally { service.detachWorker(run); }
            check(phase + ": active released", !service.hasActive("fatal"));
            check(phase + ": queue cannot start", service.startNext(run) == null);
            check(phase + ": registry released", run.registry == null);
            check(phase + ": thread context released", AgentRunService.current() == null && RunCancellation.current() == null);
            Field worker = AgentRunService.Run.class.getDeclaredField("worker"); worker.setAccessible(true);
            check(phase + ": worker cleared", worker.get(run) == null);
            Field activeMetrics = com.DocSystem.agent.monitoring.AgentMetrics.class.getDeclaredField("activeRuns");
            activeMetrics.setAccessible(true);
            check(phase + ": metric released", ((java.util.Set<?>) activeMetrics.get(metrics)).isEmpty());
            check(phase + ": session lock released", locks(service).isEmpty());
            repo.failure = null; repo.dropWrites = false;
        }
    }

    private static void testResolvedWriteProgressNotice() throws Exception {
        for (String result : new String[]{"review-unavailable", "review-incomplete", "model-failed", "later-read-failed",
                "continued-review", "superseded-read"}) {
            OfficeFixture f = new OfficeFixture();
            f.edit(textOps(1), "a", ppt(1,1));
            check(result + " has resolved Office write", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
            if ("continued-review".equals(result)) {
                AgentResponse first = AgentResponse.ok("More work");first.addMetadata("status","partial");
                f.service.finish(f.run,first);f.next();
            }
            AgentResponse response = AgentResponse.ok("Original result");
            if ("later-read-failed".equals(result)) {
                f.service.event(f.run,event("tool_call","name","get_doc","arguments",new JSONObject()));
                f.service.event(f.run,event("tool_result","success",false,"error","Failed read"));
            } else if ("superseded-read".equals(result)) {
                // 读取超时（带核验记录，不算 optional read failure）→ 同参数重读成功：目标已达成，失败只是历史。
                JSONObject args = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}");
                f.service.event(f.run,event("tool_call","name","get_doc","arguments",args));
                f.service.event(f.run,event("tool_result","success",false,"error","ACTION_TIMEOUT",
                        "verification",JSON.parseObject("{status:'UNVERIFIED',reason:'READ_RECEIPT_FAILED'}")));
                f.service.event(f.run,event("tool_call","name","get_doc","arguments",JSON.parseObject(args.toJSONString())));
                f.service.event(f.run,event("tool_result","success",true,"summary","Re-read after timeout"));
            } else if ("model-failed".equals(result)) response.setSuccess(false);
            else if ("review-incomplete".equals(result)) {
                response.addMetadata("status","partial");
                response.addMetadata("completionReview",JSON.parseObject("{status:'INCOMPLETE'}"));
            } else {
                // 复核自身没跑成（UNVERIFIED）：新版 TaskCompletionReview 不再伪造成 partial，
                // 由 finish() 按步骤回执归为 completed_with_warnings。
                response.addMetadata("completionReview",JSON.parseObject("{status:'UNVERIFIED'}"));
            }
            f.service.finish(f.run,response);
            if ("later-read-failed".equals(result)) {
                check("failed optional read preserves a completed write", "completed".equals(f.state().getString("status")));
                continue;
            }
            if ("superseded-read".equals(result)) {
                check("retried read failure after timeout no longer vetoes completion",
                        "completed".equals(f.state().getString("status")));
                continue;
            }
            if ("review-unavailable".equals(result) || "continued-review".equals(result)) {
                check(result + " downgrades to completed_with_warnings instead of partial",
                        "completed_with_warnings".equals(f.state().getString("status")));
                check(result + " states the actual completion-review failure",
                        response.getMessage().contains("收尾检查未取得有效结果")
                                && response.getMessage().contains("无需重做"));
                continue;
            }
            check(result + " stays partial after a known write","partial".equals(f.state().getString("status")));
            check(result + " never claims no successful write",!response.getMessage().contains("没有成功的写入")
                    && response.getMessage().contains("已成功"));
        }
    }

    private static void testOfficeUndoContinuation() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("undo", "alice", "Office undo");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AtomicInteger edits = new AtomicInteger();
        com.DocSystem.agent.tool.ToolRegistry registry = new com.DocSystem.agent.tool.ToolRegistry();
        registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit", args -> {
            edits.incrementAndGet(); return com.DocSystem.agent.tool.ToolResult.ok("Edited");
        }).isWrite(true).build());
        registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                args -> { throw new AssertionError("Unrelated successful write must not be replayed"); }).isWrite(true).build());
        JSONObject office = JSON.parseObject("{vid:1,path:'',name:'one.docx',ops:[{op:'set_paragraph_text',paragraph:0,expectedText:'before',text:'after'}]}");
        JSONObject text = JSON.parseObject("{vid:1,path:'',name:'kept.txt',content:'keep'}");
        AgentRunService.Run original = service.start("undo", "alice", "Edit office and write text");
        original.registry = registry;
        service.event(original, event("tool_call", "name", "office_edit", "arguments", office));
        service.event(original, event("tool_result", "success", true, "summary", "Office edit accepted",
                "data", JSON.parseObject("{complete:true,applied:1,results:[{index:0,op:'set_paragraph_text',status:'applied'}]}"),
                "verification", JSON.parseObject("{status:'VERIFIED',scope:'LIVE_EDITOR',liveEditor:{status:'APPLIED'}}")));
        service.event(original, event("tool_call", "name", "write_file", "arguments", text));
        service.event(original, event("tool_result", "success", true, "summary", "Text kept"));
        AgentResponse done = AgentResponse.ok("Everything completed");
        done.addMetadata("completionReview", JSON.parseObject("{status:'MODEL_REVIEWED'}"));
        service.finish(original, done);
        check("office undo starts from a completed run", "completed".equals(service.snapshot("undo", "alice").getString("status")));
        continuation.savePending("undo", "Office edit accepted", "success office_edit", 1, 1);
        AgentRunService undoService = service;
        service.whileIdle("undo", "alice", () -> { undoService.markOfficeRoundUndone("undo", "alice", original.id); return null; });
        JSONObject state = service.snapshot("undo", "alice");
        JSONObject undone = state.getJSONArray("steps").getJSONObject(0);
        check("office undo invalidates the source step", "undone".equals(undone.getString("status"))
                && original.id.equals(undone.getString("runId")));
        JSONObject data = undone.getJSONObject("data");
        check("office undo invalidates operation data", "undone".equals(data.getString("status")) && !data.getBooleanValue("complete")
                && data.getIntValue("applied") == 0 && "undone".equals(data.getJSONArray("results").getJSONObject(0).getString("status")));
        check("office undo removes old verified evidence", "UNDONE".equals(undone.getJSONObject("verification").getString("status"))
                && !undone.getJSONObject("verification").containsKey("liveEditor"));
        check("office undo leaves unrelated write intact", "success".equals(state.getJSONArray("steps").getJSONObject(1).getString("status")));
        check("office undo notice names the round and forbids restoring its edits", state.getString("message").contains("撤销本轮 Office 修改")
                && state.getString("message").contains("不得恢复已撤销内容"));
        check("office undo has its own terminal status", "undone".equals(state.getString("status"))
                && "undone".equals(state.getJSONObject("meta").getString("status")) && !state.getJSONObject("meta").containsKey("completionReview"));
        check("office undo clears stale pending success summary", continuation.takeContinuationContext("undo", "继续") == null);
        check("fresh continuation cannot treat undone work as missing", service.continuationContext("undo", "alice")
                .contains("不得作为缺失步骤恢复或重新执行"));
        long version = state.getLongValue("version");
        service.markOfficeRoundUndone("undo", "alice", original.id);
        check("duplicate undo acknowledgement is idempotent", service.snapshot("undo", "alice").getLongValue("version") == version);
        for (int attempt = 0; attempt < 3; attempt++) {
            service = service(sessions, continuation);
            check("restart keeps undo instructions", service.continuationContext("undo", "alice").contains("不得作为缺失步骤恢复或重新执行"));
            AgentRunService.Run next = service.start("undo", "alice", "继续"); next.registry = registry;
            JSONArray inherited = service.snapshot("undo", "alice").getJSONArray("inheritedWriteReceipts");
            for (Object value : inherited) check("continuation excludes undone success receipts",
                    !"office_edit".equals(((JSONObject) value).getString("name")));
            if (attempt == 0) check("other successful write is still inherited", inherited.size() == 1
                    && "write_file".equals(inherited.getJSONObject(0).getString("name")));
            service.attachWorker(next); AgentRunService.beginSegment();
            try {
                com.DocSystem.agent.tool.ToolResult blocked = registry.execute("office_edit", office);
                check("explicit continuation blocks reapplying user-undone edit", !blocked.success && edits.get() == 0
                        && "USER_UNDONE".equals(blocked.verification.getString("reason")));
                if (attempt == 0) check("other write still returns its success receipt", registry.execute("write_file", text).success);
                AgentRunService.beginSegment();
                check("retry segment cannot restore undone edit", !registry.execute("office_edit", office).success && edits.get() == 0);
                service.finish(next, AgentResponse.ok("Finished remaining work without restoring undone edits"));
                check("undone edit is not a failed required write on continuation", "completed".equals(service.snapshot("undo", "alice").getString("status")));
            } finally { service.detachWorker(next); }
        }
        AgentRunService.Run fresh = service.start("undo", "alice", "Please explicitly apply the edit again"); fresh.registry = registry;
        service.attachWorker(fresh); AgentRunService.beginSegment();
        try {
            check("separate explicit task may request the edit again", registry.execute("office_edit", office).success && edits.get() == 1);
        } finally { service.detachWorker(fresh); service.finish(fresh, AgentResponse.ok("Done")); }
        check("office undo releases coordination locks", locks(service).isEmpty());
    }

    private static void testInheritedOfficeUndo() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("inherited-undo", "alice", "Inherited office undo");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        com.DocSystem.agent.tool.ToolRegistry registry = new com.DocSystem.agent.tool.ToolRegistry();
        registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit",
                args -> { throw new AssertionError("Inherited Office edit must not execute"); }).isWrite(true).build());
        JSONObject first = JSON.parseObject("{vid:1,path:'',name:'first.docx',ops:['first']}");
        JSONObject second = JSON.parseObject("{vid:1,path:'',name:'second.docx',ops:['second']}");
        AgentRunService.Run original = service.start("inherited-undo", "alice", "Edit first"); original.registry = registry;
        service.event(original, event("tool_call", "name", "office_edit", "arguments", first));
        service.event(original, event("tool_result", "success", true, "summary", "First applied",
                "verification", JSON.parseObject("{status:'VERIFIED'}")));
        AgentResponse partial = AgentResponse.ok("Continue later"); partial.addMetadata("status", "partial");
        service.finish(original, partial);
        JSONObject stored = service.snapshot("inherited-undo", "alice");
        stored.getJSONArray("steps").getJSONObject(0).remove("runId");
        sessions.putMetaJson("inherited-undo", "agentRun", stored);
        AgentRunService.Run next = service.start("inherited-undo", "alice", "继续"); next.registry = registry;
        service.attachWorker(next); AgentRunService.beginSegment();
        try {
            service.event(next, event("tool_call", "name", "office_edit", "arguments", first));
            com.DocSystem.agent.tool.ToolResult cached = registry.execute("office_edit", first);
            check("continued edit reuses original success before undo", cached.success);
            service.event(next, event("tool_result", "success", cached.success, "summary", cached.summary,
                    "data", cached.data, "verification", cached.verification));
        } finally { service.detachWorker(next); }
        service.event(next, event("tool_call", "name", "office_edit", "arguments", second));
        service.event(next, event("tool_result", "success", true, "summary", "Second applied",
                "verification", JSON.parseObject("{status:'VERIFIED'}")));
        service.event(next, event("tool_call", "name", "get_doc", "arguments", new JSONObject()));
        service.event(next, event("tool_result", "success", false));
        AgentResponse incomplete = AgentResponse.ok("Partial");
        incomplete.addMetadata("status", "partial");
        service.finish(next, incomplete);
        service = service(sessions, continuation);
        JSONObject beforeUndo = service.snapshot("inherited-undo", "alice");
        check("cached copy retains original round identity", original.id.equals(beforeUndo.getJSONArray("steps").getJSONObject(0).getString("runId")));
        check("inherited receipt retains original round identity", original.id.equals(beforeUndo.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getString("runId")));
        long version = beforeUndo.getLongValue("version");
        service.markOfficeRoundUndone("inherited-undo", "alice", next.id + "-wrong");
        check("unknown round cannot invalidate inherited receipts", service.snapshot("inherited-undo", "alice").getLongValue("version") == version);
        service.markOfficeRoundUndone("inherited-undo", "alice", original.id);
        JSONObject state = service.snapshot("inherited-undo", "alice");
        check("undo does not hide unrelated incomplete work", "partial".equals(state.getString("status")));
        check("old round undo invalidates inherited receipt", "undone".equals(state.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getString("status")));
        check("old round undo invalidates copied cached receipt", "undone".equals(state.getJSONArray("steps").getJSONObject(0).getString("status")));
        check("old round undo leaves newer round edit intact", "success".equals(state.getJSONArray("steps").getJSONObject(1).getString("status"))
                && next.id.equals(state.getJSONArray("steps").getJSONObject(1).getString("runId")));
        AgentRunService.Run last = service.start("inherited-undo", "alice", "继续"); last.registry = registry;
        state = service.snapshot("inherited-undo", "alice");
        check("only non-undone Office success is inherited", state.getJSONArray("inheritedWriteReceipts").size() == 1
                && second.equals(state.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getJSONObject("arguments")));
        service.attachWorker(last); AgentRunService.beginSegment();
        try {
            check("inherited original round cannot be restored", !registry.execute("office_edit", first).success);
            check("newer round success stays deduplicated", registry.execute("office_edit", second).success);
        } finally { service.detachWorker(last); service.finish(last, AgentResponse.ok("Done")); }
    }

    private static void testOfficeUndoAccessAndPersistence() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("undo-access", "alice", "Undo access");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AgentRunService.Run run = service.start("undo-access", "alice", "Edit");
        run.registry = new com.DocSystem.agent.tool.ToolRegistry();
        run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit",
                args -> com.DocSystem.agent.tool.ToolResult.ok("Edited")).isWrite(true).build());
        service.event(run, event("tool_call", "name", "office_edit", "arguments", JSON.parseObject("{name:'one.docx',ops:['first']}")));
        service.event(run, event("tool_result", "success", false, "data", JSON.parseObject("{applied:1,complete:false}"),
                "verification", JSON.parseObject("{status:'UNVERIFIED',reason:'WRITE_RECEIPT_UNKNOWN'}")));
        try { service.markOfficeRoundUndone("undo-access", "alice", run.id); throw new AssertionError("Undo during active run"); }
        catch (IllegalStateException expected) { passed++; }
        service.cancel("undo-access", "alice", run.id); service.fail(run, "Stopped");
        String before = sessions.getMetaValue("undo-access", "agentRun");
        try { service.markOfficeRoundUndone("undo-access", "bob", run.id); throw new AssertionError("Foreign undo"); }
        catch (IllegalArgumentException expected) { passed++; }
        service.markOfficeRoundUndone("undo-access", "alice", "another-run");
        check("wrong owner or round cannot invalidate receipts", before.equals(sessions.getMetaValue("undo-access", "agentRun")));
        repo.dropWrites = true;
        try { service.markOfficeRoundUndone("undo-access", "alice", run.id); throw new AssertionError("Ignored undo persistence failure"); }
        catch (IllegalStateException expected) { passed++; }
        check("undo persistence failure does not claim invalidation", before.equals(sessions.getMetaValue("undo-access", "agentRun")));
        repo.dropWrites = false;
        service.markOfficeRoundUndone("undo-access", "alice", run.id);
        JSONObject state = service.snapshot("undo-access", "alice");
        check("cancelled partial edit can be marked undone", "cancelled".equals(state.getString("status"))
                && "undone".equals(state.getJSONArray("steps").getJSONObject(0).getString("status")));
        AgentRunService.Run next = service.start("undo-access", "alice", "继续");
        check("undone partial edit cannot survive via unknown verification", service.snapshot("undo-access", "alice")
                .getJSONArray("inheritedWriteReceipts").isEmpty());
        service.finish(next, AgentResponse.ok("Done"));
        check("undo failures release coordination locks", locks(service).isEmpty());
    }

    private static void testReadOnlyContinuationVerification() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("readback", "alice", "Readback continuation");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AgentRunService.Run old = service.start("readback", "alice", "Write file");
        old.registry = new com.DocSystem.agent.tool.ToolRegistry();
        old.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                args -> { throw new AssertionError("Readback must never rewrite"); }).isWrite(true).build());
        JSONObject arguments = JSON.parseObject("{vid:1,path:'',name:'one.txt',content:'expected'}");
        service.event(old, event("tool_call", "name", "write_file", "arguments", arguments));
        service.event(old, event("tool_result", "success", true, "verification",
                JSON.parseObject("{status:'UNVERIFIED',writeAcknowledged:true,reason:'READ_FAILED'}")));
        service.finish(old, AgentResponse.ok("Written"));
        for (String actual : new String[]{"different", "expected"}) {
            AgentRunService.Run next = service.start("readback", "alice", "继续");
            AtomicInteger reads = new AtomicInteger();
            com.DocSystem.agent.client.DocSysClient client = new com.DocSystem.agent.client.DocSysClient("http://127.0.0.1:1/DocSystem") {
                @Override public Map<String, Object> getDoc(Integer vid, Long id, String path, String name) {
                    reads.incrementAndGet();
                    JSONObject data = JSON.parseObject("{vid:1,path:'',name:'one.txt',type:1}"); data.put("docText", actual);
                    JSONObject response = new JSONObject(); response.put("status", "ok"); response.put("data", data); return response;
                }
            };
            service.attachWorker(next); AgentRunService.beginSegment();
            try {
                service.verifyInheritedText(next, client);
                check("continuation verifies with one read only", reads.get() == 1);
                String expected = "expected".equals(actual) ? "VERIFIED" : "UNVERIFIED";
                check("deduplication cache gets current readback verification", expected.equals(
                        AgentRunService.previousWrite("write_file", arguments).verification.getString("status")));
                AgentResponse response = AgentResponse.ok("Checked"); service.finish(next, response);
                check("only exact readback clears partial status", ("expected".equals(actual) ? "completed" : "partial")
                        .equals(response.getMetadata().get("status")));
            } finally { service.detachWorker(next); }
        }
    }

    // 【已知失败·待修】（2026-12-27 标记）testUnverifiedWriteContinuation 会失败：
    // a68101df6（2026-12-05）把终态判定改为“收尾复核确认目标(MODEL_REVIEWED)时 verificationPending 降为
    // completed_with_warnings”，但本用例断言**继承自上一段的**未核验写入必须保持 partial（actual 会是
    // completed_with_warnings）。语义归属待裁定：若认定继承写入也允许复核降级则改本断言；
    // 若认定须保持严格（与 TaskCompletionReview 对继承 office 写入的保守门控一致），
    // 则在 AgentRunService.finish 的 verificationPending 分支排除 inheritedVerificationPending。
    private static void testUnverifiedWriteContinuation() throws Exception {
        Repo repo = new Repo();
        SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("unverified", "alice", "Unverified write");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AgentRunService.Run old = service.start("unverified", "alice", "Write and verify document");
        old.registry = new com.DocSystem.agent.tool.ToolRegistry();
        old.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                args -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
        old.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_office", "Write office",
                args -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
        com.DocSystem.agent.tool.ToolRegistry registry = old.registry;
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'one.txt',content:'expected'}");
        JSONObject verification = JSON.parseObject("{status:'UNVERIFIED',writeAcknowledged:true,"
                + "evidence:'NONE',reason:'CONTENT_MISMATCH'}");
        service.event(old, event("tool_call", "name", "write_file", "arguments", args));
        service.event(old, event("tool_result", "success", true, "summary", "Written", "verification", verification));
        service.finish(old, AgentResponse.ok("Model finished"));
        check("unverified write starts partial", "partial".equals(service.snapshot("unverified", "alice").getString("status")));

        com.DocSystem.agent.llm.LLMService reviewer = new com.DocSystem.agent.llm.LLMService() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, com.DocSystem.agent.llm.ResolvedLlmConfig model) {
                return java.util.Arrays.asList(StreamChunk.text("{\"complete\":true,\"missing\":[]}"), StreamChunk.done()).iterator();
            }
        };
        for (int attempt = 0; attempt < 3; attempt++) {
            service = service(sessions, continuation);
            String context = service.continuationContext("unverified", "alice");
            check("continuation includes failed verification", context.contains("UNVERIFIED") && context.contains("CONTENT_MISMATCH"));
            AgentRunService.Run next = service.start("unverified", "alice", "继续");
            service.setQuery(next, context + "\n继续");
            JSONObject state = service.snapshot("unverified", "alice");
            check("inherited receipt is separate from current steps", state.getJSONArray("steps").isEmpty()
                    && state.getJSONArray("inheritedWriteReceipts").size() == 1);
            check("full verification survives repeated continuations", verification.equals(
                    state.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getJSONObject("verification")));
            service.attachWorker(next); AgentRunService.beginSegment();
            try {
                com.DocSystem.agent.tool.ToolResult cached = AgentRunService.previousWrite("write_file", args);
                check("successful write stays deduplicated with verification", cached != null && cached.success
                        && verification.equals(cached.verification));
            } finally { service.detachWorker(next); }
            if (attempt == 1) {
                service.event(next, event("tool_call", "name", "get_doc", "arguments", args));
                service.event(next, event("tool_result", "success", true, "summary", "expected"));
            }
            AgentResponse response = AgentResponse.ok("Model says everything is complete");
            TaskCompletionReview.apply(response, service.snapshot("unverified", "alice"), new JSONArray(), null, "alice", reviewer, null);
            check("stub review returned complete", "MODEL_REVIEWED".equals(
                    ((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
            service.finish(next, response);
            String status = service.snapshot("unverified", "alice").getString("status");
            check("completion review cannot erase inherited unverified write (actual " + status + ")", "partial".equals(status));
            check("unresolved verification explains the gap", response.getMessage().contains("上一段写入仍缺一致性核验")
                    && response.getMessage().contains("模型声明或普通读取成功不能代替核验"));
        }
        JSONObject verified = JSON.parseObject("{status:'VERIFIED',writeAcknowledged:true,"
                + "evidence:'GET_DOC_EXACT',reason:'EXACT_MATCH'}");
        for (String variant : new String[]{"other-repository", "other-path", "other-name", "other-tool", "same-target"}) {
            AgentRunService.Run next = service.start("unverified", "alice", "继续");
            next.registry = registry;
            JSONObject replacement = JSON.parseObject(args.toJSONString());
            replacement.put("content", "corrected");
            String tool = "other-tool".equals(variant) ? "write_office" : "write_file";
            if ("other-repository".equals(variant)) replacement.put("vid", 2);
            if ("other-path".equals(variant)) replacement.put("path", "elsewhere/");
            if ("other-name".equals(variant)) replacement.put("name", "two.txt");
            if ("same-target".equals(variant)) replacement.put("path", "/");
            service.event(next, event("tool_call", "name", tool, "arguments", replacement));
            service.event(next, event("tool_result", "success", true, "summary", "Verified replacement", "verification", verified));
            JSONArray inherited = service.snapshot("unverified", "alice").getJSONArray("inheritedWriteReceipts");
            boolean unresolved = false;
            for (int i = 0; i < inherited.size(); i++) {
                unresolved |= verification.equals(inherited.getJSONObject(i).getJSONObject("verification"));
            }
            check(variant + ": only matching verified write clears old constraint before review", unresolved != "same-target".equals(variant));
            AgentResponse response = AgentResponse.ok("Model finished");
            service.finish(next, response);
            check(variant + ": deterministic completion follows exact evidence",
                    ("same-target".equals(variant) ? "completed" : "partial").equals(response.getMetadata().get("status")));
        }
    }

    private static void testVerifiedWriteCannotHideEarlierEffects() throws Exception {
        for (String variant : new String[]{"office", "unknown"}) {
            Repo repo = new Repo();
            SessionService sessions = new SessionService(); sessions.setRepository(repo);
            sessions.createSession("effects", "alice", variant);
            ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
            AgentRunService service = service(sessions, continuation);
            AgentRunService.Run old = service.start("effects", "alice", "Write document");
            String tool = "office".equals(variant) ? "office_edit" : "write_file";
            com.DocSystem.agent.tool.ToolRegistry registry = new com.DocSystem.agent.tool.ToolRegistry();
            registry.register(com.DocSystem.agent.tool.ToolDefinition.builder(tool, "Write",
                    args -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
            old.registry = registry;
            JSONObject original = JSON.parseObject("{vid:1,path:'',name:'one.txt',content:'old',ops:['first']}");
            service.event(old, event("tool_call", "name", tool, "arguments", original));
            if ("office".equals(variant)) {
                service.event(old, event("tool_result", "success", true, "summary", "Edit accepted", "verification",
                        JSON.parseObject("{status:'UNVERIFIED',writeAcknowledged:true,reason:'PERSISTED_BYTES_NOT_CONFIRMED'}")));
            }
            service.finish(old, AgentResponse.ok("Finished"));
            AgentRunService.Run next = service.start("effects", "alice", "继续");
            next.registry = registry;
            JSONObject changed = JSON.parseObject(original.toJSONString());
            changed.put("content", "new"); changed.put("ops", JSON.parseArray("['second']"));
            service.event(next, event("tool_call", "name", tool, "arguments", changed));
            service.event(next, event("tool_result", "success", true, "summary", "New write verified", "verification",
                    JSON.parseObject("{status:'VERIFIED',writeAcknowledged:true}")));
            service.finish(next, AgentResponse.ok("Complete"));
            check(variant + ": new verified write cannot hide prior effects",
                    "partial".equals(service.snapshot("effects", "alice").getString("status")));
            AgentRunService.Run again = service.start("effects", "alice", "继续");
            check(variant + ": next continuation preserves both receipts",
                    service.snapshot("effects", "alice").getJSONArray("inheritedWriteReceipts").size() == 2);
            service.finish(again, AgentResponse.ok("Complete"));
            check(variant + ": unresolved effects stay partial across continuations",
                    "partial".equals(service.snapshot("effects", "alice").getString("status")));
        }
    }

    private static void testUnknownWriteContinuation() throws Exception {
        Repo repo = new Repo();
        SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("unknown", "alice", "Unknown write");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AgentRunService.Run old = service.start("unknown", "alice", "Write document");
        old.registry = new com.DocSystem.agent.tool.ToolRegistry();
        old.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                args -> { throw new AssertionError("Unknown write must not be replayed"); }).isWrite(true).build());
        JSONObject args = JSON.parseObject("{name:'unknown.txt'}");
        service.event(old, event("tool_call", "name", "write_file", "arguments", args));
        AgentRunService restarted = service(sessions, continuation);
        check("crashed write is unknown", "unknown".equals(restarted.snapshot("unknown", "alice")
                .getJSONArray("steps").getJSONObject(0).getString("status")));
        for (int attempt = 0; attempt < 2; attempt++) {
            AgentRunService.Run noWrite = restarted.start("unknown", "alice", "继续");
            restarted.event(noWrite, event("tool_call", "name", "get_doc", "arguments", args));
            restarted.event(noWrite, event("tool_result", "success", true, "summary", "Read succeeded"));
            restarted.finish(noWrite, AgentResponse.ok("Model claims completion"));
            check("ordinary read cannot erase unknown inherited write",
                    "partial".equals(restarted.snapshot("unknown", "alice").getString("status")));
            restarted = service(sessions, continuation);
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            AgentRunService.Run next = restarted.start("unknown", "alice", "继续");
            next.registry = old.registry;
            restarted.attachWorker(next); AgentRunService.beginSegment();
            try {
                restarted.event(next, event("tool_call", "name", "write_file", "arguments", args));
                com.DocSystem.agent.tool.ToolResult blocked = next.registry.execute("write_file", args);
                check("unknown write blocked on each continuation", !blocked.success
                        && "WRITE_RECEIPT_UNKNOWN".equals(blocked.verification.getString("reason")));
                restarted.event(next, event("tool_result", "success", false, "verification", blocked.verification));
                restarted.finish(next, AgentResponse.ok("Model finished"));
                check("unknown write stays partial", "partial".equals(restarted.snapshot("unknown", "alice").getString("status")));
            } finally { restarted.detachWorker(next); }
        }
    }

    private static void testOfficeHandoffGate() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("handoff", "alice", "Office handoff");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        java.util.concurrent.atomic.AtomicInteger transfers = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Supplier<Boolean> transfer = () -> { transfers.incrementAndGet(); return true; };
        AgentRunService.Run run = service.start("handoff", "alice", "Read office");
        check("active run blocks office handoff", !service.handoffOfficeIfIdle("handoff", "alice", transfer));
        service.submitInput("handoff", "alice", run.id, "next", "queue", "Edit office next");
        service.finish(run, AgentResponse.ok("read"));
        check("pending follow-up retains office ownership", !service.handoffOfficeIfIdle("handoff", "alice", transfer));
        AgentRunService.Run next = service.startNext(run);
        check("started follow-up retains office ownership", next != null
                && !service.handoffOfficeIfIdle("handoff", "alice", transfer) && transfers.get() == 0);
        service.finish(next, AgentResponse.ok("done"));
        check("finished chat can hand off office", service.handoffOfficeIfIdle("handoff", "alice", transfer) && transfers.get() == 1);
        try { service.handoffOfficeIfIdle("handoff", "bob", transfer); throw new AssertionError("Foreign handoff"); }
        catch (IllegalArgumentException expected) { passed++; }
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch starting = new java.util.concurrent.CountDownLatch(1);
        CountDownLatch bothLocked = new CountDownLatch(2);
        CountDownLatch attempted = new CountDownLatch(2);
        CountDownLatch releaseLocks = new CountDownLatch(1);
        try {
            java.util.concurrent.Future<Boolean> handoff = executor.submit(() -> service.handoffOfficeIfIdle("handoff", "alice", () -> {
                entered.countDown();
                try { if (!release.await(2, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("handoff gate timed out"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return true;
            }));
            check("handoff entered the idle section", entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            check("competing handoff returns without waiting", !service.handoffOfficeIfIdle("handoff", "alice", transfer));
            java.util.concurrent.Future<AgentRunService.Run> start = executor.submit(() -> {
                starting.countDown(); return service.start("handoff", "alice", "Concurrent task");
            });
            check("concurrent run requested", starting.await(2, java.util.concurrent.TimeUnit.SECONDS));
            try { start.get(100, java.util.concurrent.TimeUnit.MILLISECONDS); throw new AssertionError("Run raced with handoff"); }
            catch (java.util.concurrent.TimeoutException expected) { passed++; }
            release.countDown();
            check("handoff and new run serialize", handoff.get(2, java.util.concurrent.TimeUnit.SECONDS));
            service.finish(start.get(2, java.util.concurrent.TimeUnit.SECONDS), AgentResponse.ok("done"));

            sessions.createSession("handoff-a", "alice", "Office handoff A");
            sessions.createSession("handoff-b", "alice", "Office handoff B");
            int before = transfers.get();
            java.util.List<java.util.concurrent.Future<Boolean>> attempts = new java.util.ArrayList<>();
            for (String chat : new String[]{"handoff-a", "handoff-b"}) {
                String other = "handoff-a".equals(chat) ? "handoff-b" : "handoff-a";
                attempts.add(executor.submit(() -> service.whileIdle(chat, "alice", () -> {
                    bothLocked.countDown();
                    await(bothLocked);
                    boolean transferred = service.handoffOfficeIfIdle(other, "alice", transfer);
                    attempted.countDown();
                    await(releaseLocks);
                    return transferred;
                })));
            }
            check("both chats hold their idle locks", bothLocked.await(2, TimeUnit.SECONDS));
            check("opposite handoffs return while both locks remain held", attempted.await(1, TimeUnit.SECONDS));
            check("opposite handoffs never invoke transfer callbacks", transfers.get() == before);
            releaseLocks.countDown();
            for (java.util.concurrent.Future<Boolean> attempt : attempts)
                check("opposite handoff is rejected without waiting", !attempt.get(2, TimeUnit.SECONDS));
            check("first chat can hand off after idle locks release", service.handoffOfficeIfIdle("handoff-a", "alice", transfer));
            check("second chat can hand off after idle locks release", service.handoffOfficeIfIdle("handoff-b", "alice", transfer));
            check("only released chats invoke transfer callbacks", transfers.get() == before + 2);
            check("handoff gates release all session lock references", locks(service).isEmpty());
        } finally { release.countDown(); releaseLocks.countDown(); executor.shutdownNow(); }
    }

    private static void testReceiptCompletionStates() throws Exception {
        String[][] cases = {
                {"all tools fail", "ff", "failed"},
                {"text only", "", "completed"},
                {"all reads succeed", "rr", "completed"},
                {"verified write", "rv", "completed"},
                {"reads cannot replace failed writes", "rx", "failed"},
                {"mixed reads", "rf", "completed"},
                {"partial writes", "vx", "partial"},
                {"write then failed read", "vf", "completed"},
                {"unverified write", "u", "partial"},
                {"unknown write receipt", "q", "partial"},
                {"unknown write retained outside event", "s", "partial"},
                {"write not acknowledged", "n", "failed"},
                {"user rejection from receipt", "j", "rejected"},
                {"rejection keeps earlier write", "vj", "rejected"},
                {"unfinished write", "p", "partial"},
                {"unfinished read", "t", "failed"},
                {"pending confirmation", "c", "failed"},
                {"model failure after write", "ve", "partial"},
                {"model failure without progress", "e", "failed"},
                {"truncated without tools", "b", "partial"},
                {"truncation cannot hide failed writes", "rxb", "failed"},
                {"retry text cannot erase tool failures", "fxz", "failed"},
                {"workflow fails before any child", "w", "failed"},
                {"workflow fails after write", "vw", "partial"},
                {"explicit partial outcome", "a", "partial"}
        };
        for (String[] example : cases) {
            Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
            sessions.createSession("a", "alice", example[0]);
            ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
            AgentRunService service = service(sessions, continuation);
            AgentRunService.Run run = service.start("a", "alice", example[0]);
            run.registry = new com.DocSystem.agent.tool.ToolRegistry();
            run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("write_file", "Write",
                    args -> com.DocSystem.agent.tool.ToolResult.ok("saved")).isWrite(true).build());
            run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("run_workflow", "Workflow",
                    args -> com.DocSystem.agent.tool.ToolResult.ok("done")).isWrite(true).build());
            AgentResponse response = AgentResponse.ok("MODEL_FINAL_TEXT");
            int index = 0;
            for (char receipt : example[1].toCharArray()) {
                if (receipt == 'e') { response.setSuccess(false); continue; }
                if (receipt == 'b') { response.addMetadata("truncated", true); continue; }
                if (receipt == 'a') { response.addMetadata("status", "partial"); continue; }
                if (receipt == 'z') { service.event(run, event("retry")); continue; }
                if (receipt == 's') {
                    service.attachWorker(run);
                    try { AgentRunService.rememberUncertainWrite("write_file", new JSONObject()); }
                    finally { service.detachWorker(run); }
                    continue;
                }
                String name = receipt == 'w' ? "run_workflow" : "rft".indexOf(receipt) >= 0 ? "get_doc" : "write_file";
                service.event(run, event("tool_call", "name", name, "arguments",
                        JSON.parseObject("{name:'file" + index++ + ".txt'}")));
                if (receipt == 'p' || receipt == 't') continue;
                if (receipt == 'c') { service.event(run, event("confirm", "confirmToken", "test")); continue; }
                JSONObject verification = null;
                if ("vuqn".indexOf(receipt) >= 0) {
                    verification = new JSONObject();
                    verification.put("status", receipt == 'v' ? "VERIFIED" : "UNVERIFIED");
                    verification.put("writeAcknowledged", receipt == 'v' || receipt == 'u');
                    verification.put("reason", receipt == 'q' ? "WRITE_RECEIPT_UNKNOWN"
                            : receipt == 'n' ? "WRITE_NOT_ACKNOWLEDGED" : "CONTENT_MISMATCH");
                }
                service.event(run, event("tool_result", "name", name, "success", "rvu".indexOf(receipt) >= 0,
                        "summary", "receipt", "error", "failure", "verification", verification,
                        "rejectedByUser", receipt == 'j'));
            }
            service.finish(run, response);
            JSONObject state = service(sessions, continuation).snapshot("a", "alice");
            check(example[0] + ": durable terminal status (actual " + state.getString("status") + ")",
                    example[2].equals(state.getString("status")));
            check(example[0] + ": response metadata agrees", example[2].equals(response.getMetadata().get("status")));
            check(example[0] + ": final text retained", state.getString("answer").contains("MODEL_FINAL_TEXT"));
            check(example[0] + ": execution resources released", !service.hasActive("a") && run.registry == null);
            check(example[0] + ": continuation matches status", (service.continuationContext("a", "alice") != null)
                    == !("completed".equals(example[2]) || "rejected".equals(example[2])));
            if ("failed".equals(example[2])) check(example[0] + ": response is unsuccessful", !response.isSuccess());
            if (example[1].contains("q")) check("unknown write must not claim acknowledgement",
                    !response.getMessage().contains("已收到回执"));
            if (example[1].contains("v")) check(example[0] + ": confirmed write retained",
                    state.getJSONArray("steps").getJSONObject(example[1].indexOf('v')).getString("status").equals("success"));
            long version = state.getLongValue("version");
            service.event(run, event("done", "fullContent", "LATE_ANSWER"));
            service.finish(run, AgentResponse.ok("LATE_FINISH"));
            check(example[0] + ": late completion cannot override terminal state",
                    service.snapshot("a", "alice").getLongValue("version") == version);
        }
    }

    private static void testRecoveredReads() throws Exception {
        for (String scenario : new String[]{"path corrected", "exact retry", "other file", "other repository",
                "other range", "other tool", "later failure", "failed write", "rejected read",
                "unverified read", "unknown read", "model partial", "model failure"}) {
            Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
            sessions.createSession("recovery", "alice", scenario);
            ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
            AgentRunService service = service(sessions, continuation);
            AgentRunService.Run run = service.start("recovery", "alice", "Remove the stray prefix");
            run.registry = new com.DocSystem.agent.tool.ToolRegistry();
            run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit",
                    args -> com.DocSystem.agent.tool.ToolResult.ok("Applied")).isWrite(true).build());
            JSONObject first = JSON.parseObject("{vid:1,path:'/测试文件/',name:'one.docx',offset:0}");
            JSONObject retry = JSON.parseObject(first.toJSONString());
            if (!"exact retry".equals(scenario)) retry.put("path", "测试文件/");
            if ("other file".equals(scenario)) retry.put("name", "two.docx");
            if ("other repository".equals(scenario)) retry.put("vid", 2);
            if ("other range".equals(scenario)) retry.put("offset", 100);
            String name = "failed write".equals(scenario) ? "office_edit" : "office_read";
            if ("later failure".equals(scenario)) {
                service.event(run, event("tool_call", "name", name, "arguments", retry));
                service.event(run, event("tool_result", "success", true));
            }
            service.event(run, event("tool_call", "name", name, "arguments", first));
            if (!"unknown read".equals(scenario)) service.event(run, event("tool_result", "success", false,
                    "summary", "Invalid relative path", "rejectedByUser", "rejected read".equals(scenario)));
            if (!"later failure".equals(scenario) && !"unknown read".equals(scenario)) {
                service.event(run, event("tool_call", "name", "other tool".equals(scenario) ? "get_doc" : name, "arguments", retry));
                service.event(run, event("tool_result", "success", true, "verification",
                        "unverified read".equals(scenario) ? JSON.parseObject("{status:'UNVERIFIED'}") : null));
            }
            service.event(run, event("tool_call", "name", "office_edit", "arguments",
                    JSON.parseObject("{vid:1,path:'测试文件/',name:'one.docx',ops:['remove prefix']}")));
            service.event(run, event("tool_result", "success", true, "verification",
                    JSON.parseObject("{status:'VERIFIED',scope:'LIVE_EDITOR'}")));
            AgentResponse response = AgentResponse.ok("Prefix removed");
            if ("model partial".equals(scenario)) response.addMetadata("status", "partial");
            if ("model failure".equals(scenario)) response.setSuccess(false);
            service.finish(run, response);
            JSONObject saved = service(sessions, continuation).snapshot("recovery", "alice");
            String expected = "rejected read".equals(scenario) ? "rejected"
                    : java.util.Arrays.asList("failed write", "unverified read", "unknown read", "model partial", "model failure").contains(scenario)
                    ? "partial" : "completed";
            check(scenario + " settles from unresolved receipts", expected.equals(saved.getString("status"))
                    && expected.equals(response.getMetadata().get("status")));
            int failedIndex = "later failure".equals(scenario) ? 1 : 0;
            JSONObject failed = saved.getJSONArray("steps").getJSONObject(failedIndex);
            check(scenario + " preserves original failed evidence",
                    ("unknown read".equals(scenario) ? "unknown" : "failed").equals(failed.getString("status"))
                    && "/测试文件/".equals(failed.getJSONObject("arguments").getString("path")));
            if ("completed".equals(expected)) {
                check(scenario + " has no pending continuation", service.continuationContext("recovery", "alice") == null
                        && continuation.takeContinuationContext("recovery", "继续") == null);
                service.markOfficeRoundUndone("recovery", "alice", run.id);
                check(scenario + " undo stays distinct after restart", "undone".equals(
                        service(sessions, continuation).snapshot("recovery", "alice").getString("status")));
            }
        }
    }

    private static void testRefreshCompletionRace() throws Exception {
        Repo repo = new Repo();
        CountDownLatch read = new CountDownLatch(1), release = new CountDownLatch(1);
        SessionService sessions = new SessionService() {
            @Override public SessionEntity findBySessionId(String id) {
                SessionEntity saved = super.findBySessionId(id);
                if ("refresh-a".equals(Thread.currentThread().getName())) {
                    read.countDown();
                    await(release);
                }
                return saved;
            }
        };
        sessions.setRepository(repo);
        sessions.createSession("a", "alice", "First");
        sessions.createSession("b", "bob", "Second");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        AgentRunService.Run run = service.start("a", "alice", "Finish once");
        service.event(run, event("tool_call", "name", "write_file"));
        service.event(run, event("tool_result", "success", true, "summary", "Written"));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<JSONObject> observed = new AtomicReference<>();
        Thread refresh = new Thread(() -> {
            try { observed.set(service.snapshot("a", "alice")); } catch (Throwable e) { failure.set(e); }
        }, "refresh-a");
        Thread finish = new Thread(() -> {
            try { service.finish(run, AgentResponse.ok("FINAL_ANSWER")); } catch (Throwable e) { failure.set(e); }
        }, "finish-a");
        refresh.start();
        try {
            check("refresh captured old metadata", read.await(2, TimeUnit.SECONDS));
            finish.start();
            waitForSessionLock(finish);
            check("same-chat finish waits for snapshot", finish.getState() == Thread.State.WAITING);
            Thread other = new Thread(() -> {
                try {
                    AgentRunService.Run b = service.start("b", "bob", "Independent chat");
                    service.finish(b, AgentResponse.ok("SECOND_ANSWER"));
                } catch (Throwable e) { failure.set(e); }
            });
            other.start(); other.join(2000);
            check("another chat is not held by the first chat lock", !other.isAlive());
        } finally {
            release.countDown(); refresh.join(2000); finish.join(2000);
        }
        if (failure.get() != null) throw new AssertionError(failure.get());
        JSONObject done = service.snapshot("a", "alice");
        check("race leaves durable completed state", "completed".equals(done.getString("status")));
        check("race preserves final answer", "FINAL_ANSWER".equals(done.getString("answer")));
        check("race preserves confirmed write", "success".equals(done.getJSONArray("steps").getJSONObject(0).getString("status")));
        check("completion advances snapshot version", done.getLongValue("version") > observed.get().getLongValue("version"));
        long version = done.getLongValue("version");
        service.event(run, event("confirm", "confirmToken", "late"));
        check("late events do not reopen terminal run", service.snapshot("a", "alice").getLongValue("version") == version);
        check("session coordination locks released", locks(service).isEmpty());
    }

    private static void testInterruptedSnapshotAndNewRunRace() throws Exception {
        Repo repo = new Repo();
        CountDownLatch read = new CountDownLatch(1), release = new CountDownLatch(1);
        SessionService sessions = new SessionService() {
            @Override public SessionEntity findBySessionId(String id) {
                SessionEntity saved = super.findBySessionId(id);
                if ("recover-a".equals(Thread.currentThread().getName())) {
                    read.countDown(); await(release);
                }
                return saved;
            }
        };
        sessions.setRepository(repo); sessions.createSession("a", "alice", "Restart");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService old = service(sessions, continuation);
        old.start("a", "alice", "Interrupted old run");
        AgentRunService restarted = service(sessions, continuation);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<AgentRunService.Run> next = new AtomicReference<>();
        Thread recover = new Thread(() -> {
            try { restarted.snapshot("a", "alice"); } catch (Throwable e) { failure.set(e); }
        }, "recover-a");
        Thread start = new Thread(() -> {
            try { next.set(restarted.start("a", "alice", "New task")); } catch (Throwable e) { failure.set(e); }
        });
        recover.start();
        try {
            check("restart recovery read is paused", read.await(2, TimeUnit.SECONDS));
            start.start(); waitForSessionLock(start);
            check("new same-chat run waits for recovery", start.getState() == Thread.State.WAITING);
        } finally {
            release.countDown(); recover.join(2000); start.join(2000);
        }
        if (failure.get() != null) throw new AssertionError(failure.get());
        JSONObject stored = JSON.parseObject(sessions.getMetaValue("a", "agentRun"));
        check("old recovery cannot overwrite new run identity", next.get().id.equals(stored.getString("id")));
        check("new run remains running", "running".equals(stored.getString("status")));
        restarted.finish(next.get(), AgentResponse.ok("Done"));
        check("recovery locks released", locks(restarted).isEmpty());
    }

    private static void testLearningFailureKeepsResult() throws Exception {
        Repo repo = new Repo(); SessionService sessions = new SessionService(); sessions.setRepository(repo);
        sessions.createSession("a", "alice", "Learning failure");
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = service(sessions, continuation);
        Field field = AgentRunService.class.getDeclaredField("workflows"); field.setAccessible(true);
        field.set(service, new com.DocSystem.agent.skill.PrivateWorkflowService(null) {
            @Override public JSONObject recordRun(String owner, JSONObject state, com.DocSystem.agent.tool.ToolRegistry registry) {
                throw new IllegalStateException("Injected learning storage failure");
            }
        });
        AgentRunService.Run run = service.start("a", "alice", "Executed task");
        run.registry = new com.DocSystem.agent.tool.ToolRegistry();
        String warning = service.finish(run, AgentResponse.ok("ORIGINAL_RESULT"));
        JSONObject state = service.snapshot("a", "alice");
        check("learning failure is an explicit persisted warning", warning != null && warning.equals(state.getString("completionWarning")));
        check("learning failure keeps normal result", "ORIGINAL_RESULT".equals(state.getString("answer"))
                && "completed".equals(state.getString("status")));
        check("learning failure does not claim learned facts", !state.containsKey("learning"));
        check("learning failure releases execution resources", !service.hasActive("a") && run.registry == null && locks(service).isEmpty());
    }

    private static final class OfficeFixture {
        final SessionService sessions = new SessionService();
        final ContinuationStore continuation = new ContinuationStore();
        AgentRunService service;
        AgentRunService.Run run;
        final String documentName;
        final com.DocSystem.agent.tool.ToolRegistry registry = new com.DocSystem.agent.tool.ToolRegistry();
        OfficeFixture() throws Exception { this("deck.pptx"); }
        OfficeFixture(String documentName) throws Exception {
            this.documentName = documentName;
            sessions.setRepository(new Repo()); sessions.createSession("ppt", "alice", "PPT recovery");
            continuation.setSessionService(sessions); service = service(sessions, continuation);
            registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit",
                    args -> { throw new AssertionError("Recovery must not replay writes"); }).isWrite(true).build());
            run = service.start("ppt", "alice", "美化并增加目录"); run.registry = registry;
        }
        JSONObject state() { return service.snapshot("ppt", "alice"); }
        void edit(JSONArray ops, String statuses, JSONObject document) {
            edit(ops, statuses, document, null);
        }
        void edit(JSONArray ops, String statuses, JSONObject document, JSONArray proof) {
            JSONObject args = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}"); args.put("name", documentName); args.put("ops", ops);
            JSONArray results = new JSONArray(); boolean unknown = false, complete = true; int applied = 0;
            for (int i = 0; i < ops.size(); i++) {
                char status = statuses.charAt(i);
                JSONObject result = new JSONObject(); result.put("index", i); result.put("op", ops.getJSONObject(i).getString("op"));
                result.put("status", status == 'a' ? "applied" : status == 'f' ? "failed" : status == 's' ? "skipped" : "unknown");
                if (proof != null) result.putAll(proof.getJSONObject(i));
                if (status == 'a') applied++; else complete = false;
                unknown |= status == 'u'; results.add(result);
            }
            JSONObject data = new JSONObject(); data.put("results", results); data.put("complete", complete); data.put("applied", applied);
            if (document != null) data.put("document", document);
            JSONObject verification = new JSONObject(); verification.put("status", complete ? "VERIFIED" : "UNVERIFIED");
            verification.put("reason", complete ? "APPLIED" : unknown ? "WRITE_RECEIPT_UNKNOWN" : applied == 0 ? "WRITE_NO_EFFECT" : "WRITE_PARTIALLY_APPLIED");
            service.event(run, event("tool_call", "name", "office_edit", "arguments", args));
            service.event(run, event("tool_result", "success", complete, "summary", "Operation receipt", "data", data, "verification", verification));
        }
        void read(JSONObject document) { read(document, documentName); }
        void read(JSONObject document, String name) {
            JSONObject args = JSON.parseObject("{vid:1,path:'/',name:'deck.pptx'}"); args.put("name", name);
            service.event(run, event("tool_call", "name", "office_read", "arguments", args));
            service.event(run, event("tool_result", "success", true, "data", document));
        }
        void finish() { service.finish(run, AgentResponse.ok("Done")); }
        void next() throws Exception {
            service = service(sessions, continuation); run = service.start("ppt", "alice", "继续"); run.registry = registry;
        }
    }

    private static JSONArray textOps(int count) {
        JSONArray ops = new JSONArray();
        for (int i = 0; i < count; i++) {
            JSONObject op = JSON.parseObject("{op:'set_shape_text',slide:99,expected:'old'}");
            op.put("shapeId", "shape" + i); op.put("text", "new" + i); ops.add(op);
        }
        return ops;
    }

    private static JSONObject ppt(int count, int satisfied) {
        JSONObject document = JSON.parseObject("{full:true,structureExpected:'structure-v2',slides:[{id:'slide0',index:0,shapes:[]}]}");
        JSONArray shapes = document.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes");
        for (int i = 0; i < count; i++) {
            JSONObject shape = JSON.parseObject("{expected:'current',paragraphs:[{alignment:'left',runs:[{text:'run',format:{font:'Arial',size:20,bold:false,italic:false,color:'#123456'}}]}]}");
            shape.put("id", "shape" + i); shape.put("text", (i < satisfied ? "new" : "old") + i); shapes.add(shape);
        }
        return document;
    }

    private static JSONObject word() {
        return JSON.parseObject("{elements:[{index:0,type:'paragraph',id:'p0',text:'old',alignment:'left',line:240,lineRule:'auto',"
                + "runs:[{start:0,end:3,text:'old',format:{bold:false,size:20}}]},"
                + "{index:1,type:'table',id:'t1',expected:'table-v1',formatExpected:'format-v1',rows:[['a','b']],style:'Grid',look:{headerRow:false},grid:{columnWidths:[1000,1000]}}],"
                + "images:[],header:'',footer:'',pageLayout:{supported:true,expected:'page-v1',width:12000,height:16000,left:1000,right:1000,top:1000,bottom:1000}}");
    }

    private static JSONObject workbook(String range, String cells) {
        JSONObject document = JSON.parseObject("{sheet:{id:'s1',name:'Sheet1'},sheets:[{id:'s1',name:'Sheet1'}],truncated:false,rangeExpected:'region-v1'}");
        document.put("range", range); document.put("cells", JSON.parseArray(cells)); return document;
    }

    private static JSONObject officeOperation(OfficeFixture f, int index) {
        JSONObject state = f.state();
        JSONArray steps = state.getJSONArray(state.getBooleanValue("continuing") ? "inheritedWriteReceipts" : "steps");
        for (Object value : steps) if ("office_edit".equals(((JSONObject) value).getString("name")))
            return ((JSONObject) value).getJSONObject("resolution").getJSONArray("operations").getJSONObject(index);
        throw new AssertionError("No Office edit");
    }

    private static void testWordAcknowledgedRetry() throws Exception {
        OfficeFixture f = new OfficeFixture("quotation.docx");
        f.read(word());
        JSONArray ops = JSON.parseArray("[{op:'set_table_cell_text',table:1,row:0,col:1,expectedText:'wrong',text:'training'},"
                + "{op:'insert_table_row',table:1,row:0,position:'after',expected:'table-v1',values:['travel','800']}]");
        f.edit(ops, "fs", word());
        JSONObject doc = word(), table = doc.getJSONArray("elements").getJSONObject(1);
        table.put("rows", JSON.parseArray("[['a','training'],['travel','800']]"));
        table.put("rowIds", JSON.parseArray("['r0','r1']"));
        f.read(doc);
        check("DOCX readback alone does not bind a rejected cell precondition or skipped insertion",
                "PENDING".equals(officeOperation(f, 0).getString("status")) && "PENDING".equals(officeOperation(f, 1).getString("status")));
        JSONArray retry = JSON.parseArray(ops.toJSONString());
        retry.getJSONObject(0).put("expectedText", "b");
        f.read(word());
        f.edit(retry, "aa", doc, JSON.parseArray("[{tableId:'t1'},{tableId:'t1',rowId:'r1'}]"));
        f.read(doc); f.finish();
        check("DOCX matching receipts and readback settle a failed cell and skipped row insertion",
                "failed".equals(officeOperation(f, 0).getString("receiptStatus"))
                && "skipped".equals(officeOperation(f, 1).getString("receiptStatus"))
                && "SATISFIED".equals(officeOperation(f, 0).getString("status"))
                && "SATISFIED".equals(officeOperation(f, 1).getString("status")) && "completed".equals(f.state().getString("status")));
    }

    private static void testWordWorkingSetRecovery() throws Exception {
        OfficeFixture f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'new'},"
                + "{op:'set_page_layout',expected:'page-v1',left:1500}]"), "af", null);
        check("DOCX applied receipt and unobserved pending item stay distinct",
                "APPLIED_OPERATION_RECEIPT".equals(officeOperation(f, 0).getString("evidence"))
                && "PENDING".equals(officeOperation(f, 1).getString("status")));
        f.finish();
        String context = f.service.continuationContext("ppt", "alice");
        check("DOCX continuation retains body table and page layout", context.contains("p0") && context.contains("t1")
                && context.contains("pageLayout") && context.contains("stale"));
        f.next();
        JSONObject current = word(); current.getJSONArray("elements").getJSONObject(0).put("text", "new");
        current.getJSONObject("pageLayout").put("left", 1500); f.read(current); f.finish();
        check("DOCX partial batch completes after targeted repair without replaying applied item", "completed".equals(f.state().getString("status")));

        for (String kind : new String[]{"set_paragraph_text", "set_text_format", "set_paragraph_format", "set_table_cell_text", "set_table_format", "set_table_column_widths"}) {
            f = new OfficeFixture("report.docx"); f.read(word());
            JSONObject op = JSON.parseObject("{op:'set_paragraph_text',paragraph:0,expectedText:'old'}"); op.put("op", kind);
            current = word(); JSONObject p = current.getJSONArray("elements").getJSONObject(0), table = current.getJSONArray("elements").getJSONObject(1);
            if ("set_paragraph_text".equals(kind)) { op.put("text", "new"); p.put("text", "new"); }
            if ("set_text_format".equals(kind)) { op.put("bold", true); p.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("bold", true); }
            if ("set_paragraph_format".equals(kind)) { op.put("line", 1.5); p.put("line", 360); }
            if (kind.startsWith("set_table")) { op.remove("paragraph"); op.remove("expectedText"); op.put("table", 1); }
            if ("set_table_cell_text".equals(kind)) { op.put("row", 0); op.put("col", 1); op.put("expectedText", "b"); op.put("text", "new"); table.getJSONArray("rows").getJSONArray(0).set(1, "new"); }
            if ("set_table_format".equals(kind)) { op.put("expected", "format-v1"); op.put("headerRow", true); table.getJSONObject("look").put("headerRow", true); }
            if ("set_table_column_widths".equals(kind)) { op.put("expected", "table-v1"); op.put("widths", JSON.parseArray("[1200,1300]")); table.getJSONObject("grid").put("columnWidths", JSON.parseArray("[1200,1300]")); }
            JSONArray ops = new JSONArray(); ops.add(op); f.edit(ops, "u", null);
            JSONObject unrelated = word(); unrelated.getJSONArray("elements").getJSONObject(0).put("id", "new-p0");
            unrelated.getJSONArray("elements").getJSONObject(1).put("id", "new-t1"); f.read(unrelated);
            check("reopened DOCX indices cannot settle unknown " + kind, "PENDING".equals(officeOperation(f, 0).getString("status")));
            f.read(current); f.finish();
            check("DOCX exact stable object postcondition recovers " + kind, "completed".equals(f.state().getString("status")));
        }
        f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'insert_paragraph',paragraph:0,expectedText:'old',position:'before',text:'old'},"
                + "{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'new'}]"), "au", null);
        current = word(); current.getJSONArray("elements").getJSONObject(0).put("text", "new"); f.read(current); f.finish();
        check("DOCX shifted indices inside a partial batch cannot guess identity", "partial".equals(f.state().getString("status")));
        for (String kind : new String[]{"insert_paragraph", "delete_paragraph", "delete_table", "insert_table_row", "delete_image"}) {
            f = new OfficeFixture("report.docx"); f.read(word());
            f.edit(JSON.parseArray("[{op:'" + kind + "',paragraph:0,table:1,imageId:'img0',expected:'table-v1',expectedText:'old',text:'new',position:'after'}]"), "u", null);
            f.read(word()); f.finish();
            check("DOCX matching content or absence cannot settle unknown structure " + kind, "partial".equals(f.state().getString("status")));
        }
    }

    private static void testSpreadsheetRejectedTargetAndNulls() throws Exception {
        for (String scenario : new String[]{"repaired", "unchanged", "formula", "wrong-sheet", "unknown", "skipped", "missing-target", "missing-formula", "user-rejected"}) {
            OfficeFixture f=new OfficeFixture("book.xlsx");
            JSONObject before=workbook("A1", "[{address:'A1',value:1,formula:null,expected:'original'}]");f.read(before);
            JSONObject args=JSON.parseObject("{vid:1,path:'',name:'book.xlsx',ops:[{op:'set_cell_value',sheet:'Sheet1',cell:'A1',expected:'truncated',value:7}]}");
            JSONObject receipt=JSON.parseObject("{results:[{index:0,op:'set_cell_value',status:'failed',code:'CONFLICT',sheetId:'s1'}],complete:false,applied:0}");
            JSONObject item=receipt.getJSONArray("results").getJSONObject(0);
            if("unknown".equals(scenario)||"skipped".equals(scenario))item.put("status",scenario);
            if("missing-target".equals(scenario))item.remove("sheetId");
            f.service.event(f.run,event("tool_call","name","office_edit","arguments",args));
            f.service.event(f.run,event("tool_result","success",false,"data",receipt,"rejectedByUser","user-rejected".equals(scenario)));
            check("target binding never proves rejected edit", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(1)));
            JSONObject current=workbook("A1", "[{address:'A1',value:7,formula:null}]");
            if("unchanged".equals(scenario))current.getJSONArray("cells").getJSONObject(0).put("value",1);
            if("formula".equals(scenario))current.getJSONArray("cells").getJSONObject(0).put("formula","=7");
            if("missing-formula".equals(scenario))current.getJSONArray("cells").getJSONObject(0).remove("formula");
            if("wrong-sheet".equals(scenario))current.getJSONObject("sheet").put("id","reopened");
            f.read(current);
            boolean recovered=AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(1));
            check("only exact postcondition on bound rejected target settles: "+scenario,recovered=="repaired".equals(scenario));
            f.finish();
            if("repaired".equals(scenario)) {
                check("repaired conflict completes","completed".equals(f.state().getString("status")));
                f.sessions.putMetaJson("ppt","extra",JSON.parseObject("{nullable:null}"));
                f.sessions.removeMeta("ppt","extra");
                f.service=service(f.sessions,f.continuation);
                JSONObject old=f.state().getJSONArray("steps").getJSONObject(1);
                check("restart retains actual null in earlier before snapshot",old.getJSONObject("beforeSnapshot").getJSONObject("document").getJSONArray("cells").getJSONObject(0).containsKey("formula"));
                check("repaired conflict stays completed after reload","completed".equals(f.state().getString("status")));
            }
        }
    }

    private static void testSpreadsheetWorkingSetRecovery() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null,expected:'a1'},{address:'B1',value:2,formula:null,expected:'b1'}]"));
        JSONArray ops = JSON.parseArray("[{op:'set_cell_value',sheet:'Sheet1',cell:'A1',expected:'a1',value:5},"
                + "{op:'clear_range',sheetId:'s1',range:'B1:C1',expected:'region-v1'}]");
        f.edit(ops, "au", null); f.finish(); f.next();
        f.read(workbook("B1", "[{address:'B1',value:'',formula:null}]"));
        check("XLSX missing unobserved range endpoint remains pending", "PENDING".equals(officeOperation(f, 1).getString("status")));
        f.read(workbook("B1:C1", "[{address:'B1',value:'',formula:null},{address:'C1',value:'',formula:null}]"));
        check("XLSX covered clear range satisfies unknown", "SATISFIED".equals(officeOperation(f, 1).getString("status")));
        f.read(workbook("A1", "[{address:'A1',value:5,formula:null}]")); f.finish();
        check("XLSX disjoint reads keep separate checked regions", "completed".equals(f.state().getString("status"))
                && f.state().getJSONArray("officeDocuments").getJSONObject(0).getJSONArray("regions").size() == 2);
        JSONObject saved = f.state().getJSONArray("officeDocuments").getJSONObject(0);
        check("XLSX read marks every retained different region stale", saved.getJSONArray("regions").getJSONObject(0).getBooleanValue("stale")
                && !saved.getJSONArray("regions").getJSONObject(1).getBooleanValue("stale"));
        JSONObject checkpoint = AgentRunService.checkpoint(f.state()).getJSONArray("documents").getJSONObject(0);
        check("XLSX historical region is a reference without reusable expected or cells",
                checkpoint.getJSONArray("historicalRegions").size() == 1
                && !checkpoint.getJSONArray("historicalRegions").getJSONObject(0).containsKey("rangeExpected")
                && !checkpoint.getJSONArray("historicalRegions").getJSONObject(0).containsKey("cells"));

        f = new OfficeFixture("book.xlsx");
        f.read(workbook("A1", "[{address:'A1',value:1,formula:null,expected:'old'}]"));
        f.edit(JSON.parseArray("[{op:'set_cell_value',sheet:'Sheet1',cell:'A1',expected:'old',value:7}]"), "u", null);
        JSONObject current = workbook("A1", "[{address:'A1',value:7,formula:null}]");
        current.getJSONObject("sheet").put("id", "reopened"); current.getJSONArray("sheets").getJSONObject(0).put("id", "reopened");
        f.read(current); f.finish();
        check("XLSX same sheet name after reopen cannot recover unknown by name", "partial".equals(f.state().getString("status")));
        f.next(); current.getJSONObject("sheet").put("id", "s1"); f.read(current); f.finish();
        check("XLSX original sheet ID can recover legacy named cell with bound read evidence", "completed".equals(f.state().getString("status")));

        for (String kind : new String[]{"set_range_values", "set_range_format", "set_cell_formula", "set_row_height", "set_column_hidden"}) {
            f = new OfficeFixture("book.xlsx");
            JSONObject op = JSON.parseObject("{sheetId:'s1',range:'$A$1:B1',expected:'old'}"); op.put("op", kind);
            current = workbook("A1:B1", "[{address:'A1',value:1,formula:null,format:{bold:true,wrapText:true,borders:{top:{style:'thin',color:'#FF0000'}}}},"
                    + "{address:'B1',value:'=A1',formula:null,format:{bold:true,wrapText:true,borders:{top:{style:'thin',color:'#FF0000'}}}}]");
            if ("set_range_values".equals(kind)) op.put("values", JSON.parseArray("[[1,'=A1']]"));
            if ("set_range_format".equals(kind)) op.putAll(JSON.parseObject("{bold:true,wrapText:true,borders:{top:{style:'thin',color:'#ff0000'}}}"));
            if ("set_cell_formula".equals(kind)) { op.remove("range"); op.put("cell", "A1"); op.put("formula", "=SUM(B1)"); current.getJSONArray("cells").getJSONObject(0).put("formula", "=SUM(B1)"); }
            if ("set_row_height".equals(kind)) { op.remove("range"); op.put("row", 2); op.put("height", 30); current.put("rows", JSON.parseArray("[{row:2,height:30,hidden:false,customHeight:true}]")); }
            if ("set_column_hidden".equals(kind)) { op.remove("range"); op.put("column", 3); op.put("hidden", true); current.put("columns", JSON.parseArray("[{column:3,width:8,hidden:true}]")); }
            JSONArray batch = new JSONArray(); batch.add(op); f.edit(batch, "u", null); f.read(current); f.finish();
            check("XLSX observed postcondition recovers " + kind, "completed".equals(f.state().getString("status")));
        }
        f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_cell_value',sheetId:'s1',cell:'A1',value:7}]"), "u", null);
        f.read(workbook("A1", "[{address:'A1',value:'7',formula:null}]"));
        check("XLSX numeric-looking text does not satisfy typed number", "PENDING".equals(officeOperation(f, 0).getString("status")));
        f.read(workbook("A1", "[{address:'A1',value:7,formula:'=7'}]"));
        check("XLSX computed value does not satisfy literal value write", "PENDING".equals(officeOperation(f, 0).getString("status")));
    }

    private static void testSpreadsheetPreconditionRepair() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        String range = "D3:D10";
        JSONArray cells = new JSONArray();
        for (int row = 3; row <= 10; row++) {
            JSONObject cell = JSON.parseObject("{format:{locked:true}}");
            cell.put("address", "D" + row);
            cells.add(cell);
        }
        JSONObject observed = workbook(range, cells.toJSONString());
        JSONArray retry = JSON.parseArray("[{op:'set_range_format',sheetId:'s1',range:'D3:D10',locked:false,expected:'range-edit-proof'}]");
        JSONObject rejected = JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}"); rejected.put("ops", retry);
        JSONObject failure = JSON.parseObject("{results:[{op:'set_range_format',index:0,status:'failed',code:'CONFLICT',sheetId:'s1'}],applied:0,complete:false}");
        failure.put("document", observed);
        f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments", rejected));
        f.service.event(f.run, event("tool_result", "success", false, "data", failure, "verification",
                JSON.parseObject("{scope:'LIVE_EDITOR',status:'UNVERIFIED',reason:'WRITE_NO_EFFECT'}")));
        check("XLSX stale signature leaves unlock pending", "PENDING".equals(officeOperation(f, 0).getString("status")));
        f.read(observed);
        retry = JSON.parseArray(retry.toJSONString());
        retry.getJSONObject(0).put("expected", "range-proof");
        for (Object value : cells) ((JSONObject) value).getJSONObject("format").put("locked", false);
        f.edit(retry, "a", workbook(range, cells.toJSONString()));
        JSONObject proof = officeOperation(f, 0);
        check("XLSX the corrected unlock proves the originally rejected result",
                "SATISFIED".equals(proof.getString("status")) && "failed".equals(proof.getString("receiptStatus")));
        JSONObject top = workbook("A1", "[{address:'A1',format:{locked:true}}]");
        top.put("protection", JSON.parseObject("{enabled:true}"));
        f.edit(JSON.parseArray("[{op:'set_sheet_protection',sheetId:'s1',enabled:true,expected:'sheet-proof'}]"), "a", top);
        f.finish();
        check("XLSX enabling protection preserves the unlock proof and completes the run",
                "completed".equals(f.state().getString("status"))
                && proof.getString("evidenceStep").equals(officeOperation(f, 0).getString("evidenceStep")));
    }

    private static void testSpreadsheetTableFilterReadback() {
        JSONObject operation = JSON.parseObject("{op:'set_filter_criteria',tableName:'采购表',filterColumn:'B'}");
        JSONObject receipt = JSON.parseObject("{status:'applied',filter:{criteria:{B:{values:['华兴供应']}}}}");
        JSONObject document = workbook("A1", "[{address:'A1'}]");
        JSONObject structure = JSON.parseObject("{filter:{criteria:{B:{values:['华兴供应']}}},tables:[{name:'采购表',filter:{criteria:{}}}]}");
        document.put("structure", structure);
        check("XLSX sheet filter does not satisfy an Excel table filter", Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(document, operation, "s1", receipt)));
        structure.getJSONArray("tables").getJSONObject(0).put("filter", receipt.getJSONObject("filter"));
        check("XLSX reads the filter on the named Excel table", Boolean.TRUE.equals(AgentRunService.spreadsheetMatches(document, operation, "s1", receipt)));
    }

    private static void testSpreadsheetPivotReadback() {
        JSONObject op = JSON.parseObject("{op:'set_pivot_fields',pivotName:'PivotTable1'}");
        JSONObject receipt = JSON.parseObject("{status:'applied',pivotName:'PivotTable1',pivot:{name:'PivotTable1',rowFields:['供应商'],valueFields:[{field:'金额',function:'sum'}]}}");
        JSONObject document = workbook("A1", "[{address:'A1'}]");
        document.put("structure", JSON.parseObject("{pivots:[{name:'PivotTable1',rowFields:['供应商'],valueFields:[{field:'金额',function:'count'}]}]}"));
        check("XLSX saved pivot observation must match the acknowledged aggregation", Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(document, op, "s1", receipt)));
        document.getJSONObject("structure").getJSONArray("pivots").set(0, receipt.getJSONObject("pivot"));
        check("XLSX pivot readback confirms the acknowledged fields", Boolean.TRUE.equals(AgentRunService.spreadsheetMatches(document, op, "s1", receipt)));
    }

    private static void testSpreadsheetRangeReadback() {
        JSONObject op = JSON.parseObject("{op:'copy_range',sheetId:'source',destinationSheetId:'s1',range:'A1',destination:'B3'}");
        JSONObject receipt = JSON.parseObject("{status:'applied',affectedCells:[{sheetId:'s1',address:'B3',expected:'copied-format'}]}");
        JSONObject read = workbook("B3", "[{address:'B3',expected:'old-format'}]");
        check("XLSX paste target with a different cell signature is a mismatch",
                Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(read, op, "source", receipt)));
        read.getJSONArray("cells").getJSONObject(0).put("expected", "copied-format");
        check("XLSX paste readback uses the destination sheet and cell proof",
                Boolean.TRUE.equals(AgentRunService.spreadsheetMatches(read, op, "source", receipt)));
        check("XLSX matching destination has no evidence of an unacknowledged paste",
                Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(read, op, "source", null)));
        JSONObject replace = JSON.parseObject("{op:'replace_matches',find:{text:'Old'},replacement:'New'}");
        check("XLSX workbook replacement detects a mismatched cell without a single target sheet",
                Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(workbook("B3", "[{address:'B3',expected:'wrong'}]"), replace, null, receipt)));
    }

    private static void testSpreadsheetSkippedInsertions() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        String image = "{op:'insert_sheet_image',sheetId:'s1',source:{vid:1,path:'',name:'logo.png'},anchor:'F1',width:30,expected:'old'}";
        String box = "{op:'insert_sheet_text_box',sheetId:'s1',text:'Return to HR',anchor:'A12',width:60,height:10,expected:'old'}";
        String protect = "{op:'set_workbook_protection',enabled:true,expected:'old'}";
        f.edit(JSON.parseArray("[{op:'set_range_format',sheetId:'s1',range:'D3',locked:false}," + image + "," + box + "," + protect + "]"), "fsss", null);
        JSONObject doc = workbook("D3", "[{address:'D3',format:{locked:false}}]");
        f.edit(JSON.parseArray("[{op:'set_range_format',sheetId:'s1',range:'D3',locked:false}]"), "a", doc);

        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}");
        args.put("ops", JSON.parseArray(("[" + image + "," + box + "]").replace("'old'", "'fresh'")));
        doc.put("drawings", JSON.parseArray("[{id:'image',kind:'image',anchor:'F1',width:30,height:11.25,contentHash:'logo-bytes'},"
                + "{id:'box',kind:'shape',shapeType:'textBox',text:'Return to HR',anchor:'A12',width:60,height:10}]"));
        JSONObject receipt = JSON.parseObject("{results:[{index:0,op:'insert_sheet_image',status:'applied',drawingId:'image',sheetId:'s1'},"
                + "{index:1,op:'insert_sheet_text_box',status:'applied',drawingId:'box',sheetId:'s1'}],complete:true,applied:2}");
        for (int i = 0; i < 2; i++) receipt.getJSONArray("results").getJSONObject(i).put("drawing", doc.getJSONArray("drawings").getJSONObject(i));
        receipt.put("document", doc);
        f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments", args));
        f.service.event(f.run, event("tool_result", "success", true, "data", receipt));

        JSONObject reopened = JSON.parseObject(doc.toJSONString());
        reopened.getJSONArray("drawings").getJSONObject(0).put("id", "reopened-image");
        reopened.getJSONArray("drawings").getJSONObject(1).put("id", "reopened-box");
        reopened.put("workbookProtection", JSON.parseObject("{enabled:true}"));
        f.edit(JSON.parseArray("[" + protect.replace("'old'", "'fresh'") + "]"), "a", reopened);
        f.finish();
        check("XLSX acknowledged retries settle skipped drawings and workbook protection after reopen",
                "completed".equals(f.state().getString("status"))
                && "skipped".equals(officeOperation(f, 1).getString("receiptStatus"))
                && "SATISFIED".equals(officeOperation(f, 1).getString("status"))
                && "SATISFIED".equals(officeOperation(f, 2).getString("status"))
                && "SATISFIED".equals(officeOperation(f, 3).getString("status")));
    }

    private static void testSpreadsheetDrawingSupersession() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        JSONObject read = workbook("A1", "[{address:'A1'}]");
        read.put("drawings", JSON.parseArray("[{id:'box',kind:'shape',shapeType:'textBox',anchor:'A12',width:60,height:10}]"));
        f.edit(JSON.parseArray("[{op:'set_sheet_drawing',sheetId:'s1',drawingId:'box',width:80,expected:'drawing-proof'}]"), "f", read);
        JSONArray deletion = JSON.parseArray("[{op:'delete_sheet_drawing',sheetId:'s1',drawingId:'box',expected:'drawing-proof'}]");
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}"); args.put("ops", deletion);
        f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments", args));
        JSONObject receipt = JSON.parseObject("{results:[{index:0,op:'delete_sheet_drawing',status:'applied',deleted:{kind:'drawings',id:'box'},sheetId:'s1'}],complete:true,applied:1}");
        receipt.put("document", read);
        f.service.event(f.run, event("tool_result", "success", true, "data", receipt));
        check("XLSX drawing still present keeps the old edit pending", "PENDING".equals(officeOperation(f, 0).getString("status")));
        read.getJSONArray("drawings").clear();
        f.read(read);
        JSONObject operation = officeOperation(f, 0);
        check("XLSX verified deletion settles rejected geometry and retains the original receipt",
                "SATISFIED".equals(operation.getString("status")) && "failed".equals(operation.getString("receiptStatus"))
                && "TARGET_DELETED_BY_ACKNOWLEDGED_EDIT".equals(operation.getString("evidence")));
        f.finish();
        check("XLSX superseded drawing edit does not keep the run partial", "completed".equals(f.state().getString("status")));
    }

    private static void testSpreadsheetP1Readback() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        JSONObject observed = workbook("A1", "[{address:'A1'}]");
        observed.getJSONArray("sheets").add(JSON.parseObject("{id:'parameters',name:'参数',index:1,hidden:false,tabColor:'#123456'}"));
        f.edit(JSON.parseArray("[{op:'set_sheet_properties',sheetId:'parameters',hidden:true,tabColor:'#123456',expected:'s'}]"), "u", null);
        f.read(observed);
        check("XLSX wrong visibility cannot settle a sheet edit", "PENDING".equals(officeOperation(f, 0).getString("status")));
        observed.getJSONArray("sheets").getJSONObject(1).put("hidden", true);
        f.read(observed);
        check("XLSX full inventory proves properties on an inactive sheet", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.finish();

        f = new OfficeFixture("book.xlsx");
        observed = workbook("A1:A3", "[{address:'A1'},{address:'A2'},{address:'A3'}]");
        f.edit(JSON.parseArray("[{op:'set_data_validation',sheetId:'s1',range:'A1:A3',expected:'v',rule:{type:'list',items:['待复核','已复核']}}]"), "u", null);
        JSONObject rule = JSON.parseObject("{type:'list',allowBlank:true,inCellDropdown:true,inputMessage:{show:false,title:null,text:null},errorAlert:{show:true,style:'stop',title:null,text:null}}");
        rule.put("formula1", '"' + "已复核,待复核" + '"');
        JSONObject validation = JSON.parseObject("{ranges:['A1:A3']}"); validation.put("rule", rule);
        JSONArray rules = new JSONArray(); rules.add(validation); observed.put("dataValidations", rules);
        f.read(observed);
        check("XLSX wrong option order does not settle an unknown validation write", "PENDING".equals(officeOperation(f, 0).getString("status")));
        rule.put("formula1", '"' + "待复核,已复核" + '"'); f.read(observed);
        check("XLSX exact live validation settles the write", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.finish();

        // A rejected rule with an extra alert text is superseded by the later rule on the same range.
        f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_data_validation',sheetId:'s1',range:'A1:A3',expected:'v',rule:{type:'list',items:['待复核','已复核'],errorAlert:{text:'只能选'}}}]"), "f", null);
        f.edit(JSON.parseArray("[{op:'set_data_validation',sheetId:'s1',range:'A1:A3',expected:'v',rule:{type:'list',items:['待复核','已复核']}}]"), "a", null);
        f.read(observed);
        check("XLSX later rule on the same range settles a rejected validation write", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.finish();

        f = new OfficeFixture("book.xlsx");
        observed = workbook("A1", "[{address:'A1',hyperlink:{url:'https://example.com/receipt',displayText:'收据',tooltip:'旧提示'}}]");
        f.edit(JSON.parseArray("[{op:'set_cell_hyperlink',sheetId:'s1',cell:'A1',expected:'c',url:'https://example.com/receipt',tooltip:'看原件'}]"), "u", null);
        f.read(observed);
        check("XLSX wrong hyperlink tooltip leaves the write pending", "PENDING".equals(officeOperation(f, 0).getString("status")));
        observed.getJSONArray("cells").getJSONObject(0).getJSONObject("hyperlink").put("tooltip", "看原件"); f.read(observed);
        check("XLSX link target and tip settle the write", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.finish();

        f = new OfficeFixture("book.xlsx");
        observed = workbook("A1", "[{address:'A1'}]");
        observed.put("structure", JSON.parseObject("{charts:[{id:'c2',chartType:'line',dataRange:'A1:B4',dataSheetId:'s1'}]}"));
        f.edit(JSON.parseArray("[{op:'set_chart',sheetId:'s1',chartId:'c1',chartExpected:'c',chartType:'line',dataRange:'A1:B4'}]"), "u", null);
        f.read(observed);
        check("XLSX matching chart fields on another ID do not settle an edit", "PENDING".equals(officeOperation(f, 0).getString("status")));
        observed.getJSONObject("structure").getJSONArray("charts").getJSONObject(0).put("id", "c1"); f.read(observed);
        check("XLSX chart identity and data range settle the edit", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.finish();

        JSONObject rebound = JSON.parseObject("{op:'set_chart',chartId:'c1',dataRange:'A1:B4',categoryRange:'D2:D4'}");
        JSONObject chart = observed.getJSONObject("structure").getJSONArray("charts").getJSONObject(0);
        chart.put("dataSheet", "2026 O'Brien");
        chart.put("series", JSON.parseArray("[{categoryFormula:null}]"));
        check("XLSX missing chart categories cannot settle rebinding", Boolean.FALSE.equals(AgentRunService.spreadsheetMatches(observed, rebound, "s1", null)));
        chart.getJSONArray("series").getJSONObject(0).put("categoryFormula", "'2026 O''Brien'!$D$2:$D$4");
        check("XLSX quoted category binding settles rebinding", Boolean.TRUE.equals(AgentRunService.spreadsheetMatches(observed, rebound, "s1", null)));
    }

    private static void testOfficeReceiptEvidence() throws Exception {
        OfficeFixture f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'insert_table_row',table:1,row:0,expected:'table-v1'}]"), "a", null);
        check("acknowledged structure retains actual receipt evidence without inventing readback",
                "APPLIED_OPERATION_RECEIPT".equals(officeOperation(f, 0).getString("evidence")));
        f.finish(); f.next(); f.read(word());
        check("continuing cannot silently resurrect acknowledged edits", !f.state().getBooleanValue("continuing"));
        f.finish();

        f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'new'}]"), "a", null);
        f.finish(); String runId = f.run.id;
        f.service.markOfficeRoundUndone("ppt", "alice", runId); f.next();
        f.service.attachWorker(f.run); AgentRunService.beginSegment();
        try {
            JSONObject args = JSON.parseObject("{vid:1,path:'',name:'report.docx',ops:[{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'new'}]}");
            check("DOCX undo rejects replay in next continuation", "USER_UNDONE".equals(AgentRunService.previousWrite("office_edit", args).verification.getString("reason")));
        } finally { f.service.detachWorker(f.run); }
        check("DOCX undo invalidates saved current-document snapshot", f.state().getJSONArray("officeDocuments").getJSONObject(0).getBooleanValue("stale"));
        check("stale DOCX checkpoint cannot advertise old table or page expected",
                !AgentRunService.checkpoint(f.state()).getJSONArray("documents").getJSONObject(0).getJSONObject("pageLayout").containsKey("expected")
                && !AgentRunService.checkpoint(f.state()).getJSONArray("documents").getJSONObject(0).getJSONArray("elements").getJSONObject(1).containsKey("expected"));
        f.finish();

        f = new OfficeFixture("report.docx");
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'report.docx',ops:[{op:'set_header',expectedText:'',text:'Header'}]}");
        f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments", args));
        f.service.event(f.run, event("tool_result", "success", false));
        check("missing operation receipt is explicitly unknown", "unknown".equals(officeOperation(f, 0).getString("receiptStatus")));
        f.service.attachWorker(f.run); AgentRunService.beginSegment();
        try {
            com.DocSystem.agent.tool.ToolResult blocked = AgentRunService.previousWrite("office_edit", args);
            check("missing receipt blocks blind retry before readback", blocked != null && !blocked.success
                    && "WRITE_RECEIPT_UNKNOWN".equals(blocked.verification.getString("reason")));
        } finally { f.service.detachWorker(f.run); }
        JSONObject doc = word(); doc.put("sections", JSON.parseArray("[{id:'s1',headerVariants:{default:{paragraphs:[{index:0,text:'Header'}]}}}]")); f.read(doc);
        check("unknown write without data recovers from exact reachable setting", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.service.attachWorker(f.run); AgentRunService.beginSegment();
        try {
            com.DocSystem.agent.tool.ToolResult recovered = AgentRunService.previousWrite("office_edit", args);
            check("recovered DOCX setting returns receipt and does not replay", recovered != null && recovered.success);
        } finally { f.service.detachWorker(f.run); }
        f.finish();
    }

    private static void testOfficePartialRepairEvidence() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_range_values',sheetId:'s1',range:'A1:B1',values:[[1,2]]}]"), "u", null);
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null},{address:'B1',value:2,formula:null}]"));
        check("XLSX first matching read resolves exact range", "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        f.edit(JSON.parseArray("[{op:'set_cell_value',sheetId:'s1',cell:'B1',value:3}]"), "a", null);
        check("later partial-region write invalidates old read until checked", "PENDING".equals(officeOperation(f, 0).getString("status")));
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null},{address:'B1',value:3,formula:null}]")); f.finish();
        check("XLSX one-cell revision preserves remaining range obligations", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_range_format',sheetId:'s1',range:'A1:B1',bold:true,color:'#ff0000'}]"), "u", null);
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null,format:{bold:true,color:'#ff0000'}},"
                + "{address:'B1',value:2,formula:null,format:{bold:true,color:'#ff0000'}}]"));
        f.edit(JSON.parseArray("[{op:'set_cell_format',sheetId:'s1',cell:'B1',color:'#0000ff'}]"), "a", null);
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null,format:{bold:false,color:'#ff0000'}},"
                + "{address:'B1',value:2,formula:null,format:{bold:true,color:'#0000ff'}}]"));
        check("XLSX color revision cannot waive another cell bold", "PENDING".equals(officeOperation(f, 0).getString("status")));
        f.read(workbook("A1:B1", "[{address:'A1',value:1,formula:null,format:{bold:true,color:'#ff0000'}},"
                + "{address:'B1',value:2,formula:null,format:{bold:true,color:'#0000ff'}}]")); f.finish();
        check("XLSX requested format properties retain per-cell overrides", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'set_paragraph_format',paragraph:0,expectedText:'old',alignment:'center',line:1.5}]"), "u", null);
        JSONObject doc = word(); JSONObject paragraph = doc.getJSONArray("elements").getJSONObject(0);
        paragraph.put("alignment", "center"); paragraph.put("line", 360); f.read(doc);
        f.edit(JSON.parseArray("[{op:'set_paragraph_format',paragraph:0,expectedText:'old',alignment:'right'}]"), "a", null);
        paragraph.put("alignment", "right"); f.read(doc); f.finish();
        check("DOCX partial correction revises only acknowledged same property", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture("report.docx"); f.read(word());
        f.edit(JSON.parseArray("[{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'new'}]"), "u", null);
        doc = word(); doc.getJSONArray("elements").getJSONObject(0).put("text", "new"); f.read(doc);
        doc.getJSONArray("elements").getJSONObject(0).put("id", "reopened-p0"); f.read(doc);
        check("DOCX losing identity invalidates earlier observed unknown evidence", "PENDING".equals(officeOperation(f, 0).getString("status")));

        f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_cell_value',sheetId:'s1',cell:'A1',value:1}]"), "u", null);
        f.read(workbook("A1", "[{address:'A1',value:1.001,formula:null}]"));
        check("XLSX literal values compare exactly without geometry tolerance", "PENDING".equals(officeOperation(f, 0).getString("status")));
    }

    private static void testPresentationExtendedPostconditions() throws Exception {
        java.lang.reflect.Method matches = AgentRunService.class.getDeclaredMethod("presentationMutationMatches", JSONObject.class, JSONObject.class, JSONObject.class);
        matches.setAccessible(true);
        JSONObject doc = ppt(1, 0), shape = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        shape.put("rotation", 90); shape.put("type", "image"); shape.put("imageHash", "sha256:new-image");
        JSONObject op = JSON.parseObject("{op:'set_shape_rotation',shapeId:'shape0',rotation:90}");
        check("PPT observed rotation recovers convergent unknown write", Boolean.TRUE.equals(matches.invoke(null, doc, op, null)));
        op.put("rotation", 91);
        check("PPT wrong rotation stays pending", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        shape.put("chart", JSON.parseObject("{chartType:'line',series:[{name:'Sales',values:[128]}]}"));
        JSONObject chart = JSON.parseObject("{op:'set_slide_chart',shapeId:'shape0',chartType:'line',series:[{name:'Sales',values:[128]}]}");
        check("PPT chart readback matches exact series", Boolean.TRUE.equals(matches.invoke(null, doc, chart, null)));
        chart.getJSONArray("series").getJSONObject(0).getJSONArray("values").set(0, 128.001);
        check("PPT chart rejects a different value", Boolean.FALSE.equals(matches.invoke(null, doc, chart, null)));
        shape.put("paragraphs", JSON.parseArray("[{text:'Company website',hyperlinks:[{start:8,end:15,text:'website',url:'https://www.example.com'}]}]"));
        JSONObject link = JSON.parseObject("{op:'set_slide_hyperlink',shapeId:'shape0',url:'https://www.example.com',textRange:{exactText:'website'}}");
        check("PPT link readback proves the requested span", Boolean.TRUE.equals(matches.invoke(null, doc, link, null)));
        link.getJSONObject("textRange").put("exactText", "Company");
        check("PPT link on wrong span stays pending", Boolean.FALSE.equals(matches.invoke(null, doc, link, null)));

        op = JSON.parseObject("{op:'replace_slide_image',shapeId:'shape0'}");
        check("PPT image hash alone cannot settle unknown source image write", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        JSONObject receipt = JSON.parseObject("{status:'applied',shapeId:'shape0',imageHash:'sha256:new-image'}");
        check("PPT image receipt binds expected hash and identity", Boolean.TRUE.equals(matches.invoke(null, doc, op, receipt)));
        receipt.put("imageHash", "sha256:other");
        check("PPT changed image content invalidates postcondition", Boolean.FALSE.equals(matches.invoke(null, doc, op, receipt)));
        op = JSON.parseObject("{op:'reorder_shape',shapeId:'shape0',toIndex:0}");
        check("PPT actual ordered shapes prove layer placement", Boolean.TRUE.equals(matches.invoke(null, doc, op, null)));
        op.put("toIndex", 1);
        check("PPT missing layer cannot prove placement", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        op = JSON.parseObject("{op:'duplicate_shape',shapeId:'original',x:1,y:2}");
        shape.put("x", 1); shape.put("y", 2);
        check("PPT apparent duplicate requires acknowledged creation identity", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        check("PPT acknowledged duplicate checks requested geometry", Boolean.TRUE.equals(matches.invoke(null, doc, op, receipt)));
        shape.put("type", "table"); shape.put("width", 30); shape.put("height", 40);
        shape.put("table", JSON.parseObject("{rows:[{cells:[{address:'A1',text:'Hello',paragraphs:[{alignment:'left',runs:[{text:'Hello',format:{bold:true,fontEastAsia:'Droid Sans Fallback',fontComplexScript:'Liberation Sans'}}]}],fill:'#ff0000',verticalAlignment:'center'}]}]}"));
        op = JSON.parseObject("{op:'set_slide_table_cell_format',shapeId:'shape0',tableRange:'A1',bold:true,fill:'#FF0000',verticalAlignment:'center',fontEastAsia:'Droid Sans Fallback',fontComplexScript:'Liberation Sans'}");
        check("PPT observed cell formatting recovers unknown write", Boolean.TRUE.equals(matches.invoke(null, doc, op, null)));
        op.put("fontComplexScript", "Arial");
        check("PPT wrong cell script font stays pending", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        op = JSON.parseObject("{op:'insert_slide_table',slideId:'slide0',x:1,y:2,width:30,height:40,values:[['Hello']]}");
        check("PPT new table requires receipt identity", Boolean.FALSE.equals(matches.invoke(null, doc, op, null)));
        check("PPT new table readback checks values and geometry", Boolean.TRUE.equals(matches.invoke(null, doc, op, receipt)));
    }

    private static void testOfficeMediaAndDimensionEvidence() throws Exception {
        for (String kind : new String[]{"delete_image", "replace_image"}) {
            OfficeFixture f = new OfficeFixture("report.docx");
            JSONArray ops = JSON.parseArray("[{op:'" + kind + "',imageId:'img0',expected:'image-v1',source:{vid:1,path:'',name:'new.png'}}]");
            f.edit(ops, "a", null);
            JSONObject data = new JSONObject(true);
            data.put("results", JSON.parseArray("[{index:0,op:'" + kind + "',status:'applied',"
                    + ("delete_image".equals(kind) ? "deleted:{kind:'images',id:'img0'}"
                            : "imageId:'img0',drawingId:'drawing0',contentHash:'new-hash',width:20,height:30") + "}]"));
            f.service.event(f.run, event("tool_result", "success", true, "data", data, "verification", JSON.parseObject("{status:'VERIFIED',scope:'LIVE_EDITOR'}")));
            JSONObject doc = word();
            if ("replace_image".equals(kind)) doc.put("images", JSON.parseArray("[{imageId:'img0',drawingId:'drawing0',contentHash:'wrong-hash',width:20,height:30}]"));
            else doc.put("images", JSON.parseArray("[{imageId:'img0'}]"));
            f.read(doc);
            check("DOCX acknowledged image still requires matching observed outcome " + kind, "PENDING".equals(officeOperation(f, 0).getString("status")));
            if ("replace_image".equals(kind)) doc.getJSONArray("images").getJSONObject(0).put("contentHash", "new-hash");
            else doc.put("images", new JSONArray());
            f.read(doc); f.finish();
            check("DOCX image identity and content evidence settle " + kind, "completed".equals(f.state().getString("status")));
        }
        for (double width : new double[]{12.14, 12.16}) {
            OfficeFixture f = new OfficeFixture("book.xlsx");
            f.edit(JSON.parseArray("[{op:'set_column_width',sheetId:'s1',column:2,width:12,expected:'column-v1'}]"), "u", null);
            JSONObject doc = workbook("A1", "[{address:'A1',value:'',formula:null}]");
            JSONArray columns = JSON.parseArray("[{column:2,width:12,hidden:false,customWidth:true,bestFit:false}]"); columns.getJSONObject(0).put("width", width); doc.put("columns", columns); f.read(doc);
            check("XLSX only UI column width accepts SDK quantization " + width,
                    (width < 12.15 ? "SATISFIED" : "PENDING").equals(officeOperation(f, 0).getString("status")));
        }
        OfficeFixture f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_range_values',sheetId:'s1',range:'A1:B1',values:[[null,true]]}]"), "u", null);
        f.finish(); f.next();
        f.read(workbook("A1:B1", "[{address:'A1',value:'',formula:null},{address:'B1',value:true,formula:null}]")); f.finish();
        check("XLSX clearing via null survives durable continuation without losing meaning", "completed".equals(f.state().getString("status")));
    }

    private static void testOfficeReviewCorrections() throws Exception {
        for (String filename : new String[]{"deck.pptx", "report.docx", "book.xlsx"}) {
            JSONObject document = filename.endsWith("pptx") ? ppt(1, 0) : filename.endsWith("docx") ? word()
                    : workbook("A1", "[{address:'A1',value:42,formula:null}]");
            JSONObject state = JSON.parseObject("{officeDocuments:[],steps:[]}");
            JSONObject source = JSON.parseObject("{id:'read',name:'office_read',status:'success',arguments:{vid:1,path:'',name:'target'}}");
            source.getJSONObject("arguments").put("name", filename); source.put("data", document);
            AgentRunService.reconcileOffice(state, source);
            check("read updates current observation " + filename, state.getJSONArray("officeDocuments").size() == 1
                    && document.equals(state.getJSONArray("officeDocuments").getJSONObject(0).getJSONObject("document")));
            if (!filename.endsWith("pptx")) check("read records live observation scope", "LIVE_EDITOR".equals(
                    state.getJSONArray("officeDocuments").getJSONObject(0).getString("scope")));
            if (filename.endsWith("pptx")) {
                state.getJSONArray("officeDocuments").getJSONObject(0).put("stale", true);
                document.put("structureExpected", "old-structure");
                JSONObject checkpoint = AgentRunService.checkpoint(state).getJSONArray("documents").getJSONObject(0);
                check("stale PPT checkpoint strips all mutation preconditions", checkpoint.getBooleanValue("stale")
                        && !checkpoint.containsKey("structureExpected") && !checkpoint.toJSONString().contains("\"expected\""));
            }
        }
        for (String axis : new String[]{"row", "column"}) {
            boolean row = "row".equals(axis); String key = row ? "height" : "width";
            OfficeFixture f = new OfficeFixture("book.xlsx");
            JSONArray ops = JSON.parseArray("[{op:'set_" + axis + "_" + key + "',sheetId:'s1'," + axis + ":2," + key + ":12,expected:'before'}]");
            f.edit(ops, "u", null);
            JSONObject doc = workbook("A1", "[{address:'A1',value:'',formula:null}]");
            JSONObject dimension = JSON.parseObject("{hidden:true,customHeight:true,customWidth:true,bestFit:false}");
            dimension.put(axis, 2); dimension.put(key, 12); doc.put(row ? "rows" : "columns", new JSONArray(java.util.Arrays.asList(dimension)));
            f.read(doc);
            check("same size on hidden " + axis + " cannot recover unknown write", "PENDING".equals(officeOperation(f, 0).getString("status")));
            dimension.put("hidden", false); dimension.put(row ? "customHeight" : "customWidth", false); f.read(doc);
            check("missing explicit size flag cannot recover unknown " + axis, "PENDING".equals(officeOperation(f, 0).getString("status")));
            dimension.put(row ? "customHeight" : "customWidth", true); f.read(doc);
            check("size, visibility and native flags settle " + axis, "SATISFIED".equals(officeOperation(f, 0).getString("status")));
            f.edit(JSON.parseArray("[{op:'set_" + axis + "_hidden',sheetId:'s1'," + axis + ":2,hidden:true,expected:'later'}]"), "a", null);
            dimension.put("hidden", true); f.read(doc);
            check("acknowledged later hiding revises only visibility " + axis, "SATISFIED".equals(officeOperation(f, 0).getString("status")));
        }
    }

    private static void testOfficeSettlementByTarget() throws Exception {
        for (String variant : new String[]{"same", "no retry", "different anchor", "different title", "wrong layout", "no readback", "unknown"}) {
            OfficeFixture f = new OfficeFixture();
            JSONObject before = JSON.parseObject("{full:true,structureExpected:'deck-before',slides:["
                    + "{id:'1368',index:0,shapes:[]},{id:'other',index:1,shapes:[]}]}");
            JSONArray failed = JSON.parseArray("[{op:'insert_slide',afterSlideId:'1368',title:'目录',layoutId:'872',expected:'deck-before'}]");
            f.edit(failed, "unknown".equals(variant) ? "u" : "f", before,
                    "unknown".equals(variant) ? null : JSON.parseArray("[{code:'INVALID_LAYOUT_CONTENT'}]"));
            f.service.attachWorker(f.run); AgentRunService.beginSegment();
            try {
                JSONObject args = f.state().getJSONArray("steps").getJSONObject(0).getJSONObject("arguments");
                com.DocSystem.agent.tool.ToolResult previous = AgentRunService.previousWrite("office_edit", args);
                check("only unknown insert receipt blocks identical retry: " + variant, "unknown".equals(variant)
                        ? previous != null && "WRITE_RECEIPT_UNKNOWN".equals(previous.verification.getString("reason"))
                        : previous == null);
            } finally { f.service.detachWorker(f.run); }
            if (!"no retry".equals(variant) && !"unknown".equals(variant)) {
                JSONArray repair = JSON.parseArray(failed.toJSONString());
                JSONObject op = repair.getJSONObject(0);
                op.put("layoutId", "800");
                if ("different anchor".equals(variant)) op.put("afterSlideId", "other");
                if ("different title".equals(variant)) op.put("title", "摘要");
                JSONObject after = JSON.parseObject(before.toJSONString());
                JSONArray slides = after.getJSONArray("slides");
                JSONObject inserted = JSON.parseObject("{id:'0_1337',layout:{id:'800'},shapes:["
                        + "{id:'0_1376',text:'目录',placeholder:{kind:'title'}}]}");
                if ("wrong layout".equals(variant)) inserted.getJSONObject("layout").put("id", "872");
                inserted.getJSONArray("shapes").getJSONObject(0).put("text", op.getString("title"));
                slides.add("different anchor".equals(variant) ? 2 : 1, inserted);
                boolean readback = !"no readback".equals(variant);
                f.edit(repair, "a", readback ? after : null, JSON.parseArray("[{slideId:'0_1337',shapeIds:['0_1376']}]"));
                if (readback) f.read(after);
            }
            AgentResponse response = AgentResponse.ok("目录页处理结果");
            response.addMetadata("completionReview", JSON.parseObject("{status:'MODEL_REVIEWED'}"));
            f.service.finish(f.run, response);
            check("PPTX contract 4 terminal status: " + variant, ("same".equals(variant) ? "completed" : "partial")
                    .equals(f.state().getString("status")));
            String answer = response.getMessage();
            boolean uncertain = "unknown".equals(variant) || "wrong layout".equals(variant);
            check("PPTX uncertainty notice is reserved for unknown receipt or mismatched readback: " + variant,
                    uncertain == answer.contains("写入回执未知或读回核验未通过"));
            if ("same".equals(variant)) {
                JSONObject check = officeOperation(f, 0);
                check("corrected layout becomes the postcondition and the rejection remains auditable",
                        "800".equals(check.getJSONObject("postcondition").getString("layoutId"))
                        && "failed".equals(check.getString("receiptStatus")) && "SATISFIED".equals(check.getString("status")));
            } else if ("no readback".equals(variant)) {
                check("an observed retry is never described as missing", !answer.contains("后续没有操作补做同一目标"));
            } else if (!uncertain) {
                check("unsettled rejection names the step and the absent change: " + variant,
                        answer.contains("第 1 步") && answer.contains("insert_slide") && answer.contains("明确失败")
                        && answer.contains("没有改动文件") && answer.contains("后续没有操作补做同一目标"));
            }
        }

        OfficeFixture f = new OfficeFixture();
        f.edit(textOps(2), "af", ppt(2, 1));
        check("mixed batch independently tracks applied and failed ops", "SATISFIED".equals(officeOperation(f, 0).getString("status"))
                && "PENDING".equals(officeOperation(f, 1).getString("status")));
        JSONArray repair = JSON.parseArray("[{op:'set_shape_text',shapeId:'shape1',slide:0,expected:'fresh',text:'Corrected'}]");
        JSONObject doc = ppt(2, 2);
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(1).put("text", "Corrected");
        f.edit(repair, "a", doc); f.finish();
        check("retry for only the failed item settles the mixed batch", "completed".equals(f.state().getString("status"))
                && "SATISFIED".equals(officeOperation(f, 0).getString("status"))
                && "Corrected".equals(officeOperation(f, 1).getJSONObject("postcondition").getString("text")));

        f = new OfficeFixture("report.docx");
        f.read(word());
        f.edit(JSON.parseArray("[{op:'set_paragraph_text',paragraph:0,expectedText:'stale',text:'Draft'}]"), "f", null,
                JSON.parseArray("[{code:'CONFLICT'}]"));
        doc = word(); doc.getJSONArray("elements").getJSONObject(0).put("text", "Approved");
        f.edit(JSON.parseArray("[{op:'set_paragraph_text',paragraph:0,expectedText:'old',text:'Approved'}]"), "a", doc,
                JSON.parseArray("[{paragraphId:'p0'}]"));
        f.finish();
        check("Word settles a changed write value on the same paragraph anchor", "completed".equals(f.state().getString("status"))
                && "Approved".equals(officeOperation(f, 0).getJSONObject("postcondition").getString("text")));

        f = new OfficeFixture("book.xlsx");
        f.edit(JSON.parseArray("[{op:'set_range_values',sheetId:'s1',range:'A1:B1',expected:'stale',values:[[1,2]]}]"), "f", null,
                JSON.parseArray("[{code:'CONFLICT'}]"));
        f.edit(JSON.parseArray("[{op:'set_range_values',sheetId:'s1',range:'$A$1:$B$1',expected:'fresh',values:[[3,4]]}]"), "a",
                workbook("A1:B1", "[{address:'A1',value:3,formula:null},{address:'B1',value:4,formula:null}]"));
        f.finish();
        check("Excel settles corrected values and expected on the same normalized range", "completed".equals(f.state().getString("status"))
                && "fresh".equals(officeOperation(f, 0).getJSONObject("postcondition").getString("expected")));
    }

    private static void testOfficePostconditionRecovery() throws Exception {
        OfficeFixture f = new OfficeFixture();
        f.edit(textOps(26), "afssssssssssssssssssssssss", ppt(26, 1));
        JSONObject original = f.state().getJSONArray("steps").getJSONObject(0);
        check("probe partial has known per-item outcomes", "WRITE_PARTIALLY_APPLIED".equals(original.getJSONObject("verification").getString("reason")));
        f.service.attachWorker(f.run); AgentRunService.beginSegment();
        try {
            JSONObject batch = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}"); batch.put("ops", textOps(26));
            check("known partial allows corrected retry", AgentRunService.previousWrite("office_edit", batch) == null);
        } finally { f.service.detachWorker(f.run); }
        f.finish(); check("partial batch cannot finish", "partial".equals(f.state().getString("status")));
        f.next();
        f.read(JSON.parseObject("{slides:[],full:true}"));
        check("successful empty read cannot settle a batch", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
        f.read(ppt(26, 26), "other.pptx");
        check("different document cannot settle a batch", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
        f.read(ppt(26, 25)); f.finish();
        check("one skipped item still unmet keeps partial", "partial".equals(f.state().getString("status")));
        f.next();
        JSONArray repair = textOps(26); repair.remove(0);
        f.edit(repair, String.join("", Collections.nCopies(25, "a")), ppt(26, 26));
        JSONObject inherited = f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0);
        check("stable shape IDs ignore obsolete slide indexes", AgentRunService.isRecoveredOfficeWrite(inherited));
        check("original failed receipt and error states remain auditable", "failed".equals(inherited.getString("status"))
                && inherited.getJSONObject("data").equals(original.getJSONObject("data"))
                && inherited.getJSONObject("verification").equals(original.getJSONObject("verification")));
        JSONArray checked = inherited.getJSONObject("resolution").getJSONArray("operations");
        check("applied failed and skipped each retain a recovery path", "applied".equals(checked.getJSONObject(0).getString("receiptStatus"))
                && "failed".equals(checked.getJSONObject(1).getString("receiptStatus"))
                && "skipped".equals(checked.getJSONObject(25).getString("receiptStatus")));
        AgentResponse response = AgentResponse.ok("All requirements completed");
        final String[] reviewed = {null};
        TaskCompletionReview.apply(response, f.state(), new JSONArray(), null, "alice", new com.DocSystem.agent.llm.LLMService() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, com.DocSystem.agent.llm.ResolvedLlmConfig model) {
                reviewed[0] = String.valueOf(messages.get(1).get("content")); return java.util.Arrays.asList(StreamChunk.text("{complete:true,missing:[]}"), StreamChunk.done()).iterator();
            }
        }, null);
        check("recovered failures no longer suppress completion review", reviewed[0] != null && reviewed[0].contains("RESOLVED"));
        f.service.finish(f.run, response);
        check("actual finish state completes after all postconditions", "completed".equals(f.state().getString("status"))
                && !Boolean.TRUE.equals(response.getMetadata().get("verificationPending")));
    }

    private static void testPresentationAcknowledgedRetry() throws Exception {
        OfficeFixture f = new OfficeFixture();
        JSONObject doc = JSON.parseObject("{full:true,slides:[{id:'cover',index:0,shapes:["
                + "{id:'website',text:'Company website',paragraphs:[{text:'Company website',hyperlinks:[]}]}]},"
                + "{id:'details',index:1,shapes:[{id:'summary',text:'Monthly totals',paragraphs:[{text:'Monthly totals',hyperlinks:[]}]},"
                + "{id:'appendix-link',text:'Order rules\\nSee appendix',paragraphs:[{text:'Order rules',hyperlinks:[]},{text:'See appendix',hyperlinks:[]}]}]},"
                + "{id:'appendix',index:2,shapes:[]}]}");
        JSONArray rejected = JSON.parseArray("[{op:'set_slide_hyperlink',slide:1,shapeId:'summary',expected:'old-summary',"
                + "textRange:{exactText:'See appendix'},targetSlideId:'appendix'},"
                + "{op:'set_slide_hyperlink',slide:0,shapeId:'website',expected:'old-website',"
                + "text:'Company website',url:'https://www.example.com'}]");
        f.edit(rejected, "fs", doc, JSON.parseArray("[{code:'INVALID_TEXT_RANGE'},{}]"));
        JSONArray repair = JSON.parseArray(rejected.toJSONString());
        repair.getJSONObject(0).put("shapeId", "appendix-link");
        repair.getJSONObject(0).put("expected", "link-shape");
        repair.getJSONObject(0).put("paragraph", 1);
        repair.getJSONObject(1).remove("text");
        repair.getJSONObject(1).put("textRange", JSON.parseObject("{exactText:'Company website'}"));
        JSONArray proofs = JSON.parseArray("[{shapeId:'appendix-link',slideId:'details',paragraph:1,"
                + "hyperlink:{start:0,end:12,text:'See appendix',targetSlideId:'appendix'}},"
                + "{shapeId:'website',slideId:'cover',paragraph:0,hyperlink:{start:0,end:15,text:'Company website',url:'https://www.example.com'}}]");
        f.edit(repair, "aa", doc, proofs);
        check("PPTX corrected receipt alone does not settle a rejected link", "PENDING".equals(officeOperation(f, 0).getString("status")));
        JSONArray slides = doc.getJSONArray("slides");
        slides.getJSONObject(1).getJSONArray("shapes").getJSONObject(1).getJSONArray("paragraphs").getJSONObject(1)
                .getJSONArray("hyperlinks").add(proofs.getJSONObject(0).getJSONObject("hyperlink"));
        slides.getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONArray("paragraphs").getJSONObject(0)
                .getJSONArray("hyperlinks").add(proofs.getJSONObject(1).getJSONObject("hyperlink"));
        f.read(doc);
        f.finish();
        check("PPTX later receipts and readback settle failed and skipped links", "completed".equals(f.state().getString("status"))
                && "failed".equals(officeOperation(f, 0).getString("receiptStatus"))
                && "skipped".equals(officeOperation(f, 1).getString("receiptStatus")));
    }

    private static void testOfficeUnknownAndFormatRecovery() throws Exception {
        OfficeFixture f = new OfficeFixture(); JSONArray ops = textOps(1);
        ops.getJSONObject(0).put("font", "Arial"); ops.getJSONObject(0).put("size", 20);
        f.edit(ops, "u", null); f.finish(); f.next();
        JSONObject wrong = ppt(1, 1); wrong.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                .getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 18);
        f.read(wrong); f.finish();
        check("matching text without requested format cannot settle unknown", "partial".equals(f.state().getString("status")));
        f.next(); f.read(ppt(1, 1));
        f.service.attachWorker(f.run); AgentRunService.beginSegment();
        try {
            JSONObject target = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}"); target.put("ops", ops);
            com.DocSystem.agent.tool.ToolResult recovered = AgentRunService.previousWrite("office_edit", target);
            check("postcondition evidence returns a receipt without replay", recovered != null && recovered.success
                    && ((JSONObject) recovered.data).getBooleanValue("recovered"));
        } finally { f.service.detachWorker(f.run); }
        f.finish(); check("convergent unknown edit is resolved by exact snapshot", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture(); ops = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',paragraph:1,size:24}]");
        f.edit(ops, "f", null);
        JSONObject doc = ppt(1, 0); JSONArray paragraphs = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONArray("paragraphs");
        JSONObject second = JSON.parseObject(paragraphs.getJSONObject(0).toJSONString());
        second.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 24); paragraphs.add(second);
        f.read(doc); f.finish();
        check("paragraph-specific format checks only requested paragraph", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture(); ops = textOps(1); f.edit(ops, "f", null);
        JSONArray corrected = textOps(1); corrected.getJSONObject(0).put("text", "Revised title");
        doc = ppt(1, 0); doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).put("text", "Revised title");
        f.edit(corrected, "a", doc); f.finish();
        check("later successful same-target revision settles validation failure", "completed".equals(f.state().getString("status")));
    }

    private static void testOfficeInsertAndPartitions() throws Exception {
        OfficeFixture f = new OfficeFixture();
        JSONArray insert = JSON.parseArray("[{op:'insert_slide',afterSlideId:'slide0',expected:'structure-v1',title:'Contents',body:'One\\nTwo'}]");
        f.edit(insert, "u", null);
        JSONObject doc = ppt(1, 0);
        JSONObject slide = JSON.parseObject("{id:'toc',index:1,shapes:[{id:'toc-title',text:'Contents'},{id:'toc-body',text:'One\\nTwo'}]}");
        doc.getJSONArray("slides").add(slide);
        f.read(doc); f.finish();
        check("unknown insertion cannot be inferred from similar page content", "partial".equals(f.state().getString("status")));
        f.next(); f.edit(insert, "a", null);
        JSONObject current = f.state();
        JSONObject last = current.getJSONArray("steps").getJSONObject(0);
        last.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("slideId", "toc");
        last.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("shapeIds", JSON.parseArray("['toc-title','toc-body']"));
        // Supply an acknowledged identity through the actual event path, then read its postconditions.
        JSONObject results = last.getJSONObject("data");
        f.service.event(f.run, event("tool_result", "success", true, "data", results, "verification", JSON.parseObject("{status:'VERIFIED'}")));
        f.read(doc); f.finish();
        check("another insertion cannot resolve an identity-less unknown side effect", "partial".equals(f.state().getString("status")));

        f = new OfficeFixture(); f.edit(insert, "f", null); f.edit(insert, "a", null);
        current = f.state(); last = current.getJSONArray("steps").getJSONObject(1);
        last.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("slideId", "toc");
        last.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("shapeIds", JSON.parseArray("['toc-title','toc-body']"));
        f.service.event(f.run, event("tool_result", "success", true, "data", last.get("data"), "verification", JSON.parseObject("{status:'VERIFIED'}")));
        f.read(doc); f.finish();
        check("acknowledged insertion identity settles known failed insertion", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture(); f.edit(textOps(2), "fs", null);
        JSONObject first = ppt(2, 1); first.put("full", false);
        first.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(1);
        f.read(first);
        JSONObject secondDoc = ppt(2, 2); secondDoc.put("full", false);
        secondDoc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(0);
        secondDoc.getJSONArray("slides").getJSONObject(0).put("id", "slide1");
        f.read(secondDoc); f.finish();
        check("partition reads retain separately proven postconditions", "completed".equals(f.state().getString("status")));
    }

    private static void testContinuationKeepsExplicitNulls() throws Exception {
        OfficeFixture f = new OfficeFixture("book.xlsx");
        JSONObject observed = workbook("A1:B1", "[{address:'A1',value:15,formula:null,mergedRange:null,format:{fill:null}},{address:'B1',value:'Unobserved format'}]");
        observed.put("date1904", false);
        observed.put("pageSetup", JSON.parseObject("{paperSizeSpecified:false,paperWidthMm:210,paperHeightMm:297,orientation:'portrait',scale:100}"));
        observed.put("sheetFormat", JSON.parseObject("{nativeDefaultRowHeight:null,defaultRowCustomHeight:false}"));
        observed.put("dimensionsTruncated", false);
        f.edit(JSON.parseArray("[{op:'set_cell_value',sheetId:'s1',cell:'A1',value:15,expected:'old'}]"), "a",
                observed);
        AgentResponse response = AgentResponse.ok("Incorrect preservation claim");
        response.addMetadata("status", "partial");
        response.addMetadata("completionReview", JSON.parseObject("{status:'INCOMPLETE',missing:['No merged header was observed']}"));
        f.service.finish(f.run, response);
        for (int i = 0; i < 2; i++) {
            String rendered = f.service.continuationContext("ppt", "alice");
            check("continuation preserves explicit absence " + i, rendered.contains("\"formula\":null")
                    && rendered.contains("\"mergedRange\":null") && rendered.contains("\"fill\":null"));
            check("continuation retains concrete review gap " + i, rendered.contains("No merged header was observed"));
            JSONObject retained = AgentRunService.checkpoint(f.state()).getJSONArray("documents").getJSONObject(0);
            for (String field : new String[]{"date1904", "pageSetup", "sheetFormat", "dimensionsTruncated"})
                check("continuation retains spreadsheet context " + field + " " + i, retained.containsKey(field)
                        && java.util.Objects.equals(observed.get(field), retained.get(field)));
            check("rendered context preserves paper absence and date system " + i, rendered.contains("\"paperSizeSpecified\":false")
                    && rendered.contains("\"date1904\":false") && rendered.contains("\"nativeDefaultRowHeight\":null"));
            JSONObject last = AgentRunService.checkpoint(f.state()).getJSONArray("documents").getJSONObject(0).getJSONArray("cells").getJSONObject(1);
            check("missing observation is not invented " + i, !last.containsKey("formula") && !last.containsKey("mergedRange"));
            f.next();
            f.service.attachWorker(f.run); AgentRunService.beginSegment();
            try {
                com.DocSystem.agent.tool.ToolResult receipt = AgentRunService.previousWrite("office_edit", JSON.parseObject("{vid:1,path:'',name:'book.xlsx',ops:[{op:'set_cell_value',sheetId:'s1',cell:'A1',value:15,expected:'old'}]}"));
                check("continuation never replays confirmed write " + i, receipt != null && receipt.success);
            } finally { f.service.detachWorker(f.run); }
            f.service.finish(f.run, response);
        }
    }

    private static void testStructuredContinuation() throws Exception {
        OfficeFixture f = new OfficeFixture();
        f.service.setQuery(f.run, "美化并增加目录 [focus:deck.pptx]");
        f.service.attachWorker(f.run);
        try {
            AgentRunService.enableSteering();
            f.service.submitInput("ppt", "alice", f.run.id, "correction", "steer", "保留正文原文，目录单独一页");
            AgentRunService.takeSteering();
        } finally { f.service.detachWorker(f.run); }
        JSONObject doc = ppt(1, 0);
        f.read(doc); AgentResponse partial = AgentResponse.ok("Need more work"); partial.addMetadata("status", "partial");
        f.service.finish(f.run, partial);
        int previousLength = 0;
        for (int i = 0; i < 5; i++) {
            String context = f.service.continuationContext("ppt", "alice");
            check("checkpoint includes original goal user correction and current object version", context.contains("美化并增加目录")
                    && context.contains("保留正文原文") && context.contains("shape0") && context.contains("structure-v2"));
            check("checkpoint never embeds rendered prompt or repeated receipt JSON", !context.contains("renderedPrompt")
                    && !context.contains("inheritedWriteReceipts") && !context.contains("上一任务：上一任务："));
            if (previousLength > 0) check("repeated continuation has bounded stable size", context.length() <= previousLength + 100);
            previousLength = context.length(); f.next();
            f.service.setQuery(f.run, context + "\n继续");
            JSONObject state = f.state();
            check("original and current goal are separate from rendered prompt", "美化并增加目录".equals(state.getString("originalQuery"))
                    && "继续".equals(state.getString("inputQuery")) && state.getString("query").contains("保留正文原文")
                    && !state.getString("query").contains("任务续接检查点") && state.getString("renderedPrompt").contains("任务续接检查点"));
            check("latest complete snapshot survives service restart", doc.equals(state.getJSONArray("officeDocuments").getJSONObject(0).getJSONObject("document")));
            partial = AgentResponse.ok("Continue"); partial.addMetadata("status", "partial"); f.service.finish(f.run, partial);
        }
    }

    private static void testOfficeValidationRejections() throws Exception {
        for (boolean mismatch : new boolean[]{false, true}) {
            OfficeFixture f = new OfficeFixture();
            JSONObject args = mismatch ? JSON.parseObject("{vid:1,path:'',name:'deck.pptx',ops:[{op:'set_text_format',paragraph:0,expectedText:'old',size:20}]}") : new JSONObject();
            com.DocSystem.agent.tool.ToolRegistry actual = new com.DocSystem.agent.tool.ToolRegistry();
            for (com.DocSystem.agent.tool.ToolDefinition tool : com.DocSystem.agent.tool.OfficeToolFactory.createTools("alice", "ppt", null, null, "")) actual.register(tool);
            // Exercise the real pre-dispatch validators without permission policy or editor access.
            com.DocSystem.agent.tool.ToolResult result = mismatch ? actual.find("office_edit").executor.execute(args)
                    : actual.execute("office_edit", args);
            check("real validation is rejected without receipt", !result.success && result.verification == null
                    && (!mismatch ? result.data == null : result.data instanceof JSONObject
                        && "NONE_VALIDATION_REJECTION".equals(((JSONObject) result.data).getString("sideEffect"))));
            f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments", args));
            f.service.event(f.run, event("tool_result", "success", false, "error", result.error, "data", result.data));
            JSONObject rejection = f.state().getJSONArray("steps").getJSONObject(0);
            check("only proven validation rejection is side-effect free", AgentRunService.isOfficeValidationRejection(rejection));
            f.finish(); f.next();
            f.service.attachWorker(f.run); AgentRunService.beginSegment();
            try { check("validation rejection does not create unknown replay debt", AgentRunService.previousWrite("office_edit", args) == null); }
            finally { f.service.detachWorker(f.run); }
            f.edit(textOps(1), "a", ppt(1, 1));
            AgentResponse response = AgentResponse.ok("Done");
            TaskCompletionReview.apply(response, f.state(), new JSONArray(), null, "alice", new com.DocSystem.agent.llm.LLMService() {
                @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, com.DocSystem.agent.llm.ResolvedLlmConfig model) {
                    check("review sees validation audit", String.valueOf(messages.get(1).get("content")).contains("NONE_VALIDATION_REJECTION"));
                    return java.util.Arrays.asList(StreamChunk.text("{complete:true,missing:[]}"), StreamChunk.done()).iterator();
                }
            }, null);
            f.service.finish(f.run, response);
            check("validation rejection can finish only after task review", "completed".equals(f.state().getString("status")));
            rejection.put("verification", JSON.parseObject("{status:'UNVERIFIED',reason:'WRITE_RECEIPT_UNKNOWN'}"));
            check("unknown receipt cannot be treated as validation rejection", !AgentRunService.isOfficeValidationRejection(rejection));
        }
        JSONObject rejection = JSON.parseObject("{name:'office_edit',status:'failed',data:{sideEffect:'NONE_VALIDATION_REJECTION',capabilities:{operations:['delete_slide']}}}");
        check("explicit validator side effect is accepted", AgentRunService.isOfficeValidationRejection(rejection));
        for (String field : new String[]{"results", "document", "applied", "complete", "undoId"}) {
            rejection.getJSONObject("data").put(field, new JSONObject());
            check("execution payload cannot claim no side effects: " + field, !AgentRunService.isOfficeValidationRejection(rejection));
            rejection.getJSONObject("data").remove(field);
        }
        rejection.put("rejectedByUser", true);
        check("user rejection is not validator rejection", !AgentRunService.isOfficeValidationRejection(rejection));
    }

    private static void testOfficeReconcileBoundaries() throws Exception {
        OfficeFixture f = new OfficeFixture(); f.edit(textOps(2), "fs", null);
        JSONObject doc = ppt(2, 1); doc.put("full", false);
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(1); f.read(doc);
        doc = ppt(2, 2); doc.put("full", false); doc.put("structureExpected", "after-insertion");
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(0); f.read(doc); f.finish();
        check("structure change invalidates omitted-object evidence", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)) && !"completed".equals(f.state().getString("status")));

        f = new OfficeFixture(); f.edit(textOps(2), "fs", null);
        doc = ppt(2, 1); doc.put("full", false);
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(1); f.read(doc);
        doc = ppt(2, 2); doc.put("full", false);
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").remove(0); f.read(doc);
        check("missing shape on an included slide invalidates earlier evidence", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));

        f = new OfficeFixture();
        JSONArray ops = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',size:24}]");
        f.edit(ops, "u", null);
        JSONArray repair = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',paragraph:0,size:20}]");
        doc = ppt(1, 0);
        JSONArray paragraphs = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONArray("paragraphs");
        paragraphs.add(JSON.parseObject(paragraphs.getJSONObject(0).toJSONString()));
        f.edit(repair, "a", doc); f.finish();
        check("one paragraph revision cannot waive whole-shape format", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)) && !"completed".equals(f.state().getString("status")));
        f.next();
        paragraphs.getJSONObject(1).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 24);
        f.read(doc); f.finish();
        check("paragraph revision preserves other paragraphs original obligations", "completed".equals(f.state().getString("status")));

        f = new OfficeFixture();
        ops = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',paragraph:0,size:24},"
                + "{op:'set_shape_text_format',shapeId:'shape0',paragraph:1,size:28}]");
        f.edit(ops, "af", null);
        doc = ppt(1, 0); paragraphs = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONArray("paragraphs");
        paragraphs.add(JSON.parseObject(paragraphs.getJSONObject(0).toJSONString()));
        paragraphs.getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 24);
        JSONArray secondParagraph = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',paragraph:1,size:28}]");
        paragraphs.getJSONObject(1).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 28);
        f.edit(secondParagraph, "a", doc);
        check("different paragraph repair resolves known batch conflict independently", AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
        paragraphs.getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 28);
        f.read(doc);
        check("second paragraph cannot supersede first paragraph format", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));

        f = new OfficeFixture();
        ops = JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',size:24},"
                + "{op:'set_shape_text_format',shapeId:'shape0',paragraph:0,size:20}]");
        f.edit(ops, "aa", doc = ppt(1, 0));
        check("later operation in same batch revises only selected paragraph", AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));

        f = new OfficeFixture();
        ops = JSON.parseArray("[{op:'set_text_format',shapeId:'shape0',size:20}]");
        f.edit(ops, "f", null); f.read(ppt(1, 0)); f.finish();
        check("DOCX format operation cannot reconcile as PPT format", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)) && !"completed".equals(f.state().getString("status")));
    }

    private static void testOfficeGeometryAndListRecovery() throws Exception {
        for (String key : new String[]{"x", "y", "width", "height"}) {
            for (double delta : new double[]{0, 0.0009, 0.001, 0.0011}) {
                OfficeFixture f = new OfficeFixture();
                JSONObject op = JSON.parseObject("{op:'set_shape_geometry',shapeId:'shape0',slide:0,expected:'old'}");
                op.put(key, 20); JSONArray ops = new JSONArray(); ops.add(op);
                f.edit(ops, "f", null); f.finish(); f.next();
                JSONObject doc = ppt(1, 0);
                doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).put(key, 20 + delta);
                f.read(doc);
                check("geometry tolerance " + key + " delta=" + delta, AgentRunService.isRecoveredOfficeWrite(
                        f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)) == (delta <= 0.001));
                f.finish();
                check("known failed geometry can finish from exact snapshot", "completed".equals(f.state().getString("status")) == (delta <= 0.001));
            }
        }
        OfficeFixture f = new OfficeFixture();
        JSONArray ops = JSON.parseArray("[{op:'set_shape_geometry',shapeId:'shape0',x:10,y:20}]");
        f.edit(ops, "a", null);
        JSONObject doc = ppt(1, 0), shape = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        shape.put("x", 30); shape.put("y", 19);
        f.edit(JSON.parseArray("[{op:'set_shape_geometry',shapeId:'shape0',x:30}]"), "a", doc);
        check("later geometry revision cannot waive other coordinate", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
        shape.put("y", 20); f.read(doc);
        check("later geometry revision preserves other coordinate", AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
        f = new OfficeFixture();
        ops = JSON.parseArray("[{op:'set_shape_geometry',shapeId:'shape0',x:10},{op:'set_shape_geometry',shapeId:'shape0',x:30}]");
        f.edit(ops, "aa", doc);
        check("same batch geometry uses latest acknowledged value", AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
        shape.remove("x"); f.read(doc);
        check("missing geometry is not completion evidence", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));

        for (String kind : new String[]{"set_shape_text", "set_shape_text_format"}) {
            f = new OfficeFixture();
            JSONObject op = JSON.parseObject("{shapeId:'shape0',list:'none'}"); op.put("op", kind);
            if ("set_shape_text".equals(kind)) op.put("text", "old0");
            ops = new JSONArray(); ops.add(op); f.edit(ops, "u", null); f.finish(); f.next();
            doc = ppt(1, 0); shape = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
            JSONArray paragraphs = shape.getJSONArray("paragraphs");
            paragraphs.getJSONObject(0).put("list", "none");
            JSONObject second = JSON.parseObject(paragraphs.getJSONObject(0).toJSONString()); second.put("list", "bullet"); paragraphs.add(second);
            f.read(doc);
            check("list requires all target paragraphs " + kind, !AgentRunService.isRecoveredOfficeWrite(
                    f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
            f.edit(JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',paragraph:1,list:'bullet'}]"), "a", doc);
            check("paragraph list revision settles original obligation " + kind, AgentRunService.isRecoveredOfficeWrite(
                    f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
            paragraphs.getJSONObject(0).put("list", "numbered"); f.read(doc);
            check("different paragraph cannot waive list requirement " + kind, !AgentRunService.isRecoveredOfficeWrite(
                    f.state().getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
            check("numbered read remains an honest observation " + kind, "numbered".equals(f.state().getJSONArray("officeDocuments")
                    .getJSONObject(0).getJSONObject("document").getJSONArray("slides").getJSONObject(0).getJSONArray("shapes")
                    .getJSONObject(0).getJSONArray("paragraphs").getJSONObject(0).getString("list")));
            paragraphs.getJSONObject(0).put("list", "none"); f.read(doc); f.finish();
            check("unknown list can complete after readback " + kind, "completed".equals(f.state().getString("status")));
        }
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'set_shape_text_format',shapeId:'shape0',list:'numbered'}]"), "f", null);
        doc = ppt(1, 0);
        doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                .getJSONArray("paragraphs").getJSONObject(0).put("list", "numbered");
        f.read(doc);
        check("unsupported numbered input cannot resolve from observation", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
    }

    private static void testPresentationMutationRecovery() throws Exception {
        java.lang.reflect.Method matches = AgentRunService.class.getDeclaredMethod("presentationMutationMatches", JSONObject.class, JSONObject.class, JSONObject.class);
        matches.setAccessible(true);
        JSONObject created = ppt(1, 0), createdShape = created.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        createdShape.putAll(JSON.parseObject("{type:'shape',shapeType:'ellipse',x:1,y:2,width:30,height:40,style:{fill:'#ff0000',lineWidth:2}}"));
        JSONObject request = JSON.parseObject("{op:'insert_shape',slideId:'slide0',shapeType:'ellipse',x:1,y:2,width:30,height:40,fill:'#ff0000',lineWidth:2,size:20}");
        JSONObject receipt = JSON.parseObject("{status:'applied',shapeId:'shape0'}");
        check("created object matches requested type, style and font size", Boolean.TRUE.equals(matches.invoke(null, created, request, receipt)));
        for (String field : new String[]{"shapeType", "fill", "lineWidth", "size"}) {
            JSONObject wrong = JSON.parseObject(request.toJSONString());
            wrong.put(field, "shapeType".equals(field) ? "rect" : "fill".equals(field) ? "#0000ff" : 99);
            check("created object cannot settle wrong requested " + field, Boolean.FALSE.equals(matches.invoke(null, created, wrong, receipt)));
        }
        JSONObject table = JSON.parseObject("{slides:[{shapes:[{id:'t',table:{expected:'current'}}]}]}");
        JSONObject grid = JSON.parseObject("{op:'insert_slide_table_bands',shapeId:'t',tableRange:'2:2'}");
        JSONObject gridReceipt = JSON.parseObject("{status:'applied',shapeId:'t',tableExpected:'current'}");
        check("native PPT table edit settles with an observed table signature", Boolean.TRUE.equals(matches.invoke(null, table, grid, gridReceipt)));
        gridReceipt.put("tableExpected", "stale");
        check("native PPT table edit does not settle on stale readback", Boolean.FALSE.equals(matches.invoke(null, table, grid, gridReceipt)));
        request.put("op", "insert_slide_image");
        check("ordinary shape cannot settle image insertion", Boolean.FALSE.equals(matches.invoke(null, created, request, receipt)));
        OfficeFixture f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'set_shape_style',slide:0,shapeId:'shape0',expected:'old',fill:'#123456',lineWidth:2}]"), "u", null);
        JSONObject doc = ppt(1, 0), shape = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        shape.put("style", JSON.parseObject("{fill:'#123456',lineWidth:3}")); f.read(doc);
        check("wrong stroke width cannot recover unknown style write", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        shape.getJSONObject("style").put("lineWidth", 2); f.read(doc);
        check("all observed shape style properties settle unknown write", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'set_slide_background',slideId:'slide0',expected:'old',fill:'#F0F4F8'}]"), "u", null);
        doc = ppt(1, 0); doc.getJSONArray("slides").getJSONObject(0).put("background", JSON.parseObject("{fill:'#FFFFFF'}")); f.read(doc);
        check("wrong background cannot settle unknown write", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        doc.getJSONArray("slides").getJSONObject(0).getJSONObject("background").put("fill", "#f0f4f8"); f.read(doc);
        check("observed matching background settles unknown write", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'set_slide_transition',slideId:'slide0',expected:'old',effect:'push',duration:1.2,autoAdvance:false}]"), "u", null);
        doc = ppt(1, 0); doc.getJSONArray("slides").getJSONObject(0).put("transition",
                JSON.parseObject("{effect:'push',variant:'from-left',duration:2,advanceOnClick:true,advanceAfter:null}")); f.read(doc);
        check("wrong transition duration cannot settle unknown write", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        doc.getJSONArray("slides").getJSONObject(0).getJSONObject("transition").put("duration", 1.2); f.read(doc);
        check("observed matching transition settles unknown write", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'set_slide_notes',slideId:'slide0',expected:'old-notes',text:'Booked 15% more.'},"
                + "{op:'set_slide_layout',slideId:'slide0',expected:'old-layout',layoutId:'title-only'},"
                + "{op:'set_slide_size',expected:'old-size',preset:'16:9'},"
                + "{op:'set_theme_colors',expected:'old-theme',scheme:'Apex'}]"), "uuuu", null);
        doc = ppt(1, 0);
        JSONObject slide = doc.getJSONArray("slides").getJSONObject(0);
        slide.put("notes", JSON.parseObject("{text:'Booked 15% more.',supported:true}"));
        slide.put("layout", JSON.parseObject("{id:'title-only'}"));
        doc.put("size", JSON.parseObject("{width:960,height:540}"));
        doc.put("themeColors", JSON.parseObject("{names:['Apex','Office']}"));
        f.read(doc);
        check("one stale slide theme leaves the write unresolved", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        doc.put("themeColors", JSON.parseObject("{names:['Apex']}"));
        f.read(doc);
        check("notes, layout, size and theme readback settle the write", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        JSONObject otherPage = JSON.parseObject("{full:false,structureExpected:'structure-v2',slides:[{id:'slide1',shapes:[]}],"
                + "size:{width:960,height:540},themeColors:{names:['Apex']}}");
        f.read(otherPage);
        check("reading another page retains settled notes and layout", AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        slide.getJSONObject("notes").put("text", "Later change");
        f.read(doc);
        check("a changed note on the target page invalidates prior evidence", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'delete_shape',slide:0,shapeId:'gone',expected:'old'}]"), "u", null); f.read(ppt(1, 0));
        check("absence alone cannot prove unknown object deletion", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
        f = new OfficeFixture();
        f.edit(JSON.parseArray("[{op:'insert_text_box',slideId:'slide0',x:1,y:2,width:30,height:40,text:'old0',expected:'old'}]"), "u", null); f.read(ppt(1, 0));
        check("similar existing text cannot prove unknown object creation", !AgentRunService.isRecoveredOfficeWrite(f.state().getJSONArray("steps").getJSONObject(0)));
        f.finish();
    }

    private static void testWorkflowArrayResult() throws Exception {
        OfficeFixture f = new OfficeFixture();
        com.DocSystem.entity.User user = new com.DocSystem.entity.User(); user.setName("alice");
        com.DocSystem.agent.repository.AgentConfigRepository repository = new com.DocSystem.agent.repository.AgentConfigRepository() {
            @Override public com.DocSystem.agent.config.AgentConfigEntity selectByKey(String scope, String key) { return null; }
            @Override public List<com.DocSystem.agent.config.AgentConfigEntity> selectByScope(String scope) { return Collections.emptyList(); }
            @Override public int insert(com.DocSystem.agent.config.AgentConfigEntity value) { throw new AssertionError("Read-only listing"); }
            @Override public int update(String scope, String key, String value) { throw new AssertionError("Read-only listing"); }
        };
        com.DocSystem.agent.skill.PrivateWorkflowService workflows = new com.DocSystem.agent.skill.PrivateWorkflowService(repository);
        f.registry.registerAll(com.DocSystem.agent.tool.WorkflowToolFactory.create(workflows, user, f.registry, e -> {}));
        com.DocSystem.agent.tool.ToolResult result = f.registry.execute("list_workflows", new JSONObject());
        check("real list_workflows returns an array", result.success && result.data instanceof JSONArray);
        f.service.event(f.run, event("tool_call", "name", "list_workflows", "arguments", new JSONObject()));
        f.service.event(f.run, event("tool_result", "success", true, "data", result.data, "summary", result.summary));
        check("workflow arrays are persisted without Office parsing", f.state().getJSONArray("steps").getJSONObject(0).get("data") instanceof JSONArray);
        f.finish();
        check("array tool result finishes normally", "completed".equals(f.state().getString("status")));
        JSONObject state = JSON.parseObject("{steps:[{name:'list_workflows',status:'not_executed',data:[]}]}");
        check("checkpoint accepts nonexecuted array results", AgentRunService.checkpoint(state).getJSONArray("pending").size() == 1);
        JSONObject source = JSON.parseObject("{name:'office_read',status:'success',data:[]}");
        AgentRunService.reconcileOffice(state, source);
        check("invalid Office array cannot replace document evidence", state.getJSONArray("officeDocuments") == null);
    }

    private static void testDetachedSpecialKeys() throws Exception {
        JSONObject value = JSON.parseObject("{payload:{'$ref':'$.query','@type':'plain-data'}}",
                com.alibaba.fastjson.parser.Feature.DisableSpecialKeyDetect);
        java.lang.reflect.Method detach = AgentRunService.class.getDeclaredMethod("detachedState", JSONObject.class);
        detach.setAccessible(true); JSONObject copy = (JSONObject) detach.invoke(null, value);
        check("state detachment treats special keys as data", "$.query".equals(copy.getJSONObject("payload").getString("$ref"))
                && "plain-data".equals(copy.getJSONObject("payload").getString("@type")));
    }

    private static void testOfficeUnappliedOutcomes() {
        for (String status : new String[]{"rejected", "failed", "skipped", "unknown"}) {
            for (String change : new String[]{"satisfied", "superseded", "deleted", "differentKind", "differentTarget"}) {
                JSONObject first = JSON.parseObject("{id:'first',name:'office_edit',status:'failed',arguments:{vid:1,path:'',name:'contract.docx',"
                        + "ops:[{op:'set_paragraph_text',cellParagraphId:'p1',expectedText:'old',text:'new'}]}}");
                if ("rejected".equals(status)) first.put("rejectedByUser", true);
                else first.put("data", JSON.parseObject("{applied:0,results:[{index:0,op:'set_paragraph_text',status:'" + status + "'}]}"));
                JSONObject later = JSON.parseObject("{id:'later',name:'office_edit',status:'success',arguments:{vid:1,path:'',name:'contract.docx',ops:[]},"
                        + "data:{document:{elements:[{id:'p2',type:'paragraph',text:'new'}]},applied:1,results:[{index:0,status:'applied',paragraphId:'p1'}]}}");
                boolean wrongKind = "differentKind".equals(change);
                boolean deleted = "deleted".equals(change) || wrongKind, different = "differentTarget".equals(change);
                String text = "superseded".equals(change) ? "final" : "new";
                JSONObject op = JSON.parseObject("{op:'set_paragraph_text',expectedText:'fresh'}");
                if (deleted) {
                    op.put("op", "delete_paragraph");
                    JSONObject receipt = later.getJSONObject("data").getJSONArray("results").getJSONObject(0);
                    receipt.remove("paragraphId");
                    receipt.put("deleted", JSON.parseObject("{kind:'" + (wrongKind ? "elements" : "elements.cells.elements") + "',id:'p1'}"));
                }
                else op.put("text", text);
                op.put("cellParagraphId", different ? "p2" : "p1");
                later.getJSONObject("arguments").getJSONArray("ops").add(op);
                later.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("op", op.getString("op"));
                if (different) later.getJSONObject("data").getJSONArray("results").getJSONObject(0).put("paragraphId", "p2");
                if (!deleted) {
                    JSONObject table = JSON.parseObject("{id:'table',type:'table',cells:[[{elements:[{id:'p1',type:'paragraph'}]}]]}");
                    table.getJSONArray("cells").getJSONArray(0).getJSONObject(0).getJSONArray("elements").getJSONObject(0)
                            .put("text", different ? "old" : text);
                    later.getJSONObject("data").getJSONObject("document").getJSONArray("elements").add(table);
                }
                JSONObject state = new JSONObject();
                JSONArray steps = new JSONArray(); steps.add(first); steps.add(later); state.put("steps", steps);
                AgentRunService.reconcileOffice(state, later);
                boolean recovered = AgentRunService.isRecoveredOfficeWrite(first);
                boolean expected = !different && !wrongKind && (!deleted || !"unknown".equals(status));
                check("Final Office outcome " + status + "/" + change, recovered == expected);
            }
        }
    }

    private static void testOfficeDeleteRecovery() throws Exception {
        JSONArray ops = JSON.parseArray("[{op:'delete_slide',slideId:'cover',expected:'cover-signature'}]");
        JSONObject before = JSON.parseObject("{full:true,slides:[{id:'cover',expected:'cover-signature',shapes:[]},"
                + "{id:'body',expected:'body-signature',shapes:[]}],capabilities:{delete_slide:true}}");
        JSONObject after = JSON.parseObject("{full:true,slides:[{id:'body',expected:'body-signature',shapes:[]}]}");
        for (String scenario : new String[]{"unknown", "failed", "skipped", "no-before", "wrong-signature",
                "partial-before", "partial-after", "wrong-file", "rebuilt-ids", "still-present", "undone"}) {
            OfficeFixture f = new OfficeFixture();
            JSONObject observed = JSON.parseObject(before.toJSONString());
            if ("wrong-signature".equals(scenario)) observed.getJSONArray("slides").getJSONObject(0).put("expected", "different");
            if ("partial-before".equals(scenario)) observed.put("full", false);
            if (!"no-before".equals(scenario)) f.read(observed);
            f.edit(ops, "failed".equals(scenario) ? "f" : "skipped".equals(scenario) ? "s" : "u", null);
            f.finish(); f.next();
            if ("undone".equals(scenario)) {
                JSONObject state = f.state();
                state.getJSONArray("inheritedWriteReceipts").getJSONObject(0).put("status", "undone");
                JSONObject read = JSON.parseObject("{name:'office_read',status:'success',id:'read-after',arguments:{vid:1,path:'',name:'deck.pptx'}}");
                read.put("data", after); AgentRunService.reconcileOffice(state, read);
                check("undo is not resurrected by deletion readback", !AgentRunService.isRecoveredOfficeWrite(
                        state.getJSONArray("inheritedWriteReceipts").getJSONObject(0)));
                f.finish(); continue;
            }
            JSONObject current = JSON.parseObject(after.toJSONString());
            if ("partial-after".equals(scenario)) current.put("full", false);
            if ("rebuilt-ids".equals(scenario)) current.getJSONArray("slides").getJSONObject(0).put("id", "worker-new-body");
            if ("still-present".equals(scenario)) current = before;
            f.read(current, "wrong-file".equals(scenario) ? "other.pptx" : "deck.pptx");
            JSONObject state = f.state();
            boolean resolved = AgentRunService.isRecoveredOfficeWrite(state.getJSONArray("inheritedWriteReceipts").getJSONObject(0));
            check("deletion evidence requirement: " + scenario, resolved == java.util.Arrays.asList("unknown", "failed", "skipped").contains(scenario));
            f.finish();
        }
        OfficeFixture f = new OfficeFixture(); f.edit(ops, "a", null);
        JSONObject data = f.state().getJSONArray("steps").getJSONObject(0).getJSONObject("data");
        data.getJSONArray("results").getJSONObject(0).put("deleted", JSON.parseObject("{kind:'slides',id:'other-id'}"));
        f.service.event(f.run, event("tool_result", "success", true, "data", data));
        f.read(after);
        check("wrong receipt identity cannot settle absent slide", !AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(0)));
        data.getJSONArray("results").getJSONObject(0).put("deleted", JSON.parseObject("{kind:'slides',id:'cover'}"));
        // Issue the actual receipt on a fresh step; never mutate the service snapshot.
        f.service.event(f.run, event("tool_call", "name", "office_edit", "arguments",
                f.state().getJSONArray("steps").getJSONObject(0).getJSONObject("arguments")));
        data.put("document", after);
        f.service.event(f.run, event("tool_result", "success", true, "data", data));
        check("acknowledged delete verifies its returned full document", AgentRunService.isRecoveredOfficeWrite(
                f.state().getJSONArray("steps").getJSONObject(2)));
        f.finish();
        JSONObject checkpoint = AgentRunService.checkpoint(JSON.parseObject("{officeDocuments:[],steps:[]}"));
        check("empty checkpoint remains valid", checkpoint.getJSONArray("pending").isEmpty());
    }

    private static void await(CountDownLatch latch) {
        try { if (!latch.await(3, TimeUnit.SECONDS)) throw new AssertionError("Latch timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    private static void waitForSessionLock(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (thread.isAlive() && thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.yield();
    }

    private static Map<?, ?> locks(AgentRunService service) throws Exception {
        Field field = AgentRunService.class.getDeclaredField("sessionLocks"); field.setAccessible(true);
        return (Map<?, ?>) field.get(service);
    }

    private static AgentRunService service(SessionService sessions, ContinuationStore continuation) throws Exception {
        AgentRunService service = new AgentRunService();
        for (String name : new String[]{"sessions", "continuations"}) {
            Field field = AgentRunService.class.getDeclaredField(name); field.setAccessible(true);
            field.set(service, "sessions".equals(name) ? sessions : continuation);
        }
        return service;
    }

    private static JSONObject event(String type, Object... pairs) {
        JSONObject event = new JSONObject(); event.put("type", type);
        for (int i = 0; i < pairs.length; i += 2) event.put((String) pairs[i], pairs[i + 1]);
        return event;
    }

    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    private static class Repo implements SessionRepository {
        final Map<String, SessionEntity> sessions = new ConcurrentHashMap<>();
        boolean dropWrites;
        Error failure;
        @Override public SessionEntity selectBySessionId(String id) {
            SessionEntity s = sessions.get(id);
            if (s == null) return null;
            SessionEntity copy = new SessionEntity(id, s.getUsername(), s.getJsessionid());
            copy.setMetadata(s.getMetadata()); return copy;
        }
        @Override public List<SessionEntity> selectByUsername(String username) { return Collections.emptyList(); }
        @Override public int insert(SessionEntity s) { sessions.put(s.getSessionId(), s); return 1; }
        @Override public int updateLastActive(String id, LocalDateTime now) { return 1; }
        @Override public int updateMetadata(String id, String metadata) {
            if (failure != null) throw failure;
            if (!dropWrites) sessions.get(id).setMetadata(metadata);
            return 0; // SQLite driver counts are not the persistence contract.
        }
        @Override public int deleteBySessionId(String id) { sessions.remove(id); return 1; }
        @Override public int deleteInactiveBefore(LocalDateTime cutoff) { return 0; }
        @Override public long count() { return sessions.size(); }
    }
}
