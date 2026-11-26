package com.DocSystem.agent.skill;

import com.DocSystem.agent.config.AgentConfigEntity;
import com.DocSystem.agent.controller.PrivateWorkflowController;
import com.DocSystem.agent.permission.PermissionContext;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real controller and registry; fake storage and tool effects, with no running server. */
public class TestPrivateWorkflow {
    private static int checks;
    private static final String BASE = "/agent/api/workflows";

    public static void main(String[] args) throws Exception {
        testCapture();
        testRejectedRun();
        testAutoLearnSwitch();
        testVerificationBoundary();
        testExecution();
        testRegistryReplayBoundary();
        testHttp();
        testPersistence();
        System.out.println("TestPrivateWorkflow: " + checks + " checks passed");
    }

    private static void testCapture() {
        Fixture f = new Fixture();
        JSONObject run = run("a1");
        String original = run.toJSONString();
        JSONObject fact = f.service.recordRun("alice", run, f.registry);
        String id = fact.getString("draftId");
        check(id != null && f.service.list("alice").size() == 1, "successful steps automatically produce a draft");
        check(original.equals(run.toJSONString()), "capture does not mutate run state");
        check(f.service.list("bob").isEmpty(), "other users cannot list the draft");
        JSONObject draft = f.service.get("alice", id);
        check("DRAFT".equals(draft.getString("state")), "automatic generation is never approval");
        check(f.service.recommendations("alice").isEmpty(), "drafts cannot be recommended");
        check(!f.repo.values.toString().contains("SECRET"), "query, arguments, results and schema descriptions are not retained");
        check(draft.getJSONObject("definition").getJSONObject("inputs").size() == 2, "same original value remains two explicit task inputs");
        check(f.service.preview("alice", id, inputs()).getJSONArray("steps").getJSONObject(0)
                .getJSONObject("arguments").getString("name").equals("new-folder"), "new values replace old arguments");
        JSONObject changed = run("a2");
        changed.getJSONArray("steps").getJSONObject(0).getJSONObject("arguments").put("name", "another-secret");
        check(id.equals(f.service.recordRun("alice", changed, f.registry).getString("draftId")), "same parameterized sequence is deduplicated");
        f.service.recordRun("alice", run, f.registry);
        check(f.service.stats("alice").getIntValue("recordedRuns") == 2, "same run ID cannot inflate counts");
        check(!id.equals(f.service.recordRun("bob", run, f.registry).getString("draftId")), "same run ID in another owner scope is independent");
        expect(409, () -> f.service.setEnabled("alice", id, true));
        f.service.approve("alice", id);
        check("DISABLED".equals(f.service.get("alice", id).getString("state")), "approval leaves execution disabled");
        f.service.setEnabled("alice", id, true);
        f.service.feedback("alice", "a1", false);
        check(f.service.stats("alice").getIntValue("unhelpful") == 1
                && f.service.stats("alice").getIntValue("cleanSuccessfulRuns") == 2, "feedback does not rewrite execution facts");
        f.service.feedback("alice", "a1", true);
        check(f.service.stats("alice").getIntValue("unhelpful") == 0, "feedback replaces rather than increments an old vote");
        JSONObject reuse = run("reuse");
        reuse.put("workflowId", id);
        f.service.recordRun("alice", reuse, f.registry);
        check(f.service.stats("alice").getIntValue("workflowRuns") == 1, "reuse is counted from terminal run evidence");
        f.service.feedback("alice", "reuse", true);
        JSONObject recommended = f.service.recommendations("alice").getJSONObject(0);
        check(recommended.getIntValue("recordedUses") == 1 && recommended.getIntValue("successfulUses") == 1
                && recommended.getIntValue("helpful") == 1 && !recommended.containsKey("confidence"),
                "recommendations contain real reuse evidence only");
        check(f.service.recommendations("bob").isEmpty(), "another user's draft or feedback cannot enter recommendations");
        f.service.delete("alice", id);
        check(f.service.list("alice").isEmpty(), "deleted workflow is hidden");
        check(f.service.recommendations("alice").isEmpty(), "deleted workflow is not recommended");
        expect(404, () -> f.service.get("alice", id));
        check(!f.service.recordRun("alice", run("a3"), f.registry).containsKey("draftId"), "deletion prevents automatic regeneration");

        for (String status : Arrays.asList("rejected", "failed", "cancelled", "partial", "interrupted")) {
            JSONObject failed = run(status);
            failed.put("status", status);
            check(!f.service.recordRun("excluded", failed, f.registry).containsKey("draftId"), "non-completed run excluded: " + status);
        }
        for (String status : Arrays.asList("failed", "unknown", "not_executed")) {
            JSONObject failed = run("step-" + status);
            failed.getJSONArray("steps").getJSONObject(0).put("status", status);
            check(!f.service.recordRun("excluded", failed, f.registry).containsKey("draftId"), "no successful subset is extracted: " + status);
        }
        JSONObject empty = run("empty");
        empty.put("steps", new JSONArray());
        check(!f.service.recordRun("excluded", empty, f.registry).containsKey("draftId"), "text-only completion creates no workflow");
        for (String status : Arrays.asList("running", "waiting_confirmation", "cancelling")) {
            JSONObject active = run("active-" + status);
            active.put("status", status);
            expect(409, () -> f.service.recordRun("excluded", active, f.registry));
        }
        for (String name : Arrays.asList("run_skill", "execute_shell", "new_unreviewed_tool")) {
            JSONObject blocked = run(name);
            blocked.getJSONArray("steps").getJSONObject(0).put("name", name);
            check(!f.service.recordRun("excluded", blocked, f.registry).containsKey("draftId"), "scripts and unreviewed tools excluded");
        }
        JSONObject credential = run("credential");
        credential.getJSONArray("steps").getJSONObject(0).getJSONObject("arguments").put("apiKey", "SECRET-key");
        check(!f.service.recordRun("excluded", credential, f.registry).containsKey("draftId"), "credentials cannot become workflow inputs");
        JSONObject nested = run("nested");
        nested.getJSONArray("steps").getJSONObject(0).getJSONObject("arguments").put("name", JSON.parseObject("{\"token\":\"SECRET\"}"));
        check(!f.service.recordRun("excluded", nested, f.registry).containsKey("draftId"), "opaque nested values are not captured");
        check(!f.repo.values.toString().contains("SECRET"), "rejected captures also never persist source values");
    }

