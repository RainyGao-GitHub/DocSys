package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.office.OfficeCoEditService;
import com.DocSystem.agent.office.OfficeFormat;
import com.DocSystem.agent.orchestrator.ToolUseLoop;
import com.DocSystem.agent.permission.PermissionContext;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** Exercises the tool boundary without launching an editor or worker. */
public class TestOfficeToolFactory {
    private static int passed;

    public static void main(String[] args) throws Exception {
        testEnvelopeAndReceipts();
        testSafeFailureGuidance();
        testVerificationDiagnostics();
        testSpreadsheetCapabilityLimits();
        testSpreadsheetP1Contracts();
        testDashboardConditionalBatch();
        testDeleteRowsContract();
        testValidationAndPreview();
        testReadOnlyRoundTrip();
        testLegacyOfficeReadOnly();
        testSpreadsheetAndPresentation();
        testProfessionalFormatting();
        testWordStructure();
        testWordForms();
        testWordCellParagraphRejection();
        testWordReview();
        testWordFind();
        testWordReferences();
        testInsertParagraphAfterTable();
        testPresentationWorkspace();
        testDeleteSlideContract();
        testPresentationComposition();
        testPresentationTable();
        testPresentationTextFormatting();
        testOptionalOfficeContainers();
        testRangeAndDocumentStructure();
        testImageAndScreenshot();
        testImageMetadataRead();
        testVerificationAndViewSelectors();
        testExtendedCapabilities();
        testNoReplay();
        System.out.println("TestOfficeToolFactory: " + passed + " passed, 0 failed");
    }

