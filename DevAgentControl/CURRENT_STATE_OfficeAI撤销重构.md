# Office AI 撤销重构（逆操作回放）

> 创建：2026-12-08。前因：`CURRENT_STATE_Word表格选区支持.md` 末尾记录的"撤销AI本轮修改"事故（整页刷新 + errorCode=-100）。
> 状态：**M1-M4 全部完成；真实任务 E2E 通过（2026-12-08 07:2x-07:35，用户本人亦实时试用成功）。一个显示级修补（CONFLICT 明细透传）已编译部署、待下次重启 dev Tomcat 生效**。

## 用户裁定（2026-12-08）

1. **本轮仅 Word（DOCX）**；轮次含 XLSX/PPTX 文件 → 该文件报告"暂不支持撤销"，Word 部分照常。Excel/PPT 后续单独开轮（`spreadsheet.js` 已有 cell/dimension 前后值记录可复用）。
2. **结构操作尽量部分撤销**：能对偶的撤（建表↔删表、插行↔删行等），不能的列为"未撤销项"如实报告，不禁用整轮按钮。
3. **冲突处理**：撤销时发现某位置在 AI 改过之后又被用户改过 → 默认整轮拒绝并列出位置；确认（force）后跳过冲突位置、恢复其余并在结果报告。
4. **旧"回滚 changesIndex"代码全部删除**（方案B 主体、retireEditors、preflightRestore、编辑器 key 失效机制、editor-current 前端轮询重载、restoreFile/saveRoundBytes 死代码）。

## 方案（已批准）

AI 每次 exec 已对文档做前后快照（`plugin.js` 的 `snapshot()/changeObservation()`：每段完整旧文本、逐 run 旧格式、表格逐格内容与网格）。在同一 diff 点产出**机器级撤销记录**（不截断、带改后状态锚点），随 `officeRoundVersions` 轮次记录持久化；点"撤销"时 AI 以协同参与者身份重新加入会话，按 exec 批次倒序回放：逐位置校验"当前文本 == 当时改后文本"（探测用户事后修改），通过则恢复 before 值。用户编辑器实时看到逆操作，无刷新、无 key 失效。

### 撤销记录格式（word，随 exec 回复携带 `undo` 字段）

- **restores**（位置级）：段落文字/字符格式/段落格式变化 → `{anchor(改后状态锚点), afterText, beforeText, beforeRuns, beforeProperties, locationKey}`；批内新增段落 → 删除记录；批内删除段落 → 重插记录（相邻锚 + position + 文本/样式/格式，原段含图片/链接时降级纯文本并报告）。正文与表格单元格段落同构（单元格锚 `tableIdentity+cells路径+index`）。
- **inverses**（结构对偶，apply 时从回执记录，撤销时构造普通 op 走现有 apply 校验）：insert_table→delete_table、insert_table_row/column→delete_table_row/column、insert_image→delete_image、insert_word_shape→delete_word_shape、add_comment→delete_comment、delete_table→insert_table（before 文字矩阵重建，报告保真降级）、merge/split→对偶（before 网格可推导则撤，否则未撤销项）、值还原类 set_table_column_widths/set_table_format/set_table_cell_format。
- **blockers**（只报告不阻断）：delete_image/shape/comment、页面/节/水印/页眉页脚、样式、目录、引用/控件/修订等。
- **locationKey**：同一轮次内 worker 编辑器不换（120s 空闲才回收），段落原生 id 在轮内稳定，用它做跨批次位置分组；锚点解析仍走跨 epoch 指纹机制（撤销在**新**编辑器实例里执行）。
- 回放顺序：批次倒序；批内先 restores（文字/格式/删新增）后 inverses 与重插（锚点按 before 状态定位）。跨批次自洽：批 Bk 的锚点采集自 Bk 改后状态 = 撤销 Bk 时刻的文档状态。

## 里程碑

