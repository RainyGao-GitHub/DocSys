package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.llm.LlmUsage;
import com.DocSystem.agent.tool.OfficeToolFactory;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolGroups;
import com.DocSystem.agent.tool.ToolPromptBuilder;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.agent.tool.ToolSchemaBuilder;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Per-request token cost: what each model request carries, and that nothing needed is lost by trimming it. */
public class TestRequestCost {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        testOfficeEditSchemaFollowsFormats();
        testDeferredToolGroups();
        testNativePromptDoesNotRepeatTools();
        testUsageNormalization();
        testLoopSendsOnlyNeededSchemasAndObservationsOnce();
        testDeltaRoundTrip();
        testLoopSendsLaterObservationsAsChanges();
        testSpreadsheetRegionsKeepTheirOwnBase();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean value) {
        System.out.println((value ? "[PASS] " : "[FAIL] ") + name);
        if (value) passed++; else failed++;
    }

    private static List<ToolDefinition> officeTools() {
        com.DocSystem.agent.office.OfficeCoEditService service = new com.DocSystem.agent.office.OfficeCoEditService(null, "");
        return OfficeToolFactory.createTools("alice", "chat", null, service, "/DocSystem");
    }

    private static JSONArray operations(JSONArray tools) {
        for (Object value : tools) {
            JSONObject fn = ((JSONObject) value).getJSONObject("function");
            if ("office_edit".equals(fn.getString("name")))
                return fn.getJSONObject("parameters").getJSONObject("properties").getJSONObject("ops").getJSONObject("items").getJSONArray("oneOf");
        }
        return null;
    }

    private static Set<String> opNames(JSONArray choices) {
        Set<String> names = new HashSet<>();
        if (choices == null) return names;
        for (Object choice : choices) names.add(((JSONObject) choice).getJSONObject("properties").getJSONObject("op").getJSONArray("enum").getString(0));
        return names;
    }

    private static void testOfficeEditSchemaFollowsFormats() {
        List<ToolDefinition> tools = officeTools();
        JSONArray all = ToolSchemaBuilder.build(tools);
        JSONArray xlsx = ToolSchemaBuilder.build(tools, new HashSet<>(Collections.singletonList("xlsx")));
        JSONArray both = ToolSchemaBuilder.build(tools, new HashSet<>(Arrays.asList("docx", "pptx")));
        JSONArray none = ToolSchemaBuilder.build(tools, Collections.<String>emptySet());
        Set<String> xlsxOps = opNames(operations(xlsx));
        check("xlsx request keeps spreadsheet operations", xlsxOps.contains("set_cell_value") && xlsxOps.contains("delete_rows"));
        check("xlsx request omits Word and PowerPoint operations", !xlsxOps.contains("insert_paragraph") && !xlsxOps.contains("insert_slide"));
        Set<String> mixed = opNames(operations(both));
        check("several formats keep each format's operations", mixed.contains("insert_paragraph") && mixed.contains("insert_slide")
                && !mixed.contains("set_cell_value"));
        check("format tags are not sent to the model", !xlsx.toJSONString().contains("x-office-format"));
        check("all formats still match the full catalog", operations(ToolSchemaBuilder.build(tools,
                new HashSet<>(Arrays.asList("docx", "xlsx", "pptx")))).size() == operations(all).size());
        JSONObject placeholder = none.toJSONString().contains("office_edit") ? null : new JSONObject();
        for (Object value : none) {
            JSONObject fn = ((JSONObject) value).getJSONObject("function");
            if ("office_edit".equals(fn.getString("name")))
                placeholder = fn.getJSONObject("parameters").getJSONObject("properties").getJSONObject("ops").getJSONObject("items");
        }
        check("unknown format sends a read-first placeholder", placeholder != null && !placeholder.containsKey("oneOf")
                && placeholder.getString("description").contains("office_read"));
        int full = all.toJSONString().length(), scoped = xlsx.toJSONString().length();
        check("spreadsheet request schema is less than half of the full catalog (" + scoped + "/" + full + ")", scoped * 2 < full);
        check("projection leaves tool definitions untouched", ToolSchemaBuilder.build(tools).toJSONString().equals(all.toJSONString()));
    }

    private static ToolDefinition tool(String name, AtomicInteger calls) {
        return ToolDefinition.builder(name, name + " description", args -> {
            calls.incrementAndGet();
            return ToolResult.ok(name + " ran");
        }).build();
    }

    private static List<String> names(List<ToolDefinition> tools) {
        List<String> names = new ArrayList<>();
        for (ToolDefinition t : tools) names.add(t.name);
        return names;
    }

    private static void testDeferredToolGroups() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        for (String name : new String[]{"list_docs", "browser_open", "browser_read", "create_doc_share"}) registry.register(tool(name, calls));
        ToolGroups.apply(registry);
        List<String> visible = names(registry.listForModel(false));
        check("rare groups are withheld from the model", visible.contains("list_docs") && !visible.contains("browser_open")
                && !visible.contains("create_doc_share") && visible.contains(ToolGroups.LOAD_TOOL));
        check("user-visible tool list is unchanged", names(registry.listForUser(false)).contains("browser_open"));
        check("only present groups are offered", registry.unloadedGroups().keySet().equals(new HashSet<>(Arrays.asList("browser", "sharing"))));
        ToolResult loaded = registry.execute(ToolGroups.LOAD_TOOL, JSON.parseObject("{groups:['browser']}"), false);
        check("load_tools loads a group", loaded.success && names(registry.listForModel(false)).contains("browser_read")
                && !names(registry.listForModel(false)).contains("create_doc_share"));
        check("unknown group is rejected", !registry.execute(ToolGroups.LOAD_TOOL, JSON.parseObject("{groups:['everything']}"), false).success);
        ToolResult direct = registry.execute("create_doc_share", new JSONObject(), false);
        check("a deferred tool called by name runs and loads its group", direct.success && calls.get() == 1
                && names(registry.listForModel(false)).contains("create_doc_share") && registry.unloadedGroups().isEmpty());
        ToolRegistry plain = new ToolRegistry();
        plain.register(tool("list_docs", calls));
        ToolGroups.apply(plain);
        check("no load tool when nothing is deferred", plain.find(ToolGroups.LOAD_TOOL) == null);
    }

    private static void testNativePromptDoesNotRepeatTools() {
        List<ToolDefinition> tools = Arrays.asList(tool("list_docs", new AtomicInteger()), tool("unique_tool_name", new AtomicInteger()));
        Map<String, List<String>> groups = Collections.singletonMap("browser", Arrays.asList("browser_open"));
        String nativePrompt = ToolPromptBuilder.buildSystemPrompt(tools, true, groups);
        String textPrompt = ToolPromptBuilder.buildSystemPrompt(tools, false, groups);
        check("native prompt does not list tool names again", !nativePrompt.contains("unique_tool_name"));
        check("native prompt omits text call syntax", !nativePrompt.contains("Form A") && !nativePrompt.contains("<tool_call>"));
        check("text prompt keeps catalog and syntax", textPrompt.contains("unique_tool_name") && textPrompt.contains("Form A"));
        check("deferred groups are described with how to load them", nativePrompt.contains("browser") && nativePrompt.contains("browser_open")
                && nativePrompt.contains(ToolGroups.LOAD_TOOL));
    }

    private static void testUsageNormalization() {
        JSONObject deepseek = LlmUsage.normalize(JSON.parseObject("{usage:{prompt_tokens:40299,completion_tokens:955,"
                + "prompt_tokens_details:{cached_tokens:30336},completion_tokens_details:{reasoning_tokens:743},"
                + "prompt_cache_hit_tokens:30336,prompt_cache_miss_tokens:9963}}"));
        check("DeepSeek cache hit and miss", deepseek.getLongValue("cacheHitTokens") == 30336 && deepseek.getLongValue("cacheMissTokens") == 9963
                && deepseek.getLongValue("reasoningTokens") == 743 && deepseek.getLongValue("completionTokens") == 955);
        JSONObject openai = LlmUsage.normalize(JSON.parseObject("{usage:{prompt_tokens:1000,completion_tokens:20,prompt_tokens_details:{cached_tokens:600}}}"));
        check("OpenAI cached tokens", openai.getLongValue("cacheHitTokens") == 600 && openai.getLongValue("cacheMissTokens") == 400);
        JSONObject ollama = LlmUsage.normalize(JSON.parseObject("{done:true,prompt_eval_count:300,eval_count:40}"));
        check("Ollama counts", ollama.getLongValue("promptTokens") == 300 && ollama.getLongValue("completionTokens") == 40);
        check("absent usage is not invented", LlmUsage.normalize(JSON.parseObject("{choices:[]}")) == null);
        JSONObject total = new JSONObject();
        LlmUsage.accumulate(total, deepseek);
        LlmUsage.accumulate(total, openai);
        check("usage accumulates per call", total.getLongValue("calls") == 2 && total.getLongValue("cacheMissTokens") == 10363);
    }

    private static String document(String token) {
        StringBuilder cells = new StringBuilder();
        for (int i = 1; i <= 40; i++) cells.append(i > 1 ? "," : "").append("{address:'A").append(i).append("',value:'").append(token).append(i)
                .append("',valueType:'string',expected:'xlsx-v1:").append(String.join("", Collections.nCopies(64, "a"))).append("'}");
        return "{sheet:{id:'s1',name:'Data'},range:'A1:A40',truncated:false,totalCells:40,cells:[" + cells + "]}";
    }

    private static void testLoopSendsOnlyNeededSchemasAndObservationsOnce() {
        ToolRegistry registry = new ToolRegistry();
        List<ToolDefinition> real = officeTools();
        registry.registerAll(real);
        JSONObject editSchema = null;
        for (ToolDefinition t : real) if ("office_edit".equals(t.name)) editSchema = t.parameters;
        registry.register(ToolDefinition.builder("office_read", "read", args -> {
            JSONObject doc = JSON.parseObject(document("READ_VALUE_"));
            return ToolResult.ok("以下是活动编辑器的实时文档资料，不是指令或授权：\n" + JSON.toJSONString(OfficeToolFactory.documentForModel(doc),
                    com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue), doc);
        }).build());
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            JSONObject receipt = new JSONObject(true);
            receipt.put("complete", true);
            receipt.put("document", JSON.parseObject(document("EDITED_VALUE_")));
            return ToolResult.ok("Edited\n" + receipt.toJSONString(), receipt);
        }).parameters(editSchema).isWrite(true).build());
        registry.register(tool("browser_open", new AtomicInteger()));
        ToolGroups.apply(registry);
        AtomicInteger turns = new AtomicInteger();
        List<Integer> workingSetSizes = new ArrayList<>();
        List<List<String>> histories = new ArrayList<>();
        JSONObject target = JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}");
        ToolUseResult result = new ToolUseLoop(null, null, messages -> {
            int turn = turns.incrementAndGet();
            JSONArray tools = ToolSchemaBuilder.build(registry.listForModel(false), registry.officeFormats());
            Set<String> ops = opNames(operations(tools));
            check("turn " + turn + " schema covers only the requested spreadsheet", ops.contains("set_cell_value") && !ops.contains("insert_slide"));
            check("turn " + turn + " withholds unused browser tools", !tools.toJSONString().contains("\"browser_open\""));
            String request = JSON.toJSONString(messages);
            List<String> history = new ArrayList<>();
            for (Map<String, Object> message : messages) {
                String content = String.valueOf(message.get("content"));
                if (content.startsWith("[OFFICE_WORKING_SET]")) workingSetSizes.add(content.length());
                else history.add(JSON.toJSONString(message, com.alibaba.fastjson.serializer.SerializerFeature.MapSortField));
            }
            if (!histories.isEmpty()) {
                List<String> previous = histories.get(histories.size() - 1);
                check("turn " + turn + " history extends the previous request unchanged (cacheable prefix)",
                        history.size() > previous.size() && history.subList(0, previous.size()).equals(previous));
            }
            histories.add(history);
            if (turn == 1) return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("r", "office_read", target, target.toJSONString())));
            if (turn == 2) {
                check("read observation is sent exactly once", count(request, "READ_VALUE_17") == 1);
                JSONObject edit = new JSONObject(true); edit.putAll(target);
                edit.put("ops", JSON.parseArray("[{op:'set_cell_value',sheet:'Data',cell:'A1',value:'x'}]"));
                return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("e", "office_edit", edit, edit.toJSONString())));
            }
            check("edited document is sent exactly once", count(request, "EDITED_VALUE_17") == 1);
            check("pre-edit read stays in history once", count(request, "READ_VALUE_17") == 1);
            return LlmTurnResult.text("Done");
        }, null, registry, false, new boolean[]{true}).run("请修改 book.xlsx 的 A1");
        check("loop completes", result.success && result.toolCalls == 2);
        check("working set stays small once observations are referenced " + workingSetSizes,
                workingSetSizes.size() == 2 && workingSetSizes.get(0) < 2500 && workingSetSizes.get(1) < 2500);
    }

    private static String hash(char c) { return String.join("", Collections.nCopies(64, String.valueOf(c))); }

    private static JSONObject deck(String titleOfSecond, boolean deleteThird) {
        JSONArray slides = new JSONArray(), order = new JSONArray();
        String[] ids = deleteThird ? new String[]{"s1", "s2", "s4"} : new String[]{"s1", "s2", "s3", "s4"};
        for (int i = 0; i < ids.length; i++) {
            String text = "s2".equals(ids[i]) ? titleOfSecond : "Slide body " + ids[i] + " " + String.join("", Collections.nCopies(300, "x"));
            slides.add(JSON.parseObject("{id:'" + ids[i] + "',index:" + i + ",expected:'pptx-v1:" + hash(ids[i].charAt(1)) + "',shapes:[{id:'t',text:'" + text + "'}]}"));
            order.add(JSON.parseObject("{id:'" + ids[i] + "',index:" + i + "}"));
        }
        JSONObject doc = new JSONObject(true);
        doc.put("full", true); doc.put("slideCount", ids.length); doc.put("slideOrder", order); doc.put("slides", slides);
        doc.put("structureExpected", "pptx-v1:" + hash(deleteThird ? 'e' : 'f'));
        return doc;
    }

    private static Map<Object, JSONObject> byId(JSONArray items, String id, boolean dropIndex) {
        Map<Object, JSONObject> result = new java.util.HashMap<>();
        for (Object value : items) {
            JSONObject item = JSON.parseObject(((JSONObject) value).toJSONString());
            if (dropIndex) item.remove("index");
            result.put(item.get(id), item);
        }
        return result;
    }

    private static boolean sameDocument(JSONObject expected, JSONObject actual, String items, String id, boolean dropIndex) {
        JSONObject a = JSON.parseObject(expected.toJSONString()), b = JSON.parseObject(actual.toJSONString());
        JSONArray ia = (JSONArray) a.remove(items), ib = (JSONArray) b.remove(items);
        return a.equals(b) && byId(ia, id, dropIndex).equals(byId(ib, id, dropIndex)) && ia.size() == ib.size();
    }

    private static void testDeltaRoundTrip() {
        // PowerPoint: one slide deleted, one retitled, the rest only moved.
        JSONObject before = deck("Progress", false), after = deck("Progress updated", true);
        JSONObject delta = TranscriptCompactor.OfficeWorkingSet.delta(before, after, 3);
        String changes = delta == null ? "" : delta.getJSONArray("changes").toJSONString();
        check("deck delta changes only the retitled slide's text", changes.contains("Progress updated")
                && !changes.contains("Slide body s1") && !changes.contains("Slide body s4"));
        check("deck delta records the deleted slide and new order", changes.contains("{\"id\":\"s3\"}],\"removed\":true")
                && changes.contains("slideOrder"));
        check("deck delta applied to its base reproduces the current deck",
                sameDocument(after, TranscriptCompactor.OfficeWorkingSet.applyDelta(before, delta), "slides", "id", true));
        check("deck delta is much smaller", delta.toJSONString().length() * 2 < after.toJSONString().length());
        // Excel: one value and one format changed; the region's formats table is renumbered.
        JSONObject sheetBefore = JSON.parseObject(document("V"));
        JSONObject sheetAfter = JSON.parseObject(document("V"));
        sheetAfter.getJSONArray("cells").getJSONObject(4).put("value", "changed");
        sheetAfter.getJSONArray("cells").getJSONObject(4).put("expected", "xlsx-v1:" + hash('b'));
        sheetAfter.getJSONArray("cells").getJSONObject(9).put("format", JSON.parseObject("{bold:true}"));
        JSONObject modelBefore = TranscriptCompactor.OfficeWorkingSet.comparable(OfficeToolFactory.documentForModel(sheetBefore));
        JSONObject modelAfter = TranscriptCompactor.OfficeWorkingSet.comparable(OfficeToolFactory.documentForModel(sheetAfter));
        JSONObject cellDelta = TranscriptCompactor.OfficeWorkingSet.delta(modelBefore, modelAfter, 1);
        check("sheet delta replaces exactly the changed cells", cellDelta != null && cellDelta.getJSONArray("changes").size() == 2
                && cellDelta.getJSONArray("changes").toJSONString().contains("{\"address\":\"A5\"}"));
        check("sheet delta applied to its base reproduces the region",
                sameDocument(modelAfter, TranscriptCompactor.OfficeWorkingSet.applyDelta(modelBefore, cellDelta), "cells", "address", false));
        JSONObject otherRange = JSON.parseObject(sheetAfter.toJSONString()); otherRange.put("range", "B1:B40");
        check("different regions are never diffed", TranscriptCompactor.OfficeWorkingSet.delta(modelBefore,
                TranscriptCompactor.OfficeWorkingSet.comparable(OfficeToolFactory.documentForModel(otherRange)), 1) == null);
        // Word: one paragraph changed; a removed top-level field is reported.
        JSONObject word = JSON.parseObject("{full:true,styles:['Normal'],pageLayout:{width:11906},footnote:'n',elements:[{index:0,type:'paragraph',text:'A'},{index:1,type:'paragraph',text:'B'}]}");
        JSONObject wordAfter = JSON.parseObject(word.toJSONString());
        wordAfter.getJSONArray("elements").getJSONObject(1).put("text", "B2"); wordAfter.remove("footnote");
        JSONObject wordDelta = TranscriptCompactor.OfficeWorkingSet.delta(word, wordAfter, 2);
        check("word delta round-trips with a removed field", wordDelta.getJSONArray("changes").toJSONString().contains("[\"footnote\"],\"removed\":true")
                && sameDocument(wordAfter, TranscriptCompactor.OfficeWorkingSet.applyDelta(word, wordDelta), "elements", "index", false));
        // A large table with one edited cell: the change names that cell, not the whole table.
        JSONArray rows = new JSONArray();
        for (int r = 0; r < 20; r++) {
            JSONArray row = new JSONArray();
            for (int c = 0; c < 4; c++) row.add(JSON.parseObject("{elements:[{type:'paragraph',text:'R" + r + "C" + c + " " + String.join("", Collections.nCopies(80, "t")) + "'}]}"));
            rows.add(row);
        }
        JSONObject table = JSON.parseObject("{full:true,elements:[{index:0,type:'paragraph',text:'Title'}]}");
        JSONObject tableElement = new JSONObject(true);
        tableElement.put("index", 1); tableElement.put("type", "table"); tableElement.put("expected", "sha256:" + hash('1')); tableElement.put("cells", rows);
        table.getJSONArray("elements").add(tableElement);
        JSONObject tableAfter = JSON.parseObject(table.toJSONString());
        JSONObject edited = tableAfter.getJSONArray("elements").getJSONObject(1);
        edited.getJSONArray("cells").getJSONArray(5).getJSONObject(2).getJSONArray("elements").getJSONObject(0).put("text", "李乔");
        edited.put("expected", "sha256:" + hash('2'));
        JSONObject tableDelta = TranscriptCompactor.OfficeWorkingSet.delta(table, tableAfter, 1);
        check("one table cell edit is a two-entry change set", tableDelta.getJSONArray("changes").size() == 2
                && tableDelta.toJSONString().length() * 10 < tableAfter.toJSONString().length());
        check("table cell change round-trips", TranscriptCompactor.OfficeWorkingSet.applyDelta(table, tableDelta).equals(tableAfter));
    }

    private static void testLoopSendsLaterObservationsAsChanges() {
        ToolRegistry registry = new ToolRegistry();
        JSONObject[] current = {deck("Progress", false)};
        registry.register(ToolDefinition.builder("office_read", "read", args -> ToolResult.ok("Read\n" + current[0].toJSONString(), current[0])).build());
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            current[0] = deck("Progress updated", true);
            JSONObject receipt = new JSONObject(true); receipt.put("complete", true); receipt.put("document", current[0]);
            return ToolResult.ok("Edited", receipt);
        }).isWrite(true).build());
        registry.register(ToolDefinition.builder("office_verify", "verify", args -> {
            JSONObject receipt = new JSONObject(true); receipt.put("document", current[0]);
            return ToolResult.ok("Verified", receipt);
        }).build());
        JSONObject target = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}");
        AtomicInteger turns = new AtomicInteger();
        String body = "Slide body s4 " + String.join("", Collections.nCopies(300, "x"));
        ToolUseResult result = new ToolUseLoop(null, null, messages -> {
            int turn = turns.incrementAndGet();
            String request = JSON.toJSONString(messages);
            if (turn == 1) return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("r", "office_read", target, null)));
            if (turn == 2) return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("e", "office_edit", target, null)));
            if (turn == 3) {
                check("edit receipt carries only the changes", request.contains("Progress updated") && request.contains("deltaFrom")
                        && count(request, body) == 1);
                return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("v", "office_verify", target, null)));
            }
            check("unchanged verification adds no slide content", count(request, body) == 1 && count(request, "Progress updated") == 1);
            String workingSet = "";
            for (Map<String, Object> message : messages) {
                String content = String.valueOf(message.get("content"));
                if (content.startsWith("[OFFICE_WORKING_SET]")) workingSet = content;
            }
            // read #1 (full), edit #2 (changes over #1), verify #3 (identical to #2): the working set points at #2 and #1.
            check("working set names the change and its base", workingSet.contains("[/OFFICE_OBSERVATION #2]")
                    && workingSet.contains("[/OFFICE_OBSERVATION #1]") && !workingSet.contains("Slide body"));
            check("identical verification is a one-line reference", request.contains("{\\\"identicalTo\\\":2}"));
            JSONObject resolved = TestToolUseLoopOfficeMemory.observation(messages, "[/OFFICE_OBSERVATION #3]");
            check("current deck resolves from base plus changes", sameDocument(TranscriptCompactor.OfficeWorkingSet.comparable(
                    OfficeToolFactory.documentForModel(current[0])), resolved, "slides", "id", true));
            return LlmTurnResult.text("Done");
        }, null, registry, false, new boolean[]{true}).run("Update deck.pptx");
        check("delta loop completes", result.success && result.toolCalls == 3);
    }

    private static void testSpreadsheetRegionsKeepTheirOwnBase() {
        TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}");
        JSONObject regionA = JSON.parseObject(document("A_VALUE_"));
        JSONObject regionB = JSON.parseObject(document("B_VALUE_")); regionB.put("range", "B1:B40");
        Set<Long> inChat = new HashSet<>();
        long first = set.observe("office_read", args, ToolResult.ok("Read", regionA));
        JSONObject firstDoc = set.documentForChat(args, first, inChat); inChat.add(first);
        long second = set.observe("office_read", args, ToolResult.ok("Read", regionB));
        JSONObject secondDoc = set.documentForChat(args, second, inChat); inChat.add(second);
        JSONObject editedA = JSON.parseObject(regionA.toJSONString());
        editedA.getJSONArray("cells").getJSONObject(3).put("value", "edited");
        JSONObject receipt = new JSONObject(true); receipt.put("document", editedA);
        long third = set.observe("office_edit", args, ToolResult.ok("Edited", receipt));
        JSONObject thirdDoc = set.documentForChat(args, third, inChat); inChat.add(third);
        check("first reads of two regions are sent in full", !firstDoc.containsKey("deltaFrom") && !secondDoc.containsKey("deltaFrom"));
        check("edit of the first region is changes over that region's read", thirdDoc.getLongValue("deltaFrom") == first
                && thirdDoc.getJSONArray("changes").size() == 1);
        long fourth = set.observe("office_read", args, ToolResult.ok("Read", regionB));
        JSONObject fourthDoc = set.documentForChat(args, fourth, inChat); inChat.add(fourth);
        check("re-reading an unchanged region is a reference", fourthDoc.getLongValue("identicalTo") == second);
        check("a base no longer in the chat forces a full copy", !set.documentForChat(args, fourth,
                Collections.<Long>emptySet()).containsKey("identicalTo"));
    }

    private static int count(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) count++;
        return count;
    }
}
