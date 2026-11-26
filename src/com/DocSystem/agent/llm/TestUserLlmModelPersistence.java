package com.DocSystem.agent.llm;

import com.DocSystem.agent.learning.entity.UserCustomLlmModel;
import com.DocSystem.agent.learning.repository.UserCustomLlmModelRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.ibatis.executor.BatchExecutor;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.mybatis.spring.mapper.MapperScannerConfigurer;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.sqlite.SQLiteDataSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Real Spring/MyBatis wiring and model CRUD against a disposable SQLite database. */
public class TestUserLlmModelPersistence {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = args.length == 0 ? Paths.get("") : Paths.get(args[0]);
        Path database = Files.createTempFile("docsys-model-crud-", ".db");
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            SQLiteDataSource dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + database);
            try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("CREATE TABLE user_custom_llm_models (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "user_id VARCHAR(64) NOT NULL, tenant_id VARCHAR(64), name VARCHAR(128) NOT NULL,"
                        + "model_name VARCHAR(128) NOT NULL, endpoint VARCHAR(512) NOT NULL, api_key VARCHAR(512),"
                        + "settings TEXT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                        + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            }

            // Keep the real factory, scanner and template definitions; exclude app startup and JDBC properties.
            FileSystemResource springConfig = new FileSystemResource(root.resolve("src/spring-mybatis.xml").toFile());
            DocumentBuilderFactory xml = DocumentBuilderFactory.newInstance();
            xml.setNamespaceAware(true);
            Document document = xml.newDocumentBuilder().parse(springConfig.getFile());
            Element beans = document.getDocumentElement();
            for (Node child = beans.getFirstChild(); child != null;) {
                Node next = child.getNextSibling();
                if (child instanceof Element) {
                    Element bean = (Element) child;
                    if (!"sqlSessionFactory".equals(bean.getAttribute("id"))
                            && !"sqlSession".equals(bean.getAttribute("id"))
                            && !MapperScannerConfigurer.class.getName().equals(bean.getAttribute("class"))) {
                        beans.removeChild(child);
                    }
                }
                child = next;
            }
            new XmlBeanDefinitionReader(context).registerBeanDefinitions(document, springConfig);
            BeanDefinition factory = context.getBeanDefinition("sqlSessionFactory");
            factory.getPropertyValues().add("configLocation",
                    new FileSystemResource(root.resolve("src/mybatis-config.xml").toFile()));
            factory.getPropertyValues().add("mapperLocations", new Resource[] {
                    new FileSystemResource(root.resolve("src/mapper/UserCustomLlmModelRepositoryMapper.xml").toFile())});
            for (String name : context.getBeanDefinitionNames()) {
                BeanDefinition definition = context.getBeanDefinition(name);
                if (MapperScannerConfigurer.class.getName().equals(definition.getBeanClassName())) {
                    definition.getPropertyValues().add("basePackage", UserCustomLlmModelRepository.class.getPackage().getName());
                }
            }
            context.getBeanFactory().registerSingleton("dataSource", dataSource);
            AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
            context.registerBeanDefinition("userLlmModelService", new RootBeanDefinition(UserLlmModelService.class));
            context.refresh();

            SqlSessionTemplate shared = context.getBean("sqlSession", SqlSessionTemplate.class);
            SqlSessionFactory sessionFactory = context.getBean(SqlSessionFactory.class);
            MapperFactoryBean<?> scanned = context.getBean("&userCustomLlmModelRepository", MapperFactoryBean.class);
            check(shared.getExecutorType() == ExecutorType.BATCH, "real shared template uses BATCH");
            check(sessionFactory.getConfiguration().getDefaultExecutorType() == ExecutorType.SIMPLE,
                    "factory default is SIMPLE despite the shared BATCH template");
            check(scanned.getSqlSession() == shared, "legacy mapper auto-wiring selects the shared BATCH template");

            UserCustomLlmModelRepository repository = context.getBean(UserCustomLlmModelRepository.class);
            UserLlmModelService service = context.getBean(UserLlmModelService.class);
            UserCustomLlmModel probe = service.create("alice", null, "batch-probe", "fake-model",
                    "https://model.invalid/v1", null, "{}");
            check(probe.getId() != null && probe.getId() > 0, "create returns a generated SQLite ID");
            int deleted = repository.deleteByIdAndUserId(probe.getId(), "alice");
            check(deleted == BatchExecutor.BATCH_UPDATE_RETURN_VALUE, "BATCH delete returns a sentinel, not affected rows");
            check(service.get(probe.getId(), "alice") == null, "BATCH delete commits before returning its negative sentinel");
            int missing = repository.deleteByIdAndUserId(probe.getId(), "alice");
            check(missing == BatchExecutor.BATCH_UPDATE_RETURN_VALUE, "missing BATCH delete returns the same sentinel");

            UserCustomLlmModel alice = service.create("alice", null, "alice-model", "fake-model",
                    "https://model.invalid/v1", null, "{\"supportsVision\":false}");
            UserCustomLlmModel bob = service.create("bob", null, "bob-model", "fake-model",
                    "https://model.invalid/v1", null, "{}");
            check(alice.getId() != null && bob.getId() != null && !alice.getId().equals(bob.getId()),
                    "successive creates return distinct generated IDs");
            check(service.listForUser("alice").size() == 1 && service.listForUser("bob").size() == 1,
                    "lists remain scoped to each owner");
            check(service.get(alice.getId(), "bob") == null, "foreign model is not readable");
            int foreign = repository.deleteByIdAndUserId(bob.getId(), "alice");
            check(foreign == BatchExecutor.BATCH_UPDATE_RETURN_VALUE, "foreign BATCH delete also returns the sentinel");
            check(service.get(bob.getId(), "bob") != null, "foreign BATCH delete preserves the owner's model");
            System.out.println("Shared BATCH delete returns: existing=" + deleted + ", missing=" + missing + ", foreign=" + foreign);

            UserCustomLlmModel updated = service.update(alice.getId(), "alice", "renamed", "fake-updated",
                    "https://model.invalid/updated", null, "{\"supportsVision\":true}");
            check(updated != null && alice.getId().equals(updated.getId()), "update returns the owned model");
            UserCustomLlmModel stored = service.get(alice.getId(), "alice");
            check("renamed".equals(stored.getName()) && "fake-updated".equals(stored.getModelName())
                    && "https://model.invalid/updated".equals(stored.getEndpoint())
                    && "{\"supportsVision\":true}".equals(stored.getSettings()), "update persists model fields and settings");
            check(stored.getCreatedAt() != null && stored.getUpdatedAt() != null, "production LocalDateTime handler round-trips");
            check(service.update(alice.getId(), "bob", "forbidden", "fake", "https://model.invalid", null, null) == null,
                    "foreign update fails");
            check(service.update(probe.getId(), "alice", "missing", "fake", "https://model.invalid", null, null) == null,
                    "missing update fails");
            check(!service.delete(bob.getId(), "alice"), "foreign delete reports failure");
            check(!service.delete(probe.getId(), "alice"), "missing delete reports failure");
            boolean success = service.delete(alice.getId(), "alice");
            check(service.get(alice.getId(), "alice") == null && service.listForUser("alice").isEmpty(),
                    "successful delete is committed and absent from the next list");
            check(success, "successful delete must report true after removing the owned model");
            check(!service.delete(alice.getId(), "alice"), "repeated delete reports failure");
            check("bob-model".equals(service.get(bob.getId(), "bob").getName())
                    && service.listForUser("bob").size() == 1, "other user's model remains unchanged");
            check(shared.getExecutorType() == ExecutorType.BATCH && scanned.getSqlSession() == shared,
                    "model CRUD leaves the shared mapper's BATCH mode unchanged");
            System.out.println("TestUserLlmModelPersistence: " + checks + " checks passed");
        } finally {
            Files.deleteIfExists(database);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
