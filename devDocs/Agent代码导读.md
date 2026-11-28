# Agent 代码导读

DocSys Agent 把用户用自然语言提出的任务交给模型，再用当前用户有权使用的工具办事。比如用户圈出合同里的一段话，说“把这段改得正式一点”，桌面编辑器负责指出“这段”在哪里，模型选择怎么改，服务器上的另一个编辑器作为协作者把改动写回同一份合同。

**一次 Office 任务从选区到保存**

```mermaid
flowchart TD
    A[用户点浮球打开 Office 面板] --> B[桌面插件读取当前选区]
    A --> M[手机面板使用整份文件]
    B --> C[发送时固定本轮范围]
    M --> C
    C --> D[AgentController 接收请求]
    D --> E[MainAgent 和 ToolUseLoop 调模型、选工具]
    E --> F[OfficeToolFactory 检查动作与格式]
    F -->|旧格式读正文| R[走仓库读取]
    F -->|旧格式编辑或保存核验| X[返回 OFFICE_FORMAT_READ_ONLY]
    F --> G[服务端核对目标文件的当前权限]
    G -->|用户仅可读且请求写入| Y[拒绝写这个文件]
    G -->|允许编辑| H[OfficeCoEditService 启动或复用 AI 编辑器]
    H --> I[服务端无头 Chromium 调插件 exec]
    I --> J[逐项回执与协同保存]
    J -->|需要核对保存结果| K[flush 后冻结快照并独立解析]
    J -->|普通编辑按回执报告| L[面板列出改动与未完成项]
    K --> L
    L -->|桌面点定位| N[用户编辑器里的插件跳到锚点]
```

图中两处插件来自同一份源码。用户端把选区交给面板，服务端拿自己的协作者身份进入文档并执行编辑。排查“选对了却改错了”可依次对照发送时的锚点、工具收到的目标、插件的逐项回执和最终快照。

## 后端 · 请求如何变成一次编辑

以下目录均相对 `src/com/DocSystem/agent/`。

### 根目录

Agent 随 DocSys 的 Web 应用加载，沿用应用的 Spring 环境。

- `DocSysAgentApplication.java` 装配客户端、主 Agent 等服务，启用异步与定时任务，关闭应用时回收流式线程池。

### controller/

把聊天、运行控制和 Office 文件请求接进 DocSys，分别检查会话归属与文件权限。

- `AgentController.java` 接收消息和选区，组织会话上下文，将运行进度与结果发回客户端。
- `OfficeDocumentController.java` 向协作者提供文件访问、快照和按轮恢复接口。
- `ApiAuthInterceptor.java` 检查受保护接口的调用身份，并与限流服务配合。
- `BrowserArtifactController.java` 提供浏览器工具生成的产物。
- `ProductController.java` 处理聊天产物的访问请求。

`roundFile(..., writing)` 的末参决定是否额外要求可写格式和目标文件的编辑权限。读访问传 `false`，写入前记录和恢复传 `true`。导出快照字节另有下载权限检查。把读接口也传成 `true` 会挡住只读用户。

### core/

控制器、编排器和技能执行器之间传递的基本数据类型在这里。

- `AgentContext.java` 携带会话、用户、角色及扩展属性。
- `AgentResponse.java` 封装成功状态、消息、数据、错误码及元数据。

### focus/

将仓库目录或文件整理成本轮的关注对象，供编排器放进模型输入。

- `AgentFocusSupport.java` 规范化对象、去重、限制数量并转义用户填写的说明。

仓库根目录也能成为关注对象。文档里面的选区另由 `office/OfficeTaskScope.java` 表示，两者可以指向同一份文件。

### orchestrator/

主 Agent 为当前用户准备工具，模型每次决定要调用什么，工具执行结果成为下一次决定的依据。

- `MainAgent.java` 组装本轮上下文、模型配置、权限检查、审计及工具注册表。
- `ToolUseLoop.java` 协调模型回复、工具调用、进度事件、取消与循环终止。
- `ToolUseResult.java` 把工具循环的结果交回上层。
- `TranscriptCompactor.java` 压缩较长的工具交互记录，供有限的模型上下文使用。
- `SubAgent.java` 执行按子任务分解的操作。

