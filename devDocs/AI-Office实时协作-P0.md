# AI 助手作为 Office 协作者：P0 记录

当前状态：P0 的协同服务源码接入与双页面协作验证已通过，转换引擎保留固定发布字节码。最终独立复跑测得 116ms 同步、650ms 双页并发收敛；关闭后文件与版本记录、POI 正文及标题格式回读均通过。后续状态见 [实时协作实施记录](AI-Office实时协作-实施.md)。

## 2026-11-10：源码构建前置未通过

目标：服务端无头编辑器以独立 AI 参与者加入现有协同会话，通过后台插件与 Builder API 修改 DOCX。P0 通过后才进入身份票据、会话管理和 Agent 工具实现。

本轮没有修改产品代码、替换发布 jar 或操作 8100 实例中的文档。双编辑器 spike 尚未运行，不能据此判断实时协作方案不可行。

### 已核实的源码归属

| 内容 | 仓库与本轮 revision | 本机位置 |
| --- | --- | --- |
| 转换引擎源码，对应 `com.DocSystem.websocket.office` | `RainyGao/DocSys-Office`，`5d84eb6c8192f3a518400c636bccec04445e785a` | `/Users/freopen/Code/DocSys-Office` |
| `OfficeBase`、`BussinessController`、协同通道与参与者实体 | `RainyGao/websocket`，`4bba482be7204c3a5f0bad3c92c3af4c62c8e31d` | `/Users/freopen/Code/DocSys-websocket` |
| 主仓库验证基线 | `4b9abd4c92e7f55ee5b23b8954256af2bc5831ef`，现有 `agent-dev` 分支 | `/Users/freopen/Code/DocSys` |

主仓库 `.gitmodules` 中的 `src/com/DocSystem/websocket` 对应第二个仓库；第一个仓库应位于该包的 `office` 子目录。当前 `.gitmodules` 仅声明地址，没有已跟踪的相应 gitlink。本轮分别 clone 到相邻目录，没有改动主仓库的依赖布局。

HTTPS clone 因本机缺少相应凭据失败；已有 SSH 身份可以读取两个仓库，均通过 SSH 拉取成功。

### 构建证据

- `python3 scripts/dev.py build` 成功；该结果仍依赖原发布 jar，不代表 Office 从源码重建成功。
- 当前 `WebRoot/WEB-INF/lib/mxsdoc.jar` 的 SHA-256 为 `23dd35923d8a4ef822bf225f694247688be9194387a08511595e8517fe64303f`。
- 该 jar 内部有混淆后的类名，例如 `com/DocSystem/websocket/office/common/a.class`，没有源码引用的 `common/CommonBase.class`、`common/NSFile/NSFile.class`、`fontengine/CApplicationFonts.class`；扫描本机 `WEB-INF/lib` 内其他 jar 也未找到前者与后者。
- 使用 Java 8、主仓库 classes、Tomcat 9 Servlet API 和现有 lib，显式编译 websocket 的 35 个非测试 Java 文件，以及 Office 的 `FileConverter`、`FontGenerator`、`CX2TFontsMaterializer` 三个入口文件：缺少上述未混淆类型，退出码 1。
- 再将 Office 仓库映射为标准包路径并允许编译器解析入口的源码依赖：到达尚含 C++ 语法的文件，退出码 1，输出目录生成的 class 数为 0。例如 `OOXML/NSFontCutter/CEmbeddedFontsManager.java:245` 含 `Fonts::CFontConverter` 和 `(void**)&pFontConverter`，`HtmlRenderer/NSHtmlRenderer/CASCSVGWriter.java:205` 含 `Aggplus::CImage`。

**续查纠正**：源码的 `README.md` 和 `docs/DocSysOffice开发手册.md` 描述的是旧独立工程；`docs/MxsOffice工程上下文.md:15-17` 明确指出该工程已废弃，现在直接在 DocSys 主工程内构建。主仓库已有 `.classpath`、`.project` 和 Java 8 编译设置。因此，“需要补齐旧父工程”不是准确的阻塞结论。

当前仍未建立这组源码与发布 jar 之间经过验证的构建流程。主仓库 `.classpath` 的实际排除项主要是文档、测试数据及误嵌套路径，**没有排除**上述两个含 C++ 语法的文件；源码文档列举的其他排除规则也未完整体现在该配置中。尚不能确认原开发工作区实际使用的配置、源码与构建产物是否与仓库快照一致。

