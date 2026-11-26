package com.DocSystem.agent.tool;

import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.ErrorCode;
import com.DocSystem.common.Log;
import com.DocSystem.common.OfficeDocWriter;
import com.DocSystem.common.OfficeStructure;
import com.DocSystem.common.Path;
import com.DocSystem.common.entity.CommitLog;
import com.DocSystem.common.entity.License;
import com.DocSystem.common.entity.RemoteStorageConfig;
import com.DocSystem.common.entity.ReposAccess;
import com.DocSystem.controller.DocController;
import com.DocSystem.entity.Doc;
import com.DocSystem.entity.DocAuth;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;
import util.ReturnAjax;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Runs the real getDoc controller with in-memory access/history dependencies and temporary files. */
public class TestHistoryDocContent {
    private static int pass;
    private static int fail;

    private static void check(String label, boolean condition) {
        if (condition) {
            pass++;
            System.out.println("[PASS] " + label);
        } else {
            fail++;
            System.out.println("[FAIL] " + label);
        }
    }

    private static void error(String label, JSONObject result, String code) {
        check(label + " returns " + code,
                "fail".equals(result.getString("status")) && code.equals(result.getString("errorCode")));
        check(label + " never returns current content", !result.toJSONString().contains("CURRENT-CONTENT"));
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            java.nio.file.Path environment = Files.createTempDirectory("docsys-history-env-");
            java.nio.file.Path resources = Files.createDirectories(environment.resolve("webapps/DocSystem/WEB-INF/classes"));
            Files.write(resources.resolve("docSysConfig.properties"),
                    ("MxsDocDataRoot=" + environment.resolve("data") + "/\nredisEn=0\n").getBytes(StandardCharsets.UTF_8));
            String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
            URL[] urls = new URL[entries.length];
            for (int i = 0; i < entries.length; i++) urls[i] = new File(entries[i]).toURI().toURL();
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try (URLClassLoader isolated = new URLClassLoader(urls, null) {
                @Override
                public URL getResource(String name) {
                    try {
                        return "/".equals(name) ? resources.toUri().toURL() : super.getResource(name);
                    } catch (Exception e) { throw new IllegalStateException(e); }
                }
            }) {
                Thread.currentThread().setContextClassLoader(isolated);
                isolated.loadClass(TestHistoryDocContent.class.getName()).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[]{environment.resolve("webapps/DocSystem").toString()});
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
                try (Stream<java.nio.file.Path> files = Files.walk(environment)) {
                    for (java.nio.file.Path file : (Iterable<java.nio.file.Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(file);
                }
            }
            return;
        }
        Log.logLevel = 4;
        MockServletContext servletContext = new MockServletContext() {
            @Override
            public String getRealPath(String path) { return args[0] + "/"; }
        };
        StaticWebApplicationContext context = new StaticWebApplicationContext();
        context.setServletContext(servletContext);
        ContextLoader loader = new ContextLoader(context);
        loader.initWebApplicationContext(servletContext);
        BaseFunction.systemLicenseInfo = new License();
        java.nio.file.Path root = Files.createTempDirectory("docsys-history-controller-");
        try {
            check("controller initialization uses a temporary data root",
                    new File(args[0]).toPath().getParent().getParent().resolve("data").toString().concat("/")
                    .equals(util.ReadProperties.read("docSysConfig.properties", "MxsDocDataRoot")));
            contentAndCache(root);
            invalidRequests(root);
            missingSnapshots(root);
            permissions(root);
            officeCache(root);
            structureContent(root);
            structureHistory(root);
            structurePermissions(root);
            structureInvalidRequests(root);
            structurePagination(root);
            structureFileSize(root);
        } finally {
            loader.closeWebApplicationContext(servletContext);
            try (Stream<java.nio.file.Path> files = Files.walk(root)) {
                for (java.nio.file.Path file : (Iterable<java.nio.file.Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(file);
                }
            }
        }
        System.out.println("======== TestHistoryDocContent: " + pass + " passed, " + fail + " failed ========");
        if (fail > 0) System.exit(1);
    }

    private static void contentAndCache(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("content"));
        h.current("a.txt", "CURRENT-CONTENT");
        JSONObject data = h.read("a.txt", "100", 1).getJSONObject("data");
        check("historical text comes from checkout", "HISTORY-CONTENT".equals(data.getString("docText")));
        check("response identifies requested commit", "100".equals(data.getString("revision")));
        check("snapshot root replaces current root", data.getString("localRootPath").contains("/History/rdata/100/"));
        check("snapshot size comes from checked-out file", data.getLongValue("size") == h.snapshot.length);
        check("historical response excludes drafts and notes", data.get("tmpDocText") == null
                && data.get("content") == null && data.get("tmpContent") == null && h.draftReads == 0 && h.noteReads == 0);
        check("checkout uses exact commit without deleted entries", h.exactCheckout);
        h.read("a.txt", "100", 1);
        check("second read reuses commit cache", h.checkouts == 1);
        Files.delete(new File(Path.getReposRealPath(h.repos), "a.txt").toPath());
        data = h.read("a.txt", "100", 1).getJSONObject("data");
        check("current deletion does not prevent historical read", "HISTORY-CONTENT".equals(data.getString("docText")));
        h.current("a.txt", "CURRENT-CONTENT");
        data = h.read("a.txt", null, 3).getJSONObject("data");
        check("omitted commit retains current text", "CURRENT-CONTENT".equals(data.getString("docText")));
        check("current drafts and notes remain available", "CURRENT-DRAFT".equals(data.getString("tmpDocText"))
                && "CURRENT-NOTE".equals(data.getString("content")) && "CURRENT-NOTE-DRAFT".equals(data.getString("tmpContent")));

        h.snapshot = new byte[0];
        data = h.read("empty.txt", "101", 1).getJSONObject("data");
        check("real empty snapshot succeeds", "".equals(data.getString("docText")) && data.getLongValue("size") == 0);
        h.snapshot = new byte[]{1, 2, 3};
        data = h.read("a.zip", "102", 1).getJSONObject("data");
        check("binary snapshot has metadata without invented text", data.get("docText") == null && data.getLongValue("size") == 3);
    }

