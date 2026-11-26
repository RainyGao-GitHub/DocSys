package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Behavior checks through the real loop; document results are deterministic editor stand-ins. */
public class TestToolUseLoopOfficeMemory {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        testCompactionDoesNotOwnOfficeState();
        testPartitionInvalidationAndEditRefresh();
        testDocumentIdentityAndRequestIsolation();
        testCompactRepresentation();
        testCompactSpreadsheetAndNumbering();
        testFormatCoverage();
        testMalformedReadPreservesState();
        testReceiptsAcrossFormats();
        testDocxAndXlsxLoop();
        testPlanningAcrossSheets();
        testCrossSheetFormattingFacts();
        testBeforeEditFacts();
        testOfficePrompt();
        testFeedbackDoesNotMutateAuditResult();
        testPersistenceExplanationReachesModel();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean value) {
        System.out.println((value ? "[PASS] " : "[FAIL] ") + name);
        if (value) passed++; else failed++;
    }

    private static JSONObject target(int vid, String path) {
        JSONObject args = new JSONObject(true);
        args.put("vid", vid); args.put("path", path); args.put("name", "deck.pptx");
        return args;
    }

    private static JSONObject slide(int index, String token) {
        return JSON.parseObject("{\"index\":" + index + ",\"id\":\"slide" + index + "\",\"shapes\":["
                + "{\"id\":\"shape" + index + "\",\"text\":\"" + token + "\",\"expected\":\"" + token
                + "\",\"paragraphs\":[{\"index\":0,\"alignment\":\"left\",\"text\":\"" + token
                + "\",\"runs\":[{\"text\":\"" + token + "\",\"format\":{\"font\":\"Arial\",\"size\":18}}]}]}]}");
    }

    private static JSONObject document(boolean full, String token, int... indices) {
        JSONObject doc = new JSONObject(true);
        doc.put("full", full); doc.put("slideCount", 2);
        doc.put("slideOrder", JSON.parseArray("[{\"id\":\"slide0\",\"index\":0,\"title\":\"Cover\"},"
                + "{\"id\":\"slide1\",\"index\":1,\"title\":\"Body\"}]"));
        JSONArray slides = new JSONArray();
        for (int index : indices) slides.add(slide(index, token + index));
        doc.put("slides", slides); doc.put("fonts", Collections.singletonList("Arial"));
        return doc;
    }

    private static JSONArray rawWorkspace(List<Map<String, Object>> messages) {
        for (Map<String, Object> message : messages) {
            String content = String.valueOf(message.get("content"));
            if (content.startsWith("[OFFICE_WORKING_SET]")) return JSON.parseArray(content.substring(content.indexOf('\n') + 1));
        }
        return new JSONArray();
    }

    /** The working set as the model can resolve it: referenced observations are read back from their tool results. */
    private static JSONArray workspace(List<Map<String, Object>> messages) {
        JSONArray entries = rawWorkspace(messages);
        for (Object value : entries) {
            JSONObject entry = (JSONObject) value;
            String reference = entry.getString("currentDocument");
            if (reference == null) continue;
            entry.remove("currentDocument");
            entry.put("document", observation(messages, firstMarker(reference)));
        }
        for (Object value : entries) {
            JSONObject entry = (JSONObject) value;
            for (String field : new String[]{"observedRegions", "beforeEditRegions"}) {
                JSONObject regions = entry.getJSONObject(field);
                if (regions == null) continue;
                for (String region : regions.keySet()) {
                    String facts = regions.getJSONObject(region).getString("facts");
                    if (facts != null) regions.put(region, observation(messages, firstMarker(facts)));
                }
            }
        }
        return entries;
    }

    private static String firstMarker(String reference) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\[/OFFICE_OBSERVATION #\\d+\\]").matcher(reference);
        if (!matcher.find()) throw new AssertionError("No observation marker in " + reference);
        return matcher.group();
    }

    /** Reads an observation back from its tool result; a delta is applied to the full observation it names. */
    static JSONObject observation(List<Map<String, Object>> messages, String marker) {
        for (Map<String, Object> message : messages) {
            String content = String.valueOf(message.get("content"));
            if (content.startsWith("[OFFICE_WORKING_SET]") || !content.contains(marker)) continue;
            for (String line : content.split("\n")) {
                if (!line.startsWith("{")) continue;
                JSONObject parsed = JSON.parseObject(line);
                JSONObject document = parsed.get("document") instanceof JSONObject ? parsed.getJSONObject("document") : parsed;
                if (document.containsKey("identicalTo"))
                    return observation(messages, TranscriptCompactor.OfficeWorkingSet.marker(document.getLongValue("identicalTo")));
                if (!document.containsKey("deltaFrom")) return document;
                JSONObject base = observation(messages, TranscriptCompactor.OfficeWorkingSet.marker(document.getLongValue("deltaFrom")));
                return TranscriptCompactor.OfficeWorkingSet.applyDelta(TranscriptCompactor.OfficeWorkingSet.comparable(base), document);
            }
        }
        throw new AssertionError("Referenced observation is missing from the transcript: " + marker);
    }

    private static LlmTurnResult call(String name, JSONObject args) {
        return LlmTurnResult.toolCalls("", Collections.singletonList(new ToolCall("call_" + name, name, args, args.toJSONString())));
    }

    private static ToolUseLoop loop(ToolRegistry registry, ToolUseLoop.LlmTurnCaller caller) {
        return new ToolUseLoop(null, null, caller, null, registry, false, new boolean[]{true});
    }

    private static void testCompactionDoesNotOwnOfficeState() {
        ToolRegistry registry = new ToolRegistry();
        JSONObject source = document(true, "OLD_TOKEN_", 0, 1);
        registry.register(ToolDefinition.builder("office_read", "read", args -> ToolResult.ok(source.toJSONString(), source)).build());
        registry.register(ToolDefinition.builder("search_skills", "search", args -> ToolResult.ok(String.join("", Collections.nCopies(25000, "S")))).build());
        registry.register(ToolDefinition.builder("office_screenshot", "screenshot", args -> ToolResult.ok("Screenshot generated")).build());
        AtomicInteger turns = new AtomicInteger();
        ToolUseResult result = loop(registry, messages -> {
            int turn = turns.incrementAndGet();
            if (turn == 1) return call("office_read", target(1, ""));
            JSONArray entries = rawWorkspace(messages);
            String state = entries.toJSONString();
            String transcript = JSON.toJSONString(messages.subList(0, messages.size() - 1));
            boolean inChat = transcript.contains("[/OFFICE_OBSERVATION #1]");
            check("one working-set entry on turn " + turn, entries.size() == 1);
            check("full snapshot survives model turn " + turn, workspace(messages).toJSONString().contains("OLD_TOKEN_1"));
            check("document body is sent exactly once on turn " + turn, inChat
                    ? transcript.contains("OLD_TOKEN_1") && !state.contains("OLD_TOKEN_") && state.contains("[/OFFICE_OBSERVATION #1]")
                    : state.contains("OLD_TOKEN_1") && !transcript.contains("OLD_TOKEN_1"));
            if (turn == 2) {
                check("fresh read is referenced, not repeated", inChat);
                return call("search_skills", new JSONObject());
            }
            if (turn == 3) return call("office_screenshot", target(1, ""));
            check("real transcript compaction occurred", transcript.contains("TOOL_RESULT_SUMMARY"));
            check("compacted observation is restored inline", !inChat && state.contains("OLD_TOKEN_1"));
            return LlmTurnResult.text("Done");
        }).run(String.join("", Collections.nCopies(ToolUseLoop.MAX_TRANSCRIPT_CHARS - 22861, "Q")));
        check("memory loop completes without re-reading Office", result.success && result.toolCalls == 3);
        check("workspace never enters persisted transcript", !result.transcript.toString().contains("OFFICE_WORKING_SET] Current"));
    }

    private static void testPartitionInvalidationAndEditRefresh() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "read", args -> {
            JSONObject doc = args.containsKey("slide") ? document(false, "PART_", args.getIntValue("slide")) : document(true, "FULL_", 0, 1);
            return ToolResult.ok(doc.toJSONString(), doc);
        }).build());
        AtomicInteger verifications = new AtomicInteger();
        registry.register(ToolDefinition.builder("office_verify", "verify", args -> {
            JSONObject data = new JSONObject();
            data.put("document", document(true, "VERIFIED_", 0, 1));
            return verifications.incrementAndGet() == 1 ? ToolResult.error("Verification failed", data) : ToolResult.ok("Verified", data);
        }).build());
        AtomicInteger edits = new AtomicInteger();
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> {
            JSONObject receipt = new JSONObject();
            if (edits.incrementAndGet() == 1) {
                receipt.put("document", document(true, "AFTER_EDIT_", 0, 1));
                receipt.put("complete", false);
                return ToolResult.error("Partial batch", receipt);
            }
            return ToolResult.error("No post-edit snapshot", receipt);
        }).build());
        AtomicInteger turns = new AtomicInteger();
        ToolUseResult result = loop(registry, messages -> {
            int turn = turns.incrementAndGet();
            JSONObject args = target(1, "");
            if (turn == 1) return call("office_read", args);
            JSONObject entry = workspace(messages).getJSONObject(0);
            String state = entry.toJSONString();
            if (turn == 2) {
                check("full read includes all slides", entry.getJSONObject("document").getJSONArray("slides").size() == 2);
                args.put("slide", 1); return call("office_read", args);
            }
            if (turn == 3) {
                check("partition read invalidates full and other pages", !state.contains("FULL_") && state.contains("PART_1") && !state.contains("PART_0"));
                check("partition coverage is explicit", state.contains("PARTITION_ONLY") && !entry.getJSONObject("document").getBooleanValue("full"));
                check("partition retains page order and count", entry.getJSONObject("document").getIntValue("slideCount") == 2
                        && entry.getJSONObject("document").getJSONArray("slideOrder").size() == 2);
                args.put("slide", 0); return call("office_read", args);
            }
            if (turn == 4) {
                check("separate partitions never merge without a revision", state.contains("PART_0") && !state.contains("PART_1"));
                return call("office_edit", args);
            }
            if (turn == 5) {
                check("partial edit's full snapshot becomes current", state.contains("AFTER_EDIT_1") && !state.contains("PART_") && state.contains("FULL"));
                return call("office_edit", args);
            }
            if (turn == 6) {
                check("missing edit snapshot invalidates all editable references", state.contains("INVALIDATED") && !entry.containsKey("document"));
                return call("office_read", args);
            }
            if (turn == 7) {
                check("read restores valid complete state", state.contains("FULL_1") && state.contains("CURRENT"));
                return call("office_verify", args);
            }
            if (turn == 8) {
                check("failed verification still supplies fresh observed document", state.contains("VERIFIED_1") && !state.contains("FULL_1"));
                return call("office_verify", args);
            }
            check("successful verification refreshes canonical full document", state.contains("VERIFIED_1") && !state.contains("FULL_1"));
            check("verification snapshot is sent once, in its receipt", !rawWorkspace(messages).toJSONString().contains("VERIFIED_")
                    && JSON.toJSONString(messages.subList(0, messages.size() - 1)).contains("VERIFIED_1"));
            return LlmTurnResult.text("Done");
        }).run("Edit");
        check("partition and edit flow completes", result.success && result.toolCalls == 8);
    }

    private static void testDocumentIdentityAndRequestIsolation() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "read", args -> ToolResult.ok("Read", document(true, "V" + args.getIntValue("vid") + args.getString("path"), 0))).build());
        AtomicInteger turns = new AtomicInteger();
        ToolUseLoop loop = loop(registry, messages -> {
            int turn = turns.incrementAndGet();
            if (turn == 1) return call("office_read", target(1, ""));
            if (turn == 2) return call("office_read", target(1, "folder/"));
            if (turn == 3) return call("office_read", target(2, ""));
            if (turn == 4) check("identity uses vid, path and name", workspace(messages).size() == 3);
            else check("request-local documents do not leak on loop reuse", workspace(messages).isEmpty());
            return LlmTurnResult.text("Done");
        });
        loop.run("Read three documents");
        loop.run("New request");
    }

    private static void testCompactRepresentation() {
        JSONObject full = document(true, "A", 0);
        String original = full.toJSONString();
        JSONObject compact = com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(full);
        JSONObject shape = compact.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        check("uniform format folds repeated paragraphs", shape.containsKey("format") && !shape.containsKey("paragraphs"));
        check("compact data preserves tokens and identities", "A0".equals(shape.getString("expected")) && "shape0".equals(shape.getString("id")));
        check("compaction does not mutate reconciliation data", original.equals(full.toJSONString()));
        JSONObject first = full.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        first.getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs").add(JSON.parseObject("{\"text\":\"emphasis\",\"format\":{\"bold\":true}}"));
        compact = com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(full);
        shape = compact.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        check("mixed run formatting is retained", shape.containsKey("paragraphs") && shape.toJSONString().contains("emphasis"));
    }

    private static void testCompactSpreadsheetAndNumbering() {
        JSONObject source = cells("finance", "A1:B2", false, "PRESERVE_EXPECTED");
        JSONArray cells = source.getJSONArray("cells"); cells.clear();
        for (String address : new String[]{"A1","B1","A2","B2"}) cells.add(JSON.parseObject("{address:'" + address
                + "',value:12.5,valueType:'number',formula:'=1+11.5',mergedRange:null,expected:'" + address
                + "_TOKEN',format:{font:'Arial',size:11,numberFormat:'0.00%',numberFormatId:10,borders:{bottom:{style:'thin',color:'#123456'}}}}"));
        cells.getJSONObject(3).getJSONObject("format").put("bold",true); source.put("totalCells",4);
        String original = source.toJSONString();
        JSONObject compact = com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(source);
        check("spreadsheet repeated formats are interned without losing distinct styles", compact.getJSONArray("formats").size() == 2);
        for (int i=0; i<cells.size(); i++) {
            JSONObject restored = JSON.parseObject(JSON.toJSONString(compact.getJSONArray("cells").getJSONObject(i),
                    com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
            int reference = restored.getIntValue("formatRef"); restored.remove("formatRef");
            restored.put("format",compact.getJSONArray("formats").get(reference));
            check("cell format encoding lossless including formula and token " + i, cells.getJSONObject(i).equals(restored));
        }
        check("spreadsheet encoding preserves source audit data", original.equals(source.toJSONString()));
        JSONObject deck = document(true, "NUMBERED", 0);
        JSONObject shape = deck.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        JSONObject paragraph = shape.getJSONArray("paragraphs").getJSONObject(0);
        paragraph.put("numbering",JSON.parseObject("{scheme:'arabicPeriod',start:5}"));paragraph.put("level",0);
        compact = com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(deck);
        JSONObject result = compact.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        check("uniform PPT compaction retains numbering start and level", paragraph.getJSONObject("numbering").equals(result.getJSONObject("numbering"))
                && result.containsKey("level"));
        JSONObject nested = JSON.parseObject(paragraph.toJSONString());nested.put("index",1);nested.put("level",1);
        shape.getJSONArray("paragraphs").add(nested);
        compact = com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(deck);
        check("different PPT list levels cannot collapse into uniform text", compact.getJSONArray("slides").getJSONObject(0)
                .getJSONArray("shapes").getJSONObject(0).containsKey("paragraphs"));
    }

    private static JSONObject target(String filename) {
        JSONObject args = target(1, ""); args.put("name", filename); return args;
    }

    private static JSONObject word(String token) {
        JSONObject doc = new JSONObject(true);
        doc.put("elements", JSON.parseArray("[{index:0,type:'paragraph',id:'p0',text:'" + token + "'},"
                + "{index:1,type:'table',id:'t1',rows:[['A']],expected:'table-token'},"
                + "{index:2,type:'drawing',unsupported:true}]"));
        doc.put("header", "Header"); doc.put("footer", "Footer");
        return doc;
    }

    private static JSONObject cells(String id, String range, boolean truncated, String token) {
        JSONObject doc = new JSONObject(true);
        JSONObject sheet = new JSONObject(true); sheet.put("id", id); sheet.put("name", "Sheet " + id);
        doc.put("sheet", sheet); doc.put("sheets", Collections.singletonList(sheet));
        doc.put("range", range); doc.put("truncated", truncated); doc.put("totalCells", truncated ? 1001 : 1);
        JSONObject cell = new JSONObject(true); cell.put("address", range.split(":")[0]);
        cell.put("value", token); cell.put("expected", token);
        JSONArray cells = new JSONArray(); cells.add(cell); doc.put("cells", cells);
        if (!truncated) doc.put("rangeExpected", "range-" + token);
        return doc;
    }

    private static JSONObject current(TranscriptCompactor.OfficeWorkingSet set) {
        String context = set.modelContext();
        return context.isEmpty() ? null : JSON.parseArray(context.substring(context.indexOf('\n') + 1)).getJSONObject(0);
    }

    private static ToolResult receipt(JSONObject document, boolean success) {
        JSONObject data = new JSONObject(true);
        data.put("complete", success);
        if (document != null) data.put("document", document);
        return success ? ToolResult.ok("Receipt", data) : ToolResult.error("Partial or unverified", data);
    }

    private static void testFormatCoverage() {
        TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
        JSONObject args = target("report.DOCX"), doc = word("WORD_CURRENT");
        set.observe("office_read", args, ToolResult.ok("Read", doc));
        check("DOCX enumerated body is current without PPT full flag", "CURRENT".equals(current(set).getString("state"))
                && "FULL".equals(current(set).getString("coverage")) && !current(set).getJSONObject("document").containsKey("full"));
        check("DOCX unsupported elements retain positions", current(set).getJSONObject("document").getJSONArray("elements").size() == 3);
        set = new TranscriptCompactor.OfficeWorkingSet(); args = target("book.xlsx");
        set.observe("office_read", args, ToolResult.ok("Read", cells("stable-id", "B2", false, "B2_TOKEN")));
        JSONObject entry = current(set), partition = entry.getJSONObject("partition");
        check("unqualified XLSX read is never full workbook", "PARTITION_CURRENT".equals(entry.getString("state"))
                && "PARTITION_ONLY".equals(entry.getString("coverage")));
        check("XLSX coverage uses returned stable identity and range", "stable-id".equals(partition.getString("sheetId"))
                && "B2".equals(partition.getString("range")) && Boolean.FALSE.equals(partition.get("truncated")));
        args.put("sheet", "Request name"); args.put("sheetId", "old-request-id"); args.put("range", "Z99");
        set.observe("office_verify", args, receipt(cells("new-id", "C3:C1003", true, "TRUNCATED_TOKEN"), true));
        entry = current(set); partition = entry.getJSONObject("partition");
        check("XLSX verification coverage follows receipt rather than request", "new-id".equals(partition.getString("sheetId"))
                && "C3:C1003".equals(partition.getString("range")) && Boolean.TRUE.equals(partition.get("truncated")));
        check("truncated region preserves only returned cells as current", !entry.getJSONObject("document").toJSONString().contains("B2_TOKEN")
                && !entry.getJSONObject("document").containsKey("rangeExpected") && entry.getString("reason").contains("only returned items"));
        doc = cells("last-id", "D4", false, "LAST"); doc.put("full", true);
        set.observe("office_read", args, ToolResult.ok("Read", doc));
        check("even XLSX full=true cannot promote workbook coverage", "PARTITION_ONLY".equals(current(set).getString("coverage")));
        set = new TranscriptCompactor.OfficeWorkingSet(); args = target("deck.pptx"); args.put("slide", 0);
        set.observe("office_read", args, ToolResult.ok("Read", document(true, "FULL_RECEIPT", 0, 1)));
        check("PPT full is response contract not requested slide selector", "FULL".equals(current(set).getString("coverage")));
        args.remove("slide");
        set.observe("office_edit", args, receipt(document(false, "PARTIAL_RECEIPT", 1), true));
        check("partial PPT write receipt remains usable only for returned page", "PARTITION_CURRENT".equals(current(set).getString("state"))
                && current(set).getJSONObject("partition").getJSONArray("slides").getIntValue(0) == 1);
    }

    private static void testMalformedReadPreservesState() {
        String[] filenames = {"deck.pptx", "report.docx", "book.xlsx"};
        JSONObject[] valid = {document(true, "KEEP", 0), word("KEEP"), cells("s1", "A1", false, "KEEP")};
        for (int i = 0; i < filenames.length; i++) {
            TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
            JSONObject args = target(filenames[i]);
            set.observe("office_read", args, ToolResult.ok("Read", valid[i]));
            String before = set.modelContext();
            for (JSONObject malformed : new JSONObject[]{new JSONObject(), JSON.parseObject("{document:'bad'}"),
                    JSON.parseObject("{full:true,slides:'bad',elements:'bad',sheet:'bad',cells:'bad'}")}) {
                set.observe("office_read", args, ToolResult.ok("Malformed read", malformed));
                set.observe("office_verify", args, receipt(malformed, true));
            }
            set.observe("office_read", args, ToolResult.error("Read failed", valid[i]));
            set.observe("office_verify", args, receipt(null, false));
            check(filenames[i] + " failed/malformed reads and verification preserve known state", before.equals(set.modelContext()));
        }
        TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
        JSONObject args = target("deck.pptx"), ppt = document(true, "KEEP", 0);
        set.observe("office_read", args, ToolResult.ok("Read", ppt));
        ppt.remove("full");
        set.observe("office_edit", args, receipt(ppt, true));
        check("PPT missing full is not inferred from absent selectors", "INVALIDATED".equals(current(set).getString("state")));
        set = new TranscriptCompactor.OfficeWorkingSet(); args = target("report.docx");
        for (JSONObject bad : new JSONObject[]{JSON.parseObject("{elements:[{index:1,type:'paragraph'}]}"),
                JSON.parseObject("{elements:[{index:0,type:'paragraph'},{index:0,type:'table'}]}"),
                JSON.parseObject("{elements:[{index:0}]}"), JSON.parseObject("{elements:[],truncated:true}"),
                JSON.parseObject("{elements:[],full:false}")}) set.observe("office_read", args, ToolResult.ok("Read", bad));
        check("DOCX incomplete or explicitly partial element list is rejected", current(set) == null);
        set = new TranscriptCompactor.OfficeWorkingSet(); args = target("book.xlsx");
        JSONObject bad = cells("s1", "A1", false, "BAD"); bad.remove("truncated");
        set.observe("office_read", args, ToolResult.ok("Read", bad));
        bad = cells("s1", "A1", false, "BAD"); bad.getJSONObject("sheet").remove("id");
        set.observe("office_read", args, ToolResult.ok("Read", bad));
        bad = cells("s1", "A1", false, "BAD"); bad.put("totalCells", 10);
        set.observe("office_read", args, ToolResult.ok("Read", bad));
        check("XLSX missing identity, truncation or inconsistent count is rejected", current(set) == null);
        set.observe("office_read", target("unknown.bin"), ToolResult.ok("Read", word("UNKNOWN")));
        check("unknown format cannot manufacture current coverage", current(set) == null);
    }

    private static void testReceiptsAcrossFormats() {
        String[] filenames = {"deck.pptx", "report.docx", "book.xlsx"};
        JSONObject[] docs = {document(true, "FRESH", 0), word("FRESH"), cells("s1", "A1", false, "FRESH")};
        for (int i = 0; i < filenames.length; i++) {
            for (String tool : new String[]{"office_edit", "office_verify"}) {
                TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
                JSONObject args = target(filenames[i]);
                ToolResult failed = receipt(docs[i], false);
                failed.withVerification(JSON.parseObject("{status:'UNVERIFIED'}"));
                String original = JSON.toJSONString(failed.data);
                set.observe(tool, args, failed);
                String context = set.modelContext();
                check(tool + " " + filenames[i] + " failure with document refreshes references", current(set) != null
                        && !"INVALIDATED".equals(current(set).getString("state")) && context.contains("FRESH"));
                check("context serialization does not mutate " + tool + " " + filenames[i], original.equals(JSON.toJSONString(failed.data))
                        && context.equals(set.modelContext()));
                set.observe("office_edit", args, receipt(null, true));
                check("write acknowledgement alone invalidates " + filenames[i], "INVALIDATED".equals(current(set).getString("state"))
                        && !current(set).containsKey("document"));
                set.observe(tool, args, receipt(docs[i], true));
                check("fresh receipt restores invalidated " + filenames[i], current(set).getJSONObject("document") != null);
            }
        }
    }

    private static void testDocxAndXlsxLoop() {
        for (boolean spreadsheet : new boolean[]{false, true}) {
            String filename = spreadsheet ? "book.xlsx" : "report.docx";
            ToolRegistry registry = new ToolRegistry();
            AtomicInteger reads = new AtomicInteger(), turns = new AtomicInteger();
            registry.register(ToolDefinition.builder("office_read", "read", args -> {
                reads.incrementAndGet();
                return ToolResult.ok("Read", spreadsheet ? cells("s1", "B2", false, "BEFORE") : word("BEFORE"));
            }).build());
            registry.register(ToolDefinition.builder("office_edit", "edit", args -> receipt(
                    spreadsheet ? cells("s1", "B2", false, "AFTER") : word("AFTER"), false)).build());
            registry.register(ToolDefinition.builder("office_verify", "verify", args -> receipt(
                    spreadsheet ? cells("s1", "B2", false, "VERIFIED") : word("VERIFIED"), true)).build());
            ToolUseResult result = loop(registry, messages -> {
                int turn = turns.incrementAndGet();
                if (turn == 1) return call("office_read", target(filename));
                JSONObject entry = workspace(messages).getJSONObject(0);
                if (turn == 2) return call("office_edit", target(filename));
                if (turn == 3) {
                    check(filename + " loop keeps partial batch fresh document", entry.toJSONString().contains("AFTER")
                            && !entry.getJSONObject("document").toJSONString().contains("BEFORE") && !"INVALIDATED".equals(entry.getString("state")));
                    return call("office_verify", target(filename));
                }
                check(filename + " verify preserves format coverage", entry.toJSONString().contains("VERIFIED")
                        && (spreadsheet ? "PARTITION_ONLY" : "FULL").equals(entry.getString("coverage")));
                return LlmTurnResult.text("Done");
            }).run("Edit and verify");
            check(filename + " loop completes with one read", result.success && result.toolCalls == 3 && reads.get() == 1);
        }
    }

    private static void testPlanningAcrossSheets() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read", "read", args -> {
            JSONObject doc = cells(args.getString("sheet"), "A1", false, args.getString("sheet"));
            JSONObject cell = doc.getJSONArray("cells").getJSONObject(0);
            cell.put("expected", "SECRET_PRECONDITION_" + args.getString("sheet"));
            if ("Summary".equals(args.getString("sheet"))) cell.put("formula", "=Details!G11");
            return ToolResult.ok("Read", doc);
        }).build());
        registry.register(ToolDefinition.builder("office_edit", "edit", args -> ToolResult.error("Unknown write receipt")).build());
        AtomicInteger turns = new AtomicInteger();
        ToolUseResult result = loop(registry, messages -> {
            int turn = turns.incrementAndGet();
            JSONObject args = target("book.xlsx");
            if (turn <= 3) {
                args.put("sheet", new String[]{"Details", "Summary", "Notes"}[turn - 1]);
                return call("office_read", args);
            }
            JSONObject entry = workspace(messages).getJSONObject(0);
            if (turn == 4) {
                JSONObject observed = entry.getJSONObject("observedRegions");
                check("three-sheet plan retains both earlier real observations", observed.size() == 2
                        && observed.toJSONString().contains("Details!G11") && observed.toJSONString().contains("Details"));
                String inline = rawWorkspace(messages).getJSONObject(0).getJSONObject("observedRegions").toJSONString();
                check("earlier facts in the working set repeat no stale write preconditions", !inline.contains("expected")
                        && !inline.contains("rangeExpected") && !inline.contains("SECRET_PRECONDITION"));
                check("earlier regions are referenced, not repeated", inline.contains("[/OFFICE_OBSERVATION #1]")
                        && inline.contains("[/OFFICE_OBSERVATION #2]") && !inline.contains("Details!G11"));
                check("only last-read sheet is current", "Notes".equals(entry.getJSONObject("document").getJSONObject("sheet").getString("id")));
                args.put("sheet", "Summary"); return call("office_read", args);
            }
            if (turn == 5) {
                check("reread replaces old facts without duplicate current region", !entry.getJSONObject("observedRegions").containsKey("Summary:A1")
                        && entry.getJSONObject("observedRegions").containsKey("Notes:A1"));
                return call("office_edit", args);
            }
            check("unknown write clears all prior region observations", !entry.containsKey("observedRegions")
                    && "INVALIDATED".equals(entry.getString("state")));
            return LlmTurnResult.text("Done");
        }).run("Delete cancelled expenses and preserve the summary formula");
        check("cross-sheet planning loop uses four reads without cycling", result.toolCalls == 5);
        TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
        JSONObject args = target("book.xlsx");
        set.observe("office_read", args, ToolResult.ok("Read", cells("s1", "A1", false, "FIRST_REGION")));
        set.observe("office_read", args, ToolResult.ok("Read", cells("s1", "B2", false, "SECOND_REGION")));
        check("different regions of one sheet retain planning facts", current(set).getJSONObject("observedRegions")
                .getJSONObject("s1:A1").toJSONString().contains("FIRST_REGION"));
        for (int index = 3; index <= 9; index++)
            set.observe("office_read", args, ToolResult.ok("Read", cells("s1", "B" + index, false, "REGION_" + index)));
        check("historical observations remain bounded", current(set).getJSONObject("observedRegions").size() == 4
                && !current(set).getJSONObject("observedRegions").containsKey("s1:A1"));
        check("region eviction keeps the latest four receipts in chronological order", current(set).getJSONObject("observedRegions").keySet()
                .equals(new java.util.HashSet<>(java.util.Arrays.asList("s1:B5","s1:B6","s1:B7","s1:B8"))));
    }

    private static void testCrossSheetFormattingFacts() {
        TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
        JSONObject args = target("finance.xlsx");
        JSONObject detail = cells("Details", "A1", false, "DETAIL_WRITE_TOKEN");
        JSONObject cell = detail.getJSONArray("cells").getJSONObject(0);
        cell.put("value",12.5);
        cell.put("valueType", "number"); cell.put("mergedRange", "A1:H1");
        cell.put("format", JSON.parseObject("{numberFormat:'yyyy/m/d',numberFormatId:14,fill:'#ccccff',bold:true}"));
        detail.put("rows", JSON.parseArray("[{row:1,height:24,hidden:false,expected:'ROW_WRITE_TOKEN'}]"));
        detail.put("columns", JSON.parseArray("[{column:1,width:22,hidden:false,expected:'COLUMN_WRITE_TOKEN'}]"));
        detail.put("date1904", true);
        detail.put("pageSetup", JSON.parseObject("{paperSizeSpecified:false,orientation:'portrait',scale:100}"));
        detail.put("sheetFormat", JSON.parseObject("{nativeDefaultRowHeight:null,defaultRowCustomHeight:false}"));
        detail.put("deleteRows", JSON.parseObject("{row:1,count:1,expected:'DELETE_WRITE_TOKEN'}"));
        String original = detail.toJSONString();
        set.observe("office_read", args, ToolResult.ok("Read", detail));
        set.observe("office_read", args, ToolResult.ok("Read", cells("Summary", "B2", false, "SUMMARY_WRITE_TOKEN")));
        JSONObject facts = current(set).getJSONObject("observedRegions").getJSONObject("Details:A1");
        JSONObject priorCell = facts.getJSONArray("cells").getJSONObject(0);
        check("cross-sheet planning retains number type, date format and merge bounds", "number".equals(priorCell.getString("valueType"))
                && "A1:H1".equals(priorCell.getString("mergedRange")) && cell.getJSONObject("format").equals(priorCell.getJSONObject("format")));
        check("cross-sheet planning retains dimensions and print facts", facts.getJSONArray("rows") != null
                && facts.getJSONArray("columns") != null && facts.getJSONObject("pageSetup") != null && facts.getBooleanValue("date1904"));
        check("prior formatting facts exclude every write token and capability", !facts.toJSONString().contains("WRITE_TOKEN")
                && !facts.toJSONString().contains("expected") && !facts.containsKey("deleteRows") && !facts.containsKey("capabilities"));
        check("retaining planning facts does not mutate audit source", original.equals(detail.toJSONString()));
        ToolResult verified = receipt(detail, true);
        ((JSONObject) verified.data).put("verification", JSON.parseObject("{status:'VERIFIED',scope:'OBSERVED_RANGE',sheet:'Details',range:'A1'}"));
        set.observe("office_verify", args, verified);
        set.observe("office_read", args, ToolResult.ok("Read", cells("Summary", "B2", false, "CURRENT_SUMMARY")));
        facts = current(set).getJSONObject("observedRegions").getJSONObject("Details:A1");
        check("prior successful verification retains exact scope as historical evidence", facts.getJSONObject("verificationAtObservation") != null
                && "A1".equals(facts.getJSONObject("verificationAtObservation").getString("range")));
        check("current observation is ordered after prior verification without promoting its coverage",
                current(set).getLongValue("observationSequence") > facts.getLongValue("observationSequence")
                && "PARTITION_ONLY".equals(current(set).getString("coverage")));
        set.observe("office_edit", args, receipt(cells("Details", "A1", false, "AFTER_WRITE"), true));
        check("successful edit also clears prior region verification", !current(set).containsKey("observedRegions")
                && !current(set).containsKey("verificationAtObservation"));
        set.observe("office_read", args, ToolResult.ok("Read", cells("Summary", "B2", false, "CURRENT_SUMMARY")));
        ToolResult uncertain = ToolResult.error("Unknown write outcome");
        set.observe("office_edit", args, uncertain);
        check("unknown edit removes all prior facts and verification", !current(set).containsKey("observedRegions")
                && !current(set).containsKey("verificationAtObservation"));
        for (int i=0;i<6;i++) {
            JSONObject large = cells("Details", "B"+(i+1), false, "TOKEN");
            large.getJSONArray("cells").getJSONObject(0).put("value", String.join("", Collections.nCopies(24000, "X")));
            set.observe("office_read",args,ToolResult.ok("Read",large));
        }
        JSONObject regions = current(set).getJSONObject("observedRegions");
        check("retained formatting facts keep the existing 64K bound", regions != null && regions.toJSONString().length() <= 64000
                && regions.size() <= 4);
    }

    private static void testBeforeEditFacts() {
        for (boolean success : new boolean[]{true, false}) {
            TranscriptCompactor.OfficeWorkingSet set = new TranscriptCompactor.OfficeWorkingSet();
            JSONObject args = target("book.xlsx");
            JSONObject before = cells("Details", "D4", false, "OLD_WRITE_TOKEN");
            JSONObject cell = before.getJSONArray("cells").getJSONObject(0);
            cell.put("value",12);cell.put("text","12");cell.put("formula",null);cell.put("mergedRange",null);
            cell.put("textRuns",JSON.parseArray("[{text:'001',bold:true,color:'#FF0000'}]"));
            String source = JSON.toJSONString(before,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
            set.observe("office_read", args, ToolResult.ok("Read", before));
            JSONObject budget=cells("Summary","B3",false,"BUDGET_TOKEN");
            budget.getJSONArray("cells").getJSONObject(0).put("value",972.68);
            budget.getJSONArray("cells").getJSONObject(0).put("text","972.68");
            set.observe("office_read", args, ToolResult.ok("Read", budget));
            JSONObject after = cells("Details", "D4", false, "NEW_WRITE_TOKEN");
            after.getJSONArray("cells").getJSONObject(0).put("value",15);
            set.observe("office_edit", args, success ? receipt(after,true) : ToolResult.error("Unknown write outcome"));
            JSONObject entry = current(set), history = entry.getJSONObject("beforeEditRegions");
            check("first write retains baseline across sheets "+success,history!=null&&history.size()==2);
            if(history==null)continue;
            JSONObject old=history.getJSONObject("Details:D4").getJSONArray("cells").getJSONObject(0);
            check("baseline retains old value, explicit nulls and rich text "+success,old.getIntValue("value")==12
                    &&old.containsKey("formula")&&old.get("formula")==null&&old.containsKey("mergedRange")
                    &&old.getJSONArray("textRuns").getJSONObject(0).getBooleanValue("bold"));
            check("historical baseline never supplies write tokens "+success,!history.toJSONString().contains("TOKEN")&&!history.toJSONString().contains("expected"));
            check("current state still invalidates prior references "+success,!entry.containsKey("observedRegions")
                    && (success ? entry.getJSONObject("document").toJSONString().contains("NEW_WRITE_TOKEN") : !entry.containsKey("document")));
            String retained=JSON.toJSONString(history,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
            set.observe("office_read",args,ToolResult.ok("Read",cells("Summary","B3",false,"AFTER_BUDGET")));
            set.observe("office_edit",args,receipt(after,true));
            check("later reads and writes cannot overwrite first baseline "+success,retained.equals(JSON.toJSONString(current(set).get("beforeEditRegions"),com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
            check("baseline does not mutate audit data "+success,source.equals(JSON.toJSONString(before,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
            check("baseline clearly marked historical "+success,current(set).getString("beforeEditRegionsScope").contains("not current"));
        }
        TranscriptCompactor.OfficeWorkingSet set=new TranscriptCompactor.OfficeWorkingSet();JSONObject args=target("book.xlsx");
        set.observe("office_edit",args,ToolResult.error("Unknown write"));
        set.observe("office_read",args,ToolResult.ok("Read",cells("s1","A1",false,"AFTER_UNKNOWN")));
        set.observe("office_edit",args,ToolResult.error("Unknown write"));
        check("missing original baseline is not filled with post-write facts",current(set).getJSONObject("beforeEditRegions").isEmpty());
        set=new TranscriptCompactor.OfficeWorkingSet();
        for(int i=0;i<6;i++) {
            JSONObject doc=cells("s1","A"+(i+1),false,"TOKEN");
            doc.getJSONArray("cells").getJSONObject(0).put("value",String.join("",Collections.nCopies(24000,"X")));
            set.observe("office_read",args,ToolResult.ok("Read",doc));
        }
        set.observe("office_edit",args,ToolResult.error("Unknown write"));
        JSONObject baseline=current(set).getJSONObject("beforeEditRegions");
        check("baseline keeps existing observation capacity bound",baseline.size()<=4&&JSON.toJSONString(baseline,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue).length()<=64000);
    }

    private static void testOfficePrompt() {
        for (boolean nativeTools : new boolean[]{false, true}) {
            String prompt = com.DocSystem.agent.tool.ToolPromptBuilder.buildSystemPrompt(Collections.emptyList(), nativeTools);
            check("Office prompt gives capabilities and batching guidance " + nativeTools, prompt.contains("document.capabilities")
                    && prompt.contains("Batch compatible operations") && prompt.contains("preconditions remain valid"));
            check("Office prompt uses receipts and precise partition reads " + nativeTools, prompt.contains("latest observed state")
                    && prompt.contains("without a redundant read") && prompt.contains("exact XLSX region") && prompt.contains("rangeExpected"));
        }
    }

    private static void testPersistenceExplanationReachesModel() {
        for (boolean nativeCalls : new boolean[]{false,true}) {
            JSONObject data = JSON.parseObject("{source:'COLLABORATIVE_SNAPSHOT',repositoryUpdated:false,saveAcknowledged:true,verification:{status:'VERIFIED',unverified:[],excludedProperties:['单元格边框和表格背景'],coverageMeaning:'Observed scope only'}}");
            data.put("document", document(true, "PERSISTENCE_DOCUMENT", 0));
            com.DocSystem.agent.office.OfficeCoEditService service = new com.DocSystem.agent.office.OfficeCoEditService(null, "") {
                @Override public JSONObject verifyDocument(String username, String chat, com.DocSystem.agent.client.DocSysClient client, JSONObject args) {
                    JSONObject result = new JSONObject(); result.put("success",true);result.put("data",data);return result;
                }
            };
            ToolRegistry registry = new ToolRegistry();
            registry.registerAll(com.DocSystem.agent.tool.OfficeToolFactory.createTools("alice","chat",null,service,"/DocSystem"));
            AtomicInteger turns = new AtomicInteger();
            ToolUseResult result = loop(registry, messages -> {
                if (turns.incrementAndGet()==1) {
                    if (nativeCalls) return call("office_verify",target(1,""));
                    return LlmTurnResult.text("<tool_call>{\"name\":\"office_verify\",\"arguments\":"+target(1,"").toJSONString()+"}</tool_call>");
                }
                String feedback = JSON.toJSONString(messages.subList(0,messages.size()-1));
                check("actual tool persistence explanation reaches model "+nativeCalls, feedback.contains("仓库导出文件尚未更新")
                        && feedback.contains("协作结束后系统自动导出"));
                check("scope exclusions reach model even when nothing is unresolved "+nativeCalls,
                        feedback.contains("本次核验不覆盖：单元格边框和表格背景") && feedback.contains("unverified为空不表示覆盖所有属性"));
                JSONObject verification = workspace(messages).getJSONObject(0).getJSONObject("verificationAtObservation");
                check("working set keeps verification exclusions "+nativeCalls,
                        verification.getJSONArray("excludedProperties").contains("单元格边框和表格背景")
                        && "Observed scope only".equals(verification.getString("coverageMeaning")));
                check("explained receipt carries its document once "+nativeCalls, feedback.contains("PERSISTENCE_DOCUMENT")
                        && !rawWorkspace(messages).toJSONString().contains("PERSISTENCE_DOCUMENT")
                        && workspace(messages).toJSONString().contains("PERSISTENCE_DOCUMENT"));
                return LlmTurnResult.text("Collaborative changes saved; repository export pending");
            }).run("Verify save state");
            check("persistence feedback loop completes "+nativeCalls,result.success);
        }
    }

    private static void testFeedbackDoesNotMutateAuditResult() {
        for (String tool : new String[]{"office_edit", "office_verify"}) {
            for (boolean success : new boolean[]{false, true}) {
                for (boolean nativeCalls : new boolean[]{false, true}) {
                    ToolResult original = receipt(document(true, "AUDIT_DOCUMENT", 0), success);
                    String before = JSON.toJSONString(original.data);
                    ToolResult[] audited = new ToolResult[1];
                    AtomicInteger turns = new AtomicInteger();
                    ToolRegistry registry = new ToolRegistry();
                    registry.register(ToolDefinition.builder(tool, "receipt", args -> original).build());
                    ToolUseLoop loop = loop(registry, messages -> {
                        if (turns.incrementAndGet() == 1) {
                            if (nativeCalls) return call(tool, target(1, ""));
                            return LlmTurnResult.text("<tool_call>{\"name\":\"" + tool + "\",\"arguments\":"
                                    + target(1, "").toJSONString() + "}</tool_call>");
                        }
                        check("audit reference preserved " + tool + "/" + success + "/" + nativeCalls,
                                audited[0] == original && before.equals(JSON.toJSONString(audited[0].data)));
                        check("receipt document is sent once, in its own feedback " + tool + "/" + success + "/" + nativeCalls,
                                workspace(messages).toJSONString().contains("AUDIT_DOCUMENT")
                                && !rawWorkspace(messages).toJSONString().contains("AUDIT_DOCUMENT")
                                && JSON.toJSONString(messages.subList(0, messages.size() - 1)).contains("AUDIT_DOCUMENT"));
                        return LlmTurnResult.text("Done");
                    });
                    loop.setStepAuditSink((turn, invocation, result, duration) -> audited[0] = result);
                    ToolUseResult result = loop.run("Inspect receipt");
                    check("source receipt unchanged after loop " + tool + "/" + success + "/" + nativeCalls,
                            result.success && before.equals(JSON.toJSONString(original.data)));
                }
            }
        }
    }
}
