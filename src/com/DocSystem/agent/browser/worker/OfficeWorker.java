package com.DocSystem.agent.browser.worker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Frame;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.FormData;
import com.microsoft.playwright.options.RequestOptions;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** One AI participant in the Office editor for a repository document. */
public final class OfficeWorker extends WorkerLoop {
    private static final String GUID = "asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}";
    private static final double TIMEOUT = 45000;
    private static final Pattern EDITOR_FRAME =
            Pattern.compile("/(documenteditor|spreadsheeteditor|presentationeditor)/main/index.html");
    private static final String NEXT_FRAME =
            "() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))";
    private static final List<String> KNOWN = Arrays.asList("INVALID_ARGUMENTS", "URL_NOT_ALLOWED", "ALREADY_OPEN",
            "OPEN_PERMISSION_DENIED", "AI_IDENTITY_REQUIRED", "SHEET_NOT_FOUND", "INVALID_RANGE", "INVALID_SLIDE",
            "SLIDE_NOT_FOUND", "TARGET_NOT_ON_SLIDE", "UNSUPPORTED_CONTENT", "UNSUPPORTED_CELL", "INVALID_SCOPE",
            "SCOPE_VIOLATION", "SCOPE_TARGET_EXPIRED", "SCOPE_UNSUPPORTED_TARGET", "IMAGE_SOURCE_UNAVAILABLE",
            "UNSUPPORTED_CELL_FORMAT", "PLUGIN_NOT_READY", "EDITOR_NOT_READY", "OFFICE_NOT_OPEN",
            "SCREENSHOT_TOO_LARGE", "PAGE_NOT_READY", "PAGE_OUT_OF_RANGE", "CONFLICT_OR_BUSY", "COMMAND_TIMEOUT",
            "COMMAND_NO_RESULT", "SAVE_TIMEOUT", "SAVE_FAILED", "UNDO_CONFLICT", "UNSUPPORTED_ACTION");

    private final String editorInstance = UUID.randomUUID().toString();
    private Playwright playwright;
    private Browser browser;
    private BrowserContext context;
    private Page page;
    private Frame plugin;
    private URI base;
    private String baseUrl;
    private String documentType;
    private boolean readOnly;

    private OfficeWorker() throws java.io.IOException {
        super(8 * 1024 * 1024);
    }

    public static void main(String[] args) throws Exception {
        new OfficeWorker().run();
    }

    @Override
    List<String> knownCodes() {
        return KNOWN;
    }

    @Override
    String fallbackCode() {
        return "OFFICE_ACTION_FAILED";
    }

    @Override
    void decorateFailure(JsonObject reply, String code, String guidance) {
        // UNDO_CONFLICT 的 guidance 是插件给出的冲突位置明细，撤销服务要透传给前端确认框。
        if ("EDITOR_NOT_READY".equals(code) || "UNDO_CONFLICT".equals(code)) reply.addProperty("message", guidance);
        //DBG-TEMP 透传 CONFLICT_OR_BUSY 的 DBG 标记到日志（诊断 worker 侧拒绝点，事后移除）
        if ("CONFLICT_OR_BUSY".equals(code) && guidance != null) reply.addProperty("message", guidance);
    }

    @Override
    long closeDeadlineMillis() {
        return 7000;
    }

    @Override
    void release() {
        try {
            if (!readOnly && page != null && !page.isClosed()) {
                Frame editor = editorFrame(EDITOR_FRAME);
                if (editor != null) {
                    editor.locator("cell".equals(documentType) ? "#ws-canvas" : "#area_id")
                            .focus(new com.microsoft.playwright.Locator.FocusOptions().setTimeout(1000));
                    page.keyboard().press("ControlOrMeta+s");
                    page.waitForTimeout(300);
                }
            }
        } catch (RuntimeException ignored) {
            // Closing the last participant still triggers the normal save protocol.
        }
        try {
            if (context != null) context.close();
            if (browser != null) browser.close();
        } finally {
            if (playwright != null) playwright.close();
        }
    }

