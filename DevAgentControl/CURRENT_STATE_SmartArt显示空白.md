# CURRENT_STATE_SmartArt显示空白（缺陷卡）

> 状态：**方案 A 基础版已实现并全量验证通过（2026-12-21）：36/36 空白样例模型级全过 + 9/9 零影响逐字节 SAME + 视觉复看（PowerPoint 渲染 sdkjs 回写产物）+ 回归 verify_doc_pipeline -Fast 12 PASS/0 FAIL；已 PublishDev + 重启 dev Tomcat，待用户浏览器实测。office 仓库 2 文件未提交（待用户裁定）**
> 归属：~~疑 pptx→bin 转换链 SmartArt（diagram）处理移植缺口~~ → **上游渲染能力边界**（Java 链与 C++ x2t 产物行为一致）：前端 sdkjs 7.0.1 只展开 SmartArt 记录里的 drawing 静态子记录、无 data+layout 动态布局引擎；44 个样例里 36 个空白 / 8 个本就能显示
> 严重程度：**中**（文件可打开，SmartArt 区域显示空白）
> 姊妹卡：ActiveX 控件卡已阶段性验收归档（2026-12-21 用户裁定"先做成这样可以了"，文件已移入测试目录 `已修复/` 子目录；后续要继续 ActiveX 支持时从归档卡续做）

## 一句话

一批 **44 个**（原记 46，目录实数）SmartArt pptx（LibreOffice 测试集）在 MxsDoc 能打开但 **SmartArt 区域显示空白**；
侦察实锤 `smartart1.pptx` 是**裸 relIds 形态**（graphicFrame 直接近 `<dgm:relIds>` 四件套，
**无 drawing 备用部件、无 mc:AlternateContent**）——与春招简历案例（有 dsp:spTree 可展开的
AlternateContent 形态，走我们修好的 SpTree 链）不同，**首嫌 Java 链对裸 relIds 形态无处理**。

## 根因链（2026-12-21 实证，全部命令行）

1. **Java 链无移植缺口**：`GraphicFrame.fromXML3` 的 `relIds` 分支 → `SmartArt.Init`（只存 4 个 relId）→
   `SmartArt.toPPTY`（`OOXML/PPTX/Logic/SmartArt.java:599`）把 **record0=drawing(若有)+record1=data+record2=colors+record3=layout+record4=quickStyle**
   全写进 bin 的 graphicFrame type-8 记录。smartart1 的 bin 里能搜到 data1.xml 的 modelId GUID（`{9E51BB61-...}`）
   ——**数据模型在 bin 里，不是丢了**。
2. **C++ x2t 同款行为**（双参数 `x2t <pptx> Editor.bin <fontDir>`）：smartart1 85816B / accent-process 89454B /
   hierarchy3 67524B，与 Java（86743/90379/67577B）同量级，UTF-16LE 搜 SmartArt 文本结果**逐族一致**。
3. **前端 slide/sdk-all.js 7.0.1 没有 SmartArt 布局引擎**（全文搜 relIds/dgm:/smartart 均 0，只有占位符名字符串 "Diagram"）。
   GraalJS+sdkjs apply_changes（浏览器同款打开链，formatTo=129）回写 pptx 看模型存活：

   | 族 | 文件数 | sdkjs 模型存活 | 浏览器表现 |
   |---|---|---|---|
   | 无 drawing 部件（smartart1 等） | 23 | graphicFrame **整个丢弃**（slide 里 0 个 sp/grpSp） | 空白 |
   | 有 drawing 部件但 0 形状（accent-process 等） | 13 | 1 个**空 grpSp** | 空白 |
   | drawing 有真形状（hierarchy3 等） | 8 | 1 grpSp + 10 sp + 全部文本 | **正常显示** |

   → sdkjs **会**展开 SmartArt 记录里的 drawing 静态子记录（record0）成组形状，**不解析** data/layout 做动态布局。