排查重复写入先看上一条工具回执。若执行状态未知，应先读取实际状态，避免把已生效的动作再做一次。

### orchestrator/reflection/

在启用反思且组件已装配时，对执行结果做判断，再决定是否调整计划。

- `OrchestrationLoop.java` 把执行、评估和重规划串成循环。
- `ReflectionEngine.java` 产生评估报告，供循环读取结论。
- `Replanner.java` 根据评估调整后续计划。
- `ReflectionConfig.java` 控制反思分支是否启用及其运行限制。

### llm/

把本轮对话和工具说明送给选定的模型，将流式响应还原成文字与工具请求。

- `LLMService.java` 处理模型 HTTP 请求、流式片段、视觉输入和工具调用结果的解析。
- `ResolvedLlmConfig.java` 携带已选定的模型连接配置。
- `LlmTurnResult.java` 承载一次模型回复，供工具循环判断下一步。
- `UserLlmModelService.java` 管理用户自定义模型，和系统模型配置分开存取。

### tool/

工具层把模型给出的名称和参数翻译成可执行动作，将结果或失败原因交回编排器。

- `ToolRegistry.java` 注册、查找工具并按当前上下文提供可用定义。
- `OfficeToolFactory.java` 定义 Office 读取、编辑、截图、保存核验，检查参数并整理回执。
- `DocSysToolFactory.java` 提供仓库、目录、文件等操作，也处理新建 Office 文件。
- `ToolSchemaBuilder.java` 把工具参数定义转成模型使用的结构化说明。
- `AuditWriteConfirmGate.java` 在需要确认的动作执行前等待用户决定，并留下审计记录。
- `ToolResult.java` 表达一次工具调用返回的状态、文字和结构化数据。

旧格式的 `office_read` 在这里转向仓库正文，无法取得实时对象引用。新建走 `write_office`，已存在文件的协作编辑走 `office_edit`。前者只生成现代格式。

### permission/

决定某个工具能直接执行、需要询问还是应当拒绝，并把决定缘由留给调用方。

- `PermissionPolicy.java` 综合风险、模式和匹配规则作决定。
- `ToolRiskCatalog.java` 定义工具的风险类别，供策略查阅。
- `PermissionStore.java` 在会话元数据中读写权限模式和授权规则。
- `PermissionTrace.java` 记录权限判断所用的信息。

用户在面板里批准工具后，DocSys 仍会按实际目标检查文件权限。总结只读报告并写入另一目录时，源文件的读取和目标位置的写入分别判定。

### office/

管理真正加入协作的 AI 编辑器，并把实时观察、保存快照和按轮恢复联系起来。

- `OfficeFormat.java` 是后端的格式能力表。DOCX、XLSX、PPTX 可读写，DOC、XLS、PPT 可读，其他后缀不受支持。
- `OfficeTaskScope.java` 解析选区锚点，核对所属文件的访问权，为同文件匹配目标并标记越界确认。
- `OfficeCoEditService.java` 创建或复用文档对应的 worker，串行发送命令，保存本轮修改前的版本供撤销。
- `OfficeChangeSummary.java` 将 Office 改动整理成面板可呈现的摘要。
- `OfficeSnapshotConversion.java` 在独立进程中处理快照转换。
- `OfficeVerificationProcess.java` 调度受容量与时间限制的快照核验进程。
- `OfficeVerificationWorker.java` 接收核验任务，再按文件格式分派。
- `DocumentSnapshotVerifier.java` 核对 Word 保存内容与实时观察中的段落、表格等结构。
- `SpreadsheetSnapshotVerifier.java` 核对 Excel 工作表、单元格及相关对象。
- `PresentationSnapshotVerifier.java` 核对 PPT 页面和对象的保存结果。

核验时服务先读实时状态，向 worker 请求 `flush`，再取冻结快照并核对长度和哈希。协作层确认接收改动时，仓库文件可能仍在生成。撤销按对话轮次恢复修改前的文件，恢复时还要检查冲突。

### run/

追踪一轮任务从启动、进展到结束的状态，让前端能恢复显示、补充要求或停止运行。

