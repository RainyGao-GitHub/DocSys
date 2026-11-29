# DocSys 浏览器运行时（随包分发）

Playwright for Java 的 jar（playwright、driver、driver-bundle、gson）位于
`WebRoot/WEB-INF/lib/`，worker 类随主工程编译进 `WEB-INF/classes`——服务启动即可用，
无需任何外部脚本或系统 Node.js/npm。

唯一在仓库之外的是 Chromium 二进制（约 100–200MB），按以下顺序解析：

1. `-Ddocsys.browser.home=<目录>` 显式覆盖（目录下应有 `browsers/`）
2. `<webapp>/WEB-INF/browsers/` —— 各平台安装包在此放置对应平台的
   `chromium_headless_shell-<revision>`（revision 由 driver jar 的 package/browsers.json 钉死）
3. `~/.docsys/browser-home/browsers/` —— 用户级缓存；首次使用时自动下载一次
   （可用 `-Ddocsys.browser.download=false` 禁止任何下载，保证离线确定性；
   Playwright 官方 CDN 在部分网络不可达时，可用
   `-Ddocsys.browser.downloadHost=https://cdn.npmmirror.com/binaries/playwright` 指定镜像）

驱动程序（平台 node + package JS）首次使用时自动从 lib 中的 jar 解压到
`<home>/driver/`，之后复用；worker 始终运行在独立子 JVM 中，可强制杀掉，
且子进程环境不携带 DocSys 凭据。

## 开发期

无需任何操作：首次调用浏览器/Office AI 工具时自动下载 Chromium 到用户缓存。
也可预热：

    python scripts/dev.py install-browser

或直接：

    java -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*" com.DocSystem.agent.browser.BrowserRuntime

## 安装包构建

1. `WebRoot/WEB-INF/lib/` 需包含 playwright-1.65.0.jar、driver-1.65.0.jar、
   driver-bundle-1.65.0.jar、gson-2.15.0.jar（经 DocSys-Libs 分发管道提供）；
2. 向对应平台包放置 Chromium：构建期从 driver jar 的 `package/browsers.json`
   读取钉死的 revision，将 `chromium_headless_shell-<revision>` 放入
   `WebRoot/WEB-INF/browsers/`（该目录已加入 .gitignore）。
