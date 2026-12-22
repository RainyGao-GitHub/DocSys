# CURRENT_STATE_StrictOOXML格式支持（缺陷卡）

> 状态：**已修复，全链验证 + 用户浏览器实测通过（2026-12-22），dev 已部署——仅剩 office 仓库提交**
> （实施 session 2026-12-22；比预估多出两层——命名空间审计白名单 + strict 百分比格式，三层全修完，表级与 x2t 对齐）
> 归属：**Java 转换链 Strict OOXML（ISO/IEC 29500 Strict，purl.oclc.org URI 家族）三层移植缺陷**
> 严重程度：**中**（真实世界罕见格式，但 x2t 支持而 Java 秒拒/空产物 = 能力缺口）

## 一句话

Strict OOXML Java 秒拒/空产物，实际是**三层**缺陷叠加：①关系类型全串比较（C++ 是尾段比较）；
②本项目自加的命名空间审计层（OfficeXmlNameSupport）白名单只认 transitional URI，strict 节点名被
改写成 `unrecognized_*`；③strict 百分比格式 `val="75%"`（transitional 是 `val="75000"`）撞
`new Integer()`/`Integer.parseInt()` 全串解析抛异常，中断部件装配。三层全修，产物表级对齐 x2t。

## 修复内容（2026-12-22，office 仓库 86 文件 +717/−604）

### 第一层：关系类型尾段比较（原卡方案，已实施）

- `OOXML/OOX/FileType.java` 新增 `MatchRelationType(String, FileType)`（复刻 FileType.h:95 尾段语义）；
- 三工厂批量替换 **143 处**（原卡数 142 是按行数；OOXStatic:872 一行内两个匹配）：
  `X.Type().equals(FileTypes.Y.m_relationType)` → `FileType.MatchRelationType(X.Type(), FileTypes.Y)`；
  附带修复 2 处 `equals(FileTypes.Chart)`（String.equals(FileType) 恒 false 的潜伏缺陷，SpreadsheetStatic 10564/10573）；
  FileFactory/SpreadsheetStatic 补 import。脚本 `test/tmp/strict/replace_reltype.py`（字节级，保留混合行尾）。

### 第二层：命名空间审计白名单加 strict 家族（新发现）

`docsys/OfficeXmlNameSupport.java`（本项目自加的安全层，C++ 无）：按 xmlns 声明解析节点 URI，
白名单外且前缀为 w/p/a/r 的节点名改写为 `unrecognized_*` → Presentation.fromXML 全部 GetNode 失配
→ sldIdLst/sldMasterIdLst 空 → 空产物（ret=0 但 627B）。修复：四个映射各加 strict URI：

- `http://purl.oclc.org/ooxml/wordprocessingml/main` → `w:`
- `http://purl.oclc.org/ooxml/presentationml/main` → `p:`
- **`http://purl.oclc.org/ooxml/drawingml/main`** → `a:`（⚠️ strict 无 `/2006`，与 transitional 尾段
  不同——首次写错成 `drawingml/2006/main`，单测也用错 URI 假通过，靠合成文件交叉探针抓出）
- `http://purl.oclc.org/ooxml/officeDocument/relationships` → `r:`

审计意图保留：Office 前缀绑到未知 URI 仍改写拦截。`TestOfficeXmlNameSupport` 补 16 项 strict 用例（51 checks）。
诊断工具 `test/DiagStrictNodeNames.java`（打印 FromXmlFile 后的节点名/GetNode 命中）保留备用。

### 第三层：strict 百分比前缀解析（新发现，影响面最大）

ISO strict 把 `val="75000"` 写成 `val="75%"`。C++ 全链用 `std::stod`/`atoi`/`wcstoll` 前缀解析
（"75%"→75，x2t 实证同值；仅 ColorModifier 的 alpha 分支专门 ×1000），Java 直译成
`new Integer()`/`Integer.parseInt()` 全串解析 → NumberFormatException 沿 FileContainer_read 上抛
→ 中断 presentation 子部件装配（themes/masters/layouts 全空）。修复四族：

1. `common/BaseDefinition/XmlUtilsBase.java`：`GetInteger`（stod 前缀语义，对齐既有 GetDouble 的
   2026-12-20 同型修复）、`GetInteger64`（wcstoll 前缀语义）；