- **M1 插件（进行中，2026-12-08 凌晨）**：exec 收尾构建 undo 载荷 + 新 `undo` action 已实现并部署 dev；`node --check` 通过；同编辑器 E2E（专用副本 `D:/test/撤销测试.docx`，repo 5 docId 101825390951）已验证：
  - **通过**：段落文字恢复（单批/多批次链，restored 计数正确）；字符格式恢复（italic 撤销）；表格单元格文字恢复（含 label"表格 · 第 r 行第 c 格"与 cells 路径）；冲突路径（用户改过 → UNDO_CONFLICT 拒绝 + 位置明细，force 后跳过该位置恢复其余）；段落删除→重插、段落插入→删除（数量/内容复原）；blocker 上报（set_list → "列表格式"）；失败批次仍返回结构完好的 undo 载荷。
  - **E2E 中发现并修复的缺陷（8 个）**：① `buildWordUndo` 漏 `var before`（ReferenceError）；② 顶层快照是收据形状（段落属性在 `.properties`、表格 `rows` 是行数）→ 加 `paragraphShape/tableShape` 适配 + 按 fragment id 配对；③ 签名步行器对纯格式变化不开窗 → 改为自写按 id 对齐全量对比（`walkAligned/emitPair/windowPatch`）；④ `undoRunFormat` 未剔 null（color:null 会让恢复时报 INVALID_COLOR）；⑤ `compareCell` 新增检测把已配对段落又当新增（补 `paired` 集合）；⑥ 顶层单元格记录 `cells` 路径漏 `{row,col}`（锚点无法解析、label 空）；⑦ `restoreParagraphFormat` keep* 循环方法名取错下标；⑧ `runUndoOp` 把 `target.locate(op)` 当 target 传给 apply（正确：先 locate 得 op 再 apply(op, target)）——导致 delete_table 反操作必炸，已修待复测。
  - **待测**：deleteTable 反操作复测（runUndoOp 修复后）；insert_table_row→deleteRow（注意 op 需带表指纹 expected）；跨编辑器（关编辑器重开后用旧 payload 撤销）；清理 `failed()` 里的临时调试堆栈。
