package com.DocSystem.agent.controller;

import com.DocSystem.agent.monitoring.RateLimitService;
import com.DocSystem.controller.MyInterceptor;
import com.DocSystem.entity.User;
import java.io.ByteArrayOutputStream;
import java.nio.file.Paths;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Parses the real MVC XML nodes without loading database or credential configuration. */
public class TestAgentMvcRegistration {
    private static int checks;

    public static void main(String[] args) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document source = factory.newDocumentBuilder().parse(
                Paths.get(args.length == 0 ? "src/spring-mvc.xml" : args[0]).toFile());
        Document isolated = factory.newDocumentBuilder().newDocument();
        Element root = (Element) isolated.importNode(source.getDocumentElement(), false);
        isolated.appendChild(root);
        for (String name : new String[] {"annotation-driven", "interceptors"}) {
            Node node = source.getElementsByTagNameNS("http://www.springframework.org/schema/mvc", name).item(0);
            check(node != null, "real XML contains mvc:" + name);
            root.appendChild(isolated.importNode(node, true));
        }
        ByteArrayOutputStream xml = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(isolated), new StreamResult(xml));

        RateLimitService service = new RateLimitService();
        ReflectionTestUtils.setField(service, "requestsPerMinute", 1);
        ReflectionTestUtils.setField(service, "burstCapacity", 1);
        ReflectionTestUtils.setField(service, "sseMaxConcurrentPerIp", 3);
        ApiAuthInterceptor interceptor = new ApiAuthInterceptor(service);
        GenericWebApplicationContext context = new GenericWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getBeanFactory().registerSingleton("apiAuthInterceptor", interceptor);
        context.registerBeanDefinition("offlineController", new RootBeanDefinition(OfflineController.class));
        context.registerBeanDefinition("rootController", new RootBeanDefinition(RootController.class));
        new XmlBeanDefinitionReader(context).loadBeanDefinitions(new ByteArrayResource(xml.toByteArray()));
        try {
            context.refresh();
            RequestMappingHandlerMapping mapping = context.getBean(RequestMappingHandlerMapping.class);
            for (String path : new String[] {"/agent/health", "/agent/execute", "/agent/execute/",
                    "/agent/execute.json", "/agent/stream", "/agent/confirm", "/agent/stop"}) {
                MockHttpServletRequest request = new MockHttpServletRequest(
                        path.endsWith("health") ? "GET" : "POST", "/DocSystem" + path);
                request.setContextPath("/DocSystem");
                request.setServletPath(path);
                HandlerExecutionChain chain = mapping.getHandler(request);
                check(chain != null, "Spring 4 resolves " + path);
                int agentInterceptors = 0;
                for (HandlerInterceptor candidate : chain.getInterceptors()) {
                    if (candidate == interceptor) agentInterceptors++;
                    check(!(candidate instanceof MyInterceptor), "legacy login redirect excluded from " + path);
                }
                check(agentInterceptors == 1, "exactly one Agent interceptor registered on " + path);
            }
            HandlerExecutionChain legacy = mapping.getHandler(new MockHttpServletRequest("GET", "/legacy"));
            boolean legacyFound = false;
            for (HandlerInterceptor candidate : legacy.getInterceptors()) {
                legacyFound |= candidate instanceof MyInterceptor;
                check(candidate != interceptor, "Agent interceptor does not take over legacy routes");
            }
            check(legacyFound, "legacy interceptor still protects non-Agent routes");

            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
            for (String contextPath : new String[] {"", "/DocSystem"}) {
                MockHttpServletRequest bareRoot = new MockHttpServletRequest("GET", contextPath + "/agent");
                bareRoot.setContextPath(contextPath);
                bareRoot.setServletPath("/agent");
                check(mapping.getHandler(bareRoot) == null, "no handler for " + contextPath + "/agent");
                MockHttpServletRequest slashRoot = new MockHttpServletRequest("GET", contextPath + "/agent/");
                slashRoot.setContextPath(contextPath);
                slashRoot.setServletPath("/agent/");
                HandlerExecutionChain rootChain = mapping.getHandler(slashRoot);
                check(rootChain != null && rootChain.getHandler() instanceof HandlerMethod
                        && ((HandlerMethod) rootChain.getHandler()).getBeanType() == RootController.class,
                        "production RootController handles " + contextPath + "/agent/");
                MockHttpServletResponse rootResponse = mvc.perform(MockMvcRequestBuilders.get(contextPath + "/agent/")
                        .contextPath(contextPath)).andReturn().getResponse();
                check(rootResponse.getStatus() == 302
                        && (contextPath + "/agent/index.html").equals(rootResponse.getRedirectedUrl()),
                        "anonymous root handler redirects to the Agent UI");
                check(mvc.perform(MockMvcRequestBuilders.get(contextPath + "/agent")
                        .contextPath(contextPath)).andReturn().getResponse().getStatus() == 404,
                        "bare Agent root has no public handler");
            }
            check(mvc.perform(MockMvcRequestBuilders.get("/DocSystem/agent/health")
                    .contextPath("/DocSystem")).andReturn().getResponse().getStatus() == 200,
                    "anonymous health request reaches handler without redirect");
            check(mvc.perform(MockMvcRequestBuilders.post("/DocSystem/agent/execute")
                    .contextPath("/DocSystem").header("Host", "localhost:8110")
                    .header("Referer", "http://localhost:8110/").header("X-Requested-With", "XMLHttpRequest")
                    .header("X-API-Key", "offline-key")).andReturn().getResponse().getStatus() == 401,
                    "actual DispatcherServlet rejects origin and API-key bypasses");
            MockHttpSession session = new MockHttpSession();
            User user = new User();
            user.setName("offline-user");
            session.setAttribute("login_user", user);
            check(mvc.perform(MockMvcRequestBuilders.post("/DocSystem/agent/execute")
                    .contextPath("/DocSystem").session(session)).andReturn().getResponse().getStatus() == 200,
                    "actual DispatcherServlet accepts shared DocSys session");
            check(mvc.perform(MockMvcRequestBuilders.post("/DocSystem/agent/execute.json")
                    .contextPath("/DocSystem").session(session)).andReturn().getResponse().getStatus() == 429,
                    "Spring suffix mapping cannot bypass execution limits");
            for (String path : new String[] {"/agent/confirm", "/agent/stop"}) {
                check(mvc.perform(MockMvcRequestBuilders.post("/DocSystem" + path)
                        .contextPath("/DocSystem").session(session)).andReturn().getResponse().getStatus() == 200,
                        "control handler remains reachable with empty bucket: " + path);
            }
            System.out.println("TestAgentMvcRegistration: " + checks + " checks passed");
        } finally {
            context.close();
        }
    }

    @RestController
    public static class OfflineController {
        @GetMapping("/agent/health")
        public String health() { return "UP"; }

        @PostMapping({"/agent/execute", "/agent/stream", "/agent/confirm", "/agent/stop"})
        public String execute() { return "OK"; }

        @RequestMapping("/legacy")
        public String legacy() { return "OK"; }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
