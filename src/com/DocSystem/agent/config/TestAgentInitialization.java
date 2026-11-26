package com.DocSystem.agent.config;

import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.sqlite.SQLiteDataSource;

/** Real temporary SQLite and skill files; fake config dependencies never reach a model or live database. */
public class TestAgentInitialization {
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            Path environment = Files.createTempDirectory("docsys-initialization-");
            Files.createDirectories(environment.resolve("logs"));
            Path resources = Files.createDirectories(environment.resolve("webapps/DocSystem/WEB-INF/classes"));
            Files.write(resources.resolve("docSysConfig.properties"),
                    ("MxsDocDataRoot=" + environment.resolve("data") + "/\nAgentSkillStorePath="
                    + environment.resolve("skill-store") + "/\nredisEn=0\n").getBytes(StandardCharsets.UTF_8));
            Files.createDirectories(environment.resolve("webapps/docSys.ini"));
            Files.write(environment.resolve("webapps/docSys.ini/docSysConfig.properties"), "llmConfig=\n".getBytes(StandardCharsets.UTF_8));
            String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
            URL[] urls = new URL[entries.length];
            for (int i = 0; i < entries.length; i++) urls[i] = new File(entries[i]).toURI().toURL();
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            String previousDirectory = System.getProperty("user.dir");
            try (URLClassLoader isolated = new URLClassLoader(urls, null) {
                @Override public URL getResource(String name) {
                    try { return "/".equals(name) ? resources.toUri().toURL() : super.getResource(name); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                }
            }) {
                System.setProperty("user.dir", environment.toString());
                Thread.currentThread().setContextClassLoader(isolated);
                isolated.loadClass(TestAgentInitialization.class.getName()).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[]{environment.toString()});
            } finally {
                System.setProperty("user.dir", previousDirectory);
                Thread.currentThread().setContextClassLoader(previous);
                try (Stream<Path> files = Files.walk(environment)) {
                    for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
                }
            }
            return;
        }
        Path environment = new File(args[0]).toPath();
        MockServletContext servlet = new MockServletContext() {
            @Override public String getRealPath(String path) { return environment.resolve("webapps/DocSystem").toString() + "/"; }
        };
        StaticWebApplicationContext context = new StaticWebApplicationContext();
        context.setServletContext(servlet);
        ContextLoader loader = new ContextLoader(context);
        loader.initWebApplicationContext(servlet);
        try {
            sqliteCommitAndIdempotence(environment);
            databaseFailures(environment);
            coordinatorFailures(environment);
            configStoreFailures(environment);
            defaultSkillCopies(environment);
            concurrency(environment);
        } finally { loader.closeWebApplicationContext(servlet); }
        System.out.println("TestAgentInitialization: " + checks + " passed, 0 failed");
    }

    private static void sqliteCommitAndIdempotence(Path environment) throws Exception {
        for (boolean autoCommit : new boolean[]{true, false}) {
            Database db = new Database(environment.resolve("commit-" + autoCommit + ".db"));
            db.autoCommit = autoCommit;
            DatabaseInitializer initializer = initializer(db);
            initializer.init();
            check(db.commits == 1 && db.rollbacks == 0, "SQLite initializes in one committed transaction: " + autoCommit);
            check(tables(db).containsAll(requiredTables()), "all required tables are visible from a new connection");
            try (Connection connection = db.sqlite.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO agent_config(scope,config_key,config_value) VALUES('global','keep','original')");
                statement.executeUpdate("DROP INDEX agent_sessions_idx_username");
            }
            int ddl = db.tableStatements;
            initializer.init();
            check(db.tableStatements == ddl, "existing tables are not recreated");
            check(exists(db, "index", "agent_sessions_idx_username"), "retry repairs a missing SQLite index without a missing table");
            try (Connection connection = db.sqlite.getConnection(); Statement statement = connection.createStatement();
                 ResultSet values = statement.executeQuery("SELECT config_value FROM agent_config WHERE config_key='keep'")) {
                check(values.next() && "original".equals(values.getString(1)), "initialization preserves existing business rows");
            }
            try (Connection connection = db.sqlite.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP TABLE user_experiences");
            }
            initializer.init();
            check(tables(db).containsAll(requiredTables()), "missing table is repaired on a later initialization");
        }
    }

    private static void databaseFailures(Path environment) throws Exception {
        for (Fault fault : new Fault[]{Fault.CONNECT, Fault.METADATA, Fault.TABLE, Fault.INDEX, Fault.COMMIT}) {
            Database db = new Database(environment.resolve("failure-" + fault + ".db"));
            db.fault = fault;
            expectFailure(initializer(db), "database fault propagates: " + fault);
            check(tables(db).isEmpty(), "failed SQLite initialization leaves no partial tables: " + fault);
            if (fault == Fault.TABLE || fault == Fault.INDEX || fault == Fault.COMMIT) {
                check(db.rollbacks == 1, "failed SQLite transaction is rolled back: " + fault);
            }
            if (fault == Fault.METADATA) check(db.tableStatements == 0, "metadata failure does not guess a different SQL dialect");
            db.fault = Fault.NONE;
            initializer(db).init();
            check(tables(db).containsAll(requiredTables()), "database initialization can retry after failure: " + fault);
        }
        Database silent = new Database(environment.resolve("silent-table.db"));
        silent.fault = Fault.SILENT_TABLE;
        expectFailure(initializer(silent), "post-DDL table verification catches a silently missing table");
        check(silent.catalogReads >= 2 && silent.rollbacks == 1 && tables(silent).isEmpty(),
                "post-DDL verification actually rechecks the catalog and rolls back");

        Database readonly = new Database(environment.resolve("readonly.db"));
        readonly.queryOnly = true;
        expectFailure(initializer(readonly), "real SQLite query-only permission rejects DDL");
        check(tables(readonly).isEmpty() && readonly.rollbacks == 1, "read-only database failure does not report initialized tables");
        expectFailure(new DatabaseInitializer(), "missing datasource is a clear initialization failure");
    }

    private static void coordinatorFailures(Path environment) throws Exception {
        AgentInitService empty = new AgentInitService();
        check(!empty.isReady() && "NOT_STARTED".equals(empty.getStatus().getString("state")), "default coordinator is not ready");
        check("DATABASE_SKILLS_CONFIG".equals(empty.getStatus().getString("readyScope"))
                && "SEPARATE_CHECK_REQUIRED".equals(empty.getStatus().getString("modelReadiness")),
                "initialization readiness explicitly excludes model health");
        empty.initAfterDocSysReady();
        failed(empty, "DATABASE_INITIALIZATION_FAILED");
        JSONObject detached = empty.getStatus();
        detached.put("ready", true);
        check(!empty.isReady(), "callers cannot mutate coordinator readiness through a snapshot");
        empty.rebuildTables();
        failed(empty, "DATABASE_INITIALIZATION_FAILED");

        Database db = new Database(environment.resolve("coordinator.db"));
        Config config = new Config();
        Sync sync = new Sync();
        Coordinator service = new Coordinator();
        inject(service, initializer(db), config, sync);
        db.fault = Fault.CONNECT;
        StringBuilder logs = new StringBuilder();
        AppenderSkeleton capture = new AppenderSkeleton() {
            @Override protected void append(LoggingEvent event) { logs.append(event.getRenderedMessage()); }
            @Override public void close() { }
            @Override public boolean requiresLayout() { return false; }
        };
        Logger logger = Logger.getLogger(AgentInitService.class);
        Level previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        logger.addAppender(capture);
        try { service.initAfterDocSysReady(); }
        finally { logger.removeAppender(capture); logger.setLevel(previous); }
        failed(service, "DATABASE_INITIALIZATION_FAILED");
        check(service.skillCalls == 0 && config.calls == 0 && sync.calls == 0, "database failure prevents dependent initialization");
        check(!logs.toString().contains("PRIVATE"), "coordinator logs never expose datasource exception details");

        db.fault = Fault.NONE;
        service.failSkills = true;
        service.initAfterDocSysReady();
        failed(service, "SKILLS_INITIALIZATION_FAILED");
        check(config.calls == 0 && sync.calls == 0, "skill failure prevents configuration success claims");
        service.failSkills = false;
        config.fail = true;
        service.initAfterDocSysReady();
        failed(service, "CONFIG_INITIALIZATION_FAILED");
        check(sync.calls == 0, "config failure prevents model sync");
        config.fail = false;
        sync.fail = true;
        service.initAfterDocSysReady();
        failed(service, "LLM_SYNC_INITIALIZATION_FAILED");
        JSONObject old = service.getStatus();
        sync.fail = false;
        service.initAfterDocSysReady();
        check(service.isReady() && "READY".equals(service.getStatus().getString("state"))
                && !service.getStatus().containsKey("reason"), "complete retry clears failure and becomes ready");
        check(!old.getBooleanValue("ready") && "FAILED".equals(old.getString("state")), "old status snapshots remain unchanged");
        int connections = db.connections;
        int syncCalls = sync.calls;
        service.initAfterDocSysReady();
        check(db.connections == connections && sync.calls == syncCalls, "only fully successful initialization is skipped later");
        db.fault = Fault.CONNECT;
        service.rebuildTables();
        failed(service, "DATABASE_INITIALIZATION_FAILED");
        check("FAILED".equals(service.getStatus().getString("database")), "rebuild failure clears stale database READY state");
        db.fault = Fault.NONE;
        service.rebuildTables();
        check(!service.isReady() && "FULL_INITIALIZATION_REQUIRED".equals(service.getStatus().getString("reason")),
                "successful table-only retry cannot erase other initialization uncertainty");
        service.initAfterDocSysReady();
        check(service.isReady(), "full retry restores readiness after a rebuild failure");
        service.rebuildTables();
        check(service.isReady(), "successful table rebuild preserves an already complete initialization");

        Coordinator unconfigured = new Coordinator();
        Config absentOverride = new Config(); absentOverride.applied = false;
        inject(unconfigured, initializer(db), absentOverride, new Sync());
        unconfigured.initAfterDocSysReady();
        check(unconfigured.isReady() && "UNCHANGED".equals(unconfigured.getStatus().getString("config")),
                "no model override retains the documented bootstrap behavior");
        check("INVOKED".equals(unconfigured.getStatus().getString("llmSync")), "legacy void sync is not mislabeled as model connectivity");
        for (String missing : new String[]{"agentLlmConfigStore", "llmConfigSyncService"}) {
            Coordinator incomplete = new Coordinator();
            inject(incomplete, initializer(db), new Config(), new Sync());
            set(incomplete, AgentInitService.class, missing, null);
            incomplete.initAfterDocSysReady();
            failed(incomplete, missing.equals("agentLlmConfigStore") ? "CONFIG_INITIALIZATION_FAILED" : "LLM_SYNC_INITIALIZATION_FAILED");
        }
    }

    private static void configStoreFailures(Path environment) throws Exception {
        Database db = new Database(environment.resolve("config-store.db"));
        ConfigRepository repository = new ConfigRepository();
        AgentLlmConfigStore store = new AgentLlmConfigStore();
        set(store, AgentLlmConfigStore.class, "initializationRepository", repository);
        Coordinator service = new Coordinator();
        Sync sync = new Sync();
        inject(service, initializer(db), store, sync);
        repository.fail = true;
        service.initAfterDocSysReady();
        failed(service, "CONFIG_INITIALIZATION_FAILED");
        check(sync.calls == 0, "real store read failure is not treated as an absent override");
        repository.fail = false;
        for (String value : new String[]{null, "", "null", "{PRIVATE_INVALID", "{}", "[null]"}) {
            repository.entry = new AgentConfigEntity("global", "llm_models", value);
            service.initAfterDocSysReady();
            failed(service, "CONFIG_INITIALIZATION_FAILED");
            check(sync.calls == 0, "invalid stored config never reaches model sync");
        }
        repository.entry = null;
        service.initAfterDocSysReady();
        check(service.isReady() && "UNCHANGED".equals(service.getStatus().getString("config")),
                "only a missing config row keeps the bootstrap override unchanged");
        repository.entry = new AgentConfigEntity("global", "llm_models", "[]");
        Coordinator explicitEmpty = new Coordinator();
        inject(explicitEmpty, initializer(db), store, new Sync());
        explicitEmpty.initAfterDocSysReady();
        check(explicitEmpty.isReady() && "APPLIED".equals(explicitEmpty.getStatus().getString("config")),
                "an explicit empty model list is applied rather than treated as a read error");
        check(com.DocSystem.common.BaseFunction.systemLLMConfig == null, "empty model config does not invent a usable model");
        Coordinator missingRepository = new Coordinator();
        inject(missingRepository, initializer(db), new AgentLlmConfigStore(), new Sync());
        missingRepository.initAfterDocSysReady();
        failed(missingRepository, "CONFIG_INITIALIZATION_FAILED");
    }

    private static void defaultSkillCopies(Path environment) throws Exception {
        Path source = environment.resolve("webapps/DocSystem/WEB-INF/skills");
        Path destination = environment.resolve("skill-store");
        Database db = new Database(environment.resolve("skills.db"));
        AgentInitService service = new AgentInitService();
        inject(service, initializer(db), new Config(), new Sync());
        service.initAfterDocSysReady();
        failed(service, "SKILLS_INITIALIZATION_FAILED");
        Path sample = Files.createDirectories(source.resolve("init-sample/scripts"));
        Files.write(source.resolve("init-sample/SKILL.md"), "---\nname: init-sample\ndescription: Test initialization copy\n---\n# Example\n".getBytes(StandardCharsets.UTF_8));
        Files.write(sample.resolve("run.sh"), "#!/bin/sh\nexit 0\n".getBytes(StandardCharsets.UTF_8));
        sample.resolve("run.sh").toFile().setExecutable(true, true);
        Files.write(destination, "not a directory".getBytes(StandardCharsets.UTF_8));
        service.initAfterDocSysReady();
        failed(service, "SKILLS_INITIALIZATION_FAILED");
        Files.delete(destination);
        Files.createDirectories(destination);
        Files.write(destination.resolve("init-sample"), new byte[]{1});
        service.initAfterDocSysReady();
        failed(service, "SKILLS_INITIALIZATION_FAILED");
        Files.delete(destination.resolve("init-sample"));

        Path broken = source.resolve("init-sample/broken");
        Files.createSymbolicLink(broken, source.resolve("missing-target"));
        service.initAfterDocSysReady();
        failed(service, "SKILLS_INITIALIZATION_FAILED");
        check(!Files.exists(destination.resolve("init-sample")), "failed copy never publishes a partial skill directory");
        try (Stream<Path> files = Files.list(destination)) {
            check(files.noneMatch(file -> file.getFileName().toString().startsWith(".init-")), "failed skill copy removes its staging directory");
        }
        Files.delete(broken);
        service.initAfterDocSysReady();
        check(service.isReady(), "real skill copy can recover after source repair");
        check(Arrays.equals(Files.readAllBytes(source.resolve("init-sample/SKILL.md")),
                Files.readAllBytes(destination.resolve("init-sample/SKILL.md"))), "default skill content is fully copied");
        check(Files.isExecutable(destination.resolve("init-sample/scripts/run.sh")), "default executable permissions are retained");
        check(com.DocSystem.agent.skill.SkillManager.getInstance().getSkill("init-sample") != null
                && com.DocSystem.agent.skill.EnhancedSkillManager.getInstance().getSkill("init-sample") != null, "copied skill is loaded by both managers");
        byte[] custom = "---\nname: init-sample\n---\n# User version\n".getBytes(StandardCharsets.UTF_8);
        Files.write(destination.resolve("init-sample/SKILL.md"), custom);
        AgentInitService restarted = new AgentInitService();
        inject(restarted, initializer(db), new Config(), new Sync());
        restarted.initAfterDocSysReady();
        check(restarted.isReady() && Arrays.equals(custom, Files.readAllBytes(destination.resolve("init-sample/SKILL.md"))),
                "existing user skill is never overwritten during initialization");
    }

    private static void concurrency(Path environment) throws Exception {
        Database db = new Database(environment.resolve("concurrent.db"));
        Coordinator coordinator = new Coordinator();
        coordinator.entered = new CountDownLatch(1);
        coordinator.release = new CountDownLatch(1);
        Config config = new Config();
        inject(coordinator, initializer(db), config, new Sync());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(coordinator::initAfterDocSysReady);
            check(coordinator.entered.await(5, TimeUnit.SECONDS), "initialization reached the controlled skill stage");
            check(!coordinator.isReady() && "INITIALIZING".equals(coordinator.getStatus().getString("state")),
                    "health can observe not-ready while initialization runs");
            Future<?> second = pool.submit(coordinator::initAfterDocSysReady);
            coordinator.release.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            check(coordinator.isReady() && coordinator.skillCalls == 1 && config.calls == 1,
                    "concurrent initialization calls execute one successful sequence");
        } finally {
            coordinator.release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static DatabaseInitializer initializer(DataSource source) throws Exception {
        DatabaseInitializer initializer = new DatabaseInitializer();
        set(initializer, DatabaseInitializer.class, "dataSource", source);
        return initializer;
    }

    private static void inject(AgentInitService service, DatabaseInitializer database, AgentLlmConfigStore config, LlmConfigSyncService sync) throws Exception {
        set(service, AgentInitService.class, "databaseInitializer", database);
        set(service, AgentInitService.class, "agentLlmConfigStore", config);
        set(service, AgentInitService.class, "llmConfigSyncService", sync);
    }

    private static void set(Object target, Class<?> owner, String field, Object value) throws Exception {
        Field declared = owner.getDeclaredField(field);
        declared.setAccessible(true);
        declared.set(target, value);
    }

    private static Set<String> requiredTables() throws Exception {
        Field field = DatabaseInitializer.class.getDeclaredField("REQUIRED_TABLES");
        field.setAccessible(true);
        return new HashSet<>(Arrays.asList((String[]) field.get(null)));
    }

    private static Set<String> tables(Database database) throws Exception {
        Set<String> tables = new HashSet<>();
        try (Connection c = database.sqlite.getConnection(); Statement s = c.createStatement();
             ResultSet rows = s.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) tables.add(rows.getString(1));
        }
        return tables;
    }

    private static boolean exists(Database database, String type, String name) throws Exception {
        try (Connection c = database.sqlite.getConnection(); PreparedStatement s = c.prepareStatement("SELECT 1 FROM sqlite_master WHERE type=? AND name=?")) {
            s.setString(1, type); s.setString(2, name);
            try (ResultSet row = s.executeQuery()) { return row.next(); }
        }
    }

    private static void expectFailure(DatabaseInitializer initializer, String message) {
        try { initializer.init(); throw new AssertionError(message); }
        catch (IllegalStateException expected) { check(!expected.getMessage().contains("PRIVATE"), message); }
    }

    private static void failed(AgentInitService service, String reason) {
        JSONObject status = service.getStatus();
        check(!service.isReady() && !status.getBooleanValue("ready") && "FAILED".equals(status.getString("state"))
                && reason.equals(status.getString("reason")), "coordinator reports " + reason);
        check(!status.toJSONString().contains("PRIVATE") && !status.toJSONString().contains("jdbc:"), "failure status contains no private values");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
        System.out.println("[PASS] " + message);
    }

    private enum Fault { NONE, CONNECT, METADATA, TABLE, INDEX, COMMIT, SILENT_TABLE }

    private static class Database extends AbstractDataSource {
        final SQLiteDataSource sqlite = new SQLiteDataSource();
        Fault fault = Fault.NONE;
        boolean autoCommit = true, queryOnly;
        int connections, commits, rollbacks, tableStatements, catalogReads;

        Database(Path file) { sqlite.setUrl("jdbc:sqlite:" + file); }

        @Override public Connection getConnection() throws SQLException {
            connections++;
            if (fault == Fault.CONNECT) throw new SQLException("PRIVATE_DATABASE_URL password=PRIVATE_SECRET");
            Connection actual = sqlite.getConnection();
            if (queryOnly) { try (Statement statement = actual.createStatement()) { statement.execute("PRAGMA query_only=ON"); } }
            actual.setAutoCommit(autoCommit);
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                if (method.getName().equals("getMetaData") && fault == Fault.METADATA) throw new SQLException("PRIVATE_METADATA_FAILURE");
                if (method.getName().equals("commit")) { commits++; if (fault == Fault.COMMIT) throw new SQLException("PRIVATE_COMMIT_FAILURE"); }
                if (method.getName().equals("rollback")) rollbacks++;
                if (method.getName().equals("prepareStatement")) {
                    String sql = (String) args[0];
                    if (sql.startsWith("SELECT name FROM sqlite_master")) catalogReads++;
                    if (sql.startsWith("CREATE TABLE")) tableStatements++;
                    if (fault == Fault.TABLE && sql.startsWith("CREATE TABLE IF NOT EXISTS agent_config (")) throw new SQLException("PRIVATE_DDL_FAILURE");
                    if (fault == Fault.INDEX && sql.startsWith("CREATE INDEX")) throw new SQLException("PRIVATE_INDEX_FAILURE");
                    if (fault == Fault.SILENT_TABLE && sql.startsWith("CREATE TABLE IF NOT EXISTS agent_config (")) {
                        PreparedStatement ignored = actual.prepareStatement("SELECT 1");
                        return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[]{PreparedStatement.class}, (p, operation, parameters) -> {
                            if (operation.getName().equals("executeUpdate")) return 0;
                            try { return operation.invoke(ignored, parameters); }
                            catch (InvocationTargetException e) { throw e.getCause(); }
                        });
                    }
                }
                try { return method.invoke(actual, args); }
                catch (InvocationTargetException e) { throw e.getCause(); }
            });
        }

        @Override public Connection getConnection(String username, String password) throws SQLException { return getConnection(); }
    }

    private static class Coordinator extends AgentInitService {
        boolean failSkills;
        int skillCalls;
        CountDownLatch entered, release;

        @Override protected void copyDefaultSkillsIfAbsent() throws IOException {
            skillCalls++;
            if (failSkills) throw new IOException("PRIVATE_SKILL_PATH");
            if (entered != null) {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Skill stage timed out"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            }
        }
    }

    private static class ConfigRepository implements com.DocSystem.agent.repository.AgentConfigRepository {
        boolean fail;
        AgentConfigEntity entry;
        @Override public AgentConfigEntity selectByKey(String scope, String key) {
            if (!"global".equals(scope) || !"llm_models".equals(key)) throw new AssertionError("Unexpected config lookup");
            if (fail) throw new IllegalStateException("PRIVATE_DB_URL password=PRIVATE_KEY");
            return entry;
        }
        @Override public int insert(AgentConfigEntity value) { throw new AssertionError("Startup must not seed config during validation"); }
        @Override public int update(String scope, String key, String value) { throw new AssertionError("Unexpected config write"); }
        @Override public java.util.List<AgentConfigEntity> selectByScope(String scope) { throw new AssertionError("Unexpected config listing"); }
    }

    private static class Config extends AgentLlmConfigStore {
        boolean fail, applied = true;
        int calls;
        @Override public boolean applyToRuntime() {
            calls++;
            if (fail) throw new IllegalStateException("PRIVATE_MODEL_KEY");
            return applied;
        }
    }

    private static class Sync extends LlmConfigSyncService {
        boolean fail;
        int calls;
        @Override public void syncLlmConfigFromDocSys() {
            calls++;
            if (fail) throw new IllegalStateException("PRIVATE_ENDPOINT_WITH_SECRET");
        }
    }
}
