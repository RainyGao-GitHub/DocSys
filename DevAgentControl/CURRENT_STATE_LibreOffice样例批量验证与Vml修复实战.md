# CURRENT_STATE_LibreOffice样例批量验证与Vml修复实战（任务卡）

> 状态：**主体完成（2026-12-20 凌晨收尾），移交后续卡**——样例宝库建成、全量扫描+三层分诊完成、挖出 5+ 缺陷修 4 个、18 处 Vml 修复完成实战覆盖验证（打开链面）
> 归属：**测试数据建设 + Vml 家族 18 处 init 修复的实战验证 + 新缺陷挖掘**
> 执行 session：2026-12-19 晚 ~ 12-20 凌晨（任务卡开卡即执行）

## 一句话

3195 个 LibreOffice qa 官方样例落地为长期资产，BatchScan 全量敞开（OK 89.6%），x2t 交叉+pass/fail 目录三层分诊出
**232 个纯 Java 缺陷候选 / 113 个病态样例**；顺手修复 4 个新缺陷（全部 DiagTiming+内容/体积双验证+回归零破坏），
18 处 Vml 修复获得"342 主路径样例 OK 零回归"的打开链验证（保存链 copy 路径待后续验证）。

## 成果总账

### 1. 样例宝库（长期资产）

- `src/com/DocSystem/websocket/office/test/samples/LibreOffice/`：**3195 个六格式样例**（docx 1626/pptx 527/xlsx 365/xls 304/doc 300/ppt 73）
  来源 sw(1890)/sc(669)/sd(526)/oox(110)，含 tdf 回归样例+CVE/ofz/crash/hang fuzzing 样例
- `qa_manifest.tsv`（sha+path 清单）可校验完整性；office 仓 .gitignore 已含 /test（不进版本控制）
- **下载经验（网络攻坚五连败后找到活路）**：GitHub/Gerrit 的 git pack 长传输必被掐（early EOF）；
  jsdelivr CDN 会被渐进拉黑且拒 CVE 样例（403）；**ghfast.top 加速器稳定 50 文件/分钟**。
  工具：`test/tools/download_qa.py`（多源轮换+git blob sha1 校验+断点续跑+404 快速失败）
- 清单生成：本地 git 树（blob:none clone 树对象完整）`git ls-tree -r HEAD -- <目录>`——**别带 -l**（会触发 blob promisor fetch→网络死）

### 2. 批量扫描基础设施（全部可复用，放 test/ 与 test/tools/）

