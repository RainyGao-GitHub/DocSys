# Chromium 二进制管理（安装/分发/打包）

> 创建：2026-12-01。用户指定更换新 session 做本任务。
> 状态：**已实施完成（2026-12-03），三场景全部落地并通过验证**。待用户验收。

## 三个场景

1. **WAR 包安装**：WAR 不含 Chromium（每平台解压后约 200-300MB，所有平台合计约 1-1.2GB，全部放进去 WAR 会超过 1GB），需要管理台安装或自动安装（参照字体库模式）
2. **开发环境**：Chromium 准备逻辑应在源码路径内（保证部署不丢），不能依赖外部脚本
3. **各平台安装包**：参照 JVM 二进制的平台分发包模式，每平台只放对应平台的 Chromium

## 决策点（已裁定 2026-12-01）

1. **Chromium 放 `WEB-INF/browsers/`**——保持开发环境和正式环境路径一致，`BrowserRuntime.browsers()` 的解析链已天然支持此位置。PublishDev.bat 排除清单需追加此目录（运行时产物不覆盖/不删除）。build_release.py 按平台放对应 Chromium 到此路径。
2. **driver-bundle jar（229MB）保留在 WEB-INF/lib**——它包含全部 5 个平台的 node 二进制（每平台约 150MB node + 共享 cli.js/package），一个 jar 支持所有平台，WAR 包含它即可全平台运行（Chromium 才是必须按平台分发的部分）。
3. **自动下载默认 false**（`docsys.browser.download=false`）——私有部署可能无外网；正常情况下用户使用对应平台的安装包（build_release.py 分发），只有 WAR 直接部署且无安装包的用户才需要管理台手动在线安装。`BrowserRuntime.installChromium` 的自动触发逻辑保留但受此开关控制。
4. **版本管理暂不支持自动升级**——Playwright for Java 升级时，各平台安装包中 Chromium 同步升级（一起打包分发）；WAR 直接部署且升级了 Playwright 版本的用户需手动重装 Chromium。管理台显示当前版本但不提供一键升级。

## 实施记录（2026-12-03）

### 场景 1：管理台在线安装（后端 + 前端）

- `BrowserRuntime.java`：
  - `installChromium(home)`（首次使用自动下载）：开关默认值翻转为 **false**，报错文案带指引（开启开关/管理台安装）；仍只装入用户缓存、已捆绑时跳过。
  - 新增 `installChromiumBundled(home, progress)`（显式安装，管理台/CLI 共用）：**不受开关限制**；目标 `WEB-INF/browsers`；CLI 先下载到 `WEB-INF/browsers.part-*` 暂存目录（同卷），成功后逐项 rename 入位——失败的半成品绝不暴露（空 bundled 目录会遮蔽缓存回退层，实测抓出并修复）；CLI 产物全部移入（chromium_headless_shell-*、ffmpeg-*、winldd-*）；无可定位 webapp 时退化为装用户缓存。`finally` 清理暂存。
  - `chromiumMissing` 抽出 `chromiumExecutablePresent` 复用；新增 `chromiumRevision()`、`chromiumLocation(home)`（bundled/cache，不暴露绝对路径）供状态查询。
  - `downloadChromium(root, target, progress)` 抽为共用核心：CLI stdout 进度行（截 \r 取最新段、去控制字符、160 字符截断）喂给 progress 回调；stderr 静默排空；15 分钟超时。
  - `main()`（dev.py install-browser 入口）改走 `installChromiumBundled` 并打印进度。
- `BrowserService.java`：新增 `chromiumStatus()`（readiness + revision + location）、`installChromium(progress)`（转发 BrowserRuntime，home 与 worker 同源解析）。
- `BussinessController.java`：新增 `getChromiumStatus.do`（登录校验，只读：ready/reason/revision/location/installing/taskId/taskInfo）与 `installChromium.do`（超管校验；LongTermTask + `chromiumInstall` daemon 后台线程；已就绪拒绝、安装中复用任务，幂等）；进度行透出给 queryLongTermTask 轮询。参照 autoGenerateOfficeFonts 的后台线程模式（不占请求线程）。
- 前端：`WebRoot/manager/tmpl/systemChromium.html` + `_en.html`（只读状态表格 + 在线安装按钮）；`main.js` 新增 `showSystemChromium`/`refreshChromiumStatus`/`renderChromiumStatus`/`installChromiumConfirm`/`startInstallChromium`（安装中 5 秒轮询、按钮禁用）；`sidebar.html`/`sidebar_en.html` 两处菜单各加入口。

### 场景 2：开发环境

