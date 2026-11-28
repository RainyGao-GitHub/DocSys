# Agent 部署与验收指南

适用范围：**单服务器首版，macOS 本机验证环境**。编写日期：2026-11-10。

本指南面向部署、升级和发布验收。当前97类源码回归、真实HTTP/UI、双用户/聊天隔离、Office普通样例往返和专用Chromium已通过；后补现有ds-new真实模型任务、私人技能/流程及收尾检查样例已完成。**用户决定本轮只验现有文本模型，图片识别保留未通过；限定范围可开始使用，不宣称R01–R16全能力通过。**每份报告对应其源码快照，证据与后续定向修复见 [本轮验收记录](Agent验收记录-2026-11-10.md)。

- 日常开发、测试运行器选项、历史搭建记录见 [macOS Agent 开发环境](macOS-Agent开发.md)。本文不复制其历史计数和排障过程。
- 交付要求和主线证据台账见 [Agent 可交付版本实施与验收](Agent可交付版本实施与验收.md)。本文末尾给出 R01–R16 发布验收清单。
- 浏览器独立安装、注册接口和真实本地验收见 [scripts/browser/README.md](../scripts/browser/README.md)。

## 1. 环境与路径约定

本机核对环境为 macOS 27.2 / arm64、Zulu Java 8u492、Python 3.9.6、Tomcat 9.0.123、SQLite。浏览器运行环境固定 Playwright for Java 1.65.0（自带驱动，不依赖系统 Node.js/npm）。源码仍使用 Java 8、Spring MVC 4.3.8 和 javax.servlet；不能将 Tomcat 10/11 当作直接替代品。本版不声明 Linux、Windows、容器或多节点部署已经验收。

以下命令从仓库根目录运行；路径中的 ~ 指服务运行用户的主目录。

| 内容 | 默认或本机验证位置 | 运维含义 |
| --- | --- | --- |
| 源码及部署输入 | 仓库的 src/、WebRoot/ | test 产物不从这里部署；build 才写入生产 classes |
| 开发运行根目录 | ~/.local/share/docsys-dev | scripts/dev.py 的固定本地约定 |
| Tomcat | ~/.local/share/docsys-dev/apache-tomcat-9.0.123 | 本指南的唯一容器版本 |
| 应用副本 | Tomcat/webapps/DocSystem | 由 deploy 复制，不在运行中覆盖 |
| 外部配置 | Tomcat/webapps/docSys.ini | 系统配置、数据库配置和安装状态；需要单独备份 |
| SQLite | 本机配置为 Tomcat/DocSystem.db | **实际位置以 db.url 为准**；DBStorePath 不等于 JDBC 数据库路径 |
| 文档数据根目录 | 本机为 ~/.local/share/docsys-dev/data | 以 MxsDocDataRoot 及各显式路径配置为准 |
| 浏览器 runtime | ~/.local/share/docsys-dev/browser-runtime | 可由安装参数和 JVM 参数改为其他绝对路径 |
| 浏览器截图 | 默认 runtime/artifacts | 可用 docsys.browser.artifacts 单独配置，必须在 WebRoot 外 |
| 临时附件 | java.io.tmpdir/DocSysAgentUpload | Tomcat 启动方式可能改变 java.io.tmpdir，不应假定永远是 /tmp |

本机开发 HTTP Connector 监听 127.0.0.1:8100；应用路径为 /DocSystem。初次搭建 Tomcat 时沿用 [开发文档的容器配置](macOS-Agent开发.md)：指定 Java 8、UTF-8、合理 JVM 堆大小及 docsys.url；保留旧接口所需的 URIEncoding=ISO-8859-1；Host 排除 docSys.ini 配置目录。不要仅因为系统默认 java 是 21 就让脚本或容器隐式切换 JDK。

常用入口：

- 首页：<http://127.0.0.1:8100/DocSystem/>
- Agent：<http://127.0.0.1:8100/DocSystem/web/agent/index.html>
- 管理后台：<http://127.0.0.1:8100/DocSystem/manager/index.jsp>
- 健康：<http://127.0.0.1:8100/DocSystem/agent/health>
- 管理员指标：<http://127.0.0.1:8100/DocSystem/agent/metrics>

远程访问、TLS、反向代理和公网暴露不在本机首版验收结论内。当前限流取 socket peer 的 remoteAddr，不信任来路 X-Forwarded-For；经同一代理访问可能共享一个 IP 配额。

## 2. 依赖来源、版本与许可证

发布包应记录主仓库提交、外部依赖提交、jar/hash、运行时版本及许可证文件，不能仅记录“使用 master/latest”。

