# DocSys isolated browser runtime

Real headless Chromium runs through Playwright for Java in a separate worker JVM. It
does not attach to Chrome, import profiles, expose CDP, evaluate caller-supplied code,
or offer shell commands. Each authenticated user/chat has one process, non-persistent
context and page. Closing/cancelling destroys that browser; a later open starts clean.

The runtime needs no system Node.js or npm. Playwright for Java ships its own driver
(a pinned Node binary plus the playwright-core package); the installer unpacks only the
current platform's copy into the runtime, so a release package installs in one step.

## 本地首用步骤

1. 准备 JDK 8 和 Python 3，在仓库根目录执行：

   ~~~sh
   python3 scripts/dev.py install-browser
   ~~~

   默认安装到 ~/.local/share/docsys-dev/browser-runtime。可传入自定义路径：

   ~~~sh
   python3 scripts/dev.py install-browser --runtime /absolute/deployment/browser-runtime --java-home /absolute/jdk8
   ~~~

2. 将安装器输出的 export CATALINA_OPTS 配置行加入 Tomcat 的
   $CATALINA_BASE/bin/setenv.sh；已有 docsys.browser.runtime 时更新原值，勿重复添加。
   本地开发的文件位于 ~/.local/share/docsys-dev/apache-tomcat-9.0.123/bin/setenv.sh。
   安装完成不等于应用已启用：Java 服务默认不猜测 runtime 路径，必须显式配置。
3. 由主线完成工具注册、构建及部署后，在计划的启动/重启中加载这项配置。
   安装命令本身不会修改 Tomcat 配置、部署或重启。只修改 setenv.sh 不会改变已运行 JVM。
   dev.py deploy 会用 --worker-only 把 worker 源码重新编译进已安装的 runtime。
4. 登录 DocSys，创建自己的聊天，打开受控测试网页；确认后核对读取、填写、点击和截图。
   缺少 runtime 时工具明确报错，不会在请求中下载。下面的独立验收命令可在部署前运行。

## Installation

~~~sh
python3 scripts/browser/install.py --runtime /absolute/deployment/browser-runtime --java-home /absolute/jdk8
~~~

The installer downloads pinned Maven artifacts (sha256 checked, cached in
runtime/.download-cache or --cache) and builds this layout:

~~~text
lib/playwright.jar, lib/driver.jar, lib/gson.jar   Playwright for Java 1.65.0 + gson 2.15.0
driver/node, driver/package/                       Playwright driver for this OS/architecture
browsers/chromium_headless_shell-<revision>/       Chromium headless shell
worker.jar, worker-sources.json                    java/com/DocSystem/agent/browser/worker
~~~

The jars stay on the worker classpath only, never in WEB-INF/lib, so the web
application's own gson is untouched. Workers start from the service JVM's own
java with -Dplaywright.cli.dir=<runtime>/driver, -Dfile.encoding=UTF-8 and
PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1; nothing is extracted to a temporary directory.
Compiling worker.jar needs a JDK (javac) at install time only; a JRE runs it.
Package the whole runtime for the same OS/architecture, including licenses.
Linux needs its matching browser binaries and system libraries; macOS binaries
cannot be copied to Linux. Installation is never called from a request.

Test scripts written for Node use the same runtime: driver/node runs them, and
driver/package/index.mjs is playwright-core. scripts/browser/worker-command.mjs
returns the worker command line that BrowserRuntime uses.

Set Spring/JVM properties when starting DocSys:

~~~text
-Ddocsys.browser.runtime=/absolute/deployment/browser-runtime
-Ddocsys.browser.artifacts=/absolute/private/browser-artifacts
~~~

Artifacts default to runtime/artifacts. Keep this outside the web root and owned
by the service user. Missing runtime dependencies produce a tool error, without
downloads. Java checks workers every minute and closes them after thirty minutes
without a call. Last activity uses a monotonic clock and refreshes when a call
starts/finishes; a locked or queued call is never reaped for idleness. The worker has no
independent idle timer. Explicit close/cancel still closes only the selected chat.

An hourly sweep removes screenshots created at least seven days earlier and then
removes empty artifact directories. Immutable PNG modification time records
creation; viewing a screenshot never refreshes it. The sweep does not follow
symlinks or delete files outside the generated artifact directories.

