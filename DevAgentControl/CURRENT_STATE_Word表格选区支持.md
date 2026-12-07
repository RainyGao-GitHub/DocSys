# Word 表格选区支持

> 创建：2026-12-07。用户裁定：**开发期适当引入大功能，及时修正对其他功能的影响**。
> 状态：**D1 a+b（单元格内文字选区 + 跨单元格文字选区）已实现并端到端验证通过（2026-12-07 22:00），未提交、未归档** —— 待用户验收与提交裁定。D1-c（整单元格区域的结构/格式操作）按裁定暂缓。

## 当前进展（2026-12-07 晚，里程碑驱动更新）

### 先读：test.docx 事故与两条纪律

- **事故**：12-07 白天的探查会话（16:25）与当晚的拖选探查（16:56）都用鼠标拖选做实验，其中几次鼠标按下点落在**已有选区内**，OnlyOffice 把它当成**拖放移动内容**，test.docx 的表格被改坏。编辑器闲置断线后 20:03 自动重连，把内存里的错位状态回放进新会话，20:38 延迟存盘落盘。
- **已恢复**：关闭编辑器 → 等延迟存盘完成 → `POST /DocSystem/Doc/revertDocHistory.do`（commitId `1796575125375`，即 12-07 00:38 的"协同编辑保存"）。本卡收尾时复核：`D:/test/test.docx` 26594 B、md5 `af1c746fd977cc8c678c7a7f764401ed`，与 00:38 历史版本逐字节一致，之后未再被动过。
- **纪律 1：浏览器自动化在编辑器里做任何点击/拖选前，必须先点一下空白处清掉已有选区**，否则按下点在选区内 = 拖放移动。选区一律用"点起点 + Shift+点终点"或 Shift+方向键做，不拖。
- **纪律 2：探查/实验不要在 test.docx 上做**，用专用副本；**不要长时间让编辑器开着不操作**（闲置后服务端结束协同会话，客户端重连会回放未保存变更）；实验结束先 Ctrl+S 再关。

### SDK 动态行为结论（实测 + SDK 源码确认，是本卡实现的依据）

1. **单元格内文字选区的锚路径**：顶层表 6 层 `[Document(nd=表的正文位), Table(nd=行), Row(nd=格), CellContent(nd=格内元素下标), Paragraph(nd=run), Run(nd=字符偏移)]`；**每层嵌套再多 3 层** `[嵌套 Table(nd=行), Row(nd=格), CellContent(nd=段)]`，嵌套一层共 9 层（实测）。路径上的原生对象只能用身份比较（没有 `GetClassType()`）；API 包装对象每次 `GetElement()` 都是新对象，**不能拿包装对象做相等比较**。
   注意：刚用界面插入表格后的瞬间，`jI(false)` 读到的路径可能是残留状态，要等显式点击后再读。
2. **跨格选区的格子范围**（与编辑器高亮、编辑器自己的复制语义一致）：
   - 两个锚点**不同行**：取矩形 = [两格起始栅格列的较小值, 两格结束栅格列的较大值] × [两行的较小值, 较大值]，**凡栅格范围与这个矩形相交的格子都入选**——横向合并的格子只要有一列落在矩形内就算。
   - 两个锚点**同行**：两格之间的全部格子。
   - 纵向合并的续格跳过，原格按其起始行计算。起止格一定入选。
   - 依据：SDK 源码 `sdkjs/word/sdk-all.js` 里表格的选区更新函数（`yg.prototype.LZ`，判定式为"起点列在矩形内 / 终点列在矩形内 / 整格跨过矩形"三者取或）；表格对象自己的选中格列表 `table.Selection.qb`（`[{Ra:行, Kb:格}]`，格内选区时为 `null`）在 24+4 种形状上与实现的输出逐一相同；预览文本与 `pluginMethod_GetSelectedText()` 逐段相同。
   - **更正旧结论**：早先"从 `1-1` 拖到 `3-2` 只含 `1-1/1-2` 与 `3-2`"是在被拖坏的表格上测的，**作废**；"合并格须完全落在矩形内"**不对**（已按相交规则改正）。
   - 每个格里的段落范围：起点格从锚点段（含锚点偏移）到格尾，中间格整格，终点格从格头到锚点段；同一格内是两锚点之间的线性文字。
3. **已知偏差（不处理）**：纵向合并格在跨格选区里只有最后一段被高亮，但复制语义包含整格，授权按复制语义走。竖排文字的格子从中间开始选时，编辑器的复制文本会多带前一个字（SDK 复制怪癖），捕获按真实锚点偏移，范围更窄、更安全。
4. 段落级、单元格内容级的 `Selection` 状态**不可用**（跨行时是线性并集，与高亮不一致），不要用。

