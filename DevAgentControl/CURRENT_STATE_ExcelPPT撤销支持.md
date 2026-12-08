# Excel/PPT 撤销支持（规划卡）

> 创建：2026-12-08。前因：Word 撤销重构（`CURRENT_STATE_OfficeAI撤销重构.md`，commit 33eb4f712）已交付并通过真实任务 E2E；用户压测后确认转入本任务（Word 侧遗留缺陷 defer，见 Word 卡「压测问题记录」跟进项 A——样式批次不产 undo 记录显示"本轮无法撤销"，以后再修）。
> 状态：**M0-M3 全部完成并 E2E 通过（2026-12-08 13:5x），清理版已部署 dev 并重启（守护测试 17/0 + 176 checks 复验）。✅ 用户验收通过（2026-12-08 15:2x：「撤销功能我测试过了没有问题」）。验证过程中衍生的两个选区缺陷（Gitee IL1B92 Excel 单格选区 / IL1B7L PPT 多行选区）已于同日修复并 E2E 通过（见下「选区缺陷修复」节），待用户复验。**

## 当前进展（2026-12-08）

- **M0 通用层：完成并 E2E 通过（2026-12-08 12:2x）**。用户关闭 Eclipse 后 docsys_restart（启动 43s，监听进程核实为 dev Tomcat JRE）。E2E：① Word 撤销全链路正常——deepseek-v4-flash 真任务改第一段→点撤销→「已撤销 AI 本轮修改：恢复 1 处」（新 OfficeWorker 校验链路无回归）；② xlsx 新文案生效——撤销测试Excel.xlsx（fixture_Merge.xlsx 专用副本，D:/test）A1 改值→轮次按钮「本轮无法撤销」+状态「本轮没有撤销记录」（M0 前为「暂只支持 Word 文件的撤销」）。CONFLICT 明细透传修补随本次重启一并生效。改动：
  - `OfficeUndoRecords.java`：capture() kind 白名单扩为 {word, spreadsheet, presentation}-undo-v1；fileSummary() 扩 .xlsx/.pptx 分支，不支持格式文案改「暂只支持 Word/Excel/PPT 文件的撤销」。
  - `OfficeWorker.java` :539：undo 门槛 word → word/cell/slide。
  - `TestOfficeUndoRecords`（17/0，新增 spreadsheet/presentation kind 接受 + 未知 kind 拒绝 + xlsx/pptx 可撤 + .txt 新文案）、`TestOfficeCoEditLifecycle`（176 checks，新增 testSpreadsheetUndoRecord：xlsx exec 回执 spreadsheet-undo-v1 落 undoBatches 且 fileSummary 可撤）。
  - 回归全绿：TestOfficeDocumentController 322、TestOfficeToolFactory 691/0、TestOfficeTaskScope 17/0。
  - 部署说明：javac -sourcepath 连带重编了 agent 129+common 144 个类（源未变、编译器差异），**只部署了真正改动的 2 个 class**（OfficeUndoRecords/OfficeWorker，均无内部类），dev 其余类不动（Word 轮已 E2E 过）；OfficeWorker 本次部署顺带带上 CONFLICT 明细透传修补。
  - 测试环境备忘：build-test/AgentTestLauncher 已重建（dev.py test 在 Windows 拒跑）；跑法 `java -Dcatalina.base=D:/Dev/DocSys/build-test -cp "build-test;WebRoot/WEB-INF/classes;build-test/tomcat-servlet-api.jar;<逐个lib jar>" AgentTestLauncher <FQCN> D:/Dev/DocSys/WebRoot`——**测试类必须传全限定名**（裸类名 ClassNotFoundException 踩过）。
- 开放问题裁定（探查后落定，随 M1/M2 实施验证）：① 批内定序=restores+inverses 合并为按 op 序倒排的单一时间线（Excel 地址随结构操作平移，不能像 Word 按类别先 restores 后 inverses）；② 公式联动=只校验/恢复被记录位置，依赖格靠重算，差异列「未撤销项」；③ PPT 形状身份=`shape.Ya`（ receipts/expecteds 已用的稳定内部 id）+ 锁通道 `Ib()`；④ payload 体积=沿用 512KB 禁撤语义，裁剪留优化项。