4. **结论**：PowerPoint 保存 SmartArt 时总会写一份 `ppt/diagrams/drawingN.xml` 静态备用图；LibreOffice 导出的这批样例
   大多没有（或只写了空壳）→ OnlyOffice 同代际本就空白。与 ActiveX 卡同构（产品代际/能力边界，非移植错）。

### 分型细节（纠正卡上"有无 drawing × 有无 AlternateContent"的粗分法）

- **AlternateContent 与 SmartArt 无关**：仅 3 个文件有 mc:AlternateContent，内容都是 `p:transition`（幻灯片切换动画），dsp:spTree=0。
- **"有 drawing 部件"≠"有备用图"**：必须看 drawingN.xml 里 `dsp:sp` 数（accent-process 的 drawing1.xml 仅 436 字符空壳）。
- 44 个样例 graphicFrame 里**全部**是裸 `dgm:relIds`（无 dsp 形态）；春招简历那种 AlternateContent→dsp:spTree 是 **docx 链**
  （`CDrawingConverter.ConvertDiagram`），与 pptx 链（`PPTX::Logic::SmartArt`）是两条路。
- 布局算法（layoutN.xml 顶层 `<dgm:alg type>`，按文件计 44=13+9+11+6+4+1）：`lin`（横/竖线性）×13、`snake`（网格列表）×9、`composite`（复合）×11、
  `hierChild/hierRoot`（组织结构树）×6、`cycle`（环形）×4、`pyra`（金字塔）×1（含 8 个有备用图的；autoTxRot/font-size 各含 3 slide 3 图）。
- 数据模型易解析：`dgm:ptLst/dgm:pt`（无 type 的为内容节点，文本在 `dgm:t`）+ `dgm:cxnLst/dgm:cxn`（**无 type 的 cxn = 父→子**，
  `srcOrd`=兄弟序；`type="presOf"` 为呈现关联，可忽略）。

## 测试文件（44 个全套）

目录：`C:/DocSysReposes/1/data/rdata/Slide文件可以打开但内容显示不正确/`
`smartart1.pptx` + `smartart-{accent-process, autoTxRot, autofit-sync, background-drawingml-fallback,
background, bullet-list, center-cycle, chevron, children, cnt, composite-infer-right,
continuous-block-process, cycle-matrix, cycle, data-follow, dir, font-size,
hierarchy-turned-root, hierarchy3-two-parents, hprocess9-four-nodes,
increasing-arrows-margins, interopgrabbag, linear-rule-vert, linear-rule, maxdepth,
missing-bullet, multidirectional, org-chart, org-chart2, picture-strip, preserve,
pyramid-1child, recursion, relids-main-namespace, rightoleftblockdiagram, rotation, rotation2,
shared-shape-paragraphs, snake-rows, tdf134221, text, vertical-block-list, vertical-box-list}.pptx`

## 移交时的侦察事实与预判（smartart1.pptx）——已由上节实证定案，预判"疑 Java 缺口"**被推翻**

```
slide1.xml
 └─ <p:graphicFrame><a:graphicData uri=".../drawingml/2006/diagram">
       <dgm:relIds r:dm="rId2" r:lo="rId3" r:qs="rId4" r:cs="rId5"/>
diagram 部件：ppt/diagrams/{data1, layout1, quickStyle1, colors1}.xml   ← 无 drawing1.xml！
```

- SmartArt 渲染两条路：① **drawing 备用部件**（PowerPoint 存的静态形状树，sdkjs 直接展开成组形状）；
  ② **完整 diagram 布局引擎**（data+layout 动态布局）——**sdkjs 7.0.1 与 x2t 都没有②**。
- ~~春招简历案例"就是这种"~~ 纠正：春招简历走的是 **docx 链** `CDrawingConverter.ConvertDiagram`→`SpTree`
  （AlternateContent/dsp 形态），pptx 链是 `PPTX::Logic::SmartArt` 另一条路，二者不可类比。
