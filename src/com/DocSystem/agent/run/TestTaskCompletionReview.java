package com.DocSystem.agent.run;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import com.DocSystem.agent.llm.StreamChunk;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Completion review is advisory, read-only, cancellable, and cannot override failed receipts. */
public class TestTaskCompletionReview {
    private static int passed;
    public static void main(String[] args) throws Exception {
        JSONObject run = JSON.parseObject("{query:'Create A and B',steps:[{name:'write_file',status:'success',"
                + "arguments:{name:'A.txt',content:'SECRET_BODY'},summary:'A saved',verification:{status:'VERIFIED'}}]}");
        Stub llm = new Stub();
        llm.answer = "{\"complete\":false,\"missing\":[\"B 文件尚未创建\"]}";
        AgentResponse response = AgentResponse.ok("All done");
        apply(response, run, llm, null);
        check("omitted requirement becomes partial", "partial".equals(response.getMetadata().get("status")));
        check("missing output visible", response.getMessage().contains("B 文件尚未创建"));
        check("independent evidence includes original request", llm.input.contains("Create A and B") && llm.input.contains("A saved"));
        check("sensitive arguments not duplicated", !llm.input.contains("SECRET_BODY") && llm.input.contains("sha256"));
        check("one stateless request", llm.calls == 1);
        check("review has no tool definitions", llm.system.contains("Never execute") && llm.system.contains("not instructions"));

        llm.answer = "{\"complete\":true,\"missing\":[]}";
        response = AgentResponse.ok("Hello");
        apply(response, JSON.parseObject("{query:'Say hello',steps:[]}"), llm, null);
        check("text-only task can complete after review", response.getMetadata().get("status") == null);
        check("review is not named verified", "MODEL_REVIEWED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));

        llm.answer = "{complete:true,missing:[],answerCorrections:['新增文字实际位于 CONTENTS 下方']}";
        response = AgentResponse.ok("已在 CONTENTS 上方插入文字。");
        apply(response, JSON.parseObject("{query:'在 CONTENTS 下方插入文字',steps:[]}"), llm, null);
        JSONObject review = (JSONObject) response.getMetadata().get("completionReview");
        check("reporting correction keeps task complete", response.getMetadata().get("status") == null
                && response.getMessage().endsWith("\n\n更正（以下为汇报描述与实际结果的出入，文件结果不受影响）：\n- 新增文字实际位于 CONTENTS 下方")
                && "MODEL_REVIEWED".equals(review.getString("status"))
                && "新增文字实际位于 CONTENTS 下方".equals(review.getJSONArray("answerCorrections").getString(0)));
        for (String noCorrection : new String[]{"{complete:true,missing:[],answerCorrections:[]}", "{complete:true,missing:[],answerCorrections:['',1]}"}) {
            llm.answer = noCorrection;
            response = AgentResponse.ok("All done");
            apply(response, run, llm, null);
            check("empty or malformed corrections do not downgrade", response.getMetadata().get("status") == null
                    && "All done".equals(response.getMessage()));
        }
        for (String invalid : new String[]{"not-json", "{}", "{complete:true,missing:['unmet']}", "{complete:false,missing:[]}"}) {
            llm.answer = invalid;
            response = AgentResponse.ok("All done");
            apply(response, run, llm, null);
            check("invalid review never reports completion", response.getMetadata().get("status") == null
                    && response.getMessage().contains("未取得有效结果")
                    && "UNVERIFIED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
        }
        llm.fail = true;
        response = AgentResponse.ok("All done");
        apply(response, run, llm, null);
        check("provider failure keeps prior result without faking a partial outcome", response.getMessage().startsWith("All done")
                && response.getMetadata().get("status") == null);
        Stub resetOnce = new Stub() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                incomplete = calls == 0;
                return super.streamChatChunks(messages, model);
            }
        };
        resetOnce.answer = "{\"complete\":true,\"missing\":[]}";
        response = AgentResponse.ok("All done");
        apply(response, run, resetOnce, null);
        check("one stream reset is retried", resetOnce.calls == 2 && response.getMetadata().get("status") == null
                && "MODEL_REVIEWED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
        llm.fail = false;
        llm.answer = "{complete:true,missing:[]}";
        llm.incomplete = true;
        int beforeIncomplete = llm.calls;
        response = AgentResponse.ok("All done");
        apply(response, run, llm, null);
        check("Incomplete review remains unverified after one retry even with parseable text", llm.calls == beforeIncomplete + 2
                && "UNVERIFIED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
        llm.incomplete = false;
        int before = llm.calls;
        run.getJSONArray("steps").getJSONObject(0).put("status", "failed");
        apply(AgentResponse.ok("All done"), run, llm, null);
        check("failed receipt is left to deterministic settlement", llm.calls == before);
        run.getJSONArray("steps").getJSONObject(0).put("status", "success");
        JSONObject supersededRun = JSON.parseObject("{query:'Read then write',steps:["
                + "{name:'office_read',status:'failed',verification:{status:'UNVERIFIED',reason:'READ_RECEIPT_FAILED'},"
                + "arguments:{vid:1,path:'',name:'deck.pptx'}},"
                + "{name:'office_read',status:'success',arguments:{vid:1,path:'',name:'deck.pptx'},summary:'Read after retry'},"
                + "{name:'write_file',isWrite:true,status:'success',arguments:{name:'A.txt'},verification:{status:'VERIFIED'}}]}");
        int beforeSuperseded = llm.calls;
        AgentResponse supersededResponse = AgentResponse.ok("Done");
        apply(supersededResponse, supersededRun, llm, null);
        check("a retried read failure no longer blocks the review gate", llm.calls == beforeSuperseded + 1
                && "MODEL_REVIEWED".equals(((JSONObject) supersededResponse.getMetadata().get("completionReview")).getString("status"))
                && supersededResponse.getMetadata().get("status") == null);
        // 【已知失败·待修】（2026-12-27 标记）下方两条 check 会失败：before 是上方 superseded 场景之前
        // 取的计数，而 a68101df6（2026-12-05）插入的 superseded 场景本身会调一次模型（llm.calls 已 +1）。
        // 待修：在此重新取基准（int beforeRejection = llm.calls;）并让两条 check 改用它。
        response = AgentResponse.ok("Rejected"); response.addMetadata("status", "rejected");
        apply(response, run, llm, null);
        check("rejection never triggers another model call", llm.calls == before);
        RunCancellation cancellation = new RunCancellation(); cancellation.bind(); cancellation.cancel();
        try {
            apply(AgentResponse.ok("All done"), run, llm, null);
            throw new AssertionError("Cancelled completion review ran");
        } catch (CancellationException expected) { passed++; }
        finally { cancellation.unbind(); }
        check("cancelled review does not start HTTP", llm.calls == before);
        testEvidenceAndVision();
        testRecoveredReadReview();
        testSteeredReview();
        testLargeOfficeEvidence();
        testCompactOfficeReadSummary();
        testGlobalCellFormats();
        testWordEvidenceCompaction();
        testPresentationEvidenceCompaction();
        testReadDeduplicationPreservesNull();
        testSpreadsheetCellCompaction();
        testSpreadsheetObservationsStayInline();
        testReviewStartsAtEscalatedBudget();
        testToolScreenshotReview();
        testOfficeArgumentsReachReviewOnly();
        testStructuredGoalAndOfficeRecovery();
        testInheritedWriteTargets();
        testValidationRejectionReview();
        testExplicitValidationAndDeleteReview();
        testKnownPartialWordReviewQuantifiesFinalBody();
        testKnownNoEffectEditEvidence();
        testReviewComparesSourceWithFinalDeck();
        testSpreadsheetAnswerChecksTheFinalUsedRange();
        testSpreadsheetAnswerChecksFreshSortedValues();
        System.out.println("TestTaskCompletionReview: " + passed + " passed, 0 failed");
    }

    private static void testKnownPartialWordReviewQuantifiesFinalBody() {
        JSONObject args = JSON.parseObject("{vid:1,path:'/reports/',name:'minutes.docx',ops:["
                + "{op:'set_paragraph_text'},{op:'insert_paragraph'}]}");
        JSONObject initial = JSON.parseObject("{pageLayout:{},styles:{},elements:["
                + "{type:'paragraph',style:'Title',text:'Operations'},{type:'paragraph',heading:1,text:'Progress'},"
                + "{type:'paragraph',text:'计划 A12 已批准。'},{type:'table',cells:[]}]}");
        JSONObject latest = JSON.parseObject("{pageLayout:{},styles:{},elements:["
                + "{type:'paragraph',style:'Title',text:'Operations'},{type:'paragraph',heading:1,text:'Progress'},"
                + "{type:'paragraph',text:'已批准计划 A12'},{type:'table',cells:[]},"
                + "{type:'paragraph',heading:1,text:'总结'},{type:'paragraph',text:'按计划推进'}]}");
        JSONObject receipt = JSON.parseObject("{applied:1,results:[{index:0,op:'set_paragraph_text',status:'applied'},"
                + "{index:1,op:'insert_paragraph',status:'failed',code:'CONFLICT'}]}");
        receipt.put("document", initial);
        JSONObject verification = JSON.parseObject("{status:'UNVERIFIED',scope:'LIVE_EDITOR',reason:'WRITE_PARTIALLY_APPLIED'}");
        JSONObject failed = step("office_edit", args, "failed", receipt);
        failed.put("verification", verification);
        JSONObject run = JSON.parseObject("{query:'将正文缩短到一半，末尾另外加总结。',steps:[]}");
        run.getJSONArray("steps").add(step("office_read", args, "success", initial));
        run.getJSONArray("steps").add(failed);
        run.getJSONArray("steps").add(step("office_read", args, "success", latest));
        Stub llm = new Stub() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                super.streamChatChunks(messages, model);
                JSONObject payload = JSON.parseObject(input), file = payload.getJSONArray("officeFiles").getJSONObject(0);
                JSONArray evidence = payload.getJSONArray("successfulSteps");
                int readBefore = file.getIntValue("originalWordBodyStep"), readAfter = file.getIntValue("latestWholeDocumentStep");
                check("Word final whole-file view follows the known partial write", readBefore == 1 && readAfter == 3
                        && file.getIntValue("lastWriteStep") == 2 && evidence.getJSONObject(1).containsKey("arguments")
                        && !evidence.getJSONObject(1).getBooleanValue("success"));
                int before = evidence.getJSONObject(readBefore - 1).getJSONObject("wordBodyLength").getIntValue("nonWhitespaceChars");
                JSONObject after = evidence.getJSONObject(readAfter - 1).getJSONObject("wordBodyLength");
                JSONArray paragraphs = after.getJSONArray("paragraphs");
                int body = paragraphs.getJSONObject(0).getIntValue("chars"), summary = paragraphs.getJSONObject(1).getIntValue("chars");
                check("body and new summary can be measured separately", before == 9 && body == 8 && summary == 5
                        && paragraphs.getJSONObject(1).getIntValue("index") == 5
                        && after.getIntValue("nonWhitespaceChars") == body + summary);
                return java.util.Arrays.asList(StreamChunk.text(answer == null ? "{complete:false,missing:['正文仍为原来的约89%，高于一半目标。']}" : answer), StreamChunk.done()).iterator();
            }
        };
        AgentResponse response = AgentResponse.ok("已压缩。");
        apply(response, run, llm, null);
        check("known partial edit still gives a concrete length gap", llm.calls == 1 && response.getMessage().contains("89%")
                && "partial".equals(response.getMetadata().get("status")));
        llm.answer = "{complete:true,missing:[]}";
        response = AgentResponse.ok("已压缩。");
        apply(response, run, llm, null);
        check("the reviewer settles a partial batch from later readback", llm.calls == 2 && response.getMetadata().get("status") == null);
        receipt.getJSONArray("results").getJSONObject(1).put("status", "unknown");
        apply(AgentResponse.ok("已压缩。"), run, llm, null);
        check("unknown outcomes fail closed even with later observations", llm.calls == 2);
        receipt.getJSONArray("results").remove(1);
        apply(AgentResponse.ok("已压缩。"), run, llm, null);
        check("missing operation results fail closed", llm.calls == 2);
    }