### 已完成的代码改动（未提交）

**`WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js`**（`node --check` 通过，已拷到 dev Tomcat 静态目录并经 HTTP 确认生效）

- 捕获端：`selectionPoint(path)` 解析路径（正文 3 层；表格每层嵌套多 3 层，逐层身份比对；纵向合并的续格、块控件、非段落内容拒绝）；`selectedTableRange()` 按上面的矩形规则枚举格子；`pathOffset()` 取代原 `offset()`，正文选区分支行为不变；上限 128 段（正文仍 32）。
- 表格锚格式：`{type:'word-location', epoch, section:'table-cell', object:'paragraph', id, identity, start, end, table(顶层表的正文位), cells:[{row,col}(,{table:嵌套表在格内的下标})…], index(格内段落下标), tableIdentity, reopen:true}`；多段聚合为 `word-ranges`。**每个段落锚带自己的单元格路径。**
- label：单格 `表格 · 第 r 行第 c 格[ · N 段]`（c 按栅格列号，合并行里的 `1-3` 显示为第 3 格）；多格 `表格 · N 格 M 段`；嵌套 `表格 · 第 R 行第 C 格 › 嵌套 第 r 行第 c 格` / `… › 嵌套 N 格 M 段`。
- 解析端：`resolveCell()` —— 同编辑器按段落 id；跨编辑器按"顶层表格文字指纹 + 单元格路径 + 段落下标 + 段落自身文字指纹"。`resolveLocation()` 对 `table-cell` 分流，`locate()` 无需改动。
- 执行端：`scopedBatch()` 接受 table-cell 目标；放行带 `cellParagraphId` 的 `set_paragraph_text / replace_text / set_text_format` 并做 `within()` 区间校验；单元格操作的锁对象沿用非选区路径的整表加锁约定（`lockNative / lockElement / tableLocks` 提到外层作用域）。
- 端到端过程中修掉的问题（都是静态推演发现不了的）：
  1. 用 `begin.table !== finish.table` 判"同一张表"——比较的是两个包装对象，永远不相等，所有表格选区都被拒；改为比较原生 `.Table`。
  2. 正文 + 表格的混合选区抛 `TypeError`；改回 `UNSUPPORTED_SELECTION`。
  3. 横向合并格被漏掉（见上"更正旧结论"）；改为相交规则。
  4. 跨格选区的每个段落锚都带着**起点格**的路径，第 2 个格以后的段落会指向错的单元格；改为各带自己的路径。
  5. 嵌套表的 label 计算传了最内层的表，行号越界抛 `TypeError`；改为从顶层表逐级进入。
  6. 选区任务里一个既没有 `paragraph` 也没有 `cellParagraphId` 的操作会抛 `TypeError`（Java 层参数校验会拦掉，真实流程到不了）；加了一行守卫，返回 `SCOPE_VIOLATION`。另外 `resolveCell` 不再返回按路径走到的 `table/cell`（同编辑器分支是按段落 id 找的，两者可能不一致，调用方也只用 `element`）。

**Java 侧**

- `OfficeTaskScope.prompt()`：仅当选区里有表格锚时追加一段指引（用 `office_read` 的 `elements[anchor.table].cells[row][col].elements[anchor.index]` 取 `id` 填 `cellParagraphId`、`text` 填 `expectedText`，不填 `paragraph`；表格选区同样只能改选中文字）。其他选区的提示词不变。
- `OfficeToolFactory.officeFailure`：`UNSUPPORTED_SELECTION`、`SCOPE_UNSUPPORTED_OPERATION` 两条指引补了表格场景的说明。
- `TestOfficeTaskScope`：+7 个用例。

### 验证结果（dev Tomcat 8100 + 专用副本，全部实测）

