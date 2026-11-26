package com.DocSystem.agent.tool;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.List;
import java.util.Map;

/**
 * T10：把工具注册表定义转换为 OpenAI 兼容的 tools 请求参数。
 *
 * <pre>
 * [{"type":"function","function":{"name":"list_repos","description":"...","parameters":{...}}}]
 * </pre>
 *
 * <p>参数 schema 直接复用 {@link ToolDefinition#parameters}（本就以 JSON Schema 形状定义）。</p>
 */
public class ToolSchemaBuilder {

    private ToolSchemaBuilder() {}

    /**
     * Builds the tools array for the given Office formats. Operation variants tagged {@code x-office-format} are kept
     * only for those formats, and the tag itself is not sent. With no known format, the operation list collapses to a
     * placeholder telling the model to read the document first; its format's schema then appears on the next turn.
     */
    public static JSONArray build(List<ToolDefinition> tools, java.util.Set<String> officeFormats) {
        JSONArray arr = build(tools);
        for (int i = 0; i < arr.size(); i++) {
            JSONObject fn = arr.getJSONObject(i).getJSONObject("function");
            fn.put("parameters", forFormats(fn.get("parameters"), officeFormats));
        }
        return arr;
    }

    static final String UNKNOWN_FORMAT_OPERATION = "Operation schemas are provided per document format. Read the target with "
            + "office_read (or name the .docx/.xlsx/.pptx file) first; the matching operation schemas then appear here.";

    private static Object forFormats(Object node, java.util.Set<String> formats) {
        if (node instanceof Map) {
            Map<?, ?> source = (Map<?, ?>) node;
            JSONObject copy = new JSONObject(true);
            for (Map.Entry<?, ?> entry : source.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if ("x-office-format".equals(key)) continue;
                Object value = entry.getValue();
                if ("oneOf".equals(key) && value instanceof List && taggedByFormat((List<?>) value)) {
                    JSONArray kept = new JSONArray();
                    for (Object choice : (List<?>) value) {
                        if (formats.contains(String.valueOf(((Map<?, ?>) choice).get("x-office-format")))) kept.add(forFormats(choice, formats));
                    }
                    if (kept.isEmpty()) {
                        JSONObject op = new JSONObject(true);
                        op.put("type", "string");
                        JSONObject properties = new JSONObject(true);
                        properties.put("op", op);
                        copy.put("type", "object");
                        copy.put("description", UNKNOWN_FORMAT_OPERATION);
                        copy.put("properties", properties);
                        copy.put("required", new JSONArray(java.util.Collections.<Object>singletonList("op")));
                    } else copy.put(key, kept);
                    continue;
                }
                copy.put(key, forFormats(value, formats));
            }
            return copy;
        }
        if (node instanceof List) {
            JSONArray copy = new JSONArray();
            for (Object item : (List<?>) node) copy.add(forFormats(item, formats));
            return copy;
        }
        return node;
    }

    private static boolean taggedByFormat(List<?> choices) {
        if (choices.isEmpty()) return false;
        for (Object choice : choices) if (!(choice instanceof Map) || !((Map<?, ?>) choice).containsKey("x-office-format")) return false;
        return true;
    }

    /** 工具定义 → OpenAI tools 数组（空列表 → 空数组） */
    public static JSONArray build(List<ToolDefinition> tools) {
        JSONArray arr = new JSONArray();
        if (tools == null) {
            return arr;
        }
        for (ToolDefinition t : tools) {
            if (t == null || t.name == null || t.name.isEmpty()) {
                continue;
            }
            JSONObject fn = new JSONObject();
            fn.put("name", t.name);
            fn.put("description", t.description != null ? t.description : "");
            fn.put("parameters", t.parameters != null ? t.parameters : new JSONObject());

            JSONObject item = new JSONObject();
            item.put("type", "function");
            item.put("function", fn);
            arr.add(item);
        }
        return arr;
    }
}