- 分析路径 1-4 步（分型统计 → DiagTiming → x2t 交叉 → 定位处理点）**已全部走完**，结论见上"根因链"。

## 可行性验证（2026-12-21，**纯 scratch 原型，未动任何产品代码**）

原型做法：`tools/synth_drawing.py` 解析 `dataN.xml`（pt 内容节点 + 无 type 的 cxn 父子关系）→ 按顶层 `dgm:alg`
做**简化布局**（flat=横排/竖排/网格；树=按叶子数等分的整洁树）→ 生成 `dsp:spTree`（roundRect + accent1 + 文本）
写成 `ppt/diagrams/drawingN.xml` 旁挂在 dataN.xml 旁（**不需要 extLst/rels**，走 `SmartArt.FindDiagramDrawing` 文件名兜底）
→ 原样跑现有链。

- **首批 8 个代表 × 5 类顶层布局算法（snake/lin/hierChild/cycle/pyra）× 单/多 slide 全通**（composite 类见下条 36 全量）：
  pptx→bin ret=0（smartart1 86743→90024B）；sdkjs 回写（浏览器同款）= `grpSp=1` + `sp=N` + 文本全活
  （smartart1 a–e、org-chart2 9 节点两层树 A/B1/C1…、font-size 3 slide 各 1 图）——结构与 8 个"本就能显示"的文件**同构**。
- **C++ x2t 对同一合成文件同样捡到**（85816→89097B）→ 合成物是 OnlyOffice 自家认可的合法静态备用图，不是私有 hack。
- **36 个空白样例全量跑原型（`tools/run_all36.log`）：36/36 通过**——pptx→bin ret=0、sdkjs 回写 ret=0、每个 slide 都得到
  `grpSp=1 + sp=N` 且文本全活（含 composite 类 cycle-matrix 11 节点/autofit-sync 29 节点、autoTxRot 3 slide×16 节点、
  org-chart 多段落节点"Manager/Second para"）。
- **数据模型边角（原型未处理，方案 A 需覆盖）**：①仅 `smartart-picture-strip` 有 3 个带图片的节点（`a:blip`，图片 rel 在
  data 部件的 rels 里，合成时需映射）；②6 个文件 data 里有非空 `dgm:spPr`（节点自带覆盖格式，原型忽略、统一用主题色）；
  ③hprocess9 有多段落节点（原型已按 a:p 拆段，OK）。
- 坐标约定（实证自 hierarchy3 回写）：sdkjs 把 SmartArt 变 `p:grpSp`（xfrm=graphicFrame 的），子形状坐标相对
  graphicFrame 左上角、EMU、1:1 不缩放；`dsp:grpSpPr` 可留空。
- 踩坑：①原型漏写 `</a:p>` 闭合 → x2t 报 tag mismatch，Java 侧则表现为静默忽略整个 drawing（bin 一字节不变；
  未逐行核对是否有日志）——合成 XML 必须先过 well-formed 校验；②DiagTiming 路径拼错会 ret=-2147216560 无 bin（驱动脚本坑，非链路问题）。
- **打印/预览链（bin→PDF 8195→513）对这批文件本来就失败**：`TypeError: Cannot read property "Hva" from undefined`
  （合成前后同错，与 ActiveX 卡记录的是同一既有问题，与 SmartArt 无关）——另立卡处理，不在本卡范围。

现场：`office/test/tmp/smartart/`（`tools/`=classify/dump_gf/binsearch/synth_drawing/run_synth；`java_out/`=原版 Java bin；
`x2t_out/`=C++ 产物；`ac_out/`=原版 sdkjs 回写；`synth/<名>/`=合成文件+bin+rt 回写）

## 方案选项（待用户裁定）