    private static void testLegacyOfficeReadOnly() throws Exception {
        Worker worker = new Worker();
        Client client = new Client() {
            @Override public java.util.Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) {
                return JSON.parseObject("{status:'ok',data:{docText:'Review date: November 16'}}");
            }
        };
        ToolRegistry registry = registry(worker, client);
        registry.setConfirmGate((tool, args) -> { throw new AssertionError("Read-only formats cannot request write confirmation"); });
        for (String extension : Arrays.asList("DOC", "xls", "ppt")) {
            JSONObject source = target();
            source.put("name", "report." + extension);
            ToolResult read = registry.execute("office_read", source, false);
            check("legacy read uses the saved repository text: " + extension, read.success
                    && read.summary.contains("Review date: November 16")
                    && "REPOSITORY_FILE".equals(((JSONObject) read.data).getString("source")));
            ToolResult verify = registry.execute("office_verify", source, false);
            check("legacy save verification is unavailable: " + extension, !verify.success && verify.error.contains(OfficeFormat.READ_ONLY_CODE));
            source.put("ops", new JSONArray(Arrays.asList(op("set_paragraph_text", "paragraph", 0, "text", "new"))));
            ToolResult edit = registry.execute("office_edit", source, false);
            check("legacy edit is refused before opening an editor: " + extension,
                    !edit.success && edit.error.contains(OfficeFormat.READ_ONLY_CODE) && worker.calls == 0);
        }
        check("legacy extensions cannot enable an edit schema", !registry.noteOfficeFormats("a.doc b.XLS c.ppt") && registry.officeFormats().isEmpty());
    }

    private static void testReadOnlyRoundTrip() {
        Worker worker = new Worker();
        JSONObject operation = JSON.parseObject("{op:'set_slide_animation',slideId:'slide-1',animationAction:'change',"
                + "animationIndex:0,duration:0.5,expected:'timing-state'}");
        JSONObject returned = JSON.parseObject(operation.toJSONString());
        returned.put("readOnly", JSON.parseObject("{targets:['shape-1']}"));
        JSONObject args = edit(returned);
        args.put("name", "report.pptx");
        worker.reply = envelope(true, receipts(args, "applied"));
        ToolResult result = registry(worker, new Client()).execute("office_edit", args, false);
        check("read-only facts are accepted and stripped before editor dispatch", result.success
                && worker.calls == 1 && operation.equals(worker.args.getJSONArray("ops").getJSONObject(0)), result.error);
    }

    private static void testImageMetadataRead() throws Exception {
        Client client = new Client(); Worker worker = new Worker();
        JSONObject image = target(); image.put("name", "trend.JPEG");
        ToolResult result = registry(worker, client).execute("office_read", image, false);
        check("repository image returns only metadata without opening an editor", result.success && worker.calls == 0
                && JSON.parseObject("{kind:'image',pixels:[90,60],bytes:300}").equals(result.data));
    }

    private static void testEnvelopeAndReceipts() throws Exception {
        Worker worker = new Worker(); Client client = new Client();
        ToolRegistry registry = registry(worker, client);
        check("Office tools register with mutable required arrays", registry.size() == 4
                && registry.find("office_edit").parameters.getJSONArray("required").contains("ops"));
        worker.reply = envelope(true, JSON.parseObject("{\"elements\":[{\"index\":0,\"text\":\"old\"}]}"));
        ToolResult read = registry.execute("office_read", target(), false);
        check("read unwraps worker data", read.success && ((JSONObject) read.data).getJSONArray("elements").size() == 1
                && !((JSONObject) read.data).containsKey("success") && "read".equals(worker.action));
        check("server-bound identity and client are forwarded", "alice".equals(worker.username)
                && "chat".equals(worker.chat) && worker.client == client);
        worker.reply = envelope(false, new JSONObject()); worker.reply.put("code", "NO_PERMISSION");
        check("false envelope is an error", !registry.execute("office_read", target(), false).success);
        for (JSONObject malformed : Arrays.asList(new JSONObject(), JSON.parseObject("{\"success\":\"true\",\"data\":{}}"),
                JSON.parseObject("{\"success\":true,\"data\":[]}"))) {
            worker.reply = malformed;
            check("malformed envelope is not success", !registry.execute("office_read", target(), false).success);
        }
        JSONObject args = edit(op("set_paragraph_text", "paragraph", 2, "text", "new"),
                op("set_paragraph_format", "paragraph", 2, "style", "Missing style"),
                op("insert_page_break", "paragraph", 2));
        JSONObject data = receipts(args, "applied", "failed", "skipped");
        data.getJSONArray("results").getJSONObject(1).put("code", "STYLE_NOT_FOUND");
        data.put("privateTicket", "must-not-leak");
        worker.reply = envelope(false, data); worker.reply.put("code", "CONFLICT");
        ToolResult partial = registry.execute("office_edit", args, false);
        JSONObject receipt = (JSONObject) partial.data;
        check("false envelope preserves per-op partial receipt", !partial.success && receipt.getIntValue("applied") == 1
                && "failed".equals(receipt.getJSONArray("results").getJSONObject(1).getString("status"))
                && "skipped".equals(receipt.getJSONArray("results").getJSONObject(2).getString("status")));
        check("conflict and unknown style codes survive", "CONFLICT".equals(receipt.getString("code"))
                && "STYLE_NOT_FOUND".equals(receipt.getJSONArray("results").getJSONObject(1).getString("code")));
        check("failure explains skipped and forbids replay", partial.error.contains("skipped")
                && partial.error.contains("禁止自动重试") && !JSON.toJSONString(partial).contains("must-not-leak"));
        check("known partial receipt is distinct from unknown execution", "WRITE_PARTIALLY_APPLIED".equals(partial.verification.getString("reason"))
                && "INCOMPLETE".equals(partial.verification.getJSONObject("liveEditor").getString("status")));
        JSONObject insert = edit(JSON.parseObject("{op:'insert_slide',afterSlideId:'1368',title:'目录',layoutId:'872',expected:'deck'}"));
        insert.put("name", "slides.pptx");
        JSONObject rejected = receipts(insert, "failed");
        rejected.getJSONArray("results").getJSONObject(0).put("code", "INVALID_LAYOUT_CONTENT");
        worker.reply = envelope(false, rejected);
        ToolResult noEffect = registry.execute("office_edit", insert, false);
        check("complete failed PPT receipt is no-effect without an exception code list or sideEffect flag",
                !noEffect.success && "WRITE_NO_EFFECT".equals(noEffect.verification.getString("reason"))
                && noEffect.error.contains("文件没有改动"));
        for (String malformed : Arrays.asList("index", "op", "applied", "extra")) {
            JSONObject invalid = JSON.parseObject(rejected.toJSONString());
            JSONArray outcomes = invalid.getJSONArray("results");
            if ("index".equals(malformed)) outcomes.getJSONObject(0).put("index", 1);
            if ("op".equals(malformed)) outcomes.getJSONObject(0).put("op", "delete_slide");
            if ("applied".equals(malformed)) invalid.put("applied", 1);
            if ("extra".equals(malformed)) outcomes.add(outcomes.getJSONObject(0));
            worker.reply = envelope(false, invalid);
            ToolResult uncertain = registry.execute("office_edit", insert, false);
            check("malformed failed receipt remains unknown: " + malformed,
                    "WRITE_RECEIPT_UNKNOWN".equals(uncertain.verification.getString("reason")));
        }
        worker.reply = envelope(false, data); worker.reply.put("code", "CONFLICT");
        data.put("document", JSON.parseObject("{pageLayout:{},elements:[{type:'paragraph',text:'计划已确认。'}]}"));
        ToolResult withReadback = registry.execute("office_edit", args, false);
        check("partial receipt points to current text for rebuilding stale anchors", !withReadback.success
                && withReadback.error.contains("先用本回执 document") && withReadback.error.contains("旧锚点已失效")
                && withReadback.error.contains("\"nonWhitespaceChars\":6"));
        worker.reply = envelope(true, receipts(args, "applied", "applied", "applied"));
        ToolResult complete = registry.execute("office_edit", args, false);
        check("only complete applied receipt succeeds", complete.success && "exec".equals(worker.action)
                && "UNVERIFIED".equals(complete.verification.getJSONObject("persisted").getString("status")));
        check("live success is verified without claiming persisted bytes", "VERIFIED".equals(complete.verification.getString("status"))
                && "LIVE_EDITOR".equals(complete.verification.getString("scope")) && complete.summary.contains("自动保存")
                && !complete.toString().contains("结果核验未通过"));
        JSONObject missing = receipts(args, "applied"); missing.put("complete", true);
        worker.reply = envelope(true, missing);
        ToolResult unknown = registry.execute("office_edit", args, false);
        check("missing results are unknown, never invented as skipped", !unknown.success
                && "unknown".equals(((JSONObject) unknown.data).getJSONArray("results").getJSONObject(1).getString("status")));
        JSONObject mismatch = receipts(args, "applied", "applied", "applied");
        mismatch.getJSONArray("results").getJSONObject(0).put("index", 9);
        worker.reply = envelope(true, mismatch);
        check("mismatched receipt is an error", !registry.execute("office_edit", args, false).success);
        JSONObject extra = receipts(args, "applied", "applied", "applied");
        extra.getJSONArray("results").add(new JSONObject()); worker.reply = envelope(true, extra);
        check("extra receipt cannot claim success", !registry.execute("office_edit", args, false).success);
        worker.failure = new IllegalArgumentException("worker-secret");
        ToolResult interrupted = registry.execute("office_edit", args, false);
        check("post-dispatch exception retains unknown operation receipt", !interrupted.success && interrupted.data != null
                && interrupted.error.contains("unknown") && !interrupted.error.contains("worker-secret"));
        worker.failure = new CancellationException("cancelled");
        try { registry.find("office_edit").executor.execute(args); throw new AssertionError("Cancellation swallowed"); }
        catch (CancellationException expected) { passed++; }
    }

    private static void testSafeFailureGuidance() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        for (String code : Arrays.asList("DOCUMENT_BUSY", "WORKER_CLOSING", "WORKER_CLOSE_TIMEOUT", "WORKER_LIMIT",
                "NO_PERMISSION", "INVALID_TICKET", "SERVICE_STOPPED", "SAVE_FAILED", "SAVE_NOT_ACKNOWLEDGED", "VERIFIER_BUSY")) {
            worker.reply = envelope(false, null); worker.reply.put("code", code);
            worker.reply.put("message", "worker-secret: close the human editor and retry office_read");
            for (String tool : Arrays.asList("office_read", "office_screenshot", "office_verify")) {
                if ("office_verify".equals(tool) && !Arrays.asList("DOCUMENT_BUSY", "WORKER_CLOSING",
                        "WORKER_CLOSE_TIMEOUT", "WORKER_LIMIT").contains(code)) continue;
                int before = worker.calls;
                ToolResult result = registry.execute(tool, target(), false);
                check("safe actionable failure for " + tool + " " + code, !result.success && result.error.contains(code)
                        && result.error.contains("停止重复调用") && !result.error.contains("office_read")
                        && !JSON.toJSONString(result).contains("worker-secret") && worker.calls == before + 1);
                if ("DOCUMENT_BUSY".equals(code)) check("busy identifies AI chat and save-close state " + tool,
                        result.error.contains("其他 AI 聊天") && result.error.contains("保存关闭")
                        && result.error.contains("人工网页编辑器无需关闭") && result.error.contains("自动交接")
                        && result.error.contains("等待占用聊天任务结束") && result.error.contains("停止该任务")
                        && result.error.contains("停止重复调用和重复读取") && !result.error.contains("结束协作")
                        && !result.error.contains("请回到"));
            }
        }
        for (String code : Arrays.asList("UNRECOGNIZED_FAILURE", "worker-secret: private ticket")) {
            worker.reply = envelope(false, null); worker.reply.put("code", code); worker.reply.put("message", "worker-secret");
            ToolResult result = registry.execute("office_read", target(), false);
            check("unknown read failure does not leak or request readback", !result.success
                    && !result.error.contains("worker-secret") && !result.error.contains("office_read"));
        }
        for (String tool : Arrays.asList("office_read", "office_screenshot", "office_verify")) {
            for (JSONObject malformed : Arrays.asList(new JSONObject(), JSON.parseObject("{success:'true',data:{}}"),
                    JSON.parseObject("{success:true,data:[]}"))) {
                worker.reply = malformed;
                check("malformed non-write receipt stays failed " + tool, !registry.execute(tool, target(), false).success);
            }
            worker.reply = null;
            check("null non-write receipt stays failed " + tool, !registry.execute(tool, target(), false).success);
            if ("office_verify".equals(tool)) continue;
            for (Exception failure : Arrays.asList(new IOException("worker-secret"), new IllegalArgumentException("worker-secret"))) {
                worker.failure = failure;
                ToolResult result = registry.execute(tool, target(), false);
                check("non-write exception is safe and does not request read retry " + tool, !result.success
                        && !result.error.contains("worker-secret") && !result.error.contains("office_read"));
            }
            worker.failure = null;
        }
        JSONObject args = edit(op("set_paragraph_text", "paragraph", 0, "text", "new"));
        worker.reply = envelope(false, null); worker.reply.put("code", "DOCUMENT_BUSY"); worker.reply.put("message", "worker-secret");
        ToolResult busyEdit = registry.execute("office_edit", args, false);
        check("busy edit retains unknown receipt and safe lifecycle guidance", !busyEdit.success
                && busyEdit.error.contains("其他 AI 聊天") && busyEdit.error.contains("停止重复调用")
                && busyEdit.error.contains("文档恢复可读取后") && busyEdit.error.contains("禁止自动重试")
                && "WRITE_RECEIPT_UNKNOWN".equals(busyEdit.verification.getString("reason"))
                && "unknown".equals(((JSONObject) busyEdit.data).getJSONArray("results").getJSONObject(0).getString("status"))
                && !JSON.toJSONString(busyEdit).contains("worker-secret"));
        worker.reply = envelope(false, null); worker.reply.put("code", "CONFLICT");
        ToolResult conflict = registry.execute("office_edit", args, false);
        check("unknown edit still requires reconciliation before further writes", !conflict.success
                && conflict.error.contains("office_read") && conflict.error.contains("禁止自动重试")
                && "WRITE_RECEIPT_UNKNOWN".equals(conflict.verification.getString("reason")));
    }

    private static void testVerificationDiagnostics() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        check("preservation checks require baseline and final observations", registry.find("office_verify").description.contains("编辑前读取所需基线")
                && registry.find("office_verify").description.contains("其他表已核对"));
        for (String source : new String[]{"COLLABORATIVE_SNAPSHOT", "REPOSITORY_FILE"}) {
            JSONObject receipt = JSON.parseObject("{document:{},saveAcknowledged:true,verification:{status:'VERIFIED'}}");
            receipt.put("source", source); receipt.put("repositoryUpdated", "REPOSITORY_FILE".equals(source));
            worker.reply = envelope(true, receipt);
            ToolResult result = registry.execute("office_verify", target(), false);
            check("snapshot persistence explanation is source-specific " + source, result.success
                    && result.summary.contains("服务器已保存增量") == "COLLABORATIVE_SNAPSHOT".equals(source)
                    && source.equals(((JSONObject)result.data).getString("source")));
        }
        String[][] diagnostics = {
            {"SNAPSHOT_MISMATCH", "快照内容与当前观察不一致"},
            {"VERIFICATION_MEMORY_LIMIT", "独立文档核验超过 512 MiB 堆内存上限；已完成的编辑保留"},
            {"VERIFICATION_TIMEOUT", "独立文档核验超过时间上限；已完成的编辑保留"},
            {"SNAPSHOT_TOO_LARGE", "文档快照超过 64 MiB 核验上限"},
            {"SAVE_NOT_ACKNOWLEDGED", "编辑器尚未确认增量保存，无法核验快照"},
            {"VERIFIER_BUSY", "已有文档正在独立核验；本次没有重复执行编辑"}
        };
        for (String[] diagnostic : diagnostics) {
            worker.reply = envelope(false, JSON.parseObject("{document:{},verification:{status:'INCOMPLETE'}}"));
            worker.reply.put("code", diagnostic[0]); worker.reply.put("message", diagnostic[1]);
            ToolResult result = registry.execute("office_verify", target(), false);
            check("verification preserves its diagnostic " + diagnostic[0], !result.success
                    && result.error.contains(diagnostic[0]) && result.error.contains(diagnostic[1])
                    && result.error.contains("不要重放已成功的编辑") && !result.error.contains("停止重复调用")
                    && ((JSONObject) result.data).getJSONObject("document").containsKey("capabilities"));
        }
        worker.failure = new IOException("verification diagnostic");
        ToolResult failed = registry.execute("office_verify", target(), false);
        check("verification exception retains original diagnostic", !failed.success
                && failed.error.contains("未确认交付文件：verification diagnostic"));
    }

    private static void testSpreadsheetCapabilityLimits() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        for (String tool : Arrays.asList("office_read", "office_edit")) {
            String description = registry.find(tool).description;
            check("initial description explains XLSX structural limits " + tool,
                    description.contains("rowReadExpected"));
        }
        JSONObject args = target(); args.put("name", "data.xlsx"); worker.reply = envelope(true, new JSONObject());
        ToolResult read = registry.execute("office_read", args, false);
        JSONObject capabilities = ((JSONObject) read.data).getJSONObject("capabilities");
        check("XLSX capabilities distinguish clearing from deleting rows", read.success
                && capabilities.getJSONArray("operations").contains("clear_range")
                && capabilities.getJSONArray("operations").contains("delete_rows")
                && capabilities.getJSONArray("limits").toJSONString().contains("被移动区域的后续编辑")
                && capabilities.getJSONArray("limits").toJSONString().contains("10000")
                && capabilities.getJSONArray("limits").toJSONString().contains("不会删除整行或移动后续行"));
        for (String operation : Arrays.asList("insert_rows", "insert_columns", "delete_columns", "add_sheet", "sort_range", "set_autofilter",
                "freeze_panes", "merge_cells", "add_conditional_format", "insert_chart"))
            check("XLSX capabilities list structure operation " + operation, capabilities.getJSONArray("operations").contains(operation));
        JSONObject sort = edit(JSON.parseObject("{op:'sort_range',sheetId:'6',sheet:'销售明细',range:'A1:G49',keys:[{column:'D',order:'descending'}],hasHeader:true,expected:'x'}"));
        sort.put("name", "data.xlsx");
        String sortPreview = OfficeToolFactory.opsPreview(sort);
        check("sort preview names the sheet and order in plain language", sortPreview.contains("「销售明细」") && sortPreview.contains("D 列从大到小") && sortPreview.contains("表头保持不动"));
        worker.reply = envelope(true, receipts(sort, "applied"));
        ToolResult sorted = registry.execute("office_edit", sort, false);
        check("sort receipt warns against citing old formula results", sorted.success && sorted.summary.contains("旧的公式计算值")
                && sorted.summary.contains("若答复需要引用具体计算结果") && sorted.summary.contains("office_read"));
        JSONObject rule = edit(JSON.parseObject("{op:'add_conditional_format',sheetId:'6',range:'A2:G49',rule:{type:'expression',formula1:'=$D2<$E2'},format:{fill:'#FFC7CE'},expected:'x'}"));
        rule.put("name", "data.xlsx");
        check("conditional format preview explains the rule", OfficeToolFactory.opsPreview(rule).contains("随数据自动更新"));
        JSONObject missingFormat = edit(JSON.parseObject("{op:'add_conditional_format',sheetId:'6',range:'A2:G49',rule:{type:'expression',formula1:'=$D2<$E2'},expected:'x'}"));
        missingFormat.put("name", "data.xlsx"); reject(registry, worker, new Client(), missingFormat);
        for (String operation : Arrays.asList("insert_row", "delete_row", "insert_column", "delete_column")) {
            JSONObject invalid = edit(JSON.parseObject("{op:'" + operation + "',sheetId:'sheet-1',row:1,column:1,expected:'x'}"));
            invalid.put("name", "data.xlsx"); reject(registry, worker, new Client(), invalid);
        }
    }

    private static void testSpreadsheetP1Contracts() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        ToolDefinition tool = registry.find("office_edit");
        JSONArray schemas = tool.parameters.getJSONObject("properties").getJSONObject("ops").getJSONObject("items").getJSONArray("oneOf");
        String[][] cases = {
            {"{op:'delete_sheet',sheetId:'old',sheet:'十月草稿',expected:'content-proof'}", "sheets", "删除整个工作表「十月草稿」", "#REF!"},
            {"{op:'move_sheet',sheetId:'helper',sheet:'参数',toIndex:0,expected:'book-proof'}", "workbookExpected", "第 1 张"},
            {"{op:'copy_sheet',sheetId:'expenses',sheet:'费用',name:'备份',toIndex:3,expected:'content-proof'}", "sheets", "复制工作表「费用」为「备份」", "第 4 张"},
            {"{op:'set_sheet_properties',sheetId:'helper',sheet:'参数',hidden:true,tabColor:'none',expected:'sheet-proof'}", "sheets", "隐藏工作表", "清除标签颜色"},
            {"{op:'set_data_validation',sheetId:'expenses',sheet:'费用',range:'E2:E9',expected:'validation-proof',rule:{type:'list',items:['待复核','已复核'],allowBlank:true,inCellDropdown:true,inputMessage:{title:'状态'},errorAlert:{style:'stop',text:'请选择状态'}}}", "validationExpected", "E2:E9", "待复核、已复核", "允许空白", "请选择状态"},
            {"{op:'remove_data_validation',sheetId:'expenses',range:'E2:E9',expected:'validation-proof'}", "validationExpected", "移除工作表", "保留单元格内容"},
            {"{op:'set_cell_hyperlink',sheetId:'expenses',sheet:'费用',cell:'G2',expected:'cell-proof',url:'https://example.com/receipt',displayText:'对账单',tooltip:'原件'}", "cells", "https://example.com/receipt", "对账单", "原件"},
            {"{op:'set_chart',sheetId:'expenses',sheet:'费用',chartId:'chart-1',chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',dataRange:'A2:B6',categoryRange:'D3:D6',chartType:'line',title:'实际支出',legend:'bottom',anchor:'G4',width:160,height:90}", "structure.charts", "A2:B6", "D3:D6", "折线图", "实际支出", "图例置于下方", "G4", "160 毫米", "90 毫米"},
            {"{op:'delete_chart',sheetId:'expenses',sheet:'费用',chartId:'chart-2',chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}", "structure.charts", "chart-2", "保留源数据"},
            {"{op:'add_cell_note',sheetId:'expenses',cell:'E4',expected:'cell-proof',text:'请核对凭证'}", "cells", "添加工作表", "请核对凭证"},
            {"{op:'edit_cell_note',sheetId:'expenses',cell:'E4',expected:'note-proof',text:'已取得凭证'}", "comments", "修改工作表", "已取得凭证"},
            {"{op:'delete_cell_note',sheetId:'expenses',cell:'E4',expected:'note-proof'}", "comments", "删除工作表", "单元格批注"},
            {"{op:'set_sheet_properties',sheetId:'helper',sheet:'参数',hidden:'veryHidden',expected:'sheet-proof'}", "sheets", "深度隐藏工作表"},
            {"{op:'set_filter_criteria',sheetId:'orders',filterColumn:'D',criteria:{values:['华东']},expected:'filter-proof'}", "structure.filter", "D", "华东"},
            {"{op:'set_filter_criteria',sheetId:'orders',tableName:'采购表',filterColumn:'B',criteria:{values:['华兴供应']},expected:'table-filter-proof'}", "tables[].filter.expected", "采购表", "华兴供应"},
            {"{op:'clear_filter_criteria',sheetId:'orders',expected:'filter-proof'}", "structure.filter", "全部"},
            {"{op:'set_print_settings',sheetId:'orders',orientation:'landscape',paperSize:'A4',fit:{wide:1,tall:0},expected:'print-proof'}", "pageSetup", "A4", "landscape"},
            {"{op:'set_outline',sheetId:'orders',axis:'row',start:4,end:4,outlineAction:'collapse',expected:'outline-proof'}", "outline.expected", "折叠", "4–4"},
            {"{op:'add_defined_name',sheetId:'orders',nameScope:'workbook',definedName:'季度费用',reference:'Orders!$E$14',expected:'names-proof'}", "definedNamesExpected", "季度费用", "Orders!$E$14"},
            {"{op:'set_cell_format',sheetId:'orders',cell:'A2',richText:[{text:'审计费用',underline:'double',bold:true}],expected:'cell-proof'}", "cells", "审计费用", "双下划线"},
            {"{op:'set_conditional_format',sheetId:'detail',ruleId:'rate-rule',range:'C3:C6',rule:{type:'cellIs',operator:'lessThan',formula1:'=0.85'},format:{fill:'#FFC000'},expected:'rule-proof'}", "structure.conditionalFormats", "rate-rule", "C3:C6", "小于 0.85", "#FFC000"},
            {"{op:'delete_conditional_format',sheetId:'detail',ruleId:'text-rule',expected:'rule-proof'}", "structure.conditionalFormats", "删除", "text-rule"},
            {"{op:'set_chart',sheetId:'expenses',chartId:'chart-1',chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',seriesStyles:[{seriesIndex:0,fill:'#1F4E79',dash:'dash',marker:false}],axisStyles:[{axisIndex:1,numberFormat:'0',min:0}]}", "structure.charts", "#1F4E79", "线型 dash", "隐藏数据标记", "数字格式 0", "最小值 0"},
            {"{op:'insert_cells',sheetId:'expenses',range:'G2:H2',shift:'right',expected:'range-proof'}", "rangeEditExpected", "插入", "向右"},
            {"{op:'delete_cells',sheetId:'expenses',range:'G3:H3',shift:'up',expected:'range-proof'}", "rangeEditExpected", "删除", "向上"},
            {"{op:'copy_range',sheetId:'expenses',range:'A1:E1',destinationSheetId:'template',destination:'A3',pasteMode:'formats',transpose:true,expected:'range-proof'}", "rangeEditExpected", "仅粘贴格式", "转置"},
            {"{op:'cut_range',sheetId:'expenses',range:'G1:H3',destinationSheetId:'expenses',destination:'J1',expected:'range-proof'}", "rangeEditExpected", "剪切", "J1"},
            {"{op:'fill_series',sheetId:'expenses',seedRange:'A10:A11',range:'A10:A16',fillMode:'series',expected:'range-proof'}", "rangeEditExpected", "A10:A11", "A10:A16"},
            {"{op:'replace_matches',find:{text:'华信科技',wholeCell:true},replacement:'华信数智',matchCells:[{sheetId:'expenses',cell:'B3'}],expected:'matches-proof'}", "find", "华信科技", "华信数智", "1 个指定单元格"},
            {"{op:'set_range_format',sheetId:'staff',range:'D3:D10',locked:false,expected:'cells'}", "rangeExpected", "解锁"},
            {"{op:'set_cell_format',sheetId:'staff',cell:'D3',locked:false,expected:'cell-proof'}", "cells", "解锁"},
            {"{op:'set_range_format',sheetId:'orders',range:'A2:A3',richText:[{text:'订单',bold:true}],expected:'range-proof'}", "rangeExpected", "订单"},
            {"{op:'create_excel_table',sheetId:'orders',range:'A1:G19',tableName:'采购表',tableStyle:'TableStyleMedium2',expected:'structure-proof'}", "structure.expected", "采购表", "TableStyleMedium2"},
            {"{op:'set_excel_table',sheetId:'orders',tableName:'采购表',totalRow:true,totalFunctions:[{columnName:'金额',function:'sum'}],expected:'table-proof'}", "structure.tables", "汇总行", "金额"},
            {"{op:'create_pivot_table',sheetId:'summary',anchor:'A3',sourceTable:'采购表',rowFields:['供应商'],valueFields:[{field:'金额',function:'sum'}],expected:'pivot-placement'}", "structure.expected", "数据透视表", "供应商"},
            {"{op:'set_pivot_fields',sheetId:'summary',pivotName:'PivotTable1',columnFields:[],expected:'pivot-proof'}", "structure.pivots", "PivotTable1"},
            {"{op:'set_sheet_protection',sheetId:'staff',enabled:true,allow:{autoFilter:true},expected:'sheet'}", "protection.expected", "保护工作表"},
            {"{op:'set_workbook_protection',enabled:true,expected:'book'}", "workbookProtection.expected", "开启工作簿结构保护"},
            {"{op:'insert_sheet_text_box',sheetId:'staff',anchor:'A12',width:75,height:10,text:'交给人事',expected:'drawings'}", "drawingsExpected", "文本框", "交给人事"},
            {"{op:'set_sheet_drawing',sheetId:'staff',drawingId:'logo',width:30,expected:'drawing-proof'}", "drawings", "30 毫米"},
            {"{op:'delete_sheet_drawing',sheetId:'staff',drawingId:'logo',expected:'drawing-proof'}", "drawings", "logo"}
        };
        JSONObject read = target(); read.put("name", "expenses.xlsx"); read.put("range", "A1:G9");
        worker.reply = envelope(true, JSON.parseObject("{range:'A1:G9',sheets:[{id:'expenses',index:0,hidden:false,tabColor:null}],"
                + "cells:[{address:'G2',hyperlink:{url:'https://example.com/receipt'}}],comments:[{cell:'F2',text:'请补发票'}],"
                + "dataValidations:[],validationExpected:'v',structure:{charts:[{id:'chart-1',expected:'c'}]}}"));
        ToolResult observed = registry.execute("office_read", read, false);
        check("reads surface worksheet properties, annotations, validation and chart identities", observed.success
                && observed.summary.contains("\"tabColor\":null") && observed.summary.contains("请补发票")
                && observed.summary.contains("https://example.com/receipt") && observed.summary.contains("validationExpected") && observed.summary.contains("chart-1"));
        JSONObject observation = (JSONObject) observed.data;
        JSONArray offered = observation.getJSONObject("capabilities").getJSONArray("operations");
        check("no XLSX comment writes are advertised", !offered.contains("add_comment") && !offered.contains("add_cell_comment"));
        for (String[] example : cases) {
            JSONObject operation = JSON.parseObject(example[0]); String name = operation.getString("op");
            if (Arrays.asList("set_data_validation", "remove_data_validation").contains(name))
                operation.put("expected", observation.getString("validationExpected"));
            JSONObject schema = schemas.stream().map(value -> (JSONObject) value).filter(candidate -> "xlsx".equals(candidate.getString("x-office-format")) && candidate.getJSONObject("properties")
                    .getJSONObject("op").getJSONArray("enum").contains(name)).findFirst().orElseThrow(AssertionError::new);
            String precondition = operation.containsKey("chartExpected") ? "chartExpected" : "expected";
            check("XLSX operation advertises its exact signature source " + name, offered.contains(name)
                    && "xlsx".equals(schema.getString("x-office-format")) && !schema.getBooleanValue("additionalProperties")
                    && schema.getJSONArray("required").containsAll(Arrays.asList("op", precondition))
                    && schema.getJSONObject("properties").containsKey("sheetId") == !Arrays.asList("set_workbook_protection", "replace_matches").contains(name)
                    && schema.getJSONObject("properties").getJSONObject(precondition).getString("description").contains(example[1]));
            JSONObject args = spreadsheetEdit(operation);
            String preview = tool.confirmDetail.render(args);
            check("confirmation shows the actual changes " + name, tool.isWrite && tool.needsConfirm
                    && Arrays.stream(example, 2, example.length).allMatch(preview::contains) && !preview.contains(operation.getString(precondition)));
            JSONObject receipt = receipts(args, "applied");
            worker.reply = envelope(true, receipt);
            check("valid XLSX operation reaches the editor boundary " + name, registry.execute("office_edit", args, false).success
                    && worker.args.getJSONArray("ops").getJSONObject(0).equals(operation));
        }
        for (String invalid : Arrays.asList(
                "{op:'insert_cells',sheetId:'old',range:'A1',shift:'left',expected:'x'}",
                "{op:'cut_range',sheetId:'old',range:'A1',destinationSheetId:'old',destination:'B1',pasteMode:'formats',expected:'x'}",
                "{op:'fill_series',sheetId:'old',range:'A1:A5',seedRange:'A1:A2',fillMode:'month',expected:'x'}",
                "{op:'delete_sheet',sheetId:'old'}",
                "{op:'move_sheet',sheetId:'old',toIndex:-1,expected:'x'}",
                "{op:'copy_sheet',sheetId:'old',name:'备份',toIndex:0.5,expected:'x'}",
                "{op:'set_sheet_properties',sheetId:'old',hidden:'hidden',expected:'x'}",
                "{op:'set_filter_criteria',sheetId:'orders',filterColumn:'D',criteria:{comparison:'greaterThan'},expected:'x'}",
                "{op:'set_print_settings',sheetId:'orders',scalePercent:80,fit:{wide:1,tall:0},expected:'x'}",
                "{op:'set_conditional_format',sheetId:'detail',ruleId:'rate-rule',expected:'x'}",
                "{op:'delete_conditional_format',sheetId:'detail',expected:'x'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',title:'新标题',chartExpected:'xlsx-structure-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',axisStyles:[{axisIndex:0,min:'0'}],chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',seriesStyles:[{seriesIndex:0,fill:'#1F4E79'},{seriesIndex:0,fill:'#1F4E79'}],chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}",
                "{op:'set_sheet_properties',sheetId:'old',tabColor:'blue',expected:'x'}",
                "{op:'set_sheet_properties',sheetId:'old',expected:'x'}",
                "{op:'set_data_validation',sheetId:'old',range:'E2:E9',rule:{type:'list',items:['待复核'],sourceRange:'A2:A3'},expected:'x'}",
                "{op:'set_data_validation',sheetId:'old',range:'E2:E9',rule:{type:'list',items:['待复核'],errorAlert:{style:'none'}},expected:'x'}",
                "{op:'set_data_validation',sheetId:'old',range:'E2:E9',rule:{type:'decimal',operator:'between',formula1:2},expected:'x'}",
                "{op:'set_cell_hyperlink',sheetId:'old',cell:'G2',url:'javascript:void(0)',expected:'x'}",
                "{op:'set_cell_hyperlink',sheetId:'old',cell:'G2',url:'https://example.com',location:'费用!A1',expected:'x'}",
                "{op:'set_cell_hyperlink',sheetId:'old',cell:'G2',remove:true,displayText:'改字',expected:'x'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',legend:'overlay',chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',seriesInRows:true,chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}",
                "{op:'set_chart',sheetId:'old',chartId:'chart-1',chartExpected:'xlsx-chart-v1:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'}")) {
            reject(registry, worker, client, spreadsheetEdit(JSON.parseObject(invalid)));
        }
        JSONObject wrongFormat = spreadsheetEdit(JSON.parseObject(cases[0][0])); wrongFormat.put("name", "report.docx");
        reject(registry, worker, client, wrongFormat);

        JSONObject edited = spreadsheetEdit(JSON.parseObject(cases[2][0]), JSON.parseObject(cases[4][0]),
                JSON.parseObject("{op:'set_cell_hyperlink',sheetId:'expenses',cell:'G2',expected:'cell-proof',remove:true}"),
                JSON.parseObject(cases[7][0]), JSON.parseObject(cases[13][0]));
        JSONObject data = receipts(edited, "applied", "applied", "applied", "applied", "applied");
        JSONArray results = data.getJSONArray("results");
        results.getJSONObject(0).putAll(JSON.parseObject("{sheetId:'new',sourceSheetId:'expenses',sheet:'备份',sheetIndex:3}"));
        results.getJSONObject(1).putAll(JSON.parseObject("{range:'E2:E9',dataValidations:[{ranges:['E2:E9'],rule:{type:'list'}}]}"));
        results.getJSONObject(2).putAll(JSON.parseObject("{cell:'G2',hyperlink:null,displayText:'报销说明'}"));
        results.getJSONObject(3).putAll(JSON.parseObject("{chartId:'chart-1',chart:{id:'chart-1',dataRange:'A2:B6'}}"));
        results.getJSONObject(4).putAll(JSON.parseObject("{filter:{range:'A1:D5',criteria:{D:{values:['华东']}},filteredRows:[3,5]},filteredRowCount:2}"));
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", edited, false);
        check("XLSX operation receipts keep normalized facts and distinguish sheet position from operation sequence",
                result.success && ((JSONObject) result.data).getJSONArray("results").equals(results));
        JSONObject failed = spreadsheetEdit(JSON.parseObject(cases[7][0]), JSON.parseObject(cases[0][0]), JSON.parseObject(cases[4][0]));
        JSONObject failedData = receipts(failed, "failed", "failed", "failed");
        failedData.getJSONArray("results").getJSONObject(0).put("code", "Cannot read properties of null");
        failedData.getJSONArray("results").getJSONObject(1).put("code", "CONFLICT");
        failedData.getJSONArray("results").getJSONObject(2).put("code", "CONFLICT");
        worker.reply = envelope(false, failedData);
        JSONArray failures = ((JSONObject) registry.execute("office_edit", failed, false).data).getJSONArray("results");
        check("XLSX native exceptions have an actionable sanitized failure", "EDITOR_OPERATION_FAILED".equals(failures.getJSONObject(0).getString("code"))
                && failures.getJSONObject(0).getString("message").contains("读取"));
        check("XLSX sheet conflict points to sheet inventory expected", failures.getJSONObject(1).getString("message").contains("sheets"));
        String validationConflict = failures.getJSONObject(2).getString("message");
        check("XLSX validation conflict points to the sheet-wide signature from any range",
                validationConflict.contains("目标工作表的任意区域") && validationConflict.contains("validationExpected"));
    }

    private static void testDashboardConditionalBatch() throws Exception {
        Worker worker = new Worker();
        ToolRegistry registry = registry(worker, new Client());
        JSONObject request = JSON.parseObject("{\"vid\":1,\"path\":\"\",\"ops\":[{\"op\":\"set_conditional_format\",\"expected\":\"xlsx-cf-v1:3fec6e46dab9f0dcb8afbd3ea3f1b3718a28f45620a3b20ad25bbf9462fa9272\",\"format\":{\"fill\":\"#FFC000\"},\"range\":\"C3:C6\",\"rule\":{\"formula1\":\"=0.85\",\"type\":\"cellIs\",\"operator\":\"lessThan\"},\"sheetId\":\"55\",\"sheet\":\"明细\",\"ruleId\":\"56\"},"
                + "{\"op\":\"delete_conditional_format\",\"expected\":\"xlsx-cf-v1:ffa5cdd0a86ee656463c8bf5cabdd86909eb17375f2c7e8516d81fc5c6692afa\",\"sheetId\":\"55\",\"sheet\":\"明细\",\"ruleId\":\"57\"}],\"name\":\"journey-2026-11-22T08-45-47-349Z-a432ba-xlsx-ops-dashboard-tidy.xlsx\"}");
        worker.reply = envelope(true, receipts(request, "applied", "applied"));
        ToolResult result = registry.execute("office_edit", request, false);
        check("The dashboard conditional-only batch reaches the worker: " + result.error,
                result.success && request.equals(worker.args));
        final JSONObject[] approved = {null};
        final String[] preview = {null};
        registry.setConfirmGate(new WriteConfirmGate() {
            @Override public boolean confirm(String tool, JSONObject args) { throw new AssertionError("Preview overload skipped"); }
            @Override public boolean confirm(String tool, JSONObject args, String detail) {
                approved[0] = args;
                preview[0] = detail;
                return true;
            }
        });
        for (String extra : Arrays.asList("{chartId:null}", "{chartExpected:''}")) {
            JSONObject invocation = JSON.parseObject(request.toJSONString());
            invocation.getJSONArray("ops").getJSONObject(0).putAll(JSON.parseObject(extra));
            JSONObject call = new JSONObject();
            call.put("name", "office_edit");
            call.put("arguments", invocation);
            String response = "<tool_call>" + JSON.toJSONString(call,
                    com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue) + "</tool_call>";
            final JSONObject[] traced = {null};
            final ToolResult[] executed = {null};
            ToolUseLoop loop = new ToolUseLoop(messages -> traced[0] == null ? response : "已更新条件格式。", null, registry, false);
            boolean success = loop.runStreaming("更新看板条件格式", null, new ToolUseLoop.StreamSink() {
                @Override public void onToolCall(ToolCall tool) { traced[0] = JSON.parseObject(JSON.toJSONString(tool.arguments,
                        com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue)); }
                @Override public void onToolResult(ToolCall tool, ToolResult result) { executed[0] = result; }
            }).success;
            check("Empty foreign fields are omitted from the trace, approval and execution: " + extra,
                    success && request.equals(traced[0]) && request.equals(approved[0])
                    && executed[0] != null && executed[0].success
                    && preview[0] != null && preview[0].contains("#FFC000") && request.equals(worker.args),
                    "trace=" + traced[0] + ", approved=" + approved[0] + ", preview=" + preview[0]
                    + ", result=" + (executed[0] == null ? null : executed[0].error));
        }
        request.getJSONArray("ops").getJSONObject(0).put("chartExpected", "other-operation-signature");
        int calls = worker.calls;
        ToolResult invalid = registry.execute("office_edit", request, false);
        check("Nonempty foreign fields retain the original validation error",
                !invalid.success && invalid.error.startsWith("set_conditional_format 不支持的操作参数：chartExpected")
                && worker.calls == calls);
    }

    private static JSONObject spreadsheetEdit(JSONObject... operations) {
        JSONObject args = edit(operations); args.put("name", "expenses.xlsx"); return args;
    }

    private static void testDeleteRowsContract() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject schema = null;
        for (Object candidate : registry.find("office_edit").parameters.getJSONObject("properties")
                .getJSONObject("ops").getJSONObject("items").getJSONArray("oneOf")) {
            JSONObject item = (JSONObject) candidate;
            if (item.getJSONObject("properties").getJSONObject("op").getJSONArray("enum").contains("delete_rows")) schema = item;
        }
        check("delete_rows schema is XLSX-only and rejects extra selectors", schema != null
                && "xlsx".equals(schema.getString("x-office-format")) && !schema.getBooleanValue("additionalProperties")
                && schema.getJSONArray("required").containsAll(Arrays.asList("op", "sheetId", "row", "count", "expected"))
                && schema.getJSONArray("required").size() == 5 && schema.getJSONObject("properties").size() == 6);
        JSONObject properties = schema.getJSONObject("properties");
        check("delete_rows publishes integer bounds and structural signature source",
                "integer".equals(properties.getJSONObject("row").getString("type"))
                && properties.getJSONObject("row").getIntValue("minimum") == 1
                && properties.getJSONObject("row").getIntValue("maximum") == 1048576
                && "integer".equals(properties.getJSONObject("count").getString("type"))
                && properties.getJSONObject("count").getIntValue("minimum") == 1
                && properties.getJSONObject("count").getIntValue("maximum") == 1000
                && properties.getJSONObject("expected").getString("description").contains("rowReadExpected"));
        JSONObject operation = JSON.parseObject("{op:'delete_rows',sheetId:'sheet-1',row:3,count:2,expected:'xlsx-delete-rows-v1:opaque'}");
        JSONObject args = edit(operation); args.put("name", "data.xlsx");
        String preview = OfficeToolFactory.opsPreview(args);
        check("delete_rows preview explains full-row scope and movement without token", preview.contains("sheet-1")
                && preview.contains("第 3–4 行") && preview.contains("整行删除")
                && preview.contains("上移") && preview.contains("公式") && !preview.contains("opaque"));
        for (JSONObject accepted : Arrays.asList(operation,
                JSON.parseObject("{op:'delete_rows',sheetId:'sheet-1',sheet:'明细',row:1,count:1000,expected:'token'}"),
                JSON.parseObject("{op:'delete_rows',sheetId:'sheet-1',row:1048576,count:1,expected:'token'}"),
                JSON.parseObject("{op:'delete_rows',sheetId:'sheet-1',row:1047577,count:1000,expected:'token'}"))) {
            JSONObject valid = edit(accepted); valid.put("name", "data.XLSX");
            worker.reply = envelope(true, receipts(valid, "applied"));
            check("delete_rows valid contract dispatches unchanged: " + accepted, registry.execute("office_edit", valid, false).success
                    && "exec".equals(worker.action) && accepted.equals(worker.args.getJSONArray("ops").getJSONObject(0)));
        }
        for (String missing : Arrays.asList("sheetId", "row", "count", "expected")) {
            JSONObject invalid = JSON.parseObject(operation.toJSONString()); invalid.remove(missing);
            JSONObject bad = edit(invalid); bad.put("name", "data.xlsx"); reject(registry, worker, client, bad);
        }
        for (String field : Arrays.asList("row", "count")) {
            for (Object value : Arrays.asList(0, -1, 1.5, "2", true, 2147483648L)) {
                JSONObject invalid = JSON.parseObject(operation.toJSONString()); invalid.put(field, value);
                JSONObject bad = edit(invalid); bad.put("name", "data.xlsx"); reject(registry, worker, client, bad);
            }
        }
        for (JSONObject mutation : Arrays.asList(
                JSON.parseObject("{count:1001}"), JSON.parseObject("{row:1048577}"),
                JSON.parseObject("{row:1048576,count:2}"), JSON.parseObject("{row:1047578,count:1000}"),
                JSON.parseObject("{sheetId:''}"), JSON.parseObject("{sheet:''}"),
                JSON.parseObject("{expected:''}"), JSON.parseObject("{expected:123}"),
                JSON.parseObject("{cell:'A3'}"), JSON.parseObject("{range:'A3:G4'}"),
                JSON.parseObject("{column:1}"), JSON.parseObject("{rangeExpected:'range'}"))) {
            JSONObject invalid = JSON.parseObject(operation.toJSONString()); invalid.putAll(mutation);
            JSONObject bad = edit(invalid); bad.put("name", "data.xlsx"); reject(registry, worker, client, bad);
        }
        for (String format : Arrays.asList("docx", "pptx")) {
            JSONObject bad = edit(operation); bad.put("name", "data." + format); reject(registry, worker, client, bad);
            JSONObject read = target(); read.put("name", "data." + format); worker.reply = envelope(true, new JSONObject());
            ToolResult result = registry.execute("office_read", read, false);
            check("delete_rows is not advertised for " + format, result.success
                    && !((JSONObject) result.data).getJSONObject("capabilities")
                    .getJSONArray("operations").contains("delete_rows"));
        }
        JSONObject read = target(); read.put("name", "data.xlsx"); read.put("range", "A3:G4"); read.put("sheetId", "sheet-1");
        worker.reply=envelope(true,JSON.parseObject("{sheet:{id:'sheet-1'},range:'A1',cells:[{address:'A1',value:7,formula:null,mergedRange:null,format:{fill:null}}]}"));
        ToolResult noFormula=registry.execute("office_read",read,false);
        JSONObject shown=JSON.parseObject(noFormula.summary.substring(noFormula.summary.indexOf('\n')+1));
        check("model receives explicit formula and merge absence",shown.getJSONArray("cells").getJSONObject(0).containsKey("formula")
                && shown.getJSONArray("cells").getJSONObject(0).containsKey("mergedRange"));

        for (JSONObject deletion : Arrays.asList(
                JSON.parseObject("{row:3,count:2,expected:'xlsx-delete-rows-v1:opaque'}"),
                JSON.parseObject("{supported:false,code:'UNSUPPORTED_ROW_STRUCTURE'}"))) {
            JSONObject document = JSON.parseObject("{sheet:{id:'sheet-1'},cells:[]}"); document.put("deleteRows", deletion);
            worker.reply = envelope(true, document);
            ToolResult result = registry.execute("office_read", read, false);
            check("read preserves deleteRows signature or unsupported diagnostic", result.success
                    && deletion.equals(((JSONObject) result.data).getJSONObject("deleteRows")));
        }
    }

    private static void testValidationAndPreview() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject formatted = op("set_text_format", "paragraph", 3, "font", "Arial", "color", "#A0b1C2", "size", 12.5,
                "start", 1, "end", 3); formatted.put("expectedText", "A😀B");
        JSONObject args = edit(formatted, op("set_paragraph_format", "paragraph", 3, "heading", 2, "line", 1.5),
                op("set_table_cell_text", "table", 4, "row", 1, "col", 2, "text", "new"));
        worker.reply = envelope(true, receipts(args, "applied", "applied", "applied"));
        final String[] preview = {null}; final boolean[] approve = {false};
        registry.setConfirmGate(new WriteConfirmGate() {
            @Override public boolean confirm(String tool, JSONObject arguments) { throw new AssertionError("Preview overload skipped"); }
            @Override public boolean confirm(String tool, JSONObject arguments, String detail) {
                preview[0] = detail; return approve[0];
            }
        });
        ToolResult denied = registry.execute("office_edit", args, false);
        check("rejection executes nothing", denied.rejectedByUser && worker.calls == 0 && client.downloads == 0);
        check("confirmation previews each op by content in plain units", preview[0].contains("3.") && preview[0].contains("#A0b1C2")
                && preview[0].contains("Arial") && preview[0].contains("「😀」") && preview[0].contains("2 级标题") && preview[0].contains("1.5 倍行距")
                && preview[0].contains("第 2 行第 3 列") && preview[0].contains("「new」") && preview[0].contains("report.docx")
                && !preview[0].contains("twips") && !preview[0].contains("索引") && !preview[0].contains("UTF-16"), preview[0]);
        approve[0] = true;
        check("valid UTF-16 exclusive range reaches worker", registry.execute("office_edit", args, false).success
                && worker.args.getJSONArray("ops").getJSONObject(0).getIntValue("end") == 3);
        registry.setPermissionContext(new PermissionContext(PermissionMode.PLAN, null)); int before = worker.calls;
        check("plan mode blocks mutation before worker", !registry.execute("office_edit", args, false).success && worker.calls == before);
        registry.setPermissionContext(null);
        for (JSONObject invalid : Arrays.asList(
                op("set_text_format", "paragraph", 0, "font", " "),
                op("set_text_format", "paragraph", 0, "color", "FF0000"),
                op("set_text_format", "paragraph", 0, "color", "#fff"),
                op("set_text_format", "paragraph", 0, "size", 0),
                op("set_text_format", "paragraph", 0, "bold", "true"),
                op("set_text_format", "paragraph", 0, "start", 0),
                op("set_text_format", "paragraph", 0, "start", 1, "end", 7),
                op("set_paragraph_format", "paragraph", 0.5, "heading", 2),
                op("set_paragraph_format", "paragraph", 0, "heading", 7),
                op("set_paragraph_format", "paragraph", 0, "line", 0),
                op("set_paragraph_format", "paragraph", 0, "alignment", "justify"),
                op("insert_table", "paragraph", 0, "position", "after", "rows", JSON.parseArray("[[\"a\"],[\"b\",\"c\"]]")),
                op("insert_image", "paragraph", 0, "source", "http://private/image.png", "width", 10, "height", 10),
                op("insert_image", "paragraph", 0, "source", JSON.parseObject("{\"vid\":1,\"path\":\"\",\"name\":\"a.png\",\"url\":\"http://private\"}"), "width", 10, "height", 10),
                op("insert_image", "paragraph", 0, "source", source(), "width", 10, "height", 10, "dataUrl", "data:image/png;base64,AA=="),
                op("unknown", "paragraph", 0))) reject(registry, worker, client, edit(invalid));
        JSONObject split = JSON.parseObject(formatted.toJSONString()); split.put("end", 2); reject(registry, worker, client, edit(split));
        JSONObject missing = op("delete_paragraph", "paragraph", 0); missing.remove("expectedText"); reject(registry, worker, client, edit(missing));
        JSONObject stringOps = target(); stringOps.put("ops", "[]"); reject(registry, worker, client, stringOps);
        JSONObject empty = target(); empty.put("ops", new JSONArray()); reject(registry, worker, client, empty);
        JSONObject many = target(); JSONArray list = new JSONArray();
        for (int i = 0; i < 51; i++) list.add(op("delete_paragraph", "paragraph", i));
        many.put("ops", list); reject(registry, worker, client, many);
        JSONObject wrongType = edit(op("delete_paragraph", "paragraph", 0)); wrongType.put("name", "report.xlsx");
        reject(registry, worker, client, wrongType);
    }

    private static void testSpreadsheetAndPresentation() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject read = target(); read.put("name", "data.xlsx"); read.put("sheet", "Data"); read.put("range", "A1:C20");
        worker.reply = envelope(true, JSON.parseObject("{\"cells\":[],\"sheets\":[\"Data\"]}"));
        check("spreadsheet range read reaches service", registry.execute("office_read", read, false).success
                && "A1:C20".equals(worker.args.getString("range")) && "Data".equals(worker.args.getString("sheet")));
        read.put("name", "slides.pptx"); int before = worker.calls;
        check("range options cannot be sent to presentations", !registry.execute("office_read", read, false).success && worker.calls == before);
        for (String name : Arrays.asList("data.xlsx")) {
            JSONObject screenshot = target(); screenshot.put("name", name); screenshot.put("page", 1);
            check("DOCX page selector rejected for " + name, !registry.execute("office_screenshot", screenshot, false).success && worker.calls == before);
        }
        for (Object value : Arrays.asList("007", "=SUM(A1:A2)", 7.5, true)) {
            JSONObject op = JSON.parseObject("{\"op\":\"set_cell_value\",\"sheet\":\"Data\",\"cell\":\"B2\",\"expected\":\"opaque snapshot\"}");
            op.put("value", value);
            JSONObject args = edit(op); args.put("name", "data.xlsx");
            worker.reply = envelope(true, receipts(args, "applied"));
            check("cell value type is preserved: " + value, registry.execute("office_edit", args, false).success
                    && JSON.toJSONString(value).equals(JSON.toJSONString(worker.args.getJSONArray("ops").getJSONObject(0).get("value"))));
            String preview = OfficeToolFactory.opsPreview(args);
            check("cell preview shows target and typed value without opaque token", preview.contains("Data") && preview.contains("B2")
                    && preview.contains(value instanceof String ? "文本「" + value + "」" : value instanceof Boolean ? "逻辑值 TRUE" : "数字 7.5")
                    && !preview.contains("opaque snapshot"), preview);
        }
        for (JSONObject op : Arrays.asList(
                JSON.parseObject("{\"op\":\"set_cell_formula\",\"sheet\":\"Data\",\"cell\":\"B3\",\"expected\":\"snapshot\",\"formula\":\"=SUM(B1:B2)\"}"),
                JSON.parseObject("{\"op\":\"set_cell_format\",\"sheet\":\"Data\",\"cell\":\"B3\",\"expected\":\"snapshot\",\"bold\":true,\"fill\":\"#FFEEDD\",\"numberFormat\":\"0.00\",\"alignment\":\"right\"}"),
                JSON.parseObject("{\"op\":\"set_shape_text\",\"slide\":0,\"shapeId\":\"shape-1\",\"expected\":\"snapshot\",\"text\":\"New title\"}"),
                JSON.parseObject("{\"op\":\"set_shape_text_format\",\"slide\":0,\"shapeId\":\"shape-1\",\"expected\":\"snapshot\",\"paragraph\":1,\"size\":20,\"color\":\"#123456\"}"),
                JSON.parseObject("{\"op\":\"set_shape_text\",\"slide\":0,\"shapeId\":\"shape-1\",\"expected\":\"snapshot\",\"text\":\"New title\",\"size\":28,\"bold\":true}"),
                JSON.parseObject("{\"op\":\"insert_slide\",\"afterSlideId\":\"slide-1\",\"expected\":\"structure\",\"title\":\"Contents\",\"body\":\"First topic\",\"titleSize\":32,\"bodySize\":18,\"titleColor\":\"#123456\"}"))) {
            JSONObject args = edit(op); args.put("name", op.containsKey("cell") ? "data.xlsx" : "slides.pptx");
            worker.reply = envelope(true, receipts(args, "applied"));
            check("typed Office operation reaches service: " + op.getString("op"), registry.execute("office_edit", args, false).success);
            JSONObject stale = JSON.parseObject(args.toJSONString()); stale.getJSONArray("ops").getJSONObject(0).remove("expected");
            reject(registry, worker, client, stale);
            JSONObject crossType = JSON.parseObject(args.toJSONString()); crossType.put("name", "report.docx");
            reject(registry, worker, client, crossType);
        }
        JSONObject invalid = JSON.parseObject("{\"op\":\"set_cell_value\",\"sheet\":\"Data\",\"cell\":\"A1\",\"expected\":\"snapshot\",\"value\":[]}");
        JSONObject args = edit(invalid); args.put("name", "data.xlsx"); reject(registry, worker, client, args);
        invalid.put("value", "text"); invalid.put("cell", "A1:B2"); reject(registry, worker, client, args);
        invalid.put("cell", "A0"); reject(registry, worker, client, args);
        invalid.put("cell", "A1"); invalid.put("code", "arbitrary()"); reject(registry, worker, client, args);
    }

    private static void testPresentationWorkspace() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject doc = JSON.parseObject("{slides:[{index:0,id:'slide-1',shapes:[{id:'shape-1',expected:'state-1',text:'Title',paragraphs:[{index:0,text:'Title',alignment:'left',runs:[{text:'Title',format:{size:28,bold:true,font:'Arial'}}]}]}]}]}");
        JSONObject original = JSON.parseObject(doc.toJSONString());
        JSONObject compact = OfficeToolFactory.documentForModel(doc);
        JSONObject shape = compact.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        check("compact uniform shape preserves editing preconditions", "state-1".equals(shape.getString("expected"))
                && shape.getJSONObject("format").getIntValue("size") == 28 && !shape.containsKey("paragraphs") && doc.equals(original));
        JSONArray runs = doc.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                .getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs");
        runs.add(JSON.parseObject("{text:'Mixed',format:{size:18,bold:false,font:'Arial'}}"));
        check("mixed formatting remains explicit", OfficeToolFactory.documentForModel(doc).getJSONArray("slides").getJSONObject(0)
                .getJSONArray("shapes").getJSONObject(0).containsKey("paragraphs"));
        JSONObject read = target(); read.put("name", "slides.pptx"); read.put("slide", 0);
        worker.reply = envelope(true, doc);
        check("slide selector reaches live worker", registry.execute("office_read", read, false).success && worker.args.getIntValue("slide") == 0);
        int before = worker.calls; read.put("slide", -1);
        check("negative slide rejected", !registry.execute("office_read", read, false).success && worker.calls == before);
        read.put("slide", 0); read.put("name", "report.docx");
        check("slide selector cannot reach DOCX", !registry.execute("office_read", read, false).success && worker.calls == before);
        JSONObject insert = JSON.parseObject("{op:'insert_slide',afterSlideId:'slide-1',expected:'deck-1',title:'Contents',body:'Topic'}");
        JSONObject args = edit(insert); args.put("name", "slides.pptx");
        JSONObject data = receipts(args, "applied");
        data.getJSONArray("results").getJSONObject(0).put("slideId", "new-slide");
        data.put("document", doc);
        worker.reply = envelope(true, data);
        ToolResult edited = registry.execute("office_edit", args, false);
        check("edit returns latest document and inserted identity", edited.success
                && ((JSONObject) edited.data).getJSONObject("document").equals(doc)
                && "new-slide".equals(((JSONObject) edited.data).getJSONArray("results").getJSONObject(0).getString("slideId")));
        worker.reply = envelope(true, JSON.parseObject("{artifactId:'test',page:2,pageCount:14}"));
        JSONObject shot = target(); shot.put("name", "slides.pptx"); shot.put("page", 2);
        check("PPT page screenshot reaches service", registry.execute("office_screenshot", shot, false).success
                && worker.args.getIntValue("page") == 2);
    }

    private static void testRangeAndDocumentStructure() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        for (JSONObject operation : Arrays.asList(
                JSON.parseObject("{op:'clear_cell',sheetId:'sheet-1',cell:'A1',expected:'cell'}"),
                JSON.parseObject("{op:'clear_range',sheetId:'sheet-1',range:'A1:B2',expected:'range'}"),
                JSON.parseObject("{op:'set_range_values',sheetId:'sheet-1',range:'A1:B2',values:[[null,'=literal'],[12,true]],expected:'range'}"),
                JSON.parseObject("{op:'set_range_format',sheetId:'sheet-1',range:'A1:B2',bold:false,fill:'#ABCDEF',expected:'range'}"),
                JSON.parseObject("{op:'delete_table',table:2,expected:'full-table'}"),
                JSON.parseObject("{op:'insert_table_row',table:2,row:0,position:'after',values:['差旅费','800'],expected:'full-table'}"),
                JSON.parseObject("{op:'merge_table_cells',table:2,row:1,col:0,endRow:1,endCol:2,expected:'full-table'}"),
                JSON.parseObject("{op:'split_table_cell',table:2,row:1,col:0,rows:2,columns:1,expected:'full-table'}"),
                JSON.parseObject("{op:'set_table_cell_format',table:2,row:0,expected:'full-table',fill:'#DEEAF6',verticalAlignment:'center',rowHeight:{rule:'atLeast',mm:8},borders:{bottom:{style:'single',width:1.5,color:'#1F4E79'}}}"),
                JSON.parseObject("{op:'replace_text',cellParagraphId:'cell-p',expectedText:'加急原文',find:'原文',replace:'备注'}"),
                JSON.parseObject("{op:'delete_paragraph',cellParagraphId:'cell-p',expectedText:''}"),
                JSON.parseObject("{op:'insert_paragraph',cellParagraphId:'cell-p',expectedText:'交接说明',position:'after',text:'现场签到'}"),
                JSON.parseObject("{op:'delete_table_row',table:2,row:1,expected:'full-table'}"),
                JSON.parseObject("{op:'set_page_layout',width:11906,height:16838,left:1440,top:1440,right:1440,bottom:1440,expected:'section'}"))) {
            boolean spreadsheet = operation.containsKey("sheetId");
            JSONObject args = edit(operation); args.put("name", spreadsheet ? "data.xlsx" : "document.docx");
            worker.reply = envelope(true, receipts(args, "applied"));
            check("range or structural operation dispatches without legacy text anchor: " + operation.getString("op"), registry.execute("office_edit", args, false).success);
            check("structural operation has concrete preview", !OfficeToolFactory.opsPreview(args).isEmpty());
            args.put("name", "slides.pptx"); int calls = worker.calls;
            check("range and word operations cannot dispatch to slides", !registry.execute("office_edit", args, false).success && worker.calls == calls);
        }
        for (JSONObject invalid : Arrays.asList(
                JSON.parseObject("{op:'set_range_values',sheetId:'sheet-1',range:'A1:B2',values:[[1],[2,3]],expected:'range'}"),
                JSON.parseObject("{op:'set_range_values',sheetId:'sheet-1',range:'A1',values:[[{url:'external'}]],expected:'range'}"),
                JSON.parseObject("{op:'clear_range',range:'A1:B2',expected:'range'}"),
                JSON.parseObject("{op:'set_range_format',sheetId:'sheet-1',range:'A1:B2',expected:'range'}"))) {
            JSONObject args = edit(invalid); args.put("name", "data.xlsx"); reject(registry, worker, client, args);
        }
        for (JSONObject invalid : Arrays.asList(
                JSON.parseObject("{op:'set_page_layout',width:11906,expected:'section'}"),
                JSON.parseObject("{op:'set_page_layout',left:-1,expected:'section'}"),
                JSON.parseObject("{op:'set_page_layout',expected:'section'}"),
                JSON.parseObject("{op:'set_table_cell_format',table:2,row:0,expected:'full-table',borders:{bottom:{style:'single',width:1.5}}}"),
                JSON.parseObject("{op:'delete_table',table:2,expectedRows:[['text']]}"))) reject(registry, worker, client, edit(invalid));
        JSONObject read = target(); read.put("name", "data.xlsx"); read.put("sheetId", "sheet-1"); read.put("range", "A1:B2");
        worker.reply = envelope(true, JSON.parseObject("{sheets:[],sheet:{id:'sheet-1'},cells:[],rangeExpected:'range'}"));
        check("stable sheet selector reaches worker", registry.execute("office_read", read, false).success && "sheet-1".equals(worker.args.getString("sheetId")));
    }

    private static void testPresentationTextFormatting() {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject args = edit(JSON.parseObject("{op:'set_shape_text_format',slide:1,shapeId:'body',expected:'body-version',paragraph:1,"
                + "textRange:{exactText:'30%'},fontEastAsia:'Droid Sans Fallback',fontComplexScript:'Liberation Sans',"
                + "underlineStyle:'double',lineSpacing:{multiple:1.2},textBox:{left:14.4,anchor:'middle',autofit:'shrink'}}"));
        args.put("name", "launch.pptx");
        JSONObject reply = receipts(args, "applied");
        reply.getJSONArray("results").getJSONObject(0).put("rangeText", "0%，");
        worker.reply = envelope(true, reply);
        ToolResult result = registry.execute("office_edit", args, false);
        check("PPTX range receipt echoes the written text, even when it differs from the request", result.success
                && "0%，".equals(OfficeToolFactory.receiptForModel((JSONObject) result.data).getJSONArray("results").getJSONObject(0).getString("rangeText")));
        String preview = OfficeToolFactory.opsPreview(args);
        check("PPTX approval shows the range and formatting", preview.contains("30%") && preview.contains("下划线")
                && preview.contains("1.2 倍") && preview.contains("14.4 磅")
                && preview.contains("Droid Sans Fallback") && preview.contains("Liberation Sans"));
        args.getJSONArray("ops").getJSONObject(0).getJSONObject("textBox").put("left", -1);
        reject(registry, worker, client, args);
    }

    private static void testOptionalOfficeContainers() {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject fill = JSON.parseObject("{op:'set_slide_table_cell_format',slide:1,shapeId:'t',expected:'table',"
                + "tableRange:'A6',fill:'#ffffff',cellBorders:{}}");
        JSONObject args = edit(fill); args.put("name", "status.pptx");
        worker.reply = envelope(true, receipts(args, "applied"));
        OfficeToolFactory.opsPreview(args);
        check("An empty optional cellBorders object does not block the fill", registry.execute("office_edit", args, false).success
                && !worker.args.getJSONArray("ops").getJSONObject(0).containsKey("cellBorders"));
        JSONObject resize = edit(JSON.parseObject("{op:'set_slide_table_size',slide:1,shapeId:'t',expected:'table',height:100,columnWidths:[]}"));
        resize.put("name", "status.pptx");
        worker.reply = envelope(true, receipts(resize, "applied"));
        check("An empty optional columnWidths array does not block the height", registry.execute("office_edit", resize, false).success
                && !worker.args.getJSONArray("ops").getJSONObject(0).containsKey("columnWidths"));
        fill.put("cellBorders", null);
        OfficeToolFactory.normalizeEditArguments("office_edit", args);
        check("Normalization retains explicit null on a known field", fill.containsKey("cellBorders"));
        reject(registry, worker, client, args);
    }

    private static void testPresentationTable() {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject args = edit(JSON.parseObject("{op:'insert_slide_table_bands',slide:1,shapeId:'t',expected:'table',tableRange:'5:6'}"),
                JSON.parseObject("{op:'merge_slide_table_cells',slide:1,shapeId:'t',expected:'table',tableRange:'A1:E1'}"),
                JSON.parseObject("{op:'split_slide_table_cell',slide:1,shapeId:'t',expected:'table',tableRange:'A1'}"),
                JSON.parseObject("{op:'set_slide_table_size',slide:1,shapeId:'t',expected:'table',columnWidths:[140,100]}"),
                JSON.parseObject("{op:'set_slide_table_cell_format',slide:1,shapeId:'t',expected:'table',tableRange:'A2',cellBorders:{bottom:{color:'#1F4E79',width:1.5,dash:'dash'}}}"));
        args.put("name", "status.pptx");
        JSONObject reply = receipts(args, "applied", "applied", "applied", "applied", "applied");
        reply.getJSONArray("results").getJSONObject(4).put("tableExpected", "updated");
        reply.getJSONArray("results").getJSONObject(4).put("expectedBasis", "batch-update");
        reply.getJSONArray("results").getJSONObject(4).put("expectedAfter", "updated");
        worker.reply = envelope(true, reply);
        ToolResult result = registry.execute("office_edit", args, false);
        check("PPTX native table operations and signature reach the caller", result.success && "updated".equals(
                ((JSONObject) result.data).getJSONArray("results").getJSONObject(4).getString("tableExpected")));
        JSONObject tableReceipt = OfficeToolFactory.receiptForModel((JSONObject) result.data).getJSONArray("results").getJSONObject(4);
        check("PPTX batch signature provenance reaches the caller", "batch-update".equals(tableReceipt.getString("expectedBasis"))
                && "updated".equals(tableReceipt.getString("expectedAfter")));
        check("PPTX table confirmation names the border", OfficeToolFactory.opsPreview(args).contains("#1F4E79 1.5 磅"));
        args.getJSONArray("ops").getJSONObject(1).put("axis", "row");
        reject(registry, worker, client, args);
        args.getJSONArray("ops").getJSONObject(1).remove("axis");
        args.getJSONArray("ops").getJSONObject(0).put("tableRange", "A1:B2");
        reject(registry, worker, client, args);
        args.getJSONArray("ops").getJSONObject(0).put("tableRange", "5:6");
        args.getJSONArray("ops").getJSONObject(4).getJSONObject("cellBorders").getJSONObject("bottom").put("dash", "unknown");
        reject(registry, worker, client, args);
    }

    private static void testPresentationComposition() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        for (JSONObject operation : Arrays.asList(
                JSON.parseObject("{op:'move_slide',slideId:'s1',toIndex:0,expected:'deck'}"),
                JSON.parseObject("{op:'duplicate_slide',slideId:'s1',expected:'page'}"),
                JSON.parseObject("{op:'insert_text_box',slideId:'s1',x:20,y:30,width:200,height:50,text:'Caption',expected:'page'}"),
                JSON.parseObject("{op:'insert_shape',slideId:'s1',shapeType:'star5',x:20,y:30,width:200,height:50,fill:'#AABBCC',lineColor:'none',expected:'page'}"),
                JSON.parseObject("{op:'insert_shape',slideId:'s1',shapeType:'line',startX:20,startY:30,endX:100,endY:30,endArrow:'triangle',expected:'page'}"),
                JSON.parseObject("{op:'group_shapes',slideId:'s1',shapeIds:['p1','p2'],expected:'page'}"),
                JSON.parseObject("{op:'ungroup_shapes',slide:0,shapeId:'g1',expected:'group'}"),
                JSON.parseObject("{op:'set_shape_rotation',slide:0,shapeId:'p1',flipH:true,expected:'shape'}"),
                JSON.parseObject("{op:'insert_slide_image',slideId:'s1',source:{vid:1,path:'',name:'a.png'},x:20,y:30,width:200,height:50,expected:'page'}"),
                JSON.parseObject("{op:'delete_shape',slide:0,shapeId:'p1',expected:'shape'}"),
                JSON.parseObject("{op:'set_shape_style',slide:0,shapeId:'p1',fill:'none',lineColor:'#123456',lineWidth:2.5,expected:'shape'}"),
                JSON.parseObject("{op:'set_shape_style',slide:0,shapeId:'p1',fill:{kind:'linear',angle:90,stops:[{position:0,color:'#4F81BD'},{position:100,color:'#1F3864'}]},expected:'shape'}"),
                JSON.parseObject("{op:'replace_master_image',masterId:'m1',shapeId:'p1',source:{vid:1,path:'',name:'a.png'},expected:'master'}"),
                JSON.parseObject("{op:'set_slide_background',slideId:'s1',fill:'#FAFBFC',expected:'page'}"),
                JSON.parseObject("{op:'set_slide_animation',slideId:'s1',animationAction:'add',shapeId:'p1',animationEffect:'fade',trigger:'click',duration:0.5,delay:0,expected:'timing'}"),
                JSON.parseObject("{op:'set_slide_section',sectionAction:'add',sectionName:'Welcome',slideIds:['s1'],expected:'sections'}"),
                JSON.parseObject("{op:'set_slide_hidden',slideId:'s1',hidden:true,expected:'page'}"),
                JSON.parseObject("{op:'add_slide_comment',slideId:'s1',shapeId:'p1',text:'Review',expected:'page'}"),
                JSON.parseObject("{op:'reply_slide_comment',slideId:'s1',commentId:'c1',commentText:'Review',text:'Confirmed',expected:'thread'}"),
                JSON.parseObject("{op:'resolve_slide_comment',slideId:'s1',commentId:'c1',commentText:'Review',resolved:true,expected:'thread'}"),
                JSON.parseObject("{op:'delete_slide_comment',slideId:'s1',commentId:'c1',commentText:'Review',expected:'thread'}"),
                JSON.parseObject("{op:'set_slide_transition',slideId:'s1',effect:'fade',duration:0.7,advanceAfter:5,expected:'page'}"),
                JSON.parseObject("{op:'set_slide_chart',slide:1,shapeId:'chart',expected:'chart',chartType:'line',categories:['East'],series:[{name:'Sales',values:[128]}],dataLabels:true}"),
                JSON.parseObject("{op:'set_slide_hyperlink',slide:0,shapeId:'link',expected:'shape',url:'https://www.example.com',textRange:{exactText:'Website'}}"),
                JSON.parseObject("{op:'set_slide_notes',slideId:'s1',text:'',expected:'notes-snapshot'}"),
                JSON.parseObject("{op:'set_slide_layout',slideId:'s1',layoutId:'title-only',expected:'layout-snapshot'}"),
                JSON.parseObject("{op:'insert_slide',afterSlideId:'s1',layoutId:'two-columns',title:'Agenda',bodyColumns:['Topics','Owners'],expected:'deck'}"),
                JSON.parseObject("{op:'set_slide_size',preset:'custom',width:800,height:500,expected:'size'}"),
                JSON.parseObject("{op:'set_theme_colors',scheme:'Apex',expected:'theme'}"),
                JSON.parseObject("{op:'set_theme_fonts',majorLatin:'Arial',majorEastAsia:'思源黑体',expected:'theme-fonts'}"),
                JSON.parseObject("{op:'set_master_text_style',masterId:'m1',style:'title',bold:true,color:'#1F3864',expected:'master'}"),
                JSON.parseObject("{op:'set_master_background',masterId:'m1',fill:'#FAFBFC',expected:'master'}"),
                JSON.parseObject("{op:'insert_master_text_box',masterId:'m1',x:20,y:30,width:180,height:50,text:'Internal',expected:'master'}"),
                JSON.parseObject("{op:'move_master_object',masterId:'m1',shapeId:'p1',x:20,y:30,expected:'master'}"),
                JSON.parseObject("{op:'delete_master_object',masterId:'m1',shapeId:'p1',expected:'master'}"))) {
            JSONObject args = edit(operation); args.put("name", "slides.pptx");
            JSONObject reply = receipts(args, "applied");
            reply.getJSONArray("results").getJSONObject(0).put("shapeId", "created-object");
            if ("replace_master_image".equals(operation.getString("op")))
                reply.getJSONArray("results").getJSONObject(0).put("pixels", JSON.parseArray("[480,300]"));
            if ("set_theme_fonts".equals(operation.getString("op"))) {
                reply.getJSONArray("results").getJSONObject(0).put("inheritedFontRuns", JSON.parseObject("{majorLatin:3,majorEastAsia:4}"));
                reply.getJSONArray("results").getJSONObject(0).put("fontNotice", "未安装字体已按名称保存");
            }
            worker.reply = envelope(true, reply);
            ToolResult result = registry.execute("office_edit", args, false);
            check("presentation composition reaches worker: " + operation.getString("op"), result.success
                    && "created-object".equals(((JSONObject) result.data).getJSONArray("results").getJSONObject(0).getString("shapeId")));
            check("composition has a concrete confirmation preview", OfficeToolFactory.opsPreview(args).contains(operation.getString("op").contains("shape") ? "对象" : "幻灯片")
                    || OfficeToolFactory.opsPreview(args).matches("(?s).*(五角星|直线|组合|全稿|图表|链接|演示文稿的节).*"));
            if ("insert_slide_image".equals(operation.getString("op"))) {
                check("slide image is downloaded only into private worker arguments", worker.args.getJSONArray("ops").getJSONObject(0).containsKey("dataUrl")
                        && !args.toJSONString().contains("dataUrl") && !JSON.toJSONString(result).contains("data:image"));
            }
            if ("set_theme_fonts".equals(operation.getString("op"))) {
                JSONObject compact = OfficeToolFactory.receiptForModel((JSONObject) result.data);
                check("theme font receipt preserves inherited run counts",
                        compact.getJSONArray("results").getJSONObject(0).getJSONObject("inheritedFontRuns").getIntValue("majorEastAsia") == 4);
                check("compact receipt preserves the font notice",
                        "未安装字体已按名称保存".equals(compact.getJSONArray("results").getJSONObject(0).getString("fontNotice")));
            }
            if ("replace_master_image".equals(operation.getString("op"))) {
                JSONObject receipt = ((JSONObject) result.data).getJSONArray("results").getJSONObject(0);
                check("PPTX pixels reach the public edit receipt", JSON.parseArray("[480,300]").equals(receipt.getJSONArray("pixels")));
            }
            args.put("name", "data.xlsx"); int calls = worker.calls;
            check("presentation composition cannot dispatch to spreadsheet", !registry.execute("office_edit", args, false).success && worker.calls == calls);
        }
        JSONObject conflictArgs = edit(JSON.parseObject("{op:'set_slide_notes',slideId:'s1',text:'Note',expected:'stale'}"));
        conflictArgs.put("name", "slides.pptx");
        JSONObject conflict = receipts(conflictArgs, "failed");
        JSONObject noteFailure = conflict.getJSONArray("results").getJSONObject(0);
        noteFailure.put("code", "CONFLICT");
        noteFailure.put("message", "重新读取目标页的 notes.expected。");
        worker.reply = envelope(false, conflict);
        ToolResult blocked = registry.execute("office_edit", conflictArgs, false);
        check("PPTX conflict guidance reaches the model", !blocked.success && blocked.error.contains("notes.expected")
                && "CONFLICT".equals(((JSONObject) blocked.data).getJSONArray("results").getJSONObject(0).getString("code")));
        for (JSONObject invalid : Arrays.asList(
                JSON.parseObject("{op:'move_slide',slideId:'s1',toIndex:0.5,expected:'deck'}"),
                JSON.parseObject("{op:'insert_shape',slideId:'s1',shapeType:'arbitrary',x:0,y:0,width:30,height:30,expected:'page'}"),
                JSON.parseObject("{op:'group_shapes',slideId:'s1',shapeIds:['p1','p1'],expected:'page'}"),
                JSON.parseObject("{op:'insert_text_box',slideId:'s1',text:'bad',x:0,y:0,width:0,height:30,expected:'page'}"),
                JSON.parseObject("{op:'set_shape_style',slide:0,shapeId:'p1',lineWidth:-1,expected:'shape'}"),
                JSON.parseObject("{op:'set_slide_background',slideId:'s1',fill:'red',expected:'page'}"),
                JSON.parseObject("{op:'set_slide_background',slideId:'s1',expected:'page',fill:{kind:'picture',source:{vid:1,path:'',name:'https://host/image.png'}}}"),
                JSON.parseObject("{op:'set_shape_style',slide:0,shapeId:'p1',lineDash:'unknown',expected:'shape'}"),
                JSON.parseObject("{op:'set_shape_style',slide:0,shapeId:'p1',fill:{kind:'radial',stops:[{position:100,color:'#4F81BD'},{position:0,color:'#1F3864'}]},expected:'shape'}"),
                JSON.parseObject("{op:'set_slide_transition',slideId:'s1',effect:'dissolve',expected:'page'}"),
                JSON.parseObject("{op:'set_slide_size',preset:'custom',width:800,expected:'size'}"),
                JSON.parseObject("{op:'set_slide_size',preset:'16:9',width:800,height:500,expected:'size'}"),
                JSON.parseObject("{op:'insert_slide',afterSlideId:'s1',title:'Agenda',bodyColumns:['Topics','Owners'],expected:'deck'}"),
                JSON.parseObject("{op:'insert_slide_image',slideId:'s1',source:{vid:1,path:'',name:'a.png'},x:0,y:0,width:30,height:30,expected:'page',dataUrl:'injected'}"))) {
            JSONObject args = edit(invalid); args.put("name", "slides.pptx"); reject(registry, worker, client, args);
        }
    }

    private static void testDeleteSlideContract() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject remove = JSON.parseObject("{op:'delete_slide',slideId:'cover-id',expected:'page-snapshot'}");
        JSONObject args = edit(remove); args.put("name", "slides.pptx");
        JSONObject data = receipts(args, "applied");
        data.getJSONArray("results").getJSONObject(0).put("deleted", JSON.parseObject("{kind:'slides',id:'cover-id'}"));
        data.put("document", JSON.parseObject("{full:true,slideCount:1,slides:[{id:'contents-id',index:0,shapes:[]}]}"));
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", args, false);
        JSONObject returned = (JSONObject) result.data;
        check("delete slide carries stable identity and updated capabilities", result.success
                && data.getJSONArray("results").getJSONObject(0).getJSONObject("deleted")
                        .equals(returned.getJSONArray("results").getJSONObject(0).getJSONObject("deleted"))
                && returned.getJSONObject("document").getJSONObject("capabilities").getJSONArray("operations").contains("delete_slide"));
        check("confirmation describes page deletion without exposing opaque snapshot", OfficeToolFactory.opsPreview(args).contains("删除一页幻灯片（编号 cover-id）")
                && !OfficeToolFactory.opsPreview(args).contains("page-snapshot"));
        int before = worker.calls;
        JSONObject missing = JSON.parseObject(args.toJSONString()); missing.getJSONArray("ops").getJSONObject(0).remove("slideId");
        ToolResult rejected = registry.execute("office_edit", missing, false);
        check("index-only deletion never reaches editor", !rejected.success && worker.calls == before
                && "NONE_VALIDATION_REJECTION".equals(((JSONObject) rejected.data).getString("sideEffect")));
        JSONObject unknown = JSON.parseObject(args.toJSONString()); unknown.getJSONArray("ops").getJSONObject(0).put("op", "erase_deck");
        rejected = registry.execute("office_edit", unknown, false);
        check("unsupported operation explains actual capabilities without wrong type claim", !rejected.success && worker.calls == before
                && rejected.error.contains("不支持的 Office 操作") && !rejected.error.contains("文档类型不匹配")
                && ((JSONObject) rejected.data).getJSONObject("capabilities").getJSONArray("operations").contains("delete_slide"));
        JSONObject wrongType = JSON.parseObject(args.toJSONString()); wrongType.put("name", "book.xlsx");
        rejected = registry.execute("office_edit", wrongType, false);
        check("PPT deletion cannot be executed on spreadsheet", !rejected.success && worker.calls == before
                && !((JSONObject) rejected.data).getJSONObject("capabilities").getJSONArray("operations").contains("delete_slide"));
    }

    private static void testImageAndScreenshot() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject args = edit(op("insert_image", "paragraph", 0, "source", source(), "width", 40, "height", 30));
        String original = args.toJSONString(); worker.reply = envelope(true, receipts(args, "applied"));
        ToolResult inserted = registry.execute("office_edit", args, false);
        check("repository image is injected only into private worker copy", inserted.success && client.downloads == 1
                && worker.args.getJSONArray("ops").getJSONObject(0).getString("dataUrl").equals(client.image)
                && args.toJSONString().equals(original));
        check("image bytes are absent from model receipt and confirmation preview", !JSON.toJSONString(inserted).contains(client.image)
                && !OfficeToolFactory.opsPreview(args).contains(client.image));
        client.denied = true; int before = worker.calls;
        check("download permission failure never reaches worker", !registry.execute("office_edit", args, false).success
                && worker.calls == before); client.denied = false;
        worker.reply = envelope(true, JSON.parseObject("{\"artifactId\":\"shot-id\",\"mime\":\"image/png\",\"page\":1,\"pageCount\":3}"));
        ToolResult screenshot = registry.execute("office_screenshot", target(), false);
        check("screenshot envelope produces protected URL and exact pixels", screenshot.success
                && "/DocSystem/agent/office/artifacts/chat/shot-id".equals(((JSONObject) screenshot.data).getString("url"))
                && screenshot.imageDataUrl.equals("data:image/png;base64," + Base64.getEncoder().encodeToString(worker.png))
                && "alice/chat/shot-id".equals(worker.artifactOwner));
        check("request-local pixels never serialize to events or audit", !JSON.toJSONString(screenshot).contains("base64")
                && !screenshot.toString().contains("base64"));
        check("screenshot preserves page count receipt", ((JSONObject) screenshot.data).getIntValue("pageCount") == 3);
        JSONObject page = registry.find("office_screenshot").parameters.getJSONObject("properties").getJSONObject("page");
        check("screenshot schema declares optional integer page from one", "integer".equals(page.getString("type"))
                && page.getIntValue("minimum") == 1 && page.getIntValue("default") == 1
                && !registry.find("office_screenshot").parameters.getJSONArray("required").contains("page"));
        for (Object invalidPage : Arrays.asList(0, -1, 1.5, "2", true)) {
            JSONObject invalid = target(); invalid.put("page", invalidPage); before = worker.calls;
            check("invalid screenshot page is rejected before service", !registry.execute("office_screenshot", invalid, false).success
                    && worker.calls == before);
        }
        JSONObject secondPage = target(); secondPage.put("page", 2);
        check("second screenshot page reaches service", registry.execute("office_screenshot", secondPage, false).success
                && worker.args.getIntValue("page") == 2 && "screenshot".equals(worker.action));
        worker.artifactFailure = new SecurityException("foreign artifact");
        ToolResult failed = registry.execute("office_screenshot", target(), false);
        check("pixel failure keeps protected URL but cannot claim visual success", !failed.success && failed.imageDataUrl == null
                && failed.error.contains("未向模型发送像素") && ((JSONObject) failed.data).containsKey("url"));
        worker.artifactFailure = null; worker.reply = envelope(true, new JSONObject());
        check("missing artifact is an error", !registry.execute("office_screenshot", target(), false).success);
    }

    private static void testWordStructure() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject style = JSON.parseObject("{op:'set_style_format',style:'Heading 1',expected:'style-state',font:'WenQuanYi Zen Hei',size:16,color:'#17365D'}");
        JSONObject comment = op("add_comment", "paragraph", 7, "quote", "服务器费用", "text", "请财务确认金额");
        JSONObject reply = JSON.parseObject("{op:'reply_comment',commentId:'current-comment',commentText:'请财务确认金额',expected:'thread-state',text:'已核对'}");
        JSONObject toc = op("insert_toc", "paragraph", 0, "position", "after");
        JSONObject batch = edit(style, comment, reply, toc);
        worker.reply = envelope(true, receipts(batch, "applied", "applied", "applied", "applied"));
        check("native Word structure actions reach editor", registry.execute("office_edit", batch, false).success);
        String preview = OfficeToolFactory.opsPreview(batch);
        check("structure approvals show style, quote, reply and TOC in words", preview.contains("Heading 1") && preview.contains("16")
                && preview.contains("服务器费用") && preview.contains("请财务确认金额") && preview.contains("已核对")
                && preview.contains("可更新的自动目录") && !preview.contains("current-comment") && !preview.contains("thread-state"), preview);
        JSONObject decorations = JSON.parseObject("{op:'set_style_format',style:'Heading 1',expected:'style-state',fill:'#F2F2F2',"
                + "borders:{between:{style:'single',width:0.75,color:'#595959'}},tabs:[{position:8505,alignment:'right',leader:'underscore'}]}");
        JSONObject span = JSON.parseObject("{op:'set_text_format',paragraph:1,expectedText:'Area m2',start:6,end:7,"
                + "strikethrough:'double',verticalAlign:'superscript',characterSpacing:1.25,capitalization:'smallCaps'}");
        JSONObject formatting = edit(decorations, span);
        worker.reply = envelope(true, receipts(formatting, "applied", "applied"));
        check("native Word formatting fields reach the editor and appear in approval",
                registry.execute("office_edit", formatting, false).success && OfficeToolFactory.opsPreview(formatting).contains("下划线")
                && OfficeToolFactory.opsPreview(formatting).contains("双删除线"));
        for (JSONObject invalid : Arrays.asList(
                JSON.parseObject("{op:'set_style_format',style:'Heading 1',expected:'state'}"),
                JSON.parseObject("{op:'set_style_format',style:'Heading 1',expected:'state',size:12.25}"),
                JSON.parseObject("{op:'set_paragraph_format',paragraph:0,expectedText:'old',tabs:[{position:800,alignment:'left'},{position:800,alignment:'decimal'}]}"),
                JSON.parseObject("{op:'set_paragraph_format',paragraph:0,expectedText:'old',borders:{top:{style:'single',width:0.75}}}"),
                op("add_comment", "paragraph", 7, "quote", "", "text", "review"),
                op("add_comment", "paragraph", 7, "quote", "cost", "text", " "),
                op("insert_toc", "paragraph", 0, "position", "middle"),
                JSON.parseObject("{op:'reply_comment',commentId:'id',expected:'state',text:'reply'}"))) {
            int calls = worker.calls;
            check("reject invalid Word structure parameters before editor " + invalid.getString("op"),
                    !registry.execute("office_edit", edit(invalid), false).success && worker.calls == calls);
        }
    }

    private static void testWordForms() throws Exception {
        Worker worker = new Worker();
        ToolRegistry registry = registry(worker, new Client());
        JSONObject batch = edit(JSON.parseObject("{op:'create_style',style:'Employee Clause',styleType:'paragraph',basedOn:'Normal',firstLineChars:2,line:1.5}"),
                JSON.parseObject("{op:'insert_content_control',cellParagraphId:'cell-paragraph',expectedText:'',controlType:'checkbox',title:'Confidentiality',value:false}"),
                JSON.parseObject("{op:'set_content_control_value',controlId:'form',expected:'current',value:true}"),
                JSON.parseObject("{op:'delete_content_control',controlId:'other-form',expected:'current',keepContents:true}"));
        worker.reply = envelope(true, receipts(batch, "applied", "applied", "applied", "applied"));
        check("Word styles and forms reach the editor", registry.execute("office_edit", batch, false).success);
        String preview = OfficeToolFactory.opsPreview(batch);
        check("Word form approvals show style and control intent", preview.contains("Employee Clause") && preview.contains("2 字符")
                && preview.contains("Confidentiality") && preview.contains("保留内容"));
    }

    private static void testWordCellParagraphRejection() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        JSONObject batch = edit(op("set_text_format", "cellParagraphId", "806", "expectedText", "项目", "bold", true),
                op("set_paragraph_text", "cellParagraphId", "1004", "expectedText", "", "text", "现场培训"));
        JSONObject data = receipts(batch, "skipped", "failed");
        data.put("sideEffect", "NONE_PRECONDITION_REJECTION");
        data.getJSONArray("results").getJSONObject(1).put("code", "CONFLICT");
        data.getJSONArray("results").getJSONObject(1).put("message", "请重读同一段落的 text。");
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", batch, false);
        JSONObject receipt = (JSONObject) result.data;
        JSONArray results = receipt.getJSONArray("results");
        check("DOCX lock precheck identifies the invalid target and reports no write", !result.success
                && "NONE_PRECONDITION_REJECTION".equals(receipt.getString("sideEffect"))
                && "WRITE_NO_EFFECT".equals(result.verification.getString("reason"))
                && "skipped".equals(results.getJSONObject(0).getString("status"))
                && "failed".equals(results.getJSONObject(1).getString("status"))
                && results.getJSONObject(1).getString("message").contains("同一段落"));
    }

    private static void testWordFind() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        JSONObject query = target(); query.put("find", JSON.parseObject("{text:'SKU',wholeWord:true}"));
        worker.reply = envelope(true, JSON.parseObject("{matches:[],totalMatches:0,expected:'search'}"));
        check("DOCX whole-word search reaches the Word editor", registry.execute("office_read", query, false).success);
        JSONObject batch = edit(JSON.parseObject("{op:'replace_matches',find:{text:'SKU',wholeWord:true},replacement:'货号',expected:'search',matchIds:['paragraph:0']}"));
        JSONObject data = receipts(batch, "applied");
        data.getJSONArray("results").getJSONObject(0).putAll(JSON.parseObject("{matchedCount:1,replacedCount:1}"));
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", batch, false);
        check("DOCX replace_matches confirms a selected replacement", result.success
                && ((JSONObject) result.data).getJSONArray("results").getJSONObject(0).getIntValue("replacedCount") == 1
                && OfficeToolFactory.opsPreview(batch).contains("指定 1 处"));
        int calls = worker.calls;
        batch.getJSONArray("ops").getJSONObject(0).getJSONObject("find").put("wholeCell", true);
        check("DOCX rejects a spreadsheet-only search option", !registry.execute("office_edit", batch, false).success && worker.calls == calls);
    }

    private static void testWordReferences() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        JSONObject batch = edit(JSON.parseObject("{op:'add_bookmark',paragraph:4,expectedText:'二、市场规模',bookmarkName:'市场规模'}"),
                JSON.parseObject("{op:'edit_hyperlink',hyperlinkId:'link-1',label:'公司官网',url:'https://www.example.com',expected:'read-token'}"));
        JSONObject data = receipts(batch, "applied", "applied");
        data.getJSONArray("results").getJSONObject(1).put("referenceId", "link-1");
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", batch, false);
        check("Word reference edits return native identity", result.success
                && "link-1".equals(((JSONObject) result.data).getJSONArray("results").getJSONObject(1).getString("referenceId")));
        String preview = OfficeToolFactory.opsPreview(batch);
        check("Word reference confirmation shows bookmark and link target", preview.contains("市场规模") && preview.contains("https://www.example.com"));
        int calls = worker.calls;
        batch.getJSONArray("ops").getJSONObject(1).put("bookmarkName", "市场规模");
        check("Word hyperlink rejects two targets", !registry.execute("office_edit", batch, false).success && worker.calls == calls);
        JSONObject note = edit(JSON.parseObject("{op:'edit_note',noteId:'note-1',label:'原脚注',text:'新脚注',expected:'read-token',referenceLabel:'别的脚注'}"));
        OfficeToolFactory.normalizeEditArguments("office_edit", note);
        ToolResult unknown = registry.execute("office_edit", note, false);
        check("Word note rejects meaningful undeclared fields before editing", !unknown.success && unknown.error.contains("referenceLabel") && worker.calls == calls);
        note.getJSONArray("ops").getJSONObject(0).remove("referenceLabel");
        check("Word note label identifies the original note in approval", OfficeToolFactory.opsPreview(note).contains("原脚注"));
    }

    private static void testWordReview() throws Exception {
        Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
        JSONObject batch = edit(JSON.parseObject("{op:'set_track_changes',enabled:true,expected:'setting-state'}"),
                JSON.parseObject("{op:'accept_revision',revisionId:'revision-1',revisionText:'保密期限',expected:'revision-state'}"),
                JSON.parseObject("{op:'reject_revision',revisionId:'all',expected:'revision-list'}"),
                JSON.parseObject("{op:'edit_comment',commentId:'c1',commentText:'复和',text:'复核',expected:'thread-state'}"),
                JSON.parseObject("{op:'resolve_comment',commentId:'c2',commentText:'客户问题',resolved:false,expected:'thread-state'}"),
                JSON.parseObject("{op:'delete_comment',commentId:'c3',commentText:'财务确认',expected:'thread-state'}"));
        JSONObject data = receipts(batch, "applied", "applied", "applied", "applied", "applied", "applied");
        data.getJSONArray("results").getJSONObject(1).put("revisionIds", JSON.parseArray("['revision-1']"));
        worker.reply = envelope(true, data);
        ToolResult result = registry.execute("office_edit", batch, false);
        check("Word review actions and native revision identities reach the caller", result.success
                && ((JSONObject) result.data).getJSONArray("results").getJSONObject(1).getJSONArray("revisionIds").contains("revision-1"));
        String preview = OfficeToolFactory.opsPreview(batch);
        check("Word review approval identifies the thread or revision in words", preview.contains("开启文档修订记录")
                && preview.contains("保密期限") && preview.contains("全部当前修订") && preview.contains("重开批注")
                && preview.contains("复核") && preview.contains("财务确认") && !preview.contains("thread-state"), preview);
        JSONObject request = edit(batch.getJSONArray("ops").getJSONObject(3));
        JSONObject failed = receipts(request, "failed");
        failed.getJSONArray("results").getJSONObject(0).put("code", "Native error: cannot update comment");
        worker.reply = envelope(true, failed);
        ToolResult rejected = registry.execute("office_edit", request, false);
        check("Word review keeps the editor error", !rejected.success && "Native error: cannot update comment".equals(
                ((JSONObject) rejected.data).getJSONArray("results").getJSONObject(0).getString("code")));
    }

    private static void testInsertParagraphAfterTable() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        worker.reply = envelope(true, JSON.parseObject("{pageLayout:{},elements:[{type:'paragraph',text:'Operations'},"
                + "{type:'table',index:1,rows:[['Target','Actual'],['8','12']],expected:'table-snapshot'}]}"));
        ToolResult read = registry.execute("office_read", target(), false);
        JSONObject initial = (JSONObject) read.data;
        check("body end includes the table even without a trailing paragraph", read.success
                && read.summary.contains("\"lastContentIndex\":1") && read.summary.contains("\"lastContentType\":\"table\"")
                && initial.getJSONObject("capabilities").getJSONArray("operations").contains("insert_paragraph_after_table"));
        JSONObject table = initial.getJSONArray("elements").getJSONObject(1);
        JSONObject after = JSON.parseObject("{op:'insert_paragraph_after_table',text:'Delivery exceeded plan.',style:'Normal'}");
        after.put("table", table.getIntValue("index"));
        after.put("expected", table.getString("expected"));
        JSONObject request = edit(after);
        worker.reply = envelope(true, receipts(request, "applied"));
        ToolResult applied = registry.execute("office_edit", request, false);
        check("table snapshot and insert arguments are passed to the editor", applied.success
                && after.equals(worker.args.getJSONArray("ops").getJSONObject(0)));
        String preview = OfficeToolFactory.opsPreview(request);
        check("approval describes paragraph placement and text", preview.contains("表格后插入新段落")
                && preview.contains("Delivery exceeded plan.") && preview.contains("Normal") && !preview.contains("table-snapshot"));
        for (JSONObject invalid : Arrays.asList(
                JSON.parseObject("{op:'insert_paragraph_after_table',table:1,text:'Delivery exceeded plan.'}"),
                JSON.parseObject("{op:'insert_paragraph_after_table',table:1,expected:'',text:'Delivery exceeded plan.'}"),
                JSON.parseObject("{op:'insert_paragraph_after_table',table:-1,expected:'table-snapshot',text:'Delivery exceeded plan.'}"),
                JSON.parseObject("{op:'insert_paragraph_after_table',table:1,expected:'table-snapshot',expectedText:'Old paragraph',text:'Delivery exceeded plan.'}"))) {
            reject(registry, worker, client, edit(invalid));
        }
        JSONObject stale = receipts(request, "failed");
        stale.getJSONArray("results").getJSONObject(0).put("code", "CONFLICT");
        stale.getJSONArray("results").getJSONObject(0).put("message", "请重读 elements 中目标表格的 expected。");
        worker.reply = envelope(false, stale);
        ToolResult conflict = registry.execute("office_edit", request, false);
        check("stale table snapshot stays a failed receipt", !conflict.success && ((JSONObject) conflict.data).getIntValue("applied") == 0
                && "CONFLICT".equals(((JSONObject) conflict.data).getJSONArray("results").getJSONObject(0).getString("code"))
                && ((JSONObject) conflict.data).getJSONArray("results").getJSONObject(0).getString("message").contains("elements"));
    }

    private static void testProfessionalFormatting() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        JSONObject paragraph = op("set_paragraph_format", "paragraph", 0, "keepNext", true, "keepLines", false, "pageBreakBefore", true);
        JSONObject table = JSON.parseObject("{\"op\":\"set_table_format\",\"table\":1,\"expected\":\"table-format-signature\",\"style\":\"Existing table style\",\"headerRow\":true,\"bandedRows\":false}");
        JSONObject args = edit(paragraph, table);
        worker.reply = envelope(true, receipts(args, "applied", "applied"));
        check("pagination and table formatting reach service without text guards", registry.execute("office_edit", args, false).success
                && !worker.args.getJSONArray("ops").getJSONObject(1).containsKey("expectedText")
                && worker.args.getJSONArray("ops").getJSONObject(1).getString("expected").equals(table.getString("expected")));
        String preview = OfficeToolFactory.opsPreview(args);
        check("format preview names the table by position and explicit false switches", preview.contains("第 2 个元素")
                && preview.contains("Existing table style") && preview.contains("取消隔行底纹")
                && preview.contains("取消段中不分页") && preview.contains("段前分页") && preview.contains("直接格式"), preview);
        JSONArray choices = registry.find("office_edit").parameters.getJSONObject("properties").getJSONObject("ops")
                .getJSONObject("items").getJSONArray("oneOf");
        for (Object choice : choices) {
            JSONObject schema = (JSONObject) choice, props = schema.getJSONObject("properties");
            if (props.getJSONObject("op").getJSONArray("enum").contains("set_table_format")) {
                check("table schema requires its format signature", schema.getJSONArray("required").containsAll(Arrays.asList("op", "table", "expected"))
                        && !props.containsKey("expectedText") && "string".equals(props.getJSONObject("expected").getString("type")));
            }
        }
        for (String key : Arrays.asList("keepNext", "keepLines", "pageBreakBefore")) {
            JSONObject invalid = JSON.parseObject(paragraph.toJSONString()); invalid.put(key, "true");
            reject(registry, worker, client, edit(invalid));
        }
        for (String key : Arrays.asList("headerRow", "bandedRows")) {
            JSONObject invalid = JSON.parseObject(table.toJSONString()); invalid.put(key, 1);
            reject(registry, worker, client, edit(invalid));
        }
        for (String field : Arrays.asList("expected", "table")) {
            JSONObject invalid = JSON.parseObject(table.toJSONString()); invalid.remove(field);
            reject(registry, worker, client, edit(invalid));
        }
        JSONObject invalid = JSON.parseObject(table.toJSONString()); invalid.put("expectedText", "old"); reject(registry, worker, client, edit(invalid));
        invalid = JSON.parseObject(table.toJSONString()); invalid.put("style", " ");
        reject(registry, worker, client, edit(invalid));
        invalid = JSON.parseObject(table.toJSONString()); invalid.remove("style"); invalid.remove("headerRow"); invalid.remove("bandedRows");
        reject(registry, worker, client, edit(invalid));
        JSONObject conflict = receipts(args, "applied", "failed");
        conflict.getJSONArray("results").getJSONObject(1).put("code", "CONFLICT"); worker.reply = envelope(false, conflict);
        ToolResult result = registry.execute("office_edit", args, false);
        check("table conflict retains previous applied operation and forbids replay", !result.success
                && ((JSONObject) result.data).getIntValue("applied") == 1 && result.error.contains("禁止自动重试")
                && "CONFLICT".equals(((JSONObject) result.data).getJSONArray("results").getJSONObject(1).getString("code")));
        worker.reply = envelope(true, JSON.parseObject("{\"styles\":{\"paragraph\":[\"Normal\"],\"table\":[\"Existing table style\"]},\"fonts\":[\"Arial\"],\"elements\":[{\"index\":1,\"type\":\"table\",\"id\":\"table-id\",\"rows\":[[\"A\"]],\"style\":\"Existing table style\",\"look\":{\"headerRow\":true}}]}"));
        ToolResult read = registry.execute("office_read", target(), false); JSONObject data = (JSONObject) read.data;
        check("read forwards style font and table metadata without dropping rows", read.success
                && data.getJSONObject("styles").getJSONArray("table").contains("Existing table style") && data.getJSONArray("fonts").contains("Arial")
                && "table-id".equals(data.getJSONArray("elements").getJSONObject(0).getString("id"))
                && data.getJSONArray("elements").getJSONObject(0).getJSONArray("rows").size() == 1);
    }

    @SuppressWarnings("unchecked")
    private static void testNoReplay() throws Exception {
        SessionEntity saved = new SessionEntity("chat", "alice", null);
        SessionService sessions = new SessionService() {
            @Override public SessionEntity findBySessionId(String id) { return "chat".equals(id) ? saved : null; }
            @Override public synchronized boolean putMetaJson(String id, String key, Object value) {
                JSONObject metadata = saved.getMetadata() == null ? new JSONObject() : JSON.parseObject(saved.getMetadata());
                metadata.put(key, JSON.parse(JSON.toJSONString(value))); saved.setMetadata(metadata.toJSONString()); return true;
            }
        };
        AgentRunService runs = new AgentRunService();
        Field sessionsField = AgentRunService.class.getDeclaredField("sessions"); sessionsField.setAccessible(true); sessionsField.set(runs, sessions);
        AgentRunService.Run run = runs.start("chat", "alice", "edit"); runs.attachWorker(run); AgentRunService.beginSegment();
        try {
            Worker worker = new Worker(); ToolRegistry registry = registry(worker, new Client());
            JSONObject args = edit(op("set_paragraph_text", "paragraph", 0, "text", "new"), op("delete_paragraph", "paragraph", 2));
            worker.reply = envelope(false, receipts(args, "applied", "failed"));
            Field pending = RunCancellation.class.getDeclaredField("unconfirmedWrites"); pending.setAccessible(true);
            ((Set<Object>) pending.get(run.cancellation)).add(new Object());
            ToolResult partial = registry.execute("office_edit", args, false);
            check("registry preserves partial results despite unconfirmed write", partial.data != null
                    && ((JSONObject) partial.data).getIntValue("applied") == 1 && partial.error.contains("skipped"));
            int before = worker.calls;
            ToolResult second = registry.execute("office_edit", args, false);
            check("same-run retry is blocked before service", !second.success && worker.calls == before && second.error.contains("不会重发"));
            AgentRunService.beginSegment(); registry.execute("office_edit", args, false);
            check("another model segment cannot replay partial edit", worker.calls == before);
            ((Set<Object>) pending.get(run.cancellation)).clear();

            JSONObject move = spreadsheetEdit(JSON.parseObject("{op:'set_sheet_drawing',sheetId:'s1',drawingId:'box',anchor:'A12',expected:'drawing-proof'}"));
            JSONObject protectedReceipt = receipts(move, "failed");
            protectedReceipt.getJSONArray("results").getJSONObject(0).putAll(JSON.parseObject("{code:'SHEET_PROTECTED',protectionOption:'editObjects'}"));
            worker.reply = envelope(false, protectedReceipt);
            ToolResult denied = registry.execute("office_edit", move, false);
            check("the drawing rejection names the blocking permission and the repair",
                    denied.error.contains("allow.editObjects") && denied.error.contains("解除保护") && denied.error.contains("恢复原保护"));
            check("a known precondition rejection is reported without blocking the same arguments",
                    "WRITE_NO_EFFECT".equals(denied.verification.getString("reason"))
                    && AgentRunService.previousWrite("office_edit", move) == null);
            JSONObject unlock = spreadsheetEdit(JSON.parseObject("{op:'set_sheet_protection',sheetId:'s1',enabled:false,expected:'protection-proof'}"));
            worker.reply = envelope(true, receipts(unlock, "applied"));
            registry.execute("office_edit", unlock, false);
            worker.reply = envelope(true, receipts(move, "applied"));
            check("the original drawing edit reaches the editor after unprotecting", registry.execute("office_edit", move, false).success);
        } finally { runs.detachWorker(run); }
    }

    private static void testExtendedCapabilities() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        String[] operations = {
            "{op:'insert_table_column',table:1,col:0,position:'after',expected:'table'}",
            "{op:'delete_table_column',table:1,col:0,expected:'table'}",
            "{op:'set_table_column_widths',table:1,widths:[1800,2700],expected:'table'}",
            "{op:'delete_image',imageId:'image-1',expected:'image'}",
            "{op:'replace_image',imageId:'image-1',source:{vid:2,path:'',name:'new.png'},width:30,height:20,expected:'image'}",
            "{op:'set_row_height',sheetId:'sheet-1',row:3,height:42,expected:'dimension'}",
            "{op:'set_column_width',sheetId:'sheet-1',column:2,width:24,expected:'dimension'}",
            "{op:'set_row_hidden',sheetId:'sheet-1',row:5,hidden:true,expected:'dimension'}",
            "{op:'set_column_hidden',sheetId:'sheet-1',column:2,hidden:false,expected:'dimension'}",
            "{op:'set_range_format',sheetId:'sheet-1',range:'A1:B3',wrapText:true,verticalAlignment:'center',borders:{bottom:{style:'thin',color:'#123456'},left:{style:'none'}},expected:'range'}",
            "{op:'duplicate_shape',slide:0,shapeId:'shape-1',x:40,y:30,expected:'shape'}",
            "{op:'reorder_shape',slide:0,shapeId:'shape-1',toIndex:0,expected:'shape'}",
            "{op:'set_shape_rotation',slide:0,shapeId:'shape-1',rotation:359.9,expected:'shape'}",
            "{op:'replace_slide_image',slide:0,shapeId:'image-1',source:{vid:2,path:'',name:'new.png'},expected:'shape'}",
            "{op:'insert_slide_table',slideId:'slide-1',values:[['A','B'],['1','2']],x:40,y:200,width:500,height:120,expected:'slide'}",
            "{op:'set_slide_table_cell',slide:0,shapeId:'table-1',tableRange:'A2',text:'Changed',expected:'table'}"
        };
        for (int i = 0; i < operations.length; i++) {
            JSONObject op = JSON.parseObject(operations[i]); JSONObject args = edit(op);
            String extension = i < 5 ? "docx" : i < 10 ? "xlsx" : "pptx"; args.put("name", "fixture." + extension);
            worker.reply = envelope(true, receipts(args, "applied"));
            ToolResult result = registry.execute("office_edit", args, false);
            check("extended operation reaches adapter " + op.getString("op"), result.success);
            check("extended operation has concrete preview " + op.getString("op"), !OfficeToolFactory.opsPreview(args).contains("expected="));
            if (op.containsKey("source")) check("replacement image stays private", client.image.equals(worker.args.getJSONArray("ops").getJSONObject(0).getString("dataUrl"))
                    && !JSON.toJSONString(result).contains(client.image));
            args.put("name", "fixture." + ("docx".equals(extension) ? "pptx" : "docx"));
            reject(registry, worker, client, args);
        }
        String[] invalid = {
            "{op:'set_row_height',sheetId:'s',row:0,height:20,expected:'x'}",
            "{op:'set_column_width',sheetId:'s',column:1,width:256,expected:'x'}",
            "{op:'set_column_hidden',sheetId:'s',column:16385,hidden:true,expected:'x'}",
            "{op:'set_range_format',sheetId:'s',range:'A1',borders:{diagonal:{style:'thin',color:'#000000'}},expected:'x'}",
            "{op:'set_range_format',sheetId:'s',range:'A1',borders:{left:{style:'thin'}},expected:'x'}",
            "{op:'set_range_format',sheetId:'s',range:'A1',borders:{left:{style:'none',color:'#000000'}},expected:'x'}",
            "{op:'set_range_format',sheetId:'s',range:'A1',wrapText:'true',expected:'x'}"
        };
        for (String value : invalid) { JSONObject args = edit(JSON.parseObject(value)); args.put("name", "fixture.xlsx"); reject(registry, worker, client, args); }
        JSONObject rotate = edit(JSON.parseObject("{op:'set_shape_rotation',slide:0,shapeId:'s',rotation:360,expected:'x'}"));
        rotate.put("name", "fixture.pptx"); reject(registry, worker, client, rotate);
        JSONObject table = edit(JSON.parseObject("{op:'insert_slide_table',slideId:'s',values:[[1]],x:0,y:0,width:100,height:50,expected:'x'}"));
        table.put("name", "fixture.pptx"); reject(registry, worker, client, table);
        reject(registry, worker, client, edit(JSON.parseObject("{op:'replace_image',imageId:'i',source:{vid:2,path:'',name:'new.png'},width:30,expected:'x'}")));
        reject(registry, worker, client, edit(JSON.parseObject("{op:'set_table_column_widths',table:0,widths:[119],expected:'x'}")));
    }

    private static void testVerificationAndViewSelectors() throws Exception {
        Worker worker = new Worker(); Client client = new Client(); ToolRegistry registry = registry(worker, client);
        for (String extension : Arrays.asList("docx", "xlsx", "pptx")) {
            JSONObject args = target(); args.put("name", "fixture." + extension);
            worker.reply = envelope(true, JSON.parseObject("{verification:{status:'VERIFIED',scope:'OBSERVED'},document:{}}"));
            ToolResult result = registry.execute("office_verify", args, false);
            check("snapshot verification dispatches " + extension, result.success && "verify".equals(worker.action)
                    && result.verification != null && ((JSONObject) result.data).getJSONObject("document").getJSONObject("capabilities") != null);
        }
        JSONObject args = target(); args.put("name", "fixture.xlsx");
        args.put("sheetId", "sheet-2"); args.put("range", "C5:F9");
        worker.reply = envelope(true, JSON.parseObject("{verification:{status:'VERIFIED',scope:'XLSX_OBSERVED_RANGE'},document:{}}"));
        check("XLSX verification preserves exact range", registry.execute("office_verify", args, false).success
                && "C5:F9".equals(worker.args.getString("range")) && "sheet-2".equals(worker.args.getString("sheetId")));
        worker.reply = envelope(true, JSON.parseObject("{artifactId:'image-1',sheet:{id:'sheet-2'},range:'C5:F9'}"));
        check("XLSX screenshot forwards sheet and range", registry.execute("office_screenshot", args, false).success
                && "screenshot".equals(worker.action) && "C5:F9".equals(worker.args.getString("range")));
        int before = worker.calls;
        for (String tool : Arrays.asList("office_read", "office_verify", "office_screenshot")) {
            for (Object invalid : Arrays.asList("A0", "a1:b2", "A1:B2:C3", 1)) {
                args.put("range", invalid);
                check("invalid selector is rejected before service " + tool, !registry.execute(tool, args, false).success && worker.calls == before);
            }
            args.put("range", "A1:B2"); args.put("name", "fixture.docx");
            check("XLSX selectors cannot target DOCX " + tool, !registry.execute(tool, args, false).success && worker.calls == before);
            args.put("name", "fixture.xlsx");
        }
        worker.reply = envelope(false, JSON.parseObject("{verification:{status:'INCOMPLETE'},document:{}}"));
        worker.reply.put("code", "SNAPSHOT_INCOMPLETE");
        check("incomplete verification preserves latest document without success", !registry.execute("office_verify", args, false).success);
    }

    private static void reject(ToolRegistry registry, Worker worker, Client client, JSONObject args) {
        int before = worker.calls, downloads = client.downloads;
        ToolResult result = registry.execute("office_edit", args, false);
        check("invalid ops rejected before I/O: " + args, !result.success && worker.calls == before && client.downloads == downloads);
    }
    private static ToolRegistry registry(Worker worker, Client client) {
        ToolRegistry registry = new ToolRegistry(); registry.registerAll(OfficeToolFactory.createTools("alice", "chat", client, worker, "/DocSystem"));
        return registry;
    }
    private static JSONObject target() { return JSON.parseObject("{\"vid\":1,\"path\":\"docs/\",\"name\":\"report.docx\"}"); }
    private static JSONObject source() { return JSON.parseObject("{\"vid\":2,\"path\":\"images/\",\"name\":\"figure.png\"}"); }
    private static JSONObject edit(JSONObject... ops) {
        JSONObject args = target(); JSONArray array = new JSONArray(); array.addAll(Arrays.asList(ops)); args.put("ops", array); return args;
    }
    private static JSONObject op(String name, Object... pairs) {
        JSONObject op = new JSONObject(true); op.put("op", name); op.put("expectedText", "old");
        for (int i = 0; i < pairs.length; i += 2) op.put((String) pairs[i], pairs[i + 1]); return op;
    }
    private static JSONObject receipts(JSONObject args, String... statuses) {
        JSONObject data = new JSONObject(); JSONArray results = new JSONArray(); boolean complete = true; int applied = 0;
        for (int i = 0; i < statuses.length; i++) {
            JSONObject item = new JSONObject(); item.put("index", i); item.put("op", args.getJSONArray("ops").getJSONObject(i).getString("op"));
            item.put("status", statuses[i]); results.add(item); complete &= "applied".equals(statuses[i]); if ("applied".equals(statuses[i])) applied++;
        }
        data.put("results", results); data.put("complete", complete); data.put("applied", applied); return data;
    }
    private static JSONObject envelope(boolean success, JSONObject data) {
        JSONObject reply = new JSONObject(); reply.put("success", success); reply.put("data", data); return reply;
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name); passed++; System.out.println("[PASS] " + name);
    }
    private static void check(String name, boolean condition, String detail) {
        if (!condition) throw new AssertionError(name + " -> " + detail); passed++; System.out.println("[PASS] " + name);
    }
    private static class Client extends DocSysClient {
        int downloads; boolean denied; final String image = "data:image/png;base64,cHJpdmF0ZS1pbWFnZQ==";
        Client() { super("http://127.0.0.1:1/DocSystem"); }
        @Override public JSONObject describeRepositoryImage(Integer vid, String path, String name) {
            return JSON.parseObject("{kind:'image',pixels:[90,60],bytes:300}");
        }
        @Override public String downloadRepositoryImageDataUrl(Integer vid, String path, String name) {
            downloads++; if (denied) throw new SecurityException("denied"); return image;
        }
    }
    private static class Worker extends OfficeCoEditService {
        int calls; String action, username, chat, artifactOwner; JSONObject args, reply; DocSysClient client;
        Exception failure; RuntimeException artifactFailure; final byte[] png = {1, 2, 3, 4};
        Worker() { super(null, ""); }
        @Override public JSONObject verifyDocument(String username, String chat, DocSysClient client, JSONObject args) throws Exception {
            return execute(username, chat, client, "verify", args);
        }
        @Override public JSONObject execute(String username, String chat, DocSysClient client, String action, JSONObject args) throws Exception {
            calls++; this.username = username; this.chat = chat; this.client = client; this.action = action; this.args = args;
            if (failure != null) throw failure; return reply;
        }
        @Override public byte[] readArtifact(String username, String chat, String id) throws IOException {
            artifactOwner = username + "/" + chat + "/" + id; if (artifactFailure != null) throw artifactFailure; return png;
        }
    }
}
