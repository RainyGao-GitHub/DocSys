package com.DocSystem.agent.tool;

import com.DocSystem.common.ActionContext;
import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.CommonAction.CommonAction;
import com.DocSystem.common.ErrorCode;
import com.DocSystem.common.Log;
import com.DocSystem.common.OfficeDocWriter;
import com.DocSystem.common.OfficeStructure;
import com.DocSystem.common.Path;
import com.DocSystem.common.entity.License;
import com.DocSystem.common.entity.ReposAccess;
import com.DocSystem.controller.DocController;
import com.DocSystem.entity.Doc;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.springframework.web.multipart.MultipartFile;
import util.ReturnAjax;

/** Real Office handlers and byte readback, with temporary storage and fake access/commit dependencies. */
public class TestOfficeWriteVerificationController {
    private static int pass;
    private static int fail;
    private enum Mode { EXACT, TRUNCATED, MODIFIED, NULL_READ, THROW_READ, SAVE_FAILED }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            java.nio.file.Path environment = Files.createTempDirectory("docsys-office-verification-");
            java.nio.file.Path resources = Files.createDirectories(environment.resolve("webapps/DocSystem/WEB-INF/classes"));
            Files.write(resources.resolve("docSysConfig.properties"),
                    ("MxsDocDataRoot=" + environment.resolve("data") + "/\nredisEn=0\n").getBytes(StandardCharsets.UTF_8));
            String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
            URL[] urls = new URL[entries.length];
            for (int i = 0; i < entries.length; i++) urls[i] = new File(entries[i]).toURI().toURL();
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try (URLClassLoader isolated = new URLClassLoader(urls, null) {
                @Override public URL getResource(String name) {
                    try { return "/".equals(name) ? resources.toUri().toURL() : super.getResource(name); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                }
            }) {
                Thread.currentThread().setContextClassLoader(isolated);
                isolated.loadClass(TestOfficeWriteVerificationController.class.getName()).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[]{environment.toString()});
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
                try (Stream<java.nio.file.Path> files = Files.walk(environment)) {
                    for (java.nio.file.Path file : (Iterable<java.nio.file.Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
                }
            }
            return;
        }
        java.nio.file.Path environment = new File(args[0]).toPath();
        MockServletContext servlet = new MockServletContext() {
            @Override public String getRealPath(String path) { return environment.resolve("webapps/DocSystem").toString() + "/"; }
        };
        StaticWebApplicationContext context = new StaticWebApplicationContext();
        context.setServletContext(servlet);
        ContextLoader loader = new ContextLoader(context);
        loader.initWebApplicationContext(servlet);
        Log.logLevel = 4;
        BaseFunction.systemLicenseInfo = new License();
        try {
            check("controller data root is isolated", (environment.resolve("data") + "/").equals(
                    util.ReadProperties.read("docSysConfig.properties", "MxsDocDataRoot")));
                for (String ext : new String[]{"docx", "xlsx", "pptx"}) {
                    for (Mode mode : Mode.values()) run(environment, ext, mode);
                }
            permissionFailure(environment);
        } finally {
            loader.closeWebApplicationContext(servlet);
        }
        System.out.println("TestOfficeWriteVerificationController: " + pass + " passed, " + fail + " failed");
        if (fail > 0) throw new AssertionError("Office controller verification checks failed: " + fail);
    }

    private static void run(java.nio.file.Path environment, String ext, Mode mode) throws Exception {
        String label = "write" + " " + ext + " " + mode;
        Harness h = new Harness(environment.resolve("fixtures/" + "write-" + ext + "-" + mode));
        h.mode = mode;
        String name = "report." + ext;
        JSONObject result;
        try {
            result = h.invoke(name, spec(ext));
        } catch (RuntimeException exception) {
            check(label + " contains post-save read exceptions in an UNVERIFIED response", false);
            check(label + " write already reached the temporary file before exception",
                    h.writes == 1 && h.generated != null && Files.exists(h.file(name))
                    && Arrays.equals(h.generated, Files.readAllBytes(h.file(name))));
            return;
        }
        check(label + " only attempts one business save", h.writes == 1);
        check(label + " creates an entry only for new files", h.creates == 1);
        if (mode == Mode.SAVE_FAILED) {
            check(label + " remains a business failure without verification", "fail".equals(result.getString("status"))
                    && ErrorCode.INTERNAL.equals(result.getString("errorCode"))
                    && !(result.get("data") instanceof JSONObject && result.getJSONObject("data").containsKey("verification")));
            check(label + " never runs post-save readback", h.postReads == 0 && h.actions == 0);
            return;
        }
        check(label + " keeps the acknowledged write successful", "ok".equals(result.getString("status")));
        check(label + " reads once after save and before response", h.postReads == 1 && h.actions == 1);
        check(label + " does not load an editing source", h.sourceReads == 0);
        JSONObject data = result.getJSONObject("data");
        JSONObject verification = data == null ? null : data.getJSONObject("verification");
        boolean verified = mode == Mode.EXACT;
        check(label + " publishes explicit binary readback evidence", verification != null
                && verification.getBooleanValue("writeAcknowledged")
                && "SERVER_BINARY_READBACK".equals(verification.getString("evidence"))
                && (verified ? "VERIFIED" : "UNVERIFIED").equals(verification.getString("status"))
                && (verified ? "EXACT_BINARY_MATCH" : "PERSISTED_BYTES_NOT_CONFIRMED").equals(verification.getString("reason")));
        check(label + " helper accepts actual endpoint evidence", ToolWriteVerifier.verifyOfficeWrite(91, "", name, result).status
                == (verified ? ToolWriteVerifier.Status.VERIFIED : ToolWriteVerifier.Status.UNVERIFIED));
        if (mode == Mode.EXACT) {
            check(label + " actual persisted bytes equal generated bytes", Arrays.equals(h.generated, Files.readAllBytes(h.file(name))));
            String structure = OfficeStructure.inspect(ext, Files.readAllBytes(h.file(name))).toJSONString();
            check(label + " readback structure contains requested content", structure.contains("before"));
        } else if (mode == Mode.TRUNCATED || mode == Mode.MODIFIED) {
            check(label + " deliberately changed the actual persisted file", !Arrays.equals(h.generated, Files.readAllBytes(h.file(name))));
        }
        check(label + " verification never exposes private read exception data",
                verification != null && !verification.toJSONString().contains("PRIVATE"));
    }