完整构建日志和输入源码 hash 位于本轮本机证据目录：

`/private/var/folders/kt/3gsqxtds2lj8mmr89fgwpqnm0000gn/T/docsys-acceptance-8102-pzca12pi/evidence/`

精简后的编译日志保存在 [P0 证据目录](验收证据/AI-Office-P0-2026-11-10/)。

### 2026-11-10 续查：当前工程配置与服务层依赖

- 用户已选择补齐构建材料，尚未提供工作区或产物的位置；没有选择跳过源码构建先用发布 jar 做 spike。
- 已核对主仓库 `origin/master`（`dcb868a51a7ecb7d695cde95d0b6e92ec414ab98`）的 `.classpath`，与本机配置相同；Office 的 `master` 与 `dev/office` 内容相同。没有切换分支或修改这两个源码仓库。
- 限定本机 `Code`、`Downloads` 及 DocSys 开发运行时的下载/交接目录搜索，未发现匹配的未混淆 `CommonBase.class`、`DocSystem.jar` 或项目 WAR；找到的 `mxsdoc.jar` 仍是已记录的发布依赖。
- 新增服务层独立编译探针：只显式编译 websocket 的 35 个非测试源码，使用 Java 8、`-g`、空 sourcepath、主工程 classes、Tomcat 9 Servlet API 及现有 lib。结果为 **6 个错误、0 个生成 class**，均指向发布 jar 无法提供的 `CommonBase` 或 `CX2TFontsMaterializer`。这排除了“仅删除额外的三个 Office 编译入口即可构建协同服务”的可能性。
- 配置 hash、35 个源码 hash、编译结果及路径核对结论见 [current-build-audit.json](验收证据/AI-Office-P0-2026-11-10/current-build-audit.json)；编译诊断见 [websocket-only-build.log](验收证据/AI-Office-P0-2026-11-10/websocket-only-build.log)。

当时向用户请求了可构建工作区的位置。用户随后明确说明：能提供的代码全部在上述两个仓库中，要求自行解决。后续按这一约束继续，不再等待其他产物。

P0 未通过，P1–P3 未开始。尚未验证：源码构建 jar 替换后打开/协同/保存，同步 ≤2 秒、真人页面的 AI 光标、关闭后落盘与版本提交、不同段落并发，以及后续权限/取消/同段冲突负例。

### 2026-11-10 构建突破与双页面初步验证

发布 jar 保留了 `SourceFile` 属性，两个“缺失”的依赖实际上有明确对应物：

| 发布符号 | SourceFile / 源码符号 |
| --- | --- |
| `office/common/g` | `CommonBase.java` / `office/common/CommonBase` |
| `office/q/x` | `CX2TFontsMaterializer.java` / `office/fontengine/CX2TFontsMaterializer` |
| `office/q/x.a(String)` | 字体物化入口 `ensure(String)` |

`CommonBase` 的方法名及其父类的 `SUCCEEDED_X2T(int)` 保留，字体物化入口的签名也已通过 JDK `javap` 核对。REA 静态归档证据 `ev_44b1a9335ba935792dddcc558a54fc1e4d53839f6370e351fea93a14960d1c75` 绑定到上述固定 jar SHA-256；该证据只证明归档身份与清单，方法签名来自本机 `javap`，不代表运行验证。

新增 [build_backend.py](../scripts/office/build_backend.py) 和构建期符号恢复工具。其范围是**从源码构建协同服务，转换引擎继续作为发布二进制依赖**，不是整个转换引擎的纯源码重建。脚本固定检查基础 jar 的 hash，不生成桩类，不改产品源码或安装运行实例：

```sh
python3 scripts/office/build_backend.py \
  --websocket-source /Users/freopen/Code/DocSys-websocket \
  --output /tmp/docsys-office-backend-repro-1
```

流程：干净编译主工程 API → 对固定引擎恢复两个依赖符号及字体入口名 → 编译协同服务源码 → 删除原 jar 的旧协同服务 class 后加入新产物 → 针对新 jar 再干净编译主工程。没有继承工作区旧 classes。保留 Spring 扫描必需的包目录条目，并检查引擎不再引用被移除的服务类型。