| 方案 | 内容 | 效果 | 工作量/风险 |
|---|---|---|---|
| **A. Java 侧合成简化布局备用图**（ActiveX 卡同构先例） | `SmartArt.toPPTY` 里当 drawing 缺失/0 形状时，从 `CDiagramData`+graphicFrame xfrm 内存合成 `CDiagramDrawing` 写入 record0 | 36 个空白文件显示为**可编辑的组形状**（文字齐全、结构可辨：列表/流程/树/环）；有真备用图的文件与无 SmartArt 的文件**零影响**（只改原本会空白的那条路） | 中：新增 1 个布局类（~300-400 行）+ `SmartArt.toPPTY` 一处挂钩；保真度是"简化近似"（颜色/连接线/箭头/chevron 等看投入），**不会与 PowerPoint 逐像素一致** |
| **B. 不做，定性上游能力边界** | sdkjs/x2t 7.0.1 均不渲染无备用图的 SmartArt（一般认知：PowerPoint 自己保存的 SmartArt 都带 drawing 备用图、不受影响，受影响的只是 LibreOffice 等第三方导出不带备用图的文件——本 session 未用 PowerPoint 样本实证） | 空白保持 | 零 |
| **C. 完整 DrawingML 布局引擎移植** | 移植 `dgm:layoutDef` 的 choose/if/forEach + 全部 alg + constr/adjust | 与 PowerPoint 高保真 | 极大（数千行），不建议 |

A 的已知边界（先说清）：①编辑保存后 SmartArt 被 sdkjs 拍平成普通组形状（8 个本就能显示的文件今天就是这行为，上游限制）；
②`composite` 类（11 个文件里的 picture/cycle-matrix/venn 等）只能用通用网格/树近似；③bin→PDF 既有失败不随本修复变化。

## 实施记录（2026-12-21，用户裁定方案 A 基础版；v1→v3 三轮迭代后定版）

office 仓库 2 文件（未提交）：

| 文件 | 内容 |
|---|---|
| `OOXML/OOX/Diagram/CFallbackDrawing.java`（新建，~1400 行） | `synthesize(dataModel, layout, frameCx, frameCy)` → `SpTree`；`hasShapes(tree)`。放在 Diagram 包是因为 CPt/CCxn/CPropertySet 字段是包内可见。**入口收 CDiagramLayout 整体**（不只 CLayoutNode：类别还来自 layout 的 catLst）。流程：点（无 type 的内容节点；`pres` 点只取带 blip 且 presAssocID 关联到节点的作图片；**prSet@loCatId 在 doc 根点上，读类别要在过滤点类型之前**）→ 连接（无 type/parOf 的 cxn=父→子按 srcOrd 稳定排序，多父取首个，防环）→ 布局提示（顶层 `CAlg` type + linDir/flowDir；顶层非 lin/snake 时向里找 lin/snake；layout 的 `catLst` 并入类别）→ 分派布局：**环**（cycle 类别/算法，且无父子或放射结构或块列表；hub=唯一根+全叶子时居中）、**金字塔**（pyra 无父子）、**块列表**（两层根+叶子且非层级类：每根拆"标题带+项目符号正文"两个形状，PowerPoint 列表型画法）、**树**（层级类等，linDir fromT/fromB=横向树否则纵向）、**扁平**（列表/流程，snake 网格整齐化：落单退列、整除优先）→ 图片节点拆"上图(62%)+下说明(35%)" → dsp XML → `CXmlNode.FromXmlString` → `SpTree.Init`（与真备用图同一条解析路径） |
| `OOXML/PPTX/Logic/SmartArt.java` | `toPPTY`：drawing 为 null 或 `hasShapes` 为假时调新私有方法 `synthesizeFallbackDrawing`（取 data 模型 + `id_layout` 解析出的 CDiagramLayout + `parentAs(GraphicFrame).xfrm` 尺寸），成功则顶替 `pDiagramDrawing` 写 record0，**rels 指向 data 容器**（pres 点 blip 的 rel 在 data 的 rels 里）；失败 catch 住打 warn 返回 null 退回原行为（实证：v3 一次 NPE 时 bin 回到修复前大小，兜底生效）。data/colors/layout/quickStyle 记录照常写出 |

