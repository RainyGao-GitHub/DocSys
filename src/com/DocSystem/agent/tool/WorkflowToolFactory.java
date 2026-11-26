package com.DocSystem.agent.tool;

import com.DocSystem.agent.skill.PrivateWorkflow;
import com.DocSystem.agent.skill.PrivateWorkflowService;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Fixed request-scoped tools; the caller registers them after configuring its registry. */
public final class WorkflowToolFactory {
    private WorkflowToolFactory() {}

    /**
     * user must come from login_user. The caller treats run_workflow as a container,
     * excludes its outer call/result from leaf-step tracking and write replay, and
     * forwards child events to the existing run/SSE sink. No new worker is created.
     */
    public static List<ToolDefinition> create(PrivateWorkflowService workflows, User user,
                                             ToolRegistry registry, Consumer<JSONObject> emit) {
        if (user == null || user.getName() == null || user.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("An authenticated DocSys user is required");
        }
        if (registry == null || emit == null) throw new IllegalArgumentException("Request registry and run event sink are required");
        User currentUser = new User();
        currentUser.setName(user.getName());
        currentUser.setType(user.getType());
        String owner = currentUser.getName();

        ToolDefinition list = ToolDefinition.builder("list_workflows",
                "List your enabled private workflows with their input declarations and actual usage counts.", args -> {
                    if (!args.isEmpty()) return ToolResult.error("list_workflows takes no parameters");
                    JSONArray result = workflows.recommendations(owner);
                    return ToolResult.ok(result.toJSONString(), result);
                }).build();
        ToolDefinition describe = ToolDefinition.builder("describe_workflow",
                "Inspect your private workflow, including state, required inputs and tool sequence.", args -> {
                    if (!args.keySet().equals(Collections.singleton("workflowId"))
                            || !(args.get("workflowId") instanceof String)) return ToolResult.error("Expected only workflowId");
                    try {
                        JSONObject result = workflows.get(owner, args.getString("workflowId"));
                        return ToolResult.ok(result.toJSONString(), result);
                    } catch (PrivateWorkflow.Failure failure) { return ToolResult.error(failure.getMessage()); }
                }).parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{\"workflowId\":{\"type\":\"string\"}},\"required\":[\"workflowId\"]}"))
                .build();
        ToolDefinition run = ToolDefinition.builder("run_workflow",
                "Execute your enabled private workflow. Supply every declared input from this task; never reuse old content. "
                        + "Each child tool keeps its own permission and confirmation checks.", args -> {
                    if (!args.keySet().equals(new HashSet<>(Arrays.asList("workflowId", "inputs")))
                            || !(args.get("workflowId") instanceof String) || !(args.get("inputs") instanceof Map)) {
                        return ToolResult.error("Expected workflowId and an inputs object");
                    }
                    try {
                        return workflows.execute(currentUser, args.getString("workflowId"),
                                (JSONObject) JSON.toJSON(args.get("inputs")), registry, emit);
                    } catch (PrivateWorkflow.Failure failure) { return ToolResult.error(failure.getMessage()); }
                }).parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{\"workflowId\":{\"type\":\"string\"},"
                        + "\"inputs\":{\"type\":\"object\",\"description\":\"Values for all declared workflow inputs\"}},\"required\":[\"workflowId\",\"inputs\"]}"))
                .isWrite(true).needsConfirm(false).build();
        return Arrays.asList(list, describe, run);
    }
}
