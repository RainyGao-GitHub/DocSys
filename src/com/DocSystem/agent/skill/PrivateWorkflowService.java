package com.DocSystem.agent.skill;

import com.DocSystem.agent.config.AgentConfigEntity;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.agent.tool.WriteConfirmGate;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Single-server storage and execution. Call recordRun only with server-owned run state. */
@Service
public class PrivateWorkflowService {
    private final AgentConfigRepository repository;

    @Autowired
    public PrivateWorkflowService(AgentConfigRepository repository) {
        this.repository = repository;
    }

    /**
     * Capture a server-owned terminal state before the next run replaces it.
     * Set state.workflowId for workflow reuses; duplicate owner/run IDs are ignored.
     * The registry must be the same authenticated request registry used by the run.
     */
    public synchronized JSONObject recordRun(String owner, JSONObject state, ToolRegistry registry) {
        String status = state.getString("status");
        if (!Arrays.asList("completed", "rejected", "failed", "cancelled", "partial", "interrupted", "awaiting_decision", "awaiting_user").contains(status)) {
            throw new PrivateWorkflow.Failure(HttpStatus.CONFLICT, "Run is not terminal");
        }
        String runId = state.getString("id");
        if (runId == null || runId.isEmpty()) throw PrivateWorkflow.invalid("Run ID is required");
        JSONObject store = load(owner);
        JSONObject runs = store.getJSONObject("runs");
        if (runs.containsKey(runId)) return copy(runs.getJSONObject(runId));
        JSONArray steps = state.getJSONArray("steps");
        int successful = 0;
        boolean unverified = false;
        for (int i = 0; steps != null && i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if ("success".equals(step.getString("status"))) successful++;
            JSONObject verification = step.getJSONObject("verification");
            if (verification != null && "UNVERIFIED".equals(verification.getString("status"))) unverified = true;
        }
        boolean clean = "completed".equals(status) && steps != null && !steps.isEmpty() && successful == steps.size() && !unverified;
        JSONObject fact = new JSONObject(true);
        fact.put("runId", runId);
        fact.put("status", status);
        fact.put("stepCount", steps == null ? 0 : steps.size());
        fact.put("successfulSteps", successful);
        fact.put("cleanSuccess", clean);
        fact.put("recordedAt", System.currentTimeMillis());
        String source = state.getString("workflowId");
        if (source != null) {
            JSONObject sourceWorkflow = store.getJSONObject("workflows").getJSONObject(source);
            if (sourceWorkflow == null) throw PrivateWorkflow.invalid("Unknown source workflow");
            fact.put("workflowId", source);
        }
        if (clean && source == null && !Boolean.FALSE.equals(state.getBoolean("autoLearn"))) {
            JSONObject definition = generate(steps, registry);
            if (definition != null) {
                String fingerprint = hash(definition.toJSONString());
                String existingId = null;
                JSONObject workflows = store.getJSONObject("workflows");
                for (String id : workflows.keySet()) {
                    if (fingerprint.equals(workflows.getJSONObject(id).getString("fingerprint"))) existingId = id;
                }
                if (existingId == null) {
                    existingId = UUID.randomUUID().toString();
                    JSONObject workflow = new JSONObject(true);
                    workflow.put("id", existingId);
                    workflow.put("state", "DRAFT");
                    workflow.put("visibility", "PRIVATE");
                    workflow.put("name", "Workflow: " + steps.getJSONObject(0).getString("name"));
                    workflow.put("fingerprint", fingerprint);
                    workflow.put("definition", definition);
                    workflow.put("createdAt", System.currentTimeMillis());
                    workflows.put(existingId, workflow);
                }
                if (!"DELETED".equals(workflows.getJSONObject(existingId).getString("state"))) {
                    fact.put("draftId", existingId);
                }
            } else {
                fact.put("ineligibleReason", "Sequence contains unsupported tools or parameters");
            }
        }
        runs.put(runId, fact);
        save(owner, store);
        return copy(fact);
    }

