# CURRENT_STATE_ExcelXOR加密裸流支持（任务卡）

> 状态：**闭环（2026-12-24 用户确认）**:结论与 Word/PPT 批加密样本一致——21 加密裸流 = 合理拒绝,用户确认后将 21 文件（fail 2 + pass 19）移入 `无法修复/`（该目录已有 Word 批 xlsx CVE-2017-0199 加密对与残缺 fuzz,口径统一）。零代码改动
> 归属：**21 个 XOR 加密裸流样本（非 OLE 容器,熵 7.98）**+连带核验 2 个明文裸 BIFF 流
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xls/fail/`（2 个）与 `.../xls/pass/`（19 个 CVE/EDB 系）
> 注意：**pass 目录不代表"能打开"**（用户澄清:Word/PPT 测试语境里 LibreOffice 的 pass=不会引起软件崩溃,不是打开成功）

## 终局结论（2026-12-24 全链路实测+源码核验）

1. **"x2t 全能转真内容"是假象**：之前 x2tsub_*.bin(16KB~11.9MB)全部产自 **2-argv 自动模式**,该模式下非 OLE 非 PK 文件按扩展名 `.xls` 兜底成 **SPREADSHEET_CSV**（9.3.1 `OfficeFileFormatChecker2.cpp:974`）,把加密二进制当 CSV 文本逐格转义——bin 里字符串全是乱码碎片（'f1  .'/'rt b:>'/'i! 4hV'/Courier New 文本格),**同密钥组样本乱码串完全相同**（共享加密前缀的转义）,bin/源尺寸恒定比率 **5.4~5.8×**（二进制→UTF-16 文本格转义特征）。抽验 CVE-2006-3086-1/EDB-22330-1/CVE-2010-0822-1/EDB-39398-1（两种密钥组）全部如此;
2. **x2t 真 XLS 通道同拒**：XML 参数强制 from=258(XLS)→to=8194(bin) 跑 CVE-2006-3086-1 与 EDB-39398-1 均 **exit=89 零产物**（还存 origin.xls 错误副本）。9.3.1 源码链：非 OLE → `XlsConverter` 构造里 `CompoundFile.isError()` → `FileStreamCacheReader` 裸流按记录解析 → 999a 头=未知记录类型逐个跳过 → `proc.mandatory(WorksheetSubstream)` 失败 → 构造 return（xlsx_context null）→ `AVS_ERROR_FILEFORMAT`（`XlsConverter.cpp:156-199,430-436`）;
3. **加密裸流本就无解密路径**：XOR/RC4 解密只接在 **OLE 流通道**（`CFRecord(CFStreamPtr)` 构造按 `global_info->decryptor` 解密,`FilePass::readFields` 建解密器——前提 FILEPASS 记录以明文到达）;文件版构造 `CFRecord(CFileBinary&)`（裸流用）**两边（C++/Java）都没有解密调用**。且这批样本从第 0 字节起全加密（BOF 都不可读,非标准 FILEPASS 混淆方案,疑为防 AV 的整文件加密落盘）,任何标准路径都进不了 BIFF 解析;
4. **Java 侧行为等价**：23 文件（21 加密+2 明文裸流）DiagTiming 复跑全部 `ret=-2147220732、零异常、0 秒、无产物`;裸流回退 `FileStreamCacheReader` 早已忠实移植（`XlsConverter.java:823`,含 WorksheetSubstream mandatory 失败即 return 语义）;
5. **OLE 容器内 XOR 链路实证完好（原卡事实#4 闭环）**：xor.xls（已被用户移入 `已修复/`）复跑 `ret=0、2s、1040402B`,bin 内容为**真明文**（'Calc Formula Engine Calculation Test Document'/'WARNING!'/'Problem Description'...）,与 x2t 产物同源内容——FILEPASS→XORDecryptor 接线正常,明文非乱码;
6. **2 个明文裸 BIFF 流（tdf72470=BIFF2 `0900`/tdf144732=BIFF8 `0908`）**：x2t 仅出近空壳（2217/2001B,90B/266B 截断残缺样本,无有效内容）,按卡内预案"合理同拒,记录即可"。真 x2t 对齐需补裸流入口的空壳产出（与 biff5 GLOBALS 族同类通道级缺口,做特性时一并考虑,本卡不阻塞）。

### 新增陷阱（后续 x2t 对照必读）

- **x2t 2-argv 自动模式不可用于"能不能转"判定**：`.xls` 扩展兜底走 CSV 通道,任何二进制垃圾都"成功"出乱码 bin（bin/源≈5.4~5.8× 恒比率为特征指纹）。**正确对照姿势 = XML 参数文件强制格式**（`<m_nFormatFrom>258</m_nFormatFrom>` 等,样例存 `D:/Dev/DocSys/build-test/xor-flat/t3/p.xml`）;
- 自动模式不认 `.xls→.xlsx`/`.bin→.xlsx` 方向（exit=88 "Couldn't automatically recognize"）,`.xls→.bin` 认——方向表按扩展名登记;
- **CommonBase.fopen 返回 null 无守卫**：文件不存在时 `StorageIO.load()` 325 行 `file.length()` 抛 NPE（C++ 同款守卫也被注释,但 ifstream 软失败不出事;Java 靠上游 catch 兜住映射错误码,行为可接受,仅记录）。本次即因 xor.xls 被移走差点误判"回归";
- DOCY;v5(文档 bin)≠XLSY;v2/v10(表格 bin):7.0.1 自动模式对这批出的是 DOCY(CSV 文本格转义载体),真表格转换出 XLSY——看 bin 头即可速判真假。

## 已确认事实（2026-12-24 调研,含修正）

1. **文件形态**：非 OLE（头 `999a c34c...`/`191e d1a8...`,非 D0CF11E0/非 PK/非 XML）,熵 7.98=加密存储;fail 组与 pass 组 CVE-2006-3059/3086 文件头完全相同,同密钥组前 0x30 字节完全一致（=16 字节循环 XOR 密钥特征,0x30 恰 3 个密钥周期）;EDB-39398 为另一把密钥。~~疑为防 AV 的加密落盘漏洞样本~~ **确认为整文件加密,无明文 BOF/FILEPASS 可达**;
2. **我们的失败点**：`StorageIO.load() header.id != pole_magic` → 非 OLE → 裸流回退解析垃圾记录失败 → `ret=-2147220732`,零异常——**与 x2t 强制 XLS 通道行为等价（原卡误判为单方面缺口）**;
3. **解密器本体已移植**：Java 树已有 `MsBinaryFile/CRYPT/XORCrypt.java`、`XORDecryptor.java`、`CRYPTStatic.java`,且 OLE 通道接线实证可用（见终局结论 5）;
4. ~~OLE 容器内 XOR 链路疑已通,内容真伪未验~~ **已验真**（终局结论 5）;
5. ~~x2t 识别路径待查~~ **已查清**（终局结论 1/2）:不存在加密裸流识别/解密路径,自动模式"能转"是 CSV 兜底假象;
6. 主目录裸 BIFF 流 2 个处理结论见终局结论 6。

## 复现与证据

- 测试产物与日志：`D:/Dev/DocSys/build-test/xor-flat/`（t1 自动模式 bin/t3,t6 强制 XML/java-out/logs 23 文件日志）;
- 强制格式 XML 样例：`D:/Dev/DocSys/build-test/xor-flat/t3/p.xml`（from=258 to=8194）;
- 历史 x2tsub_*.bin（乱码假象组）仍在 `D:/Dev/DocSys/build-test/excel-xls-diag/`。

## 验收标准（按终局结论修订,2026-12-24;当日全部达成）

- ~~21 个加密样本 ret=0 且内容与 x2t 产物同量级~~ → **21 个加密样本与 x2t 强制 XLS 通道等价拒绝（ret=错误码、零异常、零产物）——已达成**;
- 裸 BIFF 流 2 个与 x2t 对照判定 → **x2t 仅近空壳,合理同拒,已记录——已达成**;
- xor.xls OLE+XOR 内容真伪抽验 → **真明文,已达成**;
- 用户手动复核 → **已确认（与 Word/PPT 加密样本结论一致）,用户移 21 文件入 `无法修复/`——闭环**。