    private static void testRejectedRun() {
        Fixture f = new Fixture();
        JSONObject rejected = run("rejected-run");
        rejected.put("status", "rejected");
        JSONObject fact = f.service.recordRun("alice", rejected, f.registry);
        check("rejected".equals(fact.getString("status")) && !fact.getBooleanValue("cleanSuccess")
                && !fact.containsKey("draftId"), "a rejected run cannot become a successful experience even if all recorded steps succeeded");
        check(fact.getIntValue("successfulSteps") == 2, "rejection preserves the facts of previously successful steps");
        f.service.recordRun("alice", rejected, f.registry);
        PrivateWorkflowService reloaded = new PrivateWorkflowService(f.repo);
        JSONObject stats = reloaded.stats("alice");
        check(stats.getIntValue("recordedRuns") == 1 && stats.getJSONObject("runStatuses").getIntValue("rejected") == 1
                && stats.getJSONObject("runStatuses").getIntValue("completed") == 0
                && stats.getIntValue("cleanSuccessfulRuns") == 0, "rejected is durable, counted once and separate from completed");
        check(reloaded.list("alice").isEmpty() && reloaded.recommendations("alice").isEmpty()
                && reloaded.stats("bob").getIntValue("recordedRuns") == 0, "rejected runs generate neither drafts nor cross-user statistics");

        String id = f.service.recordRun("alice", run("successful-source"), f.registry).getString("draftId");
        f.service.approve("alice", id);
        f.service.setEnabled("alice", id, true);
        JSONObject reuse = run("rejected-reuse");
        reuse.put("status", "rejected");
        reuse.put("workflowId", id);
        reuse.getJSONArray("steps").getJSONObject(1).put("status", "failed");
        check(!f.service.recordRun("alice", reuse, f.registry).containsKey("draftId"), "rejected reuse cannot create a new draft");
        JSONObject recommendation = f.service.recommendations("alice").getJSONObject(0);
        check(recommendation.getIntValue("recordedUses") == 1 && recommendation.getIntValue("successfulUses") == 0
                && f.service.stats("alice").getIntValue("cleanSuccessfulRuns") == 1, "rejected reuse counts as an attempt, never successful reuse");
    }