    /** Percent-encodes characters a URI rejects, keeping existing escapes, like a WHATWG href. */
    private static URI uri(String value) throws URISyntaxException {
        StringBuilder encoded = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 255;
            if (c > 32 && c < 127 && "\"<>\\^`{|}".indexOf(c) < 0) encoded.append((char) c);
            else encoded.append('%').append(String.format("%02X", c));
        }
        return new URI(encoded.toString());
    }

    private static String origin(URI url) {
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
        int port = url.getPort();
        if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) port = -1;
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        return scheme + "://" + host + (port == -1 ? "" : ":" + port);
    }

    private static String pathname(URI url) {
        String path = url.getRawPath();
        return path == null || path.isEmpty() ? "/" : path;
    }

    private boolean insideBase(URI url) {
        return origin(url).equals(origin(base)) && pathname(url).startsWith(pathname(base) + "/");
    }

    private URI resolve(String spec) throws URISyntaxException {
        return uri(baseUrl + "/").resolve(uri(spec));
    }

    private static String localBase(String value) throws WorkerError {
        URI url;
        try {
            url = uri(value);
        } catch (URISyntaxException e) {
            throw new WorkerError("URL_NOT_ALLOWED");
        }
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme))
                || !Arrays.asList("127.0.0.1", "[::1]", "localhost").contains(host)
                || url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null
                || !pathname(url).matches("/[A-Za-z0-9_/-]*")) {
            throw new WorkerError("URL_NOT_ALLOWED");
        }
        return (origin(url) + pathname(url)).replaceAll("/$", "");
    }

    private Frame editorFrame(Pattern pattern) {
        for (Frame frame : page.frames()) if (pattern.matcher(frame.url()).find()) return frame;
        return null;
    }

    private Frame editorFrame(String fragment) {
        for (Frame frame : page.frames()) if (frame.url().contains(fragment)) return frame;
        return null;
    }

    private static JsonPrimitive string(String value) {
        return new JsonPrimitive(value);
    }

    private static boolean truthy(JsonElement value) {
        if (value == null || value.isJsonNull()) return false;
        if (!value.isJsonPrimitive()) return true;
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean()) return primitive.getAsBoolean();
        if (primitive.isNumber()) return primitive.getAsDouble() != 0;
        return !primitive.getAsString().isEmpty();
    }

    /** String(value) for the link fields the editor config stringifies. */
    private static String jsString(JsonElement value) {
        if (value == null) return "undefined";
        if (value.isJsonNull()) return "null";
        if (value.isJsonPrimitive()) {
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                double number = primitive.getAsDouble();
                if (number == Math.rint(number) && Math.abs(number) < 1e21) return String.valueOf((long) number);
            }
            return primitive.getAsString();
        }
        return value.toString();
    }

    private static boolean isNumber(JsonElement value, double number) {
        return value instanceof JsonPrimitive && ((JsonPrimitive) value).isNumber() && value.getAsDouble() == number;
    }

    @Override
    JsonObject execute(JsonObject message) throws Exception {
        String action = stringOrNull(message.get("action"));
        if (!isSafeInteger(message.get("id"))
                || !Arrays.asList("open", "read", "exec", "undo", "screenshot", "flush", "close").contains(action)
                || !(message.get("params") instanceof JsonObject)) throw new WorkerError("INVALID_ARGUMENTS");
        for (String key : message.keySet()) {
            if (!Arrays.asList("id", "action", "params").contains(key)) throw new WorkerError("INVALID_ARGUMENTS");
        }
        JsonObject p = message.getAsJsonObject("params");
        if ("close".equals(action)) {
            JsonObject result = new JsonObject();
            result.addProperty("closed", true);
            result.addProperty("persistence", "save-on-leave");
            return result;
        }
        if ("open".equals(action)) return open(p);
        if (plugin == null || page == null || page.isClosed()) throw new WorkerError("OFFICE_NOT_OPEN");
        if ("flush".equals(action)) return flush(p);
        if ("screenshot".equals(action)) return screenshot(p);
        return command(action, p);
    }

    private JsonObject open(JsonObject p) throws Exception {
        if (browser != null) throw new WorkerError("ALREADY_OPEN");
        for (String key : p.keySet()) {
            if (!Arrays.asList("baseUrl", "reposId", "path", "name", "ticket", "viewLink").contains(key)) {
                throw new WorkerError("INVALID_ARGUMENTS");
            }
        }
        String name = stringOrNull(p.get("name"));
        boolean hasTicket = stringOrNull(p.get("ticket")) != null;
        if (!isSafeInteger(p.get("reposId")) || hasTicket == truthy(p.get("viewLink"))
                || stringOrNull(p.get("path")) == null || name == null
                || !Pattern.compile("\\.(docx|xlsx|pptx)$", Pattern.CASE_INSENSITIVE).matcher(name).find()
                || name.contains("/") || name.contains("\\")) throw new WorkerError("INVALID_ARGUMENTS");
        String fileType = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        documentType = "docx".equals(fileType) ? "word" : "xlsx".equals(fileType) ? "cell" : "slide";
        baseUrl = localBase(stringOrNull(p.get("baseUrl")));
        base = uri(baseUrl);
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                .setHeadless(true).setChromiumSandbox(true).setTimeout(15000));
        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 1000)
                .setAcceptDownloads(false).setServiceWorkers(ServiceWorkerPolicy.BLOCK));
        context.setDefaultTimeout(TIMEOUT);
        context.route("**/*", route -> {
            boolean allowed;
            try {
                allowed = insideBase(new URI(route.request().url()));
            } catch (URISyntaxException e) {
                allowed = false;
            }
            if (allowed) route.resume();
            else route.abort();
        });
        readOnly = truthy(p.get("viewLink"));
        JsonObject link;
        if (readOnly) {
            if (!p.get("viewLink").isJsonObject()) throw new WorkerError("OPEN_PERMISSION_DENIED");
            link = p.getAsJsonObject("viewLink");
            if (isNumber(link.get("editEn"), 0) == false) throw new WorkerError("OPEN_PERMISSION_DENIED");
        } else {
            APIResponse response = context.request().post(baseUrl + "/Bussiness/getDocOfficeLink.do",
                    RequestOptions.create().setHeader("X-Requested-With", "XMLHttpRequest")
                            .setForm(FormData.create().set("reposId", jsString(p.get("reposId")))
                                    .set("path", p.get("path").getAsString()).set("name", name)
                                    .set("preview", "office").set("urlStyle", "REST")
                                    .set("aiTicket", p.get("ticket").getAsString())));
            JsonElement body;
            try {
                body = JsonParser.parseString(response.text());
            } catch (RuntimeException e) {
                throw new WorkerError("OPEN_PERMISSION_DENIED");
            }
            if (!response.ok() || !body.isJsonObject() || !"ok".equals(stringOrNull(body.getAsJsonObject().get("status")))
                    || !(body.getAsJsonObject().get("data") instanceof JsonObject)) {
                throw new WorkerError("OPEN_PERMISSION_DENIED");
            }
            link = body.getAsJsonObject().getAsJsonObject("data");
            if (!jsString(link.get("userId")).startsWith("ai:")) throw new WorkerError("AI_IDENTITY_REQUIRED");
        }
        String pluginRoot = baseUrl + "/web/static/sdkjs-plugins/docsys-ai/";
        URI documentUrl = resolve(jsString(link.get("fileLink")));
        URI callback = readOnly ? null : resolve(jsString(link.get("saveFileLink")));
        if (!insideBase(documentUrl) || (callback != null && !insideBase(callback))) {
            throw new WorkerError("URL_NOT_ALLOWED");
        }
        JsonObject permissions = new JsonObject();
        permissions.addProperty("edit", !readOnly);
        permissions.addProperty("download", isNumber(link.get("downloadEn"), 1));
        JsonObject document = new JsonObject();
        document.addProperty("fileType", fileType);
        document.addProperty("title", name);
        document.addProperty("key", jsString(link.get("key")));
        document.addProperty("url", documentUrl.toASCIIString());
        document.add("permissions", permissions);
        JsonObject user = new JsonObject();
        user.addProperty("id", jsString(link.get("userId")));
        if (link.has("realName")) user.add("name", link.get("realName"));
        JsonObject coEditing = new JsonObject();
        coEditing.addProperty("mode", "fast");
        coEditing.addProperty("change", false);
        JsonObject plugins = new JsonObject();
        JsonArray pluginsData = new JsonArray();
        pluginsData.add(pluginRoot + "config.json");
        JsonArray autostart = new JsonArray();
        autostart.add(GUID);
        plugins.add("pluginsData", pluginsData);
        plugins.add("autostart", autostart);
        JsonObject customization = new JsonObject();
        customization.addProperty("autosave", !readOnly);
        customization.addProperty("compactHeader", true);
        JsonObject editorConfig = new JsonObject();
        editorConfig.addProperty("mode", readOnly ? "view" : "edit");
        editorConfig.addProperty("lang", "zh-CN");
        if (callback != null) editorConfig.addProperty("callbackUrl", callback.toASCIIString());
        editorConfig.add("user", user);
        editorConfig.add("coEditing", coEditing);
        editorConfig.add("plugins", plugins);
        editorConfig.add("customization", customization);
        JsonObject config = new JsonObject();
        config.addProperty("documentType", documentType);
        config.addProperty("type", "desktop");
        config.addProperty("width", "100%");
        config.addProperty("height", "100%");
        config.add("document", document);
        config.add("editorConfig", editorConfig);
        page = context.newPage();
        context.onPage(popup -> {
            if (popup != page) {
                try { popup.close(); } catch (RuntimeException ignored) { /* Already gone. */ }
            }
        });
        page.onDialog(dialog -> {
            try { dialog.dismiss(); } catch (RuntimeException ignored) { /* Already handled. */ }
        });
        String editorUrl = baseUrl + "/agent-office-editor.html";
        String html = "<!doctype html><html><head><meta charset=\"utf-8\"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id=\"editor\"></div>"
                + "<script src=\"" + baseUrl + "/web/static/office-editor/web-apps/apps/api/documents/api.js\"></script><script>var config="
                + GSON.toJson(config).replace("<", "\\u003c")
                + ";config.events={onDocumentReady:function(){window.officeReady=true;}};window.editor=new DocsAPI.DocEditor(\"editor\",config);</script></body></html>";
        page.route(editorUrl, (Route route) -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html").setBody(html)));
        page.navigate(editorUrl);
        page.waitForFunction("() => window.officeReady === true", null,
                new Page.WaitForFunctionOptions().setTimeout(TIMEOUT));
        long deadline = System.currentTimeMillis() + (long) TIMEOUT;
        while (System.currentTimeMillis() < deadline) {
            plugin = null;
            for (Frame frame : page.frames()) {
                if (frame.url().startsWith(pluginRoot)) {
                    plugin = frame;
                    break;
                }
            }
            boolean ready = false;
            if (plugin != null) {
                try {
                    ready = Boolean.TRUE.equals(plugin.evaluate("() => !!(window.docsysAI && window.docsysAI.ready)"));
                } catch (RuntimeException ignored) {
                    ready = false;
                }
            }
            if (ready) {
                JsonObject result = new JsonObject();
                result.addProperty("opened", true);
                if (link.has("realName")) result.add("participant", link.get("realName"));
                result.addProperty("participantId", jsString(link.get("userId")));
                result.addProperty("persistence", "live-session");
                return result;
            }
            page.waitForTimeout(100);
        }
        plugin = null;
        throw new WorkerError("PLUGIN_NOT_READY");
    }

    private JsonObject flush(JsonObject p) throws Exception {
        if (p.size() > 0) throw new WorkerError("INVALID_ARGUMENTS");
        Frame editor = editorFrame(EDITOR_FRAME);
        if (editor == null) throw new WorkerError("OFFICE_NOT_OPEN");
        return evaluate(editor, "type => new Promise((resolve, reject) => {\n"
                + "  const api = type === 'cell' ? window.Asc.editor : window.editor, transport = api.pl.lm;\n"
                // P8 means saves are enabled/idle, not that the repository file has been generated.
                // isDocumentModified reports true while P8 is false. asc_isDocumentCanSave is a toolbar
                // flag forced false in fast coediting. RTf handles unSaveLock after the final chunk.
                + "  const receive = transport.RTf;\n"
                + "  let acknowledged = 0, timer;\n"
                + "  transport.RTf = function (reply) { const result = receive.call(this, reply); acknowledged++; return result; };\n"
                + "  function finish(error) {\n"
                + "    clearInterval(timer); clearTimeout(deadline);\n"
                + "    transport.RTf = receive;\n"
                + "    if (error) reject(new Error(error));\n"
                + "    else resolve({ saveAcknowledged: true, persistence: 'collaboration',\n"
                + "      saveStatus: { localModified: false, saveInProgress: false, acknowledgements: acknowledged } });\n"
                + "  }\n"
                + "  const deadline = setTimeout(() => finish('SAVE_TIMEOUT'), 20000);\n"
                + "  function poll() {\n"
                + "    try {\n"
                // Retry native autosave after another participant releases the save lock; true selects
                // autosave semantics, avoiding force-save/participant shutdown.
                + "      api.asc_Save(true);\n"
                + "      const connected = transport.Nfb() === window.AscCommon.y8b.K8a;\n"
                + "      const modified = type === 'cell' ? api.asc_isDocumentModified() : api.isDocumentModified();\n"
                + "      if (connected && api.P8 === true && !modified\n"
                + "          && !window.AscCommon.History.L1() && transport.aBa === null && transport.s_b === null) finish();\n"
                + "    } catch (_) { finish('SAVE_FAILED'); }\n"
                + "  }\n"
                + "  timer = setInterval(poll, 100);\n"
                + "  poll();\n"
                + "})", string(documentType)).getAsJsonObject();
    }

    private void requirePage(JsonObject p) throws WorkerError {
        for (String key : p.keySet()) if (!"page".equals(key)) throw new WorkerError("INVALID_ARGUMENTS");
        if (p.has("page") && (!isSafeInteger(p.get("page")) || p.get("page").getAsDouble() < 1)) {
            throw new WorkerError("INVALID_ARGUMENTS");
        }
    }

    private int pageCount(Frame editor, int requested) throws WorkerError {
        Object count = editor.evaluate("() => window.editor.getCountPages()");
        if (!(count instanceof Number) || ((Number) count).doubleValue() != Math.rint(((Number) count).doubleValue())
                || ((Number) count).intValue() < 1) throw new WorkerError("PAGE_NOT_READY");
        if (requested > ((Number) count).intValue()) throw new WorkerError("PAGE_OUT_OF_RANGE");
        return ((Number) count).intValue();
    }

    private JsonObject capture(int width, int height) throws WorkerError {
        byte[] png = page.screenshot(new Page.ScreenshotOptions()
                .setType(ScreenshotType.PNG).setFullPage(false).setTimeout(15000));
        if (png.length > 10 * 1024 * 1024) throw new WorkerError("SCREENSHOT_TOO_LARGE");
        JsonObject result = new JsonObject();
        result.addProperty("png", Base64.getEncoder().encodeToString(png));
        result.addProperty("width", width);
        result.addProperty("height", height);
        return result;
    }

    private JsonObject screenshot(JsonObject p) throws Exception {
        Frame.WaitForFunctionOptions settle = new Frame.WaitForFunctionOptions().setTimeout(15000).setPollingInterval(100);
        if ("slide".equals(documentType)) {
            requirePage(p);
            Frame editor = editorFrame("/presentationeditor/main/index.html");
            if (editor == null) throw new WorkerError("OFFICE_NOT_OPEN");
            int requested = p.has("page") ? p.get("page").getAsInt() : 1;
            int count = pageCount(editor, requested);
            editor.evaluate("number => { window.editor.zoomFitToPage(); window.editor.goToPage(number - 1); }", requested);
            editor.waitForFunction("number => {\n"
                    + "  const api = window.editor, control = api.Ea;\n"
                    + "  return api.getCurrentPage() === number - 1 && control.Ua.jc === number - 1\n"
                    + "    && control.zpb === 2 && !control.$Wb;\n"
                    + "}", requested, settle);
            // fUc waits for pending SDK font loads and repaints the slide before resolving.
            editor.evaluate("() => new Promise(resolve => window.editor.fUc(() =>"
                    + " requestAnimationFrame(() => requestAnimationFrame(resolve))))");
            // The SDK paints one visible thumbnail per timer tick, after the main slide is ready.
            editor.waitForFunction("() => {\n"
                    + "  const thumbnails = window.editor.Ea.VR;\n"
                    + "  if (!thumbnails.PZe) return true;\n"
                    + "  if (thumbnails.L$ < 0 || thumbnails.K$ < thumbnails.L$ || thumbnails.yzc) return false;\n"
                    + "  for (let index = thumbnails.L$; index <= thumbnails.K$; index++) {\n"
                    + "    const item = thumbnails.Io[index];\n"
                    + "    if (!item || item.bkf || !item.uN || item.uN.image.width !== item.right - item.left\n"
                    + "        || item.uN.image.height !== item.bottom - item.top) return false;\n"
                    + "  }\n"
                    + "  return true;\n"
                    + "}", null, settle);
            JsonObject result = capture(1440, 1000);
            result.addProperty("page", requested);
            result.addProperty("pageCount", count);
            result.addProperty("view", "fit-page");
            return result;
        }
        if (!"word".equals(documentType)) {
            for (Map.Entry<String, JsonElement> entry : p.entrySet()) {
                String value = stringOrNull(entry.getValue());
                if (!Arrays.asList("sheet", "sheetId", "range").contains(entry.getKey()) || value == null || value.isEmpty()) {
                    throw new WorkerError("INVALID_ARGUMENTS");
                }
            }
            JsonObject view = new JsonObject();
            if (p.size() > 0) {
                JsonObject request = new JsonObject();
                request.addProperty("action", "view");
                request.addProperty("documentType", documentType);
                for (Map.Entry<String, JsonElement> entry : p.entrySet()) request.add(entry.getKey(), entry.getValue());
                JsonElement reply = evaluate(plugin, "request => window.docsysAI.command(request)", request);
                if (reply != null && reply.isJsonObject()) view = reply.getAsJsonObject();
                Frame editor = editorFrame("/spreadsheeteditor/main/index.html");
                if (editor == null) throw new WorkerError("OFFICE_NOT_OPEN");
                editor.evaluate(NEXT_FRAME);
            }
            JsonObject result = capture(1440, 1000);
            result.addProperty("view", "viewport");
            for (Map.Entry<String, JsonElement> entry : view.entrySet()) result.add(entry.getKey(), entry.getValue());
            return result;
        }
        requirePage(p);
        Frame editor = editorFrame("/documenteditor/main/index.html");
        if (editor == null) throw new WorkerError("OFFICE_NOT_OPEN");
        int requested = p.has("page") ? p.get("page").getAsInt() : 1;
        int count = pageCount(editor, requested);
        page.setViewportSize(1440, 1600);
        editor.evaluate(NEXT_FRAME);
        editor.evaluate("number => { window.editor.zoomFitToPage(); window.editor.goToPage(number - 1); }", requested);
        // The pinned SDK updates currentPage before its canvas scroll and layout settle.
        editor.waitForFunction("number => {\n"
                + "  const control = window.editor.Ea;\n"
                + "  const bounds = control.Fd.Io[number - 1].Vw;\n"
                + "  if (bounds.top < 0 || bounds.bottom > control.Cz.ef.height + 1\n"
                + "      || bounds.left < 0 || bounds.right > control.Cz.ef.width + 1) {\n"
                + "    window.editor.goToPage(number - 1);\n"
                + "    return false;\n"
                + "  }\n"
                + "  return bounds.right > bounds.left && bounds.bottom > bounds.top\n"
                + "    && window.editor.getCurrentPage() === number - 1 && !control.$Wb;\n"
                + "}", requested, settle);
        editor.evaluate(NEXT_FRAME);
        JsonObject result = capture(1440, 1600);
        result.addProperty("page", requested);
        result.addProperty("pageCount", count);
        result.addProperty("view", "fit-page");
        return result;
    }

    private JsonObject command(String action, JsonObject p) throws Exception {
        List<String> allowed = "read".equals(action)
                ? ("cell".equals(documentType) ? Arrays.asList("sheet", "sheetId", "range", "find")
                        : "slide".equals(documentType) ? Arrays.asList("slide") : Arrays.asList("find", "bodyRange"))
                : "undo".equals(action) ? Arrays.asList("batches", "force")
                : Arrays.asList("ops", "targets");
        for (String key : p.keySet()) if (!allowed.contains(key)) throw new WorkerError("INVALID_ARGUMENTS");
        if ("undo".equals(action)) {
            if (!Arrays.asList("word", "cell", "slide").contains(documentType)) throw new WorkerError("UNSUPPORTED_ACTION");
            if (!(p.get("batches") instanceof JsonArray) || p.getAsJsonArray("batches").size() < 1
                    || p.getAsJsonArray("batches").size() > 200) throw new WorkerError("INVALID_ARGUMENTS");
            for (JsonElement batch : p.getAsJsonArray("batches")) {
                if (!batch.isJsonObject() || !batch.getAsJsonObject().has("restores")) {
                    throw new WorkerError("INVALID_ARGUMENTS");
                }
            }
        }
        if ("exec".equals(action) && (!(p.get("ops") instanceof JsonArray)
                || p.getAsJsonArray("ops").size() < 1 || p.getAsJsonArray("ops").size() > 50)) {
            throw new WorkerError("INVALID_ARGUMENTS");
        }
        if ("read".equals(action)) {
            if ("slide".equals(documentType)) {
                if (p.has("slide") && (!isSafeInteger(p.get("slide")) || p.get("slide").getAsDouble() < 0)) {
                    throw new WorkerError("INVALID_ARGUMENTS");
                }
            } else {
                for (Map.Entry<String, JsonElement> entry : p.entrySet()) {
                    JsonElement value = entry.getValue();
                    boolean valid = "find".equals(entry.getKey())
                            ? truthy(value) && value.isJsonObject() && stringOrNull(value.getAsJsonObject().get("text")) != null
                            : stringOrNull(value) != null;
                    if (!valid) throw new WorkerError("INVALID_ARGUMENTS");
                }
            }
        }
        if (p.has("targets")) {
            JsonElement targets = p.get("targets");
            if (!targets.isJsonArray() || targets.getAsJsonArray().size() < 1 || targets.getAsJsonArray().size() > 8) {
                throw new WorkerError("INVALID_ARGUMENTS");
            }
            for (JsonElement anchor : targets.getAsJsonArray()) {
                if (!anchor.isJsonObject()) throw new WorkerError("INVALID_ARGUMENTS");
            }
        }
        JsonObject imageKeys = new JsonObject();
        JsonObject sources = evaluate(plugin, "documentType => window.docsysAI.command({ action: 'image_sources', documentType })",
                string(documentType)).getAsJsonObject();
        JsonArray images = sources.getAsJsonArray("images");
        if (p.has("ops")) {
            for (JsonElement op : p.getAsJsonArray("ops")) {
                if (op.isJsonObject() && truthy(op.getAsJsonObject().get("dataUrl"))) {
                    JsonObject item = new JsonObject();
                    item.add("source", op.getAsJsonObject().get("dataUrl"));
                    item.add("url", op.getAsJsonObject().get("dataUrl"));
                    images.add(item);
                }
            }
        }
        for (JsonElement element : images) {
            JsonObject item = element.getAsJsonObject();
            String source = jsString(item.get("source"));
            if (imageKeys.has(source)) continue;
            String url = jsString(item.get("url"));
            byte[] bytes;
            String mime;
            if (url.matches("(?s)^data:image/(png|jpeg);base64,.*")) {
                mime = url.substring(5, url.indexOf(';'));
                bytes = decodeBase64(url.substring(url.indexOf(',') + 1));
            } else {
                URI resolved;
                try {
                    resolved = resolve(url);
                } catch (URISyntaxException e) {
                    throw new WorkerError("IMAGE_SOURCE_UNAVAILABLE");
                }
                if (!insideBase(resolved)) throw new WorkerError("IMAGE_SOURCE_UNAVAILABLE");
                APIResponse response = context.request().get(resolved.toASCIIString());
                if (!response.ok()) throw new WorkerError("IMAGE_SOURCE_UNAVAILABLE");
                bytes = response.body();
                mime = bytes.length > 0 && (bytes[0] & 255) == 137 ? "image/png" : "image/jpeg";
            }
            StringBuilder hash = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) hash.append(String.format("%02x", b & 255));
            JsonObject key = new JsonObject();
            key.addProperty("hash", hash.toString());
            key.addProperty("dataUrl", "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
            imageKeys.add(source, key);
        }
        if ("slide".equals(documentType) && imageKeys.size() > 0) {
            JsonArray urls = new JsonArray();
            List<JsonObject> keys = new ArrayList<>();
            for (Map.Entry<String, JsonElement> entry : imageKeys.entrySet()) {
                keys.add(entry.getValue().getAsJsonObject());
                urls.add(entry.getValue().getAsJsonObject().get("dataUrl"));
            }
            JsonArray sizes = evaluate(plugin, "images => Promise.all(images.map(url => new Promise(resolve => {\n"
                    + "  const img = new Image();\n"
                    + "  img.onload = () => resolve([img.naturalWidth, img.naturalHeight]);\n"
                    + "  img.onerror = () => resolve(null);\n"
                    + "  img.src = url;\n"
                    + "})))", urls).getAsJsonArray();
            for (int i = 0; i < keys.size(); i++) keys.get(i).add("pixels", sizes.get(i));
        }
        JsonObject request = new JsonObject();
        request.addProperty("action", action);
        request.addProperty("documentType", documentType);
        request.add("imageKeys", imageKeys);
        request.addProperty("editorInstance", editorInstance);
        for (Map.Entry<String, JsonElement> entry : p.entrySet()) request.add(entry.getKey(), entry.getValue());
        JsonElement reply = evaluate(plugin, "request => Promise.race([\n"
                + "  window.docsysAI.command(request),\n"
                + "  new Promise((_, reject) => setTimeout(() => reject(new Error('COMMAND_TIMEOUT')), 25000))\n"
                + "])", request);
        return reply == null || !reply.isJsonObject() ? null : reply.getAsJsonObject();
    }

    /** Lenient like Node's Buffer.from(base64): skips characters outside the alphabet. */
    private static byte[] decodeBase64(String value) {
        StringBuilder clean = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '=') break;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '+' || c == '/') {
                clean.append(c);
            } else if (c == '-') {
                clean.append('+');
            } else if (c == '_') {
                clean.append('/');
            }
        }
        while (clean.length() % 4 == 1) clean.setLength(clean.length() - 1);
        return Base64.getDecoder().decode(clean.toString() + "===".substring(0, (4 - clean.length() % 4) % 4));
    }
}