- `scripts/dev.py install-browser` 无需改动（调 `BrowserRuntime.main`，现在装入 `WebRoot/WEB-INF/browsers`，与正式环境同路径）。
- `Docs/scripts/PublishDev.bat`：`XD_RUNTIME` 追加 `%SRC%\WEB-INF\browsers`，头部 EXCLUSIONS 注释同步。
- `.gitignore` 已有 `/WebRoot/WEB-INF/browsers`（无需改）。
- 行为说明：本机已有用户级缓存时 main() 会短路（缓存已满足就不重复装 bundled）——解析链回退缓存照样可用，不强制复制。
- 本机工作区 `WebRoot/WEB-INF/browsers` 已实测就位（chromium_headless_shell-1254 + ffmpeg-1013 + winldd-1007，约 290MB）。

### 场景 3：build_release.py 按平台分发

- 常量：`CHROMIUM_SEARCH_DIRS`（默认 `<BASE_DIR>\chromium`）、`CHROMIUM_REL = tomcat/webapps/DocSystem/WEB-INF/browsers`、`CHROMIUM_NOISE`（__dirlock/.DS_Store/desktop.ini）、`CHROMIUM_EXEC_BASENAMES`（chrome-headless-shell(.exe) → 755）、`_CHROMIUM_DIR_FAMILY`（平台匹配自检表）。
- `PLATFORMS` 六个平台各加 `chromium="<平台键>"`（win32_x64/linux/linux/linux-arm64/mac/mac-arm64/win32_x64，与 BrowserRuntime.DRIVER_PLATFORMS 一致）。
- `find_chromium(roots, key)` 找 `<root>/<key>/browsers/chromium_headless_shell-*`；缺输入时该平台包不带（告警不阻断，`--list` 也展示）。
- `graft_chromium()` 写入归档（显式 mode；噪音剔除）；payload 里手工放置的 WEB-INF/browsers 一律不入包（防 644 丢执行位，单一来源只走 graft）。
- `check()` 自检新增：Chromium 成员执行位（755）、运行期文件（__dirlock 等）、平台匹配（win 包含 linux64/mac 目录即 FAIL；mac-arm64 按 macos 家族放行）。
- `main()` 新增 `--chromium-dir`（可多次），传入 build；`--list` 展示各平台 Chromium 可用性。

### 配套

- 文档同步：`scripts/browser/README.md`、`devDocs/Agent部署与验收指南.md`（解析链、默认关闭口径、打包说明）。
- **在线升级包剔除（2026-12-03 追加）**：`build_upgrade_war` 无条件剔除 `WEB-INF/browsers`（与平台包 build() 同口径），命中时告警提示"原始 WAR 导出混入，排查源头"。背景：Eclipse 导 WAR 无子目录排除机制（WTP wb-resource 无 exclude 属性），dev 工作区的 Chromium 可能混进原始 WAR；平台包已有剔除、升级包此前是缺口。实测：假 war 工作区 2 个 browsers 文件被剔除+告警，正常条目原样入包。**已知副作用**：docsys_upgrade.sh/bat 整目录替换 webapps（旧目录进备份）⇒ 在线升级后目标机 WEB-INF/browsers 不在新目录，需管理台重新在线安装（符合裁定4口径）；如需保留可后续给升级脚本加"从备份搬运 browsers"，未实施。
- **剔除上移第一阶段 + 官网 war 生成器（2026-12-03 深夜追加，2026-12-04 补开发材料剔除）**：
  - `build_release.py` 抽出共用函数 `drop_war_browsers(docsys_dir)`（删 `WEB-INF/browsers` + `browsers.part-*` 中断残留）与 `drop_dev_material(docsys_dir)`（删 `WEB-INF/classes/com/DocSystem/websocket/office/{docs,devDocs,test}`，PublishDev XD_DEV 同裁定），挂进 `convert_war` 解压后（1.1/5、1.2/5）；`SALES_REMOVE_DIRS` 里的 office/test 条目移除（单一来源）；build() 的 payload 剔除与 build_upgrade_war 的打包剪枝降级为兜底。
  - 新增 `WebRoot/web/sales/docsysReleaseScripts/build_official_war.py`：官网（dw.mxsdoc.com，Linux）升级 war 生成器——原始 war（Eclipse 导出、不混淆、保留 sales）→ ①解压（含 cp437→GBK 条目名还原）②删 browsers + 开发材料 ③字体库处理（Fonts.zip 并入 → 缺失才生成 → 删 core-fonts；`--skip-fonts` 跳过=保留 core-fonts 不动字体）④回打 war。护栏同步加断言（35 项全过）。
  - **实测 2.02.92-1 体积归因（回答"为什么 war 比安装包大很多"）**：① Eclipse 会把 src 的 office/{docs,devDocs,test} 资源全拷进 WEB-INF/classes——`office/test`（含 test/tmp 测试运行产物）源码树实测 **2.1GB**、war 内压缩后 1.35GB，这是最大项（混淆不是主因：war 里真实 .class 仅 ~50MB，混淆后 2.2MB，只省 48MB）；② lib 660MB 带全平台 opencv/ffmpeg/openblas 原生 jar（安装包按平台裁到 307MB）；③ 原始 war 不含 office-editor/fonts（Windows 开发流字体只在部署副本）⇒ full 模式补生成 +482MB。
  - **最终产物**：slim（`--skip-fonts`，只删 browsers+开发材料）**1198.4MB**（test 31713 个文件剔除，瘦身 1466MB）；full（默认，含预生成字体+删 core-fonts）**1567.0MB**（瘦身 1097MB，官网升级后字体即用）。原始 war 2664.4MB 未动。
