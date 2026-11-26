# AI Office 实时协作实施记录

> 2026-11-11 后续扩展：Excel/PPT 实时协作见 [专项记录](AI-Office实时协作-XLSX-PPTX.md)。下文“首轮仅 DOCX”保留为原阶段验收范围。

目标与验收范围沿用本次目标文件：DOCX 实时协作、独立 AI 参与者、结构化 ops、活动会话读取与截图、确认机制、取消/空闲关闭、权限与冲突回执。XLSX/PPTX 编辑与 Steer 不在首轮范围。

## 当前状态

- P0 已通过，见 [P0 记录](AI-Office实时协作-P0.md)。P1 身份、权限与归属已通过历史阶段验收，记录保留在下文。
- P2/P3 已实现并通过本轮全部验收，包括真人已打开与未打开两种真实模型场景。已接入 `office_read`、`office_edit`、`office_screenshot`，删除旧 `edit_office`、`agentEditOffice.do` 和 `OfficeDocEditor` 的 POI 编辑路径；保留 `write_office` 新建文件与 `get_doc` 快速全文读取。首轮实时编辑仅支持 DOCX。
- 当前构建口径为：协同服务源码 + 固定发布转换引擎 + 两个 rPr 源码 overlay；主工程从源码干净编译。不能表述为整个转换引擎已从源码重建。
- 已通过真实产品 worker 21 项检查、96 项 run-property 回归，以及全量 98 个 Agent 测试类（0 FAIL、10 项 SKIP）。真实 HTTP 生命周期 69 项、仓库图片链路 14 项、真实模型并发 10 项及无真人打开 5 项检查均通过。
- 固定 SDK 的二次转义及软换行读取已修复，真实产品 worker 的特殊文本往返检查已通过。Service 改为通过标准输入 EOF 触发正常退出保存，删除聊天、取消和 120 秒空闲保存均已验证。
- 本轮验收使用独立 8102 实例；8100 的部署、文档和登录会话不在本轮改动范围内。

## 当前源码构建

协同源码位于相邻仓库 `/Users/freopen/Code/DocSys-websocket`，rPr 源码位于 `/Users/freopen/Code/DocSys-Office`，均不是主仓库中的已跟踪源码。当前构建必须同时提供 `--websocket-source`、`--office-source` 和空的输出目录：

```sh
python3 scripts/office/build_backend.py \
  --websocket-source /Users/freopen/Code/DocSys-websocket \
  --office-source /Users/freopen/Code/DocSys-Office \
  --output /tmp/docsys-office-backend-p23
```

脚本编译协同服务与主工程，并从 Office 源码仅重建 `Binary_rPrReader`、`Binary_rPrWriter` 两个类，覆盖固定转换引擎中的对应类。其余转换引擎保留固定发布二进制。输出包含 `mxsdoc.jar`、主工程 `classes/`、构建输入记录 `build.json` 与 run-property 回归日志；构建本身不安装、不部署、不重启服务。

当前构建记录为 424 个主工程业务源码、37 个协同服务源码及上述两个 rPr overlay。产物 jar SHA-256：

```text
48095f57a3422ef81e70d7e4c88e1acb96bdc81d05f440a196398a4455823404
```

当前部署的主工程 classes、插件和输入源码 hash 分别记录在构建输入与部署清单中。Office 源码提交为 `2cb3f61e7`；主仓库构建和产品实现提交分别为 `bb29afdaa`、`ae7167806`。

## P1 历史阶段：AI 票据与参与者身份（已通过）

P1 协同服务提交：`7d93741f`（websocket 仓库）。以下源码数、jar hash 与证据均属于 P1 阶段，不能代替当前 P2/P3 的构建和最终验收。

### 已实现的行为

