# Office AI 编辑（office_read/office_edit）排查与修复

> 创建：2026-11-30。用户报告 office_read 和 office_edit 失败。
> 状态：**部分完成——revertChanges 简化已部署验证通过；撤销机制改造待用户验证；sdkjs 补丁问题已定位待讨论**。

## 当前状态（2026-11-30 晚）

- ✅ office_read 正常（此前失败是 worker/编辑器环境问题，已修复）
- ✅ office_edit 首次修改正常（字号修改成功）
- ⚠️ 撤销（restoreRound → revertChanges）简化后待验证：
  - 已移除 `lockOfficeEdit` 调用（此前因锁竞争导致撤销失败）
  - 直接调 `doDeleteChanges` 回滚 changesIndex + `sendAuthRespToAllSession` 广播
- ⚠️ sdkjs 补丁回退问题：回退后 office_edit 格式修改静默失效（AI 提交 op 后编辑器未实际应用），已恢复补丁+用户修复

## 关键发现

1. **exec 回执 unknown 的根因**：round-version "before" 接口内部 `lockEditors()` 获取的 `docData.syncLock` 未在接口返回后释放（`unlockEditors` 只释放 `file.editors` 里登记的），导致后续 `revertChanges` 尝试获取同一把锁时竞争失败。
2. **修复方式**：撤销不走 `lockOfficeEdit`（那是防止非协同编辑操作修改文件的保护锁，撤销本身就是协同编辑操作），直接调 `doDeleteChanges` 回滚 changesIndex。
3. **sdkjs 补丁是 AI 编辑的前置依赖**：slide 补丁的 `docsysLatinFont`/`docsysEastAsiaBreak` 等是 PPTX 格式操作能正确落地的基础，回退后 AI 编辑静默失败。cell 补丁的 `docsysColorSource` 同理。
4. **sdkjs 补丁仅影响 `/agent/office/snapshot` 和 document-state 的 `repositoryStale=true` 路径**（Java FileConverter 依赖补丁后的模型状态做转换），协同编辑本身不依赖补丁。
5. **PublishDev.bat /XD 排除 bug**：字体目录用源侧绝对路径排除，源里无该目录 → /MIR 把目标侧 fonts 删掉。已手工恢复，脚本修复待做。

## 已完成

- revertChanges 移除 lockOfficeEdit，直接 doDeleteChanges + sendAuthRespToAllSession
- round-version "before" 不再转换 Office 文件，只返回引用元数据（docId/dockey/changesIndex）
- sdkjs 四文件恢复为 补丁+用户修复 状态（00d787db 基础上重新应用，未提交待用户确认）
- OfficeSnapshotConversion 异常信息补全（不再吞掉根因）
- OfficeToolFactory 加回失败诊断日志（office_exec 失败 code+message）
- 诊断日志部署到 WebRoot/WEB-INF/classes 和 wtpwebapps

## 追加：PPT 选中文本改格式必现 SCOPE_VIOLATION（2026-12-06 已修复待验证）

**现象**：PPT 里选中副标题部分文字让 AI 改黑色，office_read 成功、office_edit 必现 SCOPE_VIOLATION（AI 的 shapeId/paragraph 定位本身正确）。

**根因**：`presentation.js` 的 assertScope 在 scope 带选中文本（entry.text 非空）时只放行 `set_shape_text`（且要求选中=全文），`set_shape_text_format` 被无条件拒绝——部分文本选中实际是只读范围。word（plugin.js scopedBatch）是字符区间制（`within()` 校验区间包含），所以 word 改字号能成功。插件本身已具备 PPT 字符级格式能力（`textRange.exactText`/`start,end` + `applyCharacterFormat(range)`），只是 scope 校验没跟上。

