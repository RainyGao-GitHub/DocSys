# DocSys 浏览器运行时（随包分发）

Playwright for Java 的 jar（playwright、driver、driver-bundle、gson）位于
`WebRoot/WEB-INF/lib/`，worker 类随主工程编译进 `WEB-INF/classes`——服务启动即可用，
无需任何外部脚本或系统 Node.js/npm。

唯一在仓库之外的是 Chromium 二进制（约 100–200MB），按以下顺序解析：

1. `-Ddocsys.browser.home=<目录>` 显式覆盖（目录下应有 `browsers/`）
2. `<webapp>/WEB-INF/browsers/` —— 各平台安装包在此放置对应平台的
   `chromium_headless_shell-<revision>`（revision 由 driver jar 的 package/browsers.json 钉死）；
   WAR 直接部署且缺失时，管理员可在 管理后台-系统管理-Chromium运行时 在线安装到此处
   （约 100-200MB，需外网，国内可用 `-Ddocsys.browser.downloadHost` 指定镜像）
3. `~/.docsys/browser-home/browsers/` —— 用户级缓存；首次使用时自动下载**默认关闭**
   （`docsys.browser.download=false`，保证私有部署的离线确定性），需要该行为的部署用
   `-Ddocsys.browser.download=true` 显式开启；Playwright 官方 CDN 在部分网络不可达时，
   可用 `-Ddocsys.browser.downloadHost=https://cdn.npmmirror.com/binaries/playwright` 指定镜像

驱动程序（平台 node + package JS）首次使用时自动从 lib 中的 jar 解压到
`<home>/driver/`，之后复用；worker 始终运行在独立子 JVM 中，可强制杀掉，
且子进程环境不携带 DocSys 凭据。

## 开发期

预热（把 Chromium 装进 `WebRoot/WEB-INF/browsers/`，与正式环境同路径）：

    python scripts/dev.py install-browser

或直接：

    java -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*" com.DocSystem.agent.browser.BrowserRuntime

说明：`WebRoot/WEB-INF/browsers/` 已加入 .gitignore，且 PublishDev.bat 把它列入排除清单
（运行时产物不覆盖/不删除）；本机已有用户级缓存时无需预热——解析链会回退到缓存。

## 安装包构建

1. `WebRoot/WEB-INF/lib/` 需包含 playwright-1.65.0.jar、driver-1.65.0.jar、
   driver-bundle-1.65.0.jar、gson-2.15.0.jar（经 DocSys-Libs 分发管道提供）；
2. Chromium 由 `build_release.py` 按平台分发：把各平台目录树放入
   `<BASE_DIR>\chromium\<平台键>\browsers\`（平台键 win32_x64 / linux / linux-arm64 /
   mac / mac-arm64，与 BrowserRuntime.DRIVER_PLATFORMS 一致；可用 `--chromium-dir` 另指目录），
   打包时自动放入 `docsys/tomcat/webapps/DocSystem/WEB-INF/browsers/`，并自检执行位
   （chrome-headless-shell 必须 755）、剔除 `__dirlock` 等运行期文件、核对平台匹配；
   缺输入时该平台包不带 Chromium（仅告警，目标机可在线安装）。
