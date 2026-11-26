package com.DocSystem.agent.skill;

import com.DocSystem.agent.controller.UserMemoryController;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.learning.repository.SkillMetadataRepository;
import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.repository.UserMemoryRepository;
import com.DocSystem.agent.skill.executor.SkillExecutionResult;
import com.DocSystem.agent.skill.executor.SkillExecutor;
import com.DocSystem.agent.skill.executor.SkillExecutorRegistry;
import com.alibaba.fastjson.JSON;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.sqlite.SQLiteDataSource;

/** Existing config, skill metadata and memory mappers against disposable SQLite files. */
public class TestSkillCatalogPersistence {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path sourceRoot = args.length == 0 ? Paths.get("") : Paths.get(args[0]);
        Path temp = Files.createTempDirectory("docsys-r12-sqlite-");
        try {
            SQLiteDataSource source = new SQLiteDataSource(); source.setUrl("jdbc:sqlite:" + temp.resolve("test.db"));
            try (Connection connection = source.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("CREATE TABLE agent_config (id INTEGER PRIMARY KEY AUTOINCREMENT, scope VARCHAR(32), config_key VARCHAR(64), config_value TEXT, updated_at TIMESTAMP, UNIQUE(scope,config_key))");
                sql.execute("CREATE TABLE agent_user_memory (id INTEGER PRIMARY KEY AUTOINCREMENT, username VARCHAR(128), mem_key VARCHAR(128), mem_value TEXT, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE(username,mem_key))");
                sql.execute("CREATE TABLE skill_metadata (id INTEGER PRIMARY KEY AUTOINCREMENT, skill_id VARCHAR(64) UNIQUE, creator_id VARCHAR(64), creator_name TEXT, visibility TEXT, allowed_user_ids TEXT, is_admin_skill BOOLEAN, tenant_id TEXT, name TEXT, category TEXT, version TEXT, file_path TEXT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP)");
                sql.execute("INSERT INTO agent_config(scope,config_key,config_value) VALUES('global','llm_models','UNCHANGED')");
            }
            Configuration configuration = new Configuration(new Environment("test", new JdbcTransactionFactory(), source));
            for (String name : new String[] {"AgentConfigRepositoryMapper.xml", "SkillMetadataRepositoryMapper.xml", "UserMemoryRepositoryMapper.xml"}) {
                Path path = sourceRoot.resolve("src/mapper").resolve(name);
                try (InputStream input = Files.newInputStream(path)) {
                    new XMLMapperBuilder(input, configuration, path.toString(), configuration.getSqlFragments()).parse();
                }
            }
            SqlSessionTemplate sql = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
            AgentConfigRepository config = sql.getMapper(AgentConfigRepository.class);
            SkillMetadataRepository metadata = sql.getMapper(SkillMetadataRepository.class);
            UserMemoryRepository memory = sql.getMapper(UserMemoryRepository.class);
            EnhancedSkillManager manager = new EnhancedSkillManager(temp.resolve("skills"), temp.resolve("generated"));
            manager.registerSkill(TestSkillCatalog.skill("alice-private", "Private installed skill"));
            metadata.insert(TestSkillCatalog.meta("alice-private", "alice", "PRIVATE"));
            SkillCatalogService service = new SkillCatalogService(config, metadata, manager);
            service.setEnabled(TestSkillCatalog.user("alice", 0), "banner", false);
            service.setEnabled(TestSkillCatalog.user("alice", 0), "alice-private", false);
            SkillCatalogService restarted = new SkillCatalogService(config, metadata, manager);
            check(!restarted.describe(TestSkillCatalog.user("alice", 0), "banner").getBooleanValue("enabled"), "built-in switch survives persisted reload");
            check(restarted.describe(TestSkillCatalog.user("bob", 0), "banner").getBooleanValue("enabled"), "another user's default remains enabled");
            check(restarted.search(TestSkillCatalog.user("alice", 0), "alice-private", 0, 10).getIntValue("total") == 0, "disabled external skill disappears after reload");
            check(restarted.search(TestSkillCatalog.user("bob", 0), "alice-private", 0, 10, true).getIntValue("total") == 0, "management listing never exposes another owner's private metadata");
            int[] executions = {0};
            SkillExecutor executor = new SkillExecutor() {
                public int getOrder() { return 1; }
                public boolean canHandle(String id) { return true; }
                public SkillExecutionResult execute(String id, Map<String, String> params, AgentContext context) { executions[0]++; return SkillExecutionResult.ok("ok"); }
            };
            SkillExecutorRegistry registry = new SkillExecutorRegistry(Collections.singletonList(executor), restarted);
            AgentContext alice = AgentContext.builder().withUsername("alice").build();
            check(!registry.execute("alice-private", Collections.emptyMap(), alice).success() && executions[0] == 0, "persisted disable stops real registry dispatch");
            restarted.setEnabled(TestSkillCatalog.user("alice", 0), "alice-private", true);
            check(registry.execute("alice-private", Collections.emptyMap(), alice).success() && executions[0] == 1, "persisted re-enable reaches the executor");
            restarted.setVisibility(TestSkillCatalog.user("alice", 1), "alice-private", "PUBLIC");
            check(new SkillCatalogService(config, metadata, manager).search(TestSkillCatalog.user("bob", 0), "alice-private", 0, 10)
                    .getIntValue("total") == 1, "visibility update persists through the existing metadata mapper");
            restarted.setVisibility(TestSkillCatalog.user("alice", 0), "alice-private", "PRIVATE");
            check(new SkillCatalogService(config, metadata, manager).search(TestSkillCatalog.user("bob", 0), "alice-private", 0, 10)
                    .getIntValue("total") == 0, "restored privacy persists across service instances");
            check("UNCHANGED".equals(config.selectByKey("global", "llm_models").getConfigValue()), "global config is untouched");
            UserMemoryController controller = new UserMemoryController(memory);
            MockHttpServletRequest aliceRequest = request("alice"), bobRequest = request("bob");
            controller.put("user.preference", Collections.singletonMap("value", "alice-value"), aliceRequest);
            controller.put("user.preference", Collections.singletonMap("value", "bob-value"), bobRequest);
            UserMemoryController reloaded = new UserMemoryController(memory);
            check(JSON.toJSONString(reloaded.get("user.preference", aliceRequest)).contains("alice-value"), "memory create persists across controllers");
            reloaded.put("user.preference", Collections.singletonMap("value", "alice-updated"), aliceRequest);
            check("alice-updated".equals(memory.selectByKey("alice", "user.preference").getMemValue()), "memory update is persisted");
            reloaded.delete("user.preference", aliceRequest);
            check(memory.selectByKey("alice", "user.preference") == null && "bob-value".equals(memory.selectByKey("bob", "user.preference").getMemValue()),
                    "SQL delete is scoped to the authenticated owner");
            System.out.println("TestSkillCatalogPersistence: " + checks + " checks passed");
        } finally {
            try (Stream<Path> paths = Files.walk(temp)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    private static MockHttpServletRequest request(String username) {
        MockHttpServletRequest request = new MockHttpServletRequest(); request.getSession().setAttribute("login_user", TestSkillCatalog.user(username, 0)); return request;
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); checks++; }
}