- M2 Java 记录与存储（**完成** 2026-12-08）：`OfficeUndoRecords.java`（capture/append 512KB 上限/fileSummary）+ `TestOfficeUndoRecords` 13/0；execute() L308-311 截获 `data.undo` → rememberUndo → 轮次文件条目 `undoBatches`；finishRound 保留；undoRounds 每项带 `undoFiles` 摘要（name/undoable/reason/batches）。
- M3 Worker/服务/删旧（**完成** 2026-12-08）：OfficeWorker 白名单 + 参数校验（batches 1-200、documentType=word、码 UNDO_CONFLICT/UNSUPPORTED_ACTION）；`OfficeCoEditService.undoRound(username, chat, runId, force, client)`（acquireUndoWorker 内联镜像 execute() 的获取段：getOfficeAccess→票据→open→call("undo", batches倒序)→call("flush")→stopWorkers 触发保存；UNDO_CONFLICT→CONFLICT 信封 data.conflicts=[{label}]；无 undoable 文件→UNDO_NO_RECORD；flush 失败→RESTORE_NOT_VERIFIED）；AgentController POST undo 改接 undoRound（getSessionClient(JSESSIONID) per-session DocSysClient；ALREADY_RESTORED/UNDO_UNKNOWN/markOfficeRoundUndone/审计 office_undo/RESTORE_NOT_VERIFIED→unknown 全部沿用）；**删旧完成**：OfficeDocumentController 的 restoreRound/revertChanges/lockRoundFile/preflightRestore/readSessionSave/restoreFile/saveRoundBytes/retireEditors//editor-current 端点、RoundFile{locked,saved,previousKey,currentBytes,restoreBytes} 字段；RestoreAwareOfficeSocket 的 LIFECYCLE/RETIRED_KEYS/retire/isRetired/auth 覆盖（updateDoc 收据/fileVersion/setOfficeEditorData 保留）；OfficeEditor.js editor-current 轮询块；AgentController officeDocuments 注入。
- M4 前端+部署（**前端与部署完成** 2026-12-08，待重启+E2E）：index.html `buildOfficeUndoFooterHtml`（ready 但无 undoable 文件 → 禁用+"本轮无法撤销"+原因提示；状态消息 white-space:pre-line 支持多行明细）；`undoOfficeRound`（CONFLICT 新格式 conflicts=[{label}] → confirm"跳过这些位置并撤销其余"；成功消息拼 skipped/blockers/unsupported 逐行明细）；E2E 全量待重启后执行。
- **守护测试（全部通过，2026-12-08）**：TestOfficeUndoRecords 13/0；TestOfficeDocumentController 322 checks（剥离方案B用例、更新为引用式快照+undoBatches 断言）；TestOfficeToolFactory 691/0；TestOfficeTaskScope 17/0；TestOfficeCoEditLifecycle 173 checks（round 记录用例改为引用+undoBatches 模型）。**测试运行方式（Windows）**：`scripts/test_agent.py` 内嵌的 AgentTestLauncher（自定义 URLClassLoader 兜底 `getResource("/")` + StaticWebApplicationContext）——本地复现：提取 L31-80 存 `build-test/AgentTestLauncher.java` 编译，再 `java -Dcatalina.base=D:/Dev/DocSys/build-test -cp "build-test;WebRoot/WEB-INF/classes;<逐个列出lib jar>;build-test/tomcat-servlet-api.jar" AgentTestLauncher <测试类> D:/Dev/DocSys/WebRoot`（注意：`lib/*` 通配符不展开进 launcher 的 java.class.path、Git Bash 会改写 C:/ 路径 → servlet-api 拷到相对路径、servlet-api-3.0-alpha-1.jar 缺 SessionCookieConfig 需用 Tomcat 的）。Windows 无符号链接特权 → 两处用例已加 [SKIP] 降级（TestOfficeDocumentController symlink 拒绝、TestOfficeCoEditLifecycle 截图保留 symlink）；java.exe 后缀差异已适配。
- **部署（完成）**：classes（含全部内部类，经全量比对同步）+ web/agent/index.html + web/js/OfficeEditor.js + plugin.js 已拷贝到 `C:/TomcatForDocSysDev/docsys/tomcat/webapps/DocSystem`，cmp 一致。dev Tomcat 已重启 3 次（最后一次加载完整类集，正常运行）。CONFLICT 明细透传修补已部署、**待下次重启生效**。
- **E2E（真实 AI 任务，2026-12-08 通过）**：在 dev（重启后）用 deepseek-v4-flash 跑真任务验证——
  - **同编辑器实时回退**：AI 改第一段文字+加粗"懂得都懂"（1 个 exec 批次）→ 点"撤销 AI 本轮修改"→ 编辑器内实时回退（首段复原、bold 复原），**无整页刷新、无 -100**，消息"已撤销 AI 本轮修改：恢复 2 处"，按钮变"已撤销"（disabled），工具步骤标"已撤销"，AI 回复追加"用户已撤销本轮 Office 修改。后续只处理其余任务，不得恢复已撤销内容"（防续跑恢复）。
  - **冲突-拒绝**：AI 改后用插件 exec 模拟用户再改同段 → 点撤销 → CONFLICT 确认框 → 拒绝 → 文档未动、按钮仍可用。
  - **冲突-force**：确认 → 冲突位置跳过（保留用户文字），消息"恢复 0 处，跳过 1 处"+逐项明细"跳过：正文 · 第 1 个内容块（段落）（该处在 AI 修改后又被编辑或无法再定位）"。
  - **跨编辑器**：AI 改后关编辑器标签重开 → 撤销成功"恢复 1 处"（AFTER 锚点跨 epoch 松散解析有效；07:34:34 这次撤销实际是用户本人点的）。
  - **用户实时试用**：07:34 用户自己选中"懂得都懂"发"帮我把字体改大一点"→ AI 设 14pt → 用户点撤销"恢复 1 处"。选区上下文（表格选区会话的 D1 功能）同场可用。
  - **flush/保存**：关编辑器后磁盘 `D:/test/撤销测试2.docx` 内容与协同状态一致（含当时的 CROSS 修改），saveDoc 正常。
  - **权限模式注意**：标准模式下 office_edit 首次要"批准执行"确认（批准文件级后本会话不再问）——E2E 脚本要处理 confirm 卡片。