- `AgentRunService.java` 管理运行记录、事件和运行中的控制请求。
- `RunCancellation.java` 将取消信号传递给耗时操作。
- `OfficeCompletionEvidence.java` 从 Office 工具结果提取可用于判断完成度的证据。
- `TaskCompletionReview.java` 结合执行证据审查任务收尾，识别仍需处理的结果。

核对“已完成”时看逐项回执。一个批次可以同时包含已执行、失败和跳过的动作。

### session/

管理聊天会话、消息及元数据。前端重新打开会话时，从这里取回历史。

- `SessionService.java` 管理会话生命周期和元数据读写。
- `ConversationHistoryService.java` 读写对话消息，为后续轮次提供历史。
- `ContinuationStore.java` 把达到循环上限时的进展摘要放进会话元数据，明确要求继续时取用并清除。
- `RedisSessionService.java` 是已停用的 Redis 实现，排查持久化应从实际会话服务入手。

### client/

- `DocSysClient.java` 封装对 DocSys 的 HTTP 调用，供编排器与工具带着当前身份访问仓库、文件和 Office 接口。排查权限差异时先确认请求所用的登录会话。

### config/

负责 Agent 配置、数据库初始化和模型设置的加载时机。

- `AgentInitService.java` 在 DocSys 初始化流程中启动 Agent 初始化。
- `DatabaseInitializer.java` 在数据库就绪后准备所需表结构。
- `AgentLlmConfigStore.java` 校验、存取模型列表，并将模型配置应用到运行时。
- `LlmConfigSyncService.java` 同步 DocSys 的默认模型配置，另有环境配置回退路径。

### attachment/

把上传的文档或图片作为对话输入，供控制器和模型读取。

- `AgentAttachmentSupport.java` 管理临时附件、检查文件并提取可读文本。
- `AttachmentVision.java` 为视觉模型准备图片输入。

发送聊天附件和将文件写进仓库是两个独立动作。

### audit/

将步骤审计与具体存储解耦，让模型、工具与编排器按相同口径记录事件。

- `StepAuditSink.java` 定义提交步骤审计的接口。
- `AuditLogSanitizer.java` 生成适合记录的摘要和错误信息，避免将原始输入直接写进日志。

### browser/

- `BrowserService.java` 管理通用浏览器工具的进程、会话和产物，通过 `scripts/browser/worker.mjs` 执行动作。Office 协作另有专用 worker，由 `OfficeCoEditService` 管理。

### cli/

- `DocSysCLI.java` 是已标记弃用的命令行入口，使用 `DocSysClient` 访问仓库与文件。排查网页选区任务从控制器和面板入手。

### decision/

用户需要对业务内容拿主意时，用决策卡收集答案并送回任务。

- `DecisionController.java` 提供会话内的卡片查询和回答接口。
- `DecisionService.java` 处理决策的创建、状态与答案。
- `DecisionTargets.java` 处理决策关联的目标。

业务决策和执行写操作的权限确认有各自的接口。修改卡片显示还要看前端 `office-collaboration.js`。

### entity/

- `TaskEntity.java` 表示可持久化的任务，供任务仓储读写。
- `AuditLogEntity.java` 表示审计记录。
- `TaskStatusTypeHandler.java` 负责 Java 任务状态与数据库值的转换。

### repository/

存放通用 MyBatis 数据访问接口，配合配置、任务、审计及用户记忆服务使用。

- `AgentConfigRepository.java` 读写 Agent 配置项。
- `TaskRepository.java` 查询和更新任务记录。
- `AuditLogRepository.java` 保存和查询审计记录。
- `UserMemoryRepository.java` 按用户读写跨会话记忆。

### evolution/

汇集任务执行经验，在满足条件时从重复出现的任务提取技能。

- `EvolutionTrigger.java` 接受成功或失败事件，决定何时触发技能提取。
- `ExperienceMemory.java` 记录执行与任务分解，按意图查找以往策略。
- `SkillCrystallizer.java` 根据经验生成技能。
- `SelfDiagnostics.java` 统计执行成功率、耗时和近期告警，供诊断接口读取。

### learning/

把用户行为、经验及技能可见性分成接口、数据和服务四层，供推荐与技能管理使用。

