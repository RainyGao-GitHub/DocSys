package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.controller.AuditLogService;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.tool.AuditWriteConfirmGate;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSONObject;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Verifies cancellation cannot become a model retry, another tool, or a rejected-operation summary. */
public class TestRunCancellationLoop {
    private static int passed;

    public static void main(String[] args) throws Exception {
        RunCancellation cancellation = new RunCancellation();
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger modelCalls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("first", "First", a -> {
            writes.incrementAndGet(); cancellation.cancel(); return ToolResult.ok("Applied");
        }).build());
        registry.register(ToolDefinition.builder("second", "Second", a -> {
            writes.incrementAndGet(); return ToolResult.ok("Must not execute");
        }).build());
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            modelCalls.incrementAndGet();
            return "<tool_call>{\"name\":\"first\",\"arguments\":{}}</tool_call>"
                    + "<tool_call>{\"name\":\"second\",\"arguments\":{}}</tool_call>";
        }, registry, false);
        cancellation.bind();
        try { loop.run("Execute two tools"); throw new AssertionError("Cancellation swallowed"); }
        catch (CancellationException expected) { passed++; }
        finally { cancellation.unbind(); }
        check("only first action executed", writes.get() == 1);
        check("no model retry after cancellation", modelCalls.get() == 1);

        RunCancellation waiting = new RunCancellation();
        CountDownLatch pending = new CountDownLatch(1);
        AtomicReference<String> status = new AtomicReference<>("PENDING");
        AuditLogService audit = new AuditLogService() {
            @Override public String createPendingEntry(String user, String session, String operation,
                    Map<String, String> args, String ip, String trace, boolean force) { return "local-token"; }
            @Override public String getStatusByConfirmToken(String token) { pending.countDown(); return status.get(); }
            @Override public boolean reject(String token) {
                check("cancellation cleanup can perform database I/O", !Thread.currentThread().isInterrupted());
                status.set("REJECTED"); return true;
            }
        };
        AuditWriteConfirmGate gate = new AuditWriteConfirmGate(audit, "alice", "chat", "local", "run", 0);
        gate.setConfirmEventSink((tool, token, message) -> {});
        registry = new ToolRegistry();
        registry.setConfirmGate(gate);
        registry.register(ToolDefinition.builder("write_file", "Write", a -> {
            writes.incrementAndGet(); return ToolResult.ok("Must not execute");
        }).isWrite(true).needsConfirm(true).build());
        ToolRegistry confirmedRegistry = registry;
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            waiting.bind();
            try { confirmedRegistry.execute("write_file", new JSONObject()); }
            catch (Throwable error) { failure.set(error); }
            finally { waiting.unbind(); }
        });
        worker.start();
        check("confirmation reached", pending.await(3, TimeUnit.SECONDS));
        waiting.cancel(); worker.interrupt(); worker.join(3000);
        check("confirmation worker stopped", !worker.isAlive());
        check("confirmation cancellation propagates", failure.get() instanceof CancellationException);
        check("pending approval invalidated", "REJECTED".equals(status.get()));
        check("unapproved write did not run", writes.get() == 1);
        check("pending capacity released", AuditWriteConfirmGate.pendingConfirms() == 0);

        RunCancellation preCancelled = new RunCancellation(); preCancelled.cancel(); preCancelled.bind();
        try { confirmedRegistry.execute("write_file", new JSONObject()); throw new AssertionError("Cancelled registry started"); }
        catch (CancellationException expected) { passed++; }
        finally { preCancelled.unbind(); }
        check("worker context removed", RunCancellation.current() == null);
        System.out.println("TestRunCancellationLoop: " + passed + " passed, 0 failed");
    }

    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
}