    private JSONObject generate(JSONArray sourceSteps, ToolRegistry registry) {
        JSONObject inputs = new JSONObject(true);
        JSONArray steps = new JSONArray();
        // Only these non-content values may share an input; values never leave this method.
        Map<String, Object> sharedValues = new LinkedHashMap<>();
        Map<String, String> sharedKeys = new LinkedHashMap<>();
        for (int i = 0; i < sourceSteps.size(); i++) {
            JSONObject source = sourceSteps.getJSONObject(i);
            String name = source.getString("name");
            ToolDefinition tool = registry.find(name);
            if (!PrivateWorkflow.TOOLS.contains(name) || tool == null) return null;
            JSONObject arguments = source.getJSONObject("arguments");
            if (arguments == null) return null;
            JSONObject properties = tool.parameters.getJSONObject("properties");
            JSONArray required = tool.parameters.getJSONArray("required");
            if (required != null) {
                for (Object key : required) if (!arguments.containsKey(key) || arguments.get(key) == null) return null;
            }
            JSONObject bindings = new JSONObject(true);
            List<String> keys = new ArrayList<>(arguments.keySet());
            Collections.sort(keys);
            for (String key : keys) {
                if (!key.matches("[A-Za-z][A-Za-z0-9_]*") || PrivateWorkflow.sensitive(key)) return null;
                JSONObject property = properties == null ? null : properties.getJSONObject(key);
                Object value = arguments.get(key);
                if (property == null || PrivateWorkflow.typeOf(value) == null) return null;
                try { PrivateWorkflow.validate(value, property); } catch (PrivateWorkflow.Failure failure) { return null; }
                String input = "step" + (i + 1) + "_" + key;
                if ("vid".equals(key) || "path".equals(key)) {
                    for (String previous : sharedValues.keySet()) {
                        if (key.equals(sharedKeys.get(previous)) && value.equals(sharedValues.get(previous))
                                && property.getString("type").equals(inputs.getJSONObject(previous).getString("type"))) {
                            input = previous;
                            break;
                        }
                    }
                    sharedValues.put(input, value);
                    sharedKeys.put(input, key);
                }
                JSONObject declaration = new JSONObject(true);
                declaration.put("type", property.getString("type"));
                declaration.put("required", true);
                inputs.put(input, declaration);
                bindings.put(key, input);
            }
            JSONObject step = new JSONObject(true);
            step.put("name", name);
            step.put("bindings", bindings);
            steps.add(step);
        }
        JSONObject definition = new JSONObject(true);
        definition.put("inputs", inputs);
        definition.put("steps", steps);
        return definition;
    }

    public synchronized JSONArray list(String owner) {
        JSONObject workflows = load(owner).getJSONObject("workflows");
        JSONArray result = new JSONArray();
        for (String id : workflows.keySet()) {
            JSONObject workflow = workflows.getJSONObject(id);
            if (!"DELETED".equals(workflow.getString("state"))) result.add(copy(workflow));
        }
        return result;
    }

    public synchronized JSONObject get(String owner, String id) {
        return copy(requireWorkflow(load(owner), id));
    }

    public synchronized JSONObject approve(String owner, String id) {
        JSONObject store = load(owner);
        JSONObject workflow = requireWorkflow(store, id);
        if ("DRAFT".equals(workflow.getString("state"))) {
            workflow.put("state", "DISABLED");
            workflow.put("approvedAt", System.currentTimeMillis());
            save(owner, store);
        }
        return copy(workflow);
    }

    public synchronized JSONObject setEnabled(String owner, String id, boolean enabled) {
        JSONObject store = load(owner);
        JSONObject workflow = requireWorkflow(store, id);
        if ("DRAFT".equals(workflow.getString("state"))) {
            throw new PrivateWorkflow.Failure(HttpStatus.CONFLICT, "Approve the workflow before enabling it");
        }
        workflow.put("state", enabled ? "ENABLED" : "DISABLED");
        save(owner, store);
        return copy(workflow);
    }

    public synchronized void delete(String owner, String id) {
        JSONObject store = load(owner);
        JSONObject workflow = requireWorkflow(store, id);
        String fingerprint = workflow.getString("fingerprint");
        workflow.clear();
        workflow.put("id", id);
        workflow.put("fingerprint", fingerprint);
        workflow.put("state", "DELETED");
        save(owner, store);
    }