**修复（均已发布 dev Tomcat 8100 并重启）**：
1. `static/sdkjs-plugins/docsys-ai/presentation.js`：assertScope 新增 `set_shape_text_format` 分支——新增 `formatCoverage()` 计算操作生效区间（textRange 段内字符区间 / paragraph 整段 / 缺省全文，坐标与 objectText 的 \n 拼接一致），三级区间：`textBox` 字段→整形状、paragraphFields+alignment+list→整段、其余→字符区间；区间完全落在选中文本内才放行。`locateTextRange` 的 INVALID_TEXT_RANGE/AMBIGUOUS_TEXT_RANGE 校验顺带生效。
2. `OfficeToolFactory.officeFailure`：补 7 个选区错误码文案（SCOPE_VIOLATION/TARGET_EXPIRED/UNSUPPORTED_TARGET/MULTIPLE_TEXT_EDITS/UNSUPPORTED_OPERATION/UNSUPPORTED_CONTENT/INVALID_SCOPE），AI 撞墙时能拿到"用 textRange.exactText 缩小范围"的指引而不是通用文案。
3. `OfficeTaskScope.prompt()`：补部分选中指引——preview 是文字片段时格式修改用 textRange.exactText 引用 preview 内同段落片段，越界被拒不整段重写。
4. 删除 `office-editor/sdkjs-plugins/docsys-ai/` 遗留副本（office-editor 仓库 5 文件显示 D，**待用户在 office-editor 仓库提交**）。运行时唯一路径是 `static/sdkjs-plugins/docsys-ai/`（OfficeWorker.java:285 + OfficeAgentPanel.js:4 均从此加载，dev.py:155 部署时会删旧位置）。注意 `office-editor/sdkjs-plugins/v1/plugins.js` 基座仍被 static 副本的 index.html 引用，不可删。

**验证**：node --check 通过；TestOfficeToolFactory 691/0、TestOfficeTaskScope 10/0 无回归；部署副本 presentation.js 已含 formatCoverage，Tomcat 8100 健康。

## 追加：Word 选区两行失败 + 表格不支持（2026-12-06 深夜，行问题已修复验证）

**问题 1（已修复）**：Word 选"两行"必现"暂不支持这种选区"，一行/三行正常。
- **根因**（浏览器实机复现定位）：拖选/Shift+↓ 越过折行段落的第二行末尾时，SDK 把选区终点锚在**段落标记 run 的"标记之后"位置**（锚路径 `[段, 标记runIdx, aa.length]`）。`plugin.js` 的 `plainRuns()` 只为文本项生成偏移（`if (!mark) offsets.push(...)`），标记后位置无偏移条目 → `offset()` 查 `run.offsets[last.nd]` 得 undefined → 误判 UNSUPPORTED_SELECTION。用户"1 行/3 行可以"的原因：第 2 段恰折行成两个显示行，选两行终点必落段末标记；一行/三行的终点落在段中间/下段开头，不经过标记位。
- **修复**：`plugin.js` plainRuns 的 runs.push 处，标记 run 额外 concat 一个终位偏移（value.length），"标记之后"锚点解析为段落文本末尾。
- **验证**（浏览器自动化，用户 Eclipse 实例 8100）：复现序列（Shift+End → Shift+↓×4）修复前 "+para2 end" 步 UNSUPPORTED_SELECTION，修复后捕获"正文 · 2 个段落"（0:0-28,1:0-76）✓；鼠标拖选两行/三行/单列表行全部通过 ✓。
- **部署**：工作区 WebRoot ✓、用户 Eclipse wtpwebapps ✓（HTTP 验证返回新代码）、dev Tomcat 文件副本 ✓（PublishDev 纯拷贝，未碰进程）。

**问题 2（待设计，未实施）**：Word 表格选区不支持——单元格内文字拖选和多单元格拖选均 UNSUPPORTED_SELECTION。**这是设计性不支持**：`selectedRange()` 的锚点路径解析只认正文段落（路径长度 3 + `GetClassType()==='paragraph'`），表格单元格段落嵌套在 table/row/cell 结构里；exec 侧 `scopedBatch` 也只接受 `section:'body', object:'paragraph'`，表格操作走 `cellParagraphId`/`tableRange`。支持需要：捕获端解析表格路径生成 cellParagraphId 锚点 + scopedBatch 放行对应表格操作（含范围校验），属功能开发，需与用户确认方案。

