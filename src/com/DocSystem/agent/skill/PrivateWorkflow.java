package com.DocSystem.agent.skill;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** Parameter-only workflows; source values and tool results are never retained here. */
public final class PrivateWorkflow {
    private PrivateWorkflow() {}

    // query_backup_status 已于 2026-12-27 随仓库备份能力一并下线（须用户在管理后台手动执行）
    static final Set<String> TOOLS = new HashSet<>(Arrays.asList(
            "list_repos", "get_repos", "list_docs", "get_doc", "get_doc_history",
            "compare_docs", "search_files", "grep_files", "get_doc_share_list",
            "create_folder", "write_file", "write_office",
            "write_note", "delete_doc", "rename_doc", "move_doc",
            "copy_doc"));

    public static final class Failure extends RuntimeException {
        public final HttpStatus status;
        public Failure(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }

    static Failure invalid(String message) {
        return new Failure(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    static boolean sensitive(String name) {
        String key = name.replaceAll("[^A-Za-z0-9]", "").toLowerCase(java.util.Locale.ROOT);
        return key.contains("password") || key.contains("passwd") || key.contains("pwd")
                || key.contains("secret") || key.contains("token") || key.contains("apikey")
                || key.contains("cookie") || key.contains("authorization") || key.contains("credential")
                || key.contains("session") || key.contains("header");
    }

    static String typeOf(Object value) {
        if (value instanceof String) return "string";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long || value instanceof java.math.BigInteger) return "integer";
        if (value instanceof Number) return "number";
        return null;
    }

    static void validate(Object value, JSONObject declaration) {
        String actual = typeOf(value);
        String expected = declaration.getString("type");
        if (actual == null || !(actual.equals(expected) || ("number".equals(expected) && "integer".equals(actual)))) {
            throw invalid("Workflow input type does not match its declaration");
        }
        JSONArray allowed = declaration.getJSONArray("enum");
        if (allowed != null && !allowed.contains(value)) throw invalid("Workflow input is outside the tool enum");
    }
}
