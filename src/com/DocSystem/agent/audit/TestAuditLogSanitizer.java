package com.DocSystem.agent.audit;

import com.DocSystem.agent.controller.AuditLogService;
import com.DocSystem.agent.entity.AuditLogEntity;
import com.DocSystem.agent.repository.AuditLogRepository;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolCallParser;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.common.Log;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.WriterAppender;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Offline audit contract tests; no Spring context or database is started. */
public class TestAuditLogSanitizer {
    private static int passed;

    public static void main(String[] args) throws Exception {
        testSensitiveFields();
        testNestedValues();
        testStepLine();
        testRepositoryWrites();
        testParserLogging();
        System.out.println("TestAuditLogSanitizer: " + passed + " passed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }

    private static void testSensitiveFields() {
        String[] keys = {"password", "token", "apiKey", "api_key", "secret", "authorization",
                "cookie", "jsessionid", "sessionCookie", "content", "fileContent", "fileData",
                "file_data", "body", "credential", "privateKey", "accessToken", "refreshToken",
                "spec", "ops", "value", "memoryValue"};
        Locale originalLocale = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            for (String key : keys) {
                for (String spelling : Arrays.asList(key, key.toUpperCase(Locale.ROOT))) {
                    Map<String, String> input = new LinkedHashMap<>();
                    input.put(spelling, "SENSITIVE-" + key);
                    String output = new AuditLogService().sanitizeParams(input);
                    check("redacts " + spelling, !output.contains("SENSITIVE-"));
                    check("keeps fingerprint " + spelling,
                            JSON.parseObject(output).getString(spelling).contains("sha256="));
                    check("does not mutate " + spelling, input.get(spelling).equals("SENSITIVE-" + key));
                }
            }
        } finally {
            Locale.setDefault(originalLocale);
        }
        check("known SHA-256", AuditLogSanitizer.summary("abc").equals(
                "[REDACTED length=3 sha256=ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad]"));
        check("distinct values remain distinguishable",
                !AuditLogSanitizer.summary("a").equals(AuditLogSanitizer.summary("b")));
    }

    private static void testNestedValues() {
        JSONObject nested = new JSONObject(true);
        nested.put("docId", 72);
        nested.put("fileContent", "NESTED-BODY");
        JSONArray list = new JSONArray();
        list.add(nested);
        list.add(Arrays.asList("ARRAY-TEXT", JSON.toJSONString(nested)));
        JSONObject skill = new JSONObject(true);
        skill.put("name", "SKILL-NAME-VALUE");
        skill.put("path", "SKILL-PATH-VALUE");
        skill.put("docId", 998877);
        skill.put("custom", list);
        JSONObject input = new JSONObject(true);
        input.put("vid", 4);
        input.put("path", "docs/");
        input.put("name", "report.docx");
        input.put("skillId", "demo_skill");
        input.put("params", skill.toJSONString());
        input.put("items", list);
        input.put("encoded", JSON.toJSONString(nested.toJSONString()));
        input.put("query", "PRIVATE-SEARCH");
        input.put("value", Arrays.asList("MEMORY-VALUE", false, 12345));
        input.put("spec", nested);
        input.put("ops", list);
        String before = JSON.toJSONString(input, SerializerFeature.DisableCircularReferenceDetect);
        String output = AuditLogSanitizer.params(input);
        JSONObject safe = JSON.parseObject(output);
        for (String secret : Arrays.asList("NESTED-BODY", "ARRAY-TEXT", "SKILL-NAME-VALUE",
                "SKILL-PATH-VALUE", "998877", "PRIVATE-SEARCH", "MEMORY-VALUE", "12345")) {
            check("nested value is absent: " + secret, !output.contains(secret));
        }
        check("repository locator retained", safe.getInteger("vid") == 4);
        check("document locator retained", "docs/".equals(safe.getString("path"))
                && "report.docx".equals(safe.getString("name")));
        check("skill id retained", "demo_skill".equals(safe.getString("skillId")));
        check("array shape retained", safe.getJSONArray("items").size() == 2);
        check("nested locator retained", safe.getJSONArray("items").getJSONObject(0).getInteger("docId") == 72);
        check("skill shape retained", safe.getJSONObject("params").getJSONArray("custom").size() == 2);
        check("double encoded JSON sanitized", safe.getJSONObject("encoded").getString("fileContent").contains("sha256="));
        check("input tree unchanged", before.equals(JSON.toJSONString(input, SerializerFeature.DisableCircularReferenceDetect)));
        check("DB and log share policy", JSON.parse(output).equals(JSON.parse(new AuditLogService().sanitizeJson(before))));

        Map<String, String> dbInput = new LinkedHashMap<>();
        dbInput.put("params", skill.toJSONString());
        dbInput.put("items", list.toJSONString());
        dbInput.put("path", "docs/");
        JSONObject dbSafe = JSON.parseObject(new AuditLogService().sanitizeParams(dbInput));
        check("map JSON strings recurse", dbSafe.getJSONObject("params").equals(safe.getJSONObject("params")));
        check("map array strings recurse", dbSafe.getJSONArray("items").equals(safe.getJSONArray("items")));
        check("top-level array recurses", !new AuditLogService().sanitizeJson(list.toJSONString()).contains("NESTED-BODY"));
        check("top-level scalar summarized", !new AuditLogService().sanitizeJson("\"SCALAR-SECRET\"").contains("SCALAR-SECRET"));
        check("malformed root summarized", !new AuditLogService().sanitizeJson("{broken: MALFORMED-SECRET").contains("MALFORMED-SECRET"));
        dbInput.put("params", "{broken: MALFORMED-SECRET");
        check("malformed embedded JSON summarized", !new AuditLogService().sanitizeParams(dbInput).contains("MALFORMED-SECRET"));
        check("empty map compatible", new AuditLogService().sanitizeParams(new LinkedHashMap<>()) == null);
        check("null JSON compatible", new AuditLogService().sanitizeJson(null) == null);
        check("credentials in locators hidden", !AuditLogSanitizer.metadata("docs/?token=URL-SECRET").contains("URL-SECRET"));
    }

    private static void testStepLine() {
        JSONObject args = new JSONObject(true);
        args.put("vid", 4);
        args.put("path", "docs/");
        args.put("name", "report.docx");
        args.put("content", "STEP-INPUT");
        ToolCall call = new ToolCall("write_file", args, null);
        String line = AuditLogSanitizer.step("SESSION-COOKIE", "request-7", 2, call,
                ToolResult.ok("STEP-RESULT", JSON.parseObject("{\"value\":\"STEP-DATA\"}")), 42);
        for (String secret : Arrays.asList("STEP-INPUT", "STEP-RESULT", "STEP-DATA", "SESSION-COOKIE")) {
            check("step hides " + secret, !line.contains(secret));
        }
        for (String field : Arrays.asList("[ToolUseLoop][STEP]", "requestId=request-7", "turn=2",
                "tool=write_file", "report.docx", "docs/", "success=true", "durationMs=42", "sha256=", "length=")) {
            check("step retains " + field, line.contains(field));
        }
        String failed = AuditLogSanitizer.step("session", "req", 1, call, ToolResult.error("ERROR-BODY"), 3);
        check("failed step retains status", failed.contains("success=false") && !failed.contains("ERROR-BODY"));
        check("rejection retained", AuditLogSanitizer.step(null, null, 1, call,
                ToolResult.rejectedByUser(), 0).contains("rejectedByUser=true"));
        RuntimeException error = new IllegalStateException("EXCEPTION-BODY", new Exception("CAUSE-BODY"));
        String diagnostic = AuditLogSanitizer.failure(error);
        check("exception keeps type and location", diagnostic.contains("IllegalStateException") && diagnostic.contains("at="));
        check("exception and cause hidden", !diagnostic.contains("EXCEPTION-BODY") && !diagnostic.contains("CAUSE-BODY"));
    }

    private static void testRepositoryWrites() throws Exception {
        List<AuditLogEntity> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        AuditLogRepository repository = (AuditLogRepository) Proxy.newProxyInstance(
                AuditLogRepository.class.getClassLoader(), new Class<?>[]{AuditLogRepository.class},
                (proxy, method, values) -> {
                    if ("insert".equals(method.getName())) {
                        inserts.add((AuditLogEntity) values[0]);
                        return 1;
                    }
                    if ("findByConfirmToken".equals(method.getName())) return inserts.get(0);
                    if ("updateStatusByConfirmToken".equals(method.getName())) {
                        updates.add(values.clone());
                        return 1;
                    }
                    throw new AssertionError("Unexpected repository call: " + method.getName());
                });
        AuditLogService service = new AuditLogService();
        Field field = AuditLogService.class.getDeclaredField("auditLogRepository");
        field.setAccessible(true);
        field.set(service, repository);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("vid", "4");
        params.put("params", "{\"custom\":[{\"apiKey\":\"DB-KEY\",\"prompt\":\"DB-BODY\"}]}");
        String before = JSON.toJSONString(params);
        String token = service.createPendingEntry("user", "session", "run_skill", params, "ip", "trace");
        check("pending audit created", inserts.size() == 1 && token.equals(inserts.get(0).getConfirmToken()));
        service.approve(token, "APPROVAL-BODY");
        service.markCompleted(token, "COMPLETED-BODY");
        service.markFailed(token, "FAILED-BODY");
        for (int i = 0; i < updates.size(); i++) {
            Object[] update = updates.get(i);
            check("update keeps lookup token " + i, token.equals(update[0]));
            check("update result is protected " + i, ((String) update[3]).contains("sha256=")
                    && !((String) update[3]).contains("-BODY"));
        }
        check("update statuses retained", "APPROVED".equals(updates.get(0)[1])
                && "COMPLETED".equals(updates.get(1)[1]) && "FAILED".equals(updates.get(2)[1]));
        service.record("user", "session", "run_skill", params, "ip", "trace", true, "RECORD-BODY");
        service.record("user", "session", "run_skill", params, "ip", "trace", false, "RECORD-ERROR");
        for (AuditLogEntity entry : inserts) {
            check("persisted nested params protected", !entry.getOperationParams().contains("DB-KEY")
                    && !entry.getOperationParams().contains("DB-BODY"));
            check("persisted locator retained", "4".equals(JSON.parseObject(entry.getOperationParams()).getString("vid")));
        }
        check("record saves a result fingerprint", inserts.get(1).getResultMessage().contains("sha256=")
                && !inserts.get(1).getResultMessage().contains("RECORD-BODY"));
        check("failed record saves a result fingerprint", inserts.get(2).getResultMessage().contains("sha256=")
                && !inserts.get(2).getResultMessage().contains("RECORD-ERROR"));
        check("record statuses preserved", inserts.get(1).getStatus() == AuditLogEntity.OperationStatus.COMPLETED
                && inserts.get(2).getStatus() == AuditLogEntity.OperationStatus.FAILED);
        check("DB sanitization leaves input unchanged", before.equals(JSON.toJSONString(params)));
    }

    private static void testParserLogging() throws Exception {
        String body = "PARSER-PRIVATE-BODY-全文";
        String key = "PARSER-PRIVATE-KEY";
        String args = "{\"vid\":4,\"content\":\"" + body
                + "\",\"params\":{\"nested\":[{\"apiKey\":\"" + key + "\"}]}}";
        String valid = "<tool_call>{\"name\":\"write_file\",\"arguments\":" + args + "}</tool_call>";
        String malformed = "<tool_call>{broken \"content\":\"" + body + "\"}</tool_call>";

        checkParserLogs("unclosed singular", body + "<tool_call>" + args, -1,
                "检测到工具调用标记但无法解析", body, key);
        checkParserLogs("unclosed plural", "<tool_calls>" + args, -1,
                "检测到工具调用标记但无法解析", body, key);
        checkParserLogs("unclosed functions", "<functions><invoke name=\"write_file\">" + body, -1,
                "检测到工具调用标记但无法解析", body);
        checkParserLogs("escaped markup", "<｜DSML｜ tool_call>" + args, -1,
                "检测到工具调用标记但无法解析", body, key);
        checkParserLogs("invalid JSON", malformed, -1, "invalid JSON in tool_call", body);
        checkParserLogs("missing name", "<tool_call>{\"arguments\":" + args + "}</tool_call>", -1,
                "tool_call missing 'name'", body, key);
        checkParserLogs("invalid XML", "<tool_call><invoke name=\" \"><parameter name=\"content\">"
                + body + "</parameter></invoke></tool_call>", -1, "invalid JSON in tool_call", body);
        checkParserLogs("functions without invoke name", "<functions><invoke>" + body + "</invoke></functions>", -1,
                "有标记但全部解析失败", body);

        List<ToolCall> badArgs = checkParserLogs("invalid arguments", "<tool_call>{\"name\":\"run_skill\","
                + "\"arguments\":\"" + key + "\"}</tool_call>", 1, "arguments not a JSON object", key);
        check("invalid arguments retain existing empty-object behavior", badArgs.get(0).arguments.isEmpty());

        List<ToolCall> mixed = checkParserLogs("mixed valid and malformed", malformed + valid, 1,
                "some tool_call blocks were invalid, using 1 valid calls", body, key);
        check("mixed input keeps valid original arguments", body.equals(mixed.get(0).arguments.getString("content")));

        String xml = "<tool_call><invoke name=\"write_file\"><parameter name=\"content\">"
                + body + "</parameter><parameter name=\"apiKey\">" + key + "</parameter></invoke></tool_call>";
        List<ToolCall> xmlCalls = checkParserLogs("XML fallback", xml, 1,
                "fell back to Anthropic XML format", body, key);
        check("XML fallback preserves original values", body.equals(xmlCalls.get(0).arguments.getString("content"))
                && key.equals(xmlCalls.get(0).arguments.getString("apiKey")));

        List<ToolCall> validCalls = checkParserLogs("valid JSON", valid, 1, "write_file", body, key);
        check("valid nested arguments preserved", JSON.parseObject(args).equals(validCalls.get(0).arguments));
        String unsafeName = "<tool_call>{\"name\":\"Bearer " + key + "\",\"arguments\":{}}</tool_call>";
        List<ToolCall> named = checkParserLogs("credential in name", unsafeName, 1, "sha256=", key);
        check("name sanitization affects logs only", ("Bearer " + key).equals(named.get(0).name));
        checkParserLogs("plain answer", body, 0, "", body);
    }

    private static List<ToolCall> checkParserLogs(String label, String input, int expectedCount,
                                                 String diagnostic, String... secrets) throws Exception {
        Logger logger = Logger.getLogger(ToolCallParser.class);
        Level originalLevel = logger.getLevel();
        boolean originalAdditivity = logger.getAdditivity();
        PrintStream originalOut = System.out;
        String originalFile = Log.logFile;
        String originalConfig = Log.logFileConfig;
        int originalLogLevel = Log.logLevel;
        int originalMask = Log.logMask;
        ByteArrayOutputStream commonLogs = new ByteArrayOutputStream();
        StringWriter slfLogs = new StringWriter();
        PrintStream capture = new PrintStream(commonLogs, true, "UTF-8");
        WriterAppender appender = new WriterAppender(new PatternLayout("%p %c %m%n"), slfLogs);
        try {
            System.setOut(capture);
            Log.logFile = null;
            Log.logFileConfig = null;
            Log.logLevel = Log.debug;
            Log.logMask = Log.allowAll;
            logger.setLevel(Level.DEBUG);
            logger.setAdditivity(false);
            logger.addAppender(appender);

            List<ToolCall> calls = ToolCallParser.parse(input);
            check(label + ": parse result preserved", expectedCount < 0
                    ? calls == null : calls != null && calls.size() == expectedCount);
            String ordinary = slfLogs.toString();
            String common = commonLogs.toString("UTF-8");
            if (!diagnostic.isEmpty()) {
                check(label + ": actual diagnostic emitted", (ordinary + common).contains(diagnostic));
            } else {
                check(label + ": plain answer is not logged", ordinary.isEmpty() && common.isEmpty());
            }
            if (!ordinary.isEmpty()) {
                check(label + ": SLF4J payload is summarized", ordinary.contains("length=") && ordinary.contains("sha256="));
            }
            if (expectedCount < 0) {
                check(label + ": application diagnostic retains original fingerprint",
                        common.contains(AuditLogSanitizer.summary(input)));
                check(label + ": application diagnostic retains failure status", common.contains("畸形"));
            } else if (expectedCount > 0) {
                check(label + ": application diagnostic retains count", common.contains(expectedCount + " 个工具调用"));
                for (ToolCall call : calls) {
                    check(label + ": raw output preserved for refeed", input.equals(call.rawOutput));
                }
            }
            for (String secret : secrets) {
                check(label + ": SLF4J hides plaintext", !ordinary.contains(secret));
                check(label + ": application logger hides plaintext", !common.contains(secret));
            }
            return calls;
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(originalLevel);
            logger.setAdditivity(originalAdditivity);
            Log.logFile = originalFile;
            Log.logFileConfig = originalConfig;
            Log.logLevel = originalLogLevel;
            Log.logMask = originalMask;
            System.setOut(originalOut);
            appender.close();
            capture.close();
        }
    }
}
