# macOS Agent 开发环境

本机已使用 Java 8、Tomcat 9.0.123 和 SQLite 编译、部署当前主仓库。
Agent 源码来自主仓库；当前实时 Office 后端按“协同服务源码 + 固定转换引擎 + 两个 rPr 源码 overlay”构建，不是整个转换引擎从源码重建。
协同服务与 rPr 源码分别位于相邻的 `DocSys-websocket`、`DocSys-Office` 仓库；`docsys-sales`、`docsys-sales-web` 不属于本轮构建输入。P2/P3 已实现并通过本轮全部验收，见 [AI Office 实施记录](AI-Office实时协作-实施.md)。

## 本机位置

| 内容 | 位置 |
| --- | --- |
| 主项目 | `/Users/freopen/Code/DocSys` |
| Office 协同服务源码 | `/Users/freopen/Code/DocSys-websocket` |
| Office rPr overlay 源码 | `/Users/freopen/Code/DocSys-Office` |
| JDK | `/Users/freopen/Library/Java/JavaVirtualMachines/zulu-8.jdk/Contents/Home` |
| Tomcat | `~/.local/share/docsys-dev/apache-tomcat-9.0.123` |
| 部署副本 | Tomcat 下的 `webapps/DocSystem` |
| 外部配置 | Tomcat 下的 `webapps/docSys.ini` |
| SQLite | Tomcat 下的 `DocSystem.db` |
| 数据根目录 | `~/.local/share/docsys-dev/data` |
| 本机管理员凭据 | `~/.local/share/docsys-dev/credentials.json`，权限 `600` |

日常开发实例只监听 `127.0.0.1:8100`；本轮 AI Office 在独立 8102 实例验收后，已按用户后续授权更新至 8100。以下 8100 命令针对日常开发实例。

- 首页：<http://127.0.0.1:8100/DocSystem/>
- Agent：<http://127.0.0.1:8100/DocSystem/web/agent/index.html>
- 管理后台：<http://127.0.0.1:8100/DocSystem/manager/index.jsp>

## 日常开发

首次构建或测试独立 Office 核验进程前，显式安装固定依赖：

```bash
python3 scripts/dev.py install-office-verifier
```

依赖只安装到 `WebRoot/WEB-INF/office-verifier/lib`，不替换旧业务依赖。`build` 和 `test` 从当前源码编译独立运行时，`deploy` 校验依赖及构建哈希；缺包或构建过期直接报错，不自动下载或回退到服务内解析。

在项目根目录执行：

```bash
python3 scripts/dev.py test
```

`test` 会从当前工作区源码快照临时编译，不需要先 `build`。首版验证环境为 macOS 单机、Python 3.9、Zulu Java 8、Tomcat 9.0.123；不会隐式改用其他 JDK 或容器版本。

### Agent 测试入口（R16）

```bash
# 查看测试，或选择短类名、完整类名、带引号的通配符
python3 scripts/dev.py test --list
python3 scripts/dev.py test --test TestToolCallParser
python3 scripts/dev.py test TestPermissionPolicy TestPermissionRules
python3 scripts/dev.py test --test 'com.DocSystem.agent.llm.Test*' --timeout 180
python3 scripts/dev.py test --name TestAuditLogSanitizer

# 运行器自身的纯脚本测试，不访问网络或启动应用
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p test_test_agent.py -v
```

`--test` / `--name` 可重复使用，未匹配的名称会报错；没有选择参数时运行 `src/com/DocSystem/agent` 下所有带 `main` 的 `Test*.java`。每次都会重新编译当前业务源码和全部 Agent 测试源码，包括未提交的新测试；选择参数只限定运行哪些类。任何编译错误都会终止本次运行，不回退到旧 classes。

测试默认只包含 Java 离线测试及测试自己建立的本机模拟 HTTP 服务，不包含 Python/shell 的真实 HTTP 验收脚本，不调用已部署 DocSys、真实模型或真实业务数据库。SQLite 持久化测试只创建独立临时数据库。新增 Java 测试也必须遵守这一范围，运行器不会仅凭文件名识别未来测试是否包含真实服务调用。

