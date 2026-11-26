# MxsDoc Agent 开发入口

Agent 与 DocSys 部署在同一个 Java 8 / Spring MVC / MyBatis Web 应用中，复用登录会话、文档权限和数据源。模型来自系统配置或当前用户的个人配置。

页面入口为 `/DocSystem/web/agent/index.html`，后端接口前缀为 `/DocSystem/agent`。项目使用外部 Tomcat 和 `WEB-INF/lib` 中的依赖，不使用 Maven 构建。

## 当前执行路径

```text
Agent 页面
  → AgentController：登录、模型、聊天会话、关注对象和附件
  → MainAgent：装配工具、权限、确认和审计
  → ToolUseLoop：模型请求 → 工具执行 → 结果回灌 → 下一轮
  → DocSysClient：携带当前用户会话调用 DocSys 业务接口
  → SSE 返回过程与结果，保存会话历史和产物链接
```

- 文件查询、搜索、仓库操作和 Office 新建工具在 `DocSysToolFactory` 注册；实时 DOCX/XLSX/PPTX 的 `office_read`、`office_edit`、`office_screenshot` 在 `OfficeToolFactory` 注册，由 `MainAgent` 绑定当前用户、聊天和登录客户端。记忆、网络搜索、技能与附件工具按装配和请求条件加入。早期候选 API 盘点和当前 Office 契约见 [tool-inventory](../../../../devDocs/tool-inventory.md)。
- 写操作经过 `PermissionPolicy` 和 `AuditWriteConfirmGate`，结合权限模式、授权规则、确认事件和写审计执行；新工具的接入要求见 [上线检查单](../../../../devDocs/Agent新工具上线检查单.md)。
- `ConversationHistoryService` 保存对话，`ContinuationStore` 保存预算到顶后的续接信息，`UserMemoryService` 提供用户键值记忆。历史与续接信息不等于后台任务检查点。
- `SkillManager`、`EnhancedSkillManager` 和 `SkillExecutorRegistry` 仍有运行时调用，技能可通过 Java、外部脚本、CLI 或 LLM 指导执行。

## 仍保留的旧路径

`MainAgent.process → decomposeTask → SubAgent` 是冻结的旧编排：工具循环失败或关闭时仍可进入，部分显式 CLI 命令也使用旧执行入口。`@Deprecated` 不代表没有调用；新能力应加入工具主路径。

反思、推荐、经验记录和技能进化主要接在旧编排上，不能描述为当前每次工具请求都在运行的多 Agent 闭环。`TaskQueueService` 仍记录旧编排的任务状态和重试元数据，但没有后台消费者，不会自动恢复执行。

## 主要代码位置

| 位置 | 职责 |
| --- | --- |
| `controller/AgentController.java` | HTTP/SSE、会话、模型、权限、技能和附件接口 |
| `orchestrator/MainAgent.java` | 主循环装配及旧编排入口 |
| `orchestrator/ToolUseLoop.java` | 多轮模型请求和工具执行 |
| `tool/` | 工具定义、注册、解析、执行、确认与产物链接 |
| `llm/` | 系统/个人模型解析、流式响应和原生工具调用 |
| `permission/` | 权限模式、规则、风险判定与会话策略 |
| `session/`、`memory/` | 对话历史、续接和用户记忆 |
| `attachment/`、`focus/` | 临时附件和关注对象上下文 |
| `skill/`、`nlu/`、`cli/` | 技能管理、执行及仍在使用的旧命令路径 |
| `config/AgentInitService.java` | DocSys 初始化完成后的 Agent 建表与技能初始化 |
| `monitoring/`、`audit/` | 指标、限流及步骤审计（健康接口在 AgentController） |
| `../` 下的 `common/OfficeDocWriter.java` | Office 新建（`write_office`） |
| `tool/OfficeToolFactory.java` | 活动 DOCX 读取、确认后结构化编辑及截图；完整编辑回执确认实时生效，自动保存由编辑器处理 |
| `../../../../WebRoot/web/agent/index.html` | 当前 Agent 页面 |

## 构建与验证

本机环境、依赖版本、部署命令和已知 Office 限制见 [macOS Agent 开发环境](../../../../devDocs/macOS-Agent开发.md)。在项目根目录执行：

```bash
python3 scripts/dev.py build
python3 scripts/dev.py test
```

`build` 编译业务源码；`test` 从源码快照干净编译并运行离线 Agent 测试，可用 `--test TestOfficeToolFactory` 选择具体类。离线结果不代表部署或真实模型验收。

## 文档导航

- [产品目标与完成度审计](../../../../devDocs/Agent产品目标与完成度审计-2026-11-09.md)：当前能力、缺陷、验证边界和后续方向。
- [工具化改造开发计划](../../../../devDocs/Agent工具化改造开发计划.md)：工具主路径的设计、范围及暂缓事项。
- [任务续接与轮数上限](../../../../devDocs/Agent任务续接与轮数上限改造计划.md)：预算、截断和续接设计。
- [工具与技能规模化](../../../../devDocs/Agent工具与技能规模化方案.md)：仍待实施的发现与规模化方案。
- [Office 读写评估](../../../../devDocs/Agent%20Office读写方案评估.md)：Office 技术选型及后续结构化读取方向。

设计方案和审计记录有各自的时间基线；当前行为以源码和对应验证结果为准。已完成的重复交接卡可通过 Git 历史追溯。

## 许可证

随 MxsDoc 采用 GPL 2.0。
