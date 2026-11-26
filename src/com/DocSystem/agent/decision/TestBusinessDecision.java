package com.DocSystem.agent.decision;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.orchestrator.ToolUseLoop;
import com.DocSystem.agent.orchestrator.ToolUseResult;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.tool.DocSysToolFactory;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TestBusinessDecision {
    private static final String A = "青禾项目按计划放行，审批限额十八万元。";
    private static final String B = "青禾项目暂缓放行，审批限额十二万元。";
    private static final String ANSWER = "按项目办裁定：暂缓放行，审批限额十二万元。";
    private static final Pattern EVIDENCE = Pattern.compile("\\[BUSINESS_DECISION_EVIDENCE (read|search)\\] ([0-9a-f-]{36})");
    private static final JSONObject FILE = json("{vid:1,path:'青禾/',name:'周会材料.docx'}");
    private static final JSONObject WORD = json("{elements:[{index:0,type:'paragraph',id:'title',text:'正式周会'},"
            + "{index:1,type:'paragraph',id:'release',text:'验收放行：尚未填报'},"
            + "{index:2,type:'paragraph',id:'cap',text:'审批限额：尚未填报'},"
            + "{index:3,type:'paragraph',id:'contact',text:'联系人：赵晴'}]}");

    public static void main(String[] args) {
        negativeEvidenceAndMissing();
        writeScopes();
        runJourney();
        System.out.println("TestBusinessDecision: evidence, missing references, pending/answered state, Office scopes and authorization passed");
    }

    private static void negativeEvidenceAndMissing() {
        FakeSessions sessions = new FakeSessions();
        DecisionService service = new DecisionService(sessions);
        DecisionContext context = new DecisionContext(service, "chat", "alice", "first");
        ToolDefinition ask = context.tool();
        check(!ask.isWrite && !ask.needsConfirm, "Question is not a write approval");
        ToolRegistry reg = new ToolRegistry(); reg.register(ask);
        String search = id(context.observe(tool("search_files", json("{query:'青禾 后续裁定'}")), ToolResult.ok("没有命中")));
        String failed = context.observe(tool("get_doc", source("审批乙.txt")), ToolResult.error("permission denied"));
        check(failed.isEmpty(), "Failed reads cannot be cited");
        String empty = context.observe(tool("get_doc", source("无正文.zip")), ToolResult.ok("文件（无正文可读）：target"));
        check(empty.isEmpty(), "A metadata-only response is not a read receipt");
        DocSysClient repository = new DocSysClient("http://127.0.0.1") {
            @Override public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) {
                return json("{status:'ok',data:{docText:'ABCDEF'}}");
            }
        };
        ToolRegistry reads = new ToolRegistry(); reads.register(DocSysToolFactory.getDoc(repository));
        JSONObject file = source("审批甲.txt"); file.put("offset", 2); file.put("maxChars", 2);
        ToolResult page = reads.execute("get_doc", file);
        check("CD".equals(page.repositoryExcerpt) && !JSON.toJSONString(page).contains("repositoryExcerpt"), "Only the observed text page is eligible");
        String read = id(context.observe(tool("get_doc", file), page));
        JSONObject req = request("missing", cite(search, null), cite(read, "ABC"));
        check(!reg.execute(DecisionContext.ASK, req).success, "Unobserved text does not pass");
        req.put("evidence", array(cite(search, null), cite("invented", "CD")));
        check(!reg.execute(DecisionContext.ASK, req).success, "Invented receipt does not pass");
        req.put("evidence", array(cite(search, null), cite(read, "CD")));
        req.put("reason", "conflict");
        check(!reg.execute(DecisionContext.ASK, req).success, "Search hit cannot substitute for reading a second source");
        ToolResult secondPage = ToolResult.ok("Second page of the same source"); secondPage.repositoryExcerpt = "EF";
        String repeatedFile = id(context.observe(tool("get_doc", file), secondPage));
        req.put("evidence", array(cite(search, null), cite(read, "CD"), cite(repeatedFile, "EF")));
        check(!reg.execute(DecisionContext.ASK, req).success, "Multiple pages of one file do not satisfy two-source conflict");
        req.put("reason", "missing"); req.put("evidence", array(cite(search, null))); req.remove("missing");
        check(!reg.execute(DecisionContext.ASK, req).success, "Missing reason must record the missing fact");
        req.put("missing", array("缺少有权人签发的放行结论"));
        req.put("targets", array(merge(FILE, json("{kind:'paragraph',paragraph:1}"))));
        check(!reg.execute(DecisionContext.ASK, req).success, "Unobserved local selector cannot become a lock");
        req.put("targets", new JSONArray());
        check(reg.execute(DecisionContext.ASK, req).success, "Successful search with an explicit gap can open a missing-evidence card");
        check(service.list("chat", "alice").size() == 1, "Invalid proposals were not persisted");
    }

    private static void writeScopes() {
        JSONObject book = json("{vid:1,path:'青禾/',name:'周会.xlsx',kind:'range',sheetId:'s7',range:'B4:C4'}");
        JSONObject sheet = json("{sheet:{id:'s7',name:'清单'},sheets:[{id:'s7',name:'清单'}],range:'A1:E8'}");
        JSONObject range = DecisionTargets.observedTarget(book, sheet);
        check(overlap(range, book, "{op:'set_cell_value',sheet:'清单',cell:'B4'}", sheet), "XLSX sheet-name cell alias");
        check(overlap(range, book, "{op:'set_range_values',sheetId:'s7',range:'C4:E5'}", sheet), "XLSX range intersection");
        check(overlap(range, book, "{op:'delete_rows',sheetId:'s7',row:3,count:1}", sheet), "XLSX row deletion shifts locked cells");
        check(!overlap(range, book, "{op:'set_cell_value',sheet:'清单',cell:'B5'}", sheet), "Unrelated XLSX row can continue");
        check(!overlap(range, book, "{op:'clear_range',sheetId:'other',range:'B4:C4'}", sheet), "Unrelated XLSX sheet can continue");

        JSONObject deck = json("{vid:1,path:'青禾/',name:'周会.pptx',kind:'shape',slideId:'s25',shapeId:'status'}");
        JSONObject slides = json("{slides:[{id:'s25',index:0,shapes:[{id:'status'},{id:'contact'}]}]}");
        JSONObject shape = DecisionTargets.observedTarget(deck, slides);
        check(overlap(shape, deck, "{op:'set_shape_text',slide:4,shapeId:'status'}", slides), "PPTX stable shape after reorder");
        check(overlap(shape, deck, "{op:'delete_slide',slideId:'s25'}", slides), "PPTX cannot remove dependent shape via slide deletion");
        check(!overlap(shape, deck, "{op:'set_shape_text',slide:0,shapeId:'contact'}", slides), "Unrelated PPTX shape can continue");

        JSONObject table = json("{elements:[{index:3,type:'table',id:'tbl',rows:[['项目','状态'],['青禾','待定']]}]}");
        JSONObject cell = DecisionTargets.observedTarget(merge(FILE, json("{kind:'table_cell',table:3,row:1,col:1}")), table);
        check(overlap(cell, FILE, "{op:'set_table_cell_text',table:3,row:1,col:1}", table), "DOCX table cell is held");
        check(!overlap(cell, FILE, "{op:'set_table_cell_text',table:3,row:1,col:0}", table), "DOCX other table cell can continue");
    }

    private static void runJourney() {
        FakeSessions sessions = new FakeSessions();
        DecisionService service = new DecisionService(sessions);
        DecisionContext decisions = new DecisionContext(service, "chat", "alice", "first");
        ToolRegistry reg = new ToolRegistry(); reg.register(decisions.tool()); reg.setWriteDependencyCheck(decisions::blockWrite);
        AtomicInteger confirmations = new AtomicInteger(), writes = new AtomicInteger(), turns = new AtomicInteger();
        reg.setConfirmGate((tool, args) -> { confirmations.incrementAndGet(); return true; });
        reg.register(ToolDefinition.builder("search_files", "Search", args -> ToolResult.ok("未找到后续裁定，已有两个审批件" )).build());
        reg.register(ToolDefinition.builder("get_doc", "Read", args -> {
            String quote = args.getString("name").contains("甲") ? A : B;
            ToolResult result = ToolResult.ok(quote); result.repositoryExcerpt = quote; return result;
        }).build());
        reg.register(ToolDefinition.builder("office_read", "Inspect Office", args -> ToolResult.ok("Live Word", WORD)).build());
        reg.register(ToolDefinition.builder("office_edit", "Edit", args -> {
            writes.incrementAndGet(); return ToolResult.ok("Contact updated");
        }).isWrite(true).needsConfirm(true).build());
        final String[] decisionId = {null};
        ToolUseLoop loop = new ToolUseLoop((ToolUseLoop.LlmCaller) messages -> {
            String transcript = messages.toString();
            switch (turns.getAndIncrement()) {
                case 0: return call("search_files", json("{query:'青禾 后续裁定'}"));
                case 1: return call("get_doc", source("审批甲.txt"));
                case 2: return call("get_doc", source("审批乙.txt"));
                case 3: return call("office_read", FILE);
                case 4:
                    Matcher m = EVIDENCE.matcher(transcript);
                    JSONArray citations = new JSONArray(); int reads = 0;
                    while (m.find()) citations.add(cite(m.group(2), "read".equals(m.group(1)) ? (reads++ == 0 ? A : B) : null));
                    check(citations.size() == 3, "All three evidence IDs reached the model");
                    JSONObject ask = request("conflict"); ask.put("evidence", citations);
                    ask.put("targets", array(merge(FILE, json("{kind:'paragraph',paragraph:1}")),
                            merge(FILE, json("{kind:'paragraph',paragraph:2}"))));
                    return call(DecisionContext.ASK, ask);
                case 5:
                    JSONObject card = service.list("chat", "alice").getJSONObject(0);
                    decisionId[0] = card.getString("decisionId");
                    check(transcript.contains(decisionId[0]) && transcript.contains("继续与这项决策无关"), "Nonblocking prompt reaches next model turn");
                    return call("office_edit", edit(1, 3));
                case 6:
                    check(writes.get() == 0 && confirmations.get() == 0 && transcript.contains("整批未执行"), "Dependent batch never reached confirmation");
                    check(transcript.contains("[OFFICE_WORKING_SET]") && !transcript.contains("INVALIDATED"), "Pre-execution hold preserves live references");
                    service.answer("chat", "alice", decisionId[0], ANSWER);
                    check(decisions.blockWrite("office_edit", edit(2)) != null && !decisions.modelContext().contains(ANSWER), "An in-flight answer must not unlock the current segment");
                    return call("office_edit", edit(3));
                default: return "已更新联系人，放行和审批限额等待裁定。";
            }
        }, reg, false);
        loop.setDecisionContext(decisions);
        ToolUseResult result = loop.run("我是项目秘书林悦。请更新青禾周会的放行结论、审批限额，联系人改成宋竹。");
        check(result.success && result.pendingDecisionIds.contains(decisionId[0]), "Partial state is represented by durable IDs");
        check(writes.get() == 1 && confirmations.get() == 1, "Only the independent contact was written");
        DecisionService refreshed = new DecisionService(sessions);
        JSONObject saved = refreshed.list("chat", "alice").getJSONObject(0);
        check(saved.getJSONArray("evidence").size() == 3 && ANSWER.equals(saved.getString("answer")), "Refresh retains sources and answer");
        check(saved.equals(refreshed.answer("chat", "alice", decisionId[0], ANSWER)), "Same answer is idempotent");
        try { refreshed.answer("chat", "alice", decisionId[0], "改答案"); throw new AssertionError("Answer overwritten"); }
        catch (IllegalStateException expected) { }
        try { refreshed.list("chat", "bob"); throw new AssertionError("Cross-user read"); }
        catch (SecurityException expected) { }
        try { refreshed.answer("other-chat", "alice", decisionId[0], ANSWER); throw new AssertionError("Cross-session answer"); }
        catch (IllegalArgumentException expected) { }
        sessions.run("next", "first");
        DecisionContext resumed = new DecisionContext(refreshed, "chat", "alice", "next");
        check(resumed.pendingIds().isEmpty() && resumed.modelContext().contains(ANSWER), "Explicit continuation sees the saved answer");
        reg.setWriteDependencyCheck(resumed::blockWrite);
        reg.setConfirmGate((tool, args) -> false);
        check(reg.execute("office_edit", edit(2)).rejectedByUser && writes.get() == 1, "Business answer never grants write approval");
        sessions.run("unrelated", "unrelated");
        DecisionContext ordinary = new DecisionContext(refreshed, "chat", "alice", "unrelated");
        check(ordinary.modelContext().isEmpty() && ordinary.pendingIds().isEmpty(), "New wording task does not inherit unrelated decisions");
    }

    private static boolean overlap(JSONObject target, JSONObject file, String operation, JSONObject live) {
        check(target != null, "Observed target was accepted");
        return DecisionTargets.overlaps(target, "office_edit", merge(DecisionTargets.locator(file),
                value("ops", array(json(operation)))), live);
    }
    private static JSONObject edit(int... indexes) {
        JSONArray ops = new JSONArray();
        for (int index : indexes) ops.add(json("{op:'set_paragraph_text',paragraph:" + index + ",text:'新内容'}"));
        return merge(FILE, value("ops", ops));
    }
    private static JSONObject request(String reason, Object... evidence) {
        return merge(json("{question:'请裁定周会材料中的放行结论和审批限额',impact:'正式周会材料作为付款依据',"
                + "missing:['未找到后续裁定'],targets:[]}"), merge(value("reason", reason), value("evidence", array(evidence))));
    }
    private static JSONObject cite(String id, String quote) {
        JSONObject result = value("evidenceId", id);
        if (quote != null) result.put("quote", quote);
        return result;
    }
    private static JSONObject source(String filename) { return merge(json("{vid:1,path:'青禾/'}"), value("name", filename)); }
    private static String id(String annotated) { return annotated.substring(annotated.lastIndexOf(' ') + 1); }
    private static ToolCall tool(String name, JSONObject args) { return new ToolCall(null, name, args, null); }
    private static String call(String name, JSONObject args) {
        return "<tool_call>" + merge(value("name", name), value("arguments", args)).toJSONString() + "</tool_call>";
    }
    private static JSONObject json(String text) { return JSON.parseObject(text); }
    private static JSONObject value(String key, Object val) { JSONObject obj = new JSONObject(); obj.put(key, val); return obj; }
    private static JSONObject merge(JSONObject first, JSONObject second) {
        JSONObject copy = new JSONObject(true); copy.putAll(first); copy.putAll(second); return copy;
    }
    private static JSONArray array(Object... values) { return new JSONArray(new java.util.ArrayList<Object>(Arrays.asList(values))); }
    private static void check(boolean ok, String description) { if (!ok) throw new AssertionError(description); }

    private static final class FakeSessions extends SessionService {
        private final Map<String, String> rows = new LinkedHashMap<>();
        FakeSessions() { rows.put("other-chat", "{}"); run("first", "first"); }
        void run(String id, String taskId) { putMetaJson("chat", "agentRun", merge(value("id", id), value("decisionTaskId", taskId))); }
        @Override public SessionEntity findBySessionId(String sessionId) {
            if (!rows.containsKey(sessionId)) return null;
            SessionEntity session = new SessionEntity(sessionId, "alice", null); session.setMetadata(rows.get(sessionId)); return session;
        }
        @Override public synchronized boolean putMetaJson(String sid, String key, Object value) {
            JSONObject metadata = json(rows.getOrDefault(sid, "{}"));
            metadata.put(key, value); rows.put(sid, metadata.toJSONString()); return true;
        }
    }
}