## M1 进展（2026-12-08 13:0x-13:3x，spreadsheet.js）

- **实现完成并部署 dev**（spreadsheet.js 五处改动 + WorkerLoop.java 修复）：
  - summarize 补 sheetId（撤销锚）；delete_sheet 分支补全表捕获（`sheetUndoCapture`，cells≤4096 阈值否则 blocker）；applyRangeEdit 格子补丁进 summaries（rangeEditOps 五个 op 全可撤）；exec 收尾 `buildSpreadsheetUndo(changes)` 挂 `response.result.undo`（无差异不挂，保持「本轮没有撤销记录」语义；strip effective 字段减半载荷）；dispatcher 新增 undo 分支（prepare→locked→apply，per-op seq 倒排单一时间线，冲突校验用 canonicalCellSignature/dimensionSignature，**忽略 mergedRange**——合并态由 merge/unmerge 对偶负责，避免 unmerge 后格子校验误报冲突）。
  - 跨 epoch：`undoResolveSheet` id 优先、名字唯一兜底（runtime sheet id 重开编辑器后再生，结构注释明说）。
- **E2E 实测通过（deepseek-v4-flash 真任务，专用副本 撤销测试Excel2.xlsx）**：
  - 基础组：A1 文字+B1 公式+C1 加粗一轮→撤销「恢复 3 处」，AI 读回确认全复原 ✓
  - 结构组（一轮六项混合）：插 2 行/删第 5 行/合并 A5:B6/新建表/B 列宽/行高→「恢复 6 处」，读回确认测试表已删、合并解除、宽高复原 ✓
  - **定序专项**：同批「删第 3 行后改平移后 A4」→撤销后 A1:A6=一~六精确复原（先恢复格子再重插行的倒序时间线实证正确，顺错则 A4 残留错位值）✓
  - 冲突组：插件 exec 模拟用户改 A1→CONFLICT 确认框**含明细「工作表「Sheet1」A1」**→拒绝（按钮仍可用）→force→A1 保留用户值、A2 恢复「二」✓
  - blocker：sort_range 轮→「恢复 0 处，1 项修改无法自动撤销。未自动撤销：排序」✓
- **顺带修复 Word 轮遗留（CONFLICT 明细透传真正的根因）**：Java Playwright 的 PlaywrightException.getMessage() 是 pretty-print `Error { message='…\n…' name=… stack=… }`——**字段内换行是转义的字面 `\n`，字段间才是真换行**。旧 `reported()` 按真换行 split，lines[1] 落到栈帧/空行。新 `playwrightReport()`：先定位 `message='` 字段、字面 `\n` 还原为真换行、`\'` 反转义，再按「首个 Error: 起、遇 at-栈帧行止」聚合明细。Word 轮 fix ③（decorateFailure 回填）从没真正生效过，本次一并修复。**注意原生 confirm 会冻结页面自动化**——测试须先 `window.confirm` 覆盖拦截。
- 待验证：跨编辑器（A3 已改，等 worker 回收后撤）；「首次点击撤销偶发失败重试即成功」观察项（12:3x 基础组第一次点击「撤销失败，请先核对文档」，第二次成功——疑 exec 收尾/编辑器切换窗口，待复现定位）。
- 观察项：撤销后立即读回会 ACTION_TIMEOUT（编辑器重开窗口），等 ~20s 重试即成功。

## M2 进展（2026-12-08 14:0x-14:4x，presentation.js）