    private static void invalidRequests(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("invalid"));
        h.current("a.txt", "CURRENT-CONTENT");
        for (String id : new String[]{"", " ", "../100", "100/../../current", "100\\current", "%2e%2e", "-1", "HEAD", "9223372036854775808"}) {
            error("invalid commit " + id, h.read("a.txt", id, 1), ErrorCode.INVALID_PARAM);
        }
        check("invalid IDs never query snapshots", h.metadataReads == 0 && h.checkouts == 0);
        check("invalid IDs never create history cache", !new File(h.repos.getPath(), "91/tmp/History").exists());
        for (Integer docType : new Integer[]{null, 0, 2, 3}) {
            error("unsupported historical docType " + docType, h.read("a.txt", "100", docType), ErrorCode.INVALID_PARAM);
        }
        h.repos.setType(4);
        error("front repository", h.read("a.txt", "100", 1), ErrorCode.INVALID_PARAM);
        h.repos.setType(0);
        h.legacy = true;
        h.repos.setVerCtrl(2);
        error("abbreviated Git hash", h.read("a.txt", "abcdef", 1), ErrorCode.INVALID_PARAM);
        String hash = "0123456789abcdef0123456789abcdef01234567";
        JSONObject data = h.read("a.txt", hash, 1).getJSONObject("data");
        check("legacy Git accepts complete hash", data != null && hash.equals(data.getString("revision")));
        h.repos.setVerCtrl(1);
        data = h.read("a.txt", "123", 1).getJSONObject("data");
        check("legacy SVN accepts numeric revision", data != null && "123".equals(data.getString("revision")));
        h.legacy = false;
        h.repos.setVerCtrl(2);
        error("new-format Git requires ledger ID", h.read("a.txt", hash, 1), ErrorCode.INVALID_PARAM);
    }

    private static void missingSnapshots(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("missing"));
        h.current("a.txt", "CURRENT-CONTENT");
        h.commitExists = false;
        error("unknown commit", h.read("a.txt", "100", 1), ErrorCode.DOC_NOT_FOUND);
        h.commitExists = true;
        for (Integer status : new Integer[]{null, 0, -1}) {
            h.snapshotStatus = status;
            error("unsaved snapshot " + status, h.read("a.txt", "100", 1), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
        }
        h.snapshotStatus = 200;
        h.storageExists = false;
        error("missing snapshot configuration", h.read("a.txt", "100", 1), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
        h.storageExists = true;
        h.offset = null;
        error("disk snapshot without offset", h.read("a.txt", "100", 1), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
        h.offset = "saved/";
        h.versionedStorage = true;
        h.storageRevision = null;
        error("version storage without revision", h.read("a.txt", "100", 1), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
        h.storageRevision = "abc";
        h.versionedStorage = false;
        h.metadataExists = false;
        error("missing historical metadata", h.read("a.txt", "100", 1), ErrorCode.DOC_NOT_FOUND);
        h.metadataExists = true;
        h.historicalType = 0;
        error("file absent in selected version", h.read("a.txt", "100", 1), ErrorCode.DOC_NOT_FOUND);
        h.historicalType = 2;
        error("historical directory", h.read("a.txt", "100", 1), ErrorCode.INVALID_PARAM);
        h.historicalType = 1;
        h.checkoutMode = 1;
        error("checkout failure", h.read("a.txt", "100", 1), ErrorCode.INTERNAL);
        h.checkoutMode = 2;
        error("checkout reports success without file", h.read("a.txt", "101", 1), ErrorCode.INTERNAL);
        h.checkoutMode = 3;
        error("checkout leaves directory", h.read("a.txt", "102", 1), ErrorCode.INTERNAL);
        h.checkoutMode = 4;
        error("failed checkout leaves partial file", h.read("a.txt", "103", 1), ErrorCode.INTERNAL);
        h.checkoutMode = 0;
        JSONObject data = h.read("a.txt", "103", 1).getJSONObject("data");
        check("failed partial file is never reused", data != null && "HISTORY-CONTENT".equals(data.getString("docText")));
        h.checkoutMode = 5;
        error("checkout throws after writing partial file", h.read("a.txt", "106", 1), ErrorCode.INTERNAL);
        h.checkoutMode = 0;
        data = h.read("a.txt", "106", 1).getJSONObject("data");
        check("exception does not leave reusable partial cache", data != null && "HISTORY-CONTENT".equals(data.getString("docText")));
        h.readFails = true;
        error("text reader fails on nonempty snapshot", h.read("a.txt", "104", 1), ErrorCode.INTERNAL);
        h.legacy = true;
        h.repos.setVerCtrl(0);
        error("legacy repository without snapshots", h.read("a.txt", "105", 1), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
    }

    private static void permissions(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("permissions"));
        h.loggedIn = false;
        error("anonymous request", h.read("a.txt", "100", 1), ErrorCode.NOT_LOGIN);
        h.loggedIn = true;
        h.allowed = false;
        error("no current read permission", h.read("a.txt", "100", 1), ErrorCode.NO_PERMISSION);
        h.allowed = true;
        h.passwordAllowed = false;
        error("access password denied", h.read("a.txt", "100", 1), ErrorCode.NO_PERMISSION);
        h.passwordAllowed = true;
        h.hiddenAllowed = false;
        error("hidden entry denied", h.read("a.txt", "100", 1), ErrorCode.NO_PERMISSION);
        check("access denial happens before history lookup", h.metadataReads == 0 && h.checkouts == 0);
    }

    private static void officeCache(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("office"));
        h.current("a.docx", "CURRENT-CONTENT");
        JSONObject current = h.read("a.docx", null, 1).getJSONObject("data");
        String currentCache = h.officeCache;
        JSONObject old = h.read("a.docx", "100", 1).getJSONObject("data");
        check("Office current text remains current", "CURRENT-CONTENT".equals(current.getString("docText")));
        check("Office history text comes from snapshot", "HISTORY-CONTENT".equals(old.getString("docText")));
        check("Office cache is isolated by localRootPath", !currentCache.equals(h.officeCache));
        current = h.read("a.docx", null, 1).getJSONObject("data");
        check("history does not overwrite current Office cache", "CURRENT-CONTENT".equals(current.getString("docText")));
        h.officeFails = true;
        error("Office extraction fails", h.read("b.docx", "101", 1), ErrorCode.INTERNAL);
    }

    private static void structureContent(java.nio.file.Path root) throws Exception {
        for (String ext : new String[]{"docx", "xlsx", "pptx"}) {
            Harness h = new Harness(root.resolve("structure-current-" + ext));
            String name = "report." + ext;
            byte[] bytes = officeData(ext, "CURRENT-CONTENT");
            h.current("reports/" + name, bytes);
            JSONObject result = h.structure("reports/", name, null, null, null);
            // Compare wire JSON on both sides; decimal values deserialize as BigDecimal.
            JSONObject expected = JSON.parseObject(OfficeStructure.inspect(ext, bytes).toJSONString());
            expected.put("vid", 91);
            expected.put("path", "reports/");
            expected.put("name", name);
            check(ext + " current structure preserves coordinates and repository locator",
                    "ok".equals(result.getString("status")) && expected.equals(result.getJSONObject("data")));
            check(ext + " structure uses the binary reader, not flattened extraction", h.binaryReads == 1
                    && h.officeReads == 0 && h.draftReads == 0 && h.noteReads == 0);
            check(ext + " structure omits current document metadata and download payload",
                    result.get("dataEx") == null && !result.toJSONString().contains("localRootPath")
                    && !result.toJSONString().contains("tmpDocText") && !result.toJSONString().contains("commitId"));
            check(ext + " structure leaves original Office bytes unchanged", Arrays.equals(bytes,
                    Files.readAllBytes(new File(Path.getReposRealPath(h.repos), "reports/" + name).toPath())));
        }
    }

    private static void structureHistory(java.nio.file.Path root) throws Exception {
        for (String ext : new String[]{"docx", "xlsx", "pptx"}) {
            Harness h = new Harness(root.resolve("structure-history-" + ext));
            String name = "report." + ext;
            byte[] current = officeData(ext, "CURRENT-CONTENT");
            h.current(name, current);
            h.snapshot = officeData(ext, "HISTORY-CONTENT");
            JSONObject result = h.structure("", name, "200", "0", "1");
            JSONObject expected = JSON.parseObject(OfficeStructure.inspect(ext, h.snapshot, 0, 1).toJSONString());
            expected.put("vid", 91);
            expected.put("path", "");
            expected.put("name", name);
            expected.put("commitId", "200");
            check(ext + " historical structure comes from the exact snapshot",
                    "ok".equals(result.getString("status")) && expected.equals(result.getJSONObject("data"))
                    && h.exactCheckout && h.binaryRoot.contains("/History/rdata/200/"));
            JSONObject next = h.structure("", name, "200", "1", "2");
            check(ext + " historical continuation keeps revision and snapshot coordinates",
                    "ok".equals(next.getString("status")) && "200".equals(next.getJSONObject("data").getString("commitId"))
                    && JSON.parseObject(OfficeStructure.inspect(ext, h.snapshot, 1, 2).toJSONString()).getJSONArray("items")
                    .equals(next.getJSONObject("data").getJSONArray("items")) && h.checkouts == 1);
            check(ext + " historical structure never exposes current content or drafts",
                    !result.toJSONString().contains("CURRENT-CONTENT") && !next.toJSONString().contains("CURRENT-CONTENT")
                    && h.draftReads == 0 && h.noteReads == 0 && h.officeReads == 0);
            check(ext + " historical inspection does not modify current bytes", Arrays.equals(current,
                    Files.readAllBytes(new File(Path.getReposRealPath(h.repos), name).toPath())));
            Files.delete(new File(Path.getReposRealPath(h.repos), name).toPath());
            JSONObject cached = h.structure("", name, "200", "0", "1");
            check(ext + " deleted current file does not prevent cached historical structure",
                    "ok".equals(cached.getString("status")) && expected.equals(cached.getJSONObject("data")) && h.checkouts == 1);
        }
        Harness h = new Harness(root.resolve("structure-missing-history"));
        h.current("report.docx", officeData("docx", "CURRENT-CONTENT"));
        h.snapshot = officeData("docx", "HISTORY-CONTENT");
        h.commitExists = false;
        structureError("unknown structure snapshot", h.structure("", "report.docx", "201", null, null), ErrorCode.DOC_NOT_FOUND);
        h.commitExists = true;
        h.snapshotStatus = 0;
        structureError("unsaved structure snapshot", h.structure("", "report.docx", "202", null, null), ErrorCode.HISTORY_SNAPSHOT_UNAVAILABLE);
        h.snapshotStatus = 200;
        h.checkoutMode = 1;
        structureError("failed structure checkout", h.structure("", "report.docx", "203", null, null), ErrorCode.INTERNAL);
        check("missing snapshots never fall back to current binary content", h.binaryReads == 0);
    }

    private static void structurePermissions(java.nio.file.Path root) throws Exception {
        for (String commitId : new String[]{null, "300"}) {
            Harness h = new Harness(root.resolve("structure-permissions-" + commitId));
            h.current(".hidden.docx", officeData("docx", "CURRENT-CONTENT"));
            h.snapshot = officeData("docx", "HISTORY-CONTENT");
            h.loggedIn = false;
            structureError("anonymous structure " + commitId, h.structure("", ".hidden.docx", commitId, null, null), ErrorCode.NOT_LOGIN);
            h.loggedIn = true;
            h.allowed = false;
            structureError("no read permission for structure " + commitId, h.structure("", ".hidden.docx", commitId, null, null), ErrorCode.NO_PERMISSION);
            h.allowed = true;
            h.passwordAllowed = false;
            structureError("structure password denied " + commitId, h.structure("", ".hidden.docx", commitId, null, null), ErrorCode.NO_PERMISSION);
            h.passwordAllowed = true;
            h.hiddenAllowed = false;
            structureError("hidden structure denied " + commitId, h.structure("", ".hidden.docx", commitId, null, null), ErrorCode.NO_PERMISSION);
            check("structure denial precedes binary and snapshot reads " + commitId,
                    h.binaryReads == 0 && h.metadataReads == 0 && h.checkouts == 0 && h.officeReads == 0);
            h.hiddenAllowed = true;
            check("permitted hidden file is structurally readable " + commitId,
                    "ok".equals(h.structure("", ".hidden.docx", commitId, null, null).getString("status")));
            int reads = h.binaryReads;
            int metadata = h.metadataReads;
            h.hiddenAllowed = false;
            structureError("cached structure still checks hidden access " + commitId,
                    h.structure("", ".hidden.docx", commitId, null, null), ErrorCode.NO_PERMISSION);
            check("revoked hidden access never reads cached bytes " + commitId,
                    h.binaryReads == reads && h.metadataReads == metadata);
        }
    }

    private static void structureInvalidRequests(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("structure-invalid"));
        byte[] valid = officeData("docx", "CURRENT-CONTENT");
        for (String name : new String[]{"a.txt", "a.doc", "a.pdf"}) {
            h.current(name, valid);
            structureError("unsupported structure extension " + name, h.structure("", name, null, null, null), ErrorCode.INVALID_PARAM);
        }
        h.current("bad.docx", "CURRENT-CONTENT");
        structureError("malformed Office structure", h.structure("", "bad.docx", null, null, null), ErrorCode.INVALID_PARAM);
        h.current("empty.docx", new byte[0]);
        structureError("empty Office structure", h.structure("", "empty.docx", null, null, null), ErrorCode.INVALID_PARAM);
        h.current("wrong.xlsx", valid);
        structureError("mismatched Office package", h.structure("", "wrong.xlsx", null, null, null), ErrorCode.INVALID_PARAM);
        Files.createDirectories(new File(Path.getReposRealPath(h.repos), "folder.docx").toPath());
        int reads = h.binaryReads;
        structureError("directory structure", h.structure("", "folder.docx", null, null, null), ErrorCode.INVALID_PARAM);
        structureError("absent structure file", h.structure("", "missing.docx", null, null, null), ErrorCode.DOC_NOT_FOUND);
        check("directory and missing file do not reach binary reader", h.binaryReads == reads);
        h.current("a.docx", valid);
        h.repos.setType(4);
        structureError("front repository structure", h.structure("", "a.docx", null, null, null), ErrorCode.INVALID_PARAM);
        check("front repository structure never reads binary bytes", h.binaryReads == reads);
        h.repos.setType(0);
        h.binaryFails = true;
        structureError("binary structure reader failure", h.structure("", "a.docx", null, null, null), ErrorCode.INTERNAL);
        h.binaryFails = false;
        h.snapshot = "not an Office package".getBytes(StandardCharsets.UTF_8);
        structureError("malformed snapshot never falls back to current Office file",
                h.structure("", "a.docx", "400", null, null), ErrorCode.INVALID_PARAM);
    }

    private static void structurePagination(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("structure-pages"));
        byte[] bytes = officeData("docx", "CURRENT-CONTENT");
        h.current("a.docx", bytes);
        JSONArray expected = OfficeStructure.inspect("docx", bytes).getJSONArray("items");
        JSONArray joined = new JSONArray();
        int offset = 0;
        while (offset < expected.size()) {
            JSONObject result = h.structure("", "a.docx", null, String.valueOf(offset), "2");
            JSONObject page = result.getJSONObject("data");
            check("structure page envelope at " + offset, "ok".equals(result.getString("status"))
                    && page.getIntValue("offset") == offset && page.getIntValue("limit") == 2
                    && page.getIntValue("total") == expected.size() && page.getIntValue("indexBase") == 0);
            joined.addAll(page.getJSONArray("items"));
            offset = Math.min(offset + 2, expected.size());
            check("structure continuation boundary at " + offset, offset < expected.size()
                    ? Integer.valueOf(offset).equals(page.getInteger("nextOffset")) : !page.containsKey("nextOffset"));
        }
        check("controller pages retain original paragraph and table coordinates", expected.equals(joined));
        JSONObject end = h.structure("", "a.docx", null, String.valueOf(expected.size() + 1), "2").getJSONObject("data");
        check("structure offset past end returns an empty page", end.getJSONArray("items").isEmpty() && !end.containsKey("nextOffset"));
        JSONObject defaults = h.structure("", "a.docx", null, null, null).getJSONObject("data");
        check("controller structure defaults match the common interface", defaults.getIntValue("offset") == 0
                && defaults.getIntValue("limit") == OfficeStructure.DEFAULT_LIMIT);
        JSONObject maximum = h.structure("", "a.docx", null, "0", String.valueOf(OfficeStructure.MAX_LIMIT)).getJSONObject("data");
        check("maximum structure page size is accepted", maximum != null && expected.equals(maximum.getJSONArray("items")));
        for (String[] invalid : new String[][]{{"-1", "2"}, {"0", "0"}, {"0", "501"},
                {"bad", "2"}, {"0", "bad"}, {"2147483648", "2"}, {"", "2"}}) {
            structureError("invalid structure page " + Arrays.toString(invalid),
                    h.structure("", "a.docx", null, invalid[0], invalid[1]), ErrorCode.INVALID_PARAM);
        }
    }

    private static void structureFileSize(java.nio.file.Path root) throws Exception {
        Harness h = new Harness(root.resolve("structure-size"));
        final int limit = 20 * 1024 * 1024;
        byte[] atLimit = officeAtSize(officeData("docx", "HISTORY-CONTENT"), limit);
        h.current("at-limit.docx", atLimit);
        check("structure accepts a valid Office package at exactly 20 MiB",
                "ok".equals(h.structure("", "at-limit.docx", null, "0", "1").getString("status")));
        h.current("over-limit.docx", officeData("docx", "CURRENT-CONTENT"));
        try (RandomAccessFile file = new RandomAccessFile(new File(Path.getReposRealPath(h.repos), "over-limit.docx"), "rw")) {
            file.setLength(limit + 1L);
        }
        int reads = h.binaryReads;
        structureError("current Office package over 20 MiB",
                h.structure("", "over-limit.docx", null, null, null), ErrorCode.INVALID_PARAM);
        check("oversized current file is rejected before binary read", h.binaryReads == reads);
        h.snapshot = atLimit;
        check("historical size limit uses checked-out bytes instead of oversized current file",
                "ok".equals(h.structure("", "over-limit.docx", "500", "0", "1").getString("status")));
        h.current("small-current.docx", officeData("docx", "CURRENT-CONTENT"));
        h.snapshot = Arrays.copyOf(atLimit, limit + 1);
        reads = h.binaryReads;
        structureError("snapshot over 20 MiB with small current file",
                h.structure("", "small-current.docx", "501", null, null), ErrorCode.INVALID_PARAM);
        check("snapshot size check uses actual file size and precedes binary read", h.binaryReads == reads
                && Files.size(new File(Path.getReposTmpPathForHistory(h.repos, "501", true), "small-current.docx").toPath()) == limit + 1L);
    }

    private static byte[] officeData(String extension, String marker) {
        JSONObject spec;
        if ("docx".equals(extension)) {
            spec = JSON.parseObject("{paragraphs:['marker',{table:[['key','value']]},'tail']}");
            spec.getJSONArray("paragraphs").set(0, marker);
        } else if ("xlsx".equals(extension)) {
            spec = JSON.parseObject("{sheet:'Sheet A',rows:[['marker',7],['tail',true]]}");
            spec.getJSONArray("rows").getJSONArray(0).set(0, marker);
        } else {
            spec = JSON.parseObject("{slides:[{title:'marker',bullets:['body']}]}");
            spec.getJSONArray("slides").getJSONObject(0).put("title", marker);
        }
        OfficeDocWriter.Result result = OfficeDocWriter.create(extension, spec);
        if (!result.ok()) throw new AssertionError("Office fixture creation failed: " + result.message);
        return result.data;
    }

    /** Use a valid stored ZIP entry to reach the boundary without fake document metadata. */
    private static byte[] officeAtSize(byte[] original, int size) throws Exception {
        Map<String, byte[]> parts = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(original))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = zip.read(buffer)) != -1) bytes.write(buffer, 0, count);
                parts.put(entry.getName(), bytes.toByteArray());
            }
        }
        long overhead = 22;
        for (Map.Entry<String, byte[]> part : parts.entrySet()) {
            overhead += 76 + 2L * part.getKey().getBytes(StandardCharsets.UTF_8).length + part.getValue().length;
        }
        String padding = "padding.xml";
        overhead += 76 + 2L * padding.length();
        byte[] paddingBytes = new byte[(int) (size - overhead)];
        Arrays.fill(paddingBytes, (byte) ' ');
        byte[] paddingRoot = "<padding/>".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(paddingRoot, 0, paddingBytes, 0, paddingRoot.length);
        parts.put(padding, paddingBytes);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> part : parts.entrySet()) {
                ZipEntry entry = new ZipEntry(part.getKey());
                entry.setMethod(ZipEntry.STORED);
                entry.setTime(946684800000L);
                entry.setSize(part.getValue().length);
                CRC32 crc = new CRC32();
                crc.update(part.getValue());
                entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);
                zip.write(part.getValue());
                zip.closeEntry();
            }
        }
        byte[] result = output.toByteArray();
        if (result.length != size) throw new AssertionError("Unexpected Office boundary fixture size: " + result.length);
        return result;
    }

    private static void structureError(String label, JSONObject result, String code) {
        error(label, result, code);
        check(label + " has no structure or download payload", result.get("data") == null && result.get("dataEx") == null);
    }

    private static class Harness extends DocController {
        final Repos repos = new Repos();
        boolean loggedIn = true, allowed = true, passwordAllowed = true, hiddenAllowed = true;
        boolean legacy, commitExists = true, metadataExists = true, storageExists = true, versionedStorage;
        boolean readFails, officeFails, binaryFails, exactCheckout;
        Integer snapshotStatus = 200, historicalType = 1;
        String offset = "saved/", storageRevision = "revision", officeCache, binaryRoot;
        int metadataReads, checkouts, draftReads, noteReads, checkoutMode, binaryReads, officeReads;
        byte[] snapshot = "HISTORY-CONTENT".getBytes(StandardCharsets.UTF_8);

        Harness(java.nio.file.Path root) throws Exception {
            Files.createDirectories(root);
            repos.setId(91);
            repos.setPath(root.toString() + "/");
            repos.setType(0);
            repos.setVerCtrl(3);
            repos.setIsRemote(0);
            repos.isBusy = false;
        }

        void current(String name, String text) throws Exception {
            current(name, text.getBytes(StandardCharsets.UTF_8));
        }

        void current(String name, byte[] bytes) throws Exception {
            java.nio.file.Path file = new File(Path.getReposRealPath(repos), name).toPath();
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        }

        JSONObject read(String name, String commitId, Integer docType) throws Exception {
            MockHttpServletResponse response = new MockHttpServletResponse();
            getDoc(91, null, null, "", name, null, null, docType, null, commitId,
                    new MockHttpSession(), new MockHttpServletRequest(), response);
            return JSON.parseObject(response.getContentAsString());
        }

        JSONObject structure(String path, String name, String commitId, String offset, String limit) throws Exception {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setParameter("view", "structure");
            if (offset != null) request.setParameter("offset", offset);
            if (limit != null) request.setParameter("limit", limit);
            MockHttpServletResponse response = new MockHttpServletResponse();
            getDoc(91, null, null, path, name, null, null, 1, null, commitId,
                    new MockHttpSession(), request, response);
            return JSON.parseObject(response.getContentAsString());
        }

        @Override
        public Repos getReposEx(Integer id) { return repos; }

        @Override
        protected ReposAccess checkAndGetAccessInfo(Integer shareId, HttpSession session, HttpServletRequest request,
                HttpServletResponse response, Integer reposId, String path, String name, boolean forceCheck, ReturnAjax rt) {
            if (!loggedIn) {
                rt.setError("Login required", ErrorCode.NOT_LOGIN);
                return null;
            }
            ReposAccess access = new ReposAccess();
            User user = new User();
            user.setId(7);
            access.setAccessUser(user);
            access.setAccessUserId(7);
            return access;
        }

        @Override
        protected boolean checkUseAccessRight(Repos repos, Integer userId, Doc doc, DocAuth mask, ReturnAjax rt) {
            if (!allowed) rt.setError("No access", ErrorCode.NO_PERMISSION);
            return allowed;
        }

        @Override
        protected boolean checkUserAccessPwd(Repos repos, Doc doc, HttpSession session, ReturnAjax rt) {
            if (!passwordAllowed) rt.setError("Password denied", ErrorCode.NO_PERMISSION);
            return passwordAllowed;
        }

        @Override
        protected boolean checkHiddenFileAccess(Repos repos, Doc doc, ReturnAjax rt) {
            if (!hiddenAllowed && rt != null) rt.setError("Hidden entry denied", ErrorCode.NO_PERMISSION);
            return hiddenAllowed;
        }

        @Override
        protected boolean isLegacyReposHistory(Repos repos, int historyType) { return legacy; }

        @Override
        protected CommitLog getCommitLogById(Repos repos, String commitId, int historyType) {
            if (!commitExists) return null;
            CommitLog commit = new CommitLog();
            commit.commitId = Long.parseLong(commitId);
            commit.verReposStatus = snapshotStatus;
            commit.verReposOffsetPath = offset;
            commit.verReposRevision = storageRevision;
            return commit;
        }

        @Override
        protected RemoteStorageConfig getHistoryVerReposConfig(Repos repos, CommitLog commit) {
            if (!storageExists) return null;
            RemoteStorageConfig config = new RemoteStorageConfig();
            config.isVerRepos = versionedStorage;
            return config;
        }

        @Override
        protected Doc verReposGetDocEx(Repos repos, Doc doc, String commitId, int historyType) {
            metadataReads++;
            if (!metadataExists) return null;
            Doc metadata = new Doc();
            metadata.setType(historicalType);
            metadata.setSize(999L);
            return metadata;
        }

        @Override
        protected List<Doc> verReposCheckOutEx(Repos repos, Doc doc, String root, String parent, String name,
                String commitId, Integer downloadAll, Integer needDeletedEntry, boolean force, int historyType) {
            checkouts++;
            exactCheckout = root.contains("/History/rdata/" + commitId + "/")
                    && Integer.valueOf(0).equals(downloadAll) && Integer.valueOf(0).equals(needDeletedEntry) && historyType == 0;
            if (checkoutMode == 1) return null;
            File file = new File(root + doc.getPath(), doc.getName());
            try {
                if (checkoutMode == 3) {
                    Files.createDirectories(file.toPath());
                } else if (checkoutMode != 2) {
                    Files.write(file.toPath(), checkoutMode >= 4 ? "PARTIAL".getBytes(StandardCharsets.UTF_8) : snapshot);
                }
            } catch (Exception e) { throw new IllegalStateException(e); }
            if (checkoutMode == 5) throw new IllegalStateException("Synthetic checkout failure");
            return checkoutMode == 4 ? null : Collections.singletonList(doc);
        }

        @Override
        protected String readRealDocContentEx(Repos repos, Doc doc) {
            return readFails ? "" : super.readRealDocContentEx(repos, doc);
        }

        @Override
        protected byte[] readRealDocData(Repos repos, Doc doc) {
            binaryReads++;
            binaryRoot = doc.getLocalRootPath();
            return binaryFails ? null : super.readRealDocData(repos, doc);
        }

        @Override
        protected String readTmpRealDocContent(Repos repos, Doc doc, User user) {
            draftReads++;
            return "CURRENT-DRAFT";
        }

        @Override
        protected String readVirtualDocContent(Repos repos, Doc doc) {
            noteReads++;
            return "CURRENT-NOTE";
        }

        @Override
        protected String readTmpVirtualDocContent(Repos repos, Doc doc, User user) {
            noteReads++;
            return "CURRENT-NOTE-DRAFT";
        }

        // Exercise the real cache paths and reader without loading the external Office engine.
        @Override
        protected boolean checkAndGenerateOfficeContentEx(Repos repos, Doc doc, String suffix) {
            officeReads++;
            if (officeFails) return false;
            officeCache = Path.getReposTmpPathForOfficeText(repos, doc);
            File text = new File(officeCache, Path.getOfficeTextFileName(doc));
            try {
                if (!text.exists()) Files.copy(new File(doc.getLocalRootPath() + doc.getPath(), doc.getName()).toPath(), text.toPath());
                return true;
            } catch (Exception e) { throw new IllegalStateException(e); }
        }
    }
}
