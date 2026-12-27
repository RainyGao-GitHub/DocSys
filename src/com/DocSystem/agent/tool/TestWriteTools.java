package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * T3.2 护栏：写操作工具组 + 确认门。
 *
 * 覆盖：
 *  - DocSysToolFactory.createFullRegistry：写工具全部 isWrite+needsConfirm；只读工具无
 *  - 确认门：needsConfirm 工具执行前触发 gate.confirm
 *  - 拒绝：gate 返回 false → 工具不执行，返回"被用户拒绝"
 *  - 批准：gate 返回 true → 工具正常执行
 *  - NOOP 门（默认）：直接放行
 *  - 只读工具不触发确认门
 */
public class TestWriteTools {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) {
        testWriteToolsFlags();
        testConfirmGateInvoked();
        testConfirmGateReject();
        testConfirmGateApprove();
        testNoopGatePassThrough();
        testReadToolsNoGate();
        testRagAiToolsRetired();
        testDeleteFailureResult();
        System.out.println("\n======== TestWriteTools: " + pass + " passed, " + fail + " failed ========");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void check(String name, boolean cond) {
        if (cond) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    // ---------- 测试 ----------

    private static void testDeleteFailureResult() {
        DocSysClient client = new DocSysClient("http://localhost:9999") {
            @Override
            public java.util.Map<String, Object> deleteDoc(Integer vid, Long docId, Long pid,
                    String path, String name, Integer type, String commitMsg) {
                return JSON.parseObject("{\"status\":\"fail\",\"errorCode\":\"NO_PERMISSION\",\"msgInfo\":\"Denied\"}");
            }
        };
        ToolRegistry registry = new ToolRegistry();
        registry.register(DocSysToolFactory.deleteDoc(client));
        ToolResult result = registry.execute("delete_doc",
                JSON.parseObject("{\"vid\":1,\"path\":\"\",\"name\":\"a.txt\"}"));
        check("server deletion failure is not a successful tool result", !result.success);
        check("server deletion failure preserves its error code", result.error != null && result.error.contains("NO_PERMISSION"));
    }

    private static void testWriteToolsFlags() {
        // 构造（不执行 HTTP，仅验证定义）
        DocSysClient client = new DocSysClient("http://localhost:9999");
        ToolRegistry reg = DocSysToolFactory.createFullRegistry(client);

        // 仓库管理工具（create/delete/update/backup_repos、query_backup_status）已下线（2026-12-27）
        String[] writeTools = {"create_folder",
                "write_file", "restore_doc_version", "write_office", "write_note", "delete_doc", "rename_doc", "move_doc", "copy_doc",
                "create_doc_share"};
        for (String name : writeTools) {
            ToolDefinition def = reg.find(name);
            check("write tool registered: " + name, def != null);
            if (def != null) {
                check(name + " isWrite", def.isWrite);
                check(name + " needsConfirm", def.needsConfirm);
            }
        }
        check("full registry size=21", reg.size() == 21);
    }

    private static void testConfirmGateInvoked() {
        AtomicInteger gateCalls = new AtomicInteger();
        AtomicBoolean executed = new AtomicBoolean(false);
        ToolRegistry reg = new ToolRegistry();
        reg.register(writeTool("my_write", () -> executed.set(true)));
        reg.setConfirmGate((name, args) -> {
            gateCalls.incrementAndGet();
            return true;
        });

        ToolResult r = reg.execute("my_write", new JSONObject());
        check("gate invoked", gateCalls.get() == 1);
        check("executor ran", executed.get() && r.success);
    }

    private static void testConfirmGateReject() {
        AtomicBoolean executed = new AtomicBoolean(false);
        ToolRegistry reg = new ToolRegistry();
        reg.register(writeTool("my_write", () -> executed.set(true)));
        reg.setConfirmGate((name, args) -> false);  // 拒绝

        ToolResult r = reg.execute("my_write", new JSONObject());
        check("reject: not success", !r.success);
        check("reject: message", r.error != null && r.error.contains("拒绝"));
        check("reject: executor NOT run", !executed.get());
    }

    private static void testConfirmGateApprove() {
        AtomicBoolean executed = new AtomicBoolean(false);
        ToolRegistry reg = new ToolRegistry();
        reg.register(writeTool("my_write", () -> executed.set(true)));
        reg.setConfirmGate((name, args) -> true);  // 批准

        ToolResult r = reg.execute("my_write", new JSONObject());
        check("approve: success", r.success);
        check("approve: executor run", executed.get());
    }

    private static void testNoopGatePassThrough() {
        AtomicBoolean executed = new AtomicBoolean(false);
        ToolRegistry reg = new ToolRegistry();
        reg.register(writeTool("my_write", () -> executed.set(true)));
        // 默认 NOOP 门

        ToolResult r = reg.execute("my_write", new JSONObject());
        check("noop gate: success", r.success);
        check("noop gate: executor run", executed.get());
    }

    private static void testReadToolsNoGate() {
        AtomicInteger gateCalls = new AtomicInteger();
        ToolRegistry reg = new ToolRegistry();
        reg.register(readTool("read_only"));
        reg.setConfirmGate((name, args) -> {
            gateCalls.incrementAndGet();
            return true;
        });

        ToolResult r = reg.execute("read_only", new JSONObject());
        check("read tool: success", r.success);
        check("read tool: gate NOT invoked", gateCalls.get() == 0);
    }

    // ---------- T3.3 RAG/AI 工具（P4 后：rag_chat / list_ai_models / get_sys_config 均已下线） ----------

    private static void testRagAiToolsRetired() {
        DocSysClient client = new DocSysClient("http://localhost:9999");
        ToolRegistry reg = DocSysToolFactory.createReadOnlyRegistry(client);

        check("rag_chat retired (P4)", reg.find("rag_chat") == null);
        check("list_ai_models retired (P4)", reg.find("list_ai_models") == null);
        check("get_sys_config retired (P4)", reg.find("get_sys_config") == null);
        check("ai_chat NOT registered by default (redundant w/ LLMService)", reg.find("ai_chat") == null);
    }

    // ---------- 辅助 ----------

    private static ToolDefinition writeTool(String name, Runnable executor) {
        return ToolDefinition.builder(name, "write tool", args -> {
            executor.run();
            return ToolResult.ok("ok");
        }).isWrite(true).needsConfirm(true).build();
    }

    private static ToolDefinition readTool(String name) {
        return ToolDefinition.builder(name, "read tool", args -> ToolResult.ok("ok")).build();
    }
}
