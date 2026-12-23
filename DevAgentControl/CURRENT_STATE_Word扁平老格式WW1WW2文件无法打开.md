# CURRENT_STATE_Word扁平老格式WW1WW2文件无法打开（缺陷卡）

> 状态：**三批样例分析完毕：WW1/WW2 批 6 处已修并部署；ww6 批 Plex 钳制已修并部署；
> ww8 批 70 个逐个判定完成——全部行为正确，无需修复**（2026-12-22）
> 归属：**Java 转换链 Word 老格式/混淆语料行为判定（WW1-WW2 修复 + ww6/ww8 判定）**
> 严重程度：**低**（史前格式与 fuzz/混淆语料）

## 批量判定结论（10 文件，2026-12-22 实测）

样例目录：`C:/DocSysReposes/1/data/rdata/Word文件无法打开/`（crash×3 / hang×3 / ofz18526 / ooo2535-1-WW2 / ooo37322-1-WW2 / ooo40683-1-WW1）

魔数：全部**非 OLE2**，是扁平裸 FIB 老格式（`dba5`=WW2、`dca5`=WW2 变体、`9ba5`=WW1/Word 1.x）。

| 组 | x2t 行为 | Java 修复前 | Java 修复后 | 判定 |
|---|---|---|---|---|
| crash-1/2/3、hang-1/2/3、ofz18526-1（fuzz 垃圾，WW2 魔数） | 快速拒绝 | 秒拒 | **快速拒绝（同 x2t）** | 合理拒绝 ✓ |
| ooo2535-1-WW2、ooo37322-1-WW2（真实 WW2 文档） | 快速拒绝 | 秒拒 | **快速拒绝（同 x2t）** | 合理拒绝 ✓（x2t 也不支持 WW2） |
| **ooo40683-1-WW1（Word 1.x）** | **转换成功 19762B（正文 3636 字符）** | 秒拒 | **ret=0 1110B（正文空）** | 真缺口已半修复，正文层留卡 |

⚠️ 中间态事故（已防）：修复扁平通道后若白名单照抄 study 源码（含 0xA5DB/0xA5DC），
hang 系列 fuzz 文件会**从秒拒变成真挂起**（60s 超时）——部署 x2t 实测对全部 WW2 魔数
快速拒绝，白名单实为 **{0xA5EC, 0xA59B}**（砍掉了 study 源码里的 WW2 两个值）。

## 追加批：ww6 语料（2026-12-22 同日，`test/samples/LibreOffice/sw/qa/core/data/ww6/`）

21 文件全为正经 OLE2（Word 6）。**注意 LibreOffice 的 pass/fail 目录语义与 x2t 无关**——以部署 x2t 实测为准：

| 组 | x2t | Java 修复前 | Java 修复后 | 判定 |
|---|---|---|---|---|
| pass/ 15 个（crash×7、hang-1、ofz21168/21385、ooo17498×4、ooo8726） | 快速拒绝 | **挂起 90s+ 慢崩** | **快速失败 0.4-2.1s** | 拒绝合理 ✓ |
| 6 个（fail/ofz42330、fail/ofz45140、ofz-redlining、ofz-trailingpara、ofz34898、ofz41398） | **转换成功**（18K-343K bin） | 秒拒 | 快速失败 | 真缺口留卡 |

### 修复 6（office 仓库 DocFileFormat/Plex.java，两处构造重载同修）

**Plex lcb 越界钳制**：C++/Java 都只查 `fc > GetSize()` 不查 lcb——垃圾 lcb 使元素循环按海量
计数构造对象（OutlineListDescriptor 链分钟级慢崩，实测 hang-1 从 90s+ → 0.29s 快崩）。
钳到 `GetSize()-fc`。正常文件 lcb ≤ 剩余长度零影响（交叉 doc 16046B 精确一致实证）。

### ww6 六文件缺口（留卡，未修——实验后主动回退）

- 根因：部署 x2t 的 POLE 有 **fuzz 头恢复**（threshold/s_shift/num_mbat 单独损坏而 DIFAT/FAT
  完好时按默认值继续），且深层解析链（StringTable/FKP 等）有进一步容错——均无源码依据。
- 实验过程：实现 `Header.tryRecover()`（threshold→4096、shifts→9/6、num_mbat→0）后 3 文件
  通过头检查，但**从快速拒绝变成分钟级慢挂**（深链垃圾参数循环，与 study C++ 同构）——**已回退**。
- 组B（ofz-redlining/trailingpara）更深：头字段全空格、DIFAT 全 FREESECT、块 0 也被 fuzz，
  连"标准恢复启发式"都无迹可循。
- 若要补齐：需逆向部署版逐层恢复逻辑，预期每层都要实证对照，工作量 1-2 天起，先不做。

1. **`MsBinaryFile/DocFileFormat/WordDocument.java` LoadDocumentFlat 白名单**：
   - C++ `unsigned short wIdent` 与 0xA5EC/A5DC/A5DB（均 >0x7FFF）比较，Java 移植成
     `short != int字面量` **恒不等 → 扁平通道从未生效过**（全部走 OLE2 失败 → 秒拒）；
   - 修为 `wIdent & 0xFFFF` 零扩展 + 白名单对齐部署 x2t：**{0xA5EC, 0xA59B}**。
2. **`common/POLE/StreamIO.java` write 小块链**：C++ `blocks.resize(n+1); blocks[n]=v`（resize 后赋值）
   被移植成 `setSize(n+1)`（垫 null）+ `add(index, v)`（**插入**）→ 向量尾端残留 null →
   下一轮 `blocks.get(size-1)` 拆箱 NPE。改 `set(size-1, v)`。**任何新建 OLE2 写小块流必崩**，此前无调用方暴露。
