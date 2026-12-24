# CURRENT_STATE_Excel老格式空壳与静默拒绝调研（任务卡）

> 状态：**进行中（2026-12-24 A组前提大幅修正）**:A 组"GLOBALS 族"5 文件里 **3 个已被图表链 NPE 修复连带复活**（forcepoint-pivot-1→29268B、forum-mso-en4-102737→25727B、连同子目录核验误判"能开"的 forcepoint-selfseriesadd→8842B,均与 x2t 基线同量级;修复=office 嵌套仓 3 处值语义补丁:BiffAttributeSimple_copy 补 oSrc.val 守卫/CFRecordType.getStringById 未知类型返空串/ChartNumNillable.data 值成员初始化+union 拷贝,已部署 dev Tomcat 待用户浏览器复核）;剩 biff5/chartx/chartx2 仍坏但症状已变(致命 NPE 崩溃而非 745B 空壳,见 A 组新注)
> 测试文件：见下分组;x2t 基线 bin 已存 `D:/Dev/DocSys/build-test/excel-xls-diag/x2tbase_*.bin` 与 `x2tsub_*.bin`

## 三组问题

### A. GLOBALS 子流解析失败族（原 5 文件;2026-12-24 修正为 2 存活 + 3 已修/复活）
- ~~主目录 4~~ **修正**：forum-mso-en4-102737 **已复活**（25727B vs x2t 37962B）;biff5/chartx/chartx2 仍坏——**修复补丁后症状变为致命 NPE**（`Exception in thread main java.lang.NullPointerException`,日志无 GLOBALS 报错,行为较旧版 745B 空壳不同,根因待重新定位）;
- ~~pass 目录 1~~ **已复活**：forcepoint-pivot-1（29268B vs x2t 23234B）;另 pass 目录 forcepoint-selfseriesadd（原子目录核验误判"能开",实为同族）**已修复**（8842B,3 sheet Graph1/Graph2/Feuil1+2 chart+数据 vs x2t 6343B;遗留:chart series 引用/缓存值未迁,x2t bin 有 'Feuil1!$E$2:$E$7'+数值,我们 chart1.xml 0 个 ser——图表系列链待续查,症状:CHARTFORMATS 在 ShtProps/AxesUsed/AxisParent 处流位置停在 Begin,Series/Begin/BRAI 等记录被逐个 skip）;
- **关键教训**："GLOBALS substream hasn't been found" 是**回滚性误导错误**——mandatory(xls_document) 链上任意 NPE 都会整体回滚出此报错+空壳 bin（ret=0 假成功）,真根因要开 debug 日志看栈;A 组原"BIFF5 GLOBALS 特性缺口"前提对 3/5 文件不成立;
- **调研方向（剩余 3 文件）**：重跑 debug 日志拿 NPE 栈（biff5/chartx/chartx2 现在直接崩,栈好拿）;若同属值语义家族则继续修,否则才回到 BIFF5 变体特性缺口路线。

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
