# CURRENT_STATE_bnc系pptx转换产物sdkjs解析崩溃（缺陷卡）

> 状态：**根因已定位并修复，GraalJS 重放双文件 ret=0 不崩，回归 -Fast 进行中（后台）——待用户浏览器实测 + 提交**（2026-12-22 修复 session）
> 归属：**Java 转换链 pptx→bin 写出器（NSBinPptxRW）与 C++ 产物结构分歧 → sdkjs 解析崩溃**
> 严重程度：**高**（文件"打不开"的真因：转换成功但前端崩）

## 一句话

根因 = `Ln.Init(CXmlNode)` / `Cell3D.Init(CXmlNode)` 缺 `IsValid` 守卫（先例 FillStyle/StyleRef.Init 有）：
XML 子节点缺失时 Java 仍构造空对象 → TableStyles 每个边框槽写出 24B 幽灵 `ln` 记录 + 每处 tcStyle 多写 5B 空 `cell3D` 记录
→ sdkjs word 引擎解析表格样式链崩（`null.mb`）。已修，重放验证通过。

## 修复内容（2026-12-22，office 仓库 2 文件未提交）

1. `OOXML/PPTX/Logic/Ln.java` Init(CXmlNode)：加 `if (oNode == null || !oNode.IsValid()) return null;`
2. `OOXML/PPTX/Logic/Cell3D.java` Init(CXmlNode)：同款守卫
   （CXmlNode 版调用点全查过：RunProperties/SpPr 遍历匹配名后调用必有效；CDrawingConverter:8977 的 oNode 来自
   GetNodes 真实列表；TableCellProperties 已有前置 IsValid 判断——守卫无副作用）

## 674B 差异完整对账（字节级实证，schema 驱动 dump 脚本 `test/tmp/bnc/dump_ts.py`）

| 类别 | 字节 | 说明 |
|---|---|---|
| 幽灵 ln | +624 | style1 约 26 处边框槽各 24B（19B 体=空attrs+fill0+join7B） |
| 空 cell3D | +140 | 28 处 ×5B 空记录 |
| band2V 分歧 | -136 | C++ 上游 bug（TableStyle.cpp:103 band1V 写两遍，band2V 永不写）；Java 按语义写 band2V 真内容（本例=空 tcBdr），**保留 Java 行为不修**（sdkjs fromPPTY type4/5 分别消费，结构合法） |

修复后 TableStyles 树 diff 仅剩 band2V 一类合法分歧；表级其他差异（ViewProps/Presentation/Themes 等）未动。

## 验证结果

- 重转 bnc480256：ret=0 bin 58004→57048B（x2t 56425B）；bnc910045：ret=0 64867B
- **GraalJS 重放（withchanges）：两文件均 ret=0 不崩**（修复前 -2147216554 null.mb）——bnc480256 出 31681B、bnc910045 出 31956B
- 回归 verify_doc_pipeline -Fast：**全 PASS**（123.doc 604707B 基准不变/tblGrid/多节/VML 背景/保存链/保存回环）
- 常规 pptx 交叉验证（MxsDoc产品介绍.pptx）：转换 ret=0 81867B + 重放 ret=0 55924B（守卫对无幽灵场景零影响的实证）
- **待用户浏览器实测**（部署需先 Eclipse touch 2 文件或等 PublishDev + 重启 dev Tomcat，注意 8100 端口先查 Eclipse）

## DiagTiming 转换 pptx 的坑（本 session 踩）

`DiagTiming.detectFormat` 对 PK 一律判 DOCX → pptx 输入必须显式传格式参数：
`DiagTiming <in> <out> notemp <fontDir> 129 8195`（129=PRESENTATION_PPTX，8195=CANVAS_PRESENTATION）；
相对路径 out 会产 11B 空壳（temp/docx_unpacked 打不开），必须绝对路径。



## 测试文件

- `C:/DocSysReposes/1/data/rdata/Slide文件无法打开/bnc480256.pptx`（35990B）
- `C:/DocSysReposes/1/data/rdata/Slide文件无法打开/bnc910045.pptx`（37522B，同族未单独验证）

## 已完成的诊断链（全部实证，2026-12-22）

1. **服务端转换正常**：DiagTiming 129→8195 `ret=0`（58004B/66333B），bin 内容真实（UTF-16 runs 640）。
2. **服务端日志**：前端连 auth 都能到，`handleMessage changesError`：sdkjs `TypeError ... "mb"`
   slide/sdk-all.js（浏览器 Line 6652:441 `ph.La`）。
