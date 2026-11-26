package com.DocSystem.agent.learning.controller;

import com.DocSystem.agent.learning.entity.Recommendation;
import com.DocSystem.agent.learning.entity.UserProfile;
import com.DocSystem.agent.learning.service.CollaborativeFilteringService;
import com.DocSystem.agent.learning.service.Experience;
import com.DocSystem.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Exercises the production controller through Spring MVC without repositories or interceptors. */
public class TestLearningControllerUserBoundary {
    private static final String BASE = "/agent/api/learning";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static int checks;

    public static void main(String[] args) throws Exception {
        FakeLearningService service = new FakeLearningService();
        LearningController controller = new LearningController();
        ReflectionTestUtils.setField(controller, "learningService", service);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        MockHttpSession alice = session(101, "alice", 0);
        MockHttpSession bob = session(202, "bob", 0);
        MockHttpSession admin = session(1, "admin", 1);

        testAuthentication(mvc, service);
        testOwnership(mvc, service, alice, bob, admin);
        testSessionAuthority(mvc, service, alice, bob, admin);
        testRecommendations(mvc, service, alice, bob);
        testAdminInitialization(mvc, service, alice, bob, admin);
        testErrorPrivacy(mvc, service, alice, admin);
        System.out.println("TestLearningControllerUserBoundary: " + checks + " checks passed");
    }

    private static void testAuthentication(MockMvc mvc, FakeLearningService service) throws Exception {
        MockHttpSession wrongType = new MockHttpSession();
        wrongType.setAttribute("login_user", "admin");
        for (MockHttpSession unauthenticated : new MockHttpSession[] {null, new MockHttpSession(),
                wrongType, session(1, null, 2), session(1, "  ", 2)}) {
            int before = service.calls;
            for (String path : new String[] {"/profile", "/recommend", "/health"}) {
                response(mvc, get(BASE + path).param("userId", "alice")
                        .header("X-User-Id", "alice").header("X-API-Key", "offline-key"),
                        unauthenticated, 401);
            }
            for (String path : new String[] {"/user/register", "/behavior/tag", "/experience", "/init"}) {
                response(mvc, post(BASE + path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"alice\",\"role\":\"admin\",\"success\":true}"), unauthenticated, 401);
            }
            check(service.calls == before, "unauthenticated calls never reach the learning service");
        }
    }

    private static void testOwnership(MockMvc mvc, FakeLearningService service,
                                      MockHttpSession alice, MockHttpSession bob, MockHttpSession admin) throws Exception {
        for (MockHttpSession current : new MockHttpSession[] {alice, bob, admin}) {
            String ownName = ((User) current.getAttribute("login_user")).getName();
            String otherName = "alice".equals(ownName) ? "bob" : "alice";
            for (String path : new String[] {"/profile", "/recommend"}) {
                int before = service.calls;
                response(mvc, get(BASE + path).param("userId", otherName), current, 403);
                response(mvc, get(BASE + path).param("userId", ""), current, 403);
                check(service.calls == before, "cross-user reads are blocked before service access");
                for (boolean legacyParameter : new boolean[] {false, true}) {
                    MockHttpServletRequestBuilder request = get(BASE + path);
                    if (legacyParameter) request.param("userId", ownName);
                    JsonNode body = response(mvc, request, current, 200);
                    check(ownName.equals(body.path("userId").asText())
                            && ownName.equals(service.lastUserId), "reads use the session username");
                }
            }
            for (String path : new String[] {"/user/register", "/behavior/tag", "/experience"}) {
                int before = service.calls;
                response(mvc, post(BASE + path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + otherName + "\"}"), current, 403);
                response(mvc, post(BASE + path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":202}"), current, 403);
                check(service.calls == before, "even admins cannot write another user's learning data");
            }
        }
    }