2. `xml/XmlUtils/CXmlNode.java`：`GetAttributeInt`（atoi）/`GetAttributeDouble`（atof）改走上述工具
   （ReadAttributeInt/Double 委托继承）；
3. `OOXML/PPTX` 全树 320 处 `new Integer(<XML属性串>)` → `XmlUtilsBase.GetInteger(...)`（四参数形态：
   sAttr×181、oReader.GetText×118、node.GetTextExt×20、sVal×1；`.m_pPointer` 重包装的不动），
   脚本 `test/tmp/strict/replace_intparse.py`，77 文件一次编过；
4. ColorModifier 三处同批（ReadAttributes/ReadAttributes2/fromXML(CXmlNode)）。

## 验证结果（全部实证 2026-12-22）

| 项 | 结果 |
|---|---|
| strict_ooxml.pptx 转换 | ret=0 **49734B**（x2t 49106B）；表级：Slides/SlideRels/ThemeRels/FontMap/Core/PresProps/TableStyles **diff=0**，SlideMasters +28/SlideLayouts +308（每 layout +28）/Themes +85/Presentation +10/ViewProps +193/HandoutMasters +4——**全部为 bnc 卡已记录的常规 pptx 家族差异**（Java 写空 HandoutMasters 表、ViewProps 多写视图段等，sdkjs 容忍） |
| tdf119087.pptx 转换 | ret=0 **18983B**（x2t 18635B），同上指纹 |
| GraalJS 重放（8195→129 withchanges） | 两文件均 **ret=0 不崩**（30716B/15443B） |
| bnc480256/bnc910045 交叉 | ret=0 **57048B/64867B，与 bnc 卡基准逐字节同尺寸**（零回归） |
| MxsDoc产品介绍.pptx 交叉 | 转换 ret=0 **81867B 精确一致**；重放 ret=0（55923~55925B——重放输出本身有 ±2B 引擎级非确定性，同输入连跑 md5 各异，非回归信号） |
| TestOfficeXmlNameSupport | 51 checks passed |
| verify_doc_pipeline.ps1 -Fast | **全 PASS**（123.doc 604707B 基准不变/tblGrid/多节/VML 背景/保存链/保存回环） |

诊断链要点（复用）：bin 索引区**从偏移 11 开始**（头 `PPTY;v10;0;` 是 11 字节，30×5B 条目 type1B+offset4B）；
调试探针加在 PPTX2EditorAdvancedStatic.Convert 现有 size 日志旁最省事（用后删）。

## 测试文件

- `C:/DocSysReposes/1/data/rdata/Slide文件无法打开/strict_ooxml.pptx`（29966B）
- `C:/DocSysReposes/1/data/rdata/Slide文件无法打开/tdf119087.pptx`（15035B）
- ⚠️ 目录已重组：bnc/已修文件挪入 `Slide文件无法打开/已修复/` 子目录；产品介绍在 `01-产品资料/`
- x2t 基线：`office/test/tmp/slidebatch/x2t_strict_ooxml.bin`（49106B）、`x2t_tdf119087.bin`（18635B）
- 现场资产：`office/test/tmp/strict/`（两样例 bin、replay 环境、两个替换脚本、tbl_diff 表级比对、合成探针 t1-t6.xml）

## 遗留

- ~~待用户浏览器实测~~ **2026-12-22 用户实测通过**（dev Tomcat 已 PublishDev + restart 部署，~170s 就绪，
  OfficeXmlNameSupport/FileType 新 class 已确认落运行空间）；
- **office 仓库 86 文件待提交**（建议：【BugFix】Strict OOXML格式支持）；
- strict Word/Excel 实测样例缺（Word 54 + Excel 47 处替换与二/三层修复均为共享语义，逻辑覆盖，
  样例可从 LibreOffice `sw/qa` strict 变体找，非必须）；
- FileContainer.java:338-339 两处 `pRelation.m_pPointer.Type().equals(FileTypes.HyperLink/Slide.m_relationType)`
  是**写出侧**全串比较（strict 输入转出本就规范化为 transitional，理论不触发；如遇 strict bin→pptx
  回写异常再对照 C++ 同位置处理）；
- CXmlNode.java:784 附近 `Integer.parseInt(sText)`（std::stoi 对应）有 try/catch 兜底 nDef，
  与 C++ 前缀语义在"非数字且 nDef≠0"时有微小分歧，未动（无实际撞点）。
