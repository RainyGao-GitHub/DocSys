package com.DocSystem.agent.tool;

import com.DocSystem.agent.skill.SkillCatalogService;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.List;

/** Discover only the authenticated user's visible and enabled skills. */
public final class SkillDiscoveryTools {
    private SkillDiscoveryTools() { }

    public static List<ToolDefinition> create(SkillCatalogService catalog, User user) {
        ToolDefinition search = ToolDefinition.builder("search_skills", "查找当前用户可用的已启用技能，支持关键词和分页。返回名称、描述、风险，不执行技能。", args -> {
            JSONObject page = catalog.search(user, args.getString("query"), args.getIntValue("offset"),
                    args.getInteger("limit") == null ? 20 : args.getIntValue("limit"));
            return ToolResult.ok(page.toJSONString(), page);
        }).parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"},\"offset\":{\"type\":\"integer\"},\"limit\":{\"type\":\"integer\"}}}")).build();
        ToolDefinition describe = ToolDefinition.builder("describe_skill", "读取指定技能的完整说明、参数与启用状态。DOCX 排版读取 skillId=docx，PPTX 排版读取 skillId=pptx；type=instructions 的技能按说明调用实际工具，不调用 run_skill。", args -> {
            JSONObject detail = catalog.describe(user, args.getString("skillId"));
            if ("instructions".equals(detail.getString("type")) && !detail.getBooleanValue("enabled")) {
                detail.remove("instructions");
                return ToolResult.ok("该说明型技能已禁用，未返回操作说明。", detail);
            }
            return ToolResult.ok(detail.toJSONString(), detail);
        }).parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{\"skillId\":{\"type\":\"string\"}},\"required\":[\"skillId\"]}")).build();
        return Arrays.asList(search, describe);
    }
}