- **E2E 中发现并修复（2 个部署类问题 + 1 个显示缺陷）**：
  - ① 首次部署漏拷**内部类**（AgentController$ExecuteRequest 等 12 个、OfficeCoEditService$1/$Acquired、OfficeDocumentController$ 内部类、OfficeToolFactory$EditOutcome）→ 新旧类混载，**任何 AI 任务都 NoSuchMethodError**（工具注册/请求解析路径）。修复：全量比对 workspace 与 dev 的 class 差异（39 个）并同步。**教训：部署 javac 产物必须连内部类一起（`find -name "*.class"` 全量比对），不能只拷主类**。
  - ② dev 里 OfficeToolFactory/OfficeTaskScope 早有版本错配（表格选区会话的产物未成对部署），随①一并同步。
  - ③ CONFLICT 确认框位置明细为空：插件把明细放 `UNDO_CONFLICT\n明细` 第二行，worker `reported()` 提取为 guidance，但 `decorateFailure` 只对 EDITOR_NOT_READY 回填 message → 明细丢失。已修（OfficeWorker.decorateFailure 对 UNDO_CONFLICT 也回填；OfficeCoEditService detail 提取兼容单行），**已编译部署、待下次重启 dev Tomcat 生效**（当前线上冲突功能正常，仅确认框少明细文字）。
- **遗留观察（非缺陷）**：旧缓存页面的 OfficeEditor.js 仍每 2.5s POST /agent/office/editor-current（已删的端点）→ 404 噪音，用户刷新旧标签页后消失。

### 测试方法备忘（M1 新增）

- 专用副本 `撤销测试.docx`；编辑 `plugin.js` 后**换新标签页重开**（带着活动编辑器会话 goto/reload 会把渲染进程卡死——两次翻车实证）；开编辑器：`project.html?vid=5`（不带 doc=）→ 双击列表行一次（带 doc= 只进预览）。
- 插件 iframe 在编辑器 iframe 内层（递归 `findPlugin` 才能找到）；直接 `pluginWin.docsysAI.command({action:'exec'|'undo', ...})` 驱动；undo 回复 `{restored, skipped:[{label,reason}], blockers}`；冲突时 reject `UNDO_CONFLICT\n位置明细`。
- 测试标签页与用户标签页（同样 vid=5）按 tab id 区分；evaluate 有 ~32s 上限，重开+场景要拆步。

## 关键代码位置（探查结论，2026-12-07/08）

- plugin.js：`snapshot/changeObservation` ~L1763-1804；diff 走 `changes()` L2059 + `describePatch` L2134（`content` 为**改后**正文 → 锚点天然取改后状态）；exec 收尾 L3275-3329（before 快照 → apply 循环 → after 快照 → diff → `response.result.changes`）；表格观察 `tableContent`（逐格 elements[]）L406-419、`observeElement`（含 grid/rowIds/rowHeights/formatExpected）L421-431；apply 分发 L2806-3133；锁与 callCommand L3440-3510（word 非锁定 exec `isNoHistory=false`）；锚点 `resolveLocation/resolveCell` L1820-1870（跨 epoch 用 reopen+context/tableIdentity）。
- Java：截获点 `OfficeCoEditService.execute()` L307（worker.call 返回后；run/target/versions 全在手）；工具层 editResult 白名单会自动把 `undo` 字段挡在模型视野外；worker 复用/票据/锁在 execute() L160-293；`undoRounds/roundToRestore/markRoundRestored` L465-493；versions 存 DB 会话元数据（`sessions.putMetaJson(chat,"officeRoundVersions",…)`），`versionDirectory` 是无写入的遗留路径；AgentController 端点 L1047-1097（GET 列表 / POST undo?force，whileIdle 串行，审计 office_undo，markOfficeRoundUndone 防续跑恢复）。
- 待删：`OfficeDocumentController` restoreRound 方案B L301-313 / revertChanges L243-263 / retireEditors L493-506 / preflightRestore L413-456 / `/editor-current` L93-107 / RoundFile.previousKey；`RestoreAwareOfficeSocket` RETIRED_KEYS/retire/isRetired/auth 覆盖/LIFECYCLE（保留 updateDoc 收据等功能）；`OfficeEditor.js` L355-380 editor-current 轮询；restoreFile/saveRoundBytes L470-491。

## 压测问题记录（2026-12-08 10:44 旅游小镇论文字号任务）