    /** Expands declared inputs only; this method has no execution side effects. */
    public JSONObject preview(String owner, String id, JSONObject inputs) {
        JSONObject workflow = get(owner, id);
        JSONObject definition = workflow.getJSONObject("definition");
        JSONObject declarations = definition.getJSONObject("inputs");
        if (inputs == null || !inputs.keySet().equals(declarations.keySet())) {
            throw PrivateWorkflow.invalid("Supply exactly the declared workflow inputs");
        }
        for (String key : declarations.keySet()) PrivateWorkflow.validate(inputs.get(key), declarations.getJSONObject(key));
        JSONArray steps = new JSONArray();
        for (Object item : definition.getJSONArray("steps")) {
            JSONObject template = (JSONObject) item;
            JSONObject arguments = new JSONObject(true);
            JSONObject bindings = template.getJSONObject("bindings");
            for (String key : bindings.keySet()) arguments.put(key, inputs.get(bindings.getString(key)));
            JSONObject step = new JSONObject(true);
            step.put("name", template.getString("name"));
            step.put("arguments", arguments);
            steps.add(step);
        }
        JSONObject result = new JSONObject(true);
        result.put("workflowId", id);
        result.put("steps", steps);
        return result;
    }

    /**
     * Execute on the existing run worker after attachWorker has bound cancellation.
     * The sink forwards events to AgentRunService.event and the current SSE stream.
     * The caller finishes the run and records its terminal state; cancellation propagates.
     * Run-scoped write replay belongs to the supplied registry. This service never
     * retries a tool, bypasses registry.execute, or caches results across runs.
     * Each result event retains ToolResult.data. Complete runs also return the receipts
     * in data.steps; on failure or cancellation, already-emitted receipts remain valid.
     */
    public ToolResult execute(User user, String id, JSONObject inputs, ToolRegistry registry, Consumer<JSONObject> emit) {
        if (user == null || user.getName() == null) throw new PrivateWorkflow.Failure(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        if (RunCancellation.current() == null || emit == null) throw new IllegalStateException("An active run and event sink are required");
        String owner = user.getName();
        boolean admin = user.getType() != null && user.getType() >= 1;
        if (!"ENABLED".equals(get(owner, id).getString("state"))) {
            throw new PrivateWorkflow.Failure(HttpStatus.CONFLICT, "Workflow is not enabled");
        }
        JSONArray steps = preview(owner, id, inputs).getJSONArray("steps");
        // Validate the complete plan before allowing any write to start.
        for (Object item : steps) validateTool((JSONObject) item, registry, admin);
        int completed = 0;
        JSONArray receipts = new JSONArray();
        StringBuilder summaries = new StringBuilder();
        for (Object item : steps) {
            RunCancellation.checkCurrent();
            if (!"ENABLED".equals(get(owner, id).getString("state"))) return ToolResult.error("Workflow was disabled");
            JSONObject step = (JSONObject) item;
            validateTool(step, registry, admin);
            JSONObject event = copy(step);
            event.put("type", "tool_call");
            event.put("workflowId", id);
            event.put("stepIndex", completed);
            emit.accept(event);
            ToolResult result;
            try {
                result = registry.execute(step.getString("name"), step.getJSONObject("arguments"), admin);
            } catch (RunCancellation.SteeredException steered) {
                JSONObject data = new JSONObject(true);
                data.put("steered", true);
                data.put("workflowId", id);
                JSONArray completedReceipts = new JSONArray();
                completedReceipts.addAll(receipts);
                data.put("steps", completedReceipts);
                result = ToolResult.error("用户已纠偏，本步骤未执行；此前完成的步骤保留。" + summaries, data);
            }
            JSONObject receipt = new JSONObject(true);
            receipt.put("type", "tool_result");
            receipt.put("name", step.getString("name"));
            receipt.put("workflowId", id);
            receipt.put("stepIndex", completed);
            receipt.put("arguments", copy(step.getJSONObject("arguments")));
            receipt.put("success", result.success);
            receipt.put("summary", result.summary);
            receipt.put("error", result.error);
            receipt.put("rejectedByUser", result.rejectedByUser);
            receipt.put("data", result.data);
            receipt.put("verification", result.verification);
            receipts.add(receipt);
            emit.accept(receipt);
            RunCancellation.checkCurrent();
            if (!result.success || result.rejectedByUser) return result;
            summaries.append('\n').append(step.getString("name")).append(": ").append(result.summary);
            completed++;
        }
        JSONObject data = new JSONObject(true);
        data.put("workflowId", id);
        data.put("steps", receipts);
        return ToolResult.ok("Workflow completed: " + completed + " steps" + summaries, data);
    }

    private void validateTool(JSONObject step, ToolRegistry registry, boolean admin) {
        String name = step.getString("name");
        ToolDefinition tool = registry.find(name);
        if (!PrivateWorkflow.TOOLS.contains(name) || tool == null) throw PrivateWorkflow.invalid("Workflow tool is unavailable");
        if (tool.adminOnly && !admin) throw new PrivateWorkflow.Failure(HttpStatus.FORBIDDEN, "Tool requires administrator access");
        if (tool.isWrite && (!tool.needsConfirm || registry.getConfirmGate() == WriteConfirmGate.NOOP)) {
            throw new PrivateWorkflow.Failure(HttpStatus.CONFLICT, "Workflow requires the configured confirmation gate");
        }
        JSONObject arguments = step.getJSONObject("arguments");
        JSONObject properties = tool.parameters.getJSONObject("properties");
        JSONArray required = tool.parameters.getJSONArray("required");
        if (required != null) {
            for (Object key : required) if (!arguments.containsKey(key)) throw PrivateWorkflow.invalid("Tool now requires additional parameters");
        }
        for (String key : arguments.keySet()) {
            JSONObject declaration = properties == null ? null : properties.getJSONObject(key);
            if (declaration == null || PrivateWorkflow.sensitive(key)) throw PrivateWorkflow.invalid("Workflow parameter is no longer supported");
            PrivateWorkflow.validate(arguments.get(key), declaration);
        }
    }

    public synchronized JSONObject feedback(String owner, String runId, boolean helpful) {
        JSONObject store = load(owner);
        JSONObject run = store.getJSONObject("runs").getJSONObject(runId);
        if (run == null) throw new PrivateWorkflow.Failure(HttpStatus.NOT_FOUND, "Run not found");
        run.put("helpful", helpful);
        save(owner, store);
        return copy(run);
    }

    /** Personal usage ordering, with evidence counts rather than inferred confidence. */
    public synchronized JSONArray recommendations(String owner) {
        JSONObject store = load(owner);
        List<JSONObject> result = new ArrayList<>();
        for (Object value : store.getJSONObject("workflows").values()) {
            JSONObject workflow = (JSONObject) value;
            if (!"ENABLED".equals(workflow.getString("state"))) continue;
            int uses = 0, successful = 0, helpful = 0, unhelpful = 0;
            for (Object record : store.getJSONObject("runs").values()) {
                JSONObject run = (JSONObject) record;
                if (!workflow.getString("id").equals(run.getString("workflowId"))) continue;
                uses++;
                if (run.getBooleanValue("cleanSuccess")) successful++;
                if (Boolean.TRUE.equals(run.getBoolean("helpful"))) helpful++;
                if (Boolean.FALSE.equals(run.getBoolean("helpful"))) unhelpful++;
            }
            JSONObject item = new JSONObject(true);
            item.put("id", workflow.getString("id"));
            item.put("name", workflow.getString("name"));
            item.put("inputs", workflow.getJSONObject("definition").getJSONObject("inputs"));
            item.put("recordedUses", uses);
            item.put("successfulUses", successful);
            item.put("helpful", helpful);
            item.put("unhelpful", unhelpful);
            result.add(item);
        }
        result.sort((a, b) -> {
            int feedback = Integer.compare(b.getIntValue("helpful") - b.getIntValue("unhelpful"),
                    a.getIntValue("helpful") - a.getIntValue("unhelpful"));
            if (feedback != 0) return feedback;
            int success = Integer.compare(b.getIntValue("successfulUses"), a.getIntValue("successfulUses"));
            return success != 0 ? success : a.getString("id").compareTo(b.getString("id"));
        });
        return new JSONArray(new ArrayList<Object>(result));
    }

    public synchronized JSONObject stats(String owner) {
        JSONObject store = load(owner);
        JSONObject runs = store.getJSONObject("runs");
        JSONObject statuses = new JSONObject(true);
        int clean = 0, steps = 0, successful = 0, positive = 0, negative = 0, reuses = 0;
        for (String id : runs.keySet()) {
            JSONObject run = runs.getJSONObject(id);
            String status = run.getString("status");
            statuses.put(status, statuses.getIntValue(status) + 1);
            if (run.getBooleanValue("cleanSuccess")) clean++;
            steps += run.getIntValue("stepCount");
            successful += run.getIntValue("successfulSteps");
            if (Boolean.TRUE.equals(run.getBoolean("helpful"))) positive++;
            if (Boolean.FALSE.equals(run.getBoolean("helpful"))) negative++;
            if (run.containsKey("workflowId")) reuses++;
        }
        JSONObject states = new JSONObject(true);
        for (Object value : store.getJSONObject("workflows").values()) {
            String state = ((JSONObject) value).getString("state");
            if (!"DELETED".equals(state)) states.put(state, states.getIntValue(state) + 1);
        }
        JSONObject result = new JSONObject(true);
        result.put("scope", "self");
        result.put("coverageStart", store.get("coverageStart"));
        result.put("recordedRuns", runs.size());
        result.put("runStatuses", statuses);
        result.put("cleanSuccessfulRuns", clean);
        result.put("stepCount", steps);
        result.put("successfulSteps", successful);
        result.put("workflowStates", states);
        result.put("workflowRuns", reuses);
        result.put("helpful", positive);
        result.put("unhelpful", negative);
        return result;
    }

    private JSONObject requireWorkflow(JSONObject store, String id) {
        JSONObject workflow = store.getJSONObject("workflows").getJSONObject(id);
        if (workflow == null || "DELETED".equals(workflow.getString("state"))) {
            throw new PrivateWorkflow.Failure(HttpStatus.NOT_FOUND, "Workflow not found");
        }
        return workflow;
    }

    private JSONObject load(String owner) {
        String key = key(owner);
        AgentConfigEntity row = repository.selectByKey("user", key);
        if (row == null) {
            JSONObject fresh = new JSONObject(true);
            fresh.put("owner", owner);
            fresh.put("workflows", new JSONObject(true));
            fresh.put("runs", new JSONObject(true));
            return fresh;
        }
        JSONObject store = JSON.parseObject(row.getConfigValue());
        if (store == null || !owner.equals(store.getString("owner"))
                || store.getJSONObject("workflows") == null || store.getJSONObject("runs") == null) {
            throw new IllegalStateException("Invalid private workflow storage");
        }
        return store;
    }

    private void save(String owner, JSONObject store) {
        String key = key(owner);
        if (!store.containsKey("coverageStart") && !store.getJSONObject("runs").isEmpty()) {
            store.put("coverageStart", System.currentTimeMillis());
        }
        String value = store.toJSONString();
        if (repository.selectByKey("user", key) == null) repository.insert(new AgentConfigEntity("user", key, value));
        else repository.update("user", key, value);
        AgentConfigEntity saved = repository.selectByKey("user", key);
        if (saved == null || !value.equals(saved.getConfigValue())) throw new IllegalStateException("Private workflow save was not confirmed");
    }

    private static String key(String owner) {
        if (owner == null || owner.trim().isEmpty()) throw new PrivateWorkflow.Failure(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN");
        // 3 + 43 characters fits the existing config_key VARCHAR(64).
        return "wf:" + hash(owner);
    }

    private static String hash(String value) {
        try {
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static JSONObject copy(JSONObject value) {
        return JSON.parseObject(value.toJSONString());
    }
}