    private static void permissionFailure(java.nio.file.Path environment) throws Exception {
        Harness h = new Harness(environment.resolve("fixtures/denied"));
        h.allowed = false;
        JSONObject result = h.invoke("a.docx", spec("docx"));
        check("permission failure never reaches writes or readback",
                "fail".equals(result.getString("status")) && ErrorCode.NO_PERMISSION.equals(result.getString("errorCode"))
                && h.creates == 0 && h.writes == 0 && h.postReads == 0 && h.sourceReads == 0);
    }

    private static JSONObject spec(String ext) {
        if ("docx".equals(ext)) return JSON.parseObject("{paragraphs:['before','keep']}");
        if ("xlsx".equals(ext)) return JSON.parseObject("{sheet:'Sheet A',rows:[['before',1]]}");
        return JSON.parseObject("{slides:[{title:'before'}]}");
    }

    private static void check(String label, boolean condition) {
        if (condition) { pass++; System.out.println("[PASS] " + label); }
        else { fail++; System.out.println("[FAIL] " + label); }
    }

    private static class Harness extends DocController {
        final Repos repos = new Repos();
        Mode mode = Mode.EXACT;
        boolean allowed = true;
        int creates, writes, sourceReads, postReads, actions;
        byte[] generated;

        Harness(java.nio.file.Path root) throws Exception {
            Files.createDirectories(root);
            repos.setId(91);
            repos.setName("verification-test");
            repos.setPath(root.toString() + "/");
            repos.setType(0);
            repos.setVerCtrl(0);
            repos.setIsRemote(0);
            repos.encryptType = 0;
            repos.isBusy = false;
        }

        java.nio.file.Path file(String name) { return new File(Path.getReposRealPath(repos), name).toPath(); }

        void current(String name, byte[] bytes) throws Exception {
            Files.createDirectories(file(name).getParent());
            Files.write(file(name), bytes);
        }

        JSONObject invoke(String name, JSONObject spec) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            MockHttpServletResponse response = new MockHttpServletResponse();
            agentWriteOffice(91, "", name, spec.toJSONString(), null, new MockHttpSession(), request, response);
            try { return JSON.parseObject(response.getContentAsString()); }
            catch (Exception e) { throw new IllegalStateException(e); }
        }

        @Override public Repos getReposEx(Integer id) { return repos; }

        @Override
        protected ReposAccess checkAndGetAccessInfo(Integer shareId, HttpSession session, HttpServletRequest request,
                HttpServletResponse response, Integer reposId, String path, String name, boolean force, ReturnAjax rt) {
            if (!allowed) { rt.setError("Synthetic permission denial", ErrorCode.NO_PERMISSION); return null; }
            User user = new User(); user.setId(7); user.setName("test-user");
            ReposAccess access = new ReposAccess(); access.setAccessUser(user); access.setAccessUserId(7); return access;
        }

        @Override
        protected boolean checkHiddenFileAccess(Repos repos, String root, String path, String name, ReturnAjax rt) { return true; }

        @Override protected Doc docSysGetDoc(Repos repos, Doc doc, boolean remote) { return fsGetDoc(repos, doc); }

        @Override
        protected int addDoc(Repos repos, Doc doc, MultipartFile upload, Integer chunks, Long chunkSize, String chunkPath,
                String message, String author, User user, ReturnAjax rt, ActionContext context) {
            creates++;
            try { current(doc.getName(), new byte[0]); return 1; }
            catch (Exception e) { throw new IllegalStateException(e); }
        }

        @Override
        protected boolean updateRealDocData(Repos repos, Doc doc, byte[] data, String message, String author, User user,
                ReturnAjax rt, List<CommonAction> actions, HttpServletRequest request, String event, String subEvent, String eventName, String queryId) {
            writes++;
            generated = data.clone();
            if (mode == Mode.SAVE_FAILED) { rt.setError("Synthetic save failure", ErrorCode.INTERNAL); return false; }
            byte[] saved = data;
            if (mode == Mode.TRUNCATED) saved = Arrays.copyOf(data, data.length / 2);
            if (mode == Mode.MODIFIED) { saved = data.clone(); saved[saved.length - 1] ^= 1; }
            return super.saveRealDocDataEx(repos, doc, saved, rt);
        }

        @Override
        protected byte[] readRealDocData(Repos repos, Doc doc) {
            if (writes == 0) sourceReads++;
            else {
                postReads++;
                if (mode == Mode.NULL_READ) return null;
                if (mode == Mode.THROW_READ) throw new IllegalStateException("PRIVATE_READBACK_FAILURE");
            }
            return super.readRealDocData(repos, doc);
        }

        @Override protected void deleteTmpRealDocContent(Repos repos, Doc doc, User user) { }

        @Override public boolean executeCommonActionList(List<CommonAction> actions, ReturnAjax rt) {
            this.actions++;
            if (!actions.isEmpty()) throw new AssertionError("Fake save must not schedule real commit actions");
            return true;
        }
    }
}
