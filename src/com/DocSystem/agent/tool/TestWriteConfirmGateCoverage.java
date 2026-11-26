package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * R3-2 批 2 护栏：**"声明了 needsConfirm 的写工具必须真的弹确认"**。
 *
 * <p>由来（2026-09-20 页面 E2E 抓到的安全缺陷）：一句"新建文件 + 读回 + 写备注 + 删除"
 * 全程**只弹了 1 次确认框**（只有 delete_doc）。根因不在工具定义，而在确认门：
 * <pre>
 * AuditWriteConfirmGate.confirm() → createPendingEntry() → isWriteOperation(名字)
 *   isWriteOperation 是早期用 **skill 名字子串** 拼的启发式：
 *   contains("delete"/"add_"/"create_"/"upload"/"backup"/"restore"/"wipe"/"rename"/"move_"/"copy_")
 *   → write_file / write_note / update_repos / run_skill 一个都不命中
 *   → createPendingEntry 返回 null → 门内 `return true`（静默放行！）
 * </pre>
 * 即：工具声明了 needsConfirm，但用户既看不到确认框，也没有审计记录。
 *
 * <p>本护栏两条锁：
 * <ol>
 *   <li><b>数据驱动</b>：注册表里**每个** needsConfirm=true 的工具名，
 *       `AuditLogService.isWriteOperation(name)` 必须为 true（防白名单与工具集脱节）；</li>
 *   <li><b>结构锁</b>：确认门必须用 force 入口（`..., true)`），且**不得**在拿不到 token 时 `return true`。</li>
 * </ol>
 */
public class TestWriteConfirmGateCoverage {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) throws Exception {
        testWhitelistCoversAllWriteTools();
        testGateStructure();
        testArgsSummary();
        testRiskCatalogCoverage();
        testModeDecisions();
        testNoAutoDecisionOnTimeout();
        testMoveDirScope();
        testConfirmAuthorization();
        testConfirmPreview();
        System.out.println("\n======== TestWriteConfirmGateCoverage: " + pass + " passed, " + fail
                + " failed ========");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void check(String name, boolean cond) {
        check(name, cond, null);
    }

