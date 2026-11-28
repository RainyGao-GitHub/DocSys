# Agent 隔离验收

这些脚本运行实际 Tomcat/SQLite/DocSys、浏览器和 Office 编辑器，模型为本地预设工具调用的 SCRIPTED_FAKE_OPENAI。通过不等于真实模型推理或视觉效果通过。

前提：本机 macOS 开发依赖已安装，python3 scripts/dev.py build 已成功；Office 和 scripts/browser 的固定 runtime 已存在。隔离实例复制生产构建，不使用测试 classes。8102 必须空闲。准备过程不更改 8100 配置或用户业务数据库。

## 创建环境

在仓库根目录执行：

~~~sh
python3 scripts/acceptance/isolated.py prepare
~~~

输出中 instance 是本轮生成的私有临时目录。将该路径赋给验收专用变量，再启动和走正常初始化/账户创建接口：

~~~sh
INSTANCE=/absolute/path/from/prepare
RUNTIME="$HOME/.local/share/docsys-dev/browser-runtime"
python3 scripts/acceptance/isolated.py start --instance "$INSTANCE"
python3 scripts/acceptance/isolated.py initialize --instance "$INSTANCE"
python3 scripts/acceptance/fixtures.py --instance "$INSTANCE"
~~~

fixtures 仅建立生成测试账号的假模型、ID 1 的 Acceptance Repository 和测试记忆；空白实例需先运行它，再运行自建仓库的 HTTP 套件。它不会取用现有用户密码、Chrome 会话或真实模型密钥。

## 串行运行

脚本共用 private/model-plan.json；以下调用必须串行，不能同时运行：

~~~sh
python3 -B scripts/acceptance/http_acceptance.py --instance "$INSTANCE" --exclusive-model-plan
python3 -B scripts/acceptance/browser.py --instance "$INSTANCE"
"$RUNTIME/driver/node" scripts/acceptance/ui.mjs "$INSTANCE" "$RUNTIME"
"$RUNTIME/driver/node" scripts/acceptance/office-view.mjs "$INSTANCE" "$RUNTIME"
"$RUNTIME/driver/node" scripts/acceptance/ui-boundaries.mjs "$INSTANCE" "$RUNTIME"
"$RUNTIME/driver/node" scripts/acceptance/outcomes.mjs "$INSTANCE" "$RUNTIME"
"$RUNTIME/driver/node" scripts/acceptance/vision.mjs "$INSTANCE" "$RUNTIME"
"$RUNTIME/driver/node" scripts/acceptance/products.mjs "$INSTANCE" "$RUNTIME"
python3 -B scripts/acceptance/restart.py --instance "$INSTANCE"
python3 -B scripts/acceptance/completion.py --instance "$INSTANCE"
python3 -B scripts/acceptance/restore.py --instance "$INSTANCE"
~~~

- http_acceptance：自身创建独有仓库/模型/会话；写审批/拒绝/取消、双用户、流程、记忆、技能安装/启停/执行、metrics、日志正文检查，结束清理自身模型和临时记忆。
- browser：本机受控网页，实际提交一次、PNG 截图、关闭浏览器；生成 ui-boundaries 使用的截图 fixture。
- ui：主聊天刷新、预览批准、停止、技能/记忆入口。
- office-view：Agent 创建→网页编辑保存→Agent 修改→读回→网页重开。截图必须目视检查；仅脚本退出 0 不证明视觉保真。可在第三参数指定 docx/xlsx/pptx。
- ui-boundaries：两个聊天确认隔离、延迟响应、截图鉴权、记忆页面 CRUD。待确认遮挡导航时用 DOM click 验证状态逻辑，未声称鼠标能穿过遮罩；没有截图 fixture 时明确 partial、退出 2。
- vision：页面上传到OpenAI/Ollama原图哈希、收尾检查图像、非视觉提示、移除不重发、历史及归属验证；不包含真实图片识别。
- outcomes：失败/部分完成在流式页面、持久状态和刷新后的表现。
- products：产物同轮改名/移动、点击、刷新、历史原位置失效、删除后失效。
- docx-layout：新建中文报告与跨页表格、按页截图、已有文档美化、内容保真、冲突和撤销、关闭重开格式保留。先完成 fixtures；执行 node scripts/acceptance/docx-layout.mjs "$INSTANCE" "$RUNTIME"，runtime 必须包含当前 worker.jar（dev.py deploy 会重新编译），实例须安装当前 docsys-ai 插件。模型不参与，生成测试文档仅在隔离仓库，截图需逐页目视验收。
- completion：只读收尾检查的遗漏、格式无效、纯文字完成及检查中取消场景；不执行任何工具。
- restore：停服备份runtime到本实例private目录；变更测试文档/记忆/开关/附件，再停服还原并验证。必须先运行browser生成截图fixture；结束后cleanup删除备份。
- restart：只对核实属于本验收目录的 Tomcat 发送 SIGKILL，验证 interrupted、旧确认失效和明确继续不重复成功写入；这会中断本隔离实例其他工作，必须独占运行。