- **实现+部署**：批循环 `collectUndoEntry`（按 change.kind 映射）→ `buildPresentationUndo`（presentation-undo-v1）→ dispatcher undo 分支（prepare→acquired→apply）。restores=文字（合成 set_shape_text）+均匀字符格式（合成 set_shape_text_format，仅 before 均匀字段；非均匀→blocker）+几何（合成 set_shape_geometry）；inverses=add_slide→删页、insert_*五 op→删形状；其余全部 blocker（动画/切换/母版/主题/图表/批注/表格网格等 40+ kind 映射表）。
- **E2E 已过**：基础组（文字-V2/斜体/下移 40 磅一轮→「恢复 3 处」，读回确认三处全复原）；M1 skipped 报告修复实证（旧缺陷载荷轮 force→「恢复 1 处，跳过 2 处」+逐项明细）。
- **踩坑两枚（已修）**：① format 条目漏 afterText → 冲突校验恒 false → 全员误冲突（confirm 冻结页面暴露）；② **新插入 slide/shape 的 Ya 是临时 id（如 "0_522"），协同 reconcile 后立即重铸为数字 id——Ya 锚对新增对象天然失效**（slides=[1369,1429,1458] want=0_522 铁证）。修复：插入逆操作改用位置锚（slideIndex/shapeIndex，exec 时记录，undo 时按索引定位；Ya 兜底保留）。
- 测试技巧：面板原生 confirm 会冻结 IAB 自动化——测试前必须 `window.confirm` 覆盖拦截（拒绝/force 两态）；按内容定位消息块内按钮时**祖先匹配会走到公共聊天容器**（所有轮次都含目标词）——改用「唯一 enabled 按钮即最新轮」或更独特的轮内文本。
- **M2 E2E 已过**（14:5x）：插入对偶复测（新增页+文本框→「恢复 2 处」，读回第 4 页已删）；冲突组（A2/B2 两轮改同形状→撤 A2→CONFLICT 明细「文本框 3 · 文字」→拒绝→force→「恢复 0 处，跳过 1 处」）；blocker（切换效果→「恢复 0 处，1 项修改无法自动撤销。未自动撤销：切换效果」）。注意 B2 首发撞 ACTION_TIMEOUT 窗口失败（已知观察项，重发成功）。
- 待测：跨编辑器（CROSS 任务已发，等回收后撤）。

## M2 收尾 + M3（2026-12-08 13:5x）

- **跨编辑器通过**：PPT CROSS 轮撤销「恢复 1 处」，读回文字复原（shapeId 1409 数字 id 对持久对象跨 epoch 稳定——与新增对象的临时 id 相反）。
- **M3 混合轮通过**：一个 runId 改 撤销测试2.docx（第一段→M3混合Word）+ 撤销测试Excel2.xlsx（A1→M3混合Excel）→ 撤销「恢复 2 处」→ 双文件读回全部复原（Word「用户手动改过的文字」/Excel「三」）——按文件循环回放正确。
- 全程无 -100、无整页刷新。
- 清理：WorkerLoop 临时文件日志调试已删（playwrightReport 修复本体保留），重编译部署重启，守护测试 17/0 + 176 checks 复验全绿。

## 选区缺陷修复（2026-12-08 16:3x，Gitee IL1B92 / IL1B7L）

用户验收撤销功能时发现两个选区缺陷，根因均已在代码+活编辑器实证，修复已部署 dev 并 E2E 通过：

- **Excel 单格选区（IL1B92）**：spreadsheet.js `readSelection()` 的 1×1 守卫把"单个选中格"（＝光标所在格）当作无选区拒绝——ONLYOFFICE 里单格选区本就是 `Hb.Fj.Lf` 的 1×1 区域，不存在更强的"已选中"状态。修复：删掉 1×1 全等守卫，只保留 `!areas || !areas.length` 判空（其余守卫不变）。
- **PPT 多行选区（IL1B7L）**：presentation.js `selection()` 用 `Api.asc_GetSelectedText()` 取选中文本，该 API 固定 `tn(true)`＝只取**当前段**——跨段选区（`Selection.ta !== sa`）直接 `return null` → `fail('NO_SELECTION')`（单行 ta===sa 正常，与用户现象吻合）。修复：新增 `selectedRangeText(controller)` 兜底——`controller.vj()` 拿文本选区目标后 `tn(false)` 走范围路径（非空才继续＝天然区分"无文字选区"），再按段 `aa[min..max].tn(false)` 取片段、滤空段、`\n` 连接（与 objectText 全文约定一致，textRange 坐标系不漂移）。
- **E2E（新标签页直驱 `docsysAI.selection(type)`，dev 新版插件）**：
  - PPT：三行全选 → `anchor.text = 选区A\n选区B\n选区C` ✓（修复前 NO_SELECTION）；部分跨行（尾部缩 3 字符）→ `选区A\n选区B\n选`（片段精确）✓；单行回归 → `选区A`（原路径保留）✓。
  - Excel：空白单格 B3 → `工作表「Sheet1」 B3 / B3：（空白）` ✓（修复前 NO_SELECTION）；带内容单格 → `A3：五` ✓；多格 A3:B4 回归 → 4 格预览 ✓。
  - `watchSelection` 是 asc_onSelectionEnd 等事件驱动（非轮询），放开单格后面板在选区结束时上报光标格，即所需行为，无刷屏风险。