- 坐标约定沿用实证：子形状相对 graphicFrame 左上角、EMU、0..ext、`dsp:grpSpPr` 留空。
- 样式（基础版）：主题色底(accent1)白字白线 = 标题带/非叶子；浅底(lt1)黑字 accent1 线 = 叶子/正文/环上节点；节点带 pres 图片用 blipFill。正文条目带项目符号（Arial "•"）、左对齐顶对齐；标题带粗体居中。
- **字号自适应**（v3 重写度量）：字宽按字符类别估（千分之一 em：大写 680、小写 550、数字 560、i/l/t 等 340、m/w 800、M/W 900、CJK 1000），可用宽度整体留 6% 安全余量，粗体再收 5%；按词贪心换行估行数（西文按空格、CJK 逐字可断），行高 1.2em；从上限（显式 sz 或 44pt）向下试到最长词不折断且行数放得下（下限 7pt）。
- 编译：javac 1.8.0_162 `-g -encoding UTF-8`，只编这 2 个文件，输出 WebRoot/WEB-INF/classes，0 警告 0 错误。
- **迭代踩坑**：①`nullable_int/nullable_bool` 继承的是 `nullable_base<T>` 不是 `nullable<T>`（泛型辅助方法参数要写 `nullable_base`）；`BlipFill.blip` 是 `nullable<Blip>`，embed 要再取一层。②v3 首跑 9 个块布局样例 `synthesize failed: NullPointerException`——`splitBlock` 直接取 `head.paras`（null，语义应走 `parasOf(head)` 回落节点文字），一行修复后 36/36 全过。③视觉复看驱动两处 Git Bash 反斜杠转义坑（heredoc 里 `'\'` 截断字符串）：路径拼接一律 `os.path.normpath(os.path.abspath(...))`。
- 修复前基线做法：`git show HEAD:…/SmartArt.java` 编到 `tmp/smartart/prefix_classes`，classpath 前置即可复现旧行为（`-verbose:class` 实证加载来源）。
- 验证脚本：`tools/verify_fix.py`——①36 空白样例：修复后 pptx→bin + sdkjs 回写（GraalJS，浏览器同款打开链），期望 sp 数用**与合成器同一套规则**的 Python 重算（按 slide rels 配对 data/layout：点/连接/类别/算法/图片/块判定；autoTxRot 3 slide、font-size 1 slide 3 SmartArt 均按部件分别算）+ 段落级文本全活核对；②8 有备用图样例+普通 pptx（`D:/test/MxsDoc/MxsDoc商业计划书-2025-12-10.pptx`）修复前后逐字节对比（含"修复前跑两次"摸运行可变字节）。日志 `tools/verify_fix.log`。

## 最终验证（2026-12-21，全部命令行 + PowerPoint COM）

1. **模型级（tools/verify_fix.log）**：36 个空白样例 pptx→bin ret=0 + sdkjs 回写 ret=0，每个 SmartArt 的 sp 数=期望值（合成器规则重算）、全部段落文本存活，**36/36 OK**；autoTxRot 3 slide ×16 节点、font-size 1 slide 3 图、picture-strip 图+说明 6 形状均对。
2. **零影响**：8 个有真备用图样例 + 商业计划书 pptx，修复前（prefix classpath）/修复后 bin **逐字节 SAME（9/9）**，runnoise 已扣除。
3. **视觉复看（PowerPoint COM 渲染 sdkjs 回写产物，visual/png/ 47 张，`ORIG_` 前缀=原图对照）**：落位全部在 graphicFrame 区域内；树（org-chart2 自上而下两层）、环（cycle 5 点椭圆、center-cycle 中心+环绕、rotation 三点）、金字塔、蛇形网格、块列表 9 例（autofit-sync 3 块 A/B/C+条目、snake-rows 2×3 六块、vertical-block-list、dir、missing-bullet、accent-process、composite-infer-right、cycle-matrix 4 组环排、increasing-arrows-margins）结构可辨；font-size 三档字号分明无词中折断；picture-strip 图+说明清晰。
4. **回归**：`verify_doc_pipeline.ps1 -SkipCompile -Fast` **12 PASS / 0 FAIL**（123.doc=604707B 基准命中；tools/regression_fast.log）。