成功退出 0；失败退出非零。先读 evidence 中的结果，结果未知的写入不要直接重试。HTTP 套件正常结束会恢复原 fake model-plan；其他 UI 脚本会保留最后的计划，便于诊断。不要把 private、runtime 数据库和日志放进 Git。

## 已有库升级演练

另建一个仅prepare、尚未start的空白实例，把其路径赋给UPGRADE_INSTANCE后执行：

~~~sh
python3 -B scripts/acceptance/upgrade.py --instance "$UPGRADE_INSTANCE"
python3 -B scripts/acceptance/isolated.py cleanup --instance "$UPGRADE_INSTANCE"
~~~

脚本从本仓库869240b74导出生产源码，在隔离应用中编译并启动旧候选，创建测试数据后停服替换为当前build产物；核对旧数据/权限/历史及新任务。没有切换工作区或创建分支。只覆盖这一个具体版本对和SQLite；如果数据库/配置schema发生变化会显式失败，不能据此承诺任意旧版本升级。

## Office 实时协作 P0

先运行 `scripts/office/build_backend.py --websocket-source /absolute/path/to/websocket --output /empty/build/directory`。产物是源码协同服务与固定发布转换引擎组成的 `mxsdoc.jar`，以及针对该 jar 干净编译的主工程 `classes/`；完整转换引擎源码没有被编译。

在已 prepare、尚未 start 的独立实例中，用该产物替换 `runtime/tomcat/webapps/DocSystem/WEB-INF/lib/mxsdoc.jar`；删除该应用 `WEB-INF/classes` 下的旧 `.class` 后复制新的 `classes/`，保留实例自身的 properties/XML 资源。启动、initialize、fixtures 后执行：

~~~sh
"$RUNTIME/driver/node" scripts/acceptance/office-coedit-p0.mjs "$INSTANCE" "$RUNTIME"
~~~

脚本安装的实验后台插件只写入临时实例的编辑器目录；两页均加载插件用于结构核对。新 DOCX 通过 POI 生成并走正常上传接口进入仓库。验证 autostart、≤2s 实时同步、真人页 AI 光标、键盘输入与 AI 不同段落并发、关闭保存、Office 历史及独立 POI 格式/正文回读。结果为 `evidence/p0-spike.json`，截图仍需目视检查。脚本不会验证产品票据、权限、工具注册、取消或空闲回收。

同一实例执行 P0 后，安装 P1 产物并重启，可运行 `office-identity-p1.mjs "$INSTANCE" "$RUNTIME"`。它使用 P0 的实验插件与已生成 fixture，新建一个 Git 测试仓库，验证票据权限/跨文档/重放、无真人 Cookie 加入、服务器显示名、离开撤销、Office 历史与 Git 提交作者；包含真实等待 122 秒的票据失效检查。结果为 `evidence/p1-identity.json`，不使用模型，也不代表 P2/P3 产品工具已完成。

## 保存和清理

通过报告、选定截图和哈希可以复制到 devDocs/验收证据；只保存脱敏证据，不整目录复制 private/runtime。测试默认生成的测试文件只在隔离实例内。保留证据后清理：

~~~sh
python3 scripts/acceptance/isolated.py cleanup --instance "$INSTANCE"
~~~

cleanup 核对进程归属后停止隔离 Tomcat/假模型，删除 runtime 和 private，保留 evidence 和 instance.json。不会停止 8100。保留的 *.sanitized 日志仍不能未经检查对外发布。