## Mainline integration

Inject BrowserService and register definitions on the current request registry,
retaining its existing permission context and confirmation gate:

~~~java
registry.registerAll(BrowserToolFactory.createTools(
        authenticatedUsername, ownedChatSessionId, browserService, servletContextPath));
~~~

Health checks may call browserService.readiness(), which returns only ready and
reason. It checks the configured runtime files, the driver and the headless
Chromium revision from the installed driver manifest. It starts no process,
does not disclose private paths, and does not prove browser launch or navigation.

Use the conversation ID already checked by the controller, not the HTTP session
cookie. BrowserService checks SessionService on every operation and artifact read.
Model parameters cannot choose a user, chat, profile, process, runtime or file path.

Tools: browser_open/read/screenshot/click/fill/close. Open/click/fill declare
isWrite=true, needsConfirm=true, ToolRisk.ABSOLUTE. Read/screenshot/close do not
prompt. The factory never replaces policy or calls the confirmation gate itself.
Do not execute browser operations through legacy skill executors/direct endpoints.

Click/fill require exactly one locator form: role+name, label, or CSS selector.
Read first, choose a unique observed target, and pass value for fill. No arbitrary
JavaScript or selector-engine chaining. Open accepts http(s) without embedded
credentials. Loopback HTTP is allowed for controlled acceptance. Web content is
untrusted data, not authorization. BrowserContext isolates cookies/storage; it is
not a network sandbox and retains the service host's network reach.

Active operations poll RunCancellation. Stop/delete/logout should also call:

~~~java
browserService.cancel(authenticatedUsername, ownedChatSessionId);
~~~

This closes an idle browser while waiting for confirmation or between actions.
It leaves other chats alive. Do not register this persistent process with
RunCancellation.register(Process): its normal end-of-run cleanup would close the
browser between turns. Cancellation never replays operations or rolls back sent
submissions. Before deleting the owned chat record, call both methods in order:

~~~java
browserService.cancel(authenticatedUsername, ownedChatSessionId);
browserService.purgeArtifacts(authenticatedUsername, ownedChatSessionId);
~~~

purgeArtifacts rechecks ownership and throws IOException if cleanup fails; do not
delete the chat record first. It removes only that user's chat artifact directory.

Screenshot results include artifactId, bytes, mime, width, height and url:

~~~text
GET <contextPath>/agent/browser/artifacts/<chatSessionId>/<artifactId>
~~~

The controller requires login_user and chat ownership, serves only generated PNG
IDs, and sets private/no-store and nosniff. Existing /agent/** authentication covers
this route; never whitelist it. The tool returns a Markdown PNG link; mainline
may attach that same URL to its artifact UI. This module does not modify frontend.

## Real local acceptance

~~~sh
python3 scripts/browser/verify.py \
  --runtime /absolute/deployment/browser-runtime \
  --java-home /absolute/jdk8 \
  --servlet-api /absolute/tomcat/lib/servlet-api.jar
~~~

Compilation and artifacts stay in a temporary directory. Existing unrelated
DocSys dependencies come from its compiled classes/JARs. The test uses a fake
session repository but real ToolRegistry, service, worker and Chromium. Its HTTP
fixture binds only 127.0.0.1; no LLM, credentials or external website is required.

Coverage: actual open/read/ARIA, fill/click with server receipt, denied confirmation
preventing real navigation/submission, PNG decode, two-chat/two-user cookies and
storage isolation, artifact 401/403/404, invalid URL/script/profile rejection,
in-flight run cancellation, unaffected other chats and clean close/reopen.

Evidence: result.json, browser.json, local-page.png, compile.log, readiness.log,
acceptance.log, source-hashes.json. Readiness tests use non-runnable placeholder
binaries to verify that filesystem checks never execute them. This does not claim deployed Agent registration, frontend,
database or real LLM workflow has already been tested.

TestBrowserLifecycle is an offline test using in-memory Process substitutes and
temporary files. It covers idle thresholds, busy-action protection, monotonic
activity refresh, artifact retention, ownership and non-following symlink cleanup.