- **守护测试**：`TestOfficeTaskScope` 17 通过 / 0 失败；`TestOfficeToolFactory` 691 通过 / 0 失败。
- **捕获端**（真实页面，`docsysAI.selection('word')`）：顶层表格 24 种形状——格内整段/部分文字、横向合并格 2 段、纵向合并格 2 段及其续格段、同行跨格、跨行正向反向、12 种含合并格的矩形——加嵌套表 4 种，全部通过：格子集合与 SDK `Selection.qb` 相同，预览与编辑器复制文本相同。正文选区（部分文字、跨 2 段含 12-06 段落标记修复）行为不变。正文 + 表格混合 → `UNSUPPORTED_SELECTION`。
- **执行端**（同编辑器直接下发 `exec`）：`locate` 能定位（含嵌套）；改到别的格 → `SCOPE_VIOLATION`；结构操作 → `SCOPE_UNSUPPORTED_OPERATION`；前置文字不符 → `SCOPE_TARGET_EXPIRED`；超出选区的替换/格式 → `SCOPE_VIOLATION`；选区内的替换/格式 → 生效；文字改过后原锚 → `SCOPE_TARGET_EXPIRED`；同段改两次 → `SCOPE_MULTIPLE_TEXT_EDITS`；跨格批量 2/2 生效；改 epoch 模拟另一编辑器 → 格内与嵌套都解析成功，表文字变了或路径不对 → `SCOPE_TARGET_EXPIRED`；不带 targets 的 `cellParagraphId` 编辑仍正常；正文选区的选区内替换/格式生效，越界和改到别的段 → `SCOPE_VIOLATION`。
- **真实 AI 任务（跨编辑器，DeepSeek，AI 工作进程以第二参与者接入）**：
  1. 单格选区 `CE2`：`office_read` → `office_edit`（`replace_text` + `cellParagraphId=922`），用户编辑器里实时变成 `AI改好了`，改动摘要正确。
  2. 跨格选区 `ONE-3 / 2-3 / 3-3`（2 格 3 段，含纵向合并格）：一次 `office_edit` 给 3 段都加上 `!`，其余单元格未动。
  两个任务都没有出现 `CONFLICT_OR_BUSY`（用户自己的选区就停在表里）。
- **AI 面板**：选区标签显示「表格 · 第 2 行第 2 格」「表格 · 2 格 3 段」；混合选区显示「暂不支持这种选区，请改选内容或取消选中。」
- **最终构建复测**（上面第 6 条与 `resolveCell` 清理之后重新部署，重开副本再测）：格内部分选区——越界 `SCOPE_VIOLATION`、区间内生效；模拟另一编辑器——新锚生效、表文字变过后 `SCOPE_TARGET_EXPIRED`；无目标操作 `SCOPE_VIOLATION`；正文选区——格式生效、越界 `SCOPE_VIOLATION`；捕获（嵌套格、跨格、混合、正文）均正常。两个 Java 守护测试复跑仍为 17/0、691/0。

### 设计取舍与已知限制

- 表格选区**只支持改选中的文字**（`set_paragraph_text / replace_text / set_text_format`，须落在选区区间内）。整格重写、合并拆分、增删行列等结构操作 → `SCOPE_UNSUPPORTED_OPERATION`，确需时 `beyondSelection=true`（可能要用户当场确认）。这是 D1 的裁定。
- **不支持**（返回 `UNSUPPORTED_SELECTION`）：正文和表格同时选中、跨两张表（包括从外层格的文字拖到它里面的嵌套表）、选区路径上的图片/域/超链接等非纯文本内容、矩形范围内含嵌套表的整格。
- **跨编辑器解析用的是整表文字指纹**：同一张表里任何文字变了（包括 AI 自己的上一步），这张表的其他表格锚就全部过期。这与正文选区"改过文字即过期"的一次性语义一致（Java 每次 `office_edit` 都带同一份 targets，插件先把全部锚解析完），AI 需要在同一批 ops 里完成多处修改（实测它做到了）。协作场景下别人改了同表的别的格也会让选区过期，偏严但安全。
- 纵向合并 3 行以上的格子，其原格起始行在矩形行范围之外的情形未实测（实现按"原格起始行计入"）。

### 未验证 / 未做

- PPT、XLSX 的选区与编辑回归：代码未改动（`presentation.js`、`spreadsheet.js` 没碰），本次也没测。
- 修订模式（track changes）下的表格选区任务、"另一用户正在同一张表里打字"时的锁冲突。
- **"撤销 AI 本轮修改"有缺陷（2026-12-07 22:03 用户实测：整页刷新 + `errorCode=-100`，已做只读分析，未改代码，待用户定方向）**：
  - 直接原因：`restoreRound` 走"方案B"（只回滚服务端会话的 changesIndex，文件不动、key 不变），随后却调用 `retireEditors` 把**当前这个 key** 标成失效；页面轮询 `editor-current` 得到 false 后整页重载，重载后仍用同一个 key 握手，被 `RestoreAwareOfficeSocket.auth` 以 `{type:"error"}` 拒绝 → OnlyOffice `UserDrop`(-100) → 弹框。"清除缓存后重试"不会改变 key，所以循环，直到 dev Tomcat 重启。失效 key 在内存里：`表格选区测试.docx` 的 `-1467312964` 在重启前打不开。
  - 更深一层：方案B 即使不报错也没有真正撤销——客户端的 `authChanges` 是"排队后应用"，不是撤销；服务端回滚后只广播了不含变更的 `auth`；`retireEditors` 置 `isSaved=true` 导致延迟存盘被拒（"已经被保存，无法再次保存"），本轮之前的未保存修改随会话一起丢失（按日志和文件 mtime 推断）。