    private static void check(String name, boolean cond, String detail) {
        if (cond) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name + (detail == null ? "" : "  -> " + detail));
        }
    }

    /** ① 审计白名单必须覆盖全部 needsConfirm 工具（isWriteOperation 是纯名字函数，可离线跑） */
    private static void testWhitelistCoversAllWriteTools() throws Exception {
        com.DocSystem.agent.controller.AuditLogService audit;
        try {
            audit = new com.DocSystem.agent.controller.AuditLogService();
        } catch (Throwable t) {
            check("能离线构造 AuditLogService（lint 前置）", false, String.valueOf(t));
            return;
        }
        DocSysClient client = new DocSysClient("http://127.0.0.1:1/DocSystem");
        ToolRegistry reg = DocSysToolFactory.createFullRegistry(client);
        reg.register(DocSysToolFactory.runSkillTool(null, null));
        reg.registerAll(OfficeToolFactory.createTools("alice", "chat", client, null, ""));

        List<String> missing = new ArrayList<String>();
        int writeTools = 0;
        for (ToolDefinition d : reg.list()) {
            if (!d.needsConfirm) {
                continue;
            }
            writeTools++;
            if (!audit.isWriteOperation(d.name)) {
                missing.add(d.name);
            }
        }
        check("注册表里有写工具（数量 " + writeTools + "）", writeTools >= 10, "count=" + writeTools);
        check("每个 needsConfirm 工具都被 isWriteOperation 收录（曾经漏了 write_file/write_note 等）",
                missing.isEmpty(), "未被收录=" + missing);

        // 反向确认启发式确实会漏（回归价值：这四条正是原缺口）
        check("write_file 现在被收录（原来 false → 不弹确认）", audit.isWriteOperation("write_file"));
        check("write_note 现在被收录", audit.isWriteOperation("write_note"));
        check("update_repos 现在被收录", audit.isWriteOperation("update_repos"));
        check("run_skill 现在被收录", audit.isWriteOperation("run_skill"));
        check("只读工具不被误判为写操作",
                !audit.isWriteOperation("list_docs") && !audit.isWriteOperation("get_doc")
                        && !audit.isWriteOperation("search_files") && !audit.isWriteOperation("list_repos"));
    }

    /** ② 结构锁：确认门不得按名字猜、拿不到 token 不得放行 */
    private static void testGateStructure() {
        String gate = readSource("src/com/DocSystem/agent/tool/AuditWriteConfirmGate.java");
        String audit = readSource("src/com/DocSystem/agent/controller/AuditLogService.java");
        if (gate == null || audit == null) {
            check("能读到确认门与审计服务源码（lint 前置）", false);
            return;
        }
        check("确认门用 force 入口创建审计（..., true)", gate.contains("clientIp, traceId, true)"), gate);
        check("确认门不再把“不在白名单”当成放行（无 `非写操作` 注释分支）",
                !gate.contains("非写操作（isWriteOperation 未收录）→ 不拦截"), gate);
        check("拿不到 token 时拒绝执行（fail-closed）",
                gate.contains("refusing to execute") && gate.contains("return false;"), gate);
        check("确认门不再直接引用 isWriteOperation", !gate.contains("isWriteOperation"), gate);
        check("审计服务保留 force 重载", audit.contains("boolean force"), audit);
        check("审计服务无 force 时仍走名字判断（兼容旧调用方）",
                audit.contains("if (!force && !isWriteOperation(operation))"), audit);
    }

    /**
     * ④ P1：每个 needsConfirm 工具都必须有**显式风险登记**（或工具自带 riskClass）。
     *
     * <p>目的：新增写工具忘了登记 → 这条直接红，而不是静默按 fail-safe（绝对保护）
     * 或更糟的 NORMAL 放行。自动档/全部允许档的行为全靠这张表。</p>
     */
    private static void testRiskCatalogCoverage() {
        DocSysClient client = new DocSysClient("http://127.0.0.1:1/DocSystem");
        ToolRegistry reg = DocSysToolFactory.createFullRegistry(client);
        reg.register(DocSysToolFactory.runSkillTool(null, null));

        List<String> unregistered = new ArrayList<String>();
        for (ToolDefinition d : reg.list()) {
            if (!d.needsConfirm) {
                continue;
            }
            if (d.riskClass == null
                    && !com.DocSystem.agent.permission.ToolRiskCatalog.isRegistered(d.name)) {
                unregistered.add(d.name);
            }
        }
        check("每个 needsConfirm 工具都有风险登记（或显式 riskClass）",
                unregistered.isEmpty(), "未登记=" + unregistered);
        check("delete_repos 登记为绝对保护",
                com.DocSystem.agent.permission.ToolRiskCatalog.registered("delete_repos")
                        == com.DocSystem.agent.permission.ToolRisk.ABSOLUTE);
        // 2026-10-10 裁定 D8：移动/改名由 DESTRUCTIVE 降为 NORMAL（对齐 Claude Code acceptEdits 的 mv/cp）
        check("删文档/更新仓库 = 破坏性（硬清单）",
                com.DocSystem.agent.permission.ToolRiskCatalog.registered("delete_doc")
                        == com.DocSystem.agent.permission.ToolRisk.DESTRUCTIVE
                        && com.DocSystem.agent.permission.ToolRiskCatalog.registered("update_repos")
                        == com.DocSystem.agent.permission.ToolRisk.DESTRUCTIVE);
        check("移动/改名 = 常规（D8 降级后；自动档不再确认）",
                com.DocSystem.agent.permission.ToolRiskCatalog.registered("move_doc")
                        == com.DocSystem.agent.permission.ToolRisk.NORMAL
                        && com.DocSystem.agent.permission.ToolRiskCatalog.registered("rename_doc")
                        == com.DocSystem.agent.permission.ToolRisk.NORMAL);
        check("外链分享 = 权限变更",
                com.DocSystem.agent.permission.ToolRiskCatalog.registered("create_doc_share")
                        == com.DocSystem.agent.permission.ToolRisk.PERMISSION);
    }

    /**
     * ⑤ P1：模式判定真的作用在确认门上（不是只测纯函数）。
     *
     * <p>用手动、自动、全部允许、计划四个档位驱动 {@link ToolRegistry#execute}，
     * 断言确认门的调用次数与执行结果；另验证"策略未注入 = 行为同改造前"。</p>
     */
    private static void testModeDecisions() {
        final List<String> gateCalls = new ArrayList<String>();
        ToolRegistry reg = new ToolRegistry();
        reg.register(fakeWrite("write_file"));
        reg.register(fakeWrite("delete_doc"));
        reg.register(fakeWrite("delete_repos"));
        reg.setConfirmGate((name, a) -> {
            gateCalls.add(name);
            return true;
        });

        // 手动档：三个都弹
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.MANUAL, null));
        reg.execute("write_file", new com.alibaba.fastjson.JSONObject(), false);
        reg.execute("delete_doc", new com.alibaba.fastjson.JSONObject(), false);
        reg.execute("delete_repos", new com.alibaba.fastjson.JSONObject(), false);
        check("手动档：3 个写工具都经确认门", gateCalls.size() == 3, String.valueOf(gateCalls));

        // 自动档：常规不弹，危险/绝对保护弹
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.AUTO, null));
        ToolResult w = reg.execute("write_file", new com.alibaba.fastjson.JSONObject(), false);
        check("自动档：write_file 不弹确认", gateCalls.isEmpty(), String.valueOf(gateCalls));
        check("自动档：write_file 真的执行了", w.success);
        reg.execute("delete_doc", new com.alibaba.fastjson.JSONObject(), false);
        reg.execute("delete_repos", new com.alibaba.fastjson.JSONObject(), false);
        check("自动档：delete_doc / delete_repos 仍弹（硬清单 + 绝对保护）",
                gateCalls.size() == 2 && gateCalls.contains("delete_doc")
                        && gateCalls.contains("delete_repos"), String.valueOf(gateCalls));

        // 全部允许档：常规/危险都不弹，删仓库仍弹
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.ALLOW_ALL, null));
        reg.execute("write_file", new com.alibaba.fastjson.JSONObject(), false);
        reg.execute("delete_doc", new com.alibaba.fastjson.JSONObject(), false);
        check("全部允许档：常规与危险都不弹", gateCalls.isEmpty(), String.valueOf(gateCalls));
        reg.execute("delete_repos", new com.alibaba.fastjson.JSONObject(), false);
        check("全部允许档：delete_repos 仍弹（绝对保护）",
                gateCalls.size() == 1 && "delete_repos".equals(gateCalls.get(0)), String.valueOf(gateCalls));

        // 自动档 + 规则命中：危险项不再弹
        List<com.DocSystem.agent.permission.PermissionRule> rules =
                new ArrayList<com.DocSystem.agent.permission.PermissionRule>();
        rules.add(new com.DocSystem.agent.permission.PermissionRule(
                com.DocSystem.agent.permission.PermissionRule.Kind.TOOL, "delete_doc", null, null));
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.AUTO, rules));
        reg.execute("delete_doc", new com.alibaba.fastjson.JSONObject(), false);
        check("自动档 + 规则命中：delete_doc 不弹（消除确认疲劳）",
                gateCalls.isEmpty(), String.valueOf(gateCalls));

        // 自动档 + 规则命中：绝对保护仍弹（规则不可豁免）
        rules.add(new com.DocSystem.agent.permission.PermissionRule(
                com.DocSystem.agent.permission.PermissionRule.Kind.TOOL, "delete_repos", null, null));
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.AUTO, rules));
        reg.execute("delete_repos", new com.alibaba.fastjson.JSONObject(), false);
        check("自动档 + 规则命中：delete_repos 仍弹（绝对保护优先）",
                gateCalls.size() == 1, String.valueOf(gateCalls));

        // 计划档：写操作被拒且不弹
        gateCalls.clear();
        reg.setPermissionContext(new com.DocSystem.agent.permission.PermissionContext(
                com.DocSystem.agent.permission.PermissionMode.PLAN, null));
        ToolResult denied = reg.execute("write_file", new com.alibaba.fastjson.JSONObject(), false);
        check("计划档：写操作被拒绝（提示改出计划）",
                !denied.success && denied.error != null && denied.error.contains("计划模式"),
                String.valueOf(denied.error));
        check("计划档：不触发确认门", gateCalls.isEmpty(), String.valueOf(gateCalls));

        // 策略未注入：行为同改造前（每次都弹）
        gateCalls.clear();
        reg.setPermissionContext(null);
        reg.execute("write_file", new com.alibaba.fastjson.JSONObject(), false);
        check("未注入策略：仍每次都弹（向后兼容）", gateCalls.size() == 1, String.valueOf(gateCalls));
    }

    private static ToolDefinition fakeWrite(String name) {
        return ToolDefinition.builder(name, "fake" + name, a -> ToolResult.ok("ok"))
                .isWrite(true).needsConfirm(true).build();
    }

    /**
     * ⑥ ★ V8 / D5：**等待超时不做任何自动决定**（既不自动批准、也不自动否决）。
     *
     * <p>改造前 `waitForApproval` 到点就 `return false`——等价于"用户没及时答 = 自动否决"，
     * 于是"离开网络一会儿回来再点批准"必然失败；对高频写操作（整理目录）尤其致命。
     * 现在：只要**有确认通道**（SSE，即界面上能答复），到点只 WARN 一次并**继续等**，
     * 批准/拒绝只由用户决定；去重计时靠 {@code agent.tool-loop.confirm-timeout}（默认 0 = 无限）。</p>
     *
     * <p>用假 `AuditLogService`（可控状态）+ 真 `AuditWriteConfirmGate`：把等待上限配成 1s，
     * 断言 1.6s 后调用**仍未返回**，且此后用户的答复依然生效。</p>
     */
    private static void testNoAutoDecisionOnTimeout() throws Exception {
        // ① 到点不否决：1s 上限 → 1.6s 后仍在等；此后"批准"仍然生效
        java.util.concurrent.atomic.AtomicReference<String> status =
                new java.util.concurrent.atomic.AtomicReference<String>("PENDING");
        AuditWriteConfirmGate gate = new AuditWriteConfirmGate(
                fakeAuditService(status), "u1", "s1", "127.0.0.1", "trace-v8a", 1);
        gate.setConfirmEventSink(withConfirmChannel());
        final boolean[] result = new boolean[1];
        Thread t = new Thread(() -> {
            try {
                result[0] = gate.confirm("move_doc", moveArgs());
            } catch (Throwable ignore) {
                // 异常即失败：result 保持 false
            }
        }, "v8-no-auto-decision");
        t.setDaemon(true);
        t.start();
        Thread.sleep(1700);
        check("V8：越过等待上限（1s）后仍在等 —— 没自动批准也没自动否决", t.isAlive());
        check("V8：越过上限后审计条目仍是 PENDING", "PENDING".equals(status.get()), String.valueOf(status.get()));
        check("V8：等待期间挂起位被占用", AuditWriteConfirmGate.pendingConfirms() == 1,
                String.valueOf(AuditWriteConfirmGate.pendingConfirms()));
        status.set("APPROVED");
        t.join(5000);
        check("V8：越过上限之后用户再批准 → 操作照样被批准执行", !t.isAlive() && result[0]);
        check("V8：确认门返回后挂起位已释放", AuditWriteConfirmGate.pendingConfirms() == 0,
                String.valueOf(AuditWriteConfirmGate.pendingConfirms()));

        // ② 到点也不批准：用户的"拒绝"照常按拒绝收场
        java.util.concurrent.atomic.AtomicReference<String> status2 =
                new java.util.concurrent.atomic.AtomicReference<String>("PENDING");
        AuditWriteConfirmGate gate2 = new AuditWriteConfirmGate(
                fakeAuditService(status2), "u1", "s1", "127.0.0.1", "trace-v8b", 1);
        gate2.setConfirmEventSink(withConfirmChannel());
        final boolean[] result2 = new boolean[]{true};
        Thread t2 = new Thread(() -> {
            try {
                result2[0] = gate2.confirm("move_doc", moveArgs());
            } catch (Throwable ignore) {
                result2[0] = true;
            }
        }, "v8-reject-after-timeout");
        t2.setDaemon(true);
        t2.start();
        Thread.sleep(1300);
        status2.set("REJECTED");
        t2.join(5000);
        check("V8：越过上限之后用户拒绝 → 返回 false（拒绝照常生效）", !t2.isAlive() && !result2[0]);
        check("V8：两条等待都收场后挂起位归零", AuditWriteConfirmGate.pendingConfirms() == 0,
                String.valueOf(AuditWriteConfirmGate.pendingConfirms()));
    }

    /**
     * ④ 确认弹窗的"内容预览"：批准前能看到要写入的正文 / 要执行的修改 / 被删目录里有什么。
     * （2026-11-09 实测：write_office 只显示 spec=&lt;223 字符&gt;，删目录不提示里面有几个文件）
     */
    private static void testConfirmPreview() throws Exception {
        //工具 → 注册表 → 确认门：预览原样传到门里；预览抛异常也照常弹确认（只是没预览）
        final String[] seenDetail = new String[2];
        ToolRegistry reg = new ToolRegistry();
        reg.register(ToolDefinition.builder("write_file", "写", a -> ToolResult.ok("ok"))
                .isWrite(true).needsConfirm(true).confirmDetail(a -> "内容预览：\nhello").build());
        reg.register(ToolDefinition.builder("write_note", "写备注", a -> ToolResult.ok("ok"))
                .isWrite(true).needsConfirm(true).confirmDetail(a -> {
                    throw new IllegalStateException("boom");
                }).build());
        reg.setConfirmGate(new WriteConfirmGate() {
            @Override
            public boolean confirm(String toolName, com.alibaba.fastjson.JSONObject args) {
                return true;
            }

            @Override
            public boolean confirm(String toolName, com.alibaba.fastjson.JSONObject args, String detail) {
                seenDetail["write_file".equals(toolName) ? 0 : 1] = detail;
                return true;
            }
        });
        reg.execute("write_file", new com.alibaba.fastjson.JSONObject());
        ToolResult noted = reg.execute("write_note", new com.alibaba.fastjson.JSONObject());
        check("预览：注册表把工具预览传给确认门", "内容预览：\nhello".equals(seenDetail[0]), seenDetail[0]);
        check("预览：生成失败 → 仍走确认、预览为空", noted.success && seenDetail[1] == null,
                noted + " / " + seenDetail[1]);

        //确认门：预览进入推送给前端的弹窗文案
        final String[] pushed = new String[1];
        AuditWriteConfirmGate gate = new AuditWriteConfirmGate(
                fakeAuditService(new java.util.concurrent.atomic.AtomicReference<String>("APPROVED")),
                "u1", "s1", "127.0.0.1", "trace-preview", 1);
        gate.setConfirmEventSink((toolName, confirmToken, message) -> pushed[0] = message);
        check("预览：确认门照常批准", gate.confirm("write_office", moveArgs(), "内容预览：\n第一段"));
        check("预览：弹窗文案写明目标文件和预览，不再罗列原始参数", pushed[0] != null && pushed[0].startsWith("目标：66666/a.txt")
                && !pushed[0].contains("参数：") && pushed[0].contains("内容预览：\n第一段"), pushed[0]);

        //各写工具都声明了预览
        ToolRegistry full = DocSysToolFactory.createFullRegistry(new DocSysClient("http://127.0.0.1:1/DocSystem"));
        for (String t : new String[]{"write_file", "write_note", "write_office", "delete_doc"}) {
            check("预览：" + t + " 声明了 confirmDetail", full.find(t) != null && full.find(t).confirmDetail != null);
        }

        //渲染内容
        com.alibaba.fastjson.JSONObject office = new com.alibaba.fastjson.JSONObject();
        office.put("spec", "{\"paragraphs\":[{\"text\":\"会议纪要\",\"style\":\"Title\"},\"议题1：待定\","
                + "{\"table\":[[\"事项\",\"负责人\"],[\"写方案\",\"张三\"]]}]}");
        String op = DocSysToolFactory.officeSpecPreview(office);
        check("预览：write_office 段落与表格都可见", op != null && op.contains("会议纪要") && op.contains("议题1：待定")
                && op.contains("| 事项 | 负责人 |") && op.contains("| 写方案 | 张三 |"), op);
        office.put("spec", "{\"header\":\"项目资料\",\"pageNumbers\":true,\"paragraphs\":[{\"style\":\"Heading1\","
                + "\"runs\":[{\"text\":\"结论\",\"bold\":true},{\"text\":\"与建议\"}]}]}");
        String rich = DocSysToolFactory.officeSpecPreview(office);
        check("rich text preview retains all run text and document settings", rich.contains("结论与建议")
                && rich.contains("Heading1") && rich.contains("项目资料") && rich.contains("页码"), rich);
        office.put("spec", "{\"slides\":[{\"title\":\"封面\",\"bullets\":[\"要点A\"]}]}");
        String sp = DocSysToolFactory.officeSpecPreview(office);
        check("预览：write_office pptx 页面大纲", sp != null && sp.contains("第 1 页：封面") && sp.contains("• 要点A"), sp);

        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < DocSysToolFactory.CONFIRM_PREVIEW_MAX + 50; i++) {
            longText.append('字');
        }
        com.alibaba.fastjson.JSONObject text = new com.alibaba.fastjson.JSONObject();
        text.put("content", longText.toString());
        String tp = DocSysToolFactory.textPreview(text);
        check("预览：长正文截断并注明总字数", tp != null && tp.contains("以下省略，共 "
                + (DocSysToolFactory.CONFIRM_PREVIEW_MAX + 50) + " 字"), tp == null ? null : tp.substring(tp.length() - 30));

        java.util.Map<String, Object> dir = new java.util.HashMap<String, Object>();
        dir.put("status", "ok");
        java.util.List<Object> items = new java.util.ArrayList<Object>();
        java.util.Map<String, Object> f = new java.util.HashMap<String, Object>();
        f.put("name", "会议纪要.docx");
        f.put("type", 1);
        java.util.Map<String, Object> d = new java.util.HashMap<String, Object>();
        d.put("name", "附件");
        d.put("type", 2);
        items.add(f);
        items.add(d);
        dir.put("data", items);
        String dp = DocSysToolFactory.describeDirForDelete(dir);
        check("预览：删目录说明项数、名字和子目录", dp.contains("2 项") && dp.contains("会议纪要.docx")
                && dp.contains("附件") && dp.contains("1 个子目录"), dp);
        dir.put("data", new java.util.ArrayList<Object>());
        check("预览：空目录", DocSysToolFactory.describeDirForDelete(dir).contains("空目录"));
        dir.put("status", "fail");
        check("预览：列不出明细时不谎称空目录",
                DocSysToolFactory.describeDirForDelete(dir).contains("未能列出明细"));
    }

    /** 假审计服务：状态由测试控制（真实实现要 DB，离线跑不了） */
    private static com.DocSystem.agent.controller.AuditLogService fakeAuditService(
            final java.util.concurrent.atomic.AtomicReference<String> status) {
        return new com.DocSystem.agent.controller.AuditLogService() {
            @Override
            public String createPendingEntry(String userId, String sessionId, String operation,
                                             java.util.Map<String, String> params, String clientIp,
                                             String traceId, boolean force) {
                return "TOKEN-V8";
            }

            @Override
            public String getStatusByConfirmToken(String confirmToken) {
                return status.get();
            }
        };
    }

    /** "有界面能答复"的推送通道（非 NOOP：判断无限等待时会看它） */
    private static ConfirmEventSink withConfirmChannel() {
        return (toolName, confirmToken, message) -> { };
    }

    private static com.alibaba.fastjson.JSONObject moveArgs() {
        com.alibaba.fastjson.JSONObject args = new com.alibaba.fastjson.JSONObject();
        args.put("vid", 5);
        args.put("path", "66666/");
        args.put("name", "a.txt");
        return args;
    }

    /** ③ R3-9：确认弹窗必须能看到“到底动哪个对象” */
    private static void testArgsSummary() {
        com.alibaba.fastjson.JSONObject args = new com.alibaba.fastjson.JSONObject();
        args.put("vid", 5);
        args.put("path", "66666/");
        args.put("name", "a.txt");
        args.put("content", "短文本");
        String s = AuditWriteConfirmGate.summarizeArgs(args);
        System.out.println("---- 参数摘要 (len=" + s.length() + ") ----");
        System.out.println(s);
        check("摘要含 vid/path/name", s.contains("vid=5") && s.contains("path=66666/") && s.contains("name=a.txt"), s);
        check("短值原样显示", s.contains("content=短文本"), s);
        args.put(com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION, true);
        check("选区外确认摘要隐藏内部标记",
                !AuditWriteConfirmGate.summarizeArgs(args).contains(com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION));

        // 长文本只给长度（写 1MB 文件不能把正文堆进弹窗）
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            big.append("正文字符").append(i);
        }
        com.alibaba.fastjson.JSONObject longArgs = new com.alibaba.fastjson.JSONObject();
        longArgs.put("name", "big.md");
        longArgs.put("content", big.toString());
        String ls = AuditWriteConfirmGate.summarizeArgs(longArgs);
        check("长文本只给长度", ls.contains("content=<" + big.length() + " 字符>"), ls);
        check("摘要里不含正文", !ls.contains("正文字符"), ls);
        check("摘要 < 200 字符", ls.length() < 200, "len=" + ls.length());

        // 敏感参数脱敏（分享密码/令牌）
        com.alibaba.fastjson.JSONObject sec = new com.alibaba.fastjson.JSONObject();
        sec.put("name", "a.txt");
        sec.put("sharePwd", "s3cretPwd");
        sec.put("token", "abcdef123456");
        String ss = AuditWriteConfirmGate.summarizeArgs(sec);
        check("sharePwd 脱敏为 ***", ss.contains("sharePwd=***"), ss);
        check("token 脱敏为 ***", ss.contains("token=***"), ss);
        check("摘要不含密码/令牌原文", !ss.contains("s3cretPwd") && !ss.contains("abcdef123456"), ss);

        // 空值/空参/换行/预算
        com.alibaba.fastjson.JSONObject sparse = new com.alibaba.fastjson.JSONObject();
        sparse.put("vid", 5);
        sparse.put("path", "");
        sparse.put("commitMsg", null);
        check("空值与 null 被跳过", "vid=5".equals(AuditWriteConfirmGate.summarizeArgs(sparse)),
                AuditWriteConfirmGate.summarizeArgs(sparse));
        check("空参数返回空串", "".equals(AuditWriteConfirmGate.summarizeArgs(new com.alibaba.fastjson.JSONObject())));
        check("null 不炸", "".equals(AuditWriteConfirmGate.summarizeArgs(null)));
        com.alibaba.fastjson.JSONObject nl = new com.alibaba.fastjson.JSONObject();
        nl.put("content", "第一行\n第二行");
        check("换行被压平成空格", AuditWriteConfirmGate.summarizeArgs(nl).contains("第一行 第二行"),
                AuditWriteConfirmGate.summarizeArgs(nl));
        com.alibaba.fastjson.JSONObject many = new com.alibaba.fastjson.JSONObject();
        for (int i = 0; i < 60; i++) {
            many.put("k" + i, "value" + i);
        }
        check("参数很多时受总预算约束（≤401）",
                AuditWriteConfirmGate.summarizeArgs(many).length() <= AuditWriteConfirmGate.ARG_SUMMARY_MAX + 1,
                "len=" + AuditWriteConfirmGate.summarizeArgs(many).length());

        // 消息契约：确认文案必须带上参数摘要（否则弹窗又变成“只显示工具名”）
        String gate = readSource("src/com/DocSystem/agent/tool/AuditWriteConfirmGate.java");
        check("确认文案拼接了参数摘要", gate != null && gate.contains("\"\\n参数：\" + summary"), "");
    }

    /**
     * ⑦ D9 补锁：**目录级授权对"移动/复制"必须真的可用**。
     *
     * <p>2026-10-10 验证期发现：`move_doc`/`copy_doc` 的目录参数是 `srcPath`/`dstPath`（不是 `path`），
     * 而目录规则只认 `path` ⇒ 弹窗给不出目录选项、规则也永远命中不了，"整理目录"的脱身入口形同虚设。
     * 这里锁三处（服务端事件 / 规则匹配 / 前端选项）。</p>
     */
    private static void testMoveDirScope() {
        String reg = readSource("src/com/DocSystem/agent/permission/PermissionRule.java");
        String ctrl = readSource("src/com/DocSystem/agent/controller/AgentController.java");
        String html = readSource("WebRoot/web/agent/index.html");
        if (reg == null || ctrl == null || html == null) {
            check("能读到权限规则/控制层/前端页面源码（lint 前置）", false);
            return;
        }
        check("规则匹配覆盖 path/srcPath/dstPath（否则移动的目录授权永远不命中）",
                reg.contains("DIR_ARGS = {\"path\", \"srcPath\", \"dstPath\"}") && reg.contains("callDirs(args)"),
                reg.contains("DIR_ARGS") ? "" : "DIR_ARGS 缺失");
        check("confirm 事件带目录列表（前端据此给出目录选项）",
                ctrl.contains("\\\"dirs\\\":") && ctrl.contains("dirArrayJson(")
                        && ctrl.contains("PermissionRule.DIR_ARGS"));
        check("确认弹窗按目录列表生成选项（源目录/目标目录各一组）",
                html.contains("collectConfirmDirs") && html.contains("confirmScopeDirs")
                        && html.contains("'dirAll:' + i")
                        && html.contains("showConfirmModal(event.operation, event.confirmToken, event.message, event)"));
        check("恢复未决确认时按 JSON 解析参数并收集目录（含根目录空串）",
                html.contains("function putScopeParam") && html.contains("'dstPath'"));
        check("待确认恢复**同时**按对话会话 id 与 HTTP 会话 id 查询（审计里存的是 jsessionid）",
                ctrl.contains("collectPending(byToken, currentHttpSessionId(request))")
                        && ctrl.contains("findPendingBySessionId"));
        check("恢复出来的待确认带风险类别（绝对保护 → 前端不给放宽授权入口）",
                ctrl.contains("ToolRiskCatalog.registered(e.getOperation())")
                        && html.contains("extra.risk = it.risk"));
    }

    /**
     * ⑧ 2026-10-10 补锁：**确认接口的授权**（必须登录 + 待确认必须属于调用者 + 日志脱敏）。
     *
     * <p>由来：`POST /agent/confirm` 原来既不校验登录（全站拦截器对任何带
     * `X-Requested-With: XMLHttpRequest` 的请求直接放行）也不校验 token 归属，
     * 而 confirmToken 会明文进日志 ⇒ 拿到 token 的人**无需登录**就能"替用户批准"
     * 一个 `delete_repos` 这类最危险的操作。</p>
     */
    private static void testConfirmAuthorization() {
        String ctrl = readSource("src/com/DocSystem/agent/controller/AgentController.java");
        String gate = readSource("src/com/DocSystem/agent/tool/AuditWriteConfirmGate.java");
        if (ctrl == null || gate == null) {
            check("能读到控制层/确认门源码（lint 前置）", false);
            return;
        }
        check("① /confirm 必须登录（声明 request 并做 currentUser 校验）",
                ctrl.contains("public AgentResponse confirmOperation(@RequestBody Map<String, String> body,\n"
                        + "                                          HttpServletRequest request)")
                        && ctrl.contains("User user = currentUser(request);"));
        check("② /confirm 必须校验归属（ownedByCaller 在批准/拒绝之前）", () -> {
            int own = ctrl.indexOf("!ownedByCaller(entry, user, request)");
            int appr = ctrl.indexOf("auditLogService.approve(confirmToken");
            return own > 0 && appr > own;
        });
        check("③ /confirm/pending 的 sessionId 参数必须校验归属（isOwnedSessionId）",
                ctrl.contains("if (isOwnedSessionId(sessionId, user, request))"));
        check("④ 审计记录批准者（不再只写 'Approved by user'）",
                ctrl.contains("\"Approved by user: \" + operator"));
        check("⑤ 日志脱敏：控制层/确认门用 maskToken，不打印明文 token/session",
                ctrl.contains("AuditWriteConfirmGate.maskToken(") && gate.contains("maskToken(confirmToken)")
                        && !ctrl.contains("confirmToken={}, operation={}\",\n                                confirmToken"));
        check("⑥ 按会话分名额的挂起上限存在（避免一个会话锁死全局名额）",
                gate.contains("maxPendingConfirmsPerSession") && gate.contains("tryAcquirePendingSlot(String sessionKey)")
                        && gate.contains("pendingBusyMessage"));
        check("⑦ 重启后遗留 PENDING 作废：审计服务有启动清理 + mapper 有对应 UPDATE",
                readSource("src/com/DocSystem/agent/controller/AuditLogService.java") != null
                        && readSource("src/com/DocSystem/agent/controller/AuditLogService.java")
                                .contains("@PostConstruct")
                        && readSource("src/com/DocSystem/agent/controller/AuditLogService.java")
                                .contains("markPendingAbandonedBefore")
                        && readSource("src/mapper/AuditLogRepositoryMapper.xml")
                                .contains("markPendingAbandonedBefore"));
    }

    /** 带自定义条件的 check（供需要多步判断的 lint 用） */
    private static void check(String name, java.util.function.BooleanSupplier cond) {
        boolean ok;
        try {
            ok = cond.getAsBoolean();
        } catch (Throwable t) {
            ok = false;
        }
        check(name, ok, null);
    }

    private static String readSource(String relative) {
        File f = new File(relative);
        if (!f.exists()) {
            f = new File("D:/Dev/DocSys/" + relative);
        }
        if (!f.exists()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception e) {
            return null;
        }
        return sb.toString();
    }
}