**测试方法备忘**：浏览器自动化（IAB）+ Admin/Admin 登录 8100，双击 test.docx 打开编辑器；用 `docsysAI.selection('word')` 查询捕获结果（与面板 watchSelection 同路径）；键盘选择（click+Shift+End/↓）抗视图滚动干扰；注意编辑器 iframe 嵌套（project.html → 预览 iframe → 编辑器 iframe → 插件 iframe）。

## 待验证

- [ ] office_read + office_edit 正常流程（字体大小修改）
- [ ] 修改颜色
- [ ] PPT 选中部分文字改颜色：选中=整段时 AI 发 paragraph 应通过；部分选中时 AI 应发 textRange.exactText（提示词已教）
- [ ] 撤销（回滚 changesIndex 后编辑器实时回退）
- [ ] 多用户协同编辑 + AI 撤销

## 关键文件

| 文件 | 改动 |
|---|---|
| `src/com/DocSystem/agent/controller/OfficeDocumentController.java` | revertChanges 简化（去 lockOfficeEdit）|
| `src/com/DocSystem/agent/tool/OfficeToolFactory.java` | 加回失败诊断日志 |
| `WebRoot/web/static/office-editor/sdkjs/{cell,slide,word}/` | 同事补丁+用户修复（未提交待确认）|
| `WebRoot/WEB-INF/lib/` | +playwright/driver/driver-bundle/gson 四 jar、-gson-2.3.1（Playwright for Java 迁移）|

## ⚠️ 部署注意

- `WebRoot/WEB-INF/lib` 在 .gitignore 里（jar 走 DocSys-Libs 分发管道），新 jar 需放入分发管道
- `PublishDev.bat` 的 /XD 排除 bug：fonts 目录用源侧路径排除，源里无该目录 → /MIR 删掉目标侧 fonts。临时方案：publish 后手工从 Eclipse 运行空间拷回 fonts。根治：/XD 加目标侧绝对路径
- Eclipse 重启后 Project → Clean 确保新 class 生效

## 追加：office_edit 连续报「Office 连接已中断」（2026-12-12 已修复并验证）

**现象**（MxsDoc 实例 C:\MxsDoc，docsys.log）：14:06–14:08 对新建空 docx `测试报告模型.docx`（vid=5）连续 3 次 office_edit 失败，报「Office 连接已中断；未自动重试，请核对已执行修改」，同一秒伴随 AI 协同 websocket handleTransportError。office_read 全部成功。

**根因链**（四重证据闭环：docsys.log + access log + localhost.log 堆栈 + 磁盘）：
1. 新建 docx 在仓库磁盘上是 **0 字节**（内容只在协同会话 Editor.bin 里）；
2. office_edit 执行前 `rememberBefore()` → `POST /agent/office/round-version?action=before`，`captureRoundPosition` 里 `Files.write(temporary/snapshot.xxx, repositoryBytes(...))` 读磁盘文件，而 `FileUtil.readBufferFromFile` 对 `fileSize<=0` 返回 null → `IOException: Office file could not be read` → **HTTP 500**（access log 两次 500 与两次失败秒级吻合）；
3. `OfficeCoEditService.execute` 的 `catch(IOException)` 把这个**编辑尚未派发**的异常包装成「连接已中断」并 `stopWorkers()` 强杀 worker → worker 退出时 focus+Ctrl+S+关浏览器 → 服务端看到 websocket 异常断开（**是结果不是原因**）；
4. turn=8 的 16ms 快速失败是 worker 刚被关闭的连带反应。

