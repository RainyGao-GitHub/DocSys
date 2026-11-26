package com.DocSystem.agent.controller;

import com.DocSystem.agent.entity.AuditLogEntity;
import com.DocSystem.agent.entity.AuditLogEntity.OperationStatus;
import com.DocSystem.agent.entity.LocalDateTimeTypeHandler;
import com.DocSystem.agent.repository.AuditLogRepository;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

/** A fast restart must invalidate even a just-created confirmation, preserving current workers. */
public class TestStaleConfirmationStartup {
    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("docsys-stale-confirm-", ".sqlite");
        try {
            UnpooledDataSource data = new UnpooledDataSource("org.sqlite.JDBC", "jdbc:sqlite:" + db, null);
            try (Connection connection = data.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id TEXT, session_id TEXT,"
                        + "operation TEXT, operation_params TEXT, status TEXT, confirm_token TEXT, client_ip TEXT, trace_id TEXT,"
                        + "created_at TEXT, completed_at TEXT, result_message TEXT)");
                if (!connection.getAutoCommit()) connection.commit();
            }
            Configuration config = new Configuration(new Environment("test", new JdbcTransactionFactory(), data));
            config.getTypeHandlerRegistry().register(LocalDateTime.class, LocalDateTimeTypeHandler.class);
            config.addMapper(AuditLogRepository.class);
            try (FileInputStream source = new FileInputStream("src/mapper/AuditLogRepositoryMapper.xml")) {
                new XMLMapperBuilder(source, config, "AuditLogRepositoryMapper.xml", config.getSqlFragments()).parse();
            }
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(config);
            SqlSession sql = factory.openSession(true);
            try {
                AuditLogRepository repository = sql.getMapper(AuditLogRepository.class);
                AuditLogService restarted = new AuditLogService();
                Field field = AuditLogService.class.getDeclaredField("startupCutoff");
                field.setAccessible(true);
                LocalDateTime cutoff = (LocalDateTime) field.get(restarted);
                Field repo = AuditLogService.class.getDeclaredField("auditLogRepository");
                repo.setAccessible(true); repo.set(restarted, repository);
                insert(repository, "just-before-restart", cutoff.minusSeconds(1), OperationStatus.PENDING);
                insert(repository, "current-worker", cutoff.plusSeconds(1), OperationStatus.PENDING);
                insert(repository, "already-completed", cutoff.minusSeconds(1), OperationStatus.COMPLETED);
                restarted.abandonStalePendingOnStartup();
                assertStatus(repository, "just-before-restart", OperationStatus.ABANDONED);
                assertStatus(repository, "current-worker", OperationStatus.PENDING);
                assertStatus(repository, "already-completed", OperationStatus.COMPLETED);
                if (restarted.getPendingEntry("just-before-restart") != null
                        || restarted.approve("just-before-restart", "stale")) throw new AssertionError("Orphan was approvable");
                restarted.abandonStalePendingOnStartup();
                assertStatus(repository, "current-worker", OperationStatus.PENDING);
                if (!restarted.approve("current-worker", "approved")) throw new AssertionError("Live confirmation rejected");
                assertStatus(repository, "current-worker", OperationStatus.APPROVED);
            } finally { sql.close(); }
            System.out.println("TestStaleConfirmationStartup: 7 SQLite restart and current-worker assertions passed");
        } finally { Files.deleteIfExists(db); }
    }

    private static void insert(AuditLogRepository repository, String token, LocalDateTime time, OperationStatus status) {
        AuditLogEntity entry = new AuditLogEntity().withUserId("alice").withSessionId("chat")
                .withOperation("write_file").withStatus(status).withConfirmToken(token);
        entry.setCreatedAt(time);
        repository.insert(entry);
    }

    private static void assertStatus(AuditLogRepository repository, String token, OperationStatus expected) {
        if (repository.findByConfirmToken(token).getStatus() != expected) throw new AssertionError(token + " status mismatch");
    }
}

