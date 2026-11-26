package com.DocSystem.agent.tool;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tool groups that most tasks never use. Their schemas are withheld from the model until it calls
 * {@code load_tools}, which keeps every model request smaller. A deferred tool called directly by name still runs
 * through the normal permission checks and is loaded with its group.
 */
public final class ToolGroups {

    public static final String LOAD_TOOL = "load_tools";

    /** group → {description, tool names...} */
    private static final Map<String, List<String>> GROUPS = new LinkedHashMap<>();
    private static final Map<String, String> DESCRIPTIONS = new LinkedHashMap<>();

    static {
        group("browser", "操作受控浏览器：打开网页、阅读、截图、点击、填写和关闭",
                "browser_open", "browser_read", "browser_screenshot", "browser_click", "browser_fill", "browser_close");
        group("repository_admin", "仓库管理：创建、修改、删除仓库，备份仓库及查询备份进度",
                "create_repos", "update_repos", "delete_repos", "backup_repos", "query_backup_status");
        group("sharing", "文档分享：创建分享链接、查看已有分享",
                "create_doc_share", "get_doc_share_list");
        group("workflows", "私人工作流：列出、查看并运行用户保存的工作流",
                "list_workflows", "describe_workflow", "run_workflow");
    }

    private static void group(String name, String description, String... tools) {
        GROUPS.put(name, Arrays.asList(tools));
        DESCRIPTIONS.put(name, description);
    }

    private ToolGroups() {}

    public static String description(String group) {
        return DESCRIPTIONS.get(group);
    }

    /** Defers the known groups present in {@code registry} and registers {@code load_tools} when any are deferred. */
    public static void apply(ToolRegistry registry) {
        for (Map.Entry<String, List<String>> group : GROUPS.entrySet()) registry.deferGroup(group.getKey(), group.getValue());
        Map<String, List<String>> deferred = registry.unloadedGroups();
        if (!deferred.isEmpty()) registry.register(loadTool(registry, new ArrayList<>(deferred.keySet())));
    }

    static ToolDefinition loadTool(ToolRegistry registry, List<String> groups) {
        StringBuilder description = new StringBuilder("加载默认未提供的工具组，加载后从下一轮起可直接调用其中的工具。只在任务确实需要时加载。可加载：");
        for (String group : groups) description.append(group).append("（").append(DESCRIPTIONS.get(group)).append("）；");
        JSONObject items = new JSONObject(true);
        items.put("type", "string");
        items.put("enum", new JSONArray(new ArrayList<Object>(groups)));
        JSONObject groupsProperty = new JSONObject(true);
        groupsProperty.put("type", "array");
        groupsProperty.put("items", items);
        groupsProperty.put("minItems", 1);
        JSONObject properties = new JSONObject(true);
        properties.put("groups", groupsProperty);
        JSONObject parameters = new JSONObject(true);
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", new JSONArray(Arrays.<Object>asList("groups")));
        return ToolDefinition.builder(LOAD_TOOL, description.toString(), args -> {
            JSONArray requested = args.getJSONArray("groups");
            if (requested == null || requested.isEmpty()) return ToolResult.error("groups 必须是非空数组");
            Map<String, List<String>> available = registry.unloadedGroups();
            JSONObject loaded = new JSONObject(true);
            List<String> already = new ArrayList<>();
            for (Object value : requested) {
                String group = String.valueOf(value);
                if (!GROUPS.containsKey(group)) return ToolResult.error("未知工具组：" + group + "；可加载：" + groups);
                List<String> tools = available.get(group);
                if (tools == null) { already.add(group); continue; }
                registry.loadGroup(group);
                loaded.put(group, tools);
            }
            JSONObject data = new JSONObject(true);
            data.put("loaded", loaded);
            data.put("alreadyAvailable", already);
            return ToolResult.ok("已加载工具组：" + (loaded.isEmpty() ? "无新增" : loaded.toJSONString())
                    + (already.isEmpty() ? "" : "；此前已可用：" + already) + "。这些工具从下一轮起可直接调用。", data);
        }).parameters(parameters).build();
    }
}