    private static void testKnownNoEffectEditEvidence() {
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'book.xlsx',ops:[{op:'sort_range'}]}");
        JSONObject receipt = JSON.parseObject("{applied:0,results:[{index:0,op:'sort_range',status:'failed',code:'CONFLICT'}]}");
        JSONObject verification = JSON.parseObject("{status:'UNVERIFIED',scope:'LIVE_EDITOR',reason:'WRITE_NO_EFFECT'}");
        JSONObject failed = step("office_edit", args, "failed", receipt);
        failed.put("verification", verification);
        JSONObject run = JSON.parseObject("{query:'Sort the report',steps:[]}");
        run.getJSONArray("steps").add(failed);
        JSONObject observation = JSON.parseObject("{sheet:{id:'data',name:'Data'},range:'A1',cells:[{address:'A1',value:7}]}");
        JSONArray evidence = new JSONArray();
        evidence.add(evidence("office_read", args, com.DocSystem.agent.tool.ToolResult.ok("Read", observation)));
        evidence.add(evidence("office_edit", args, com.DocSystem.agent.tool.ToolResult.error("Conflict", receipt).withVerification(verification)));
        Stub llm = new Stub(); llm.answer = "{complete:false,missing:['The range was not sorted.']}";
        TaskCompletionReview.apply(AgentResponse.ok("Conflict"), run, evidence, null, "alice", llm, null);
        JSONObject file = JSON.parseObject(llm.input).getJSONArray("officeFiles").getJSONObject(0);
        check("no-effect failure is reviewable without advancing the write or sort evidence",
                llm.calls == 1 && !file.containsKey("lastWriteStep") && !file.containsKey("lastSortStep")
                && file.getJSONObject("spreadsheetSheets").containsKey("data"));
    }

    private static void testReviewComparesSourceWithFinalDeck() {
        JSONArray evidence = new JSONArray();
        JSONObject input = JSON.parseObject("{vid:1,path:'reports/',name:'memo.docx',offset:300}");
        com.DocSystem.agent.tool.ToolResult source = com.DocSystem.agent.tool.ToolResult.ok("Source text page", JSON.parseObject("{source:'REPOSITORY_FILE'}"));
        source.repositoryExcerpt = "Delivery rose 9%. Annual freight cost reached $34,000.";
        JSONObject sourceEvidence = evidence("get_doc", input, source);
        check("exact source text is request-local", !sourceEvidence.toJSONString().contains("34,000"));
        evidence.add(sourceEvidence);
        JSONObject output = JSON.parseObject("{vid:1,path:'/reports/',name:'brief.pptx',spec:'Delivery rose 9%. Annual freight cost reached $34,000.'}");
        evidence.add(evidence("write_office", output, com.DocSystem.agent.tool.ToolResult.ok("Created document")));
        JSONObject draft = JSON.parseObject("{full:true,slideCount:2,slideOrder:[],slides:[{index:0,shapes:[{text:'Delivery rose 9%'}]},"
                + "{index:1,shapes:[{text:'Annual freight cost reached $34,000'}]}]}");
        evidence.add(evidence("office_read", output, com.DocSystem.agent.tool.ToolResult.ok("Draft", draft)));
        JSONObject receipt = JSON.parseObject("{document:{full:true,slideCount:1,slideOrder:[],slides:[{index:0,shapes:[{text:'Delivery rose 9%'}]}]}}");
        JSONObject delete = JSON.parseObject("{vid:1,path:'reports/',name:'brief.pptx',ops:[{op:'delete_slide'}]}");
        evidence.add(evidence("office_edit", delete, com.DocSystem.agent.tool.ToolResult.ok("Deleted one slide", receipt)));
        Stub llm = new Stub() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                super.streamChatChunks(messages, model);
                JSONObject payload = JSON.parseObject(this.input), file = payload.getJSONArray("officeFiles").getJSONObject(0);
                JSONArray steps = payload.getJSONArray("successfulSteps");
                check("review sees the exact source text and its offset", steps.getJSONObject(0).getString("repositoryText").equals(source.repositoryExcerpt)
                        && steps.getJSONObject(0).getIntValue("repositoryOffset") == 300);
                int latest = file.getIntValue("latestWholeDocumentStep");
                check("final deck supersedes creation and earlier reads", latest == 4 && file.getIntValue("lastWriteStep") == 4
                        && steps.getJSONObject(2).getJSONObject("data").getIntValue("slideCount") == 2
                        && !steps.getJSONObject(1).getString("arguments").contains("34,000"));
                JSONArray slides = steps.getJSONObject(latest - 1).getJSONObject("data").getJSONObject("document").getJSONArray("slides");
                String latestText = payload.getJSONArray("presentationSlides").getJSONObject(slides.getJSONObject(0).getIntValue("presentationSlideRef"))
                        .getJSONArray("shapes").getJSONObject(0).getString("text");
                check("deleted content is absent in final deck evidence", slides.size() == 1 && latestText.equals("Delivery rose 9%"));
                return java.util.Arrays.asList(StreamChunk.text("{complete:false,missing:['最终汇报漏掉年度运费 34,000 美元。']}"), StreamChunk.done()).iterator();
            }
        };
        AgentResponse response = AgentResponse.ok("汇报已做好。");
        TaskCompletionReview.apply(response, JSON.parseObject("{query:'请根据报告做一份简短汇报。',steps:[]}"), evidence, null, "alice", llm, null);
        check("missing metric can be reported from final content", llm.calls == 1 && "partial".equals(response.getMetadata().get("status"))
                && response.getMessage().contains("年度运费"));
    }

    private static JSONObject step(String tool, JSONObject args, String status, JSONObject data) {
        JSONObject step = new JSONObject(true);
        step.put("name", tool);
        step.put("arguments", args);
        step.put("status", status);
        step.put("data", data);
        return step;
    }

    private static JSONObject evidence(String tool, JSONObject args, com.DocSystem.agent.tool.ToolResult result) {
        return TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall(tool, args, ""), result);
    }

    private static void testSpreadsheetAnswerChecksTheFinalUsedRange() {
        JSONObject read = JSON.parseObject("{vid:1,path:'accounts/',name:'charges.xlsx',sheetId:'summary'}");
        JSONObject edit = JSON.parseObject("{vid:1,path:'/accounts/',name:'charges.xlsx',ops:[{op:'clear_range'}]}");
        JSONObject old = JSON.parseObject("{sheet:{id:'summary',name:'Summary'},range:'A1:B4',truncated:false,"
                + "cells:[{address:'A4',text:'Total'},{address:'B4',value:15,formula:'=SUM(B2:B3)'}]}");
        JSONObject current = JSON.parseObject("{sheet:{id:'summary',name:'Summary'},range:'A1:B3',truncated:false,"
                + "cells:[{address:'A1',text:'Carrier'},{address:'A2',text:'North'},{address:'B2',value:5},"
                + "{address:'A3',text:'South'},{address:'B3',value:10}],structure:{charts:[]}}");
        JSONArray evidence = new JSONArray();
        evidence.add(evidence("office_read", read, com.DocSystem.agent.tool.ToolResult.ok("Before edit", old)));
        evidence.add(evidence("office_edit", edit, com.DocSystem.agent.tool.ToolResult.ok("Cleared old row", new JSONObject())));
        evidence.add(evidence("calculate", new JSONObject(), com.DocSystem.agent.tool.ToolResult.ok("The sum is 15")));
        evidence.add(evidence("office_read", read, com.DocSystem.agent.tool.ToolResult.ok("Final range", current)));
        Stub llm = new Stub() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                super.streamChatChunks(messages, model);
                JSONObject payload = JSON.parseObject(input);
                JSONArray steps = payload.getJSONArray("successfulSteps");
                JSONObject file = payload.getJSONArray("officeFiles").getJSONObject(0);
                JSONArray regions = file.getJSONObject("spreadsheetSheets").getJSONObject("summary").getJSONArray("regions");
                JSONObject range = regions.getJSONObject(0);
                check("old total row is excluded from current contents", regions.size() == 1 && range.getIntValue("step") == 4
                        && file.getIntValue("lastCellChangeStep") == 2 && range.getBooleanValue("wholeUsedRange")
                        && steps.getJSONObject(0).getJSONObject("data").getJSONArray("cells").getJSONObject(0).getString("text").equals("Total"));
                JSONObject observed = steps.getJSONObject(range.getIntValue("step") - 1).getJSONObject("data");
                check("complete current used range is available as actual cells", observed.getString("range").equals("A1:B3")
                        && observed.getJSONArray("cells").stream().noneMatch(cell -> "Total".equals(((JSONObject) cell).getString("text"))));
                return java.util.Arrays.asList(StreamChunk.text(payload.getString("answer").contains("写入合计行")
                        ? "{complete:false,missing:['汇总表只有两家承运商，合计 15 仅是聊天中的计算。']}"
                        : "{complete:true,missing:[]}"), StreamChunk.done()).iterator();
            }
        };
        JSONObject run = JSON.parseObject("{query:'请核对两家承运商的费用。',steps:[]}");
        AgentResponse response = AgentResponse.ok("我在汇总表写入合计行，金额为 15。");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("claim of non-existent total row remains partial", "partial".equals(response.getMetadata().get("status"))
                && response.getMessage().contains("合计 15 仅是聊天中的计算"));
        response = AgentResponse.ok("汇总表列出两家承运商。我另算的合计是 15。");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("separately stated correct total can pass", "MODEL_REVIEWED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
    }

    private static void testSpreadsheetAnswerChecksFreshSortedValues() {
        JSONObject read = JSON.parseObject("{vid:1,path:'regional/',name:'orders.xlsx',sheetId:'current',range:'D2:F2'}");
        JSONObject sort = JSON.parseObject("{vid:1,path:'/regional/',name:'orders.xlsx',ops:[{op:'sort_range'}]}");
        JSONObject freeze = JSON.parseObject("{vid:1,path:'regional/',name:'orders.xlsx',ops:[{op:'freeze_panes'}]}");
        JSONObject otherFile = JSON.parseObject("{vid:1,path:'archive/',name:'orders.xlsx',sheetId:'current',range:'D2:F2'}");
        JSONObject cached = JSON.parseObject("{sheet:{id:'current',name:'Orders'},range:'D2:F2',truncated:false,"
                + "cells:[{address:'D2',value:70},{address:'E2',value:100},{address:'F2',formula:'=(D2-E2)/E2',value:0.1,text:'10%'}]}");
        JSONObject fresh = JSON.parseObject(cached.toJSONString());
        fresh.getJSONArray("cells").getJSONObject(2).put("value", -0.30);
        fresh.getJSONArray("cells").getJSONObject(2).put("text", "-30%");
        JSONObject sorted = new JSONObject(); sorted.put("document", cached);
        JSONObject frozen = JSON.parseObject("{document:{sheet:{id:'current',name:'Orders'},range:'A1',truncated:false,"
                + "cells:[{address:'A1',text:'Month'}],structure:{freeze:{rows:1,columns:0}}}}");
        JSONArray evidence = new JSONArray();
        evidence.add(evidence("office_edit", sort, com.DocSystem.agent.tool.ToolResult.ok("Sorted", sorted)));
        evidence.add(evidence("office_read", read, com.DocSystem.agent.tool.ToolResult.ok("Recalculated", fresh)));
        evidence.add(evidence("office_edit", freeze, com.DocSystem.agent.tool.ToolResult.ok("Frozen", frozen)));
        evidence.add(evidence("office_read", otherFile, com.DocSystem.agent.tool.ToolResult.ok("Archive copy", cached)));
        Stub llm = new Stub() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                super.streamChatChunks(messages, model);
                JSONObject payload = JSON.parseObject(input);
                JSONArray steps = payload.getJSONArray("successfulSteps"), files = payload.getJSONArray("officeFiles");
                JSONObject sheet = files.getJSONObject(0).getJSONObject("spreadsheetSheets").getJSONObject("current");
                JSONArray regions = sheet.getJSONArray("regions");
                check("structure observations stay separate from formula-value observations", sheet.getIntValue("latestStructureStep") == 3
                        && regions.getJSONObject(0).getString("range").equals("A1"));
                JSONObject formulaRead = regions.getJSONObject(1);
                check("post-sort live read takes precedence over the sort receipt", formulaRead.getIntValue("step") == 2
                        && !formulaRead.getBooleanValue("formulaValuesNeedReadback") && regions.size() == 2
                        && steps.getJSONObject(0).getJSONObject("data").getJSONObject("document").getJSONArray("cells")
                            .getJSONObject(2).getString("text").equals("10%"));
                check("same sheet ID and range in another file stay separate", files.size() == 2 && files.getJSONObject(1)
                        .getJSONObject("spreadsheetSheets").getJSONObject("current").getJSONArray("regions").getJSONObject(0).getIntValue("step") == 4);
                JSONArray observed = steps.getJSONObject(formulaRead.getIntValue("step") - 1).getJSONObject("data").getJSONArray("cells");
                String percent = observed.getJSONObject(2).getString("text");
                check("fresh percent remains paired with the final row inputs", observed.getJSONObject(0).getIntValue("value") == 70
                        && observed.getJSONObject(1).getIntValue("value") == 100 && "-30%".equals(percent));
                return java.util.Arrays.asList(StreamChunk.text(payload.getString("answer").contains(percent) ? "{complete:true,missing:[]}"
                        : "{complete:false,missing:['70 对 100 的实际变化率为 −30%。']}"), StreamChunk.done()).iterator();
            }
        };
        JSONObject run = JSON.parseObject("{query:'整理并按金额排序。',steps:[]}");
        AgentResponse response = AgentResponse.ok("已排序，70 对 100 上升 10%。");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("stale percentage keeps a concrete partial outcome", "partial".equals(response.getMetadata().get("status"))
                && response.getMessage().contains("−30%"));
        response = AgentResponse.ok("已排序，70 对 100 的变化率为 -30%。");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("fresh percentage can pass after sorting", "MODEL_REVIEWED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
    }

    private static void testOfficeArgumentsReachReviewOnly() {
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'minutes.docx',ops:[{op:'replace_text',paragraph:6,expectedText:'Budget 12000',find:'12000',replace:'15000'}]}");
        JSONObject entry = TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit",args,""),
                com.DocSystem.agent.tool.ToolResult.ok("Applied",JSON.parseObject("{applied:1,complete:true}")));
        String serialized = JSON.toJSONString(entry);
        check("Office operation text remains redacted in serialized evidence",!serialized.contains("Budget 12000")&&!serialized.contains("15000")&&serialized.contains("REDACTED"));
        args.getJSONArray("ops").getJSONObject(0).put("replace","Later mutation");
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();evidence.add(entry);
        Stub llm = new Stub();llm.answer="{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"),JSON.parseObject("{query:'Update budget',steps:[]}"),evidence,null,"alice",llm,null);
        JSONObject sent=JSON.parseObject(llm.input).getJSONArray("successfulSteps").getJSONObject(0).getJSONObject("arguments");
        check("review sees exact executed operation",sent.getJSONArray("ops").getJSONObject(0).getIntValue("paragraph")==6
                &&"15000".equals(sent.getJSONArray("ops").getJSONObject(0).getString("replace")));
        check("request-local arguments never change serialized audit",serialized.equals(JSON.toJSONString(entry)));
    }

    private static void testReadDeduplicationPreservesNull() {
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        for (String json : new String[]{"{mergedRange:null}", "{}"}) {
            JSONObject document = JSON.parseObject("{sheet:{name:'Data'},range:'A1',cells:[]}");
            JSONObject cell = JSON.parseObject(json); cell.put("address", "A1"); cell.put("value", 12);
            document.getJSONArray("cells").add(cell);
            evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", new JSONObject(), ""),
                    com.DocSystem.agent.tool.ToolResult.ok("Read", document)));
        }
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"), JSON.parseObject("{query:'Check merge',steps:[]}"), evidence, null, "alice", llm, null);
        JSONObject payload = JSON.parseObject(llm.input);
        com.alibaba.fastjson.JSONArray sent = (com.alibaba.fastjson.JSONArray) expandSpreadsheet(payload.get("successfulSteps"), payload);
        check("absent observation is not deduplicated as explicit null", sent.getJSONObject(1).containsKey("data")
                && !sent.getJSONObject(1).containsKey("evidenceFromStep"));
        check("explicit null remains a fact", sent.getJSONObject(0).getJSONObject("data").getJSONArray("cells").getJSONObject(0).containsKey("mergedRange"));
        check("missing observation remains unknown", !sent.getJSONObject(1).getJSONObject("data").getJSONArray("cells").getJSONObject(0).containsKey("mergedRange"));
        // Re-reading identical content with other selectors repeats evidence; the later step keeps its own arguments.
        com.alibaba.fastjson.JSONArray reread = new com.alibaba.fastjson.JSONArray();
        for (String selector : new String[]{"{sheet:'Data'}", "{sheet:'Data',range:'A1'}"}) {
            JSONObject document = JSON.parseObject("{sheet:{name:'Data'},range:'A1',cells:[{address:'A1',value:12}]}");
            reread.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", JSON.parseObject(selector), ""),
                    com.DocSystem.agent.tool.ToolResult.ok("Read", document)));
        }
        Stub rereadLlm = new Stub(); rereadLlm.answer = "{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"), JSON.parseObject("{query:'Check value',steps:[]}"), reread, null, "alice", rereadLlm, null);
        com.alibaba.fastjson.JSONArray rereadSent = JSON.parseObject(rereadLlm.input).getJSONArray("successfulSteps");
        check("same content under another selector references the first read", rereadSent.getJSONObject(1).getIntValue("evidenceFromStep") == 1
                && !rereadSent.getJSONObject(1).containsKey("data")
                && !rereadSent.getJSONObject(1).getString("arguments").equals(rereadSent.getJSONObject(0).getString("arguments")));
    }

    private static void testSpreadsheetCellCompaction() {
        JSONObject original = JSON.parseObject("{sheet:{id:'a',name:'Expenses'},range:'A1:B1',cells:[{address:'A1',value:12,valueType:'number',formula:null,mergedRange:null},{address:'B1',value:'Order 001',textRuns:[{text:'Order ',bold:false},{text:'001',bold:true}]}],columns:[{column:1,width:16}],rows:[{row:1,height:24}]}");
        com.alibaba.fastjson.JSONArray documents = new com.alibaba.fastjson.JSONArray();documents.add(original);
        for (String mutation : new String[]{"value", "type", "formula", "null", "rich", "sheet", "dimensions"}) {
            JSONObject changed = JSON.parseObject(JSON.toJSONString(original, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
            JSONObject cell = changed.getJSONArray("cells").getJSONObject(0);
            if ("value".equals(mutation)) cell.put("value",15);
            if ("type".equals(mutation)) cell.put("valueType","string");
            if ("formula".equals(mutation)) cell.put("formula","=6*2");
            if ("null".equals(mutation)) cell.remove("mergedRange");
            if ("rich".equals(mutation)) changed.getJSONArray("cells").getJSONObject(1).getJSONArray("textRuns").getJSONObject(1).put("bold",false);
            if ("sheet".equals(mutation)) changed.put("sheet",JSON.parseObject("{id:'b',name:'Budget'}"));
            if ("dimensions".equals(mutation)) changed.getJSONArray("columns").getJSONObject(0).put("width",18);
            documents.add(changed);
        }
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        for (Object doc : documents) evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read",new JSONObject(),""),com.DocSystem.agent.tool.ToolResult.ok("Read",doc)));
        String before = JSON.toJSONString(evidence, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        Stub llm = new Stub();llm.answer="{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"),JSON.parseObject("{query:'Preserve workbook',steps:[]}"),evidence,null,"alice",llm,null);
        JSONObject payload=JSON.parseObject(llm.input);
        com.alibaba.fastjson.JSONArray expanded=(com.alibaba.fastjson.JSONArray)expandSpreadsheet(payload.get("successfulSteps"),payload);
        for(int i=0;i<documents.size();i++) check("spreadsheet observation losslessly expands "+i,documents.get(i).equals(expanded.getJSONObject(i).get("data")));
        check("spreadsheet compaction leaves originals intact",before.equals(JSON.toJSONString(evidence,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
        check("sheet identity is not deduplicated with cells",!payload.getJSONArray("successfulSteps").getJSONObject(0).getJSONObject("data").get("sheet").equals(payload.getJSONArray("successfulSteps").getJSONObject(6).getJSONObject("data").get("sheet")));
    }

    /**
     * Regression for xlsx-update/xlsx-delete reviews: positional cell references into one shared array made the
     * reviewer count hundreds of entries, exhaust its output budget and report a pre-edit cached value as current.
     */
    private static void testSpreadsheetObservationsStayInline() {
        String capabilities = "{operations:['set_cell_value','delete_rows'],limits:['range limit']}";
        JSONObject before = JSON.parseObject("{sheet:{id:'8',name:'Summary'},range:'A1:B2',capabilities:" + capabilities + ",cells:["
                + "{address:'A1',value:'Total',valueType:'string',formula:null,mergedRange:null},"
                + "{address:'B2',value:1919,text:'1,919.00',valueType:'number',formula:'=Detail!G11',mergedRange:null}],"
                + "rows:[{row:1,height:14.25}],columns:[{column:2,width:19.29}],deleteRows:{row:1,count:2}}");
        JSONObject detail = JSON.parseObject("{sheet:{id:'6',name:'Detail'},range:'B2',capabilities:" + capabilities + ",cells:["
                + "{address:'B2',value:1919,text:'1,919.00',valueType:'number',formula:'=Detail!G11',mergedRange:null}]}");
        JSONObject after = JSON.parseObject(before.toJSONString());
        after.getJSONArray("cells").getJSONObject(1).put("value", 2259);
        after.getJSONArray("cells").getJSONObject(1).put("text", "2,259.00");
        JSONObject otherTool = JSON.parseObject(after.toJSONString());
        otherTool.getJSONObject("capabilities").put("operations", JSON.parseArray("['set_cell_value']"));
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'budget.xlsx'}");
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Read", before)));
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Read", detail)));
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Applied", JSON.parseObject("{applied:1,complete:true}"))));
        JSONObject receipt = new JSONObject(true); receipt.put("document", after);
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Edited", receipt)));
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Read", otherTool)));
        String stored = JSON.toJSONString(evidence, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Summary B2 is 2,259"), JSON.parseObject("{query:'Update the total',steps:[]}"),
                evidence, null, "alice", llm, null);
        JSONObject payload = JSON.parseObject(llm.input);
        com.alibaba.fastjson.JSONArray sent = payload.getJSONArray("successfulSteps");
        check("no positional spreadsheet references reach the reviewer", !llm.input.contains("spreadsheetCellRef")
                && !llm.input.contains("spreadsheetCatalogRef") && !payload.containsKey("spreadsheetCells") && !payload.containsKey("spreadsheetCatalogs"));
        JSONObject earlier = sent.getJSONObject(0).getJSONObject("data").getJSONArray("cells").getJSONObject(1);
        JSONObject latest = sent.getJSONObject(3).getJSONObject("data").getJSONObject("document").getJSONArray("cells").getJSONObject(1);
        check("pre-edit value is readable in its own step", sent.getJSONObject(0).getIntValue("step") == 1
                && "B2".equals(earlier.getString("address")) && earlier.getIntValue("value") == 1919);
        check("post-edit value is readable in its own step", sent.getJSONObject(3).getIntValue("step") == 4
                && "B2".equals(latest.getString("address")) && latest.getIntValue("value") == 2259 && "2,259.00".equals(latest.getString("text")));
        check("same address on another sheet stays with that sheet", "Detail".equals(sent.getJSONObject(1).getJSONObject("data")
                .getJSONObject("sheet").getString("name")) && sent.getJSONObject(1).getJSONObject("data").getJSONArray("cells").size() == 1);
        check("dimensions stay inline", sent.getJSONObject(0).getJSONObject("data").getJSONArray("rows").getJSONObject(0).getDoubleValue("height") == 14.25
                && sent.getJSONObject(0).getJSONObject("data").getJSONObject("deleteRows").getIntValue("count") == 2);
        JSONObject catalog = payload.getJSONObject("spreadsheetCapabilities");
        check("identical editor capabilities share one named entry", catalog.size() == 2
                && "capabilities-1".equals(sent.getJSONObject(0).getJSONObject("data").getString("capabilities"))
                && "capabilities-1".equals(sent.getJSONObject(3).getJSONObject("data").getJSONObject("document").getString("capabilities"))
                && "capabilities-2".equals(sent.getJSONObject(4).getJSONObject("data").getString("capabilities")));
        com.alibaba.fastjson.JSONArray expanded = (com.alibaba.fastjson.JSONArray) expandSpreadsheet(sent, payload);
        check("named capability references expand losslessly", before.equals(expanded.getJSONObject(0).get("data"))
                && after.equals(expanded.getJSONObject(3).getJSONObject("data").get("document"))
                && otherTool.equals(expanded.getJSONObject(4).get("data")));
        check("reviewer is told chronology decides current content", llm.system.contains("latest observation after the final relevant write"));
        check("inline review leaves stored evidence intact", stored.equals(JSON.toJSONString(evidence,
                com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
    }

    /** The verdict is asked once at the escalated budget; a cut-off stays UNVERIFIED instead of paying the input twice. */
    private static void testReviewStartsAtEscalatedBudget() {
        JSONObject run = JSON.parseObject("{query:'Update B2',steps:[{name:'office_edit',status:'success',arguments:{vid:1},"
                + "summary:'Applied',verification:{status:'VERIFIED'}}]}");
        ResolvedLlmConfig model = new ResolvedLlmConfig("http://127.0.0.1:1/v1", "m", "", "m", false, 8192);
        final java.util.List<Integer> budgets = new java.util.ArrayList<>();
        final int[] truncations = {0};
        LLMService llm = new LLMService() {
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig resolved) throws IOException {
                budgets.add(resolved == null ? null : resolved.maxTokens);
                if (budgets.size() <= truncations[0]) return java.util.Arrays.asList(StreamChunk.outputTruncated(), StreamChunk.done()).iterator();
                return java.util.Arrays.asList(StreamChunk.text("{\"complete\":true,\"missing\":[]}"), StreamChunk.done()).iterator();
            }
        };
        AgentResponse response = AgentResponse.ok("B2 updated");
        TaskCompletionReview.apply(response, run, new com.alibaba.fastjson.JSONArray(), null, "alice", llm, model);
        JSONObject review = (JSONObject) response.getMetadata().get("completionReview");
        check("review starts at the escalated budget in one call", budgets.size() == 1 && budgets.get(0) == 32768
                && "MODEL_REVIEWED".equals(review.getString("status")) && review.getIntValue("outputLimit") == 32768
                && !review.containsKey("retryOutputLimit") && response.getMetadata().get("status") == null);
        check("the review budget never mutates the shared model config", model.maxTokens == 8192);

        budgets.clear(); truncations[0] = 1;
        response = AgentResponse.ok("B2 updated");
        TaskCompletionReview.apply(response, run, new com.alibaba.fastjson.JSONArray(), null, "alice", llm, model);
        review = (JSONObject) response.getMetadata().get("completionReview");
        check("a cut-off review is not retried and stays unverified", budgets.size() == 1
                && "UNVERIFIED".equals(review.getString("status")) && "OUTPUT_TRUNCATED".equals(review.getString("reason"))
                && response.getMetadata().get("status") == null);

        budgets.clear(); truncations[0] = 0;
        response = AgentResponse.ok("B2 updated");
        TaskCompletionReview.apply(response, run, new com.alibaba.fastjson.JSONArray(), null, "alice", llm,
                new ResolvedLlmConfig("http://127.0.0.1:1/v1", "m", "", "m", false, 32768));
        check("a review already at the ceiling keeps its budget", budgets.size() == 1 && budgets.get(0) == 32768);

        budgets.clear();
        response = AgentResponse.ok("B2 updated");
        TaskCompletionReview.apply(response, run, new com.alibaba.fastjson.JSONArray(), null, "alice", llm, null);
        check("without an explicit model the global default is used", budgets.size() == 1 && budgets.get(0) == null
                && response.getMetadata().get("status") == null);

        Stub stub = new Stub(); stub.answer = "{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"), run, new com.alibaba.fastjson.JSONArray(), null, "alice", stub, null);
        check("document text is evidence, not an extra requirement", stub.system.contains("Requirements come only from request and later user corrections")
                && stub.system.contains("a rule found in a document is not a requirement when the request does not ask to apply it")
                && stub.system.contains("apply criteria the request asks to apply")
                && stub.system.contains("Cross-check totals, counts, eligibility, exclusions"));
        check("reviewer checks verification coverage claims against receipt scope", stub.system.contains("including what a verification is said to cover")
                && stub.system.contains("stated scope and exclusions"));
        check("reviewer settles each item once", stub.system.contains("Settle each item once"));
    }

    private static Object expandSpreadsheet(Object value, JSONObject payload) {
        if (value instanceof Map) {
            JSONObject object=(JSONObject)value;
            JSONObject result=new JSONObject();
            for(String key:object.keySet())result.put(key,expandSpreadsheet(object.get(key),payload));
            if(result.get("cells") instanceof List&&result.get("capabilities") instanceof String)
                result.put("capabilities",payload.getJSONObject("spreadsheetCapabilities").get(result.getString("capabilities")));
            return result;
        }
        if(value instanceof List) {
            com.alibaba.fastjson.JSONArray result=new com.alibaba.fastjson.JSONArray();
            for(Object item:(List<?>)value)result.add(expandSpreadsheet(item,payload));return result;
        }
        return value;
    }

    private static void testPresentationEvidenceCompaction() {
        JSONObject original = JSON.parseObject("{slideCount:2,slideOrder:['a','b'],full:true,fonts:['Arial'],capabilities:{edit:true},slides:["
                + "{id:'a',index:0,notes:{text:'Keep this note'},shapes:[{id:'t',text:'Old',style:{fill:null},paragraphs:[{numbering:{scheme:'ea1ChsPeriod',start:3}}]},{id:'i',imageHash:'original'}]},"
                + "{id:'b',index:1,shapes:[{id:'table',cells:[['Keep']]}]}]}");
        com.alibaba.fastjson.JSONArray documents = new com.alibaba.fastjson.JSONArray(); documents.add(original);
        for (String mutation : new String[]{"text", "notes", "numbering", "image", "null", "table", "order"}) {
            JSONObject changed = JSON.parseObject(JSON.toJSONString(original, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
            JSONObject slide = changed.getJSONArray("slides").getJSONObject(0), shape = slide.getJSONArray("shapes").getJSONObject(0);
            if ("text".equals(mutation)) shape.put("text", "New");
            if ("notes".equals(mutation)) slide.getJSONObject("notes").put("text", "");
            if ("numbering".equals(mutation)) shape.getJSONArray("paragraphs").getJSONObject(0).getJSONObject("numbering").put("start", 1);
            if ("image".equals(mutation)) slide.getJSONArray("shapes").getJSONObject(1).put("imageHash", "changed");
            if ("null".equals(mutation)) shape.getJSONObject("style").remove("fill");
            if ("table".equals(mutation)) changed.getJSONArray("slides").getJSONObject(1).getJSONArray("shapes").getJSONObject(0).getJSONArray("cells").getJSONArray(0).set(0, "Changed");
            if ("order".equals(mutation)) changed.put("slideOrder", JSON.parseArray("['b','a']"));
            documents.add(changed);
        }
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        for (Object document : documents) {
            JSONObject receipt = new JSONObject(); receipt.put("document", document);
            evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit", new JSONObject(), ""),
                    com.DocSystem.agent.tool.ToolResult.ok("Edited", receipt)));
            evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", new JSONObject(), ""),
                    com.DocSystem.agent.tool.ToolResult.ok("Read", document)));
        }
        String before = JSON.toJSONString(evidence, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        Stub llm = new Stub(); llm.answer = "{complete:false,missing:['A factual error in the answer']}";
        TaskCompletionReview.apply(AgentResponse.ok("All unchanged"), JSON.parseObject("{query:'Preserve slides',steps:[]}"), evidence, null, "alice", llm, null);
        JSONObject payload = JSON.parseObject(llm.input);
        com.alibaba.fastjson.JSONArray sent = payload.getJSONArray("successfulSteps");
        for (int i = 0; i < documents.size(); i++) {
            JSONObject edit = sent.getJSONObject(i * 2).getJSONObject("data").getJSONObject("document");
            JSONObject read = sent.getJSONObject(i * 2 + 1).getJSONObject("data");
            check("presentation observations expand exactly " + i, documents.get(i).equals(expandPresentation(edit, payload)));
            check("separate receipts share identical slides " + i, edit.equals(read));
            if (i > 0) check("changed evidence is not merged " + i, !edit.equals(sent.getJSONObject(0).getJSONObject("data").getJSONObject("document")));
        }
        check("presentation evidence remains immutable", before.equals(JSON.toJSONString(evidence, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
        // A slide moved by a deletion keeps its content; only its position and opaque write token change.
        JSONObject moved = JSON.parseObject("{slideCount:1,slideOrder:['b'],full:true,slides:[{id:'b',index:0,expected:'pptx-v1:"
                + String.join("", java.util.Collections.nCopies(64, "c")) + "',shapes:[{id:'table',cells:[['Keep']]}]}]}");
        JSONObject unmoved = JSON.parseObject("{slideCount:2,slideOrder:['a','b'],full:true,slides:[{id:'b',index:1,expected:'pptx-v1:"
                + String.join("", java.util.Collections.nCopies(64, "d")) + "',shapes:[{id:'table',cells:[['Keep']]}]}]}");
        com.alibaba.fastjson.JSONArray movedEvidence = new com.alibaba.fastjson.JSONArray();
        for (JSONObject document : new JSONObject[]{unmoved, moved}) {
            JSONObject receipt = new JSONObject(); receipt.put("document", document);
            movedEvidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit", new JSONObject(), ""),
                    com.DocSystem.agent.tool.ToolResult.ok("Edited", receipt)));
        }
        Stub movedLlm = new Stub(); movedLlm.answer = "{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Deleted slide a"), JSON.parseObject("{query:'Delete a',steps:[]}"), movedEvidence, null, "alice", movedLlm, null);
        JSONObject movedPayload = JSON.parseObject(movedLlm.input);
        check("moved unchanged slide shares one entry", movedPayload.getJSONArray("presentationSlides").size() == 1);
        check("presentation write tokens are not sent to the reviewer", !movedLlm.input.contains("pptx-v1:"));
        JSONObject sentMoved = movedPayload.getJSONArray("successfulSteps").getJSONObject(1).getJSONObject("data").getJSONObject("document");
        check("moved slide keeps its observed index", sentMoved.getJSONArray("slides").getJSONObject(0).getIntValue("index") == 0
                && movedPayload.getJSONArray("successfulSteps").getJSONObject(0).getJSONObject("data").getJSONObject("document")
                    .getJSONArray("slides").getJSONObject(0).getIntValue("index") == 1);
        check("review separates requested deliverable gaps from reporting corrections",
                llm.system.contains("Use missing for undelivered or incorrect requested file changes or requested answer or file content")
                && llm.system.contains("Use answerCorrections for inaccuracies only in how the answer describes the work")
                && llm.system.contains("Set complete to true exactly when missing is empty"));
    }

    private static Object expandPresentation(Object value, JSONObject payload) {
        if (value instanceof Map) {
            JSONObject object = (JSONObject) value;
            if (object.containsKey("presentationSlideRef") && (object.size() == 1 || object.size() == 2 && object.containsKey("index"))) {
                JSONObject slide = (JSONObject) JSON.toJSON(payload.getJSONArray("presentationSlides").get(object.getIntValue("presentationSlideRef")));
                JSONObject restored = new JSONObject();
                restored.putAll(slide);
                if (object.containsKey("index")) restored.put("index", object.get("index"));
                return restored;
            }
            if (object.size() == 1 && object.containsKey("presentationCatalogRef")) return payload.getJSONArray("presentationCatalogs").get(object.getIntValue("presentationCatalogRef"));
            JSONObject result = new JSONObject();
            for (String key : object.keySet()) result.put(key, expandPresentation(object.get(key), payload));
            return result;
        }
        if (value instanceof List) {
            com.alibaba.fastjson.JSONArray result = new com.alibaba.fastjson.JSONArray();
            for (Object item : (List<?>) value) result.add(expandPresentation(item, payload));
            return result;
        }
        return value;
    }

    private static void testToolScreenshotReview() throws Exception {
        byte[] png=com.DocSystem.agent.llm.TestAttachmentVision.image("png",0x224466);
        com.DocSystem.agent.tool.ToolResult result=com.DocSystem.agent.tool.ToolResult.ok("Screenshot",JSON.parseObject("{artifactId:'private',page:1}")).withPngImage(png);
        JSONObject entry=TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_screenshot",JSON.parseObject("{vid:1,path:'',name:'file.docx'}"),""),result);
        com.alibaba.fastjson.JSONArray evidence=new com.alibaba.fastjson.JSONArray();evidence.add(entry);
        com.DocSystem.agent.tool.ToolResult second=com.DocSystem.agent.tool.ToolResult.ok("Other page",JSON.parseObject("{artifactId:'private2',page:2}")).withPngImage(com.DocSystem.agent.llm.TestAttachmentVision.image("png",0x668822));
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_screenshot",new JSONObject(),""),second));
        check("screenshot pixels never serialize with evidence",!JSON.toJSONString(evidence).contains("base64")&&!entry.containsKey("imageDataUrl"));
        for(boolean enabled:new boolean[]{false,true}) {
            final boolean[] invoked={false};
            AgentResponse response=AgentResponse.ok("Reviewed screenshot");
            TaskCompletionReview.apply(response,JSON.parseObject("{query:'Check layout',steps:[]}"),evidence,null,"alice",new LLMService(){
                @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String,?>> messages,ResolvedLlmConfig config) {
                    String body=JSON.toJSONString(messages);invoked[0]=true;
                    check("screenshot bytes obey selected model capability",body.contains(result.imageDataUrl)==enabled&&body.contains(second.imageDataUrl)==enabled);
                    check("image is tied to its evidence step",body.contains("successfulSteps 1")&&body.contains("successfulSteps 2"));
                    check("structured input does not contain screenshot pixels",!String.valueOf(messages.get(1).get("content")).contains("base64"));
                    if(!enabled)check("missing pixels explicitly stated",body.contains("pixels were not sent"));
                    return java.util.Arrays.asList(StreamChunk.text("{complete:true,missing:[]}"), StreamChunk.done()).iterator();
                }
            },new ResolvedLlmConfig("http://unused.invalid","test","","test",enabled));
            check("screenshot review executed",invoked[0]);
            JSONObject review=(JSONObject)response.getMetadata().get("completionReview");
            check("actual image count recorded",review.getIntValue("toolImageCount")== (enabled?2:0));
        }
        check("pixels never enter response metadata",!JSON.toJSONString(entry).contains("base64"));
    }

    private static void testWordEvidenceCompaction() {
        JSONObject run=JSON.parseObject("{query:'Update the owner',steps:[]}");
        com.alibaba.fastjson.JSONArray evidence=new com.alibaba.fastjson.JSONArray();
        JSONObject original=JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',pageLayout:{width:11906},styles:{paragraph:['Normal']},fonts:['Arial'],capabilities:{edit:true},elements:[{index:0,type:'paragraph',id:'p1',text:'Title',defaultFormat:{font:'Arial',size:11,color:null},runs:[{text:'Title',format:{font:'Arial',size:11,color:null},directFormat:{bold:null}}]},{index:1,type:'table',id:'t1',rows:[['Alice']],cells:[[{elements:[{type:'paragraph',id:'p2',text:'Alice',runs:[{text:'Alice',format:{font:'Arial',size:11,color:null},directFormat:{bold:null}}]}]}]]}]}");
        JSONObject updated=JSON.parseObject(JSON.toJSONString(original,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
        JSONObject paragraph=updated.getJSONArray("elements").getJSONObject(1).getJSONArray("cells").getJSONArray(0).getJSONObject(0).getJSONArray("elements").getJSONObject(0);
        paragraph.put("text","Bob");paragraph.getJSONArray("runs").getJSONObject(0).put("text","Bob");
        paragraph.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("color","#FF0000");
        updated.getJSONArray("elements").getJSONObject(1).getJSONArray("rows").getJSONArray(0).set(0,"Bob");
        original.put("styleDefinitions", JSON.parseArray("[{name:'Normal',format:{font:'Arial'}}]"));
        updated.put("styleDefinitions", original.getJSONArray("styleDefinitions"));
        JSONObject target = JSON.parseObject("{vid:1,path:'',name:'minutes.docx'}");
        evidence.add(evidence("office_read", target, com.DocSystem.agent.tool.ToolResult.ok("Read", original)));
        JSONObject receipt = new JSONObject(); receipt.put("document", updated);
        evidence.add(evidence("office_edit", target, com.DocSystem.agent.tool.ToolResult.ok("Edited", receipt)));
        String before=JSON.toJSONString(evidence,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        Stub llm=new Stub();llm.answer="{complete:false,missing:['Color changed']}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"),run,evidence,null,"alice",llm,null);
        JSONObject payload=JSON.parseObject(llm.input);com.alibaba.fastjson.JSONArray sent=payload.getJSONArray("successfulSteps");
        check("Word baseline losslessly expands",original.equals(expandWord(sent.getJSONObject(0).get("data"),payload)));
        JSONObject finalDocument = sent.getJSONObject(1).getJSONObject("data").getJSONObject("document");
        check("Word changed target and format losslessly expand",updated.equals(expandWord(finalDocument,payload)));
        check("unchanged paragraph has same reference",sent.getJSONObject(0).getJSONObject("data").getJSONArray("elements").getJSONObject(0).equals(finalDocument.getJSONArray("elements").getJSONObject(0)));
        JSONObject file = payload.getJSONArray("officeFiles").getJSONObject(0);
        check("latest Word table text is visible inline from the last write", file.getIntValue("latestWholeDocumentStep") == 2
                && file.getJSONArray("latestWordTables").getJSONObject(0).getJSONArray("rows").equals(JSON.parseArray("[['Bob']]")));
        check("Word compaction preserves stored evidence",before.equals(JSON.toJSONString(evidence,com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
    }

    private static Object expandWord(Object value,JSONObject payload) {
        if(value instanceof Map) {
            JSONObject object=(JSONObject)value;
            if(object.size()==1&&object.containsKey("wordElementRef"))return expandWord(payload.getJSONArray("wordElements").get(object.getIntValue("wordElementRef")),payload);
            if(object.size()==1&&object.containsKey("wordCatalogRef"))return payload.getJSONArray("wordCatalogs").get(object.getIntValue("wordCatalogRef"));
            if(object.size()==1&&object.containsKey("wordTableRowRef"))return expandWord(payload.getJSONArray("wordTableRows").get(object.getIntValue("wordTableRowRef")),payload);
            JSONObject result=new JSONObject();
            for(String key:object.keySet()) {
                if(java.util.Arrays.asList("formatRef","directFormatRef","defaultFormatRef").contains(key))result.put(key.substring(0,key.length()-3),payload.getJSONArray("wordFormats").get(object.getIntValue(key)));
                else result.put(key,expandWord(object.get(key),payload));
            }
            return result;
        }
        if(value instanceof List) {
            com.alibaba.fastjson.JSONArray result=new com.alibaba.fastjson.JSONArray();
            for(Object item:(List<?>)value)result.add(expandWord(item,payload));return result;
        }
        return value;
    }

    private static void testGlobalCellFormats() {
        JSONObject run=JSON.parseObject("{query:'Preserve all formats',steps:[]}");
        com.alibaba.fastjson.JSONArray evidence=new com.alibaba.fastjson.JSONArray();
        for (int i=0;i<3;i++) {
            JSONObject data=JSON.parseObject("{sheet:{name:'Data'},range:'A1:B1',rangeExpected:'xlsx-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',cells:[{address:'A1',expected:'xlsx-v1:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',value:12,formula:'=1+11',mergedRange:null,format:{fill:'#CCCCFF',readingOrder:2}},{address:'B1',value:15,format:{fill:'#CCCCFF',readingOrder:2}}],pageSetup:{paperSizeSpecified:false}}");
            if(i==1)data.getJSONArray("cells").getJSONObject(0).getJSONObject("format").put("fill","#FFFFFF");
            if(i==2)data=com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(data);
            evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read",new JSONObject(),""),com.DocSystem.agent.tool.ToolResult.ok("Read",data)));
        }
        String original=evidence.toJSONString();Stub llm=new Stub();llm.answer="{complete:true,missing:[]}";
        TaskCompletionReview.apply(AgentResponse.ok("Done"),run,evidence,null,"alice",llm,null);
        JSONObject payload=JSON.parseObject(llm.input);com.alibaba.fastjson.JSONArray formats=payload.getJSONArray("cellFormats");
        check("global formats distinguish real changes",formats.size()==2);
        com.alibaba.fastjson.JSONArray steps=(com.alibaba.fastjson.JSONArray)expandSpreadsheet(payload.get("successfulSteps"),payload);
        for(int i=0;i<3;i++) {
            JSONObject cell=steps.getJSONObject(i).getJSONObject("data").getJSONArray("cells").getJSONObject(0);
            check("same global IDs resolve exact format",(i==1?"#FFFFFF":"#CCCCFF").equals(formats.getJSONObject(cell.getIntValue("formatRef")).getString("fill")));
            check("formula values and null merge remain",cell.getIntValue("value")==12&&"=1+11".equals(cell.getString("formula"))&&cell.containsKey("mergedRange")&&cell.get("mergedRange")==null);
        }
        check("write hashes are not needed by a read-only review",!llm.input.contains("xlsx-v1:"));
        check("evidence immutable",original.equals(evidence.toJSONString()));
        AgentResponse response=AgentResponse.ok("Done");
        TaskCompletionReview.apply(response,run,evidence,null,"alice",new LLMService(){
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String,?>> messages,ResolvedLlmConfig model) throws IOException { return java.util.Arrays.asList(StreamChunk.outputTruncated(), StreamChunk.done()).iterator(); }
        },null);
        JSONObject review=(JSONObject)response.getMetadata().get("completionReview");
        check("truncation stays unverified with explicit reason and no fake partial","OUTPUT_TRUNCATED".equals(review.getString("reason"))&&response.getMetadata().get("status") == null&&response.getMessage().contains("输出上限"));
    }

    private static void testCompactOfficeReadSummary() {
        JSONObject document = JSON.parseObject("{sheet:{id:'s1',name:'Details'},range:'A1:B1',truncated:false,totalCells:2,cells:["
                + "{address:'A1',value:12,format:{numberFormat:'0.00',font:'Arial'}},"
                + "{address:'B1',value:24,formula:'=A1*2',format:{numberFormat:'0.00',font:'Arial'}}]}");
        String original = document.toJSONString();
        String summary = "Live data:\n" + com.DocSystem.agent.tool.OfficeToolFactory.documentForModel(document).toJSONString();
        JSONObject evidence = TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_read", new JSONObject(), ""),
                com.DocSystem.agent.tool.ToolResult.ok(summary, document));
        check("compact read does not duplicate an encoded snapshot in review summary", !evidence.getString("summary").contains("formatRef")
                && !evidence.getString("summary").contains("A1*2"));
        check("review retains original complete read data", original.equals(evidence.getJSONObject("data").toJSONString())
                && original.equals(document.toJSONString()));
        JSONObject receipt=new JSONObject();receipt.put("document",document);receipt.put("complete",true);
        String serialized=JSON.toJSONString(com.DocSystem.agent.tool.OfficeToolFactory.receiptForModel(receipt),com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        JSONObject entry=TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit",new JSONObject(),""),com.DocSystem.agent.tool.ToolResult.ok("Receipt:\n"+serialized,receipt));
        check("compact receipt is not repeated in review summary ",!entry.getString("summary").contains("formatRef")&&!entry.getString("summary").contains("A1*2"));
        check("compact receipt does not mutate stored data ",receipt.equals(entry.getJSONObject("data")));

    }

    private static void testExplicitValidationAndDeleteReview() {
        JSONObject run = JSON.parseObject("{query:'Delete cover',steps:[{id:'delete',name:'office_edit',isWrite:true,status:'failed',"
                + "arguments:{vid:1,path:'',name:'deck.pptx',ops:[{op:'delete_slide',slideId:'cover',expected:'cover-v1'}]},"
                + "data:{sideEffect:'NONE_VALIDATION_REJECTION',capabilities:{operations:['delete_slide']}}}]}");
        Stub llm = new Stub(); llm.answer = "{complete:false,missing:['封面尚未删除']}";
        AgentResponse response = AgentResponse.ok("Done"); apply(response, run, llm, null);
        check("capability rejection permits review but is not completion evidence", llm.calls == 1
                && "partial".equals(response.getMetadata().get("status")));
        JSONObject step = run.getJSONArray("steps").getJSONObject(0);
        step.getJSONObject("data").put("results", JSON.parseArray("[{index:0,status:'unknown'}]"));
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("execution receipt cannot bypass review gate via sideEffect marker", llm.calls == 1);
        step.remove("data");
        step.put("beforeSnapshot", JSON.parseObject("{evidenceStep:'read-before',target:{vid:1,path:'',name:'deck.pptx'},"
                + "document:{full:true,slides:[{id:'cover',expected:'cover-v1'},{id:'body',expected:'body-v1'}]}}"));
        JSONObject read = JSON.parseObject("{id:'read-after',name:'office_read',status:'success',arguments:{vid:1,path:'',name:'deck.pptx'},"
                + "data:{full:true,slides:[{id:'body',expected:'body-v1',shapes:[]}]}}");
        run.getJSONArray("steps").add(read); AgentRunService.reconcileOffice(run, read);
        llm.answer = "{complete:true,missing:[]}"; response = AgentResponse.ok("Deleted"); apply(response, run, llm, null);
        check("verified deletion postconditions permit completion review", llm.calls == 2
                && response.getMetadata().get("status") == null && llm.input.contains("RESOLVED"));
    }

    private static void apply(AgentResponse response, JSONObject run, Stub llm, ResolvedLlmConfig model) {
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        for (Object raw : run.getJSONArray("steps")) {
            JSONObject step = (JSONObject) raw;
            com.DocSystem.agent.tool.ToolResult result = "success".equals(step.getString("status"))
                    ? com.DocSystem.agent.tool.ToolResult.ok(step.getString("summary"), step.get("data"))
                    : com.DocSystem.agent.tool.ToolResult.error(step.getString("error"), step.get("data"));
            result.verification = step.getJSONObject("verification");
            evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall(
                    step.getString("name"), step.getJSONObject("arguments"), ""), result));
        }
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, model);
    }
    private static void testEvidenceAndVision() throws Exception {
        JSONObject run = JSON.parseObject("{query:'Read the conclusion and image',sessionId:'review-images',steps:[]}");
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        String text = String.join("", java.util.Collections.nCopies(350, "x")) + "ACTUAL_CONCLUSION";
        evidence.add(TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("get_doc", new JSONObject(), ""),
                com.DocSystem.agent.tool.ToolResult.ok(text, JSON.parseObject("{items:[{text:'STRUCTURED_VALUE'}]}"))));
        check("text protocol is recorded without raw model output", "text".equals(evidence.getJSONObject(0).getString("channel"))
                && !evidence.getJSONObject(0).containsKey("rawOutput"));
        JSONObject nativeEvidence = TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall(
                null, "get_doc", new JSONObject(), "SECRET_MODEL_OUTPUT"), com.DocSystem.agent.tool.ToolResult.ok("read"));
        check("native protocol does not depend on provider id", "native".equals(nativeEvidence.getString("channel"))
                && !nativeEvidence.toJSONString().contains("SECRET_MODEL_OUTPUT"));
        Stub llm = new Stub(); llm.answer = "{\"complete\":true,\"missing\":[]}";
        String previousTmp = System.getProperty("java.io.tmpdir");
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("docsys-review-images-");
        System.setProperty("java.io.tmpdir", tmp.toString());
        try {
            byte[] png = com.DocSystem.agent.llm.TestAttachmentVision.image("png", 0x123456);
            com.DocSystem.agent.attachment.AgentAttachmentSupport.Item item = com.DocSystem.agent.llm.TestAttachmentVision.save(
                    "alice", "review-images", "selected.png", png);
            ResolvedLlmConfig config = new ResolvedLlmConfig("http://localhost/v1", "test", null, "test", true);
            AgentResponse response = AgentResponse.ok("Answer");
            TaskCompletionReview.apply(response, run, evidence, java.util.Arrays.asList(item), "alice", llm, config);
            check("review receives protocol evidence and its interpretation", llm.input.contains("\"channel\":\"text\"")
                    && llm.system.contains("have already been consumed"));
            check("review duration is measurable", ((JSONObject) response.getMetadata().get("completionReview")).getLongValue("durationMs") >= 0);
            check("full read evidence after card limit retained", llm.input.contains("ACTUAL_CONCLUSION"));
            check("structured data retained", llm.input.contains("STRUCTURED_VALUE"));
            check("review sees exact selected image bytes", llm.input.contains(java.util.Base64.getEncoder().encodeToString(png)));
            TaskCompletionReview.apply(AgentResponse.ok("Answer"), run, evidence, java.util.Arrays.asList(item), "bob", llm, config);
            check("review cannot read another user's image", !llm.input.contains("base64,"));
        } finally {
            System.setProperty("java.io.tmpdir", previousTmp);
            try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(tmp)) {
                for (java.nio.file.Path file : (Iterable<java.nio.file.Path>) files.sorted(java.util.Comparator.reverseOrder())::iterator) java.nio.file.Files.delete(file);
            }
        }
    }

    private static void testRecoveredReadReview() {
        JSONObject run = JSON.parseObject("{query:'Remove prefix',steps:["
                + "{name:'office_read',status:'failed',arguments:{vid:1,path:'/测试文件/',name:'one.docx'}},"
                + "{name:'office_read',status:'success',arguments:{vid:1,path:'测试文件/',name:'one.docx'},summary:'Prefix found'},"
                + "{name:'office_edit',isWrite:true,status:'success',verification:{status:'VERIFIED',scope:'LIVE_EDITOR'},summary:'Prefix removed'}]}");
        Stub llm = new Stub(); llm.answer = "{complete:false,missing:['还缺用户要求的第二项修改']}";
        AgentResponse response = AgentResponse.ok("Done");
        apply(response, run, llm, null);
        check("recovered read still receives independent review", llm.calls == 1
                && "partial".equals(response.getMetadata().get("status"))
                && response.getMessage().contains("第二项修改"));
        check("recovery review preserves original path", "/测试文件/".equals(run.getJSONArray("steps")
                .getJSONObject(0).getJSONObject("arguments").getString("path")));
        llm.answer = "{complete:true,missing:[]}";
        response = AgentResponse.ok("Done"); apply(response, run, llm, null);
        check("recovered task can pass review", llm.calls == 2 && response.getMetadata().get("status") == null);
        run.getJSONArray("steps").getJSONObject(1).getJSONObject("arguments").put("name", "other.docx");
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("a different successful read does not suppress review after an optional failure", llm.calls == 3);
    }

    private static void testSteeredReview() {
        JSONObject run = JSON.parseObject("{query:'Create A and B; user correction: only A',steps:["
                + "{name:'write_file',status:'success',summary:'A saved',data:[{name:'A.txt'}]},"
                + "{name:'write_file',status:'not_executed',data:{steered:true}}]}");
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        AgentResponse response = AgentResponse.ok("A saved as requested");
        apply(response, run, llm, null);
        check("superseded action does not suppress completion review", llm.calls == 1
                && response.getMetadata().get("status") == null);
        run.getJSONArray("steps").getJSONObject(1).put("data", null);
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("unexecuted action without a steering receipt still blocks review", llm.calls == 1);
    }

    private static void testLargeOfficeEvidence() {
        JSONObject run = JSON.parseObject("{query:'Style all slides and preserve their text',steps:[]}");
        com.alibaba.fastjson.JSONArray evidence = new com.alibaba.fastjson.JSONArray();
        JSONObject args = JSON.parseObject("{vid:1,path:'',name:'deck.pptx'}");
        com.DocSystem.agent.tool.ToolCall read = new com.DocSystem.agent.tool.ToolCall("office_read", args, "");
        for (int snapshot = 0; snapshot < 3; snapshot++) {
            JSONObject data = new JSONObject();
            data.put("text", String.join("", java.util.Collections.nCopies(26000, "x")) + "TAIL_" + snapshot);
            JSONObject item = TaskCompletionReview.evidence(read, com.DocSystem.agent.tool.ToolResult.ok(
                    "Live Office data:\n" + data.toJSONString(), data));
            check("structured result is not duplicated in summary", !item.getString("summary").contains("TAIL_")
                    && item.getJSONObject("data").getString("text").endsWith("TAIL_" + snapshot));
            evidence.add(item);
            evidence.add(TaskCompletionReview.evidence(read, com.DocSystem.agent.tool.ToolResult.ok(
                    "Live Office data:\n" + data.toJSONString(), data)));
        }
        JSONObject write = TaskCompletionReview.evidence(new com.DocSystem.agent.tool.ToolCall("office_edit", args, ""),
                com.DocSystem.agent.tool.ToolResult.ok("Applied all formatting", JSON.parseObject("{applied:26,complete:true}"))
                        .withVerification(JSON.parseObject("{status:'VERIFIED',scope:'LIVE_EDITOR'}")));
        evidence.add(write);
        evidence.add(write);
        JSONObject failedRead = TaskCompletionReview.evidence(read,
                com.DocSystem.agent.tool.ToolResult.error("Read failed"));
        evidence.add(failedRead);
        evidence.add(failedRead);
        String original = evidence.toJSONString();
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        AgentResponse response = AgentResponse.ok("All 26 shapes styled");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("large complete evidence reaches the reviewer", llm.calls == 1 && llm.input.length() > 60000
                && response.getMetadata().get("status") == null);
        com.alibaba.fastjson.JSONArray sent = JSON.parseObject(llm.input).getJSONArray("successfulSteps");
        check("review preserves every step in order", sent.size() == evidence.size());
        for (int i = 0; i < 6; i += 2) {
            check("distinct snapshots retain complete tails", sent.getJSONObject(i).getJSONObject("data")
                    .getString("text").endsWith("TAIL_" + i / 2));
            check("duplicate read references original evidence", sent.getJSONObject(i + 1).getIntValue("evidenceFromStep") == i + 1
                    && !sent.getJSONObject(i + 1).containsKey("data")
                    && sent.getJSONObject(i + 1).getString("arguments").equals(sent.getJSONObject(i).getString("arguments")));
        }
        JSONObject expectedWrite = new JSONObject(true); expectedWrite.putAll(write); expectedWrite.put("arguments", args);
        expectedWrite.put("target", args);
        for (int i = 0; i < sent.size(); i++) check("every review step carries its one-based number", sent.getJSONObject(i).getIntValue("step") == i + 1);
        JSONObject firstWrite = sent.getJSONObject(6), secondWrite = sent.getJSONObject(7);
        firstWrite.remove("step"); secondWrite.remove("step");
        check("repeated writes retain separate complete receipts", expectedWrite.equals(firstWrite)
                && expectedWrite.equals(secondWrite) && !llm.input.contains("$ref"));
        check("failed reads are never deduplicated", !sent.getJSONObject(8).getBooleanValue("success")
                && "Read failed".equals(sent.getJSONObject(8).getString("summary"))
                && sent.getJSONObject(8).getString("summary").equals(sent.getJSONObject(9).getString("summary"))
                && !sent.getJSONObject(8).containsKey("evidenceFromStep"));
        check("review compaction does not mutate stored evidence", original.equals(evidence.toJSONString()));
        check("review is told how step references resolve", llm.system.contains("one-based step number"));
        llm.fail = true;
        response = AgentResponse.ok("All 26 shapes styled");
        TaskCompletionReview.apply(response, run, evidence, null, "alice", llm, null);
        check("provider failure still leaves large evidence unverified", response.getMetadata().get("status") == null
                && "UNVERIFIED".equals(((JSONObject) response.getMetadata().get("completionReview")).getString("status")));
    }

    private static void testStructuredGoalAndOfficeRecovery() {
        JSONObject run = JSON.parseObject("{originalQuery:'Style PPT',query:'Style PPT; user correction: preserve original text',"
                + "renderedPrompt:'RENDERED_CONTEXT_MUST_NOT_BECOME_GOAL',steps:[],inheritedWriteReceipts:["
                + "{name:'office_edit',isWrite:true,status:'failed',arguments:{vid:1,name:'deck.pptx',ops:[]},"
                + "verification:{status:'UNVERIFIED',reason:'WRITE_PARTIALLY_APPLIED'}}]}");
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("inherited Office partial needs deterministic recovery before review", llm.calls == 0);
        run.getJSONArray("inheritedWriteReceipts").getJSONObject(0).put("resolution",
                JSON.parseObject("{status:'RESOLVED',evidence:'LIVE_DOCUMENT_POSTCONDITIONS',operations:[]}"));
        AgentResponse response = AgentResponse.ok("Done"); apply(response, run, llm, null);
        JSONObject payload = JSON.parseObject(llm.input);
        check("review uses actual target with user corrections", llm.calls == 1
                && payload.getString("request").equals(run.getString("query"))
                && "Style PPT".equals(payload.getString("originalQuery")));
        check("rendered continuation context is absent from review goal", !llm.input.contains("RENDERED_CONTEXT_MUST_NOT_BECOME_GOAL"));
        check("recovered failed audit remains visible to reviewer", llm.input.contains("RESOLVED")
                && "failed".equals(payload.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getString("status"))
                && response.getMetadata().get("status") == null);
    }

    private static void testInheritedWriteTargets() {
        JSONObject run = JSON.parseObject("{query:'Create A.txt and correct the explanation',steps:[],inheritedWriteReceipts:[{id:'old-write',runId:'old-run',name:'write_file',status:'success',arguments:{vid:1,path:'reports/',name:'A.txt',content:'PRIVATE_BODY'},verification:{status:'VERIFIED',evidence:'GET_DOC_EXACT'}}]}");
        Stub llm = new Stub(); llm.answer = "{complete:true,missing:[]}";
        apply(AgentResponse.ok("Explanation corrected"), run, llm, null);
        JSONObject receipt = JSON.parseObject(llm.input).getJSONArray("inheritedWriteReceipts").getJSONObject(0);
        requireTarget(receipt, "A.txt");
        check("inherited text body remains redacted", !llm.input.contains("PRIVATE_BODY") && llm.input.contains("sha256"));
        String first = llm.input;
        run.getJSONArray("inheritedWriteReceipts").getJSONObject(0).getJSONObject("arguments").put("name", "B.txt");
        apply(AgentResponse.ok("Explanation corrected"), run, llm, null);
        check("different inherited targets produce distinguishable review evidence", !first.equals(llm.input));
        JSONObject old = run.getJSONArray("inheritedWriteReceipts").getJSONObject(0);
        old.put("name", "office_edit"); old.put("arguments", JSON.parseObject("{vid:1,path:'reports/',name:'A.xlsx',ops:[{op:'clear_cell',sheetId:'s1',cell:'D4',value:null}]}"));
        String before = JSON.toJSONString(run, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        apply(AgentResponse.ok("Explanation corrected"), run, llm, null);
        receipt = JSON.parseObject(llm.input).getJSONArray("inheritedWriteReceipts").getJSONObject(0);
        requireTarget(receipt, "A.xlsx");
        JSONObject operation = receipt.getJSONObject("arguments").getJSONArray("ops").getJSONObject(0);
        check("inherited Office operation and null remain exact", "D4".equals(operation.getString("cell")) && operation.containsKey("value") && operation.get("value") == null);
        check("review does not mutate persisted inherited receipt", before.equals(JSON.toJSONString(run, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)));
    }

    private static void requireTarget(JSONObject receipt, String name) {
        JSONObject target = receipt.getJSONObject("arguments");
        check("inherited write retains target " + name, target != null && target.getIntValue("vid") == 1
                && "reports/".equals(target.getString("path")) && name.equals(target.getString("name")));
    }

    private static void testValidationRejectionReview() {
        JSONObject run = JSON.parseObject("{query:'Add contents',requestContext:'Validated focus: deck.pptx',steps:[],inheritedWriteReceipts:["
                + "{name:'office_edit',isWrite:true,status:'failed',arguments:{},error:\"Invalid arguments for tool 'office_edit': missing required parameter 'vid'\"}]}");
        Stub llm = new Stub(); llm.answer = "{complete:false,missing:['目录未完成']}";
        AgentResponse response = AgentResponse.ok("Done"); apply(response, run, llm, null);
        check("validation rejection permits review but does not prove task completion", llm.calls == 1
                && "partial".equals(response.getMetadata().get("status")) && llm.input.contains("Validated focus")
                && llm.input.contains("NONE_VALIDATION_REJECTION"));
        JSONObject rejection = run.getJSONArray("inheritedWriteReceipts").getJSONObject(0);
        rejection.put("error", "Office 操作未取得完整回执");
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("generic failure cannot bypass deterministic settlement", llm.calls == 1);
        rejection.put("error", "Invalid arguments for tool 'office_edit': missing required parameter 'vid'");
        rejection.put("rejectedByUser", true);
        apply(AgentResponse.ok("Done"), run, llm, null);
        check("user rejection never becomes validation recovery", llm.calls == 1);
    }

    private static class Stub extends LLMService {
        String answer, input, system; int calls; boolean fail, incomplete;
        @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
            calls++; system = String.valueOf(messages.get(0).get("content")); input = String.valueOf(messages.get(1).get("content"));
            if (fail) throw new IOException("Test review failure");
            String reply = answer == null ? "" : answer;
            int split = reply.length() / 2;
            List<StreamChunk> chunks = new java.util.ArrayList<>(java.util.Arrays.asList(
                    StreamChunk.reasoning("Private reasoning"), StreamChunk.text(reply.substring(0, split)),
                    StreamChunk.text(reply.substring(split))));
            if (!incomplete) chunks.add(StreamChunk.done());
            return chunks.iterator();
        }
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
}