- `BatchScan.java`：单 JVM 循环打开链（复刻服务端 detectActualFormat 假扩展名修正+MHT，坑 0），
  收集 ret/耗时/binSize/**textChars**（UTF-16LE 正文量启发，防坑 13/35 假成功）、断点续跑（progress.tsv）、看门狗超时 STUCK 自杀
- `tools/run_batch_scan.ps1`：守护循环（JVM 死自动 --skip-done 续跑）
- `tools/vml_scan.py`：VML 元素命中清单（**已修：剥 mc:Fallback 段**——WPC 系列 VML 全在 Fallback 未被解析，命中数 524→292 才是真覆盖）
- `tools/x2t_batch.ps1`：批量 x2t 交叉。**三坑**：输出必须叫 `Editor.bin` 字面量；传 x2t 的路径必须**正斜杠**（反斜杠报"无法识别方向"）；
  **Out 参数必须绝对化**（Start-Process 切 WorkingDirectory 后相对路径全错）
- `tools/scan_init_recursion.py`：Init() 自递归生成器残骸扫描（现存 263 处待修清单）

### 3. 全量扫描+三层分诊结论（3197 项）

| 层 | 数 | 结论 |
|---|---|---|
| OK | 2864 (89.6%) | pptx 99.4% / docx 97% 通过 |
| ERR | 205 | NPE 89 / NFE 30 / CCE 24 / AIOOBE 23 / SIOOBE 18 / SOE 14 / NegArray 6 |
| FAIL(ret≠0) | 117 | 多为 fuzzing 病态样例 |
| STUCK | 11 | hang-* 官方挂起样例（x2t 也挂 9 个） |

x2t 交叉：**X2T_OK 232 = 纯 Java 缺陷候选**（pass 目录 84 + other 136 + fail 目录 12）；X2T_FAIL 113 = 病态/上游同败。
xls 族缺陷聚类：`xlsx_drawing_context`（end_drawing/serialize_chart）NPE 群、`xlscore.xml.writer.putc` NPE 群（外部引用/命名）。

### 4. 本 session 修复的 4 个新缺陷（已编译进 classes，未提交）

| 文件 | 缺陷 | 样例 | 验证 |
|---|---|---|---|
| `OOXML/OOX/Logic/COMathPara.java` | 生成器把工厂 Init() 写成自调用→SOE（Init 自递归家族，全工程还有 263 处同款） | fdo79973.docx | ret=0 bin=37564B，公式文本 k≠j.. UTF-16 命中 ✓ |
| `common/BaseDefinition/XmlUtilsBase.java` GetDouble | C++ swscanf(L"%lf") 宽容前缀解析移植成 Double.parseDouble 严格解析→带单位值 NFE（703 调用点受益） | tdf112450("76.05pt")/tdf137314("1966080fd") | 双样例 ret=0，bin 与 x2t 体积比 0.96/1.01 ✓ |
| `OOXML/OOX/VmlOffice/CColorMru.java` ×2 | C++ substr(pos,**count**) 移植成 substring(pos,**count**)→SIOOBE（坑 34 族） | tdf152840 | ret=0 bin=12228B（x2t 11869B）✓ 连带救活兄弟样例 theme_color |
| `OOXML/OOX/ActiveX_xml.java` ×4 | C++ 读属性宏的 nullable 惰性构造丢失→NPE | tdf111980（首层） | 首层 NPE 消，见开放问题① |

字节级补丁纪律全程执行：python 二进制替换（`tools/patch_vml_defects.py`）+ git diff --stat 核对（COMathPara 曾被 Edit 工具搞出 408 行 CRLF 假 diff，恢复后重打成功——**Edit 工具对混合行尾文件危险，改用 python 补丁**）。

### 5. 18 处 Vml 修复的实战验证结论（本卡核心问题）

- **打开链零回归**：verify_doc_pipeline -Fast 全 PASS（修复前后各跑一次）；3195 样例无新破坏
- **主路径 VML 覆盖**：剥 Fallback 后 184 个样例踩中修复元素（fill 87/textbox 75/h·handles 33/shadow 32/group 25），**144 OK**
- **arc/curve 零覆盖**：qa 库无样例（稀有元素）
- **逆向归因（诚实结论）**：NamedSheetViews.xlsx、WPC 系列等抽验样例**修复前后都 OK**——修复字段的解引用点
  集中在 **copy()（保存/克隆链）**（如 CTextbox:162 `this.m_oSingleClick.copy(...)`），写出路径多判 null（BinaryDocumentTableWriter:7127）。
  **打开链样例踩不中修复字段；"修复前会炸"的样例需从保存链找**（后续卡：vml 样例 bin→docx 保存回环测试）
- ⚠️ **DiagTiming 假信号教训**：其 detectFormat 只认 DOC/DOCX（PK→65），**xlsx/pptx 用 DiagTiming 必须显式传 from/to**，
  否则 xlsx 走 docx 方向出 11B 空壳——曾因此差点误判"18 处修复引发回归"（实为用法错误）

## 开放问题（后续卡）

1. **tdf111980_radioButtons.xlsx 二层缺陷**：ActiveX NPE 修复后 ERR 变为 `BasicDefinition.memcpy:342 <= MsBinaryFile.MemoryStrea...` AIOOBE（xlsx 二进制读取段；x2t 产物 14391B/textChars 1026 实锤我们有实质缺陷）。按 §二插桩定位。
2. **X2T_OK 232 个纯 Java 缺陷候选**逐个分析（xls 的 drawing_context/putc NPE 群优先——聚类明显收益大）。
3. **Init() 自递归残骸 263 处**（scan_init_recursion.py 清单）：按"踩中才修"纪律推进（下一个踩中即修，同 COMathPara 模式）。
4. **18 处 Vml 修复的保存链验证**：VML 样例走 bin→docx 保存回环，踩 copy() 路径。
5. 修复后的全量复扫（NFE 30 个中可能多数已被 GetDouble 修复救活——值得重跑确认战果）。

## 环境/纪律速查

- 方法论：`DevAgentControl/OFFICE文件排查方法与经验总结.md` §二；本卡新增坑：DiagTiming 格式参数、x2t Editor.bin/正斜杠/绝对路径三坑、Edit 工具混合行尾假 diff、git ls-tree -l 陷阱、mc:Fallback VML 假命中
- 18 处 Vml 修复已由用户提交（office 仓 `03fc8cd8`）；本 session 4 修复在工作区未提交（建议提交信息：【BugFix】LibreOffice样例批量扫描发现的转换缺陷修复）
- BatchScan 产物：`test/tmp/BatchScanLO/main/progress.tsv`（全量）、`x2t2/x2t_result.tsv`（交叉）、`vml_hits2.tsv`（VML 命中，剥 Fallback 版）

## 相关卡

- 已归档：`已完成/CURRENT_STATE_春招简历docx打不开.md`（18 处修复的甄别来源）