两次独立空目录构建均通过：35 个协同服务源码 → 49 个 class；423 个主工程业务源码编译通过；移除 48 个原二进制服务 class。两份 jar 字节完全相同，SHA-256 均为 `213e09a354f1603bbce7cc049bb17dcc158bcb7165bd81577f79e6176f883947`。完整输入 hash 见 [source-service-build.json](验收证据/AI-Office-P0-2026-11-10/source-service-build.json)。

新 jar 和对应主工程 classes 已安装到独立的 `docsys-acceptance-8102-xdgc4eat` 实例（本机临时目录），正常建库、创建两个账号、登录及重启健康检查通过。8100 未改动。

双编辑器实验使用固定可信代码的非可视 autostart 插件，调用 `callCommand` 与 Builder API，结果如下：

- 两个编辑器页面与插件均加载成功；`onDocumentReady` 已确认。
- 在开头插入居中、加粗、16pt 标题后，真人页于 **114ms** 读到同一改动；截图目视确认格式、AI 光标与“AI 助手”标签。
- 7.0.1 的 `callCommand` 回调不返回结果，且 SDK 吞掉执行异常；实验插件使用同源、父窗口来源与请求 ID 校验的结果消息通道。只读查询使用该版本已有的 `interface` 执行标志，写命令仍走编辑器正常编辑路径。没有修改编辑器 SDK。
- 尚不能宣称保存通过。此前中断的实验连接遗留参与者，导致成功同步那一轮关闭后 `editUsersMapSize` 仍为 1，未触发最后参与者离开的保存流程；磁盘文件仍为初始三段正文。需要清空实验会话后独立重测关闭保存及并发，不能把实时同步当作持久化证据。

实验脚本当前位于 `/tmp/docsys-office-source-build-t9prfZ/p0.mjs`、`p0-plugin.js`；后台插件只部署到 8102 的临时实例，真人页面也加载该实验插件以便读取状态。产品版本“仅 AI 页面加载插件”的要求尚未实现。P1–P3 尚未开始。

### 2026-11-10 P0 闸门结果

清空被中断实验的内存会话，使用新的三段正文 DOCX 做完整实验后，实时编辑、光标、保存、版本及并发验证均通过。最终把脚本整理入仓库后再以新文件独立复跑一次，也全部通过：

| 验证项 | 最终证据 |
| --- | --- |
| 新源码服务 jar 替换后的打开与协同 | 两个页面均触发 `onDocumentReady`，后台插件 autostart 成功 |
| 真人页 ≤2s 看到居中加粗标题 | 116ms；两页结构读回一致，标题 alignment 为 center |
| 真人页可见 AI 光标/选区 | “AI 助手”标签为可见 DOM，截图已目视检查 |
| 真人键入另一段与 AI 同时修改 | 真正的键盘逐字输入与 AI 的 Builder 操作并发执行；650ms 内双方读到完整标记 |
| 两页关闭后落盘与版本历史 | 正常 Ctrl/Cmd+S、关闭两页后，接口读回包含双方完整修改；Office 历史有新的 AI 与真人增量记录 |
| 独立 POI 核对 | 四段文字与编辑器结构完全一致；标题居中、粗体、16pt；原三段正文保留 |

最初并发断言有一次读到 AI 页比真人页少最后一个字符；落盘内容完整。实验断言已改为在有界时间内核对两页都已收敛，不把某一时刻快照当作最终并发结果。没有修改协同服务来掩盖此差异。

可复跑脚本：[office-coedit-p0.mjs](../scripts/acceptance/office-coedit-p0.mjs)，实验插件位于 `scripts/acceptance/office-coedit-p0/`，独立 POI 探针为 [OfficeCoEditP0Probe.java](../scripts/acceptance/OfficeCoEditP0Probe.java)。脚本只允许运行于自有 8102 验收实例，创建新的测试文件，不访问 8100，也不使用真实模型。只读状态的实验插件同时加载到两页用于核对；这不代表产品已实现人机身份隔离。

最终脱敏证据：[p0-spike.json](验收证据/AI-Office-P0-2026-11-10/p0-spike.json)、[标题与 AI 光标](验收证据/AI-Office-P0-2026-11-10/p0-title-and-cursor.png)、[不同段落并发编辑](验收证据/AI-Office-P0-2026-11-10/p0-concurrent.png)。该结果只开放继续 P1–P3 的闸门，不代表票据权限、运行取消、空闲回收、同段冲突回执或真实模型工具调用已完成。