3. **服务端复现（5 秒级）**：bin 旁建 `changes/changes0.json`（内容 `[]`）→ DiagTiming `<bin> <out> temp <fontDir> 8195 129 withchanges`
   → GraalJS 重放崩同款：`null has no function "mb" [<js>.La:20133 | Kh.qc | kMd | Pga | ug.hab]`，`ret=-2147216554`。
4. **崩点行号映射**：GraalVM 全局行号=DoctRenderer.config 三引擎拼接累计；20133 落 **word/sdk-all.js:7476**
   （混淆 `Ez/Sh` 类区，语义=表格样式/CollaborativeEditing 邻域）。
5. **双 bin 结构 diff**（PPTY;v10;0; 后 150B 索引区=每表"类型1B+偏移4B"，表语义=NSMainTables 枚举）：

| 表 | Java vs x2t | 判定 |
|---|---|---|
| ViewProps | 215B vs 22B（Java 多写视图段） | sdkjs 容忍，非崩因 |
| TableStyles | 5282 vs 4608（**差 674 全在 style1**，styleId {5C22544A-...C3A}） | **首要嫌疑**（sdkjs 表格样式走 word 链与崩点吻合） |
| Presentation | +10 | 待查（次要） |
| Themes | +362 | 次要 |
| SlideMasters/SlideLayouts | +28/+308 | 次要 |
| Slides | 完全一致 | 排除 |
| HandoutMasters | Java 写空表(计数0)、x2t 无此表 | **已排除**（sdkjs slide 不读 handout，grep 实证） |

6. **TableStyles style1 内部**：style 体长 0x1445 vs 0x11a3；体内偏移 0xac 起某子块（`fb01` 头）Java 长 0x198 vs x2t 0x103（**多 149B**）——子结构字节已 dump（见现场），字段语义待写器对照。
7. **C++ 源≠部署 x2t 二进制**（又一例，同 StorageIO 魔数先例）：study 源 Converter.cpp 无条件写 HandoutMasters 表，部署 x2t.exe 产物无此表——**对照以 x2t.exe 产物为准**。

## 新 session 起手建议

1. **CTableStyle 写出器对照**：Java `OOXML/PPTX/.../CTableStyle*.java`（toPPTY）vs core `OOXML/PPTXFormat/Table*.cpp`——
   重点 wholeTbl/firstRow/...各 band 的 tcTxStyle/tcStyle 子结构，找 Java 多写的 149B 对应字段（可能某
   可空子结构 C++ 不写、Java 写了空/默认体）。
2. 修复后验证：DiagTiming 重转 → 表级 diff 收敛（TableStyles 与 x2t 等长/近等长）→ **GraalJS 重放不崩** →
   浏览器实测 bnc 两文件 → 回归 verify_doc_pipeline -Fast。
3. 若 TableStyles 修完仍崩：按同法查 Presentation/Themes 次要差异（重放 5 秒/次的快速判据）。

## 现场资产（全部保留）

- `office/test/tmp/slidebatch/bnc480256/Editor.bin`（Java 产物 58004B）
- `office/test/tmp/bnc/x2t_bnc480256.bin`（x2t 产物 56425B）
- `office/test/tmp/bnc/replay/`（重放环境：bin+changes0.json+out/）
- `office/test/tmp/bnc/replay.log`（重放崩溃日志）
- PPTY 解析脚本要点：头 `PPTY;v10;0;` + 150B 索引（类型1B+偏移4B）→ 表体=StartRecord 变长结构（fb/01 记录头+变长长度——**注意变长整数解码，别按 u32 读**）
- sdkjs 崩点行号换算：DoctRenderer.config 拼接顺序累计（word/sdk-all.js 起始于全局 12658）

## 同批其他结论（本目录 21 文件全景，2026-12-22）

- 已修 6 个（crop/ofz14989/ofz21531/tdf122899/tdf165262/tdf168786：CProperty 负值守卫/CMetaHeader init/
  WmfPlaceableFileHeader 构造/CMetaFileBuffer 负 cbSize）——**待用户浏览器实测**
- 7 个本就能转（bnc×2=本卡 + tdf108926/124708/173869/49856/79082——后 5 个待用户重测）
- 秒拒合理 4（crash-3/ofz37370/ofz43902/ofz7469-leak）+ EDB fuzz 模板 2
- Strict OOXML 缺口 2（strict_ooxml/tdf119087——独立裁定中，URI 归一化方案已评估）
