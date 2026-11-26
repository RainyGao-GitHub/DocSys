package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.List;

/** Both model transports must receive usable schemas for every visible tool. */
public class TestTextToolCatalog {
    public static void main(String[] args) {
        ToolRegistry registry = DocSysToolFactory.createFullRegistry(new DocSysClient("http://127.0.0.1:1"));
        int checked = 0;
        for (boolean nativeTools : new boolean[]{false,true}) {
            String prompt=ToolPromptBuilder.buildSystemPrompt(java.util.Collections.emptyList(),nativeTools);
            if(!prompt.contains("submit the concrete tool call") || !prompt.contains("before execution")
                    || !prompt.contains("plan-only request") || !prompt.contains("Stop after user rejection"))
                throw new AssertionError("Approval protocol missing for native="+nativeTools);
        }
        for (boolean admin : new boolean[]{false, true}) {
            List<ToolDefinition> tools = registry.listForUser(admin);
            String prompt = ToolPromptBuilder.buildSystemPrompt(tools);
            if (prompt.length() <= 6000) throw new AssertionError("Expected the production catalog to exceed the old limit");
            JSONArray schemas = ToolSchemaBuilder.build(tools);
            for (int i = 0; i < tools.size(); i++) {
                ToolDefinition tool = tools.get(i);
                String marker = "- **" + tool.name + "**";
                int start = prompt.indexOf(marker);
                if (start < 0) throw new AssertionError("Missing tool: " + tool.name);
                int next = prompt.indexOf("- **", start + marker.length());
                String section = next < 0 ? prompt.substring(start) : prompt.substring(start, next);
                if (!section.contains(tool.description)) throw new AssertionError("Missing description: " + tool.name);
                String parameterMarker = "  Parameters (JSON): ";
                int params = section.indexOf(parameterMarker);
                if (params < 0) throw new AssertionError("Missing parameters: " + tool.name);
                String json = section.substring(params + parameterMarker.length()).split(Character.toString((char) 10))[0];
                JSONObject actual = JSON.parseObject(json);
                JSONObject expected = schemas.getJSONObject(i).getJSONObject("function").getJSONObject("parameters");
                if (!actual.equals(expected)) throw new AssertionError("Transport schemas differ: " + tool.name);
                checked++;
            }
            for (ToolDefinition tool : registry.list()) {
                if (!admin && tool.adminOnly && prompt.contains("- **" + tool.name + "**")) {
                    throw new AssertionError("Administrator tool leaked: " + tool.name);
                }
            }
        }
        System.out.println("TestTextToolCatalog: " + checked + " complete tool schemas matched");
    }
}
