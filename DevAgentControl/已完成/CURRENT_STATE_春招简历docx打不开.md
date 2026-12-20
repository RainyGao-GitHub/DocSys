# CURRENT_STATE_春招简历docx打不开（缺陷卡）

> 状态：**✅ 已完成并归档（2026-12-19）—— 用户实测通过（文件可正确打开）；dev Tomcat 部署验证过＋回归全 PASS＋临助 25 字段辶定→18 处已修（进新卡：LibreOffice 样例验证）**
> 归属：**Java 转换链三层独立缺陷（本文件连环踩中）**：PPTX SpTree 包装器自递归 / Vml CRoundRect 裸字段 / SimpleTypes CVml_Matrix substr 语义
> 严重程度：**高**（文件完全打不开，StackOverflowError）

## 一句话

`春招简历.docx`（真 ZIP 真 docx，530KB，含嵌入字体）打开失败 = 转换链 `StackOverflowError`，
剥洋葱三层：①`SpTree.fromXML` 包装器自递归（生成器改名漏改调用目标）②`CRoundRect.m_oArcSize`
init 被注释裸 null ③`CVml_Matrix.FromString` substr(pos,count)→substring(begin,count) 语义错 ×6。
三层全是纯 Java 移植缺陷（C++ x2t 同文件转换成功 48017B 佐证）。

## 测试文件

- `C:/DocSysReposes/1/data/rdata/Word文件无法打开/春招简历.docx`（docId=202517974845，仓库1，2026-12-17 用户放入）
- 访问链接：`http://localhost:8100/DocSystem/web/project.html?vid=1&doc=202517974845&path=<base64>&name=<base64>&showType=1`

## 根因链（三层连环，全部实证）

### 层 1：SpTree.fromXML 自递归 StackOverflow（生成器"改名漏改调用"）

- 入口链（插桩实拍）：document.xml `mc:AlternateContent`（SmartArt 类 drawing）→ CAlternateContent →
  CRun → CDrawing → CAnchor → GraphicFrame.fromXML2/3 → SpTreeElem.fromXML(dsp:spTree) → `SpTree.Init(reader)`
  → `SpTree_SpTree:92` → `fromXML(oReader)` → **:308 调自己**。
- C++ 原版两个 fromXML 重载都是真实现（`OOXML/PPTXFormat/Logic/SpTree.cpp:79/:122`）；Java 生成器为避
  重载冲突把实现改名 `SpTree_fromXML`（CXmlNode/CXmlLiteReader 两签名），`fromXML(CXmlNode)` 包装器调对、
  `fromXML(CXmlLiteReader)` 漏改。**坑 14（C++ 重载→Java 改名）新形态**。
- **全库扫描证明仅此一处**（同参自递归方法体 0 命中；任意类型宽扫也 0）。

### 层 2：CRoundRect.m_oArcSize init 被注释（坑 26 富矿）

- 同一 AlternateContent 的 **Fallback 分支**：`CPicture.fromStringXML`（VML 文本再解析）→ CGroup →
  `v:roundrect` → `ReadAttributes` 首句 `m_oArcSize.SetPercentage(20)` NPE。
- `CRoundRect_init()` 里 `this.m_oArcSize = new CVml_1_65536_Or_Percentage();` 被注释（C++ 值成员构造即有）。
- 行号注意：classes 里旧 class 行号与源有偏移（NPE 报 :288 实为 :279），重编后对齐。

### 层 3：CVml_Matrix.FromString substr 语义（先例卡 B 类漏网形态）

- `v:shadow` matrix 属性：`CShadow.ReadAttributes → CVml_Matrix.Init → FromString:358 substring(-5)`。
- C++ `sValue.substr(nStartPos, nEndPos - nStartPos)` 是 **(pos, count)**；生成器照搬成 Java
  `substring(begin, count)`（begin 小→取错段截错值；begin > 差值→SIOOBE）。6 个字段（Sxx/Sxy/Syx/Syy/Px/Py）全错。
- 先例 `已完成/CURRENT_STATE_FileConverter打开doc失败NPE.md` B 类修过 6 处（直接变量 `nLen` 形态），
  本文件是**表达式形态 `nEndPos - nStartPos`**，当时扫描模式没覆盖。修法=第二参换结束下标 `substring(nStartPos, nEndPos)`。
- 该文件行尾 **CRLF/LF 混合**——按行中段字节替换不碰行尾。

## 修复明细（3 文件，未提交）

| 文件 | 修复 |
|---|---|
| `OOXML/PPTX/Logic/SpTree.java` | 包装器 `fromXML(oReader)` → `SpTree_fromXML(oReader)`（1 行） |
| `OOXML/OOX/Vml/CRoundRect.java` | init 恢复 `this.m_oArcSize = new CVml_1_65536_Or_Percentage();`（取消注释 1 行） |
| `OOXML/SimpleTypes/Vml/CVml_Matrix.java` | 6 处 `substring(nStartPos, nEndPos - nStartPos)` → `substring(nStartPos, nEndPos)` |

均 python 字节级替换（CRLF 保真），编译进 WebRoot/WEB-INF/classes。

## 验证矩阵（2026-12-19，全部命令行）

| 项 | 结果 |
|---|---|
| 修复前复现 | StackOverflowError（SpTree:308 重复帧>1024；-Xss 压栈/插桩才见入口） |
| 修复后 65→8193 | ret=0、bin 48012B；正文关键词 6/6（bin 文字是 **UTF-16LE**：PromptGo/双栏并行式/苏格拉底渐进式追问/学习门槛/提示词生成工具/批注） |
| C++ x2t 交叉 | 48017B vs Java 48012B（5B=元数据差）——三层均纯 Java 缺陷 |
| 保存链往返 8193→65 | ret=0、产物真 docx（PK）、正文 4/4 |
| verify_doc_pipeline -Fast | **全 PASS**（含 123.doc 基准更新后；漂移-544B 已二分归因为上 session tab leader 修复预期效果，基准 605251→604707 已注明） |

## 附带发现：Vml 家族 25 个真 null 字段（待用户裁定，未动）

甄别方法：被注释的 `this.m_X = new T()` 中**原语类型**（double/int/String）注释正确（Java 零值天然保留 C++ 值语义）；
**对象类型且无活 Init()** 才是真风险。真风险清单（扫描 2026-12-19）：
CArc.m_oStartAngle(CDecimalNumber)；CCurve.m_oFrom/m_oControl1/m_oControl2/m_oTo(CVml_Vector2D_Units)；
CFill.m_oType(CFillType)；CGroup.m_oTableProperties；CH×8(m_oInvX/InvY/Map/Position/RadiusRange/Switch/XRange/YRange)；
CPolyLine.m_oPoints；CTextbox.m_oSingleClick；TIntermediateColor.oColor；
CCssProperty.m_eType、CVmlCalloutType/CVmlDashStyle.m_eValue、CVml_Vector2D_Position.m_eTypeX/m_eTypeY、
TCssUnitsValue.eType、TCssZIndexValue.eType（enum 字段 null 风险较低，比较场景天然跳过）。
**纪律**：按"测试覆盖不到禁止批量替换"未动；下一个文件踩中哪个修哪个，或用户裁定一次性补齐对象类 19 个。

## 现场资产

- `office/test/tmp/resume/`：repro1-3.log（三层剥洋葱全记录）、Editor.bin、x2t_Editor.bin、roundtrip/（保存往返）、
  bisect1-3/（123.doc 漂移归因二分实验）
- `office/test/tmp/TestDocNpeRepro/123/`：回归新基准产物 604707B
