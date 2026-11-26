package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Black-box regression tests for retaining unread tool results across compression. */
public class TestToolTranscriptRetention {
    private static final String OFFICE_PREFIX = "Live Office data:\n";
    private static final String QUERY = "Read the document and edit the final paragraph using its exact text.";
    private static int pass;
    private static int fail;

    public static void main(String[] args) {
        for (boolean nativeChannel : new boolean[]{true, false}) {
            testRealSizeReadThenEdit(nativeChannel);
            testOldRoundCompressedAndLatestGroupRetained(nativeChannel);
        }
        testLatestNativeGroupExceedsMessageBudget();
        System.out.println("\n======== TestToolTranscriptRetention: " + pass + " passed, " + fail + " failed ========");
        if (fail > 0) System.exit(1);
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    private static String padded(String prefix, int length) {
        char[] padding = new char[length - prefix.length()];
        Arrays.fill(padding, 'x');
        return prefix + new String(padding);
    }

    private static ToolResult officeResult(String label, int length) {
        JSONObject target = new JSONObject(true);
        target.put("paragraph", 87);
        target.put("text", label + "_DATA_TAIL");
        JSONObject data = new JSONObject(true);
        data.put("content", "");
        data.put("target", target);
        data.put("content", padded(label + "_BODY_",
                length - OFFICE_PREFIX.length() - data.toJSONString().length()));
        return ToolResult.ok(OFFICE_PREFIX + data.toJSONString(), data);
    }

    private static ToolCall call(String id, String name, String phase) {
        JSONObject arguments = new JSONObject();
        arguments.put("phase", phase);
        return new ToolCall(id, name, arguments, null);
    }

    private static LlmTurnResult calls(boolean nativeChannel, ToolCall... calls) {
        if (nativeChannel) return LlmTurnResult.toolCalls("Read Office data.", Arrays.asList(calls));
        StringBuilder text = new StringBuilder();
        for (ToolCall call : calls) {
            JSONObject payload = new JSONObject(true);
            payload.put("name", call.name);
            payload.put("arguments", call.arguments);
            text.append("<tool_call>").append(payload.toJSONString()).append("</tool_call>");
        }
        return LlmTurnResult.text(text.toString());
    }

    private static boolean contains(List<Map<String, Object>> messages, String text) {
        for (Map<String, Object> message : messages) {
            if (String.valueOf(message.get("content")).contains(text)) return true;
        }
        return false;
    }

    private static boolean fullResult(List<Map<String, Object>> messages, boolean nativeChannel,
                                      String id, String name, ToolResult expected) {
        for (Map<String, Object> message : messages) {
            if (nativeChannel) {
                if ("tool".equals(message.get("role")) && id.equals(message.get("tool_call_id"))
                        && expected.summary.equals(message.get("content"))) return true;
            } else if ("user".equals(message.get("role"))
                    && ("[TOOL_RESULT tool=" + name + "]\n" + expected.summary + "\n[/TOOL_RESULT]")
                    .equals(message.get("content"))) return true;
        }
        return false;
    }

    private static JSONObject observedTarget(List<Map<String, Object>> messages, String tail) {
        for (Map<String, Object> message : messages) {
            String content = String.valueOf(message.get("content"));
            int start = content.indexOf(OFFICE_PREFIX);
            if (start < 0 || !content.contains(tail)) continue;
            String json = content.substring(start + OFFICE_PREFIX.length());
            int end = json.indexOf("\n[/TOOL_RESULT]");
            if (end >= 0) json = json.substring(0, end);
            return JSON.parseObject(json).getJSONObject("target");
        }
        return null;
    }

    private static void checkNativePairs(String label, List<Map<String, Object>> messages) {
        Set<String> pending = new HashSet<>();
        Set<String> seen = new HashSet<>();
        boolean valid = true;
        for (Map<String, Object> message : messages) {
            if ("tool".equals(message.get("role"))) {
                valid &= pending.remove(String.valueOf(message.get("tool_call_id")));
                continue;
            }
            valid &= pending.isEmpty();
            Object toolCalls = message.get("tool_calls");
            if (toolCalls instanceof List) {
                valid &= "assistant".equals(message.get("role"));
                for (Object item : (List<?>) toolCalls) {
                    String id = String.valueOf(((Map<?, ?>) item).get("id"));
                    valid &= seen.add(id) && pending.add(id);
                }
            }
        }
        check(label + ": native calls and contiguous results match exactly", valid && pending.isEmpty());
    }

    private static String configurePrompt(ToolUseLoop loop, int fixedChars) {
        String system = padded("Office regression system instructions.\n", fixedChars - QUERY.length());
        loop.setSystemPromptDecorator(base -> system);
        return system;
    }

    private static void checkInputs(String label, List<Map<String, Object>> messages, String system) {
        check(label + ": system remains intact", "system".equals(messages.get(0).get("role"))
                && system.equals(messages.get(0).get("content")));
        boolean currentUser = false;
        boolean markedCurrentUser = false;
        for (Map<String, Object> message : messages) {
            if ("user".equals(message.get("role")) && QUERY.equals(message.get("content"))) {
                currentUser = true;
                markedCurrentUser = Boolean.TRUE.equals(message.get(
                        com.DocSystem.agent.attachment.AttachmentVision.CURRENT_TURN));
            }
        }
        check(label + ": current user remains intact", currentUser);
        check(label + ": current user retains CURRENT_TURN", markedCurrentUser);
    }

    private static void testRealSizeReadThenEdit(boolean nativeChannel) {
        String label = (nativeChannel ? "native" : "text") + " real-size";
        ToolResult read = officeResult("FINAL_PARAGRAPH", 23311);
        int[] reads = {0};
        int[] edits = {0};
        int[] turns = {0};
        String[] system = {null};
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "Read live Office data", arguments -> {
            reads[0]++;
            return read;
        }).build());
        registry.register(ToolDefinition.builder("office_edit", "Edit the observed paragraph", arguments -> {
            if (Integer.valueOf(87).equals(arguments.getInteger("paragraph"))
                    && "FINAL_PARAGRAPH_DATA_TAIL".equals(arguments.getString("expectedText"))) edits[0]++;
            return ToolResult.ok("Edit applied.");
        }).isWrite(true).build());
        ToolUseLoop loop = new ToolUseLoop(null, null, messages -> {
            turns[0]++;
            checkInputs(label + " turn " + turns[0], messages, system[0]);
            checkNativePairs(label + " turn " + turns[0], messages);
            if (turns[0] == 1) {
                check(label + ": fixed input is exactly 37139 characters",
                        system[0].length() + QUERY.length() == 37139);
                return calls(nativeChannel, call("read_final", "office_read", "final"));
            }
            if (turns[0] == 2) {
                check(label + ": next LLM sees all 23311 result characters",
                        read.summary.length() == 23311
                                && fullResult(messages, nativeChannel, "read_final", "office_read", read));
                JSONObject target = observedTarget(messages, "FINAL_PARAGRAPH_DATA_TAIL");
                check(label + ": next LLM can parse data at the end", target != null);
                if (target == null) return LlmTurnResult.text("Cannot edit without the read result.");
                JSONObject edit = new JSONObject();
                edit.put("paragraph", target.getInteger("paragraph"));
                edit.put("expectedText", target.getString("text"));
                return calls(nativeChannel, new ToolCall("edit_final", "office_edit", edit, null));
            }
            return LlmTurnResult.text("Edited the final paragraph.");
        }, null, registry, false, null);
        system[0] = configurePrompt(loop, 37139);
        ToolUseResult result = loop.run(QUERY);
        check(label + ": result drives one edit without rereading", result.success && reads[0] == 1
                && edits[0] == 1 && result.toolCalls == 2 && turns[0] == 3);
    }

    private static void testOldRoundCompressedAndLatestGroupRetained(boolean nativeChannel) {
        String label = (nativeChannel ? "native" : "text") + " old/latest groups";
        ToolResult oldA = officeResult("OLD_ALPHA", 12000);
        ToolResult oldB = officeResult("OLD_BETA", 12000);
        ToolResult latestA = officeResult("LATEST_ALPHA", 14000);
        ToolResult latestB = officeResult("LATEST_BETA", 14000);
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "Read content", arguments ->
                "old".equals(arguments.getString("phase")) ? oldA : latestA).build());
        registry.register(ToolDefinition.builder("office_info", "Read structure", arguments ->
                "old".equals(arguments.getString("phase")) ? oldB : latestB).build());
        int[] turns = {0};
        String[] system = {null};
        ToolUseLoop loop = new ToolUseLoop(null, null, messages -> {
            turns[0]++;
            checkInputs(label + " turn " + turns[0], messages, system[0]);
            checkNativePairs(label + " turn " + turns[0], messages);
            if (turns[0] == 1) return calls(nativeChannel,
                    call("old_a", "office_read", "old"), call("old_b", "office_info", "old"));
            if (turns[0] == 2) {
                check(label + ": first group is delivered fully before becoming old",
                        fullResult(messages, nativeChannel, "old_a", "office_read", oldA)
                                && fullResult(messages, nativeChannel, "old_b", "office_info", oldB));
                return calls(nativeChannel, call("latest_a", "office_read", "latest"),
                        call("latest_b", "office_info", "latest"));
            }
            check(label + ": old data is compressed", !contains(messages, "OLD_ALPHA_DATA_TAIL")
                    && !contains(messages, "OLD_BETA_DATA_TAIL"));
            boolean oldSummary = false;
            boolean latestTextCalls = false;
            for (Map<String, Object> message : messages) {
                String content = String.valueOf(message.get("content"));
                if (content.startsWith("[TOOL_RESULT_SUMMARY")
                        && content.contains("tool=office_read") && content.contains("tool=office_info")) {
                    oldSummary = true;
                }
                if ("assistant".equals(message.get("role")) && content.contains("\"phase\":\"latest\"")
                        && content.contains("office_read") && content.contains("office_info")) latestTextCalls = true;
            }
            check(label + ": old summary retains both tool names",
                    oldSummary);
            if (!nativeChannel) check(label + ": latest text tool calls remain intact", latestTextCalls);
            check(label + ": entire latest group survives compression",
                    fullResult(messages, nativeChannel, "latest_a", "office_read", latestA)
                            && fullResult(messages, nativeChannel, "latest_b", "office_info", latestB));
            return LlmTurnResult.text("Used the latest content and structure.");
        }, null, registry, false, null);
        // Fixed input sized so the first group fits the budget and the second pushes the transcript over it.
        system[0] = configurePrompt(loop, ToolUseLoop.MAX_TRANSCRIPT_CHARS - 30000);
        List<Map<String, String>> history = new ArrayList<>();
        Map<String, String> previous = new HashMap<>();
        previous.put("role", "user");
        previous.put("content", "An earlier request, distinct from the current user input.");
        history.add(previous);
        ToolUseResult result = loop.run(QUERY, history);
        check(label + ": completed two groups", result.success && result.toolCalls == 4 && turns[0] == 3);
    }

    private static void testLatestNativeGroupExceedsMessageBudget() {
        String label = "native message budget";
        ToolResult read = officeResult("BATCH", 1000);
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "Read a batch item", arguments -> read).build());
        int[] turns = {0};
        String[] system = {null};
        ToolUseLoop loop = new ToolUseLoop(null, null, messages -> {
            turns[0]++;
            checkInputs(label, messages, system[0]);
            checkNativePairs(label, messages);
            if (turns[0] == 1) {
                ToolCall[] batch = new ToolCall[31];
                for (int i = 0; i < batch.length; i++) batch[i] = call("batch_" + i, "office_read", "item_" + i);
                return calls(true, batch);
            }
            int intact = 0;
            for (int i = 0; i < 31; i++) {
                if (fullResult(messages, true, "batch_" + i, "office_read", read)) intact++;
            }
            check(label + ": all 31 results reach the next LLM together", intact == 31);
            return LlmTurnResult.text("Batch received.");
        }, null, registry, false, null);
        system[0] = configurePrompt(loop, 37139);
        List<Map<String, String>> history = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Map<String, String> previous = new HashMap<>();
            previous.put("role", i % 2 == 0 ? "user" : "assistant");
            previous.put("content", "Earlier history message " + i);
            history.add(previous);
        }
        ToolUseResult result = loop.run(QUERY, history);
        check(label + ": completed one batch", result.success && result.toolCalls == 31 && turns[0] == 2);
    }
}