### learning/controller/

- `LearningController.java` 接收行为标签、经验和推荐请求。查询涉及具体用户时，要保留控制器对请求身份的检查。

### learning/entity/

定义学习服务和数据库接口交换的数据。

- `UserProfile.java` 表示用户画像。
- `UserExperience.java` 表示用户积累的经验。
- `SharedKnowledge.java` 表示可共享的知识及其可见性。
- `SkillMetadata.java` 表示技能元数据，供目录与学习服务使用。

### learning/repository/

这里的查询负责在用户、租户和共享范围内取数据。

- `SharedKnowledgeRepository.java` 提供按租户可见范围、作者和任务类型查询的接口。
- `UserExperienceRepository.java` 存取用户经验。
- `UserCustomLlmModelRepository.java` 为个人模型配置提供持久化接口。

### learning/service/

将行为记录转换成可查询的统计、相似用户推荐和技能可见列表。

- `BehaviorTrackingService.java` 记录用户行为、任务结果和耗时。
- `CollaborativeFilteringService.java` 基于用户相似度产生推荐。
- `SkillMetadataService.java` 管理技能元数据，按用户和租户筛选可见技能。

### memory/

保存属于某个用户、需要跨会话使用的键值，例如用户偏好。

- `UserMemoryStore.java` 定义按用户名增删查列的接口。
- `UserMemoryService.java` 通过仓储实现持久化，供记忆工具和控制器调用。
- `InMemoryUserMemoryStore.java` 提供进程内实现，适合隔离测试。

### monitoring/

- `AgentMetrics.java` 汇总 Agent 指标，由指标控制器提供查询。
- `RateLimitService.java` 分别控制请求频率与每个 IP 的流式连接数，异步请求结束时需释放连接名额。

### nlu/

将自然语言解析成意图、参数和子任务类型，供主 Agent 的意图解析分支使用。

- `LLMIntentParser.java` 调模型解析意图。
- `IntentResult.java` 保存解析出的类型、参数和置信度。
- `SkillIntentRegistry.java` 将已注册技能整理为解析模型可见的说明。

### search/

为工具提供仓库内检索和外部网页检索两条路径。

- `AgentSearchExecutor.java` 查询仓库的名称、正文、备注索引，按条件合并结果。
- `AgentSearchQuery.java` 表示仓库查询及筛选条件。
- `WebSearchService.java` 获取外部搜索结果，整理网页标题、链接和摘要。

### skill/

管理模型可以发现的技能说明、已安装技能及用户自己的工作流。

- `SkillCatalogService.java` 向调用方提供可用技能目录。
- `SkillInstallService.java` 接收用户上传的技能并处理安装。
- `SkillParser.java` 将技能说明解析为技能对象。
- `PrivateWorkflowService.java` 管理用户私有工作流，配合工作流控制器和工具使用。

### skill/executor/

把需要执行的技能派发给支持它的执行器。

- `SkillExecutorRegistry.java` 核对技能目录与执行上下文，然后选择匹配的执行器。
- `DocSysSkillExecutor.java` 执行 DocSys 内置技能。
- `ExternalSkillExecutor.java` 处理外部技能的执行。
- `SkillExecutionResult.java` 向上层返回执行结果。

### skill/docx/

- `SKILL.md` 教模型先读实时段落、表格或图片，再用返回的对象引用修改 Word。下一批操作应使用最新引用与校验值。

### skill/pptx/

- `SKILL.md` 教模型按页读取对象，安排调序和内容修改。新增、移动对象后，后续批次应取最新回执中的页和对象标识。

### skill/xlsx/

- `SKILL.md` 教模型按工作表与区域成块读取，再编辑单元格、结构或图表。操作回执只描述附近区域，判断整表内容时还需读取相应范围。

### util/

- `HtmlText.java` 清理 HTML 标签、实体和空白，供搜索摘要与 HTTP 错误页提取共用。
- `StringUtils.java` 的 `filterEmoji` 实际只保留 ASCII，中文也会被过滤。处理文档正文时要留意这一点。

## 前端 · 用户指的是哪里

### WebRoot/web/agent/

