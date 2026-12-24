# CURRENT_STATE_ExcelXOR加密裸流支持（任务卡）

> 状态：**待开始**（2026-12-24 建卡,源自 Excel无法打开批 xls 子目录核验的遗留项）
> 归属：**21 个 XOR 加密裸流样本（非 OLE 容器,熵 7.98）,x2t 全部能转真内容（16KB~11.9MB）,我们全部拒绝**
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xls/fail/`（2 个）与 `.../xls/pass/`（19 个 CVE/EDB 系）
> 注意：**pass 目录不代表"能打开"**（用户澄清:Word/PPT 测试语境里 LibreOffice 的 pass=不会引起软件崩溃,不是打开成功）

## 已确认事实（2026-12-24 调研）

1. **文件形态**：非 OLE（头 `999a c34c...`/`191e d1a8...`,非 D0CF11E0/非 PK/非 XML）,熵 7.98=加密存储;fail 组与 pass 组 CVE-2006-3059/3086 文件头完全相同（同一存放方案,疑为防 AV 的加密落盘漏洞样本）;
2. **我们的失败点**：`StorageIO.load() header.id != pole_magic` 直接拒,ret=-2147220732,零异常——**根本没进 BIFF 解析**;
3. **解密器本体已移植**：Java 树已有 `MsBinaryFile/CRYPT/XORCrypt.java`、`XORDecryptor.java`、`CRYPTStatic.java`（C++ 对应 `core/MsBinaryFile/XlsFile/Format/Crypt/XORCrypt.*`）;
4. **OLE 容器内 XOR 链路疑已通**：主目录 `xor.xls`（OLE 容器+XOR 混淆）我们转出 1MB 与 x2t（1.7MB）同量级——但**内容真伪未验**（需抽查 sheet 内容是否为明文而非乱码）;
5. **C++ 裸流检测入口**：`core/Common/OfficeFileFormatChecker2.cpp` 的 `isXlsFlatFormatFile()`——只认**明文 BOF 开头**（09 08/09 04/09 02/09 00 00 04）,识别后 `nFileType = XLS; // without compaund container`。**加密样本头 999a 不匹配此规则**,x2t 究竟从哪条路识别它们**尚未查清**（候选:x2t 双参数调用按扩展名 .xls 强制 from=XLS 绕过嗅探 → CXlsFile 读取层对非 OLE 有 fallback → 流内 FILEPASS 记录触发 XORDecryptor;需读 `XlsConverter.cpp` 构造/`WorkbookStreamObject` 读取入口验证）;
6. 主目录裸 BIFF 流 2 个（tdf72470/tdf144732,明文 09 08 头）也在同一入口缺口里,但 x2t 对它们只有空壳(2217/2001B)——优先级低于加密组。

## 工作流程

1. 摸清 x2t 对 999a 头文件的识别与进入路径（可先用 x2t 转 `pass/CVE-2006-3086-1.xls` 配 procmon/日志,或直接读 9.3.1 源码 ConvertXls2Xlsx 入口链）;
2. 确认 Java 侧缺口清单：非 OLE 裸流入口（StorageIO 拒绝之前的分流）? 整流前置 XOR 解密? FILEPASS→XORDecryptor 接线是否完整?
3. 按 9.3.1 基线补齐（注意验收:加密样本预期解出明文内容,与 x2t 产物对照）;
4. 全组 21+2 文件复跑 ret=0 + 内容抽验 + 浏览器验证。

## 环境与命令速查

沿用《CURRENT_STATE_Excel文件无法打开批次.md》全部速查（DiagTiming 跑法 258/8194、x2t 必须在其 bin 目录下跑且两参数独立 argv、编译 --release 8、嵌套仓提交纪律）;样本基线 bin 已存 `D:/Dev/DocSys/build-test/excel-xls-diag/x2tsub_*.bin`。

## 验收标准

- 21 个加密样本 ret=0 且内容与 x2t 产物同量级（明文可读,非乱码）;浏览器抽验每类至少 1 个;
- 裸 BIFF 流 2 个与 x2t 对照判定（x2t 也空则合理同拒,记录即可）;
- 用户手动复核后闭环。
