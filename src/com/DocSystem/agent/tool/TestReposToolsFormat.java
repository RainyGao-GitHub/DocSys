package com.DocSystem.agent.tool;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * R3-2 工具体检（批 1）护栏：仓库管理 + 备份 + 当前用户 6 个工具的“输出契约 + 描述质量 + 参数命名”。
 *
 * <p>由来（2026-09-20 真机体检发现）：
 * <ul>
 *   <li>`get_login_user` 原样倒 JSON（含 tel/email 等个人信息，231 字符）；</li>
 *   <li>`create_repos` 描述只有 5 个字、`backup_repos`/`query_backup_status` 各 8 个字 → 模型无从下手；</li>
 *   <li>`update_repos` 用孤例参数名 `reposId`（其余工具都是 `vid`）；</li>
 *   <li>`backup_repos` 原样倒 JSON：1047 字符，内含 `reposAccess.accessUser.pwd`（密码哈希）、
 *       邮箱、手机号、requestIP —— 既占上下文又泄露敏感信息；</li>
 *   <li>`delete_repos` 描述写“不可恢复”，而实测**磁盘文件不会被删**（描述与事实不符）；</li>
 *   <li>`delete_repos{vid:不存在}` 让服务端 NPE → HTTP 500 + Tomcat HTML 错误页（4136 字符），
 *       工具把 fastjson 语法错报给模型；已修（服务端带 REPOS_NOT_FOUND + 客户端非 JSON 兜底）。</li>
 * </ul>
 */
public class TestReposToolsFormat {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) {
        testSchemas();
        testDescriptions();
        testLoginUserRender();
        System.out.println("\n======== TestReposToolsFormat: " + pass + " passed, " + fail + " failed ========");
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

    // ==================== schema ====================

    private static void testSchemas() {
        // 用假地址 client：只建 schema，不发请求
        com.DocSystem.agent.client.DocSysClient c =
                new com.DocSystem.agent.client.DocSysClient("http://127.0.0.1:1/DocSystem");

        // create_repos / delete_repos / update_repos / backup_repos / query_backup_status
        // 已下线（2026-12-27）：仓库管理动作须用户在管理后台手动执行
        check("get_login_user 无必填",
                required(DocSysToolFactory.getLoginUser(c)).equals("[]"),
                required(DocSysToolFactory.getLoginUser(c)));
    }

    private static String required(ToolDefinition d) {
        JSONArray arr = d.parameters == null ? null : d.parameters.getJSONArray("required");
        return arr == null ? "[]" : arr.toJSONString();
    }

    private static String propsOf(ToolDefinition d) {
        JSONObject props = d.parameters == null ? null : d.parameters.getJSONObject("properties");
        return props == null ? "" : props.toJSONString();
    }

    // ==================== 描述质量 ====================

    private static void testDescriptions() {
        com.DocSystem.agent.client.DocSysClient c =
                new com.DocSystem.agent.client.DocSysClient("http://127.0.0.1:1/DocSystem");
        // “描述只有几个字”就是这个批次的元凶：模型看不出行为/副作用/失败方式
        //（仓库管理类工具已随 2026-12-27 下线移除，此处只保留在册工具）
        checkMinDesc("get_login_user", DocSysToolFactory.getLoginUser(c), 40);
    }

    private static void checkMinDesc(String tool, ToolDefinition d, int min) {
        check(tool + " 描述足够具体（≥" + min + " 字符）", d.description.length() >= min,
                "descLen=" + d.description.length() + " desc=" + d.description);
    }

    // ==================== 渲染 ====================

    private static void testLoginUserRender() {
        Map<String, Object> resp = ok();
        Map<String, Object> user = new HashMap<String, Object>();
        user.put("name", "Admin");
        user.put("id", 1);
        user.put("type", 2);
        user.put("tel", "13777479349");
        user.put("email", "652055239@qq.com");
        user.put("pwd", "e3afed0047b08059d0fada10f400c1e5");
        resp.put("data", user);

        String s = DocSysToolFactory.formatLoginUser(resp);
        check("get_login_user 给出用户名与 userId", s.contains("Admin") && s.contains("userId=1"), s);
        check("get_login_user 角色文案", s.contains("超级管理员"), s);
        check("get_login_user 不含手机号/邮箱/密码字段", !s.contains("13777479349")
                && !s.contains("652055239@qq.com") && !s.contains("pwd") && !s.contains("e3afed0047b08059"), s);
        check("get_login_user 失败保留错误码",
                DocSysToolFactory.formatLoginUser(failResp("NOT_LOGIN", "未登录")).contains("[错误码: NOT_LOGIN"));
        check("userTypeLabel 0/1/2", "普通用户".equals(DocSysToolFactory.userTypeLabel(0))
                && "管理员".equals(DocSysToolFactory.userTypeLabel(1))
                && "超级管理员".equals(DocSysToolFactory.userTypeLabel(2)));
    }

    // testBackupRender / testCreateRender / testDeleteRender / testUpdateRender 已随
    // create_repos / delete_repos / update_repos / backup_repos / query_backup_status
    // 下线删除（2026-12-27）：仓库管理动作须用户在管理后台手动执行

    // ==================== fixtures ====================

    private static Map<String, Object> ok() {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("status", "ok");
        m.put("startTime", 1789906702659L);
        return m;
    }

    private static Map<String, Object> failResp(String code, String msg) {
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("status", "fail");
        m.put("errorCode", code);
        m.put("msgInfo", msg);
        return m;
    }

    /** 保留：确认测试类本身未意外依赖集合顺序 */
    private static List<?> unused() {
        return JSON.parseArray("[]");
    }
}
