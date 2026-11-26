package com.DocSystem.agent.controller;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.stereotype.Controller;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Executes production XML scans, then refreshes real parent/child contexts with inert dependencies. */
public class TestAgentContextOwnership {
    private static int passed;

    public static void main(String[] args) throws Exception {
        GenericWebApplicationContext root = new GenericWebApplicationContext();
        GenericWebApplicationContext child = new GenericWebApplicationContext();
        root.setServletContext(new MockServletContext());
        child.setServletContext(new MockServletContext());
        child.setParent(root);
        AgentController controller = null;
        try {
            loadScans(root, "src/spring-mybatis.xml");
            loadScans(child, args.length == 0 ? "src/spring-mvc.xml" : args[0]);
            check("root scan registers AgentRunService", root.containsBeanDefinition("agentRunService"));
            check("root excludes AgentController", !root.containsBeanDefinition("agentController"));
            check("child scans AgentController", child.containsBeanDefinition("agentController"));
            check("child scans Agent root redirect controller", child.containsBeanDefinition("rootController"));
            check("legacy service remains in root scan", root.containsBeanDefinition("reposServiceImpl"));
            check("legacy service remains in MVC scan", child.containsBeanDefinition("reposServiceImpl"));
            check("legacy controller remains in MVC scan", child.containsBeanDefinition("docController"));
            check("root scans Agent scheduler configuration", root.containsBeanDefinition("docSysAgentApplication"));
            check("MVC does not duplicate Agent scheduler configuration", !child.containsBeanDefinition("docSysAgentApplication"));
            for (String name : root.getBeanDefinitionNames()) {
                String type = root.getBeanDefinition(name).getBeanClassName();
                if (type != null && type.startsWith("com.DocSystem.agent.")) {
                    check("root owns non-controller " + name, !isController(type));
                }
            }
            for (String name : child.getBeanDefinitionNames()) {
                String type = child.getBeanDefinition(name).getBeanClassName();
                if (type != null && type.startsWith("com.DocSystem.agent.")) {
                    check("MVC owns only Agent controllers: " + name, isController(type));
                }
            }
            // Inventory assertions above run before pruning. Do not instantiate unrelated services,
            // configuration factories, schedulers, database pools or model clients in this test.
            retain(root, "agentRunService", "sessionService", "continuationStore");
            retain(child, "agentController", "rootController");
            check("MVC has no local run service definition", !child.containsBeanDefinition("agentRunService"));
            Map<String, SessionEntity> rows = new HashMap<>();
            SessionRepository repository = (SessionRepository) Proxy.newProxyInstance(SessionRepository.class.getClassLoader(),
                    new Class<?>[]{SessionRepository.class}, (proxy, method, values) -> {
                        if ("selectBySessionId".equals(method.getName())) {
                            SessionEntity saved = rows.get(values[0]);
                            if (saved == null) return null;
                            SessionEntity copy = new SessionEntity(saved.getSessionId(), saved.getUsername(), null);
                            copy.setMetadata(saved.getMetadata()); return copy;
                        }
                        if ("insert".equals(method.getName())) {
                            SessionEntity row = (SessionEntity) values[0]; rows.put(row.getSessionId(), row); return 1;
                        }
                        if ("updateMetadata".equals(method.getName())) {
                            rows.get(values[0]).setMetadata((String) values[1]); return 0;
                        }
                        throw new AssertionError("Unexpected repository call: " + method.getName());
                    });
            root.getBeanFactory().registerSingleton("sessionRepository", repository);
            // Inert instances satisfy unrelated required Controller dependencies without constructors,
            // initialization callbacks or bean factories; AgentRunService/SessionService stay real.
            ObjenesisStd mocks = new ObjenesisStd();
            for (Field field : AgentController.class.getDeclaredFields()) {
                Autowired autowired = field.getAnnotation(Autowired.class);
                if (autowired == null || !autowired.required()
                        || field.getType() == AgentRunService.class || field.getType() == SessionService.class) continue;
                Object dependency = field.getType() == com.DocSystem.agent.monitoring.AgentMetrics.class
                        ? new com.DocSystem.agent.monitoring.AgentMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry())
                        : mocks.newInstance(field.getType());
                root.getBeanFactory().registerSingleton("mock_" + field.getName(), dependency);
            }
            root.refresh();
            child.refresh();
            AgentRunService owner = root.getBean(AgentRunService.class);
            controller = child.getBean(AgentController.class);
            Field field = AgentController.class.getDeclaredField("agentRunService"); field.setAccessible(true);
            AgentRunService injected = (AgentRunService) field.get(controller);
            check("Controller injects root instance", injected == owner);
            check("child lookup resolves root instance", child.getBean(AgentRunService.class) == owner);
            check("root has exactly one local run singleton", root.getBeansOfType(AgentRunService.class).size() == 1);
            check("child has zero local run singletons", child.getBeansOfType(AgentRunService.class).isEmpty());
            check("child has zero local SessionService instances", child.getBeansOfType(SessionService.class).isEmpty());
            root.getBean(SessionService.class).createSession("chat", "alice", "Ownership probe");
            AgentRunService.Run run = owner.start("chat", "alice", "No tool execution");
            check("Controller sees root active run", injected.hasActive("chat")
                    && run.id.equals(injected.snapshot("chat", "alice").getString("id")));
            injected.cancel("chat", "alice", run.id);
            check("Controller cancellation reaches root handle", run.cancellation.isCancelled());
            owner.finish(run, AgentResponse.ok("Stopped"));
            check("terminal cleanup shared by both contexts", !injected.hasActive("chat") && !owner.hasActive("chat"));
            System.out.println("TestAgentContextOwnership: " + passed + " passed, 0 failed");
        } finally {
            if (controller != null) {
                Field field = AgentController.class.getDeclaredField("streamingExecutor"); field.setAccessible(true);
                ((ExecutorService) field.get(controller)).shutdownNow();
            }
            child.close();
            root.close();
        }
    }

    private static void loadScans(GenericWebApplicationContext context, String file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
        Document production = factory.newDocumentBuilder().parse(Paths.get(file).toFile());
        Document isolated = factory.newDocumentBuilder().newDocument();
        Element beans = (Element) isolated.importNode(production.getDocumentElement(), false); isolated.appendChild(beans);
        NodeList scans = production.getElementsByTagNameNS("http://www.springframework.org/schema/context", "component-scan");
        check("production XML has component scans: " + file, scans.getLength() > 0);
        for (int i = 0; i < scans.getLength(); i++) beans.appendChild(isolated.importNode(scans.item(i), true));
        ByteArrayOutputStream xml = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(isolated), new StreamResult(xml));
        new XmlBeanDefinitionReader(context).loadBeanDefinitions(new ByteArrayResource(xml.toByteArray()));
    }

    private static boolean isController(String name) throws ClassNotFoundException {
        return AnnotationUtils.findAnnotation(Class.forName(name, false, TestAgentContextOwnership.class.getClassLoader()),
                Controller.class) != null;
    }

    private static void retain(GenericWebApplicationContext context, String... names) {
        for (String name : context.getBeanDefinitionNames()) {
            BeanDefinition definition = context.getBeanDefinition(name);
            if (definition.getRole() != BeanDefinition.ROLE_INFRASTRUCTURE && !Arrays.asList(names).contains(name)) {
                context.removeBeanDefinition(name);
            }
        }
    }

    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
}
