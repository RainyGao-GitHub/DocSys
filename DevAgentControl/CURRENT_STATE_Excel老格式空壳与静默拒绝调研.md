# CURRENT_STATE_Excel老格式空壳与静默拒绝调研（任务卡）

> 状态：**待开始**（2026-12-24 建卡,源自 Excel无法打开批主目录+子目录核验的遗留项,共 7 文件三类）
> 测试文件：见下分组;x2t 基线 bin 已存 `D:/Dev/DocSys/build-test/excel-xls-diag/x2tbase_*.bin` 与 `x2tsub_*.bin`

## 三组问题

### A. GLOBALS 子流解析失败族（5 文件,x2t 全有真内容）
- 主目录 4：biff5.xls（745B 空 vs x2t 151287B）、chartx.xls、chartx2.xls（vs 6217B）、forum-mso-en4-102737.xls（vs 37962B）;
- pass 目录 1：forcepoint-pivot-1.xls（745B 空 vs x2t 23234B）;
- **共同症状**：`Globals substream detected` 打印后 `proc.mandatory(GlobalsSubstream)` 失败 → "GLOBALS substream hasn't been found in intermediate XML" → 空工作簿;biff5/chartx/chartx2 另有 "Version xls is old !!! - 00000500"（C++ 同样打日志但继续,置 is_older_version=true）;
- **调研方向**：GlobalsSubstream 对老版本记录变体（BIFF5 时代 CODEPAGE/BOF 变体等）的 mandatory 失败点——用 -Xint + 单元化日志定位具体哪条记录 read 失败,对照 9.3.1 `GlobalsSubstream::read` 与 `is_older_version` 分支差异。

### B. OLE 静默拒绝（2 文件,x2t 有真内容）
- pass 目录:ofz14120-1.xls（x2t 30802B）、ofz5527-1.xls（x2t 26454B）;
- **共同症状**：正经 OLE 头（D0CF11E0）但 ret=-2147220732,**日志零输出**（连 StorageIO 错误都没有）——拒绝发生在 StorageIO 之前的某层（疑:加密标志预检/Workbook 流缺失/POLE 流读取空）,与 A 组不同入口;
- **调研方向**：DiagTiming -Xint 步进或加探针定位静默 return 的位置;注意 ofz* 是 OSS-Fuzz 样本,文件小（5-7KB）结构可能非标准。

### C. 假 .xls 扩展（2 文件,格式路由缺口）
- fdo55572-1.xls、tdf158483.xls——实为 **XML Spreadsheet 2003**（`<?xml ... <?mso-application` 头）;
- x2t:fdo55572-1 出 6000B 真内容（x2t 有 XML2003 支持,对应 TCD_XML2XLSX 方向）,tdf158483 只出 651B 空壳;
- **调研方向**：服务端 realSuffix/内容嗅探路由（xls 通道遇到 `<?xml`+mso-application 应转 XML 通道）;Java 侧 XML2XLSX 方向是否已移植待查。

## 环境与命令速查

沿用《CURRENT_STATE_Excel文件无法打开批次.md》全部速查（DiagTiming 258/8194、x2t 在 bin 目录下两参数调用、编译 --release 8、嵌套仓 `src/com/DocSystem/websocket/office` 提交纪律、值语义五类缺陷清单见《OFFICE文件排查方法与经验总结.md》）。

## 验收标准

- A/B 组 7 文件 ret=0 且内容与 x2t 同量级 + 浏览器抽验;C 组 fdo55572-1 路由后转出真内容,tdf158483 与 x2t 空壳同拒则记录;
- 用户手动复核后闭环。