每次运行打印 `docsys-agent-tests-*` 临时证据目录，包含：

- `compile.log`：干净编译日志；classpath 不包含源码树/运行目录的旧 `.class`，并优先使用 Tomcat 9 的 Servlet API，避免 lib 中旧 Servlet alpha jar 抢先加载。
- `source/` 和 `source-sha256.json`：本次编译和源码静态检查的快照及 hash。只复制源码、相关前端/文档/技能检查材料，不复制运行 classes、用户数据库、凭据或外部 Office 编辑器。
- `cases/<完整类名>/test.log`：每类独立 JVM、工作目录、`user.home`、`java.io.tmpdir`、日志、数据和配置目录。测试启动器只建立空的临时 Servlet 上下文，不做组件扫描或加载真实数据库配置。
- `report.json`：每类 `PASS` / `FAIL` / `TIMEOUT`、退出码、耗时、精确 SKIP 原因、日志路径和复跑命令。每类默认超时 180 秒；超时或退出后清理其进程组，继续运行后续测试。有真实失败或超时则总退出码为 1。出现 `[FAIL]` 或非零失败汇总时，即使测试进程退出 0 也判失败。

证据目录保留供排障；确认不需要后可删除命令打印的该次目录。测试不会覆盖 `WebRoot/WEB-INF/classes`、Tomcat 部署副本或业务数据。不会继承模型密钥、代理配置、`JAVA_TOOL_OPTIONS` 等环境注入参数；本机模拟 HTTP 不等于真实服务验收。这里没有提供面向不可信测试代码的操作系统沙箱。

R16 首轮的环境前置 SKIP 如下；测试类的其他断言照常运行，后续回归的精确原因以对应 `report.json` 为准：

| 测试 | 精确跳过范围 |
| --- | --- |
| `TestSkillExecEncoding` | Windows 且默认 GBK 才适用的 3 条断言；UTF-8、ASCII、空输出和技能检查继续 |
| `TestPermissionErrorCoding` | 缺失私有 `websocket/BussinessController.java` 时，仅该文件静态扫描 |
| `TestToolOnboarding` | 上述私有文件缺失时，仅 `/Bussiness/addDocShare.do`、`/Bussiness/deleteDocShare.do` 两个映射；其他缺失端点仍失败 |
| `TestLoginUserResponseContract` | 缺失私有 `websocket/OfficeController.java` 时，仅 `downloadHistory`、`downloadHistoryDiff`、`downloadfile` 三个下载白名单站点；其余契约和反向自测继续 |

这些是断言/检查项 SKIP，不能把整个类记为未运行，也不能用它们忽略类内其他失败。私有源码存在时恢复相应断言；完整源码环境的缺失或违规不能被跳过。

R16 首次验证（2026-11-10，macOS ARM64 / Zulu 8）：475 个源码文件在临时目录编译，66 个 Agent 测试类通过，0 FAIL、0 TIMEOUT，9 个精确环境检查项 SKIP；8 个脚本单测通过。另在临时副本中注入公共源码缺失、未知端点、私有源码违规、下载契约违规，均保留 FAIL/exit 1；实际 Java 超时探针返回 TIMEOUT/exit 1。运行 classes/资源的 659 个文件 hash 未变。结果对应报告中的源码快照，不自动覆盖后续并行修改；没有执行 build/deploy/run 或真实模型验收。

本轮 P2/P3 全量回归为 98 个 Agent 测试类、0 FAIL、10 项 SKIP。另已通过真实产品 worker 21 项检查与 96 项 run-property 回归。Service 生命周期、关闭保存、真实模型与真人并发、同段冲突及无真人打开场景均已通过，详见 AI Office 实施记录。

首次启用网页 Office 编辑器时执行：

```bash
python3 scripts/dev.py install-office
```

该命令安装官方 `office-editor` 的固定版本、生成字体库并复制 AI 专用插件，完成后仍需按下面的流程停服、部署、启动。使用固定 Java 转换引擎及下节的两个 rPr overlay；无需在 macOS 上运行包内的 Linux/Windows 转换程序。

### 当前实时 Office 后端构建（P2/P3）