**撤销逻辑确认**：现行撤销是语义反向编辑（33eb4f712）：undoBatches 取自每次 exec 回执（`OfficeUndoRecords.capture`），`undoRound` 仅回放 batches，不消费任何文件快照。round-version "before" 残存价值仅为 finishRound 的 changed/duringEdits 基线；而那次 `Files.write` 本身是**死代码**——写进临时目录，请求 `finally cleanSnapshot(temporary)` 立即删除，无任何读取方（引用式快照改造 c82297212/33eb4f712 后的遗留）。

**修复**（`OfficeDocumentController.java`，devInt 未提交）：
- 删除 `captureRoundPosition` 中 before 分支的 `Files.write(... repositoryBytes ...)`；
- 删除随之无引用的 `repositoryBytes()` 方法。

**验证**（dev Tomcat，遵循《本地开发Tomcat部署与启动指南》）：
- 复现：修复前对 0 字节注册文档 POST round-version before → `500 Office file could not be read`（与生产堆栈逐行一致）；
- 修复后：同请求 → 200，返回 position+reference（空文件 SHA-256 `e3b0c442…` 基线正确）；action=after 带 start → 200 changed=false；16KB 真实 docx before → 200；
- 守护测试全绿：TestOfficeDocumentController 322 / TestOfficeCoEditLifecycle 176 / TestOfficeUndoRecords 17 / TestOfficeToolFactory 691（AgentTestLauncher 方式）。

**环境备注**：
- `WebRoot/WEB-INF/lib/mxsdoc.jar`（21MB 混淆包，与 websocket 源码类重复映射，Spring Ambiguous mapping 致 Context 启动失败）已从工作区和 dev 部署副本删除——websocket 源码齐全时不需要它；
- 生产实例 C:\MxsDoc 仍是旧代码，需随下次发布带上本修复；
- 遗留建议（**已实施**，见下节）：`OfficeCoEditService.execute` 对 rememberBefore 阶段（编辑未派发）的失败应报真实原因（如 OFFICE_ROUND_TRACK_FAILED）且不必杀 worker，避免再出现「连接已中断，请核对已执行修改」误导。
- dev 仓库 11（搜索测试仓库）残留一个测试文档 `AI撤销测试-空文档.docx`（已调 deleteDoc，rdata 尚有一份）。

## 追加：rememberBefore 失败改为 OFFICE_ROUND_TRACK_FAILED 且保留 worker（2026-12-12 用户已同意，已实施验证）

**变更**（devInt 未提交，共 4 个文件）：
1. `OfficeCoEditService.execute`：`rememberBefore` 单独 try/catch——失败时 `checkCancellation` 后返回 `failure("OFFICE_ROUND_TRACK_FAILED", "记录撤销基线失败，本次未执行任何修改：" + boundedReason(cause))`，**不 stopWorkers**（Cancellation/Security 仍走原传播路径，语义不变）；`boundedReason` 输出单行、200 字符截断的原因。
2. `OfficeToolFactory.editResult`：`OFFICE_ROUND_TRACK_FAILED && data==null` 并入 `rejectedBeforeEdit`（回执 status=failed/skipped、outcome=NO_EFFECT、不计 uncertain write）；`next` 提示对齐（不再追加“文档恢复可读取后…”）。
3. `OfficeToolFactory.officeFailure`：新增该码指引——“编辑未派发、文件没有改动，可直接重试；若持续失败先让用户在编辑器保存一次”。
4. `TestOfficeCoEditLifecycle` 新增 `testRoundTrackFailureKeepsWorker`：断言错误码、message 带根因、worker 存活（eof/kill=0）、未派发 exec、恢复后同一 worker 重试成功。

**验证**：守护测试 181（+5）/ 322 / 691 / 17 全绿；发布 dev Tomcat 重启后 0 字节 docx round-version before 仍 200（修复一无回归）。

**环境**：build-test 下 AgentTestLauncher 与 tomcat-servlet-api.jar 曾被外部清理，已重建（工作卡记录的运行方式仍有效）；dev 仓库 11 另有一个测试空文档 `AI撤销测试-空文档2.docx`。
