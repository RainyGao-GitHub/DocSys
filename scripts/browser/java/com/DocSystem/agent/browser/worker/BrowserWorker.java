package com.DocSystem.agent.browser.worker;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import com.microsoft.playwright.options.WaitUntilState;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Isolated headless Chromium for one user/chat: open, read, screenshot, click, fill, close. */
public final class BrowserWorker extends WorkerLoop {
    private static final int LIMIT = 20000;
    private static final double TIMEOUT = 15000;
    private static final Map<String, List<String>> FIELDS = new HashMap<>();
    private static final List<String> KNOWN = Arrays.asList(
            "INVALID_ARGUMENTS", "URL_NOT_ALLOWED", "HTTP_ERROR", "BROWSER_NOT_OPEN", "SCREENSHOT_TOO_LARGE");

    static {
        FIELDS.put("open", Arrays.asList("url"));
        FIELDS.put("read", Arrays.<String>asList());
        FIELDS.put("screenshot", Arrays.<String>asList());
        FIELDS.put("close", Arrays.<String>asList());
        FIELDS.put("click", Arrays.asList("role", "name", "label", "selector"));
        FIELDS.put("fill", Arrays.asList("role", "name", "label", "selector", "value"));
    }

    private Playwright playwright;
    private Browser browser;
    private BrowserContext context;
    private Page page;

    private BrowserWorker() throws java.io.IOException {
        super(65536);
    }

    public static void main(String[] args) throws Exception {
        new BrowserWorker().run();
    }

    @Override
    List<String> knownCodes() {
        return KNOWN;
    }

    @Override
    String fallbackCode() {
        return "BROWSER_ACTION_FAILED";
    }

    @Override
    void release() {
        try {
            if (context != null) context.close();
            if (browser != null) browser.close();
        } finally {
            if (playwright != null) playwright.close();
        }
    }

    private static void validate(JsonObject message) throws WorkerError {
        String action = stringOrNull(message.get("action"));
        if (!isSafeInteger(message.get("id")) || action == null || !FIELDS.containsKey(action)) {
            throw new WorkerError("INVALID_ARGUMENTS");
        }
        if (!(message.get("params") instanceof JsonObject)) throw new WorkerError("INVALID_ARGUMENTS");
        for (String key : message.keySet()) {
            if (!Arrays.asList("id", "action", "params").contains(key)) throw new WorkerError("INVALID_ARGUMENTS");
        }
        JsonObject params = message.getAsJsonObject("params");
        for (Map.Entry<String, JsonElement> entry : params.entrySet()) {
            String value = stringOrNull(entry.getValue());
            if (!FIELDS.get(action).contains(entry.getKey()) || value == null || value.length() > 16000) {
                throw new WorkerError("INVALID_ARGUMENTS");
            }
        }
        if ("open".equals(action)) {
            URL url;
            try {
                url = new URL(params.get("url").getAsString());
            } catch (MalformedURLException e) {
                throw new WorkerError("URL_NOT_ALLOWED");
            }
            if (!isHttp(url) || url.getUserInfo() != null) throw new WorkerError("URL_NOT_ALLOWED");
        }
        if ("click".equals(action) || "fill".equals(action)) {
            String role = text(params, "role"), label = text(params, "label"), selector = text(params, "selector");
            int forms = (!role.isEmpty() ? 1 : 0) + (!label.isEmpty() ? 1 : 0) + (!selector.isEmpty() ? 1 : 0);
            if (forms != 1 || (!role.isEmpty() && text(params, "name").isEmpty())
                    || (role.isEmpty() && params.has("name"))
                    || ("fill".equals(action) && !params.has("value"))) {
                throw new WorkerError("INVALID_ARGUMENTS");
            }
            if (selector.contains(">>")) throw new WorkerError("INVALID_ARGUMENTS");
        }
    }

    private static String text(JsonObject params, String key) {
        String value = stringOrNull(params.get(key));
        return value == null ? "" : value;
    }

    private static boolean isHttp(URL url) {
        return "http".equals(url.getProtocol()) || "https".equals(url.getProtocol());
    }

