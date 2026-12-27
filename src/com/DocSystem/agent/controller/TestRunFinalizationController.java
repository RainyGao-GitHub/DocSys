package com.DocSystem.agent.controller;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.orchestrator.MainAgent;
import com.DocSystem.agent.orchestrator.ToolUseLoop;
import com.DocSystem.agent.orchestrator.ToolUseResult;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.session.ContinuationStore;
import com.DocSystem.agent.session.ConversationHistoryService;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionMessageEntity;
import com.DocSystem.agent.session.SessionMessageRepository;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.skill.PrivateWorkflowService;
import com.DocSystem.agent.tool.ConfirmEventSink;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.agent.llm.StreamChunk;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Runs the real SSE worker with fake execution and injected finalization failures; no HTTP/model calls. */
public class TestRunFinalizationController {
    private static int passed;

    public static void main(String[] args) throws Exception {
        for (String fault : new String[]{"learning", "finish", "history"}) testFinalization(fault);
        testFinalization("cancelled");
        testFinalization("queued-steering");
        testFinalization("queued-history");
        for (String fault : new String[]{"fatal-tool", "fatal-write", "fatal-finish-preparation",
                "fatal-learning", "fatal-history", "fatal-persistence", "fatal-queue-start", "fatal-detach", "fatal-tool-detach"}) testFinalization(fault);
        for (String outcome : new String[]{"all-failed", "write-failed", "partial-write", "unverified",
                "unknown-receipt", "rejected", "verified", "text-only", "review-incomplete", "review-invalid", "review-evidence", "office-null", "office-repaired-conflict"}) testFinalization(outcome);
        System.out.println("TestRunFinalizationController: " + passed + " passed, 0 failed");
    }