    private static void testAutoLearnSwitch() {
        Fixture f = new Fixture();
        JSONObject disabled = run("learning-disabled");
        disabled.put("autoLearn", false);
        JSONObject fact = f.service.recordRun("alice", disabled, null);
        check(fact.getBooleanValue("cleanSuccess") && fact.getIntValue("successfulSteps") == 2
                && !fact.containsKey("draftId"), "autoLearn=false records successful facts without invoking generation");
        PrivateWorkflowService reloaded = new PrivateWorkflowService(f.repo);
        check(reloaded.list("alice").isEmpty() && reloaded.stats("alice").getIntValue("recordedRuns") == 1
                && reloaded.stats("alice").getIntValue("cleanSuccessfulRuns") == 1,
                "disabled learning persists real counts but no workflow draft");
        disabled.put("autoLearn", true);
        check(!reloaded.recordRun("alice", disabled, f.registry).containsKey("draftId"),
                "duplicate terminal capture cannot retroactively learn from an opted-out run");
        JSONObject enabled = run("learning-enabled");
        enabled.put("autoLearn", true);
        String id = reloaded.recordRun("alice", enabled, f.registry).getString("draftId");
        check(id != null && reloaded.list("alice").size() == 1, "explicit true generates a draft for a new successful run");
        JSONObject defaultRun = run("learning-default");
        check(id.equals(reloaded.recordRun("alice", defaultRun, f.registry).getString("draftId")),
                "missing autoLearn defaults to enabled");
        JSONObject reuse = run("learning-disabled-reuse");
        reuse.put("autoLearn", false);
        reuse.put("workflowId", id);
        reloaded.recordRun("alice", reuse, null);
        check(reloaded.stats("alice").getIntValue("workflowRuns") == 1 && reloaded.list("alice").size() == 1,
                "disabled auto-learning still records reuse without changing existing workflows");
        reloaded.feedback("alice", "learning-disabled", true);
        check(reloaded.stats("alice").getIntValue("helpful") == 1, "feedback remains available when auto-learning was disabled");
        check(!f.repo.values.toString().contains("SECRET"), "opted-out run capture stores no original arguments or results");
    }

    private static void testVerificationBoundary() {
        Fixture f = new Fixture();
        String id = f.service.recordRun("alice", run("verified-source"), f.registry).getString("draftId");
        f.service.approve("alice", id);
        f.service.setEnabled("alice", id, true);
        JSONObject verification = JSON.parseObject("{\"status\":\"UNVERIFIED\",\"reason\":\"PRIVATE-readback-error\"}");
        JSONObject product = JSON.parseObject("{\"name\":\"created-file\"}");
        f.registry.register(ToolDefinition.builder("create_folder", "create", args ->
                ToolResult.ok("Write receipt", product).withVerification(verification))
                .parameters(schema("name")).isWrite(true).needsConfirm(true).build());
        List<JSONObject> events = new ArrayList<>();
        RunCancellation cancellation = new RunCancellation();
        cancellation.bind();
        try {
            ToolResult result = f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add);
            JSONObject receipt = events.get(1);
            check(receipt.get("verification") == verification && receipt.get("data") == product,
                    "child result preserves verification and product objects for the run snapshot");
            check(((JSONObject) result.data).getJSONArray("steps").getJSONObject(0).get("verification") == verification,
                    "aggregate receipts retain the child verification");
            check("UNVERIFIED".equals(JSON.parseObject(receipt.toJSONString()).getJSONObject("verification").getString("status")),
                    "UNVERIFIED survives JSON snapshot serialization");
            check(events.get(3).get("verification") == null, "tools without verification do not inherit a previous step's status");
        } finally { cancellation.unbind(); }