- 护栏：新增 `src/com/DocSystem/test/TestChromiumRuntimeGuard.java`（35 项源码级检查：默认开关、捆绑层目标、暂存入位、端点校验/后台线程/幂等、PublishDev 排除、build_release 防线（第一阶段双重剔除/升级包兜底/开发材料）、官网脚本复用、.gitignore、前端入口）。

## 验证记录（2026-12-03）

- 编译：BrowserRuntime/BrowserService/BussinessController/TestChromiumRuntimeGuard 全部 javac 通过（JDK 1.8.0_162）。
- 探针实链（JVM 直调 installChromiumBundled）：CLI 下载进暂存 → rename 入位 → INSTALL_OK、location=bundled、missing=null；幂等重跑瞬时成功；空 home 下 main 报 "already present: WebRoot\WEB-INF\browsers"（捆绑层优先）；暂存目录无残留。首轮测试抓出跨盘 move 抛 DirectoryNotEmptyException + 失败残留空 bundled 目录遮蔽缓存两个缺陷，已用 WEB-INF 下同级暂存方案修复并复测通过。
- build_release：假树实打 docsys-win 包（238 秒）→ 自检 PASS，"Chromium 已随包分发（5 条目）"；zip 内 chrome-headless-shell.exe=755、pak=644、__dirlock 已剔除；构造坏包（linux64 目录进 win 包 + 644 shell + __dirlock）→ 自检 FAIL 且三类问题全部命中。
- 护栏：TestChromiumRuntimeGuard 31/31 通过；TestOfficeFontsAutoGenGuard 21/21 无回归。
- 测试产物已清理（临时 home/探针/1.3GB 测试包）。

### dev Tomcat 实机验收（2026-12-03 晚，场景1 全链路）

前置：PublishDev 发布新类（首次 /MIR 未拷全 javac 隐式编译的 941 个 websocket office 类，二次发布补齐——CLAUDE.md 教训"发布前核对 classes 一致性"再次应验）；docsys_restart.bat 后台启动；浏览器以 Admin 登录管理台实测。

1. **状态卡片**：系统管理 → Chromium运行时 页面正常渲染（菜单位于 Office编辑器 之后）；初始状态"已就绪 / 版本 1254 / 用户级缓存"（部署副本无捆绑目录、正确回退缓存层）。
2. **在线安装全链路**：移开用户缓存制造缺失 → 状态变"缺失: Chromium 可执行文件缺失或不可执行"、按钮可用 → 点击安装 → 确认框 → 后台 LongTermTask 下载（123.2 MiB，CDN 本次较慢约 13 分钟，15 分钟超时内完成）→ 状态区实时显示 CLI 进度行（百分比/版本/来源 URL）→ 完成后"已就绪 / 随包分发（WEB-INF/browsers）"。落盘核实：部署副本 WEB-INF/browsers 含 chromium_headless_shell-1254(287M) + ffmpeg-1013(3.9M) + winldd-1007(260K)，无 browsers.part-* 暂存残留，工作区目录未被触碰。
3. **幂等拒绝**：已就绪状态下再次点安装 → 服务端拒绝（日志仅一条请求、未启线程）→ 前端提示"安装失败:Chromium 运行时已就绪，无需安装！"，状态保持已就绪。
4. 收尾：用户缓存备份已还原（部署副本捆绑层优先于缓存，不受影响）。dev Tomcat 保持运行供用户查验（管理后台-系统管理-Chromium运行时）。

附注（自动化经验）：管理台 qiao.bs 模态框未关闭时会挡住 Playwright 指针点击（actionability 超时），DOM click 可绕过；属测试手段问题，非产品缺陷。

## 下一步