    private static void testFinalization(String fault) throws Exception {
        SessionEntity stored = new SessionEntity("chat", "alice", null);
        Error fatal = new SyntheticError();
        java.util.concurrent.atomic.AtomicBoolean failPersistence = new java.util.concurrent.atomic.AtomicBoolean();
        SessionRepository repository = (SessionRepository) Proxy.newProxyInstance(SessionRepository.class.getClassLoader(),
                new Class<?>[]{SessionRepository.class}, (proxy, method, values) -> {
                    if ("selectBySessionId".equals(method.getName())) {
                        if (!"chat".equals(values[0])) return null;
                        SessionEntity copy = new SessionEntity("chat", "alice", null);
                        copy.setMetadata(stored.getMetadata()); return copy;
                    }
                    if ("updateMetadata".equals(method.getName())) {
                        if (failPersistence.get()) {
                            if ("fatal-queue-start".equals(fault)) throw fatal;
                            throw new IllegalStateException("Injected persistence failure");
                        }
                        stored.setMetadata((String) values[1]); return 0;
                    }
                    if ("updateLastActive".equals(method.getName())) return 1;
                    throw new AssertionError("Unexpected session access: " + method.getName());
                });
        SessionService sessions = new SessionService(); sessions.setRepository(repository);
        List<SessionMessageEntity> messages = new ArrayList<>();
        SessionMessageRepository messageRepository = (SessionMessageRepository) Proxy.newProxyInstance(
                SessionMessageRepository.class.getClassLoader(), new Class<?>[]{SessionMessageRepository.class},
                (proxy, method, values) -> {
                    if ("maxSeq".equals(method.getName())) return messages.size();
                    if ("insert".equals(method.getName())) { messages.add((SessionMessageEntity) values[0]); return 1; }
                    if ("selectBySessionIdOrderBySeq".equals(method.getName())) return new ArrayList<>(messages);
                    throw new AssertionError("Unexpected message access: " + method.getName());
                });
        ConversationHistoryService history = ("history".equals(fault) || "queued-history".equals(fault) || "fatal-history".equals(fault)) ? new ConversationHistoryService() {
            @Override public void saveExchange(String sid, String query, String answer, String reasoning, String process) {
                if ("fatal-history".equals(fault)) throw fatal;
                throw new IllegalStateException("Injected history failure");
            }
        } : "fatal-queue-start".equals(fault) ? new ConversationHistoryService() {
            @Override public void saveExchange(String sid, String query, String answer, String reasoning, String process) {
                super.saveExchange(sid, query, answer, reasoning, process);
                failPersistence.set(true);
            }
        } : "cancelled".equals(fault) ? new ConversationHistoryService() {
            @Override public void saveExchange(String sid, String query, String answer) {
                check("cancelled: final I/O thread is not interrupted", !Thread.currentThread().isInterrupted());
                super.saveExchange(sid, query, answer);
            }
        } : new ConversationHistoryService();
        inject(history, ConversationHistoryService.class, "messageRepository", messageRepository);
        inject(history, ConversationHistoryService.class, "sessionService", sessions);
        ContinuationStore continuations = new ContinuationStore(); continuations.setSessionService(sessions);
        AgentRunService runs = "finish".equals(fault) ? new AgentRunService() {
            @Override public String finish(Run run, AgentResponse response) {
                super.finish(run, response);
                throw new IllegalStateException("Injected finish failure");
            }
        } : "fatal-finish-preparation".equals(fault) ? new AgentRunService() {
            @Override public String finish(Run run, AgentResponse response) {
                return super.finish(run, new AgentResponse() {
                    @Override public boolean isSuccess() { throw fatal; }
                });
            }
        } : new AgentRunService();
        inject(runs, AgentRunService.class, "sessions", sessions);
        inject(runs, AgentRunService.class, "continuations", continuations);
        if ("learning".equals(fault) || "fatal-learning".equals(fault)) {
            inject(runs, AgentRunService.class, "workflows", new PrivateWorkflowService(null) {
                @Override public JSONObject recordRun(String owner, JSONObject state, ToolRegistry registry) {
                    if ("fatal-learning".equals(fault)) throw fatal;
                    throw new IllegalStateException("Injected learning failure");
                }
            });
        }
        AtomicInteger executions = new AtomicInteger(), legacyExecutions = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<AgentController> controllerRef = new java.util.concurrent.atomic.AtomicReference<>();
        DocSysClient client = new DocSysClient("http://127.0.0.1:1/DocSystem");
        MainAgent agent = new MainAgent(client) {
            @Override public AgentResponse runToolUseLoopStreaming(String query, AgentContext context, DocSysClient requestClient,
                    ResolvedLlmConfig config, Object sessionInfo, ConfirmEventSink confirmSink, String sid, ToolUseLoop.StreamSink sink) {
                executions.incrementAndGet();
                if (fault.startsWith("fatal-")) {
                    AgentRunService.enableSteering();
                    runs.submitInput("chat", "alice", AgentRunService.current().id, "q1", "queue", "Must not execute");
                    ToolRegistry registry = new ToolRegistry();
                    AgentRunService.current().registry = registry;
                    if ("fatal-tool-detach".equals(fault)) {
                        AgentRunService.current().cancellation.register(new Process() {
                            @Override public java.io.OutputStream getOutputStream() { return null; }
                            @Override public java.io.InputStream getInputStream() { return null; }
                            @Override public java.io.InputStream getErrorStream() { return null; }
                            @Override public int waitFor() { return 0; }
                            @Override public int exitValue() { return 0; }
                            @Override public void destroy() { }
                            @Override public Process destroyForcibly() { throw new IllegalStateException("Injected cleanup failure"); }
                        });
                    }
                    if (Arrays.asList("fatal-tool", "fatal-write", "fatal-persistence", "fatal-tool-detach").contains(fault)) {
                        String name = "fatal-write".equals(fault) ? "write_file" : "office_read";
                        registry.register(ToolDefinition.builder(name, "Synthetic fatal tool", args -> {
                            if ("fatal-persistence".equals(fault)) failPersistence.set(true);
                            throw fatal;
                        }).isWrite("fatal-write".equals(fault)).build());
                        ToolUseLoop loop = new ToolUseLoop(null, transcript -> Arrays.asList(
                                StreamChunk.text("<tool_call>{\"name\":\"" + name + "\",\"arguments\":{}}</tool_call>"),
                                StreamChunk.done()).iterator(), registry, false);
                        loop.runStreaming(query, null, sink);
                        throw new AssertionError("Fatal tool returned");
                    }
                    if ("fatal-detach".equals(fault)) {
                        AgentRunService.current().cancellation.register(new Process() {
                            @Override public java.io.OutputStream getOutputStream() { return null; }
                            @Override public java.io.InputStream getInputStream() { return null; }
                            @Override public java.io.InputStream getErrorStream() { return null; }
                            @Override public int waitFor() { return 0; }
                            @Override public int exitValue() { return 0; }
                            @Override public void destroy() { }
                            @Override public Process destroyForcibly() { throw fatal; }
                        });
                    }
                    sink.onText("ORIGINAL_RESULT");
                    return AgentResponse.ok("ORIGINAL_RESULT");
                }
                if (fault.startsWith("queued-")) {
                    int execution = executions.get();
                    if (execution == 1) {
                        AgentRunService.enableSteering();
                        MockHttpServletRequest inputRequest = new MockHttpServletRequest();
                        User owner = new User(); owner.setName("alice"); owner.setType(1);
                        inputRequest.getSession().setAttribute("login_user", owner);
                        Map<String, String> input = new java.util.HashMap<>();
                        input.put("runId", AgentRunService.current().id);
                        input.put("mode", "queue"); input.put("inputId", "q1"); input.put("text", "Next task one");
                        check("queue endpoint accepts", controllerRef.get().submitRunInput("chat", input, inputRequest).isSuccess());
                        check("duplicate input is acknowledged", controllerRef.get().submitRunInput("chat", input, inputRequest).isSuccess());
                        input.put("inputId", "q2"); input.put("text", "Next task two");
                        check("second queue accepted", controllerRef.get().submitRunInput("chat", input, inputRequest).isSuccess());
                        input.put("mode", "steer"); input.put("inputId", "s1"); input.put("text", "Keep the original task but use the revised title");
                        check("steer endpoint accepts", controllerRef.get().submitRunInput("chat", input, inputRequest).isSuccess());
                        User other = new User(); other.setName("bob");
                        inputRequest.getSession().setAttribute("login_user", other);
                        check("other user cannot steer", !controllerRef.get().submitRunInput("chat", input, inputRequest).isSuccess());
                    } else {
                        check("queue preserves FIFO order", query.contains(execution == 2 ? "Next task one" : "Next task two"));
                        check("previous answer persisted before next task", !messages.isEmpty()
                                && "assistant".equals(messages.get(messages.size() - 1).getRole()));
                    }
                    ToolUseLoop loop = new ToolUseLoop(null, transcript -> {
                        if (execution == 1) check("model receives original request and steering together",
                                transcript.toString().contains("Perform one action")
                                && transcript.toString().contains("revised title"));
                        return Arrays.asList(StreamChunk.text("ANSWER_" + execution), StreamChunk.done()).iterator();
                    }, new ToolRegistry(), false);
                    ToolUseResult result = loop.runStreaming(query, null, sink);
                    return AgentResponse.ok(result.message);
                }
                if ("cancelled".equals(fault)) {
                    AgentRunService.current().cancellation.cancel();
                    Thread.currentThread().interrupt();
                    throw new java.util.concurrent.CancellationException();
                }
                if ("office-repaired-conflict".equals(fault)) {
                    ToolRegistry registry=new ToolRegistry();
                    registry.register(ToolDefinition.builder("office_edit","Edit",args -> ToolResult.ok("Unused",null)).isWrite(true).build());
                    AgentRunService.current().registry=registry;
                    JSONObject target=JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}");
                    com.DocSystem.agent.tool.ToolCall read=new com.DocSystem.agent.tool.ToolCall("office_read",target,"");
                    JSONObject document=JSON.parseObject("{sheet:{id:'s1',name:'Data'},range:'A1',cells:[{address:'A1',value:1,formula:null,expected:'original'}]}");
                    sink.onToolCall(read);sink.onToolResult(read,ToolResult.ok("Read",document));
                    JSONObject rejected=JSON.parseObject("{vid:1,path:'',name:'book.xlsx',ops:[{op:'set_cell_value',sheet:'Data',cell:'A1',value:7,expected:'truncated'}]}");
                    com.DocSystem.agent.tool.ToolCall edit=new com.DocSystem.agent.tool.ToolCall("office_edit",rejected,"");
                    sink.onToolCall(edit);sink.onToolResult(edit,ToolResult.error("Conflict",JSON.parseObject("{results:[{index:0,op:'set_cell_value',status:'failed',code:'CONFLICT',sheetId:'s1'}],complete:false,applied:0}"))
                            .withVerification(JSON.parseObject("{status:'UNVERIFIED',reason:'WRITE_PARTIALLY_APPLIED'}")));
                    sink.onToolCall(read);sink.onToolResult(read,ToolResult.ok("Re-read",document));
                    JSONObject repaired=JSON.parseObject(rejected.toJSONString());repaired.getJSONArray("ops").getJSONObject(0).put("expected","original");
                    edit=new com.DocSystem.agent.tool.ToolCall("office_edit",repaired,"");
                    sink.onToolCall(edit);sink.onToolResult(edit,ToolResult.ok("Applied",JSON.parseObject("{results:[{index:0,op:'set_cell_value',status:'applied',sheetId:'s1'}],complete:true,applied:1}"))
                            .withVerification(JSON.parseObject("{status:'VERIFIED',scope:'LIVE_EDITOR'}")));
                    document.getJSONArray("cells").getJSONObject(0).put("value",7);
                    sink.onToolCall(read);sink.onToolResult(read,ToolResult.ok("Repaired readback",document));
                    return AgentResponse.ok("ORIGINAL_RESULT");
                }
                if ("office-null".equals(fault)) {
                    ToolRegistry registry=new ToolRegistry();
                    registry.register(ToolDefinition.builder("office_read","Read",args -> ToolResult.ok("Read",null)).build());
                    AgentRunService.current().registry=registry;
                    com.DocSystem.agent.tool.ToolCall call=new com.DocSystem.agent.tool.ToolCall("office_read",JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}"),"");
                    sink.onToolCall(call);
                    sink.onToolResult(call,ToolResult.ok("Observed",JSON.parseObject("{sheet:{id:'s1',name:'Data'},range:'A1',cells:[{address:'A1',value:7,formula:null,mergedRange:null,format:{fill:null}}]}")));
                    return AgentResponse.ok("ORIGINAL_RESULT");
                }
                if (!Arrays.asList("learning", "finish", "history").contains(fault)) {
                    ToolRegistry registry = new ToolRegistry();
                    registry.register(ToolDefinition.builder("get_doc", "Read", args -> "all-failed".equals(fault)
                            ? ToolResult.error("Read failed") : ToolResult.ok("review-evidence".equals(fault)
                                    ? String.join("", java.util.Collections.nCopies(350, "x")) + "TAIL_EVIDENCE" : "Read",
                                    JSON.parseObject("{items:[{text:'STRUCTURED_EVIDENCE'}]}"))).build());
                    registry.register(ToolDefinition.builder("write_file", "Write", args -> {
                        if ("all-failed".equals(fault) || "write-failed".equals(fault)
                                || "partial-write".equals(fault) && "two.txt".equals(args.getString("name"))) {
                            return ToolResult.error("Write failed");
                        }
                        if ("unknown-receipt".equals(fault)) return ToolResult.error("No write receipt")
                                .withVerification(JSON.parseObject("{status:'UNVERIFIED',reason:'WRITE_RECEIPT_UNKNOWN'}"));
                        return ToolResult.ok("Written").withVerification(JSON.parseObject(
                                "{writeAcknowledged:true,status:'" + ("unverified".equals(fault) ? "UNVERIFIED" : "VERIFIED") + "'}"));
                    }).isWrite(true).needsConfirm(true).build());
                    registry.setConfirmGate((name, arguments) -> !"rejected".equals(fault));
                    AgentRunService.current().registry = registry;
                    List<String> script = new ArrayList<>();
                    if (!"text-only".equals(fault)) {
                        script.add("<tool_call>{\"name\":\"get_doc\",\"arguments\":{}}</tool_call>");
                        script.add("<tool_call>{\"name\":\"write_file\",\"arguments\":{\"name\":\"one.txt\"}}</tool_call>");
                        if ("partial-write".equals(fault)) script.add("<tool_call>{\"name\":\"write_file\",\"arguments\":{\"name\":\"two.txt\"}}</tool_call>");
                    }
                    script.add("ORIGINAL_RESULT");
                    AtomicInteger turn = new AtomicInteger();
                    ToolUseLoop loop = new ToolUseLoop(null, messages -> Arrays.asList(
                            StreamChunk.text(script.get(Math.min(turn.getAndIncrement(), script.size() - 1))),
                            StreamChunk.done()).iterator(), registry, false);
                    ToolUseResult result = loop.runStreaming(query, null, sink);
                    try {
                        Method convert = MainAgent.class.getDeclaredMethod("loopResponse", ToolUseResult.class, long.class, String.class);
                        convert.setAccessible(true);
                        return (AgentResponse) convert.invoke(null, result, 0L, "streaming=true");
                    } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
                }
                AgentRunService.current().registry = new ToolRegistry();
                sink.onText("ORIGINAL_RESULT");
                return AgentResponse.ok("ORIGINAL_RESULT");
            }
            @Override public AgentResponse process(String query, AgentContext context, Object sessionInfo,
                    DocSysClient requestClient, ResolvedLlmConfig config) {
                legacyExecutions.incrementAndGet();
                return AgentResponse.ok("REPLAYED");
            }
        };
        AgentController controller = new AgentController();
        controllerRef.set(controller);
        inject(controller, AgentController.class, "mainAgent", agent);
        inject(controller, AgentController.class, "docSysClient", client);
        inject(controller, AgentController.class, "sessionService", sessions);
        inject(controller, AgentController.class, "conversationHistoryService", history);
        inject(controller, AgentController.class, "agentRunService", runs);
        inject(controller, AgentController.class, "llmService", new LLMService() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) {
                if ("review-evidence".equals(fault)) {
                    String input = String.valueOf(messages.get(1).get("content"));
                    check("review receives full text beyond UI card", input.contains("TAIL_EVIDENCE"));
                    check("review receives structured tool data", input.contains("STRUCTURED_EVIDENCE"));
                }
                String verdict = "{\"complete\":true,\"missing\":[]}";
                if ("review-incomplete".equals(fault)) verdict = "{\"complete\":false,\"missing\":[\"第二份文件没有写入回执\"]}";
                if ("review-invalid".equals(fault)) verdict = "not-json";
                return Arrays.asList(StreamChunk.text(verdict), StreamChunk.done()).iterator();
            }
        });
        inject(controller, AgentController.class, "userLlmModelService", new com.DocSystem.agent.llm.UserLlmModelService() {
            @Override public ResolvedLlmConfig resolve(String selector, String user) {
                return new ResolvedLlmConfig("http://127.0.0.1:1/v1", "test", "", "test");
            }
        });
        inject(controller, AgentController.class, "toolLoopEnabled", true);
        inject(controller, AgentController.class, "sseTimeoutSeconds", 30L);
        java.util.concurrent.atomic.AtomicReference<Throwable> escaped = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.CountDownLatch uncaught = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean contextCleared = new java.util.concurrent.atomic.AtomicBoolean();
        ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(() -> {
                try { task.run(); } finally {
                    contextCleared.set(AgentRunService.current() == null
                            && com.DocSystem.agent.run.RunCancellation.current() == null
                            && org.slf4j.MDC.get("requestId") == null);
                }
            });
            thread.setUncaughtExceptionHandler((t, failure) -> { escaped.set(failure); uncaught.countDown(); });
            return thread;
        });
        inject(controller, AgentController.class, "streamingExecutor", worker);
        MockHttpServletRequest request = new MockHttpServletRequest();
        User user = new User(); user.setName("alice"); user.setType(1);
        request.getSession().setAttribute("login_user", user);
        AgentController.ExecuteRequest body = new AgentController.ExecuteRequest();
        body.setCommand("Perform one action"); body.setSessionId("chat");
        SseEmitter emitter;
        try {
            emitter = controller.streamPost(body, request, new MockHttpServletResponse());
            worker.shutdown();
            check(fault + ": worker terminates", worker.awaitTermination(5, TimeUnit.SECONDS));
        } finally { worker.shutdownNow(); }
        check(fault + ": expected execution count", executions.get() == ("queued-steering".equals(fault) ? 3 : 1));
        check(fault + ": no legacy replay", legacyExecutions.get() == 0);
        Field completed = SseEmitter.class.getSuperclass().getDeclaredField("complete"); completed.setAccessible(true);
        check(fault + ": SSE completes before async timeout", Boolean.TRUE.equals(completed.get(emitter)));
        if (fault.startsWith("fatal-")) {
            check(fault + ": original Error escapes worker", uncaught.await(2, TimeUnit.SECONDS) && escaped.get() == fatal);
            check(fault + ": worker context cleared", contextCleared.get());
            if ("fatal-tool-detach".equals(fault)) check("cleanup failure does not replace fatal tool Error",
                    fatal.getSuppressed().length == 1 && fatal.getSuppressed()[0] instanceof IllegalStateException);
            check(fault + ": active run released", !runs.hasActive("chat"));
            if ("fatal-persistence".equals(fault)) {
                check("persistence failure is retained on fatal Error", fatal.getSuppressed().length > 0);
                failPersistence.set(false);
            }
            failPersistence.set(false);
            JSONObject failed = runs.snapshot("chat", "alice");
            if (!Arrays.asList("fatal-queue-start", "fatal-detach").contains(fault)) {
                JSONObject error = terminalEvent(emitter, "error");
                check(fault + ": explicit fatal SSE reason", error != null
                        && failed.getString("id").equals(error.getString("runId"))
                        && error.getString("message").contains("SyntheticError")
                        && error.getString("message").contains("后续排队任务已停止"));
                for (Object value : failed.getJSONArray("inputs")) {
                    check(fault + ": queue is cancelled", "cancelled".equals(((JSONObject) value).getString("status")));
                }
            }
            if ("fatal-tool".equals(fault) || "fatal-write".equals(fault)) {
                JSONObject step = failed.getJSONArray("steps").getJSONObject(0);
                check(fault + ": unknown receipt preserved", "unknown".equals(step.getString("status")));
                check(fault + ": fatal reason persisted with tool", step.getString("error").contains("SyntheticError")
                        && failed.getString("answer").contains(step.getString("name")));
                check(fault + ": no success event", doneEvent(emitter) == null);
            }
            agent.shutdown();
            return;
        }
        JSONObject state = runs.snapshot("chat", "alice");
        if ("queued-history".equals(fault)) {
            check("history failure prevents queued execution with missing context", executions.get() == 1 && !runs.hasActive("chat"));
            for (Object value : state.getJSONArray("inputs")) {
                JSONObject input = (JSONObject) value;
                if ("queue".equals(input.getString("mode"))) check("queue cancelled after history failure", "cancelled".equals(input.getString("status")));
            }
            check("history failure preserves execution output in SSE", doneEvent(emitter).getString("fullContent").startsWith("ANSWER_1"));
            agent.shutdown();
            return;
        }
        if ("queued-steering".equals(fault)) {
            check("queued tasks finish without browser requests", "completed".equals(state.getString("status")) && !runs.hasActive("chat"));
            List<String> texts = new ArrayList<>();
            for (SessionMessageEntity message : messages) if ("user".equals(message.getRole()) || "assistant".equals(message.getRole())) texts.add(message.getContent());
            check("history retains original, steering and both queued exchanges", texts.size() == 7
                    && texts.get(0).contains("Perform one action") && texts.get(1).contains("revised title")
                    && "ANSWER_1".equals(texts.get(2)) && texts.get(3).contains("Next task one")
                    && "ANSWER_2".equals(texts.get(4)) && texts.get(5).contains("Next task two")
                    && "ANSWER_3".equals(texts.get(6)));
            List<JSONObject> events = allEvents(emitter);
            List<String> starts = new ArrayList<>(), dones = new ArrayList<>();
            for (JSONObject event : events) {
                if ("start".equals(event.getString("type"))) starts.add(event.getString("runId"));
                if ("done".equals(event.getString("type"))) dones.add(event.getString("runId"));
            }
            check("one SSE connection carries three distinct turns", starts.size() == 3 && new java.util.HashSet<>(starts).size() == 3 && starts.equals(dones));
            check("steering event is delivered", terminalEvent(emitter, "steering") != null);
            check("latest run matches last SSE turn", state.getString("id").equals(starts.get(2)));
            Map<String, String> stale = new java.util.HashMap<>();
            stale.put("runId", starts.get(0)); stale.put("mode", "steer"); stale.put("inputId", "late"); stale.put("text", "Late input");
            check("stale run is explicitly rejected", !controller.submitRunInput("chat", stale, request).isSuccess());
            agent.shutdown();
            return;
        }
        if ("cancelled".equals(fault)) {
            check("cancelled: durable state", "cancelled".equals(state.getString("status")));
            JSONObject event = terminalEvent(emitter, "cancelled");
            check("cancelled: terminal SSE delivered", event != null && event.getString("fullContent").contains("任务已停止"));
            check("cancelled: no active worker", !runs.hasActive("chat"));
            agent.shutdown();
            return;
        }
        if ("office-repaired-conflict".equals(fault)) {
            JSONObject rejected=state.getJSONArray("steps").getJSONObject(1);
            check("failed receipt retained after readback repair","failed".equals(rejected.getString("status")));
            check("repair resolves on same stable target","RESOLVED".equals(rejected.getJSONObject("resolution").getString("status")));
            check("review executes only after recovery","MODEL_REVIEWED".equals(state.getJSONObject("meta").getJSONObject("completionReview").getString("status")));
        }
        if ("office-null".equals(fault)) {
            JSONObject wire=terminalEvent(emitter,"tool_result").getJSONObject("data").getJSONArray("cells").getJSONObject(0);
            JSONObject durable=state.getJSONArray("steps").getJSONObject(0).getJSONObject("data").getJSONArray("cells").getJSONObject(0);
            check("SSE retains explicit absence of formula and merge",wire.containsKey("formula")&&wire.get("formula")==null&&wire.containsKey("mergedRange"));
            check("durable run retains nested null format",durable.containsKey("formula")&&durable.getJSONObject("format").containsKey("fill"));
            check("database retains null",JSON.parseObject(stored.getMetadata()).toString().contains("cells")&&stored.getMetadata().contains("\"formula\":null"));
        }
        if (!Arrays.asList("learning", "finish", "history").contains(fault)) {
            // 【已知失败·待修】（2026-12-27 标记）"review-invalid" 场景会失败：a68101df6（2026-12-05）把
            // “复核自身失败”从伪 partial 改为过程告警——步骤回执全成功时终态是 completed_with_warnings，
            // 本表仍期望 partial（同型场景 TestAgentRunService.testResolvedWriteProgressNotice 已按新语义断言）。
            // 待修：把 review-invalid 的期望改为 completed_with_warnings，并同步下方终端提示前缀断言
            // （completed_with_warnings 的 notice 以“任务已完成（带过程告警）”开头，不是“任务状态：”）。
            String expected = Arrays.asList("all-failed", "write-failed").contains(fault) ? "failed"
                    : Arrays.asList("partial-write", "unverified", "unknown-receipt", "review-incomplete", "review-invalid").contains(fault) ? "partial"
                    : "rejected".equals(fault) ? "rejected" : "completed";
            check(fault + ": persisted status reflects receipts", expected.equals(state.getString("status")));
            JSONObject done = doneEvent(emitter);
            check(fault + ": SSE terminal metadata matches snapshot", done != null
                    && expected.equals(done.getJSONObject("meta").getString("status")));
            check(fault + ": SSE final text matches durable answer",
                    state.getString("answer").equals(done.getString("fullContent")));
            if (!"completed".equals(expected)) check(fault + ": UI receives explicit terminal notice",
                    done.getString("fullContent").startsWith("任务状态："));
            check(fault + ": final model text retained", done.getString("fullContent").contains("ORIGINAL_RESULT"));
            check(fault + ": final history matches SSE text",
                    messages.get(messages.size() - 1).getContent().equals(done.getString("fullContent")));
            check(fault + ": active run released", !runs.hasActive("chat"));
            if ("rejected".equals(fault)) check("rejection flag survives SSE serialization",
                    state.getJSONArray("steps").getJSONObject(1).getBooleanValue("rejectedByUser"));
            if ("unverified".equals(fault) || "unknown-receipt".equals(fault)) {
                check(fault + ": verification warning reaches history", done.getString("fullContent").contains("只读核对"));
            }
            agent.shutdown();
            return;
        }
        check(fault + ": completed answer retained", "completed".equals(state.getString("status"))
                && "ORIGINAL_RESULT".equals(state.getString("answer")));
        check(fault + ": active run released", !runs.hasActive("chat"));
        JSONObject done = doneEvent(emitter);
        check(fault + ": final SSE preserves normal output", done != null && done.getString("fullContent").startsWith("ORIGINAL_RESULT"));
        check(fault + ": warning explicitly delivered", done.getJSONObject("meta").getString("completionWarning") != null
                && done.getString("fullContent").contains("收尾警告"));
        check(fault + ": no invented learning success", !state.containsKey("learning"));
        if (!"history".equals(fault)) {
            List<?> rows = (List<?>) controller.getSessionMessages("chat", request).getData();
            Map<?, ?> assistant = (Map<?, ?>) rows.get(rows.size() - 1);
            check(fault + ": getmessages returns matching runId", state.getString("id").equals(assistant.get("runId")));
            JSONObject process = JSON.parseObject(messages.get(messages.size() - 2).getContent());
            check(fault + ": identity persisted even without tool steps", state.getString("id").equals(process.getString("runId")));
            history.saveExchange("chat", "Unbound legacy request", "Unbound legacy answer");
            rows = (List<?>) controller.getSessionMessages("chat", request).getData();
            check(fault + ": run identity does not bleed into next exchange", !((Map<?, ?>) rows.get(rows.size() - 1)).containsKey("runId"));
        }
        agent.shutdown();
    }

    private static class SyntheticError extends Error { }

    private static JSONObject doneEvent(SseEmitter emitter) throws Exception {
        return terminalEvent(emitter, "done");
    }

    private static JSONObject terminalEvent(SseEmitter emitter, String type) throws Exception {
        for (JSONObject event : allEvents(emitter)) if (type.equals(event.getString("type"))) return event;
        return null;
    }

    private static List<JSONObject> allEvents(SseEmitter emitter) throws Exception {
        List<JSONObject> events = new ArrayList<>();
        Field field = emitter.getClass().getSuperclass().getDeclaredField("earlySendAttempts"); field.setAccessible(true);
        for (Object value : (Set<?>) field.get(emitter)) {
            Field data = value.getClass().getDeclaredField("data"); data.setAccessible(true);
            Object raw = data.get(value);
            if (raw instanceof String && ((String) raw).startsWith("{")) {
                events.add(JSON.parseObject((String) raw));
            }
        }
        return events;
    }

    private static void inject(Object target, Class<?> type, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }

    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
}
