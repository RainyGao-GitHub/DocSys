package com.DocSystem.agent.config;

import com.DocSystem.agent.controller.AuditLogService;
import com.DocSystem.agent.memory.UserMemoryService;
import java.io.ByteArrayOutputStream;
import java.nio.file.Paths;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** Transaction proxies must remain assignable to concrete services injected by Agent components. */
public class TestAgentTransactionalInjection {
    public static class Dependencies {
        @Autowired AuditLogService audit;
        @Autowired UserMemoryService memory;
    }

    public static void main(String[] args) throws Exception {
        DocumentBuilderFactory xml = DocumentBuilderFactory.newInstance(); xml.setNamespaceAware(true);
        Document source = xml.newDocumentBuilder().parse(Paths.get("src/spring-mybatis.xml").toFile());
        Document isolated = xml.newDocumentBuilder().newDocument();
        Element root = (Element) isolated.importNode(source.getDocumentElement(), false); isolated.appendChild(root);
        root.appendChild(isolated.importNode(source.getElementsByTagNameNS("http://www.springframework.org/schema/tx", "annotation-driven").item(0), true));
        Element annotation = isolated.createElementNS("http://www.springframework.org/schema/context", "context:annotation-config");
        root.appendChild(annotation);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(isolated), new StreamResult(bytes));
        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("transactionManager", new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) { }
            @Override protected void doCommit(DefaultTransactionStatus status) { }
            @Override protected void doRollback(DefaultTransactionStatus status) { }
        });
        context.getBeanFactory().registerSingleton("auditLogRepository", java.lang.reflect.Proxy.newProxyInstance(
                TestAgentTransactionalInjection.class.getClassLoader(), new Class<?>[]{com.DocSystem.agent.repository.AuditLogRepository.class},
                (p,m,a) -> m.getReturnType() == int.class ? 0 : null));
        context.getBeanFactory().registerSingleton("userMemoryRepository", java.lang.reflect.Proxy.newProxyInstance(
                TestAgentTransactionalInjection.class.getClassLoader(), new Class<?>[]{com.DocSystem.agent.repository.UserMemoryRepository.class},
                (p,m,a) -> m.getReturnType() == int.class ? 0 : null));
        context.registerBeanDefinition("auditLogService", new RootBeanDefinition(AuditLogService.class));
        context.registerBeanDefinition("userMemoryService", new RootBeanDefinition(UserMemoryService.class));
        context.registerBeanDefinition("dependencies", new RootBeanDefinition(Dependencies.class));
        new XmlBeanDefinitionReader(context).loadBeanDefinitions(new ByteArrayResource(bytes.toByteArray()));
        try {
            context.refresh();
            Dependencies dependencies = context.getBean(Dependencies.class);
            if (dependencies.audit == null || dependencies.memory == null) throw new AssertionError("Transactional services missing");
            if (!org.springframework.aop.support.AopUtils.isCglibProxy(dependencies.audit)
                    || !org.springframework.aop.support.AopUtils.isCglibProxy(dependencies.memory)) {
                throw new AssertionError("Concrete service injection requires class proxies");
            }
            System.out.println("TestAgentTransactionalInjection: audit and memory are injected through transaction proxies");
        } finally { context.close(); }
    }
}