- `/Bussiness/getAIOfficeTicket.do` 只接受已登录用户，检查规范化后的 DOCX 是否存在、是否允许访问隐藏文件以及该用户是否有文档编辑权限。
- 打开票据采用 256 位随机数、有效期 120 秒、单次使用；绑定仓库/路径/文件名。无登录态的 AI 浏览器凭票据调用 `getDocOfficeLink.do`，仍走该接口的实际权限与文件检查。
- 票据兑换后的 Office 资源能力码使用独立 `officeAI` 用途，绑定同一文档及其编辑缓存目录，最长 30 分钟有效，并在 AI 离开时撤销。普通后端接口拒绝这个用途；REST Office 下载入口核对文档标识及目标文件的规范化实际路径。
- AI 协作者 ID 为服务器分配的 `ai:<UUID>`，与真人 ID 分离；一个资源能力只绑定一个协同会话。WebSocket 加入时再次检查能力、文档 key、主体 ID 和原用户编辑权限。
- 显示名由服务器指定为 `AI 助手（X）`，不信任客户端提交的显示名；服务端操作归属仍为 X。Office 增量历史与仓库提交署名使用 `AI 助手 via X`。
- COEDIT 锁流程保持原有协同参与者语义。非法非数字真人 ID 返回认证失败，不再因整数解析异常遗留该次认证锁。

### P1 历史验收

P1 当时的 37 个协同服务源码和 423 个主工程业务源码干净编译通过。该阶段产物 jar SHA-256：`a63034497fefb797f474d932c62e82bf14fe8ac3ae53b277c0b5599a50b293bf`。

已在 8102 安装该 jar 与对应 classes、重启并运行 [office-identity-p1.mjs](../scripts/acceptance/office-identity-p1.mjs)。使用独立 Git 版本控制测试仓库与三套隔离浏览器 context，不调用模型。14 项实际检查全部通过：

1. 无文档编辑权限的已登录用户被拒。
2. 未登录申请票据被拒。
3. 跨文档兑换票据被拒。
4. 已兑换票据再次使用被拒。
5. AI 使用独立 ID 与服务器显示名。
6. Office 资源能力不能用于普通后端 API。
7. 能力码不能读取另一文档或被替换的下载目标。
8. 不继承真人 Cookie 的 AI 浏览器成功加入会话。
9. 客户端显示名改成 `Forged Client Name` 后，真人页仍显示服务器分配的 AI 名称。
10. AI 离开后，其下载能力被撤销。
11. 两页关闭后实际文件包含 AI 修改。
12. Office 增量历史作者为 `AI 助手 via X`。
13. Git 仓库提交作者也为 `AI 助手 via X`。
14. 实际等待 122 秒后，未兑换票据失效。

证据：[p1-identity.json](验收证据/AI-Office-P0-2026-11-10/p1-identity.json)、[P1 源码构建输入](验收证据/AI-Office-P0-2026-11-10/p1-source-backend.json)、[服务器 AI 身份截图](验收证据/AI-Office-P0-2026-11-10/p1-ai-identity.png)。

该阶段验证参与者身份、权限、归属及列出的保存检查；当时尚未接入产品 worker、插件和 Agent 工具。P1 的关闭保存结果不能替代当前 Service 生命周期与关闭保存的最终验收。

## P2/P3：实现与实际验收

### 已实现

- 专用 `office-worker.mjs` 通过 AI 票据加入活动 DOCX 会话，仅在 AI 页面自动加载可信插件。`OfficeCoEditService` 接入聊天所有权检查、每文档最多一个 AI 页、全局最多 4 个 worker、120 秒空闲关闭、取消与会话删除清理；这些生命周期路径已在真实 HTTP 链路验证。
- `office_read` 读取活动编辑器中的段落引用、正文与格式；`office_edit` 接受真实 JSON 数组形式的结构化 ops，每批最多 50 项，并使用已有确认卡片和审计流程；`office_screenshot` 返回受聊天所有权保护的截图链接，并接入视觉输入流程。
- 可信插件实现段落、文本替换与格式、表格、仓库图片、列表、分页及页眉页脚操作。已有内容与结构锚点使用来自 `office_read` 的精确 `expectedText` 校验；模型不提供任意脚本或图片 URL。
- 工具按 worker 的 `{success,data}` envelope 解包，失败转为错误；批次回执区分 `applied`、`failed` 与 `skipped`，部分成功或冲突不能宣称全部成功，不自动重试。编辑器实时状态与磁盘持久化分别核验，实时操作回执不代表文件已落盘。
- 已删除旧 POI 内容编辑路径；`write_office` 只负责新建，`get_doc` 保留快速全文读取，实时会话的引用与修改使用新 Office 工具。

