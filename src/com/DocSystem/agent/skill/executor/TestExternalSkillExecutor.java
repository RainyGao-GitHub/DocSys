package com.DocSystem.agent.skill.executor;

import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.learning.entity.SkillMetadata;
import com.DocSystem.agent.learning.service.SkillMetadataService;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.run.RunCancellation;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Real local Python/CLI execution and stateless guidance tests; no external HTTP or database. */
public class TestExternalSkillExecutor {
    private static int passed;
    private static final List<Path> created = new ArrayList<>();
    private static Path root;
    private static final String GUIDANCE = "# Local test skill\nProvide a review of the supplied request.\n";

    public static void main(String[] args) throws Exception {
        root = Paths.get(com.DocSystem.common.Path.getAgentSkillStorePath(com.DocSystem.common.BaseFunction.OSType));
        Files.createDirectories(root);
        try {
            testDirectoriesAndPythonPayload();
            testSingleStrategy();
            testConcurrentOutput();
            testOutputLimit();
            testTimeout(false);
            testTimeout(true);
            testBlockedStdin();
            testCancellation(false);
            testCancellation(true);
            testGuidanceIsolation();
        } finally {
            for (Path directory : created) {
                if (!Files.exists(directory)) continue;
                try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
                    for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
                }
            }
        }
        System.out.println("TestExternalSkillExecutor: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static Path skill(String definitionName, String definition) throws IOException {
        Path directory = Files.createDirectory(root.resolve("test-external-" + UUID.randomUUID()));
        created.add(directory);
        write(directory.resolve(definitionName), definition);
        return directory;
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static ExternalSkillExecutor executor(int timeout, LLMService llm) {
        return new ExternalSkillExecutor("ignored-fallback-directory", timeout, llm, new SkillScriptParser(), null);
    }

    private static AgentContext context(String user, ResolvedLlmConfig model) {
        AgentContext result = AgentContext.builder().withUserId(user).withUsername(user).withSessionId(user + "-session").build();
        if (model != null) result.setAttribute("resolvedLlm", model);
        return result;
    }

    private static SkillExecutionResult execute(ExternalSkillExecutor executor, Path directory, Map<String, String> params) {
        return executor.execute(directory.getFileName().toString(), params, context("alice", null));
    }

    private static void testDirectoriesAndPythonPayload() throws Exception {
        for (String definition : Arrays.asList("SKILL.md", "skill.md")) {
            Path directory = skill(definition, GUIDANCE);
            write(directory.resolve("scripts/__main__.py"), "import sys,json,os\n"
                    + "value=json.load(sys.stdin)\n"
                    + "print(json.dumps({'success':True,'output':'ok','data':{'input':value,'cwd':os.getcwd(),'skillDir':os.environ['DOCSYS_SKILL_DIR']}}))\n");
            ExternalSkillExecutor executor = executor(5, null);
            check("configured directory and definition case discovered: " + definition, executor.canHandle(directory.getFileName().toString()));
            SkillExecutionResult result = execute(executor, directory, Collections.singletonMap("query", "hello 中文"));
            check("Python entry succeeds", result.success() && "python".equals(result.data().get("strategy")));
            JSONObject data = new JSONObject(result.data());
            check("JSON stdin preserves user parameters", "hello 中文".equals(data.getJSONObject("input").getJSONObject("params").getString("query")));
            check("working directory and DOCSYS_SKILL_DIR agree", directory.toRealPath().toString().equals(data.getString("cwd"))
                    && directory.toRealPath().toString().equals(data.getString("skillDir")));
            check("process context is request scoped", "alice".equals(data.getJSONObject("input").getJSONObject("context").getString("username")));
            check("exit code is available", Integer.valueOf(0).equals(result.data().get("exitCode")));
        }
        Path nested = skill("SKILL.md", GUIDANCE);
        Path actual = Files.createDirectories(nested.resolve("nested-package"));
        write(actual.resolve("SKILL.md"), GUIDANCE);
        write(actual.resolve("__main__.py"), "print('nested')\n");
        SkillMetadataService metadata = new SkillMetadataService() {
            @Override public SkillMetadata getMetadata(String id) {
                return SkillMetadata.builder().skillId(id).creatorId("alice").visibility("PRIVATE").filePath(actual.toString()).build();
            }
        };
        ExternalSkillExecutor executor = new ExternalSkillExecutor("ignored", 5, null, null, metadata);
        check("metadata entry under configured root is used consistently", executor.canHandle("nested-id")
                && executor.execute("nested-id", Collections.emptyMap(), context("alice", null)).output().contains("nested"));
        check("metadata owner restriction is retained", !executor.execute("nested-id", Collections.emptyMap(), context("bob", null)).success());
        check("path outside configured root is not executable", !executor(5, null).canHandle("../outside-skill"));
    }

    private static void testSingleStrategy() throws Exception {
        CountingLlm llm = new CountingLlm();
        for (String script : Arrays.asList(
                "import json\nprint(json.dumps({'success':False,'error':'explicit rejection'}))\n",
                "import sys,json\nprint(json.dumps({'success':True,'output':'not success'}))\nsys.exit(7)\n",
                "this is invalid python !!!\n")) {
            Path directory = skill("SKILL.md", "# Skill\n## CLI Command\nprintf fallback > fallback-ran\n");
            write(directory.resolve("agent.md"), "Never run another action after failure.");
            write(directory.resolve("__main__.py"), script);
            SkillExecutionResult result = execute(executor(5, llm), directory, Collections.emptyMap());
            check("selected Python failure is returned", !result.success() && "python".equals(result.data().get("strategy")));
            check("Python failure never executes CLI or LLM fallback", !Files.exists(directory.resolve("fallback-ran")) && llm.calls.get() == 0);
            if (script.contains("explicit rejection")) check("success=false and exit zero stays failure", "explicit rejection".equals(result.error())
                    && Integer.valueOf(0).equals(result.data().get("exitCode")));
        }
        Path cli = skill("SKILL.md", "# Skill\n## CLI Command\nprintf one >> attempts; printf cli-failure >&2; exit 9\n");
        write(cli.resolve("agent.md"), "Guidance is not a retry strategy.");
        SkillExecutionResult failed = execute(executor(5, llm), cli, Collections.emptyMap());
        check("CLI failure returns stderr and exit code", !failed.success() && "cli".equals(failed.data().get("strategy"))
                && "cli-failure".equals(failed.error()) && Integer.valueOf(9).equals(failed.data().get("exitCode")));
        check("CLI is executed exactly once", "one".equals(new String(Files.readAllBytes(cli.resolve("attempts")), StandardCharsets.UTF_8)) && llm.calls.get() == 0);
        Path emptyCli = skill("SKILL.md", "# Skill\n## CLI Command\n");
        SkillExecutionResult invalid = execute(executor(5, llm), emptyCli, Collections.emptyMap());
        check("empty declared CLI entry does not fall through to guidance", !invalid.success() && "cli".equals(invalid.data().get("strategy")) && llm.calls.get() == 0);
    }

    private static void testConcurrentOutput() throws Exception {
        for (boolean cli : new boolean[]{false, true}) {
            Path directory = skill("SKILL.md", cli ? "# Skill\n## CLI Command\npython3 action.py\n" : GUIDANCE);
            write(directory.resolve(cli ? "action.py" : "__main__.py"), "import sys,json\n"
                    + "sys.stderr.write('e'*524288);sys.stderr.flush()\n"
                    + "sys.stdout.write(" + (cli ? "'o'*524288" : "json.dumps({'success':True,'output':'o'*524288})") + ");sys.stdout.flush()\n");
            long start = System.nanoTime();
            SkillExecutionResult result = execute(executor(5, null), directory, Collections.emptyMap());
            check("stderr larger than pipe capacity cannot deadlock stdout: cli=" + cli, result.success() && result.output().length() == 524288);
            check("concurrent output finishes within deadline", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 5);
        }
    }

    private static void testOutputLimit() throws Exception {
        for (boolean cli : new boolean[]{false, true}) {
            for (String stream : Arrays.asList("stdout", "stderr")) {
                Path directory = skill("SKILL.md", "# Skill\n## CLI Command\n"
                        + (cli ? "python3 excessive.py; printf forbidden > fallback-ran\n" : "printf forbidden > fallback-ran\n"));
                write(directory.resolve(cli ? "excessive.py" : "__main__.py"), "import sys,time\nsys." + stream
                        + ".write('x'*" + (ExternalSkillExecutor.MAX_OUTPUT_BYTES + 4096) + ");sys." + stream + ".flush()\ntime.sleep(10)\n");
                SkillExecutionResult result = execute(executor(5, null), directory, Collections.emptyMap());
                check(stream + " limit returns explicit error: cli=" + cli, !result.success() && Boolean.TRUE.equals(result.data().get("outputLimitExceeded"))
                        && result.error().contains("1 MiB"));
                check("output cap failure does not launch another action", !Files.exists(directory.resolve("fallback-ran")));
            }
        }
    }

    private static void testTimeout(boolean cli) throws Exception {
        Path directory = skill("SKILL.md", cli ? "# Skill\n## CLI Command\npython3 slow.py; printf unexpected > shell-after\n" : GUIDANCE);
        write(directory.resolve(cli ? "slow.py" : "__main__.py"), "import os,time\nopen('pid','w').write(str(os.getpid()))\ntime.sleep(10)\nopen('late-side-effect','w').write('bad')\n");
        long start = System.nanoTime();
        SkillExecutionResult result = execute(executor(1, null), directory, Collections.emptyMap());
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        check("real timeout returns an error: cli=" + cli, !result.success() && Boolean.TRUE.equals(result.data().get("timedOut")));
        check("timeout applies while output is blocked", elapsed >= 800 && elapsed < 3000);
        check("timed out process is released", dead(directory.resolve("pid")));
        check("timed out script has no later side effect", !Files.exists(directory.resolve("late-side-effect")));
        check("timeout prevents subsequent shell commands", !Files.exists(directory.resolve("shell-after")));
    }

    private static void testBlockedStdin() throws Exception {
        Path directory = skill("SKILL.md", GUIDANCE);
        write(directory.resolve("__main__.py"), "import os,time\nopen('pid','w').write(str(os.getpid()))\ntime.sleep(10)\n");
        char[] content = new char[512 * 1024];
        Arrays.fill(content, 'q');
        long start = System.nanoTime();
        SkillExecutionResult result = execute(executor(1, null), directory, Collections.singletonMap("query", new String(content)));
        check("blocked stdin shares process timeout", !result.success() && Boolean.TRUE.equals(result.data().get("timedOut"))
                && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3000);
        check("process blocked before reading stdin is released", dead(directory.resolve("pid")));
    }

    private static void testCancellation(boolean cli) throws Exception {
        Path directory = skill("SKILL.md", cli ? "# Skill\n## CLI Command\npython3 slow.py; printf unexpected > shell-after\n" : GUIDANCE);
        write(directory.resolve(cli ? "slow.py" : "__main__.py"), "import os,time\nopen('pid','w').write(str(os.getpid()))\ntime.sleep(10)\n");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        RunCancellation cancellation = new RunCancellation();
        try {
            Future<SkillExecutionResult> result = worker.submit(() -> {
                cancellation.bind();
                try { return execute(executor(30, null), directory, Collections.emptyMap()); }
                finally { cancellation.unbind(); }
            });
            awaitFile(directory.resolve("pid"));
            long start = System.nanoTime();
            cancellation.cancel();
            try {
                result.get(2, TimeUnit.SECONDS);
                throw new AssertionError("Cancellation was returned as a normal result");
            } catch (ExecutionException failure) {
                check("cancellation reaches caller: cli=" + cli, failure.getCause() instanceof CancellationException);
            }
            check("cancel releases process promptly", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000 && dead(directory.resolve("pid")));
            check("cancellation prevents subsequent shell commands", !Files.exists(directory.resolve("shell-after")));
            check("worker context is cleared", worker.submit(() -> RunCancellation.current() == null).get(2, TimeUnit.SECONDS));
        } finally {
            cancellation.cancel();
            worker.shutdownNow();
        }
        RunCancellation pre = new RunCancellation();
        pre.cancel();
        pre.bind();
        try {
            try {
                execute(executor(1, null), directory, Collections.emptyMap());
                throw new AssertionError("Pre-cancel started a process");
            } catch (CancellationException expected) { check("pre-cancel is checked before entry selection", true); }
        } finally { pre.unbind(); }
    }

    private static void testGuidanceIsolation() throws Exception {
        Path directory = skill("SKILL.md", GUIDANCE);
        write(directory.resolve("agent.md"), "Keep the answer grounded in the user's supplied data.");
        CountingLlm llm = new CountingLlm();
        ExternalSkillExecutor executor = executor(5, llm);
        ResolvedLlmConfig aliceModel = new ResolvedLlmConfig("http://alice.invalid/v1", "alice-model", "alice-key", "Alice");
        ResolvedLlmConfig bobModel = new ResolvedLlmConfig("http://bob.invalid/v1", "bob-model", "bob-key", "Bob");
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<SkillExecutionResult> alice = workers.submit(() -> executor.execute(directory.getFileName().toString(),
                    Collections.singletonMap("query", "ALICE_PRIVATE_PROMPT"), context("alice", aliceModel)));
            Future<SkillExecutionResult> bob = workers.submit(() -> executor.execute(directory.getFileName().toString(),
                    Collections.singletonMap("query", "BOB_PRIVATE_PROMPT"), context("bob", bobModel)));
            for (SkillExecutionResult result : Arrays.asList(alice.get(5, TimeUnit.SECONDS), bob.get(5, TimeUnit.SECONDS))) {
                check("guidance is explicitly labelled as not executed", result.success() && result.output().startsWith("技能指导（未执行操作）")
                        && Boolean.TRUE.equals(result.data().get("guidanceOnly")) && Boolean.FALSE.equals(result.data().get("executed")));
            }
        } finally { workers.shutdownNow(); }
        check("both users used stateless LLM entry", llm.calls.get() == 2 && llm.messages.size() == 2);
        for (int i = 0; i < llm.messages.size(); i++) {
            List<Map<String, ?>> messages = llm.messages.get(i);
            ResolvedLlmConfig selected = llm.models.get(i);
            check("system and user roles are separate", messages.size() == 2 && "system".equals(messages.get(0).get("role")) && "user".equals(messages.get(1).get("role")));
            String system = String.valueOf(messages.get(0).get("content"));
            String user = String.valueOf(messages.get(1).get("content"));
            check("system does not contain user params or session credentials", !system.contains("PRIVATE_PROMPT") && !system.contains("-session") && !system.contains("-key"));
            check("guidance cannot pretend to execute side effects", system.contains("guidance only") && system.contains("cannot execute tools or scripts")
                    && system.contains("do not invent tools"));
            check("per-user prompt and selected model stay together", selected == aliceModel ? user.contains("ALICE_PRIVATE_PROMPT") && !user.contains("BOB_PRIVATE_PROMPT")
                    : selected == bobModel && user.contains("BOB_PRIVATE_PROMPT") && !user.contains("ALICE_PRIVATE_PROMPT"));
        }
        int before = llm.calls.get();
        SkillExecutionResult missing = executor.execute(directory.getFileName().toString(), Collections.emptyMap(), context("alice", null));
        check("missing selected model is an explicit failure", !missing.success() && missing.error().contains("No model selected") && llm.calls.get() == before);
        Path onlyDefinition = skill("skill.md", GUIDANCE);
        SkillExecutionResult promptOnly = executor.execute(onlyDefinition.getFileName().toString(), Collections.singletonMap("q", "one"), context("alice", aliceModel));
        check("definition-only private prompt skill returns guidance", promptOnly.success() && Boolean.TRUE.equals(promptOnly.data().get("guidanceOnly")));
        AtomicInteger failures = new AtomicInteger();
        LLMService failing = new LLMService() {
            @Override public String chat(List<? extends Map<String, ?>> messages, ResolvedLlmConfig model) throws IOException {
                failures.incrementAndGet();
                throw new IOException("model unavailable");
            }
        };
        SkillExecutionResult failure = executor(5, failing).execute(directory.getFileName().toString(), Collections.emptyMap(), context("alice", aliceModel));
        check("guidance error is a single explicit failure", !failure.success() && "llm".equals(failure.data().get("strategy"))
                && failure.error().contains("model unavailable") && failures.get() == 1);
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while ((!Files.isRegularFile(file) || Files.size(file) == 0) && System.nanoTime() < deadline) Thread.sleep(10);
        if (!Files.isRegularFile(file) || Files.size(file) == 0) throw new AssertionError("Child did not start");
    }

    private static boolean dead(Path pidFile) throws Exception {
        awaitFile(pidFile);
        String pid = new String(Files.readAllBytes(pidFile), StandardCharsets.UTF_8).trim();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        do {
            Process check = new ProcessBuilder("/bin/kill", "-0", pid).redirectErrorStream(true).start();
            if (!check.waitFor(1, TimeUnit.SECONDS)) { check.destroyForcibly(); throw new AssertionError("Process status check timed out"); }
            if (check.exitValue() != 0) return true;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        return false;
    }

    private static final class CountingLlm extends LLMService {
        final AtomicInteger calls = new AtomicInteger();
        final List<List<Map<String, ?>>> messages = new ArrayList<>();
        final List<ResolvedLlmConfig> models = new ArrayList<>();

        @Override public synchronized String chat(List<? extends Map<String, ?>> input, ResolvedLlmConfig model) {
            calls.incrementAndGet();
            messages.add(new ArrayList<>(input));
            models.add(model);
            return "Review the supplied data; no action has been executed.";
        }
        @Override public String chat(String message, String session) { throw new AssertionError("Stateful skill history is forbidden"); }
    }
}