从项目根目录执行，`--office-source` 为必填参数，与协同服务源码和空输出目录一起提供：

```bash
python3 scripts/office/build_backend.py \
  --websocket-source /Users/freopen/Code/DocSys-websocket \
  --office-source /Users/freopen/Code/DocSys-Office \
  --output /tmp/docsys-office-backend-p23
```

构建从源码编译协同服务与主工程，仅对固定转换引擎中的 `Binary_rPrReader`、`Binary_rPrWriter` 两个类应用源码 overlay。当前记录为 424 个主工程业务源码、37 个协同服务源码；其余转换引擎仍使用固定发布二进制。当前 `mxsdoc.jar` SHA-256：

```text
48095f57a3422ef81e70d7e4c88e1acb96bdc81d05f440a196398a4455823404
```

输出目录包含 `mxsdoc.jar`、主工程 `classes/`、`build.json` 和 run-property 回归日志。脚本不安装或部署产物；部署前须核对所用 jar、classes 与构建记录一致。`dev.py build` 只编译主工程，不替代这个协同服务与 rPr overlay 构建步骤。

Agent 已接入 DOCX 专用 `office_read`、`office_edit`、`office_screenshot` 及确认、审计和受保护截图流程；旧 `edit_office`、`agentEditOffice.do`、`OfficeDocEditor` 的 POI 编辑路径已删除。`write_office` 保留新建文件，`get_doc` 保留快速全文读取；活动会话读取和编辑使用新工具。

P2/P3 已通过本轮验收：特殊字符传输与读取、取消、会话删除、实际 120 秒空闲关闭、进程回收与保存均通过；真实模型与真人同时编辑、同段冲突，以及无真人打开时的编辑与空闲保存也通过。实时编辑成功回执不能当作磁盘已持久化的证明，部分成功或冲突不能记为整批成功。

### 日常开发实例部署

停止正在运行的开发 Tomcat 后，部署并前台启动：

```bash
python3 scripts/dev.py deploy
python3 scripts/dev.py run
```

`run` 占用当前终端，按 Ctrl+C 停止。首次搭建时由助手启动的进程，可用下面的命令找到 PID，再对该 PID 执行 `kill -TERM PID`：

```bash
lsof -nP -iTCP:8100 -sTCP:LISTEN
```

`build` 编译主仓库业务 Java 源码，并复制 XML、properties 等资源。使用 `-g` 保留参数绑定所需的调试信息；不加它，旧版 Spring 会报 `parameter name information not found`。测试类不进入业务编译。`test` 的编译产物只用于上述隔离测试，不能作为部署产物。

`deploy` 把 WebRoot 复制到运行目录，并恢复外部目录中的系统和数据库配置。数据库不在部署目录内。为避免覆盖运行中的类，端口 8100 被占用时部署会停止。脚本会清除旧 `.class`，但不自动删除已从源码移除的其他资源；删除或改名资源文件时，需要同步检查部署副本。

部署输入为主仓库 `WebRoot/WEB-INF/classes`（需先用当前源码 `build`）、`WebRoot/WEB-INF/lib/mxsdoc.jar`、独立安装的 `WebRoot/web/static/office-editor` 和 `scripts/office/docsys-ai` 插件。当前实时 Office 后端 jar 应使用上节的源码构建产物，不能将初始 DocSys-Libs jar 视为等价版本。`deploy` 不下载或构建这些组件，也不从测试目录部署；协同服务与 rPr 源码仍由相邻仓库提供。

改前端页面可直接执行 `deploy`；此简化流程同样要求先停服。改 Java 或 Mapper/XML 后先 `build`，再 `deploy`、`run`。

## 主要修改位置

| 功能 | 文件或目录 |
| --- | --- |
| Agent HTTP/SSE 接口 | `src/com/DocSystem/agent/controller/AgentController.java` |
| 工具调用循环 | `src/com/DocSystem/agent/orchestrator/ToolUseLoop.java` |
| 模型请求 | `src/com/DocSystem/agent/llm/` |
| 工具实现 | `src/com/DocSystem/agent/tool/` |
| 权限判定 | `src/com/DocSystem/agent/permission/` |
| 数据访问 | `src/mapper/`、Agent 内 repository/session 包 |
| Agent 页面 | `WebRoot/web/agent/index.html` |