### 验收结果与证据

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 产品 worker 与真实编辑器 | 21 项通过，包括特殊文本、全部 ops、冲突、格式落盘、版本署名 | [产品操作报告](验收证据/AI-Office-P0-2026-11-10/p23-product-ops.json) |
| Agent HTTP 生命周期 | 69 项通过；同文档排他、全局 4 页、权限、截图归属/过期、聊天删除、取消、实际 120 秒空闲保存与进程退出 | [生命周期报告](验收证据/AI-Office-P0-2026-11-10/p23-service-lifecycle.json) |
| 仓库图片工具链路 | 14 项通过；权限内下载、确认与审计、实时插入、正常关闭后写入 DOCX | [图片报告](验收证据/AI-Office-P0-2026-11-10/p23-repository-image.json) |
| 真实模型与真人键盘并发 | 10 项通过；确认卡、AI 光标、双向收敛、同段冲突不重试、POI 精确回读和 AI 版本作者 | [真实模型报告](验收证据/AI-Office-P0-2026-11-10/p23-real-office.json) |
| run-property 序列化 | 96 项通过，修复下划线与高亮颜色 | [序列化日志](验收证据/AI-Office-P0-2026-11-10/p23-run-properties.log) |
| Agent 全量回归 | 98 类通过、0 FAIL、10 条断言 SKIP | [回归报告](验收证据/AI-Office-P0-2026-11-10/p23-java-regression.json) |

10 条 SKIP 中，3 条只适用 Windows/GBK；7 条是主仓库测试快照不含私有 websocket 源码的静态检查。实际协同服务使用相邻源码独立构建，身份、权限和保存通过真实 8102 验证。

真实模型在确认期间，另一页用键盘同时编辑不同段落；之后再发起一次同段替换，在批准前由真人修改该段。模型收到 `CONFLICT`，只读核对后结束，没有重试覆盖。关闭真人页后约 131 秒，AI 空闲退出并完成保存，POI 回读与活动编辑器逐段一致。报告中的 1ms 是发现成功回执到首次读取真人页的采样间隔，不是广播延迟；双页广播时限另见 P0 spike。

首轮写回执将活动编辑器与磁盘保存共同归为未核验，曾导致模型反复要求用户手动保存。后续按轮撤销修复将完整编辑回执标记为 `VERIFIED / LIVE_EDITOR`；磁盘与版本仍单独记录为未核验，由编辑器自动保存及退出后的正常提交完成。保存与版本的实际结果仍由验收脚本单独回读，不将模型结论当作落盘证据。

### 重跑

部署构建产物、插件和安装器提供的 worker 至隔离 8102 后，分别运行：

```sh
node scripts/acceptance/office-ops-p23.mjs INSTANCE BROWSER_RUNTIME
python3 scripts/acceptance/office-service.py --instance INSTANCE --runtime BROWSER_RUNTIME --exclusive-model-plan
node scripts/acceptance/office-real.mjs INSTANCE BROWSER_RUNTIME
python3 scripts/acceptance/office-unopened.py INSTANCE BROWSER_RUNTIME
```

HTTP 替身验收独占其 fake plan；真实模型脚本使用隔离实例 private 目录中的临时模型选择器，模型密钥不能放进命令、证据或仓库。各脚本应顺序运行，避免争用同一 Service 的并发名额。构建输入与部署清单：[源码输入](验收证据/AI-Office-P0-2026-11-10/p23-source-backend.json)、[部署清单](验收证据/AI-Office-P0-2026-11-10/p23-deployment-manifest.json)。

### 范围与限制

- 实际验收使用隔离 8102 中新建的无公式测试 DOCX；没有操作用户原来的 `测试文件/上海科技大学.docx`，不证明其历史公式转换缺陷已修复。
- 真实 `deepseek-flash` 未声明视觉能力；截图调用成功，但没有向它发送截图像素。截图像素与视觉请求协议通过声明支持视觉的替身模型验证，不能写成真实模型视觉理解已验证。
- 截图只覆盖当前视口。嵌套表格等当前不支持的内容会显式返回 `UNSUPPORTED_CONTENT`，不能据此宣称任意复杂 DOCX 均完整可读。
- 本轮首发范围为 DOCX；XLSX/PPTX 编辑与 Steer 未实现。首轮仅部署隔离 8102，后续 8100 部署见下节。

