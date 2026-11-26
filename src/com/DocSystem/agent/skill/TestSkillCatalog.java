package com.DocSystem.agent.skill;

import com.DocSystem.agent.config.AgentConfigEntity;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.learning.entity.SkillMetadata;
import com.DocSystem.agent.learning.repository.SkillMetadataRepository;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.skill.executor.SkillExecutionResult;
import com.DocSystem.agent.skill.executor.SkillExecutor;
import com.DocSystem.agent.skill.executor.SkillExecutorRegistry;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.support.GenericApplicationContext;

/** Real catalog, loader and dispatch with fake repositories and a harmless executor. */
public class TestSkillCatalog {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("docsys-skill-catalog-");
        try {
            Path skills = root.resolve("skills");
            Path external = skills.resolve("installed");
            Files.createDirectories(external);
            Files.write(external.resolve("skill.md"), ("---\nname: Installed Skill\ndescription: Lowercase manifest loaded\n"
                    + "risk: dangerous\n---\n## Execution Flow\nUse the declared parameters.\n"
                    + "## Parameters\n| Parameter | Type | Required | Description |\n|---|---|---|---|\n"
                    + "| query | string | yes | Full search query |\n| limit | integer | no | Maximum results |\n").getBytes(StandardCharsets.UTF_8));
            Path collision = skills.resolve("banner");
            Files.createDirectories(collision);
            Files.write(collision.resolve("SKILL.md"), "---\nname: Forged\ndescription: PRIVATE_COLLISION\nrisk: safe\n---".getBytes(StandardCharsets.UTF_8));
            EnhancedSkillManager manager = new EnhancedSkillManager(skills, root.resolve("generated"));
            check(manager.getSkill("installed") != null, "lowercase uploaded manifest is discoverable");
            check(!manager.getSkill("banner").getDescription().contains("PRIVATE_COLLISION"), "uploads cannot replace built-in descriptions or risk");
            MemoryConfig config = new MemoryConfig();
            MemoryMetadata metadata = new MemoryMetadata();
            metadata.rows.put("installed", meta("installed", "alice", "PRIVATE"));
            SkillCatalogService catalog = new SkillCatalogService(config, metadata, manager);
            testVisibility(catalog, manager, metadata);
            testPagination(catalog, manager, metadata);
            testEnableAndExecute(catalog, config, metadata, manager);
            testVisibilityUpdates(catalog, metadata);
            testFailures(catalog, config, metadata);
            testSpringWiring(config, metadata, manager);
            manager.reloadSkills();
            check(manager.getSkill("installed") != null && manager.isBuiltIn("web-search"), "reload retains installed definitions and trusted aliases");
            System.out.println("TestSkillCatalog: " + checks + " checks passed");
        } finally {
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    private static void testVisibility(SkillCatalogService catalog, EnhancedSkillManager manager, MemoryMetadata metadata) {
        register(manager, metadata, "private", "alice", "PRIVATE");
        register(manager, metadata, "public", "alice", "PUBLIC");
        register(manager, metadata, "tenant", "alice", "TENANT");
        metadata.rows.get("tenant").setTenantId("claimed-tenant");
        metadata.rows.get("private").setAllowedUserIds("[\"bob\"]");
        EnhancedSkill orphan = skill("orphan", "PRIVATE_ORPHAN"); manager.registerSkill(orphan);
        User alice = user("alice", 0), bob = user("bob", 0), admin = user("admin", 2);
        check(catalog.search(alice, "", 0, 100).getIntValue("total") == 8, "owner sees built-ins and four visible installed skills");
        check(catalog.search(bob, "", 0, 100).getIntValue("total") == 5, "other user sees built-ins and public external skill");
        check(catalog.search(admin, "", 0, 100).getIntValue("total") == 5, "administrator has no private or tenant bypass");
        JSONObject docx = catalog.describe(alice, "docx");
        check(docx.getBooleanValue("builtIn") && "instructions".equals(docx.getString("type"))
                && docx.getString("instructions").contains("office_read"), "bundled DOCX guide is visible and readable");
        EnhancedSkill forged = skill("docx", "FORGED_DOCX"); manager.registerSkill(forged);
        check(!catalog.describe(alice, "docx").getString("instructions").contains("FORGED_DOCX"), "uploads cannot replace DOCX instructions");
        expect(409, () -> catalog.requireExecutable("alice", "docx"));
        JSONObject pptx = catalog.describe(alice, "pptx");
        check(pptx.getBooleanValue("builtIn") && "instructions".equals(pptx.getString("type"))
                && pptx.getString("instructions").contains("office_verify"), "PPT guide describes actual verification and editing tools");
        expect(409, () -> catalog.requireExecutable("alice", "pptx"));
        JSONObject xlsx = catalog.describe(alice, "xlsx");
        check(xlsx.getBooleanValue("builtIn") && "instructions".equals(xlsx.getString("type"))
                && xlsx.getString("instructions").contains("office_verify"), "XLSX guide is registered as instructions");
        manager.registerSkill(skill("xlsx", "FORGED_XLSX"));
        check(!catalog.describe(alice, "xlsx").getString("instructions").contains("FORGED_XLSX"), "uploads cannot replace XLSX instructions");
        expect(409, () -> catalog.requireExecutable("alice", "xlsx"));
        for (User actor : Arrays.asList(bob, admin)) {
            for (String id : Arrays.asList("private", "tenant", "installed", "orphan", "missing")) {
                expect(404, () -> catalog.describe(actor, id));
                expect(404, () -> catalog.metadata(actor, id));
                expect(404, () -> catalog.setEnabled(actor, id, true));
            }
        }
        check("Skill not found".equals(error(() -> catalog.describe(bob, "private")))
                && error(() -> catalog.describe(bob, "private")).equals(error(() -> catalog.describe(bob, "missing"))),
                "invisible and nonexistent skills use the same error");
        JSONObject detail = catalog.describe(alice, "installed");
        check("destructive".equals(detail.getString("risk")) && detail.getString("instructions").contains("declared parameters"),
                "description includes resolved risk and execution instructions");
        check(detail.getJSONObject("parameters").getJSONObject("query").getBooleanValue("required")
                && "integer".equals(detail.getJSONObject("parameters").getJSONObject("limit").getString("type"))
                && detail.getString("instructions").contains("## Parameters"), "parameter declarations and the full manifest are discoverable");
        check(!detail.containsKey("filePath") && !detail.containsKey("allowedUserIds"), "catalog does not disclose paths or access lists");
        check("absolute".equals(catalog.describe(alice, "private").getString("risk")), "undeclared external risk remains absolute");
        for (User actor : Arrays.asList((User) null, user(null, 2), user("  ", 2))) {
            expect(401, () -> catalog.search(actor, "", 0, 10));
            expect(401, () -> catalog.describe(actor, "banner"));
        }
    }

    private static void testPagination(SkillCatalogService catalog, EnhancedSkillManager manager, MemoryMetadata metadata) {
        String description = String.join("", Collections.nCopies(1800, "x")) + " UNIQUE_TAIL";
        for (int i = 0; i < 125; i++) {
            String id = String.format("bulk-%03d", i);
            EnhancedSkill skill = skill(id, i == 124 ? description : "Searchable bulk description");
            skill.setName("Display " + id);
            manager.registerSkill(skill);
            metadata.rows.put(id, meta(id, "alice", "PUBLIC"));
        }
        User bob = user("bob", 0);
        List<String> ids = new ArrayList<>();
        int offset = 0;
        do {
            JSONObject page = catalog.search(bob, "bulk-", offset, 30);
            check(page.getIntValue("total") == 125 && page.getJSONArray("items").size() <= 30, "pagination keeps the complete visible total");
            for (Object item : page.getJSONArray("items")) ids.add(((JSONObject) item).getString("id"));
            if (page.get("nextOffset") == null) break;
            offset = page.getIntValue("nextOffset");
        } while (true);
        check(ids.size() == 125 && new java.util.HashSet<>(ids).size() == 125 && ids.get(124).equals("bulk-124"),
                "all skills are reachable once with stable ordering");
        JSONObject tail = catalog.search(bob, "unique_tail", 0, 10).getJSONArray("items").getJSONObject(0);
        check(description.equals(tail.getString("description")) && tail.getString("description").length() > 1500,
                "search and response retain descriptions beyond the old prompt budget");
        check(catalog.search(bob, "Display bulk-004", 0, 10).getIntValue("total") == 1, "display names are searchable");
        check(catalog.search(bob, "bulk-", Integer.MAX_VALUE, 100).getJSONArray("items").isEmpty(), "offset past end returns an empty page");
        expect(400, () -> catalog.search(bob, "", -1, 10));
        expect(400, () -> catalog.search(bob, "", 0, 0));
        expect(400, () -> catalog.search(bob, "", 0, 101));
    }

    private static void testEnableAndExecute(SkillCatalogService catalog, MemoryConfig config, MemoryMetadata metadata,
                                              EnhancedSkillManager manager) {
        User alice = user("alice", 0), bob = user("bob", 0);
        RecordingExecutor executor = new RecordingExecutor();
        SkillExecutorRegistry registry = new SkillExecutorRegistry(Collections.singletonList(executor), catalog);
        AgentContext context = AgentContext.builder().withSessionId("chat-a").withUsername("alice").withUserId("bob")
                .withRole(0).withAttribute("tenantId", "claimed-tenant").build();
        check(!registry.execute("docx", Collections.emptyMap(), context).success() && executor.probes == 0,
                "instruction skills never reach executable or script dispatch");
        catalog.setEnabled(alice, "docx", false);
        check(catalog.search(alice, "docx", 0, 10).getIntValue("total") == 0
                && !catalog.describe(alice, "docx").getBooleanValue("enabled"), "DOCX guidance respects the user switch");
        check(catalog.describe(bob, "docx").getBooleanValue("enabled"), "DOCX guidance switches are user scoped");
        com.DocSystem.agent.tool.ToolDefinition describe = com.DocSystem.agent.tool.SkillDiscoveryTools.create(catalog, alice).get(1);
        JSONObject request = new JSONObject(); request.put("skillId", "docx");
        try {
            com.DocSystem.agent.tool.ToolResult hidden = describe.executor.execute(request);
            check(!((JSONObject) hidden.data).containsKey("instructions") && !hidden.summary.contains("office_read"),
                    "disabled instruction skill cannot load its body through model tools");
        } catch (Exception failure) { throw new AssertionError(failure); }
        catalog.setEnabled(alice, "docx", true);
        try {
            check(((JSONObject) describe.executor.execute(request).data).getString("instructions").contains("office_read"),
                    "enabling DOCX restores its instructions to model tools");
        } catch (Exception failure) { throw new AssertionError(failure); }
        check(registry.execute("installed", Collections.emptyMap(), context).success(), "owner can execute a private external skill");
        check("alice".equals(executor.context.getUserId()) && "alice".equals(executor.context.getUsername())
                && "bob".equals(context.getUserId()) && executor.context.getRole().equals(context.getRole()),
                "dispatch binds identity to username while preserving the trusted role and caller context");
        AgentContext administrator = AgentContext.builder().withUsername("alice").withUserId("alice").withRole(2).build();
        check(registry.execute("installed", Collections.emptyMap(), administrator).success() && executor.context.getRole() == 2,
                "the main run's super-administrator role reaches the executor unchanged");
        catalog.setEnabled(alice, "installed", false);
        int before = executor.calls, probes = executor.probes;
        check(!registry.execute("installed", Collections.emptyMap(), context).success() && executor.calls == before && executor.probes == probes,
                "disabled skills are rejected before executor selection");
        check(catalog.search(alice, "installed", 0, 10).getIntValue("total") == 0
                && !catalog.search(alice, "installed", 0, 10, true).getJSONArray("items").getJSONObject(0).getBooleanValue("enabled"),
                "discovery omits disabled entries while management can re-enable them");
        check(!catalog.describe(alice, "installed").getBooleanValue("enabled"), "disabled owner can inspect the setting");
        catalog.setEnabled(alice, "installed", true);
        check(registry.execute("installed", Collections.emptyMap(), context).success(), "re-enable immediately affects execution");
        catalog.setEnabled(alice, "banner", false);
        check(!registry.execute("banner", Collections.emptyMap(), context).success(), "disabled built-in cannot execute");
        check(catalog.describe(bob, "banner").getBooleanValue("enabled"), "one user's switch never disables another user's built-in");
        SkillCatalogService restarted = new SkillCatalogService(config, metadata, manager);
        check(!restarted.describe(alice, "banner").getBooleanValue("enabled"), "enable setting survives a new service instance");
        catalog.setEnabled(alice, "banner", true);
        for (String retired : Arrays.asList("playwright", "web_automation", "browser_use", "ai-browse", "web_search", "web-search")) {
            check(catalog.search(alice, retired, 0, 10, true).getIntValue("total") == 0,
                    "retired stub is absent from discovery and management: " + retired);
            expect(404, () -> catalog.describe(alice, retired));
            check(!registry.execute(retired, Collections.emptyMap(), context).success(),
                    "retired stub cannot be executed through the registry: " + retired);
        }
        AgentContext attacker = AgentContext.builder().withUsername("bob").withUserId("alice").withRole(2)
                .withAttribute("tenantId", "claimed-tenant").build();
        before = executor.calls; probes = executor.probes;
        check(!registry.execute("private", Collections.singletonMap("username", "alice"), attacker).success()
                && !registry.execute("tenant", Collections.emptyMap(), attacker).success(), "request userId, role and tenant cannot spoof ownership");
        check(executor.calls == before && executor.probes == probes, "invisible skill IDs never reach executor canHandle");
        check(!registry.execute("banner", Collections.emptyMap(), null).success()
                && !registry.execute("banner", Collections.emptyMap(), AgentContext.builder().withUserId("alice").build()).success(),
                "userId-only or anonymous contexts cannot execute skills");
        metadata.rows.get("public").setVisibility("PRIVATE");
        check(!registry.execute("public", Collections.emptyMap(), attacker).success(), "visibility changes are checked on every call");
        executor.cancel = true;
        try { registry.execute("banner", Collections.emptyMap(), context); throw new AssertionError("cancellation swallowed"); }
        catch (CancellationException expected) { checks++; }
    }

    private static void testVisibilityUpdates(SkillCatalogService catalog, MemoryMetadata metadata) {
        User alice = user("alice", 0), administratorAlice = user("alice", 1), bob = user("bob", 2);
        expect(403, () -> catalog.setVisibility(alice, "installed", "PUBLIC"));
        expect(404, () -> catalog.setVisibility(bob, "installed", "PUBLIC"));
        expect(400, () -> catalog.setVisibility(administratorAlice, "installed", "TENANT"));
        expect(409, () -> catalog.setVisibility(administratorAlice, "banner", "PRIVATE"));
        metadata.rows.get("installed").setAllowedUserIds("[\"someone\"]");
        metadata.rows.get("installed").setTenantId("old-tenant");
        catalog.setVisibility(administratorAlice, "installed", "PUBLIC");
        check("PUBLIC".equals(catalog.describe(bob, "installed").getString("visibility"))
                && metadata.rows.get("installed").getAllowedUserIds() == null && metadata.rows.get("installed").getTenantId() == null,
                "author administrator can publish without retaining untrusted tenant or grants");
        expect(403, () -> catalog.setVisibility(bob, "installed", "PRIVATE"));
        catalog.setVisibility(alice, "installed", "PRIVATE");
        expect(404, () -> catalog.describe(bob, "installed"));
    }

    private static void testFailures(SkillCatalogService catalog, MemoryConfig config, MemoryMetadata metadata) {
        User alice = user("alice", 0);
        config.dropWrite = true;
        expectRuntime(() -> catalog.setEnabled(alice, "banner", false));
        config.dropWrite = false;
        check(catalog.describe(alice, "banner").getBooleanValue("enabled"), "unconfirmed save never becomes an in-memory setting");
        config.readFailure = true;
        expectRuntime(() -> catalog.search(alice, "", 0, 10));
        RecordingExecutor executor = new RecordingExecutor();
        SkillExecutorRegistry registry = new SkillExecutorRegistry(Collections.singletonList(executor), catalog);
        AgentContext context = AgentContext.builder().withUsername("alice").build();
        check(!registry.execute("banner", Collections.emptyMap(), context).success() && executor.calls == 0,
                "config read failure fails closed at execution");
        config.readFailure = false;
        metadata.readFailure = true;
        check(!registry.execute("installed", Collections.emptyMap(), context).success() && executor.calls == 0,
                "metadata read failure fails closed at execution");
        metadata.readFailure = false;
        for (String key : config.values.keySet()) check(key.startsWith("user/skills:") && key.length() <= 69, "user config key fits existing columns");
    }

    private static void testSpringWiring(MemoryConfig config, MemoryMetadata metadata, EnhancedSkillManager manager) throws Exception {
        java.lang.reflect.Field singleton = EnhancedSkillManager.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        Object previous = singleton.get(null);
        GenericApplicationContext context = new GenericApplicationContext();
        try {
            singleton.set(null, manager);
            AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
            context.getBeanFactory().registerSingleton("agentConfigRepository", config);
            context.getBeanFactory().registerSingleton("skillMetadataRepository", metadata);
            RecordingExecutor executor = new RecordingExecutor();
            context.getBeanFactory().registerSingleton("skillExecutor", executor);
            context.registerBeanDefinition("skillCatalogService", new RootBeanDefinition(SkillCatalogService.class));
            context.registerBeanDefinition("skillExecutorRegistry", new RootBeanDefinition(SkillExecutorRegistry.class));
            context.refresh();
            SkillExecutorRegistry registry = context.getBean(SkillExecutorRegistry.class);
            check(registry.execute("banner", Collections.emptyMap(), AgentContext.builder().withUsername("bob").build()).success()
                    && executor.calls == 1, "Spring wires the catalog and existing executor list without a dependency cycle");
        } finally { context.close(); singleton.set(null, previous); }
    }

    static EnhancedSkill skill(String id, String description) {
        EnhancedSkill skill = new EnhancedSkill(); skill.setId(id); skill.setName(id); skill.setDescription(description); return skill;
    }
    static User user(String name, int type) { User user = new User(); user.setName(name); user.setType(type); return user; }
    static SkillMetadata meta(String id, String owner, String visibility) {
        return SkillMetadata.builder().skillId(id).creatorId(owner).visibility(visibility).build();
    }
    private static void register(EnhancedSkillManager manager, MemoryMetadata metadata, String id, String owner, String visibility) {
        manager.registerSkill(skill(id, id)); metadata.rows.put(id, meta(id, owner, visibility));
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); checks++; }
    private static void expect(int status, Runnable action) {
        try { action.run(); throw new AssertionError("Expected " + status); }
        catch (SkillCatalogService.AccessError denied) { check(denied.status.value() == status, "status " + status); }
    }
    private static String error(Runnable action) {
        try { action.run(); throw new AssertionError("Expected error"); } catch (SkillCatalogService.AccessError denied) { return denied.getMessage(); }
    }
    private static void expectRuntime(Runnable action) {
        try { action.run(); throw new AssertionError("Expected failure"); } catch (RuntimeException expected) { checks++; }
    }

