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