        for (int index = 0; index < 2; index++) {
            JSONObject completed = run("unverified-" + index);
            completed.getJSONArray("steps").getJSONObject(index).put("verification", verification);
            JSONObject fact = f.service.recordRun("bob", completed, f.registry);
            check(!fact.getBooleanValue("cleanSuccess") && !fact.containsKey("draftId") && fact.getIntValue("successfulSteps") == 2,
                    "UNVERIFIED anywhere blocks solidification even when run and steps report success");
        }
        check(f.service.list("bob").isEmpty() && f.service.stats("bob").getIntValue("cleanSuccessfulRuns") == 0,
                "unverified completed runs cannot create drafts or increase clean-success counts");
        JSONObject reuse = run("unverified-reuse");
        reuse.put("workflowId", id);
        reuse.getJSONArray("steps").getJSONObject(0).put("verification", verification);
        f.service.recordRun("alice", reuse, f.registry);
        check(f.service.recommendations("alice").getJSONObject(0).getIntValue("successfulUses") == 0,
                "unverified workflow reuse is never credited as successful reuse");
        JSONObject verified = run("verified-run");
        verified.getJSONArray("steps").getJSONObject(0).put("verification", JSON.parseObject("{\"status\":\"VERIFIED\"}"));
        check(f.service.recordRun("bob", verified, f.registry).containsKey("draftId"),
                "verified steps and steps without verification preserve normal generation");
        check(!f.repo.values.toString().contains("PRIVATE-readback-error"), "verification failure details are not persisted as learning content");
    }

    private static void testExecution() {
        Fixture f = new Fixture();
        String id = f.service.recordRun("alice", run("source"), f.registry).getString("draftId");
        f.service.approve("alice", id);
        f.service.setEnabled("alice", id, true);
        List<JSONObject> events = new ArrayList<>();
        expect(401, () -> f.service.execute(null, id, inputs(), f.registry, events::add));
        expectRuntime(() -> f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add));
        RunCancellation cancellation = new RunCancellation();
        cancellation.bind();
        try {
            expect(404, () -> f.service.execute(user("bob", 2), id, inputs(), f.registry, events::add));
            check(f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add).success, "enabled workflow executes");
            check(f.effects.equals(Arrays.asList("create_folder:new-folder", "list_docs:new-directory")), "current inputs reach current tool executors");
            check(f.confirmations == 1 && f.audits == 2 && events.size() == 4, "registry confirmation, audit and run events are preserved");
            check(!f.repo.values.toString().contains("new-folder"), "execution inputs are not persisted as templates");
            f.effects.clear();
            f.registry.setConfirmGate((name, args) -> false);
            ToolResult rejected = f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add);
            check(rejected.rejectedByUser && f.effects.isEmpty(), "rejection stops before all tool effects");
            f.registry.setConfirmGate((name, args) -> true);
            f.registry.setPermissionContext(new PermissionContext(PermissionMode.PLAN, null));
            check(!f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add).success
                    && f.effects.isEmpty(), "plan mode still rejects writes");
            f.registry.setPermissionContext(null);
            f.failWrite = true;
            check(!f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add).success
                    && f.effects.size() == 1, "tool failure prevents the next step");
            f.failWrite = false;
            f.effects.clear();
            JSONObject missing = inputs();
            missing.remove("step2_path");
            expect(422, () -> f.service.execute(user("alice", 0), id, missing, f.registry, events::add));
            JSONObject wrongType = inputs();
            wrongType.put("step2_path", 12);
            expect(422, () -> f.service.execute(user("alice", 0), id, wrongType, f.registry, events::add));
            ToolRegistry unconfigured = new ToolRegistry();
            unconfigured.registerAll(f.registry.list());
            expect(409, () -> f.service.execute(user("alice", 0), id, inputs(), unconfigured, events::add));
            ToolDefinition read = f.registry.find("list_docs");
            f.registry.register(ToolDefinition.builder("list_docs", "changed", a -> ToolResult.ok("ok"))
                    .parameters(schema("newRequired")).build());
            expect(422, () -> f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add));
            check(f.effects.isEmpty(), "all steps are validated before the first write");
            f.registry.register(read);
            f.registry.register(ToolDefinition.builder("list_docs", "admin only", a -> ToolResult.ok("ok"))
                    .parameters(schema("path")).adminOnly(true).build());
            expect(403, () -> f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add));
            check(f.effects.isEmpty(), "current admin requirements are enforced");
            f.registry.register(read);
            check(!f.service.execute(user("alice", 0), id, inputs(), f.registry, event -> {
                if ("tool_result".equals(event.getString("type"))) f.service.setEnabled("alice", id, false);
            }).success && f.effects.size() == 1, "disable between steps prevents further execution");
            f.service.setEnabled("alice", id, true);
            f.effects.clear();
            try {
                f.service.execute(user("alice", 0), id, inputs(), f.registry, event -> {
                    if ("tool_result".equals(event.getString("type"))) cancellation.cancel();
                });
                throw new AssertionError("cancellation was swallowed");
            } catch (CancellationException expected) {
                check(f.effects.size() == 1, "cancellation is propagated and no next step starts");
            }
        } finally { cancellation.unbind(); }
        RunCancellation waiting = new RunCancellation();
        waiting.bind();
        f.effects.clear();
        f.registry.setConfirmGate((name, args) -> { waiting.cancel(); return false; });
        try {
            f.service.execute(user("alice", 0), id, inputs(), f.registry, events::add);
            throw new AssertionError("confirmation cancellation was swallowed");
        } catch (CancellationException expected) {
            check(f.effects.isEmpty(), "cancellation during confirmation cannot start a tool");
        } finally { waiting.unbind(); }
    }

    private static void testRegistryReplayBoundary() {
        Fixture f = new Fixture();
        String id = f.service.recordRun("alice", run("source"), f.registry).getString("draftId");
        f.service.approve("alice", id);
        f.service.setEnabled("alice", id, true);
        List<String> dispatched = new ArrayList<>();
        List<JSONObject> events = new ArrayList<>();
        boolean[] replay = {true};
        // Simulate the registry's replay receipt without implementing a second ledger.
        ToolRegistry registry = new ToolRegistry() {
            @Override
            public ToolResult execute(String name, JSONObject args, boolean admin) {
                dispatched.add(name);
                if (replay[0] && "create_folder".equals(name)) {
                    return ToolResult.ok("Already completed; verified by readback");
                }
                return super.execute(name, args, admin);
            }
        };
        registry.registerAll(f.registry.list());
        registry.setConfirmGate((name, args) -> true);
        RunCancellation current = new RunCancellation();
        current.bind();
        try {
            check(f.service.execute(user("alice", 0), id, inputs(), registry, events::add).success,
                    "workflow accepts the current registry's replay receipt");
            check(dispatched.equals(Arrays.asList("create_folder", "list_docs"))
                    && f.effects.equals(Collections.singletonList("list_docs:new-directory")),
                    "every step reaches registry.execute without bypassing write replay");
            check("Already completed; verified by readback".equals(events.get(1).getString("summary")),
                    "the registry's existing receipt reaches task progress unchanged");
        } finally { current.unbind(); }
        replay[0] = false;
        dispatched.clear();
        f.effects.clear();
        RunCancellation next = new RunCancellation();
        next.bind();
        try {
            check(f.service.execute(user("alice", 0), id, inputs(), registry, events::add).success
                    && f.effects.equals(Arrays.asList("create_folder:new-folder", "list_docs:new-directory")),
                    "a new run with identical workflow inputs is not deduplicated by the workflow service");
        } finally { next.unbind(); }
    }

    private static void testHttp() throws Exception {
        Fixture f = new Fixture();
        String id = f.service.recordRun("alice", run("run-alice"), f.registry).getString("draftId");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PrivateWorkflowController(f.service)).build();
        MockHttpSession alice = session("alice", 0), bob = session("bob", 0), admin = session("admin", 2);
        MockHttpSession wrong = new MockHttpSession();
        wrong.setAttribute("login_user", "alice");
        for (MockHttpSession invalid : new MockHttpSession[] {null, wrong, session(null, 2)}) {
            request(mvc, get(BASE), invalid, 401);
            request(mvc, get(BASE + "/stats"), invalid, 401);
            request(mvc, get(BASE + "/recommendations"), invalid, 401);
            request(mvc, get(BASE + "/" + id), invalid, 401);
            request(mvc, post(BASE + "/" + id + "/approve"), invalid, 401);
            request(mvc, put(BASE + "/" + id + "/enabled").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"), invalid, 401);
            request(mvc, delete(BASE + "/" + id), invalid, 401);
            request(mvc, post(BASE + "/" + id + "/preview").contentType(MediaType.APPLICATION_JSON).content("{\"inputs\":{}}"), invalid, 401);
            request(mvc, put(BASE + "/runs/run-alice/feedback").contentType(MediaType.APPLICATION_JSON).content("{\"helpful\":true}"), invalid, 401);
        }
        for (MockHttpSession other : new MockHttpSession[] {bob, admin}) {
            request(mvc, get(BASE + "/" + id).param("userId", "alice").header("X-User", "alice"), other, 404);
            request(mvc, post(BASE + "/" + id + "/approve").contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"alice\"}"), other, 404);
            request(mvc, put(BASE + "/" + id + "/enabled").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"), other, 404);
            request(mvc, delete(BASE + "/" + id), other, 404);
            request(mvc, post(BASE + "/" + id + "/preview").contentType(MediaType.APPLICATION_JSON).content("{\"inputs\":{}}"), other, 404);
            request(mvc, put(BASE + "/runs/run-alice/feedback").contentType(MediaType.APPLICATION_JSON).content("{\"helpful\":true}"), other, 404);
            check("[]".equals(request(mvc, get(BASE).param("owner", "alice"), other, 200)), "owner parameters cannot select another storage scope");
        }
        request(mvc, put(BASE + "/" + id + "/enabled").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"), alice, 409);
        request(mvc, post(BASE + "/" + id + "/approve"), alice, 200);
        request(mvc, put(BASE + "/" + id + "/enabled").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"), alice, 200);
        request(mvc, put(BASE + "/" + id + "/enabled").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true,\"owner\":\"bob\"}"), alice, 422);
        String preview = request(mvc, post(BASE + "/" + id + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content("{\"inputs\":" + inputs().toJSONString() + "}"), alice, 200);
        check(preview.contains("new-folder") && f.effects.isEmpty(), "HTTP preview does not execute");
        request(mvc, put(BASE + "/runs/run-alice/feedback").contentType(MediaType.APPLICATION_JSON).content("{\"helpful\":true}"), alice, 200);
        check(JSON.parseObject(request(mvc, get(BASE + "/stats"), alice, 200)).getIntValue("helpful") == 1, "HTTP stats use recorded facts");
        JSONObject rejected = run("http-rejected");
        rejected.put("status", "rejected");
        f.service.recordRun("alice", rejected, f.registry);
        JSONObject stats = JSON.parseObject(request(mvc, get(BASE + "/stats"), alice, 200));
        check(stats.getJSONObject("runStatuses").getIntValue("rejected") == 1
                && stats.getJSONObject("runStatuses").getIntValue("completed") == 1
                && stats.getIntValue("cleanSuccessfulRuns") == 1, "HTTP stats expose rejected separately without increasing completed or success counts");
        check(JSON.parseArray(request(mvc, get(BASE + "/recommendations"), alice, 200)).size() == 1, "only enabled private workflows are suggested");
        request(mvc, post(BASE).contentType(MediaType.APPLICATION_JSON).content(run("forged").toJSONString()), alice, 405);
        f.repo.readFailure = true;
        check(!request(mvc, get(BASE), alice, 500).contains("SECRET"), "storage errors are not exposed to HTTP clients");
        f.repo.readFailure = false;
        f.repo.writeFailure = true;
        request(mvc, delete(BASE + "/" + id), alice, 500);
        f.repo.writeFailure = false;
        request(mvc, delete(BASE + "/" + id), alice, 200);
        request(mvc, get(BASE + "/" + id), alice, 404);
    }

    private static void testPersistence() throws Exception {
        Fixture f = new Fixture();
        check(f.service.stats("empty").get("coverageStart") == null, "no history is claimed before capture");
        f.repo.dropWrite = true;
        expectRuntime(() -> f.service.recordRun("alice", run("drop"), f.registry));
        f.repo.dropWrite = false;
        check(f.service.stats("alice").getIntValue("recordedRuns") == 0, "unconfirmed save does not become in-memory success");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int n = i;
            Thread thread = new Thread(() -> {
                try { start.await(); f.service.recordRun("alice", run("concurrent-" + n), f.registry); }
                catch (Throwable e) { failure.set(e); }
            });
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread thread : threads) thread.join(5000);
        if (failure.get() != null) throw new AssertionError(failure.get());
        PrivateWorkflowService restarted = new PrivateWorkflowService(f.repo);
        check(restarted.stats("alice").getIntValue("recordedRuns") == 8 && restarted.list("alice").size() == 1,
                "single-server concurrent capture is durable and deduplicated");
        for (String key : f.repo.values.keySet()) check(key.startsWith("user/wf:") && key.length() <= 69, "existing scope/key column limits respected");
    }

    private static JSONObject run(String id) {
        JSONObject state = new JSONObject(true);
        state.put("id", id);
        state.put("status", "completed");
        state.put("query", "SECRET-query");
        state.put("answer", "SECRET-answer");
        JSONArray steps = new JSONArray();
        for (String name : Arrays.asList("create_folder", "list_docs")) {
            JSONObject step = new JSONObject(true);
            step.put("name", name);
            step.put("status", "success");
            JSONObject args = new JSONObject();
            args.put(name.equals("create_folder") ? "name" : "path", "SECRET-original");
            step.put("arguments", args);
            step.put("summary", "SECRET-result");
            steps.add(step);
        }
        state.put("steps", steps);
        return state;
    }

    private static JSONObject inputs() {
        return JSON.parseObject("{\"step1_name\":\"new-folder\",\"step2_path\":\"new-directory\"}");
    }

    private static JSONObject schema(String key) {
        return JSON.parseObject("{\"type\":\"object\",\"properties\":{\"" + key + "\":{\"type\":\"string\",\"description\":\"SECRET-description\"}},\"required\":[\"" + key + "\"]}");
    }

    private static User user(String name, int type) {
        User user = new User();
        user.setName(name);
        user.setType(type);
        return user;
    }

    private static MockHttpSession session(String name, int type) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user(name, type));
        return session;
    }

    private static String request(MockMvc mvc, MockHttpServletRequestBuilder request, MockHttpSession session, int expected) throws Exception {
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andReturn();
        MockHttpServletResponse response = result.getResponse();
        check(response.getStatus() == expected, result.getRequest().getRequestURI() + " expected " + expected + " got " + response.getStatus());
        if (session == null) check(result.getRequest().getSession(false) == null, "authentication never creates a session");
        return response.getContentAsString();
    }

    private static void expect(int status, Runnable action) {
        try { action.run(); throw new AssertionError("expected HTTP " + status); }
        catch (PrivateWorkflow.Failure e) { check(e.status.value() == status, "expected failure status " + status); }
    }

    private static void expectRuntime(Runnable action) {
        try { action.run(); throw new AssertionError("expected storage or integration failure"); }
        catch (RuntimeException expected) { checks++; }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class Fixture {
        final FakeRepository repo = new FakeRepository();
        final PrivateWorkflowService service = new PrivateWorkflowService(repo);
        final ToolRegistry registry = new ToolRegistry();
        final List<String> effects = new ArrayList<>();
        int confirmations, audits;
        boolean failWrite;

        Fixture() {
            registry.register(ToolDefinition.builder("create_folder", "create", args -> {
                effects.add("create_folder:" + args.getString("name"));
                return failWrite ? ToolResult.error("failure") : ToolResult.ok("SECRET-result");
            }).parameters(schema("name")).isWrite(true).needsConfirm(true).build());
            registry.register(ToolDefinition.builder("list_docs", "list", args -> {
                effects.add("list_docs:" + args.getString("path"));
                return ToolResult.ok("SECRET-result");
            }).parameters(schema("path")).build());
            registry.setConfirmGate((name, args) -> { confirmations++; return true; });
            registry.setExecutionListener((tool, args, result, duration) -> audits++);
        }
    }

    private static class FakeRepository implements AgentConfigRepository {
        final Map<String, String> values = new LinkedHashMap<>();
        boolean readFailure, writeFailure, dropWrite;

        public int insert(AgentConfigEntity row) { return update(row.getScope(), row.getConfigKey(), row.getConfigValue()); }
        public int update(String scope, String key, String value) {
            if (writeFailure) throw new IllegalStateException("SECRET-database-error");
            if (!dropWrite) values.put(scope + "/" + key, value);
            return 0;
        }
        public AgentConfigEntity selectByKey(String scope, String key) {
            if (readFailure) throw new IllegalStateException("SECRET-database-error");
            String value = values.get(scope + "/" + key);
            return value == null ? null : new AgentConfigEntity(scope, key, value);
        }
        public List<AgentConfigEntity> selectByScope(String scope) { return Collections.emptyList(); }
    }
}