## 部署状态（2026-12-21 18:35）

- 2 文件 javac `-g` 编到工作区 classes → `PublishDev.bat` 增量发布（robocopy exit 3）→ webapps 副本 class 时间戳确认新版（18:00:25）。
- 重启前核实 8100 监听进程 = dev Tomcat（`C:\TomcatForDocSysDev\...\jre\bin\java.exe`，PID 45792，非 Eclipse javaw）。
- **重启踩坑（docsys_restart 老毛病复发）**：`Start-Process cmd.exe -ArgumentList '/c','"docsys_restart.bat"'` 包装形式这次也没拉起新实例（旧实例停了、新的没来，8100 空置）——直接 `Start-Process cmd.exe -ArgumentList '/c','"docsys_start_hidden.bat"'` 成功。冷启动 `Server startup in 146915 ms`（新 PID 67364 绑 8100）。
- 健康检查：`/DocSystem/` 200、`web/projects.html` 200、`DocServlet` 302（未登录重定向，与 ActiveX 卡同款基准）。
- 无需 Eclipse touch（全程命令行编译+发布路径）。
- 检查脚本：`tools/check_dev.ps1`（进程/端口/console 日志三合一）。

## 下一步

1. **用户浏览器实测**：打开 36 个空白样例（重点：`smartart1.pptx`、`smartart-org-chart2.pptx`、`smartart-autofit-sync.pptx`、`smartart-cycle.pptx`、`smartart-snake-rows.pptx`、`smartart-picture-strip.pptx`），确认 SmartArt 区域显示简化布局组形状（可编辑、文字齐全）；顺带抽查 8 个有备用图的（`smartart-hierarchy3-two-parents.pptx` 等）确认不受影响。
2. 实测通过后**提交（office 仓库 2 文件）**，本卡归档。
3. 已知边界（如实告知用户，非缺陷）：①简化布局是近似，不与 PowerPoint 逐像素一致（composite 类按块/树近似、无连接线箭头）；②编辑保存后 SmartArt 被 sdkjs 拍平成普通组形状（8 个本就能显示的文件今天就是这行为，上游限制）；③bin→PDF（打印/预览）既有失败不随本修复变化（独立遗留，见下）。

## 独立遗留（不在本卡）

- 这批 LibreOffice pptx 的 **bin→PDF（打印/预览）失败** `TypeError: Cannot read property "Hva" from undefined`：`Hva` 是渲染器字体度量（字形宽）查询——服务器端渲染链的字体查找问题，对 Java bin、C++ x2t bin、普通 pptx 一视同仁，与 SmartArt 无关。另立卡处理。

## 分析纪律（照旧）

- 方法论：`DevAgentControl/OFFICE文件排查方法与经验总结.md` §二 + 坑 34-37
- pptx 129→8195；DiagTiming/fontDir 见 CLAUDE.md；修复必须 x2t 产物级对照 +
  `verify_doc_pipeline.ps1 -Fast` 回归 + 用户浏览器实测
- 编译输出 WebRoot/WEB-INF/classes；scratch 写 office/test/tmp/<测试名>/
- 前端（sdkjs 渲染）范畴问题原则上报告用户裁定

## 现场资产

- `office/test/tmp/hangppt/`（fuzz ppt 修复现场）、`office/test/tmp/resume/`（春招简历案例
  ——AlternateContent/dsp 形态的 SpTree 链现场，含入口栈实录）