    private Locator locator(JsonObject params) throws WorkerError {
        String role = text(params, "role"), label = text(params, "label");
        if (!role.isEmpty()) {
            AriaRole ariaRole;
            try {
                ariaRole = AriaRole.valueOf(role.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new WorkerError("INVALID_ARGUMENTS");
            }
            return page.getByRole(ariaRole, new Page.GetByRoleOptions().setName(text(params, "name")).setExact(true));
        }
        if (!label.isEmpty()) return page.getByLabel(label, new Page.GetByLabelOptions().setExact(true));
        return page.locator("css=" + text(params, "selector"));
    }

    @Override
    JsonObject execute(JsonObject message) throws Exception {
        validate(message);
        String action = message.get("action").getAsString();
        JsonObject params = message.getAsJsonObject("params");
        JsonObject result = new JsonObject();
        if ("close".equals(action)) {
            result.addProperty("closed", true);
            return result;
        }
        if ("open".equals(action)) {
            if (browser == null) {
                playwright = Playwright.create();
                browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                        .setHeadless(true).setChromiumSandbox(true).setTimeout(TIMEOUT));
                context = browser.newContext(new Browser.NewContextOptions()
                        .setViewportSize(1280, 800).setAcceptDownloads(false)
                        .setServiceWorkers(ServiceWorkerPolicy.BLOCK));
                context.setDefaultTimeout(TIMEOUT);
                context.setDefaultNavigationTimeout(TIMEOUT);
                context.route("**/*", route -> {
                    boolean allowed;
                    try {
                        allowed = isHttp(new URL(route.request().url()));
                    } catch (MalformedURLException e) {
                        allowed = false;
                    }
                    if (allowed) route.resume();
                    else route.abort();
                });
                page = context.newPage();
                context.onPage(popup -> {
                    if (popup != page) {
                        try { popup.close(); } catch (RuntimeException ignored) { /* Already gone. */ }
                    }
                });
                page.onDialog(dialog -> {
                    try { dialog.dismiss(); } catch (RuntimeException ignored) { /* Already handled. */ }
                });
            }
            Response response = page.navigate(params.get("url").getAsString(),
                    new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            if (response != null && response.status() >= 400) throw new WorkerError("HTTP_ERROR");
            result.addProperty("url", page.url());
            result.addProperty("title", page.title());
            result.addProperty("browserVersion", browser.version());
            return result;
        }
        if (page == null || page.isClosed()) throw new WorkerError("BROWSER_NOT_OPEN");
        if ("read".equals(action)) {
            String text = page.locator("body").innerText();
            String elements = page.locator("body").ariaSnapshot();
            result.addProperty("url", page.url());
            result.addProperty("title", page.title());
            result.addProperty("text", text.length() > LIMIT ? text.substring(0, LIMIT) : text);
            result.addProperty("elements", elements.length() > LIMIT ? elements.substring(0, LIMIT) : elements);
            result.addProperty("truncated", text.length() > LIMIT || elements.length() > LIMIT);
            result.addProperty("untrustedContent", true);
            return result;
        }
        if ("screenshot".equals(action)) {
            byte[] png = page.screenshot(new Page.ScreenshotOptions()
                    .setType(ScreenshotType.PNG).setFullPage(false).setTimeout(TIMEOUT));
            if (png.length > 10 * 1024 * 1024) throw new WorkerError("SCREENSHOT_TOO_LARGE");
            result.addProperty("png", Base64.getEncoder().encodeToString(png));
            result.addProperty("url", page.url());
            result.addProperty("width", 1280);
            result.addProperty("height", 800);
            return result;
        }
        Locator target = locator(params);
        String href = target.getAttribute("href");
        if (href != null && !href.isEmpty()) {
            try {
                if (!isHttp(new URL(new URL(page.url()), href))) throw new WorkerError("URL_NOT_ALLOWED");
            } catch (MalformedURLException e) {
                throw new WorkerError("URL_NOT_ALLOWED");
            }
        }
        if ("click".equals(action)) target.click();
        else target.fill(params.get("value").getAsString());
        result.addProperty("action", action);
        result.addProperty("url", page.url());
        result.addProperty("title", page.title());
        return result;
    }
}