    private static void testSessionAuthority(MockMvc mvc, FakeLearningService service,
                                           MockHttpSession alice, MockHttpSession bob, MockHttpSession admin) throws Exception {
        for (MockHttpSession current : new MockHttpSession[] {alice, bob, admin,
                session(2, "root", 2), session(303, "untyped", null)}) {
            User user = (User) current.getAttribute("login_user");
            int permission = user.getType() == null ? 0 : user.getType();
            user.setRole(2);
            for (boolean legacyParameter : new boolean[] {false, true}) {
                String identity = legacyParameter ? "\"userId\":\"" + user.getName() + "\"," : "";
                response(mvc, post(BASE + "/user/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + identity + "\"role\":\"admin\",\"tenantId\":\"other-tenant\","
                                + "\"departmentId\":\"privileged-department\",\"permissionLevel\":999}"), current, 200);
                check(user.getName().equals(service.lastUserId) && service.lastTenantId == null
                                && service.departmentId == null && service.permissionLevel == permission
                                && (permission >= 1 ? "admin" : "user").equals(service.role),
                        "registration derives identity and authority only from login_user.type");
                response(mvc, post(BASE + "/behavior/tag").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + identity + "\"tenantId\":\"other-tenant\",\"tag\":\"own-tag\"}"), current, 200);
                check(user.getName().equals(service.lastUserId) && service.lastTenantId == null
                        && "own-tag".equals(service.tag), "behavior uses the current owner and no claimed tenant");
                response(mvc, post(BASE + "/experience").contentType(MediaType.APPLICATION_JSON)
                        .content("{" + identity + "\"tenantId\":\"other-tenant\",\"intent\":\"search\","
                                + "\"success\":true,\"taskInput\":\"own-query\",\"taskOutput\":\"own-result\",\"rating\":4}"), current, 200);
                Experience experience = service.experiences.get(user.getName());
                check(service.lastTenantId == null && user.getName().equals(experience.getUserId())
                        && "own-query".equals(experience.getTaskInput())
                        && "own-result".equals(experience.getTaskOutput())
                        && experience.isSuccess() && experience.getRating() == 4, "experience is recorded for its session owner");
            }
            JsonNode profile = response(mvc, get(BASE + "/profile"), current, 200);
            check(profile.path("tenantId").isNull() && profile.path("departmentId").isNull()
                    && profile.path("permissionLevel").asInt() == permission
                    && (permission >= 1 ? "admin" : "user").equals(profile.path("roles").get(0).asText()),
                    "profile does not repeat historical client-supplied permissions");
            response(mvc, get(BASE + "/health"), current, 200);
        }
        check(service.experiences.get("alice") != service.experiences.get("bob"),
                "two users have independent experience records");
        service.missingProfile = true;
        JsonNode missing = response(mvc, get(BASE + "/profile"), alice, 200);
        check(!missing.path("exists").asBoolean() && "alice".equals(missing.path("userId").asText()),
                "missing profile keeps the existing response contract");
        service.missingProfile = false;
    }

    private static void testRecommendations(MockMvc mvc, FakeLearningService service,
                                             MockHttpSession alice, MockHttpSession bob) throws Exception {
        for (MockHttpSession current : new MockHttpSession[] {alice, bob}) {
            JsonNode body = response(mvc, get(BASE + "/recommend").param("limit", "3"), current, 200);
            JsonNode recommendation = body.path("recommendations").get(0);
            check(service.limit == 3 && body.path("count").asInt() == 1
                    && "search".equals(recommendation.path("intent").asText())
                    && recommendation.path("confidenceScore").asDouble() == 0.8, "recommendation summaries preserve scores and limit");
            check(recommendation.path("actions").size() == 0 && recommendation.path("sourceUserIds").size() == 0
                    && !body.toString().contains("PRIVATE"), "recommendations never expose another user's results or identity");
            check(service.recommendation.getActions().size() == 1 && service.recommendation.getSourceUserIds().size() == 1,
                    "response projection does not mutate service recommendations");
        }
    }

    private static void testAdminInitialization(MockMvc mvc, FakeLearningService service,
                                               MockHttpSession alice, MockHttpSession bob, MockHttpSession admin) throws Exception {
        int before = service.calls;
        for (MockHttpSession current : new MockHttpSession[] {alice, bob, session(303, "untyped", null)}) {
            response(mvc, post(BASE + "/init").param("role", "admin").param("type", "2"), current, 403);
        }
        check(service.calls == before && service.initCalls == 0, "ordinary users cannot initialize sample data");
        response(mvc, post(BASE + "/init"), admin, 200);
        response(mvc, post(BASE + "/init"), session(2, "root", 2), 200);
        check(service.initCalls == 2, "both DocSys administrator types retain initialization access");
    }

    private static void testErrorPrivacy(MockMvc mvc, FakeLearningService service,
                                         MockHttpSession alice, MockHttpSession admin) throws Exception {
        service.fail = true;
        for (String path : new String[] {"/profile", "/recommend"}) {
            check(!response(mvc, get(BASE + path), alice, 500).toString().contains("PRIVATE"),
                    "read errors do not disclose service exception details");
        }
        for (String path : new String[] {"/user/register", "/behavior/tag", "/experience", "/init"}) {
            check(!response(mvc, post(BASE + path).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"success\":true}"), admin, 500).toString().contains("PRIVATE"),
                    "write errors do not disclose service exception details");
        }
    }

    private static MockHttpSession session(int id, String name, Integer type) {
        User user = new User();
        user.setId(id);
        user.setName(name);
        user.setType(type);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user);
        return session;
    }

    private static JsonNode response(MockMvc mvc, MockHttpServletRequestBuilder request,
                                     MockHttpSession session, int status) throws Exception {
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andReturn();
        MockHttpServletResponse response = result.getResponse();
        check(response.getStatus() == status, result.getRequest().getRequestURI() + " expected HTTP " + status
                + ", got " + response.getStatus());
        if (session == null) check(result.getRequest().getSession(false) == null, "authentication never creates a session");
        return JSON.readTree(response.getContentAsString());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class FakeLearningService extends CollaborativeFilteringService {
        int calls, initCalls, limit, permissionLevel;
        String lastUserId, lastTenantId, role, departmentId, tag;
        boolean missingProfile, fail;
        final Map<String, Experience> experiences = new HashMap<>();
        final Recommendation recommendation = Recommendation.builder().intent("search").confidenceScore(0.8)
                .reason("Popular search feature").actions(Arrays.asList("PRIVATE-other-user-result"))
                .sourceUserIds(Arrays.asList("PRIVATE-other-user")).build();

        private void called(String userId, String tenantId) {
            calls++;
            lastUserId = userId;
            lastTenantId = tenantId;
            if (fail) throw new IllegalStateException("PRIVATE-other-user-query-and-result");
        }

        @Override
        public List<Recommendation> recommend(String userId, int limit) {
            called(userId, null);
            this.limit = limit;
            return Collections.singletonList(recommendation);
        }

        @Override
        public UserProfile getUserProfile(String userId) {
            called(userId, null);
            if (missingProfile) return null;
            UserProfile profile = new UserProfile(userId, "untrusted-legacy-tenant");
            profile.addRole("admin");
            profile.setPermissionLevel(999);
            profile.setDepartmentId("untrusted-legacy-department");
            return profile;
        }

        @Override
        public void registerUser(String userId, String tenantId, String role, String departmentId, Integer permissionLevel) {
            called(userId, tenantId);
            this.role = role;
            this.departmentId = departmentId;
            this.permissionLevel = permissionLevel;
        }

        @Override
        public void recordBehaviorTag(String userId, String tenantId, String tag) {
            called(userId, tenantId);
            this.tag = tag;
        }

        @Override
        public void recordExperience(String userId, String tenantId, Experience experience) {
            called(userId, tenantId);
            experiences.put(userId, experience);
        }

        @Override
        public void initSampleData() {
            called(null, null);
            initCalls++;
        }
    }
}