1. 用户验收（dev Tomcat 已在运行，可直接进 管理后台-系统管理-Chromium运行时 查看；正式发布时把各平台 Chromium 放入 `<BASE_DIR>\chromium\` 后跑 build_release.py）
2. 遗留（未做，超本卡范围）：Playwright 升级时 Chromium 的版本比对提示（管理台显示 revision 已有，升级重装靠人工）

## 追加：手动上传安装 + 安装状态可观测（2026-12-04 晚）

**动因**：dw.mxsdoc.com 在线安装未成功且无从排查——① 在线安装失败原因被吞（CLI stderr 静默丢弃、任务结束后错误不再展示）；② 无手动安装入口（服务器无外网时无解）。

**实现**：
- `BrowserRuntime.installChromiumBundledFromZip(home, zip, progress)`：zip 解压到 WEB-INF 下暂存目录（条目名防 zip-slip、容忍套一层 browsers/ 包裹、剔除 __dirlock 等噪音、POSIX 恢复 chrome-headless-shell 执行位、校验钉死 revision）后复用 adoptStagedBrowsers 入位；installChromiumBundled 的入位循环抽为共用 `adoptStagedBrowsers`。
- `downloadChromium` 捕获 stderr 尾部（≤500 字符清洗后）拼进失败信息——网络类错误（DNS/TLS/HTTP）从此可见。
- `BussinessController`：`uploadInstallChromium.do`（超管；**走「系统升级」同款 DocUpload 分块续传通道**，`constants.DocUpload.InstallChromium=4` → `docSys.ini/chromium-upload/`，端点按 name/size 定位已上传文件，`getLocalRootPathForUsage` 加分支）；安装结果落盘 `chromiumInstallState.json`（lastResult/lastError/lastTime，跨重启），`getChromiumStatus.do` 暴露；`finishChromiumInstallTask` 统一收尾（在线/上传共用）。注意：Constants.java 与 constants.java 在 Windows 上是同一文件（大小写不敏感），勿按两个文件重复编辑。
- 前端：systemChromium（zh/en）加「上传安装...」按钮 + 隐藏 file 控件；main.js 的 `ChromiumRuntimeUpload`（DocUpload usage=4，进度条/断点重传，与系统升级同交互）+ 状态区在缺失时展示"最近一次安装失败(时间)：原因 + 处置建议"。
- 护栏加 4 项断言（39 项全过）。

**实测（dev Tomcat）**：坏包（版本不符）→ 任务失败 + lastError 精确 + 状态文件落盘 + 页面跨刷新展示；好包（304MB、含 browsers/ 包裹层，预置于分块上传目标目录后按 name/size 触发）→ 安装成功 ready/bundled、暂存与上传包自动清理。**分块上传 UI（进度条/重传）无法无头自动化，需用户手动点一次「上传安装」做最终确认**（DocUpload 机制与系统升级共用未改动，风险低）。

**给官网的建议**：在线安装失败大概率是服务器访问不了 cdn.playwright.dev——新 war 部署后可先看状态行的失败原因（现在会显示具体错误），或直接用上传安装；也可给服务器配置 `-Ddocsys.browser.downloadHost=https://cdn.npmmirror.com/binaries/playwright` 后重试在线安装。

## 追加：全平台运行时预取（2026-12-04 深夜）

**动因**：① 官网（Linux）需上传安装但 Windows 本机只有 win 版；② build_release 的 `<BASE_DIR>\chromium\<平台>\browsers\` 输入位一直空着。

**实现**：新增 `WebRoot/web/sales/docsysReleaseScripts/fetch_chromium_runtimes.py`（可复用）：
- 下载规则从 driver coreBundle.js 注册表提取（cftUrl：`builds/cft/<browserVersion>/<dir>/chrome-headless-shell-<dir>.zip`，dir=win64/linux64/linux-arm64/mac-x64/mac-arm64；ffmpeg/winldd 同源）；版本与 revision 从 driver jar 的 browsers.json 读取（Playwright 升级后换 jar 重跑即可）；
- 镜像 npmmirror 优先、官方 CDN 兜底，zip 完整性校验后展开到 build_release 布局，并按平台打上传安装 zip；幂等（已存在跳过，--force 重下）；
- 顺带修正 build_release `_CHROMIUM_DIR_FAMILY` 为真实内层目录名（win64/linux64/linux-arm64/mac-x64/mac-arm64——原 "mac" 猜测有误，mac-x64 不带后缀的情况不存在）。

**产出**（C:\docsysRel\ForReleaseBuild\chromium\）：5 平台目录（build_release `--list` 全部 Chromium ✓）+ upload-zips\ 5 个上传包（win 134.6 / linux 125.0 / linux-arm64 125.1 / mac 108.2 / mac-arm64 103.0 MB，zip 根级即 browsers 内容）。官网用 chromium-runtime-linux.zip 上传安装。
