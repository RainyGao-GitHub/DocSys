package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.config.AgentConfigEntity;
import com.DocSystem.agent.permission.PermissionContext;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.skill.PrivateWorkflowService;
import com.DocSystem.common.OfficeDocWriter;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Real tool factories, registry and Office byte engines; fake HTTP client and private storage. */
public class TestWorkflowToolFactory {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testDocumentWorkflow();
        testNestedWorkflows();
        System.out.println("TestWorkflowToolFactory: " + checks + " checks passed");
    }

    private static void testDocumentWorkflow() throws Exception {
        MemoryRepository repository = new MemoryRepository();
        PrivateWorkflowService workflows = new PrivateWorkflowService(repository);
        DocumentClient client = new DocumentClient();
        ToolRegistry registry = new ToolRegistry();
        registry.register(DocSysToolFactory.writeFile(client));
        registry.register(DocSysToolFactory.writeOffice(client));
        List<String> confirmations = new ArrayList<>();
        registry.setConfirmGate((name, args) -> { confirmations.add(name); return true; });
        registry.setPermissionContext(new PermissionContext(PermissionMode.MANUAL, null));
        User alice = user("alice");
        JSONObject source = documentRun();
        String id = workflows.recordRun("alice", source, registry).getString("draftId");
        check(id != null, "successful text and Office sequence produces a private draft");
        JSONObject definition = workflows.get("alice", id).getJSONObject("definition");
        JSONObject declarations = definition.getJSONObject("inputs");
        check(declarations.size() == 6, "two vid/path pairs share two inputs, while document names and bodies stay explicit");
        for (int i = 1; i < 2; i++) {
            JSONObject bindings = definition.getJSONArray("steps").getJSONObject(i).getJSONObject("bindings");
            check("step1_vid".equals(bindings.getString("vid")) && "step1_path".equals(bindings.getString("path")),
                    "matching regular values share their first declared input");
        }
        for (String input : Arrays.asList("step1_content", "step2_spec")) {
            check(declarations.getJSONObject(input).getBooleanValue("required")
                    && "string".equals(declarations.getJSONObject(input).getString("type"))
                    && !declarations.getJSONObject(input).containsKey("default"), "content is a required replacement input: " + input);
        }
        check(!repository.value.contains("ORIGINAL_PRIVATE") && !repository.value.contains("source.docx"),
                "no original body, Office spec, operations, filenames or results are stored");
        JSONObject distinct = documentRun();
        distinct.put("id", "different-targets");
        distinct.getJSONArray("steps").getJSONObject(1).getJSONObject("arguments").put("vid", 8);
        distinct.getJSONArray("steps").getJSONObject(1).getJSONObject("arguments").put("path", "different/");
        String distinctId = workflows.recordRun("alice", distinct, registry).getString("draftId");
        check(workflows.get("alice", distinctId).getJSONObject("definition").getJSONObject("inputs").size() == 8,
                "different vid/path values remain separate inputs");
        workflows.approve("alice", id);
        workflows.setEnabled("alice", id, true);
        List<JSONObject> events = new ArrayList<>();
        List<ToolDefinition> tools = WorkflowToolFactory.create(workflows, alice, registry, events::add);
        check(tools.size() == 3 && tools.get(0).name.equals("list_workflows")
                && tools.get(1).name.equals("describe_workflow") && tools.get(2).name.equals("run_workflow"),
                "exactly three fixed tool names are exposed");
        check(!tools.get(0).isWrite && !tools.get(1).isWrite && tools.get(2).isWrite && !tools.get(2).needsConfirm,
                "only the workflow container is marked write, without a duplicate outer confirmation");
        registry.registerAll(tools);
        check(((JSONArray) registry.execute("list_workflows", new JSONObject()).data).size() == 1,
                "listing returns only the current user's enabled workflows");
        JSONObject describe = new JSONObject(); describe.put("workflowId", id);
        check(registry.execute("describe_workflow", describe).success, "description exposes input names before execution");
        JSONObject spoof = new JSONObject(); spoof.put("owner", "bob");
        check(!registry.execute("list_workflows", spoof).success, "tool arguments cannot override the captured owner");
        ToolRegistry bobRegistry = new ToolRegistry();
        bobRegistry.registerAll(WorkflowToolFactory.create(workflows, user("bob"), bobRegistry, event -> {}));
        check(!bobRegistry.execute("describe_workflow", describe).success, "another user's tool cannot describe a private workflow");

        JSONObject invocation = invocation(id);
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "workflow-recursion-test"); thread.setDaemon(true); return thread;
        });
        ToolResult result;
        try {
            result = worker.submit(() -> executeBound(registry, invocation)).get(15, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
        check(result.success, "same-registry container and child dispatch finish without deadlock: " + result.error);
        check(confirmations.equals(Arrays.asList("write_file", "write_office")),
                "each child write confirms exactly once and the wrapper never confirms");
        check(client.calls == 2 && events.size() == 4, "two real factory handlers produce paired leaf events");
        check("NEW_BODY".equals(new String(client.files.get("99/new/report.txt"), StandardCharsets.UTF_8)),
                "text workflow writes the replacement body to the replacement target");
        String documentText = OfficeDocWriter.readBackText(client.files.get("99/new/report.docx"), "docx");
        check(documentText.contains("NEW_OFFICE_BODY")
                && !documentText.contains("ORIGINAL_PRIVATE"), "real Office creation bytes read back with replacement inputs");
        JSONObject payload = (JSONObject) result.data;
        check(id.equals(payload.getString("workflowId")) && payload.getJSONArray("steps").size() == 2,
                "successful wrapper result retains every child receipt");
        for (int i = 0; i < 2; i++) {
            JSONObject receipt = events.get(i * 2 + 1);
            Object data = receipt.get("data");
            check(data instanceof AgentProductLink.Product
                    && payload.getJSONArray("steps").getJSONObject(i).get("data") == data,
                    "original product object survives in event and result");
            AgentProductLink.Product product = (AgentProductLink.Product) data;
            check(product.vid == 99 && "new/".equals(product.path)
                    && id.equals(receipt.getString("workflowId")) && receipt.getIntValue("stepIndex") == i,
                    "product and leaf identity match the current invocation");
            JSONObject snapshot = JSON.parseObject(receipt.toJSONString());
            check(snapshot.getJSONObject("data").getIntValue("vid") == 99, "product remains serializable for the run snapshot");
        }
        check(!repository.value.contains("NEW_BODY")
                && !repository.value.contains("report.docx"), "execution bodies and products never enter workflow persistence");

        confirmations.clear(); events.clear(); client.calls = 0; client.files.clear();
        client.failOffice = true;
        result = executeBound(registry, invocation);
        check(!result.success && client.calls == 2 && events.size() == 4, "Office failure preserves the earlier text write");
        check(events.get(1).get("data") instanceof AgentProductLink.Product && events.get(3).get("data") == null,
                "a failed sequence retains the earlier successful product event without inventing a failed product");
        client.failOffice = false;
        confirmations.clear(); events.clear(); client.calls = 0; client.files.clear();
        registry.setConfirmGate((name, args) -> { confirmations.add(name); return !"write_office".equals(name); });
        result = executeBound(registry, invocation);
        check(result.rejectedByUser && client.calls == 1 && events.get(1).get("data") instanceof AgentProductLink.Product,
                "rejection propagates while preserving the first write receipt");
        confirmations.clear(); events.clear(); client.calls = 0; client.files.clear();
        registry.setConfirmGate((name, args) -> {
            confirmations.add(name);
            registry.setPermissionContext(new PermissionContext(PermissionMode.PLAN, null));
            return true;
        });
        result = executeBound(registry, invocation);
        check(!result.success && client.calls == 1 && confirmations.size() == 1, "permission changes apply at the next child step");
        registry.setPermissionContext(new PermissionContext(PermissionMode.MANUAL, null));
        events.clear(); client.calls = 0; client.files.clear();
        registry.setConfirmGate((name, args) -> {
            if ("write_office".equals(name)) {
                RunCancellation.current().requestSteer();
                RunCancellation.current().checkSteer();
            }
            return true;
        });
        result = executeBound(registry, invocation);
        check(!result.success && !result.rejectedByUser && client.calls == 1 && events.size() == 4,
                "steering while confirming a child preserves the prior write and pairs the child receipt");
        check(((JSONObject) result.data).getBooleanValue("steered")
                && ((JSONObject) events.get(3).get("data")).getBooleanValue("steered"),
                "child and wrapper report steering rather than an execution failure");
        check(((JSONObject) result.data).getJSONArray("steps").size() == 1
                && events.get(1).get("data") instanceof AgentProductLink.Product,
                "steered workflow retains prior successful child receipts");
        registry.setConfirmGate((name, args) -> true);
        events.clear(); client.calls = 0; client.files.clear();
        registry.registerAll(WorkflowToolFactory.create(workflows, alice, registry, event -> {
            events.add(event);
            if ("tool_result".equals(event.getString("type"))) RunCancellation.current().cancel();
        }));
        try { executeBound(registry, invocation); throw new AssertionError("workflow swallowed cancellation"); }
        catch (CancellationException expected) {
            check(client.calls == 1 && events.get(1).get("data") instanceof AgentProductLink.Product,
                    "cancellation stops the workflow and retains already emitted product evidence");
        }
        System.out.println("Document workflow evidence: generated from write_file/write_office; "
                + "shared vid/path; body/spec replaced; text and DOCX readback passed; child product receipts preserved.");
    }

    private static void testNestedWorkflows() {
        MemoryRepository repository = new MemoryRepository();
        PrivateWorkflowService workflows = new PrivateWorkflowService(repository);
        ToolRegistry registry = new ToolRegistry();
        int[] called = {0};
        registry.register(ToolDefinition.builder("write_file", "write", args -> { called[0]++; return ToolResult.ok("ok"); })
                .parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{},\"required\":[]}"))
                .isWrite(true).needsConfirm(true).build());
        registry.setConfirmGate((name, args) -> true);
        JSONObject run = JSON.parseObject("{\"id\":\"nested-source\",\"status\":\"completed\",\"steps\":[{\"name\":\"write_file\",\"status\":\"success\",\"arguments\":{}}]}");
        String id = workflows.recordRun("alice", run, registry).getString("draftId");
        workflows.approve("alice", id); workflows.setEnabled("alice", id, true);
        registry.registerAll(WorkflowToolFactory.create(workflows, user("alice"), registry, event -> {}));
        registry.register(ToolDefinition.builder("run_skill", "forbidden", args -> { called[0]++; return ToolResult.ok("bad"); }).build());
        String valid = repository.value;
        for (String nested : Arrays.asList("run_workflow", "run_skill")) {
            JSONObject changed = JSON.parseObject(valid);
            changed.getJSONObject("workflows").getJSONObject(id).getJSONObject("definition").getJSONArray("steps")
                    .getJSONObject(0).put("name", nested);
            repository.value = changed.toJSONString();
            JSONObject invocation = new JSONObject(); invocation.put("workflowId", id); invocation.put("inputs", new JSONObject());
            check(!executeBound(registry, invocation).success && called[0] == 0, "persisted workflow cannot invoke " + nested);
            JSONObject source = JSON.parseObject(run.toJSONString());
            source.put("id", "source-" + nested); source.getJSONArray("steps").getJSONObject(0).put("name", nested);
            check(!workflows.recordRun("alice", source, registry).containsKey("draftId"), "generation excludes " + nested);
        }
    }

    private static ToolResult executeBound(ToolRegistry registry, JSONObject invocation) {
        RunCancellation cancellation = new RunCancellation(); cancellation.bind();
        try { return registry.execute("run_workflow", invocation, false); }
        finally { cancellation.unbind(); }
    }

    private static JSONObject documentRun() {
        JSONObject run = new JSONObject(true); run.put("id", "document-source"); run.put("status", "completed");
        JSONArray steps = new JSONArray();
        String[] names = {"write_file", "write_office"};
        String[] bodyKeys = {"content", "spec"};
        String[] bodies = {"ORIGINAL_PRIVATE_BODY", "{\"paragraphs\":[\"ORIGINAL_PRIVATE_SPEC\"]}"};
        for (int i = 0; i < names.length; i++) {
            JSONObject args = new JSONObject(true); args.put("vid", 7); args.put("path", "ORIGINAL_PRIVATE_PATH/");
            args.put("name", i == 0 ? "source.txt" : "source.docx"); args.put(bodyKeys[i], bodies[i]);
            JSONObject step = new JSONObject(true); step.put("name", names[i]); step.put("arguments", args);
            step.put("status", "success"); step.put("summary", "ORIGINAL_PRIVATE_RESULT"); steps.add(step);
        }
        run.put("steps", steps); return run;
    }

    private static JSONObject invocation(String id) {
        JSONObject inputs = new JSONObject(true);
        inputs.put("step1_vid", 99); inputs.put("step1_path", "new/");
        inputs.put("step1_name", "report.txt"); inputs.put("step1_content", "NEW_BODY");
        inputs.put("step2_name", "report.docx"); inputs.put("step2_spec", "{\"paragraphs\":[\"NEW_OFFICE_BODY\"]}");
        JSONObject invocation = new JSONObject(true); invocation.put("workflowId", id); invocation.put("inputs", inputs); return invocation;
    }

    private static User user(String name) { User user = new User(); user.setName(name); user.setType(0); return user; }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); checks++; }

    private static class DocumentClient extends DocSysClient {
        final Map<String, byte[]> files = new LinkedHashMap<>();
        int calls;
        boolean failOffice;
        DocumentClient() { super("http://127.0.0.1:1"); }

        @Override public Map<String, Object> writeTextDoc(Integer vid, String path, String name, String content, String commit) {
            calls++; byte[] bytes = content.getBytes(StandardCharsets.UTF_8); files.put(vid + "/" + path + name, bytes); return success(bytes.length);
        }
        @Override public Map<String, Object> writeOfficeDoc(Integer vid, String path, String name, String spec, String commit) {
            calls++;
            if (failOffice) return failure("Injected Office failure");
            OfficeDocWriter.Result created = OfficeDocWriter.create("docx", JSON.parseObject(spec));
            if (!created.ok()) return failure(created.message);
            files.put(vid + "/" + path + name, created.data); return success(created.data.length);
        }
        private Map<String, Object> success(int size) {
            JSONObject data = new JSONObject(); data.put("size", size); data.put("docId", calls);
            JSONObject reply = new JSONObject(); reply.put("status", "ok"); reply.put("data", data); return reply;
        }
        private Map<String, Object> failure(String message) {
            JSONObject reply = new JSONObject(); reply.put("status", "fail"); reply.put("msgInfo", message); return reply;
        }
    }

    private static class MemoryRepository implements AgentConfigRepository {
        String scope, key, value;
        public int insert(AgentConfigEntity row) { return update(row.getScope(), row.getConfigKey(), row.getConfigValue()); }
        public int update(String scope, String key, String value) { this.scope = scope; this.key = key; this.value = value; return 1; }
        public AgentConfigEntity selectByKey(String scope, String key) {
            return scope.equals(this.scope) && key.equals(this.key) ? new AgentConfigEntity(scope, key, value) : null;
        }
        public List<AgentConfigEntity> selectByScope(String scope) { return Collections.emptyList(); }
    }
}