**现象**：用户对《旅游小镇…ConvertWithJava.docx》（2.25MB，带大量图片）做"各级标题改字号+正文五号"任务，样式定义修改成功（Heading 1-6 = 26/22/16/14/10.5/10.5），随后文件状态报 INVALID、office_edit 持续报错。

**结论：与本次撤销重构无关**，证据：
1. **撤销回放从未执行**——该会话全部轮次 status=ready、无一 undone、全部"本轮没有撤销记录"（本轮成功的 exec 只有样式定义修改，body 快照无差异 → 设计上不产 undo 记录）；applyWordUndo 从未运行。
2. **"INVALID"实为 Agent 侧工作集保护（INVALIDATED）**——写入回执未知后工具要求先只读核验；期间只读又失败 → 卡住。10:56 起读取恢复正常（核验成功），编辑器与协同会话本身健康。
3. **只读失败 = IMAGE_SOURCE_UNAVAILABLE（预存机制）**——`OfficeWorker.command()` 每条命令前枚举文档全部图片源并逐个 HTTP 拉取算哈希（imageKeys），任一失败整条命令报废。该论文图片多且为 ConvertWithJava 产物，10:44-10:46 拉取临时失败。代码在撤销改造前就存在（32f270642 已有）。
4. **set_text_format 报 UNSUPPORTED_CONTENT（预存护栏）**——目标段落含复杂内容/样式链接不一致（ConvertWithJava 的已知问题，plugin.js 有专门护栏与注释）。只发生在特定段落，AI 的"如实报告+建议桌面处理"符合设计。

**暴露的跟进项**：
- **A（撤销范围内缺口，用户确认 defer 2026-12-08："编辑成功了，但是显示 本轮无法撤销"，以后再修）**：样式定义类批次（set_style 等）不产生 undo 记录 → 整轮显示"本轮没有撤销记录"。应改为非 body 批次也产出 `{restores:[], inverses:[], blockers:[{label:'样式定义'}]}`，轮次显示"可撤（实际恢复 0 处+未撤销项报告）"。低优先级。
- **B（编辑链路预存问题，建议单独立卡）**：单张图片源拉取失败导致整条命令（含纯文本读）报废太脆；图片哈希应仅图片相关操作需要。
- **C**：正文旧 12pt 直接格式覆盖样式的段落（61/62/66/71/469…）被 UNSUPPORTED_CONTENT 拒绝——需查这些段落具体含什么复杂内容（目录域？图？），属于编辑能力问题非撤销问题。

- 极端交错的同批增删组合可能定位失败 → 按未撤销项报告，不中断其余。
- 撤销记录存 DB 会话元数据，设上限；超限该文件禁撤并说明（不能半记录半撤）。
- 撤销本身不可"重做"（status=undone → ALREADY_RESTORED，现状语义保留）。
- merge/split 对偶仅限 before 网格可推导的简单矩形。
- 本功能上线前产生的旧轮次没有 undoBatches → 报"本轮没有撤销记录"。

## 未提交改动（随进度更新）

- `WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js`（undo 载荷 + undo action）
- `src/com/DocSystem/agent/office/OfficeUndoRecords.java`（新增）、`TestOfficeUndoRecords.java`（新增）
- `src/com/DocSystem/agent/office/OfficeCoEditService.java`（截获/undoRounds 摘要/undoRound/acquireUndoWorker）
- `src/com/DocSystem/agent/browser/worker/OfficeWorker.java`（undo 白名单/参数/KNOWN 码）
- `src/com/DocSystem/agent/controller/AgentController.java`（undo 端点改接 undoRound）
- `src/com/DocSystem/agent/controller/OfficeDocumentController.java`（删方案B/死代码）
- `src/com/DocSystem/websocket/RestoreAwareOfficeSocket.java`（删 retire 机制）
- `src/com/DocSystem/agent/controller/TestOfficeDocumentController.java`、`src/com/DocSystem/agent/office/TestOfficeCoEditLifecycle.java`（用例随模型更新 + Windows 适配）
- `WebRoot/web/agent/index.html`、`WebRoot/web/js/OfficeEditor.js`（撤销消息/删轮询）