- 顺带发现的一处既有文案问题（**未改，待裁定**）：`officeFailure` 的 `SCOPE_VIOLATION` 指引写的是"用 textRange.exactText 精确引用选区文字"，那是 PPT 的写法；DOCX 的 `set_text_format` 在插件层用 `find` 或 `start/end` 指定范围，不带范围会被拒。

### 下一步

1. 用户在真实页面上验收（建议试：格内改字、跨格一次改多处、整格重写被拒后的提示）。
2. 裁定是否提交；提交后把本卡移入 `DevAgentControl/已完成/` 并更新 `CLAUDE.md` 的当前任务行。
3. 是否做 D1-c（整单元格区域的结构/格式操作）。
4. 可选优化：表格锚改用"结构指纹 + 段落自身身份"代替整表文字指纹，减少协作场景下的误过期。
5. 副本 `D:/test/表格选区测试.docx`（仓库 5，docId `104176422398`）里留着实验内容（多处改字 + 一张嵌套表），留着还是删掉由用户定。

### 未提交改动（共 5 个文件 + 本卡）

- `WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js`（主仓库 devInt）
- `src/com/DocSystem/agent/office/OfficeTaskScope.java`
- `src/com/DocSystem/agent/office/TestOfficeTaskScope.java`
- `src/com/DocSystem/agent/tool/OfficeToolFactory.java`
- `CLAUDE.md`（当前任务行；其中还有用户此前的改动）
- 本卡（未跟踪）

---

## 背景

2026-12-06 用户报告：Word 表格里选文字（单元格内/跨单元格）加入 AI 任务时被拒（"暂不支持这种选区"）。确认是设计性不支持：选区捕获与 scope 校验只认正文段落。同日已修复的正文选区段落标记偏移 bug 见 `CURRENT_STATE_OfficeAI编辑排查与修复.md`。

## 决策记录

- **D1**：a) 单元格内文字选区、b) 跨单元格文字选区 —— **已做**；c) 整单元格区域的结构/格式操作 —— **暂缓**（结构操作的范围语义复杂，需单独定义）。
- **D2 锚点格式**：`word-location` 扩展 `section:'table-cell'`，见上文格式。
- **D3 scopedBatch 扩展**：已做，见上文。
- **D4 混合选区**（正文 + 表格）：**第一版拒绝**。
- **D5 嵌套表格**：支持，锚里用 `cells` 多步路径表达层级。
- **D6 ranges 上限**：表格放宽到 128 段。
- **D7 提示词与文案**：已做。

## 风险清单（留给后续）

- SDK 表格锚路径、`Selection.qb` 依赖混淆后的字段名，升级 OnlyOffice 后要重测（`selectionPoint` 全是身份比较，结构一变就落到 `UNSUPPORTED_SELECTION`，安全但不可用）。
- 单元格段落 id 在表格结构操作（merge/split/增删行列）后的持久性；同编辑器解析靠它。
- 修订模式与多人协同下的表格选区任务未验证。

## 测试方法备忘（复用）

- dev Tomcat（8100）+ Admin；浏览器自动化打开 `project.html?vid=5`，双击文件进入编辑；编辑器首次是窗口模式，点标题栏的 □ 最大化（有时要点两次）；保存后重开可能停在"文件加载中…"一分钟以上，不要当故障。
- 直接带 `doc=` 打开只会进预览，不会进编辑；要双击列表项。
- 捕获：`pluginWin.docsysAI.selection('word')`；原生选区：`editorWin.editor.Ea.Ua.jI(false)`（`ta` 起点、`sa` 终点）；SDK 选中格列表：`table.Selection.qb`；编辑器复制文本：`editorWin.g_asc_plugins.api.pluginMethod_GetSelectedText()`。
- 要知道插件里是哪一行 `fail()`：在编辑器窗口临时把 `Error` 换成带堆栈的子类再调一次，堆栈里的行号 + 134 就是 plugin.js 的行号（`fail` 在 143 行对应堆栈第 9 行）。
- AI 面板的聊天框在 `officeForArt.html` 里的 `#officeAgentChat` iframe 内，算点击坐标要加上每一层 iframe 的偏移；**输入前先确认 `contentDocument.activeElement` 是那个 textarea**，否则文字会打进文档。
- Git Bash 调 cmd 脚本必须 `cmd //c`。