模型列表初始为空。登录后在管理后台的 AI 接入设置中填写模型；环境搭建未使用其他项目的 API 密钥。

## 依赖与容器配置

依赖位于 `WebRoot/WEB-INF/lib`，主仓库已经忽略此目录。来源：

```bash
git clone --depth 1 --branch master https://gitee.com/RainyGao/DocSys-Libs.git WebRoot/WEB-INF/lib
```

初次搭建使用提交 `296d5e91f9da9f1f0b7269ea67a51adf33416b30`，提交说明为 `mxsdoc.jar for 2.02.90`。该依赖快照是固定转换引擎的基础输入；当前实时 Office jar 还包含协同源码与两个 rPr overlay，构建方式和产物 hash 见上节。主仓库没有有效 gitlink，`git submodule update` 不会下载依赖。

### 固定补充依赖：vavr 0.10.2

本地 resilience4j core/retry/circuitbreaker 均为 1.7.1，其 Maven Central 官方 POM 均声明 `io.vavr:vavr:0.10.2`（compile）。现有 libs 快照缺少此 jar，会导致使用 circuit breaker 的生产类与测试出现 `NoClassDefFoundError`；它是生产依赖缺口，不是用来跳过测试的补丁。依据：[core POM](https://repo.maven.apache.org/maven2/io/github/resilience4j/resilience4j-core/1.7.1/resilience4j-core-1.7.1.pom)、[retry POM](https://repo.maven.apache.org/maven2/io/github/resilience4j/resilience4j-retry/1.7.1/resilience4j-retry-1.7.1.pom)、[circuitbreaker POM](https://repo.maven.apache.org/maven2/io/github/resilience4j/resilience4j-circuitbreaker/1.7.1/resilience4j-circuitbreaker-1.7.1.pom)。

```bash
python3 scripts/dev.py install-test-deps
```

该命令只下载 [vavr-0.10.2.jar](https://repo.maven.apache.org/maven2/io/vavr/vavr/0.10.2/vavr-0.10.2.jar)，安装到 `WebRoot/WEB-INF/lib/vavr-0.10.2.jar`，不升级其他依赖。SHA-256 固定为：

```text
1b2ae46cf352627e05b39ac1f1d3bda7b285a8f643cdc7472aea4aa279492e54
```

下载先写临时文件，校验通过后才安装；已有同名文件 hash 不符时拒绝覆盖。`test`、`build`、`deploy` 会检查固定 jar；普通测试不联网补依赖。虽然命令名是 `install-test-deps`，该 jar 也需要随正式 WebRoot/lib 分发。主仓库忽略整个 lib 目录，因此新机器仅拉主仓库不会取得它：应执行此命令，或将同 hash 的固定 jar 放进分发包的 `WEB-INF/lib`。随后正常部署时它会随 WebRoot 复制，测试命令自身不部署。

Tomcat 来自 Apache 官方 `apache-tomcat-9.0.123.tar.gz`，下载后已通过官方 SHA-512 校验。本机 `bin/setenv.sh` 指定 JDK 8、UTF-8、最大堆 2 GB 和 `-Ddocsys.url=http://127.0.0.1:8100/DocSystem`。

`conf/server.xml` 的 HTTP Connector 使用 `address=127.0.0.1`、`port=8100`、`URIEncoding=ISO-8859-1`，以匹配项目旧接口已有的中文 query 解码逻辑。Host 的 `deployIgnore=docSys\.ini` 防止把外部配置目录当作 Web 应用发布；shutdown 端口禁用，使用 Ctrl+C 或 SIGTERM 停服。

## 初次搭建的验证记录与范围（2026-11-08）

- 414 个业务 Java 文件编译通过。
- 工具调用解析测试：55 passed；权限策略测试：92 passed。
- 数据库初始化、创建首位管理员、登录通过。
- 仓库列表、Agent 健康检查（dbStatus=UP）、会话列表、模型列表接口通过。
- 中文会话创建、列表回读、删除通过。
- 首页、仓库页、Agent 页面 HTTP 200。
- 初次搭建时未配置真实 LLM，未验证真实模型对话；11 月 9 日的后续实测见 [交接记录](../CONTEXT.md)。
- Office 初次安装与验证结果见下节。
- 首次空库启动时，现有定时任务会先报 `agent_sessions` 缺表；完成应用初始化后该表已创建。首次建库还遗漏 `system_setting` 初始化，本次通过再次调用应用初始化接口完成；未改动业务源码。

本机容器日志在 Tomcat 的 `logs/`；由助手启动时控制台日志写入 `logs/dev-console.log`。

## Office 初次安装与实测历史（2026-11-08）

以下为初次安装阶段记录；P1 身份与权限历史、P2/P3 当前进度分别见 [AI Office 实施记录](AI-Office实时协作-实施.md)，不能用这些历史检查代替本轮最终验收。

- 来源：`.gitmodules` 指定的 `https://gitee.com/RainyGao/office-editor.git`，固定提交 `2a8be618d8c30b24b63e8383c4df6188c3361481`。源码资源位于 `WebRoot/web/static/office-editor`，随 `deploy` 复制至 Tomcat；生成物及组件仓库不纳入主仓库。
- 使用已安装的 Zulu 8 ARM64、`mxsdoc.jar`、GraalJS 21.2.0 和 macOS ARM64 FreeType 依赖；未更换转换引擎或 JVM。
- 使用组件自带字体（含中文字体），`use-system=false`，生成 185 个网页字体文件、两份 `AllFonts.js`、`font_selection.bin` 和缩略图。字体索引使用 `../../../fonts/` 相对路径，可随部署复制。
- 服务已重启；`getOfficeFontsStatus.do` 返回 `installed=true, ready=true, missing=[]`，`getOfficeEditorConfig.do` 返回内置编辑器 API，Office 打开链接不再返回 `dataEx=unknown`。
- 在独立的无登录态 Chrome 测试进程中登录本机服务，分别打开 `.docx`、`.xlsx`、`.pptx` 样例，完成文字或单元格修改、保存、关闭、重新打开。独立解析落盘 OOXML，三类文件均包含新增文字；`getDoc.do` 也能读回新增文字。
- 当时保存提示先表示编辑增量已保存；关闭编辑器后约 12 秒完成原格式文件写回。旧 POI 路径当时要求与网页交替编辑前先关闭并核对落盘；当前实时 Office 路径加入活动协同会话，其聊天删除、取消、120 秒空闲关闭保存已在隔离 8102 验证。
- 验证样例保留在仓库 1 根目录：`office-smoke-20261108.docx/.xlsx/.pptx`。截图、字体日志和诊断记录位于 `~/.local/share/docsys-dev/office-smoke/`。

### 初次验收发现的问题及后续状态

1. 当时用户的含数学公式 Word 文档无法打开。ZIP 与 XML 校验通过，独立调用同一 Java 转换引擎复现 `StackOverflowError`，堆栈反复指向 `COMathPara.Init(COMathPara.java:143)`；这是公式解析递归缺陷，安装组件不能修复。原文件 SHA-256 校验未变，文本读取接口成功。当时未取得对应源码，仅有公开依赖中的编译产物。诊断日志：`office-smoke/conversion-probe.log`。本轮两个 rPr overlay 的通过结果不能证明该公式问题已修复。
2. 网页编辑器保存后的三个样例，当时经 `agentEditOffice.do` 修改均被部件不变量校验拒绝，提示关系、样式、主题或布局等非目标部件发生变化；拒绝操作未写入。后续 `efd4a37f5` 修复后保留非目标部件，并已复测网页保存的 docx 副本，详见 [11 月 9 日交接记录](../CONTEXT.md)。当前 P2/P3 已删除该旧 POI 编辑路径，改为新 Office 工具加入活动协同会话；上述结果仅为历史，当前真实模型与真人并发、同段冲突及 POI 落盘核对已在隔离 8102 通过。
3. 缺少编辑器时的旧前端提示仍会拼接空 `msgInfo` 成 `undefined`；本次通过补齐组件解除该触发条件，未修改错误处理代码。