| 组件 | 本版固定版本或核对版本 | 来源与分发注意事项 |
| --- | --- | --- |
| DocSys 源码 | 当前部署业务代码9c57be405，证据及脚本提交另列 | 仓库 [LICENSE](../LICENSE) 为 GPL v2 文本；按实际分发形式保留许可证与相应源码要求 |
| Java | 本机 Zulu 8u492，Java 8 字节码 | [Azul 下载](https://www.azul.com/downloads/?package=jdk#zulu)；保留该发行包 LICENSE、ASSEMBLY_EXCEPTION、THIRD_PARTY_README，不把其他 JDK 的许可替代它 |
| Tomcat | 9.0.123 | [Apache 历史发行目录](https://archive.apache.org/dist/tomcat/tomcat-9/v9.0.123/bin/)；下载 tar.gz 后核对官方 SHA-512，保留 Apache 2.0 LICENSE/NOTICE |
| DocSys-Libs | 296d5e91f9da9f1f0b7269ea67a51adf33416b30 | [依赖仓库](https://gitee.com/RainyGao/DocSys-Libs)；含 mxsdoc.jar，提交说明对应 2.02.90。仓库 LICENSE 为 GPL v2 文本，各第三方 jar 仍各有许可；不要将整目录简单标成同一种许可证 |
| Java 框架与关键库 | Spring 4.3.8.RELEASE、sqlite-jdbc 3.41.2.2、Bucket4j 4.10.0、Micrometer 1.5.16 | 随固定 Libs 快照核对；相关开源组件保留其 Apache 2.0 许可证/NOTICE，SQLite 引擎与 JDBC 包的声明分别核对 |
| 补充生产依赖 | io.vavr:vavr:0.10.2 | [Maven Central 固定 jar](https://repo.maven.apache.org/maven2/io/vavr/vavr/0.10.2/vavr-0.10.2.jar)，Apache 2.0；用于 resilience4j 1.7.1，并非仅测试需要 |
| 网页 Office | 2a8be618d8c30b24b63e8383c4df6188c3361481 | [office-editor](https://gitee.com/RainyGao/office-editor)；保留编辑器、插件、字体各自版权与许可。已有包不能仅因公开下载就认定全部可按单一许可证再分发 |
| Playwright | Playwright for Java 1.65.0（playwright、driver、driver-bundle）+ gson 2.15.0 | [Maven Central](https://repo1.maven.org/maven2/com/microsoft/playwright/)；install.py 固定 sha256，Apache 2.0。driver-bundle 只解压当前平台的驱动 Node，其 LICENSE 随 driver/ 保留 |
| 专用浏览器 | Chromium Headless Shell 158.0.8127.18 / revision 1254；辅助 FFmpeg revision 1013 | 由匹配的 Playwright CLI 从官方分发地址安装。Chromium、FFmpeg 不适用 Node 或 Playwright 的单一许可，应随分发包保留上游版权和第三方声明 |

vavr 固定 SHA-256：

~~~text
1b2ae46cf352627e05b39ac1f1d3bda7b285a8f643cdc7472aea4aa279492e54
~~~

主仓库忽略 WebRoot/WEB-INF/lib 和外部 Office 内容；仅拉主仓库不会取得完整部署依赖。.gitmodules 的声明不等于有效 gitlink，不能假定 git submodule update 一次完成所有安装。新机器仅在目标目录不存在时执行：

~~~sh
git clone https://gitee.com/RainyGao/DocSys-Libs.git WebRoot/WEB-INF/lib
git -C WebRoot/WEB-INF/lib checkout --detach 296d5e91f9da9f1f0b7269ea67a51adf33416b30
python3 scripts/dev.py install-test-deps
~~~

已有依赖目录先核对提交及本地差异，不覆盖或清理其未提交内容。mxsdoc.jar 是当前外部 Office/WebSocket 后端依赖；本指南不宣称主仓库包含其完整私有源码。发布人员仍需完成 Office、字体、闭源或混合组件的分发许可核对，并把结果填入发布记录。

## 3. 命令作用与首次准备

| 命令 | 实际作用 | 成功信号及边界 |
| --- | --- | --- |
| python3 scripts/dev.py install-test-deps | 下载并验证固定 vavr jar，放入 WebRoot/WEB-INF/lib | hash 一致；已有文件 hash 不符时失败，不顺带升级其他 jar |
| python3 scripts/dev.py test | 对当前源码快照进行干净编译，运行 Agent 离线 Java 测试及自建本机 HTTP 替身 | report.json 中 FAIL/TIMEOUT 为 0，逐条核对 SKIP；不需要先 build，不访问真实模型或已部署数据库 |
| python3 scripts/dev.py build | 编译生产 Java，复制 XML/properties 等资源到 WebRoot/WEB-INF/classes | 编译退出 0；这是部署输入，不代表运行服务已更新 |
| python3 scripts/dev.py install-office | 安装固定 office-editor 并用项目 Java 工具生成字体 | API JS、AllFonts.js、font_selection.bin 和 fonts 非空；仍需部署 |
| python3 scripts/dev.py install-browser | 转发专用 runtime 安装器，固定 Playwright for Java/驱动/浏览器，不需要系统 Node/npm | manifest.json 和文件齐全，输出 JVM 配置行；不会修改 Tomcat、部署或重启 |
| python3 scripts/dev.py deploy | 清除部署副本旧 .class，复制 WebRoot，再恢复外部系统/数据库配置 | 端口 8100 必须停止监听；不会重新编译源码或下载组件，不自动清除所有旧非 class 资源 |
| python3 scripts/dev.py run | 在固定 Tomcat 目录前台执行 catalina.sh run | 当前终端显示启动日志；Ctrl+C 正常停止；不等于 health 或业务验收通过 |

初次准备建议顺序：

~~~sh
python3 scripts/dev.py install-test-deps
python3 scripts/dev.py test
python3 scripts/dev.py build
python3 scripts/dev.py install-office
python3 scripts/dev.py install-browser
~~~

install-office 依赖已准备的 Java 类和 Libs，因此先 build。浏览器安装器需要 JDK 8 的 javac 编译 worker；默认取 JAVA_HOME 或 /usr/libexec/java_home -v 1.8，可用 --java-home 指定：

~~~sh
python3 scripts/dev.py install-browser \
  --runtime "$HOME/.local/share/docsys-dev/browser-runtime" \
  --java-home /absolute/path/to/jdk8
~~~

在 Tomcat/bin/setenv.sh 中保留现有 JAVA_HOME/JRE_HOME/CATALINA_OPTS，加入安装器输出的配置行。当前本机路径无空格时示例为：

~~~sh
export CATALINA_OPTS="${CATALINA_OPTS:-} -Ddocsys.browser.runtime=$HOME/.local/share/docsys-dev/browser-runtime"
~~~

自定义路径含空格时使用安装器生成的引用方式。不要重复添加多个 docsys.browser.runtime 值。需要独立截图目录时另加 -Ddocsys.browser.artifacts=/absolute/private/browser-artifacts；未设置则使用 runtime/artifacts。runtime 必须有 worker.jar、lib/ 下的 Playwright jar、driver/ 驱动和匹配浏览器文件。Java 默认不猜测安装位置，也不在请求期间下载。

设置只对下一次启动生效；文件已安装、setenv 已写入、当前 JVM 已加载，是三个不同状态。专用 macOS arm64 runtime 不能复制为 Linux/Windows 可运行包。

## 4. 数据库：已有实例与新安装

### 已有实例

1. 按第 8 节做一致备份，记录当前 db.url、数据库类型、数据根目录和依赖版本。只记录定位与配置是否存在，不把密码/API key 填进验收文档。
2. 保留 Tomcat/webapps/docSys.ini 中的 jdbc.properties、docSysConfig.properties 及已有安装状态；保留真实数据库、仓库文件、索引和技能目录。deploy 会把外部配置恢复到应用 classes。
3. 正常启动会先执行 DocSys 的 docSysInit(false)。数据库和主系统就绪后，成功路径才调用 AgentInitService，创建缺失 Agent 表、初始化技能并应用模型配置。
4. 数据库配置变化提示 needRestart 时，先核对目标，再正常停服重启。若本来有库却出现 ERROR_DBNotExists，先查 db.url、文件位置/权限及数据库可达性，**不要点击重置、另建空库或删除原 DB 来消除提示**。
5. Agent 初始化失败可能不阻止 DocSys 首页启动。检查初始化状态和失败阶段，修复后通过正常初始化/重启重试；首页可打开不证明 Agent 表、技能、模型配置完整。

DatabaseInitializer 使用连接元数据选择 SQLite 方言，创建缺表及索引并验证表存在；这不是任意历史 schema 的全自动迁移承诺。SQLite 建表需要提交成功；不得用开发手工 SQL 或复制测试库代替正式初始化。

### 新安装

1. 准备独立、可写且位于 WebRoot 外的数据目录。在安装页面设置 MxsDocDataRoot，并核对派生的仓库、数据、日志、技能路径。已有 DBStorePath 等显式配置可能覆盖根目录派生值。
2. 为本版选择 SQLite，JDBC 关键项为 db.type、db.driver、db.url、db.username、db.password，**不是**另一个框架的 jdbc.url 命名。本地示例 URL 为 jdbc:sqlite:${catalina.home}/DocSystem.db；也可使用明确绝对路径。不要改写已有实例配置来套用示例。
3. 完成依赖、build、Office、浏览器配置后，正常 deploy/run。首次启动检测到主库尚未就绪会进入安装流程；从首页按提示进入 /DocSystem/web/install.html，用正常安装授权流程提交配置、初始化数据库并建立/确认管理员账户。
4. 安装页提交调用 DocSys 的 docSysInit(true)，由主系统创建主表，成功后再触发 Agent 初始化。配置要求重启时照提示执行；不要在 Spring 启动前单独运行 Agent 建表器。
5. 用新建管理员登录，配置模型；再建立普通测试用户与测试仓库。创建聊天、刷新回读及数据库 health 均通过后，继续真实模型/UI 验收。

初始化入口、首次授权及账户设置沿 DocSys 现有页面完成。本文不提供默认账户密码，不要求读取本机凭据文件，也不以自动读取其他项目密钥填补配置。

## 5. 停服、部署、启动及首轮核对

先在 Agent 页面停止活动任务，等待确认队列和写操作终态；已生效或结果未知的写入先记录，不能因部署而自动重放。

~~~sh
lsof -nP -iTCP:8100 -sTCP:LISTEN
~~~

若是前台 run，在所属终端 Ctrl+C；后台实例只对核对为本实例 Tomcat 的 PID 发送 SIGTERM。再次执行 lsof 确认该端口没有监听者，不使用按模糊名称批量杀 Java/浏览器进程的方式。

~~~sh
python3 scripts/dev.py build
python3 scripts/dev.py deploy
python3 scripts/dev.py run
~~~

本机已有完整依赖、源码未变且已刚 build 时不必重复 build。部署脚本会清除旧 class，但对已移除的 HTML/XML/jar 等不能假定自动同步删除；升级时根据版本差异核对部署副本，避免旧资源或双版本 jar 残留。

启动后：

1. 检查容器启动、主库及 Agent 初始化错误；不要把含密钥、用户正文的原始配置/日志复制到公开报告。
2. 打开首页和 Agent 页面，分别使用管理员、普通测试用户完成登录。
3. 查询 health，理解其各字段而不是只看 HTTP 200；接着实际完成模型请求、Office 操作、浏览器操作。
4. 留存部署提交、配置路径、依赖 manifest、测试报告路径、请求结果和产物。失败时记录已执行动作与未知结果，不盲目重复写入。

## 6. health 与管理员 metrics 的真实语义

GET /DocSystem/agent/health 的返回体是 AgentResponse，重点读取 data.status、data.ready、data.deployment 和 data.components。

| 字段/值 | 当前检查 | 不能据此推出 |
| --- | --- | --- |
| components.database = UP/DOWN | 执行会话表计数查询是否成功 | 所有表/schema、所有读写、备份恢复均正常 |
| components.model = CONFIGURED_NOT_PROBED / NOT_CONFIGURED | 可解析的默认/本人模型是否有 endpoint 和 model | 密钥有效、网络可达、模型存在、流式/工具/视觉可用 |
| components.office = INSTALLED_NOT_PROBED / NOT_INSTALLED | 编辑器 API、字体 JS、font_selection.bin 等文件存在 | 文件能正常打开、编辑保存或复杂格式保真 |
| components.browser = INSTALLED_NOT_PROBED / NOT_INSTALLED | BrowserService.readiness 检查 runtime、worker/驱动/Chromium 可执行文件和配套清单 | Chromium 已启动、页面网络可达、操作成功 |
| data.ready = true | 初始化完成及数据库、模型配置、Office 文件、浏览器文件条件同时满足 | R01–R16 已验收完成或生产 SLA 已满足 |
| status = UP / DEGRADED / DOWN | ready 为 true 则 UP；数据库可查询但其他条件不足则 DEGRADED；数据库失败则 DOWN | HTTP 200 必然表示 ready |
| deployment = single-server | 本版运行边界声明 | 多实例锁、任务路由或跨节点协调已实现 |

数据库失败时当前接口设置 HTTP 503；其他组件不足仍可能 HTTP 200，外层 success 也不等于 data.ready。模型检查与调用者身份有关：匿名请求没有个人模型视图，不能要求它与拥有个人模型的登录用户得到相同 model 结果。浏览器 readiness 的 reason 明确注明“未执行启动检查”，不返回服务器私有路径。

AgentInitService 的 ready/state 是另一项初始化状态：它描述建表、技能、配置等阶段，不是模型网络探测。LLM_SYNC 的 INVOKED 只表明旧同步 API 被调用。当前 health 已返回 components.initialization，包含 state、ready、readyScope、database、skills、config、llmSync；总 ready 同时要求初始化完成。不要混同初始化 ready、HTTP 存活和模型可用。

GET /DocSystem/agent/metrics 仅管理员可读：有效 login_user 且 User.type >= 1；匿名 401，普通用户 403。接口设置 no-store，返回当前进程从启动以来的指标快照，时间单位 seconds；不是匿名 Actuator/Prometheus 端点，也不是持久化审计数据库。

- scope=current_process_since_start：重启会重置，不能拿它统计跨重启累计量。
- agent.active.runs 描述本进程活动任务；工具/循环计数只覆盖已接线调用点，标签限制为非身份维度。
- llm.request 统计 HTTP 尝试开始到响应头或失败；success 表示收到 2xx 头，不包含后续 body 读取、首 token 或完整生成成功。
- 真实 LLM/UI 验收应同时核对业务回执和指标变化，不以某个 counter 增加替代结果校验。

## 7. 存储、清理与容量

| 数据 | 存放位置 | 保留与容量边界 |
| --- | --- | --- |
| 用户、仓库元数据、Agent 聊天/运行状态 | 配置数据库；run/continuation 等可写入 agent_sessions.metadata，消息在 agent_session_messages | SQLite 文件需要一致备份；无本指南承诺的全局磁盘配额 |
| 模型配置、技能启停、私人流程 | agent_config、user_custom_llm_models、skill_metadata 等 | 私人流程/经验仍属数据库内容；备份可能含敏感配置，不能公开发布备份 |
| 用户记忆 | agent_user_memory | 按用户名隔离；用户主动管理，不适用截图 7 天清理 |
| 文档、索引、系统日志 | MxsDocDataRoot 派生路径或单独配置 | 索引/日志与实际仓库文件分开核对；JDBC DB 位置另看 db.url |
| 技能文件 | AgentSkillStorePath；未配置时默认仓库根目录下 skills/ | 默认包从 WEB-INF/skills 复制，目标同名存在时通常保留；升级不会自动覆盖所有运行期技能 |
| 浏览器 runtime | docsys.browser.runtime | 固定的 Playwright for Java、驱动与浏览器文件，不是用户 Chrome profile |
| 浏览器截图 | docsys.browser.artifacts 或 runtime/artifacts；服务端 owner/chat 哈希目录、UUID PNG | 单图上限 10 MiB，当前截屏为 1280×800；没有全局截图数量/总字节配额 |
| 临时附件 | java.io.tmpdir/DocSysAgentUpload/<user>/<chat>/ | 单文件 20 MiB、每聊天最多 10 个；不等同文档库长期保存 |

技能安装当前限制：ZIP 上传最多 10 MiB、展开总量最多 20 MiB、最多 128 条目、Markdown 最多 1 MiB；新装生成私人技能 ID，不覆盖已有技能。普通用户指导型技能与管理员脚本权限不同；执行仍过可见性、启停和工具确认门。没有全局技能数量或每用户累计磁盘配额，安装前确认目标磁盘余量。

清理规则必须分开理解：

1. **浏览器进程：**每分钟检查一次，连续空闲 30 分钟后回收；单调时钟计时，持有 call 锁或有排队调用时不按 idle 回收。显式 close/cancel 只关闭当前聊天，重开为新 context，不恢复网站登录。没有全局浏览器 context 总量上限，长时间连续活跃的聊天不会因 idle TTL 自动受限。
2. **截图：**每小时清理创建满 7 天的 PNG，mtime 记录创建时点，访问不续期；清理空目录且不跟随符号链接。主线删除聊天前先 cancel，再 purgeArtifacts，再删除聊天记录；截图清理失败应明确报错而不是宣称已删净。
3. **附件：**每 JVM 首次上传触发一次 7 天过期目录扫描，不是每小时/每天持续扫描。手动删除聊天也尝试清理其附件；不能用截图 sweeper 的频率描述附件。
4. **会话：**当前 SessionService 每 6 小时调用 deleteInactiveBefore，删除 last_active 超过 7 天的 agent_sessions 行。该 Mapper 不是所有相关消息、附件、技能和审计的级联清理。需要长期聊天保留时，应由主线先明确保留政策；不能把此任务当作完整数据库垃圾回收。

默认执行限流为每 remoteAddr 每分钟补充 60 token、突发容量 100、SSE 并发最多 3；停止/确认不消耗执行 token。等待确认另有默认全局 8、单聊天 2 的挂起上限。这些都不是浏览器常驻进程、历史消息或磁盘容量的总上限。

运营期至少观察数据库、数据根目录、截图、附件、技能、日志和测试证据目录的磁盘增长，以及活动聊天/浏览器进程数。7 天清理只是保留规则，不能替代容量预算。不得用删除用户 DB、整个技能目录或运行中仓库文件来临时腾空间。

## 8. 备份、升级与回滚

### 升级前备份

在用户写入停止、活动任务结束且本实例 Tomcat 已正常退出后，创建只允许部署人员读取的带日期备份。记录检查点和文件清单：

- 真实 SQLite DB 及仍存在的同名 -wal/-shm 文件；正常停机后再复制为同一组。需要在线备份时使用 SQLite 支持的 backup 机制，不把运行中随手复制一个 .db 当作一致备份。
- MxsDocDataRoot 下实际数据，以及配置到根目录外的仓库/索引/技能/日志路径；数据库快照与文档快照应对应同一停写时点。
- Tomcat/webapps/docSys.ini、Tomcat/bin/setenv.sh、Tomcat/conf、上一个可运行 webapps/DocSystem 副本。
- 外部 Libs/Office 的提交、固定 jar 和许可证；浏览器 package-lock、manifest、worker、二进制；截图若需要升级后链接继续可用，也备份其配置目录。
- 需保留的临时附件另行复制；java.io.tmpdir 不保证跨清理或重装保留。

备份目录放在 webapps 之外，不让 Tomcat 自动部署备份应用。备份不放进 Git，不上传密钥/用户内容；至少做一次在独立目录恢复的验证。仅备份源码和 jar 不足以恢复用户状态。

### 升级顺序

1. 记录发布提交、工作区差异和依赖锁定清单；将备份与测试证据关联。
2. 先 test，再 build；浏览器 worker/依赖发生变化时更新专用 runtime 并运行独立 verify，检查源码 worker 与安装副本一致。
3. 计划停服，备份当前一致状态，部署目标 WebRoot；检查被删除/改名资源及旧 jar，不让增量复制留下旧入口。
4. 保留用户数据库与外部配置，启动时走正常 DocSys/Agent 初始化。检查 schema/索引、初始化状态、health，并运行本指南验收样例。
5. 只有实际功能及关键失败路径通过，主线才填写发布验收结论。build 成功或 health UP 不单独放行升级。

### 回滚顺序

1. 停止本实例，保存失败版本日志、配置差异及部署副本到 webapps 外，记录升级后是否已经发生业务写入。
2. 恢复上一个匹配版本的应用文件、Libs/Office、browser worker/runtime 与 JVM 路径；不要只降一份 Java class、单个 jar 或 Playwright 驱动。
3. **默认保留当前用户 DB 和数据。**确认旧代码兼容当前 schema 后再启动；禁止用 rm DocSystem.db、resetDatabase、安装新空库或测试库覆盖来完成“回滚”。
4. 若 schema 或数据格式不向后兼容，不能直接让旧代码连接新库。保留当前完整数据副本，在独立目录恢复升级前的数据库与仓库一致快照，核对升级后新增写入的处理办法，经明确确认后再切换。
5. 重新验证登录、历史会话、文档读写、截图权限和任务中断状态。浏览器 context 与正在执行的模型请求不会随文件备份复活；重启后按任务状态核对，不自动重放结果未知的写操作。

## 9. 可复跑验证与证据要求

离线主 suite：

~~~sh
python3 scripts/dev.py test --list
python3 scripts/dev.py test
python3 scripts/dev.py test TestBrowserLifecycle TestBrowserReadiness
~~~

默认只包括带 main 的 Agent Test*.java、其自建本机 HTTP 替身及临时数据库，不依赖用户登录、真实 LLM 或浏览器二进制。TestBrowserReadiness 无参只构造临时文件；BrowserAcceptance 位于 scripts/browser/java，**不进入离线发现**。不要通过默默 skip 整个浏览器验收来获得主 suite 绿色结果。

浏览器独立真实验收须单独执行：

~~~sh
DOCSYS_JDK8="$(/usr/libexec/java_home -v 1.8)"
python3 scripts/browser/verify.py \
  --runtime "$HOME/.local/share/docsys-dev/browser-runtime" \
  --java-home "$DOCSYS_JDK8" \
  --servlet-api "$HOME/.local/share/docsys-dev/apache-tomcat-9.0.123/lib/servlet-api.jar"
~~~

该命令编译到临时目录，使用专用 Chromium 和受控 loopback 网站，输出真实页面回执、PNG、隔离/取消结果；会话数据库和确认答复仍为受控替身。它不代表 DocSys 已部署页面、真实确认弹窗、真实模型或 Office UI 已通过。

主线真实服务验收使用明确的新测试用户、独立测试仓库、可清点的样例文档。浏览器 UI 自动化只能使用专用 runtime 和独立 context，不连接用户日常 Chrome、不导入其 profile。若没有可用测试登录，应由用户在测试 context 中登录；不读取既有凭据文件或其他项目密钥。Office 和模型可用性必须通过实际行为、读回及产物验证。

证据应包含：发布提交/源码 hash、依赖版本、OS/JDK、部署时间、测试命令、report.json、精确 FAIL/SKIP、匿名/普通/管理员身份类别、实际回执、截图/文件、已知限制。日志先脱敏；不要在报告中保存 API key、Cookie、用户密码或私人文档原文。

## 10. R01–R16 发布验收清单

下表区分真实服务＋脚本模型证据与后补真实模型验收。前者在独立8102完成；后者经用户授权在8100的专用测试目录完成。现有文本模型范围可开始使用，图片识别按用户决定保留未通过，见[真实模型验收](Agent真实模型验收-2026-11-10.md)。统一台账见 [实施与验收](Agent可交付版本实施与验收.md)。

| 要求 | 必做场景与通过信号 | 本次部署证据/结论 |
| --- | --- | --- |
| R01 失败传播（G01） | 制造后端业务失败；工具与 UI 同步失败、不登记成功产物、不因后处理失败重跑已写操作 | 服务/UI通过：[失败和部分完成](验收证据/Agent-2026-11-10/outcomes-ui.json)、[HTTP套件](验收证据/Agent-2026-11-10/http-suite.json) |
| R02 用户/聊天隔离（G03/G05） | 两用户、同用户两聊天交叉访问历史/执行/附件/确认/权限/截图；越权被拒，合法访问成功 | 服务/UI通过：[双聊天与截图](验收证据/Agent-2026-11-10/ui-boundaries.json)、[图片附件归属](验收证据/Agent-2026-11-10/vision-ui.json) |
| R03 日志与审计保护（G04） | 用合成敏感标记覆盖正文、密钥、嵌套技能参数；实际日志/审计无原文泄漏，同时保留动作和结果 | 回归与实际正文标记通过：[HTTP日志检查](验收证据/Agent-2026-11-10/http-suite.json)；不扩为全Core日志治理结论 |
| R04 真正取消（G02） | 模型等待、浏览器等待、确认等待、工具之间分别停止；后台不续发，其他聊天不受影响 | 已验证：[取消检查](验收证据/Agent-2026-11-10/completion-review-http.json)、[专用浏览器80项](验收证据/Agent-2026-11-10/browser-module.json)、[主页面停止](验收证据/Agent-2026-11-10/ui-confirm-stop.json) |
| R05 持久状态与续接（G06/G10） | 刷新、断网、重启后状态明确；成功写回执保留，继续不重复写，未知结果先核对 | 已验证：[真实重启16项](验收证据/Agent-2026-11-10/restart-http.json)、[续接核验回归](验收证据/Agent-2026-11-10/uncertain-continuation-tests.json) |
| R06 完成度与写入核验（G07） | 文本和 Office 写入后读回；损坏/截断/读回失败显示 UNVERIFIED/部分完成，不伪称未写入 | 写核验/终态、现有模型收尾样例已验；发现通道证据缺失误报后修复并复验，不承诺统计准确率。早前服务证据：[检查报告](验收证据/Agent-2026-11-10/completion-review-http.json) |
| R07 工具发现与模型入口（G08/G09） | 原生工具与文本模型均看到完整参数；关注对象、技能检索进入真实执行路径 | schema回归及同一真实deepseek-flash的native/text调用已过；第二供应商/仅文本工具供应商未实测 |
| R08 产物链接（G11） | 创建后打开，再改名/移动/删除，当前回答与历史链接行为明确；截图刷新可读、过期/删除明确失效 | 已验证：[链接生命周期11项](验收证据/Agent-2026-11-10/products-ui.json)、[截图归属](验收证据/Agent-2026-11-10/ui-boundaries.json) |
| R09 健康/限流/配置/指标（G12/G14） | 缺 DB/模型/Office/browser 时字段准确；执行超限 429、控制请求可达；保存失败不假成功；metrics 401/403/管理员可读 | 真实初始化/401/403/metrics/模型CRUD已验；并发限流及配置失败由回归覆盖，见[全量报告](验收证据/Agent-2026-11-10/offline-suite.json) |
| R10 Office 结构化操作 | 真实 docx/xlsx/pptx 混合样例：结构定位、编辑、读回、页面渲染与重新打开；不超出支持边界 | 三种普通样例往返/目视通过：[Office报告](验收证据/Agent-2026-11-10/office-roundtrip.json)；真实模型三格式自主定位/修改/读回通过；Excel文字修改会改变数值类型 |
| R11 图片进入视觉模型 | 使用只有图片内才有的信息；支持视觉时识别，不支持时明确提示，不能靠文件名或正文猜测 | [图片传输和归属](验收证据/Agent-2026-11-10/vision-ui.json)通过；真实识别未通过，用户决定本轮仅验现有非视觉模型 |
| R12 技能与记忆（G13） | 安装/检索/启停/可见性与执行一致；普通用户不能借技能越权；本人记忆读改删持久化 | [HTTP94项](验收证据/Agent-2026-11-10/http-suite.json)及[记忆UI](验收证据/Agent-2026-11-10/ui-boundaries.json)通过；页面安装私人指导技能、真实模型发现/调用/停用通过，废弃占位入口已移除 |
| R13 真实浏览器 | 专用 verify 必跑；部署 UI 真实 open/read/fill/click/screenshot；拒绝不提交，双聊天隔离，取消与 TTL/截图清理明确 | [模块80项](验收证据/Agent-2026-11-10/browser-module.json)及[真实服务7步骤](验收证据/Agent-2026-11-10/browser-http.json)通过；真实模型自主读编号/选元素/填表/读回/截图/关闭通过，服务端确认提交1次 |
| R14 经验生成技能 | 成功序列生成可审阅草稿；用户认可后启用/复用/撤销，每一步仍过权限；失败/拒绝不固化为成功技能 | 服务及真实模型复用通过：[服务证据](验收证据/Agent-2026-11-10/http-suite.json)、[真实回执](验收证据/Agent-2026-11-10/live-model.json) |
| R15 真实状态与推荐 | 实际运行计数、反馈和推荐与已记录事实对应；跨用户隔离，无占位进化等级/虚假成功 | 服务通过：[成功复用计数和个人隔离](验收证据/Agent-2026-11-10/http-suite.json) |
| R16 可复跑交付 | 当前完整源码 suite、独立浏览器、真实 LLM/UI、正常新安装/已有库升级、备份恢复和独立启动检查均有记录 | [总报告](Agent验收记录-2026-11-10.md)：97类回归、新装、具体候选升级22项、备份恢复29项已验；现有文本模型限定范围已验，图片/其他环境不计入通过结论 |

## 11. 已知限制与交付签署

- 只验单服务器 macOS 首版。浏览器 worker、限流桶、活动任务取消句柄和 metrics 是进程内状态，不提供跨节点一致性；不要在负载均衡后直接启动多个 Agent 实例。
- BrowserContext 是 cookies/storage 隔离，不是网络沙箱。http(s) 页面具有服务主机网络可达范围；页面内容是不可信资料。固定工具不开放任意 JS/shell、file://、用户 profile/CDP，但这不等于任意外部网站都已验证可用。
- Chromium 只操作独立 headless 页面；不继承用户网站登录。首版不承诺多 tab、下载/上传、复杂验证码、跨站登录和任意 iframe 工作流。
- Tomcat JVM heap 不包含 worker JVM、驱动和 Chromium 内存；每聊天独立进程会增加系统资源占用。30 分钟 idle 和 7 天文件清理不能替代全局容量控制。
- Office 的既定操作、格式及渲染能力需按样例验证；旧格式写入、任意复杂 Office 保真编辑、无限自动续跑、现代多 Agent 并行、通用编程 Agent 不在本次已验收承诺内。
- 用户主动停止不能撤销已经发送或已经生效的外部写操作。重启、失联、超时后的结果未知必须核对，不能自动重放。
- 默认技能保留已有运行期目录，安装脚本不替代发布时的版本一致性检查；指标只覆盖当前进程，截图与附件有各自保留边界。
- 真实UI、双用户、普通Office往返及现有真实文本模型任务已有证据；图片识别、其他供应商和其他部署环境未通过，不扩展为全能力发布。

当前限定范围交付记录：

| 项目 | 记录 |
| --- | --- |
| 部署业务代码、工作区 | 9c57be405，包含真实验收推动的两项修复。用户原有删除和未跟踪文件保留，未提交。 |
| Libs/Office/browser 身份 | [依赖记录](验收证据/Agent-2026-11-10/dependency-identities.json)，browser worker与源码一致；公开分发的组件/字体许可清单不在本机部署验收结论中 |
| 备份恢复 | [29项恢复报告](验收证据/Agent-2026-11-10/restore-http.json)：独立临时目录离线快照、变更负对照、还原后登录/数据/新任务验证；备份与测试凭据随后清理 |
| 安装与升级 | [全新库](验收证据/Agent-2026-11-10/fresh-http-suite.json)；[869240b74到当前候选升级22项](验收证据/Agent-2026-11-10/upgrade-http.json)，只证明该版本对和SQLite，不承诺任意旧schema迁移 |
| 完整源码回归 | 97 PASS、0 FAIL、0 TIMEOUT、9条精确环境SKIP；见[最新报告](验收证据/Agent-2026-11-10/offline-suite-latest.json) |
| 浏览器与图片 | [浏览器模块](验收证据/Agent-2026-11-10/browser-module.json)、[服务调用](验收证据/Agent-2026-11-10/browser-http.json)、[图片链路](验收证据/Agent-2026-11-10/vision-ui.json) |
| UI/Office/多用户 | [总报告](Agent验收记录-2026-11-10.md)中保留脚本替身样例；后补真实推理见[记录](Agent真实模型验收-2026-11-10.md) |
| 当前部署与启动 | [最新9项哈希、初始化与匿名401](验收证据/Agent-2026-11-10/deployment-live-model.json)；匿名health模型未配置，DEGRADED |
| 未通过项 | 图片真实识别；第二供应商、其他OS/数据库/集群/容量未实测；Excel数值/公式编辑未承诺；收尾模型无统计准确率及精确费用数据 |
| 发布结论 | 现有ds-new文本模型、单服务器和已支持文档操作范围可开始使用；视觉明确未通过；按用户2026-11-10限定范围决定交付，不宣称最终全能力版 |
