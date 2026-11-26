package com.DocSystem.agent.audit;

import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.parser.Feature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Produces audit-only copies; never changes tool arguments or model results. */
public final class AuditLogSanitizer {
    private static final Set<String> SENSITIVE_FIELDS = new HashSet<>(Arrays.asList(
            "password", "token", "apikey", "secret", "authorization", "cookie",
            "jsessionid", "sessioncookie", "content", "filecontent", "filedata",
            "body", "credential", "privatekey", "accesstoken", "refreshtoken",
            "spec", "ops", "value", "memory", "memoryvalue"));

    // Only schema metadata may appear verbatim. Unknown payloads are summarized.
    private static final Set<String> METADATA_FIELDS = new HashSet<>(Arrays.asList(
            "vid", "reposid", "docid", "pid", "parentid", "srcvid", "dstvid",
            "path", "name", "srcpath", "dstpath", "srcname", "dstname",
            "targetpath", "targetname", "newname", "skillid", "key", "action",
            "type", "format", "mode", "offset", "limit", "page", "pagesize",
            "recursive", "overwrite", "version", "revision", "success", "status",
            "count", "length", "size"));

    private AuditLogSanitizer() {}

    public static String params(Map<String, ?> params) {
        if (params == null || params.isEmpty()) return null;
        return JSON.toJSONString(sanitize("", params, false));
    }

    public static String json(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            return JSON.toJSONString(sanitize("", JSON.parse(json,
                    Feature.DisableSpecialKeyDetect, Feature.OrderedField), false));
        } catch (RuntimeException e) {
            // Parser errors may include the original input. Never log them.
            return summary(json);
        }
    }

    private static Object sanitize(String key, Object value, boolean opaque) {
        if (value == null) return null;
        String field = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        if (SENSITIVE_FIELDS.contains(field)) return summary(value);
        // Skill arguments have arbitrary schemas, including misleading metadata names.
        opaque |= "params".equals(field) || "parameters".equals(field)
                || "arguments".equals(field) || "args".equals(field);
        if (value instanceof Map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                String childKey = String.valueOf(entry.getKey());
                copy.put(childKey, sanitize(childKey, entry.getValue(), opaque));
            }
            return copy;
        }
        if (value instanceof Iterable) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (Iterable<?>) value) copy.add(sanitize(key, item, opaque));
            return copy;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.startsWith("{") || text.startsWith("[") || text.startsWith("\"")) {
                try {
                    return sanitize(key, JSON.parse(text,
                            Feature.DisableSpecialKeyDetect, Feature.OrderedField), opaque);
                } catch (RuntimeException e) {
                    return summary(value);
                }
            }
        }
        if (!opaque && METADATA_FIELDS.contains(field)) {
            if (value instanceof String) return metadata((String) value);
            if (value instanceof Number || value instanceof Boolean) return value;
        }
        return summary(value);
    }

    /** Keep short locators, but do not retain credentials embedded in a URL/path. */
    public static String metadata(String value) {
        if (value == null) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        if (value.length() > 200 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
                || lower.contains("password") || lower.contains("token=")
                || lower.contains("api_key") || lower.contains("apikey")
                || lower.contains("secret=") || lower.contains("bearer ")
                || lower.contains("base64") || lower.contains("-----begin")) {
            return summary(value);
        }
        return value;
    }

    /** No plaintext prefix: even a short result can be an entire document or key. */
    public static String summary(Object value) {
        if (value == null) return null;
        String text = value instanceof String ? (String) value : JSON.toJSONString(value);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return "[REDACTED length=" + text.length() + " sha256=" + hex + "]";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", e);
        }
    }

    /** Keep the exception type and code location, without Throwable message/cause dumps. */
    public static String failure(Throwable error) {
        StackTraceElement[] trace = error.getStackTrace();
        return error.getClass().getName() + (trace.length == 0 ? "" : " at=" + trace[0])
                + " message=" + summary(error.getMessage());
    }

    public static String step(String sessionId, String requestId, int turn,
                              ToolCall call, ToolResult result, long durationMs) {
        return "[ToolUseLoop][STEP] sessionId=" + summary(sessionId)
                + " requestId=" + metadata(requestId)
                + " turn=" + turn + " tool=" + metadata(call.name)
                + " args=" + params(call.arguments)
                + " success=" + (result != null && result.success)
                + " rejectedByUser=" + (result != null && result.rejectedByUser)
                + " durationMs=" + durationMs
                + " result=" + summary(result == null ? null : result.success ? result.summary : result.error)
                + " data=" + summary(result == null ? null : result.data);
    }
}