- **测试技巧（追加）**：project.html 里可 `showOfficeInArtDialog({id, docId, vid, path, name, isZip:0})` 直接开 office 编辑 artDialog（**officeForArt.html 不能直开**——initForArtDialog 要从 `window.top.artDialogList['ArtDialog'+docid]` 取 docInfo，顶层直开取不到直接哑掉）；cua.double_click 进不了 PPT 文本编辑（只选形状），改用内部 API 选中形状（`slide.An`: `Xh()`+`yj(shape,0)`+`Nz/Gk/mf/vp`，即 locate 的同款序列）后按 ENTER 进文本编辑；坐标输入通道是 `tab.cua.click/double_click/keypress({keys})`，视觉估的格子坐标常有 1-2 行偏差，断言要用返回的 label 兜底。

## 遗留观察项（如实记录，未定性为缺陷）

1. **撤销首击偶发失败**：任务完成后 ~15s 内首次点撤销，偶现「撤销失败，请先核对文档」（M1 基础组一次），重试即成功。疑 exec 收尾/编辑器切换窗口；未复现定位。
2. **撤销后立即读回 ACTION_TIMEOUT**：编辑器重开窗口，等 ~20s 重试即成功（B2 轮首发失败同因）。
3. 两项都发生在"任务/撤销后立即操作"场景，后续可考虑加缓冲或重试。

## 未提交改动（2026-12-08 收尾时点）

- 主仓库 `src/com/DocSystem/agent/office/OfficeUndoRecords.java`（kind 白名单 + fileSummary 格式分支）
- 主仓库 `src/com/DocSystem/agent/browser/worker/OfficeWorker.java`（undo 门槛 word/cell/slide）
- 主仓库 `src/com/DocSystem/agent/browser/worker/WorkerLoop.java`（playwrightReport：Playwright pretty-print 转义 \n 还原 + 明细聚合——**顺带修复 Word 轮 CONFLICT 明细透传遗留**）
- 主仓库 `src/com/DocSystem/agent/office/TestOfficeUndoRecords.java`、`TestOfficeCoEditLifecycle.java`（守护测试扩展）
- 主仓库 `WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js`（spreadsheet-undo-v1 全量 + 单格选区修复 IL1B92）
- 主仓库 `WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js`（presentation-undo-v1 全量 + 多行选区修复 IL1B7L）
- `DevAgentControl/CURRENT_STATE_ExcelPPT撤销支持.md`（本卡）
- `build-test/`（AgentTestLauncher 手动测试环境，临时产物，不提交）
- 部署状态：以上 class+静态 js 均已同步 dev（cmp 一致），dev Tomcat 已重启运行清理版。
> 裁定沿袭（来自 Word 轮次，如无异议直接沿用）：① 结构操作尽量部分撤销，不能对偶的列为"未撤销项"如实报告；② 冲突默认整轮拒绝、确认后 force 跳过冲突位置恢复其余；③ 撤销记录随 exec 回复携带、`officeRoundVersions` 持久化、512KB/文件上限超限禁撤。

## 总体复用（Word 轮已建好的骨架，Excel/PPT 不需要重做）

- **Java 服务链完全通用**：`OfficeCoEditService.undoRound()` 按 `OfficeUndoRecords.fileSummary()` 过滤可撤文件 → 批次倒序 `call("undo", {batches, force})` → `call("flush")` → 停 worker 触发保存；UNDO_CONFLICT→CONFLICT 信封、UNDO_NO_RECORD、RESTORE_NOT_VERIFIED 语义与状态标记/审计均与文档类型无关。
- **回放自洽原理沿用**：每批锚点取自该批 AFTER 状态，批次倒序回放使锚点在各自撤销时刻精确有效；跨批次位置链（locationKey）、冲突=「当前状态 ≠ 当时改后状态」、force 跳过并在结果报告。
- **前端**（index.html undoFiles 摘要/按钮禁用原因/结果明细行/CONFLICT confirm→force）无需改动，消息文案由 `fileSummary` 按格式给出。
- **协议**：worker 侧 undo action 参数白名单（batches/force）与 KNOWN 码已就绪；只需放开 documentType 限制（见 M0）。

