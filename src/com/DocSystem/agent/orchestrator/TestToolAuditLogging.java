package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.audit.AuditLogSanitizer;
import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.common.Log;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.WriterAppender;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises actual log generation and both model refeed channels, entirely offline. */
public class TestToolAuditLogging {
    private static int passed;
    private static final String BODY = "AUDIT-PRIVATE-BODY-全文";
    private static final String SECRET = "AUDIT-PRIVATE-KEY";
    private static final String RESULT = "AUDIT-PRIVATE-RESULT";
    private static final String ERROR = "AUDIT-PRIVATE-ERROR";
    private static final String CAUSE = "AUDIT-PRIVATE-CAUSE";

    public static void main(String[] args) throws Exception {
        PrintStream originalOut = System.out;
        String originalLogFile = Log.logFile;
        String originalLogFileConfig = Log.logFileConfig;
        ByteArrayOutputStream commonLogs = new ByteArrayOutputStream();
        StringWriter slfLogs = new StringWriter();
        WriterAppender appender = new WriterAppender(new PatternLayout("%p %c %m%n"), slfLogs);
        Logger[] loggers = {Logger.getLogger(ToolUseLoop.class), Logger.getLogger(ToolRegistry.class),
                Logger.getLogger(MainAgent.class)};
        Level[] levels = new Level[loggers.length];
        try {
            System.setOut(new PrintStream(commonLogs, true, "UTF-8"));
            Log.logFile = null;
            Log.logFileConfig = null;
            for (int i = 0; i < loggers.length; i++) {
                levels[i] = loggers[i].getLevel();
                loggers[i].setLevel(Level.DEBUG);
                loggers[i].addAppender(appender);
            }
            exerciseLoop(false, false);
            exerciseLoop(false, true);
            exerciseLoop(true, false);
            exerciseLoop(true, true);
            exerciseExceptions();
            MainAgent.logLegacyFallback("sse-tool-loop-failed", BODY + SECRET);

            String ordinary = slfLogs.toString();
            String common = commonLogs.toString("UTF-8");
            check("actual argument logger ran", ordinary.contains("ToolUseLoop executing tool"));
            check("actual failure logger ran", ordinary.contains("failed in"));
            check("actual exception logger ran", ordinary.contains("threw exception"));
            check("exception type retained", ordinary.contains("IllegalStateException"));
            check("actual parse diagnostic ran", common.contains("[ToolUseLoop][PARSE]"));
            check("actual STEP logger ran", common.contains("[ToolUseLoop][STEP]"));
            check("legacy fallback marker retained", common.contains("[LEGACY-FALLBACK] sse-tool-loop-failed"));
            check("STEP locator retained", common.contains("report.docx") && common.contains("docs/"));
            check("STEP status retained", common.contains("success=true") && common.contains("success=false"));
            check("STEP metrics retained", common.contains("durationMs=") && common.contains("length=") && common.contains("sha256="));
            for (String secret : Arrays.asList(BODY, SECRET, RESULT, ERROR, CAUSE, "SESSION-SECRET")) {
                check("ordinary logs hide " + secret, !ordinary.contains(secret));
                check("application logs hide " + secret, !common.contains(secret));
            }
        } finally {
            System.setOut(originalOut);
            Log.logFile = originalLogFile;
            Log.logFileConfig = originalLogFileConfig;
            for (int i = 0; i < loggers.length; i++) {
                loggers[i].removeAppender(appender);
                loggers[i].setLevel(levels[i]);
            }
            appender.close();
        }
        System.out.println("TestToolAuditLogging: " + passed + " passed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }

    private static void exerciseLoop(boolean nativeChannel, boolean failure) {
        JSONObject input = new JSONObject(true);
        input.put("vid", 4);
        input.put("path", "docs/");
        input.put("name", "report.docx");
        input.put("content", BODY);
        input.put("params", JSON.parseObject("{\"nested\":[{\"apiKey\":\"" + SECRET + "\"}]}"));
        String before = input.toJSONString();
        ToolResult originalResult = failure ? ToolResult.error(ERROR) : ToolResult.ok(RESULT, input);
        AtomicInteger executed = new AtomicInteger();
        AtomicInteger listened = new AtomicInteger();
        AtomicInteger steps = new AtomicInteger();
        AtomicInteger streamResults = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("audit_probe", "Audit probe", actual -> {
            check("executor receives original values", input.equals(actual));
            check("executor receives original nested secret", SECRET.equals(actual.getJSONObject("params")
                    .getJSONArray("nested").getJSONObject(0).getString("apiKey")));
            if (nativeChannel) check("native executor receives original object", actual == input);
            executed.incrementAndGet();
            return originalResult;
        }).build());
        registry.setExecutionListener((tool, actual, result, duration) -> {
            check("listener receives original values", input.equals(actual));
            check("listener receives original result", result == originalResult);
            listened.incrementAndGet();
        });
        ToolCall call = new ToolCall("call-7", "audit_probe", input, null);
        AtomicInteger turns = new AtomicInteger();
        ToolUseLoop loop;
        if (nativeChannel) {
            loop = new ToolUseLoop(null, null, messages -> {
                if (turns.incrementAndGet() == 1) return LlmTurnResult.toolCalls(BODY, Arrays.asList(call));
                boolean found = false;
                for (Map<String, Object> message : messages) {
                    if ("tool".equals(message.get("role"))) {
                        check("native result is unchanged", originalResult.toString().equals(message.get("content")));
                        check("native correlation id is unchanged", "call-7".equals(message.get("tool_call_id")));
                        found = true;
                    }
                }
                check("native model sees result", found);
                return LlmTurnResult.text(RESULT);
            }, null, registry, false, null);
        } else {
            loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
                if (turns.incrementAndGet() == 1) {
                    return "<tool_call>{\"name\":\"audit_probe\",\"arguments\":" + before + "}</tool_call>";
                }
                String expected = "[TOOL_RESULT tool=audit_probe]\n" + originalResult + "\n[/TOOL_RESULT]";
                boolean found = false;
                for (Map<String, String> message : messages) {
                    if (expected.equals(message.get("content"))) found = true;
                }
                check("text model sees unchanged result", found);
                return RESULT;
            }, registry, false);
        }
        loop.setStepAuditSink((turn, actual, result, duration) -> {
            check("step receives unchanged result", result == originalResult);
            Log.info(AuditLogSanitizer.step("SESSION-SECRET", "request-7", turn, actual, result, duration));
            steps.incrementAndGet();
        });
        ToolUseResult outcome = loop.runStreaming(BODY, null, new ToolUseLoop.StreamSink() {
            @Override
            public void onToolResult(ToolCall actual, ToolResult result) {
                check("stream receives unchanged result", result == originalResult);
                check("stream receives unchanged arguments", input.equals(actual.arguments));
                streamResults.incrementAndGet();
            }
        });
        check("loop finished", outcome.success && RESULT.equals(outcome.message));
        check("one execution and all observers ran", executed.get() == 1 && listened.get() == 1
                && steps.get() == 1 && streamResults.get() == 1 && turns.get() == 2);
        check("original arguments remain intact", before.equals(input.toJSONString()));
    }

    private static void exerciseExceptions() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("throw_probe", "Throw probe", args -> {
            throw new IllegalStateException(ERROR, new IllegalArgumentException(CAUSE));
        }).build());
        registry.setExecutionListener((tool, args, result, duration) -> {
            throw new IllegalStateException(SECRET);
        });
        ToolResult failed = registry.execute("throw_probe", new JSONObject());
        check("exception result still reaches caller", !failed.success && failed.error.contains(ERROR));
        registry.register(ToolDefinition.builder("confirm_probe", "Confirm probe", args -> {
            throw new AssertionError("Confirmation exception must prevent execution");
        }).isWrite(true).needsConfirm(true).confirmDetail(args -> { throw new IllegalStateException(BODY); }).build());
        registry.setConfirmGate((name, args) -> { throw new IllegalStateException(SECRET); });
        ToolResult confirmFailed = registry.execute("confirm_probe", new JSONObject());
        check("confirmation result still reaches caller", !confirmFailed.success && confirmFailed.error.contains(SECRET));
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            throw new IllegalStateException(BODY);
        }, registry, false);
        ToolUseResult interrupted = loop.run("query");
        check("loop interruption is explicit without exposing exception payload", !interrupted.success
                && interrupted.message.contains("任务尚未完成") && !interrupted.message.contains(BODY));
    }
}