聊天页面既可单独打开，也可嵌入编辑器。先确认宿主加载了哪一页。

- `index.html` 是 Office 面板 iframe 使用的聊天页，内含消息发送、流式事件处理、会话切换和消息渲染逻辑。
- `ui.html` 加载另一套界面脚本 `app-vanilla.js`。
- `chat-widget.html` 加载轻量聊天组件及其独立样式。

### WebRoot/web/agent/js/

这里的脚本分别服务于 Office 聊天页、独立界面和可嵌入的小组件。

- `office-collaboration.js` 连接宿主面板，显示选区标签、分组改动、未完成项和业务决策卡，并将定位请求交回宿主。
- `app-vanilla.js` 驱动 `ui.html` 的页面交互。
- `chat-widget.js` 实现聊天小组件。
- `docsys-embed.js` 为宿主提供加载、发送和销毁小组件的入口。
- `embed-injector.js` 查找当前登录用户与组件配置，再加载小组件脚本和样式。

### WebRoot/web/agent/css/

- `styles.css` 提供聊天页面的通用样式。
- `office-collaboration.css` 负责聊天页内部的选区、改动和决策卡。
- `chat-widget.css` 控制小组件外观。
- `embed-injector.css` 配合宿主的嵌入入口使用。

### WebRoot/web/js/ · 编辑器宿主

这一层决定点球打开哪个面板，以及发送那一刻用户指的是哪份文件、哪个选区。

- `aiChatIcon.js` 查询模型可用性、处理拖动和位置记忆，让编辑器向宿主浮球登记开关面板的回调。
- `OfficeEditor.js` 生成编辑器配置，在内置 Office 路径调用面板安装逻辑，并轮询编辑器版本状态。
- `OfficeAgentPanel.js` 将目标文件绑定到聊天 iframe，桌面配置插件并跟踪选区，手机改用全屏对话框。

桌面面板关闭时仍可跟踪选区。发送时 `snapshot()` 重新询问插件，最多返回一个选区。点 × 后，同一个选区保持移除，直到选区变化。读取出错会提示用户，避免误按整份文件执行。

手机走整文件路径，安装逻辑跳过插件自启动，聊天页隐藏定位入口。分享、历史版本、压缩包内文件不进入面板安装流程。前端目前仍用后缀判断安装、只读提示和版本轮询，调整后端能力表时须同步检查。

### WebRoot/web/css/ · 编辑器外框

- `office-agent-panel.css` 控制浮球、桌面文档与面板的分屏、手机对话框和关闭按钮。弹窗中的手机面板可能挂在外层宿主，排版时应确认实际占用的视口。

## 编辑器与脚本 · 怎样执行和核验

### scripts/office/docsys-ai/

同一个插件装在桌面用户编辑器和服务端 AI 编辑器内。它将选区和定位请求映射到编辑器对象，也能在服务端执行成批编辑。

- `config.json` 注册插件 GUID、三种编辑器及查看模式支持，宿主配置的 autostart 依赖同一 GUID。
- `index.html` 先引入编辑器插件 API，再加载公共入口及两种专用适配脚本。
- `plugin.js` 接收命令，提供选区监听、定位和 Word 的读取与编辑，并分派表格和幻灯片命令。
- `spreadsheet.js` 将工作表、范围、行列和对象操作翻译为电子表格编辑器调用。
- `presentation.js` 负责页、形状、文本、表格等演示文稿对象的读写。

Word 的光标与已选文字、PPT 的空白处与已选对象要分别处理。Excel 至少选中两格才向面板提供选区，单点一格按整文件处理。定位依赖对象仍可识别，面板会报告失效锚点。

插件的命令会通过 `Asc.plugin.callCommand` 进入编辑器上下文，其中用到了固定 SDK 版本的内部方法。升级编辑器时要一起检查三种适配脚本和 worker 的保存回执处理。

### scripts/browser/

提供服务端 Chromium 运行环境。通用浏览器工具与 Office 编辑器各有自己的 Node 入口。