## 两边已具备的数据源（调研结论 2026-12-08）

### Excel（spreadsheet.js，3914 行）
- **单元格前后态**：`snapshot()`（L262）已产出机器级状态 `{sheet, address, content{formula,value,array}, style(直接格式), effective(生效格式), hyperlink, mergedRange}`；`cellPatches()`（L2929/L3868）对区域内逐格比较签名后产出 `{kind:'spreadsheet-cell-v1', before, after}` 补丁。
- **行高列宽**：`dimensionSnapshot()`（L869）+ `spreadsheet-dimension-v1` 补丁（L3845）。
- **结构行删除**：`spreadsheet-delete-rows-v1`（L3833）带 before 数据。
- **条件格式**：`{previous, next}` 规则补丁（L2868）。
- **关键复用点——expected 签名即冲突探测器**：`cellExpected/canonicalCellSignature/rangeSignature/structureExpected` 是 exec 前校验"目标是否符合预期"的同一套签名；撤销时把记录的 after 直接当 expected 用即可实现「当前==当时改后」校验（比 Word 的文本比对更严格且零新代码）。
- **锁**：exec 已有 `objectLocks/noteLock` 协同锁模式可仿。

### PPT（presentation.js，3312 行）
- **形状前后态**：批处理里每 op 前 `before = state(shape)`、后 `after = state(shape)` → `change = {kind:'presentation-text'|'presentation-geometry'|op.op, before, after}`（L3250-3256）；链接/图表/动画/字段走 `observed.*` 成对捕获（L1976-1998）。
- **expected 链**：`entry.base/updated`（expectedAfter 回执）同样是冲突探测素材。
- 结构 op（add/delete slide、shape、image 等）已有回执与位置信息。

## 实施方案

### M0 通用层（两种类型共用，~半天）
1. `OfficeUndoRecords.capture()`：kind 白名单 + `'spreadsheet-undo-v1'`/`'presentation-undo-v1'`（restores/inverses/blockers 三数组契约不变）。
2. `fileSummary()`：`.xlsx`→spreadsheet、`.pptx`→presentation 各自原因文案；未实现格式的 reason 改为"暂只支持 Word/Excel/PPT 的撤销"。
3. `OfficeWorker.command()` undo 分支：documentType 放开为该文件真实类型（word/cell/slide——与 worker 现有 documentType 命名一致），batches/force 校验不变。
4. 守护测试：OfficeUndoRecords 用例扩两 kind；fileSummary 扩格式分支。

### M1 Excel（spreadsheet-undo-v1）
- **restores**（位置级，锚=sheet 身份+地址，取 AFTER 态）：
  - 单元格内容/直接格式/超链接/合并 → before 值回写（`snapshot()` 的 before 已含全字段）；校验用 `cellExpected(after)`。
  - 行高/列宽/隐藏 → dimension before 回写（`applyDimension` 同源逻辑）。
- **inverses**（对偶）：
  - insert_sheet↔delete_sheet（按 before 观察重建：名字+逐格 state，简单表可行；复杂表降级报告）；
  - insert_rows/insert_columns↔delete（记录插入区间，倒序回放下地址平移自洽——锚点取 AFTER 态时地址即当时真实地址）；
  - delete_rows→重插（`spreadsheet-delete-rows-v1` 已带行数据，按行内容+格式重建）；
  - merge_cells↔unmerge（mergedRange 已记录）/unmerge↔re-merge；
  - rename_sheet/设 tab 色等标量属性 → before 回写。
