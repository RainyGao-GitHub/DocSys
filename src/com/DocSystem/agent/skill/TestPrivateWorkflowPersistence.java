package com.DocSystem.agent.skill;

import com.DocSystem.agent.repository.AgentConfigRepository;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.sqlite.SQLiteDataSource;

/** Uses the existing mapper against a disposable SQLite database outside the workspace. */
public class TestPrivateWorkflowPersistence {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path database = Files.createTempFile("docsys-workflow-", ".db");
        try {
            SQLiteDataSource dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + database);
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE agent_config (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "scope VARCHAR(32) NOT NULL, config_key VARCHAR(64) NOT NULL, config_value TEXT,"
                        + "updated_at TIMESTAMP, UNIQUE(scope,config_key))");
                statement.execute("INSERT INTO agent_config(scope,config_key,config_value) VALUES('global','untouched','original')");
            }
            Configuration configuration = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
            Path root = args.length == 0 ? Paths.get("") : Paths.get(args[0]);
            Path mapper = root.resolve("src/mapper/AgentConfigRepositoryMapper.xml");
            try (InputStream source = Files.newInputStream(mapper)) {
                new XMLMapperBuilder(source, configuration, mapper.toString(), configuration.getSqlFragments()).parse();
            }
            AgentConfigRepository repository = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration))
                    .getMapper(AgentConfigRepository.class);
            PrivateWorkflowService service = new PrivateWorkflowService(repository);
            ToolRegistry registry = new ToolRegistry();
            registry.register(ToolDefinition.builder("list_docs", "list", ignored -> ToolResult.ok("unused"))
                    .parameters(JSON.parseObject("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}")).build());
            JSONObject run = JSON.parseObject("{\"id\":\"sqlite-run\",\"status\":\"completed\",\"steps\":[{\"name\":\"list_docs\","
                    + "\"status\":\"success\",\"arguments\":{\"path\":\"SECRET-source\"},\"summary\":\"SECRET-result\"}]}");
            String id = service.recordRun("alice", run, registry).getString("draftId");
            service.approve("alice", id);
            service.setEnabled("alice", id, true);
            service.feedback("alice", "sqlite-run", true);
            PrivateWorkflowService restarted = new PrivateWorkflowService(repository);
            check("ENABLED".equals(restarted.get("alice", id).getString("state")), "enabled state survives a new service instance");
            check(restarted.stats("alice").getIntValue("helpful") == 1, "feedback survives database reads");
            check(restarted.list("bob").isEmpty(), "SQLite scopes preserve user isolation");
            restarted.recordRun("alice", run, registry);
            check(restarted.stats("alice").getIntValue("recordedRuns") == 1, "duplicate callback does not inflate persisted facts");
            restarted.delete("alice", id);
            run.put("id", "after-delete");
            check(!restarted.recordRun("alice", run, registry).containsKey("draftId"), "tombstone prevents regeneration after reload");
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT scope, config_value FROM agent_config")) {
                int count = 0;
                while (rows.next()) {
                    count++;
                    if ("global".equals(rows.getString(1))) check("original".equals(rows.getString(2)), "global config is untouched");
                    else check(!rows.getString(2).contains("SECRET"), "database contains no source values or results");
                }
                check(count == 2, "only one private row is added to the existing table");
            }
            System.out.println("TestPrivateWorkflowPersistence: " + checks + " checks passed");
        } finally { Files.deleteIfExists(database); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
