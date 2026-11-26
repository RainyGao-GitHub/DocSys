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
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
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
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

/** Real files and ZIP parsing, fake metadata and executor. No shell or model is invoked. */
public class TestSkillInstallService {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("docsys-skill-install-test-");
        try {
            testPromptAndIdentity(base.resolve("prompt"));
            testPackages(base.resolve("packages"));
            testFailures(base.resolve("failures"));
            System.out.println("TestSkillInstallService: " + checks + " checks passed");
        } finally {
            try (Stream<Path> paths = Files.walk(base)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    private static void testPromptAndIdentity(Path base) throws Exception {
        Fixture f = new Fixture(base);
        String manifest = manifest("Draft helper", null);
        JSONObject first = f.service.install(user("alice", 0), "SKILL.md", input(manifest));
        String aliceId = first.getString("id");
        Path target = f.root.resolve(aliceId);
        check(aliceId.startsWith("skill-") && Files.isRegularFile(target.resolve("skill.md"))
                && Files.isRegularFile(target.resolve("agent.md")), "new private prompt has a generated ID and normalized execution manifests");
        SkillMetadata stored = f.metadata.rows.get(aliceId);
        check("alice".equals(stored.getCreatorId()) && "PRIVATE".equals(stored.getVisibility())
                && stored.getTenantId() == null && Boolean.FALSE.equals(stored.getIsAdminSkill())
                && target.toRealPath().toString().equals(stored.getFilePath()), "metadata authority and target path come only from the server");
        check("prompt".equals(first.getString("kind")) && "absolute".equals(first.getString("risk")), "missing risk retains the fail-closed default");
        JSONObject second = f.service.install(user("bob", 0), "SKILL.md", input(manifest));
        JSONObject third = f.service.install(user("alice", 0), "SKILL.md", input(manifest));
        check(!aliceId.equals(second.getString("id")) && !aliceId.equals(third.getString("id")), "same-name uploads from any user never overwrite an existing target");
        check(manifest.equals(new String(Files.readAllBytes(target.resolve("skill.md")), StandardCharsets.UTF_8)), "prior installation remains byte-for-byte unchanged");
        SkillCatalogService catalog = new SkillCatalogService(f.config, f.metadata, f.manager);
        check(catalog.search(user("alice", 0), "Draft helper", 0, 20).getIntValue("total") == 2
                && catalog.search(user("bob", 0), "Draft helper", 0, 20).getIntValue("total") == 1,
                "new installations appear only in the creator's catalog");
        expectCatalog(404, () -> catalog.metadata(user("bob", 2), aliceId));
        int[] effects = {0};
        SkillExecutor executor = new SkillExecutor() {
            public int getOrder() { return 200; }
            public boolean canHandle(String id) { return Files.isRegularFile(f.root.resolve(id).resolve("skill.md")); }
            public SkillExecutionResult execute(String id, Map<String, String> params, AgentContext context) { effects[0]++; return SkillExecutionResult.ok("prompt available"); }
        };
        SkillExecutorRegistry registry = new SkillExecutorRegistry(Collections.singletonList(executor), catalog);
        check(registry.execute(aliceId, Collections.emptyMap(), AgentContext.builder().withUsername("alice").build()).success(),
                "the same catalog authorization allows owner dispatch after installation");
        check(!registry.execute(aliceId, Collections.emptyMap(), AgentContext.builder().withUsername("bob").withUserId("alice").build()).success()
                && effects[0] == 1, "private execution cannot be reached using a forged userId");
        catalog.setEnabled(user("alice", 0), aliceId, false);
        check(catalog.search(user("alice", 0), "Draft helper", 0, 20).getIntValue("total") == 1
                && !registry.execute(aliceId, Collections.emptyMap(), AgentContext.builder().withUsername("alice").build()).success()
                && effects[0] == 1, "installed prompt enable state agrees between search and dispatch");
        expect(401, () -> f.service.install(null, "skill.md", input(manifest)));
        expect(409, () -> f.service.install(user("alice", 2), "skill.md", input(manifest("banner", null))));
        expect(400, () -> f.service.install(user("alice", 0), "skill.md", input(manifest.replace("description:", "visibility: PUBLIC\ndescription:"))));
        expect(400, () -> f.service.install(user("alice", 2), "skill.md", input(manifest.replace("description:", "tenantId: attacker\ndescription:"))));
        expect(400, () -> f.service.install(user("alice", 2), "skill.md", input("missing frontmatter")));
        noStaging(base);
    }

    private static void testPackages(Path base) throws Exception {
        Fixture f = new Fixture(base);
        Map<String, byte[]> prompt = new LinkedHashMap<>();
        prompt.put("package/SKILL.md", bytes(manifest("Prompt package", "safe")));
        prompt.put("package/AGENT.md", bytes("Explain the input without running commands."));
        prompt.put("package/references/guide.md", bytes("A harmless reference."));
        JSONObject installed = f.service.install(user("alice", 0), "bundle.zip", new ByteArrayInputStream(zip(prompt, null)));
        Path target = f.root.resolve(installed.getString("id"));
        check(Files.isRegularFile(target.resolve("references/guide.md")) && Files.isRegularFile(target.resolve("agent.md"))
                && "prompt".equals(installed.getString("kind")), "wrapped uppercase Markdown package installs and retains references");
        check("Explain the input without running commands.".equals(new String(Files.readAllBytes(target.resolve("agent.md")), StandardCharsets.UTF_8)),
                "existing agent guidance is retained during normalization");
        Map<String, byte[]> scripted = new LinkedHashMap<>();
        scripted.put("package/SKILL.md", bytes(manifest("Script package", "absolute") + "\n## CLI Command\npython3 __main__.py\n"));
        scripted.put("package/__main__.py", bytes("raise AssertionError('INSTALL_MUST_NOT_EXECUTE')"));
        scripted.put("package/references/data.json", bytes("{\"asset\":true}"));
        byte[] archive = zip(scripted, null);
        expect(403, () -> f.service.install(user("alice", 0), "script.zip", new ByteArrayInputStream(archive)));
        JSONObject admin = f.service.install(user("root", 2), "script.zip", new ByteArrayInputStream(archive));
        check("script".equals(admin.getString("kind")) && "absolute".equals(admin.getString("risk"))
                && Files.isRegularFile(f.root.resolve(admin.getString("id")).resolve("__main__.py")),
                "administrator assets are retained without executing Python or CLI");
        check(Boolean.TRUE.equals(f.metadata.rows.get(admin.getString("id")).getIsAdminSkill()), "admin provenance comes from DocSys user type");
        scripted.put("package/SKILL.md", bytes(manifest("Low risk script", "safe")));
        byte[] lowRisk = zip(scripted, null);
        expect(400, () -> f.service.install(user("root", 1), "script.zip", new ByteArrayInputStream(lowRisk)));
        String cli = manifest("CLI prompt", null) + "\n### CLI Command\necho text\n";
        expect(403, () -> f.service.install(user("alice", 0), "skill.md", input(cli)));
        expect(403, () -> f.service.install(user("alice", 0), "skill.md", input(cli.replace("CLI Command", "CLI Commands"))));
        for (String path : Arrays.asList("../escape.md", "/absolute.md", "package/../../escape.md", "package\\escape.py", "C:/escape.py")) {
            Map<String, byte[]> bad = new LinkedHashMap<>(prompt); bad.put(path, bytes("not allowed"));
            byte[] data = zip(bad, null);
            expect(400, () -> f.service.install(user("root", 2), "bad.zip", new ByteArrayInputStream(data)));
        }
        Map<String, byte[]> linked = new LinkedHashMap<>(prompt); linked.put("package/link", bytes("/etc/passwd"));
        byte[] symlink = zip(linked, "package/link");
        expect(400, () -> f.service.install(user("root", 2), "link.zip", new ByteArrayInputStream(symlink)));
        Map<String, byte[]> duplicate = new LinkedHashMap<>(prompt); duplicate.put("package/skill.md", bytes(manifest("Duplicate", null)));
        byte[] duplicated = zip(duplicate, null);
        expect(400, () -> f.service.install(user("root", 2), "duplicate.zip", new ByteArrayInputStream(duplicated)));
        Map<String, byte[]> outside = new LinkedHashMap<>(prompt); outside.put("outside.md", bytes("ignored asset"));
        byte[] extra = zip(outside, null);
        expect(400, () -> f.service.install(user("root", 2), "outside.zip", new ByteArrayInputStream(extra)));
        Map<String, byte[]> tooMany = new LinkedHashMap<>();
        tooMany.put("skill.md", bytes(manifest("Many", null)));
        for (int i = 0; i < SkillInstallService.MAX_ENTRIES; i++) tooMany.put("ref-" + i + ".md", bytes("x"));
        byte[] crowded = zip(tooMany, null);
        expect(400, () -> f.service.install(user("root", 2), "crowded.zip", new ByteArrayInputStream(crowded)));
        Map<String, byte[]> bomb = new LinkedHashMap<>();
        bomb.put("skill.md", bytes(manifest("Expanded", "absolute")));
        bomb.put("data.bin", new byte[(int) SkillInstallService.MAX_EXPANDED_BYTES + 1]);
        byte[] expanded = zip(bomb, null);
        expect(400, () -> f.service.install(user("root", 2), "large.zip", new ByteArrayInputStream(expanded)));
        byte[] oversized = new byte[(int) SkillInstallService.MAX_MARKDOWN_BYTES + 1];
        expect(400, () -> f.service.install(user("alice", 0), "large.md", new ByteArrayInputStream(oversized)));
        byte[] tooLargeUpload = new byte[(int) SkillInstallService.MAX_UPLOAD_BYTES + 1];
        expect(400, () -> f.service.install(user("root", 2), "large.zip", new ByteArrayInputStream(tooLargeUpload)));
        check(!Files.exists(base.resolve("escape.md")), "rejected archives cannot escape staging");
        noStaging(base);
    }

    private static void testFailures(Path base) throws Exception {
        Fixture f = new Fixture(base);
        for (int mode : new int[] {1, 2, 3}) {
            f.metadata.failureMode = mode;
            expect(500, () -> f.service.install(user("alice", 0), "skill.md", input(manifest("Failure", null))));
            check(f.metadata.rows.isEmpty(), "unconfirmed metadata is removed after a failed new installation");
            try (Stream<Path> paths = Files.list(f.root)) { check(paths.noneMatch(p -> p.getFileName().toString().startsWith("skill-")), "failed install leaves no executable target"); }
            noStaging(base);
        }
        f.metadata.failureMode = 0;
        JSONObject recovered = f.service.install(user("alice", 0), "skill.md", input(manifest("Recovered", null)));
        check(f.metadata.rows.containsKey(recovered.getString("id")), "subsequent successful install is independently persisted");
        String duplicateRisk = manifest("Risk mismatch", "absolute").replace("---\n\n", "  risk: safe\n---\n\n");
        expect(400, () -> f.service.install(user("root", 2), "skill.md", input(duplicateRisk)));
    }

    private static String manifest(String name, String risk) {
        return "---\nname: " + name + "\ndescription: A private instruction skill\ncategory: general\nversion: 1.0.0\n"
                + (risk == null ? "" : "risk: " + risk + "\n") + "---\n\n## Execution Flow\nSummarize the user's supplied material.\n";
    }
    private static byte[] zip(Map<String, byte[]> entries, String symlink) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> item : entries.entrySet()) {
                ZipArchiveEntry entry = new ZipArchiveEntry(item.getKey());
                if (item.getKey().equals(symlink)) entry.setUnixMode(0120777);
                zip.putArchiveEntry(entry); zip.write(item.getValue()); zip.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }
    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static InputStream input(String text) { return new ByteArrayInputStream(bytes(text)); }
    private static User user(String name, int type) { User user = new User(); user.setName(name); user.setType(type); return user; }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    private static void expect(int status, Runnable action) {
        try { action.run(); throw new AssertionError("Expected HTTP " + status); }
        catch (SkillInstallService.InstallError failure) { check(failure.status.value() == status, "expected " + status + " got " + failure.status); }
    }
    private static void expectCatalog(int status, Runnable action) {
        try { action.run(); throw new AssertionError("Expected catalog denial"); }
        catch (SkillCatalogService.AccessError failure) { check(failure.status.value() == status, "catalog denied another owner"); }
    }
    private static void noStaging(Path root) throws Exception {
        try (Stream<Path> paths = Files.list(root)) { check(paths.noneMatch(p -> p.getFileName().toString().startsWith(".skill-install-")), "staging is cleaned after the request"); }
    }

    private static class Fixture {
        final Path root;
        final MemoryMetadata metadata = new MemoryMetadata();
        final MemoryConfig config = new MemoryConfig();
        final EnhancedSkillManager manager;
        final SkillInstallService service;
        Fixture(Path base) throws Exception {
            Files.createDirectories(base); root = base.resolve("configured-store");
            manager = new EnhancedSkillManager(root, root.resolve("data/skills"));
            service = new SkillInstallService(metadata, root, manager);
        }
    }
    private static class MemoryMetadata implements SkillMetadataRepository {
        final Map<String, SkillMetadata> rows = new LinkedHashMap<>();
        int failureMode;
        public int insert(SkillMetadata metadata) {
            if (failureMode == 1) throw new IllegalStateException("PRIVATE_DATABASE_ERROR");
            if (failureMode != 2) rows.put(metadata.getSkillId(), metadata);
            if (failureMode == 3) throw new IllegalStateException("write completed but response failed");
            return 0;
        }
        public int updateById(SkillMetadata metadata) { throw new AssertionError("new-only installer must not update existing metadata"); }
        public SkillMetadata findBySkillId(String id) { return rows.get(id); }
        public List<SkillMetadata> findByCreatorId(String owner) { return Collections.emptyList(); }
        public List<SkillMetadata> findAll() { return new ArrayList<>(rows.values()); }
        public int deleteBySkillId(String id) { rows.remove(id); return 1; }
    }
    private static class MemoryConfig implements AgentConfigRepository {
        final Map<String, String> values = new LinkedHashMap<>();
        public int insert(AgentConfigEntity row) { return update(row.getScope(), row.getConfigKey(), row.getConfigValue()); }
        public int update(String scope, String key, String value) { values.put(scope + "/" + key, value); return 1; }
        public AgentConfigEntity selectByKey(String scope, String key) {
            String value = values.get(scope + "/" + key); return value == null ? null : new AgentConfigEntity(scope, key, value);
        }
        public List<AgentConfigEntity> selectByScope(String scope) { return Collections.emptyList(); }
    }
}