- **blockers（首批，只报告）**：sort_range（顺序重排不可逆推）、replace_matches 结构副作用、图表增删与系列/坐标轴改、数据验证、条件格式、透视表、自动筛选、定义名、批注增删、行/列隐藏成组、工作表保护。
- 撤销 action 放 spreadsheet.js 自身 dispatcher（新增 `request.action === 'undo'` 分支，批内顺序与锁沿用 Word 插件的 undoPrepare/applyWordUndo 模式：链校验→锁收集→冲突→fail('UNDO_CONFLICT\n明细')→回放→{restored, skipped, blockers}）。

### M2 PPT（presentation-undo-v1）
- **restores**：形状文本（presentation-text 的 before.text + 格式字段）、几何位置尺寸（presentation-geometry 的 before{x,y,width,height}）；锚=slide 身份+shape 身份（跨 epoch 用 shape 指纹/context，仿 Word 锚点松散解析）；校验用记录的 expectedAfter。
- **inverses**：add_slide↔delete_slide（记录 slideIndex+slideId）、add_shape/add_textbox/insert_image/insert_table↔delete（回执带 shape 引用）、表格插行/列↔delete（仿 Word 表格对偶）。
- **blockers（首批）**：主题/母版/版式修改（editMaster 路径）、动画、切换、图表数据与类型深改、SmartArt、批注、replace_matches。
- 撤销 action 放 presentation.js dispatcher，结构同上。

### M3 前端文案 + E2E
- 无代码改动预期；E2E 清单（每类型）：单格文字/公式/格式撤销、行高列宽撤销、插行删行对偶、合并对偶、建表/删表对偶、冲突（AI 改后用户再改同格→CONFLICT→拒绝/force）、blocker 报告、跨编辑器（关开后再撤）、多批次轮次、与 Word 文件混合轮次（Word 撤销+Excel 报告"暂不支持"→ M0 后 Excel 也撤）、无刷新无 -100。

## 风险与开放问题（实施前需裁定/验证）

1. **Excel 地址平移**：行/列增删使后续批次锚点地址整体平移——批次倒序回放理论上自洽（Word 已验证同原理），但同批内「先 restore 后 inverse」的顺序需按 Excel 特性重推（如批内先删行后改格：撤销时应先恢复格子再重插行？——实施时用专项用例定序并写入卡）。
2. **公式引用联动**：恢复某格公式值后，依赖它的格子重算结果可能与 before 观察不一致 → 只比对被记录位置，联动差异如实列为"未撤销项"或依赖重算幂等性（需实验）。
3. **PPT 形状身份跨 epoch**：Word 用段落 id/表格 selectionIdentity；PPT 需找等价稳定标识（shape 内部 id 优先，否则文本指纹），实施前先探明 ONLYOFFICE PPT 模型的可用 id。
4. **payload 体积**：Excel 大范围 set_range_values 的 before/after 可能很大——512KB/文件上限会触发禁撤；可对超限批次只记录受影响格子摘要+直接禁撤（现状语义），或按需裁剪字段（如 effective 只在 style 无直接格式时记录）。
5. **mixed 轮次顺序**：一轮同时改 Word+Excel 时文件间无依赖（各自独立回放），现有按文件循环已正确，无需额外处理（验证用例覆盖即可）。

## 里程碑（建议）

- M0 通用层 + 守护测试：0.5 天
- M1 Excel restores+基础 inverses+E2E：2-3 天（blocker 清单随做随补）
- M2 PPT：2-3 天
- M3 混合轮次 E2E + 压测自测：0.5 天

## 关键代码位置（探查结论，2026-12-08）

- spreadsheet.js：snapshot L262、dimensionSnapshot L869、cellPatches L2929/L3868、delete-rows 补丁 L3833、dimension 补丁 L3845、条件格式补丁 L2868、exec 分发 L3742+、expected 校验 cellExpected/rangeSignature/structureExpected L269-300/3690 附近。
- presentation.js：批处理 before/after L2860-2890、change 产出 L3250-3256、observed.* 汇总 L1976-2034、editMaster 分支 L2879+。
- Java：OfficeUndoRecords.capture/fileSummary；OfficeWorker.command() undo 参数分支；undoRound 无需改动。
- Word 参照实现（全部可仿）：plugin.js `buildWordUndo/undoPrepare/applyWordUndo/runUndoOp/undoResolve*` 大块。