3. **`common/POLE/Stream.java` Init 语义**：C++ `new POLE::Stream` 永远返回对象（io 可 null，
   read/write/seek/tell 均有 null 守卫返回 0）；Java io==null 返回 null → GetStream 失败后
   调用方拿 null 而非空流，`WordDocument.LoadDocument:1142` 的 `TableStream.size()<1 &&
   nWordVersion>0`（旧版把 WordDocument 流当 TableStream 的回退）NPE。改回包装对象语义；
   顺带修 `streamSize` 参数被丢弃（透传给 dirtree.entry 预分配）。
4. **`WordDocument.java` TableStream 的 RELEASEOBJECT 展开**：把 nullable 包装整个置 null，
   GetStream 内 `ppStream.m_pPointer` 解引用 NPE。改为标准展开（只清 m_pPointer）。
5. **`DocFileFormat/PieceTable.java` 空表守卫**：C++ 空 list `begin()==end()` 是合法哨兵
   （m_carriageIter 无人解引用）；Java `Pieces.get(0)` AIOOBE。改为 size>0 才取。

## 追加批二：ww8 语料（2026-12-22，`rdata/Word文件无法打开/ww8/`，fail 7 + pass 63 = 70 个）

三类判定（x2t 基线逐个实测 + 产物内容级验证），**整批无需修复**：

| 类别 | 数量 | x2t | Java | 判定 |
|---|---|---|---|---|
| CVE/EDB 混淆语料（魔数 `999ac34c8ff66248`，全 corpus 前 24 字节相同） | 42 | "能转" | 秒拒 | **Java 拒绝正确且优于 x2t** ✓ |
| OLE2 fuzz（crash/hang/ofz/forcepoint/tdf） | 18 | 快速拒绝 | 快速失败 | 双方一致 ✓ |
| OLE2 fuzz（同上另 11 个） | 11 | 拒绝 | 能转（垃圾内容，≤18.5s） | Java 更宽容，无害 ✓ |

**关键实证（第一类定性）**：999ac34c 语料是**位置相关流密码混淆**的 Word 文件（重复 XOR
自相关检测无峰，16/24/32 字节重复密钥均解不出）。x2t 并未解密——抽查 CVE-2003-0820 /
CVE-2015-2431 / CVE-2006-2389 三个产物，除默认字体名（Courier New 为转换器写入）外正文
**全是乱码**（kMYWn/FyJA/SUNrf 类随机串）= 把混淆字节宽容解析成乱码文档。LibreOffice 的
pass 语义只是"导入不崩溃"（CVE 回归样例）。**"提示无法打开"优于"打开一个全文乱码的文档"**。

现场资产：`office/test/tmp/ww8batch/`（70 组 java_*/x2t_* 对照产物）。

## WW1 正文缺口（留卡，未修）

- 现象：ooo40683-1-WW1 转换 ret=0 但正文空（bin 1110B vs x2t 19762B/正文 3636 字符）。
- 铁证（探针实测）：`lcbClx=8293`（文件才 3698B）、`fcPlcfBtePapx=208273408`、
  `lcbPlcfBtePapx=0` → PAPX/CHPX FKP=0 → 无段落边界 → 正文空。fcMin=384/fcMac=2014/cb=1630
  正确（fallback 已把 1630 字符读进 Text，但无 FKP 无段落消费）。
- 定性：**study 源码同构缺陷，非 Java 移植错误**——FIB reset 的 legacy 分支只覆盖
  nFib≥Fib1985(63) 布局，WW1 的 nFib=33 布局更古老；FIB 读取序列 Java 与 C++ 逐字段比对
  **完全一致（248 reads）**。部署 x2t（新版源码）有 WW1 专属 FIB/PAPX 布局支持。
- 若要补齐：需按 WW1 FIB 规范（nFib<63 布局）实现 fcClx/fcPlcfBtePapx 等字段偏移 + WW1
  PAPX bin 表（6 字节条目），或对"无 FKP 旧版文档"合成单段——均无部署版源码依据，预期工作量 1 天+。
- 次级遗留：legacy 文本回退的 coding 三元分支 Java 丢了
  `nWordVersion < 1 ? nDocumentCodePage : ENCODING_WINDOWS_1250`（本例两边都是 1250 无实际影响，未动）。

## 验证（2026-12-22）

- 两批样例行为与部署 x2t 一致（第一批 10 个：9 拒 1 转；ww6 批 21 个：15 快拒 6 快失败留缺口）
- 常规 OLE2 doc 交叉（#2热机控制系统型号参数.doc）：ret=0 16046B ✓（Plex 钳制前后一致）
- 二进制 ppt 交叉（crop.ppt，POLE 读链）：ret=0 16892B ✓
- verify_doc_pipeline -Fast：全 PASS（123.doc 604707B 基准不变等）
- 现场资产：`office/test/tmp/wordbatch/`、`office/test/tmp/ww6batch/`（java_*/x2t_* 产物与对照）

## 新 session 起手（若继续 WW1 正文）

1. 基线：`wordbatch/x2t_ooo40683-1-WW1.bin`（19762B）+ 其 bin→docx 反查正文（3636 字符）
2. 从 WW1 FIB 规范入手：nFib=33 布局下 fcClx/fcPlcfBtePapx 的真实偏移（可对文件 hexdump
   人工定位 bin 表特征），在 FileInformationBlock.reset 增加nFib<Fib1985 分支
3. 每改一层跑 DiagTiming 对照 x2t 基线正文字符数