无真人打开文档时，真实模型完成同样的居中、加粗、16 磅标题与正文修改，并在空闲退出后保存；5 项检查通过，见 [无真人打开报告](验收证据/AI-Office-P0-2026-11-10/p23-real-unopened.json)。临时真实模型与选择器已删除，脚本创建的聊天、截图与 worker 已清理，测试文档保留在隔离实例供检查，见 [清理记录](验收证据/AI-Office-P0-2026-11-10/p23-cleanup.json)。

## 后续部署到日常 8100（2026-11-10）

用户授权后，已将同一批验收通过的 `mxsdoc.jar`、619 个业务 class 和 AI 插件安装到日常 8100；原有配置及模型表与备份一致。构建输入源码及运行 class hash 已核对。原账号登录、首页、Agent 页面、字体资源和 AI 票据路由检查通过；登录后的健康检查为 `UP`、`ready=true`。此步骤没有调用真实模型，也没有编辑用户文档；完整编辑验收仍对应上文 8102 证据。

- 入口：<http://127.0.0.1:8100/DocSystem/>。
- 备份与部署记录：`~/.local/share/docsys-dev/backups/office-coedit-8100-20261110-215817/`。含旧应用、外部配置、数据库备份及 `deployment.json`；目录权限为 0700。
- 本次直接安装构建产物到运行目录，源码 `WebRoot/WEB-INF/lib/mxsdoc.jar` 仍保留构建脚本校验的固定基础引擎。后续若运行普通 `dev.py deploy`，启动前须再次将同批次源码后端构建的 jar 与 classes 安装至运行目录，避免恢复成基础引擎。


## 按对话轮次撤销 Office 修改（2026-11-10）

有实际 DOCX 修改的 AI 回复完成后，正文下方显示“撤销 AI 本轮修改”。点击直接执行，无需再调用模型或批准卡。成功后按钮变为“已撤销 AI 本轮修改”；刷新页面、切换聊天或 AI 编辑页空闲关闭后，记录仍可恢复。

- 撤销将本轮改动的 Office 文件恢复到轮前版本。文件已有后续版本时，服务端检查版本并拒绝覆盖。
- 撤销后更新任务回执与续接信息，已撤销的编辑不会因“继续”被当成成功，也不会自动恢复。
- 正常编辑结果告知“实时生效、编辑器自动保存”，取消固定的“请手动保存并额外提交版本”提醒；实际保存失败仍须提示。

整轮版本恢复验收使用隔离 8101 实例，证据写入指定目录。

```sh
node scripts/acceptance/office-round-restore-live.mjs EVIDENCE_DIR
```

### 旧版验收记录

本次交付验证：98 个 Agent 测试类全部通过，10 条历史环境断言跳过；撤销与续接的最终定向测试 4 类通过、0 跳过。真实浏览器与接口 37 项通过，完整操作集关闭重开后撤销并由 POI 回读通过，已有图片删除后恢复通过。证据：[页面与接口](验收证据/AI-Office-Undo-2026-11-10/ui-undo.json)、[完整操作集](验收证据/AI-Office-Undo-2026-11-10/operations-undo.json)、[已有图片恢复](验收证据/AI-Office-Undo-2026-11-10/restore-existing-image.json)、[Java 回归](验收证据/AI-Office-Undo-2026-11-10/java-regression.json)。本次模型调度为本机脚本替身，没有新增真实模型质量验证。

已更新日常 8100，原账号登录、新撤销接口、页面与健康状态共 14 项检查通过；配置与模型数据对比备份一致。备份目录：`~/.local/share/docsys-dev/backups/office-undo-8100-20261110-234757/`。实际撤销编辑验收在隔离 8102 完成，8100 只做部署与已登录接口检查。部署证据：[8100 检查](验收证据/AI-Office-Undo-2026-11-10/deployment-8100.json)。