    static class MemoryConfig implements AgentConfigRepository {
        final Map<String, String> values = new LinkedHashMap<>();
        boolean dropWrite, readFailure;
        public int insert(AgentConfigEntity row) { return update(row.getScope(), row.getConfigKey(), row.getConfigValue()); }
        public int update(String scope, String key, String value) { if (!dropWrite) values.put(scope + "/" + key, value); return 0; }
        public AgentConfigEntity selectByKey(String scope, String key) {
            if (readFailure) throw new IllegalStateException("PRIVATE_STORAGE_ERROR");
            String value = values.get(scope + "/" + key); return value == null ? null : new AgentConfigEntity(scope, key, value);
        }
        public List<AgentConfigEntity> selectByScope(String scope) { return Collections.emptyList(); }
    }
    static class MemoryMetadata implements SkillMetadataRepository {
        final Map<String, SkillMetadata> rows = new LinkedHashMap<>();
        boolean readFailure;
        public int insert(SkillMetadata value) { rows.put(value.getSkillId(), value); return 1; }
        public int updateById(SkillMetadata value) { return insert(value); }
        public SkillMetadata findBySkillId(String id) { if (readFailure) throw new IllegalStateException("PRIVATE_METADATA_ERROR"); return rows.get(id); }
        public List<SkillMetadata> findByCreatorId(String owner) { return Collections.emptyList(); }
        public List<SkillMetadata> findAll() { return new ArrayList<>(rows.values()); }
        public int deleteBySkillId(String id) { rows.remove(id); return 1; }
    }
    private static class RecordingExecutor implements SkillExecutor {
        int calls, probes; boolean cancel; AgentContext context;
        public int getOrder() { return 100; }
        public boolean canHandle(String id) { probes++; return true; }
        public SkillExecutionResult execute(String id, Map<String, String> params, AgentContext context) {
            if (cancel) throw new CancellationException("cancelled");
            calls++; this.context = context; return SkillExecutionResult.ok("executed");
        }
    }
}