- `install.py` 准备浏览器运行目录及 worker 所需依赖。
- `worker.mjs` 接收通用浏览器工具命令，由 Java 的 BrowserService 管理。
- `office-worker.mjs` 打开本机 Office 页面，等待插件 ready，转发 read、exec、截图及 flush 等命令。
- `verify.py` 检查安装的通用 worker 与源码是否一致，并调用 Java 浏览器验收入口。

Office worker 的查看模式使用查看链接，编辑模式使用编辑票据。flush 等待协作保存确认，并在超时后返回错误。

### scripts/browser/java/com/DocSystem/agent/browser/

- `BrowserAcceptance.java` 是 `verify.py` 使用的 Java 入口，连接实际浏览器运行时检查工具与产物。

### scripts/office/ · 与 Agent 相关的支持脚本

插件、固定编辑器版本与独立核验进程使用不同的部署产物，排查“源码已改、编辑器行为仍旧”时分别核对。

- `build_backend.py` 为协作与格式保真处理生成匹配固定版本的引擎和 SDK 补丁产物。
- `patch_sdk.py` 处理编辑器 SDK 补丁，与 Word 和表格等专用补丁配合。
- `build_verifier.py` 单独打包核验器，并按依赖清单检查版本与哈希。
- `websocket_overlay.py` 从 DocSys-websocket 的固定提交提取协作类，补入发行版引擎。
- `conformance-docx-live.mjs` 对接文档编辑器检查 Word 操作，另两种格式有对应的 conformance 入口。

离线搭协作测试环境要准备带指定提交的 DocSys-websocket 本地仓库。overlay 默认从主检出旁边找它，也接受 `DOCSYS_WEBSOCKET_SOURCE`。只取发行版 jar 会缺少新版协作类，包括只读会话的身份判断修复。

### scripts/acceptance/

真实用户任务从独立业务样本开始，通过产品页面和模型操作，再独立核对保存的文件。

- `office-journey.mjs` 是主要入口，默认访问本机 8100，接收证据目录、场景和模型选择。选区场景交给专用脚本。
- `office-selection-journey.mjs` 串起选择内容、发送任务、面板反馈与文件检查。
- `OfficeJourneyFixture.java` 生成业务文件，供任务使用独立副本。
- `office_journey_checks.py` 独立解析产物，检查业务结果和需保留的内容。
- `office_selection_checks.py` 核对选区任务修改的位置与其余内容。
- `office-round-restore-live.mjs` 覆盖按轮恢复的实时协作路径。
- `office-formats-agent.py` 用受控模型检查 XLSX、PPTX 的实时读写、编辑票据权限和按轮撤销。

新增场景时，先固定输入、目标和应保留的内容，再写用户会说的请求。逐项核对最终文件，例如删行要看后续记录是否上移。界面定位、重开后的显示和截图需要单独观察。

### scripts/acceptance/office-coedit-p0/

- `p0.js` 是早期协作探针插件，与同目录的清单和页面一起由 P0 验收加载。产品的插件命令维护在 `scripts/office/docsys-ai/`。

## 常见改动去哪里

| 要改什么 | 先从哪里改 | 一起核对什么 |
| --- | --- | --- |
| 新增 Office 操作 | `tool/OfficeToolFactory.java` 和 `scripts/office/docsys-ai/` 下对应格式脚本 | 能力声明、选区限制、逐项回执、保存快照核验和对应 `SKILL.md` |
| 改权限 | 工具确认看 `permission/PermissionPolicy.java`，文件读写看 `controller/OfficeDocumentController.java` | 调用处的 `writing` 值、当前用户对每个目标的真实权限、面板只读提示 |
| 加格式 | 后端先看 `office/OfficeFormat.java`，再看 `tool/OfficeToolFactory.java` 的读取和写入分支 | 编辑器能否原格式保存与重开、对应核验器、前端面板和轮询的后缀判断 |
| 改面板 UI | 编辑器外框看 `OfficeAgentPanel.js` 与 `office-agent-panel.css`，聊天内容看 `index.html` 与 `office-collaboration.js` | 桌面分屏、手机全屏、弹窗宿主、改动定位与移除选区 |
| 加验收用例 | `scripts/acceptance/office-journey.mjs` 注册场景，配套 fixture 和独立 checks | 任务副本、保存重开、未改内容、截图及受影响的撤销或协作行为 |
