# CURRENT_STATE_Excel老格式空壳与静默拒绝调研（任务卡）

> 状态：**A 组全部修复用户浏览器复测通过（2026-12-24 收官,嵌套仓 864af0737+e6577d430+e48f50ab6）**:第一批(biff5 族,4 处)=loadAnyData 基本类型归一+越界零值/Font/FontInfo;biff5=114105B(1859 值+341 公式);第二批(chartx 族图表丢失,6 处)=Obj_old_version.name 初始化/CHART_copy mso_drawing_ 共享拷贝/PtgArea3d ixti≥0 守卫/CRT m_DROPBAR 定长数组语义/xlsx_drawing_context.set_name 控制字符清洗;**第三批系列引用(chartx 图有框无内容终环)**=PtgArea3d BIFF5 分支 `ixals==0xffff` 恒 false(short -1 vs int 65535 无符号比较误译)→系列 c:f 引用全空,修为 `(short)0xffff` 后公式拼出 Лист1!$B$2:$B$5 等,柱状图内容用户确认可见;同日另修裸流族 7+1 处(见父卡"裸 BIFF 流"条,tdf144732/tdf72470);51 文件回归基线精确一致;遗留已知:c:v 缓存值未迁(x2t bin 有,编辑器按引用重算可兜);剩:B 组 ofz 2+C 组 XML2003 2 待推进
> 测试文件：见下分组;x2t 基线 bin 已存 `D:/Dev/DocSys/build-test/excel-xls-diag/x2tbase_*.bin` 与 `x2tsub_*.bin`

## 三组问题

### A. GLOBALS 子流解析失败族（原 5 文件;2026-12-24 两轮修复后:8 文件全复活,待复测闭环）
- **第一轮（3 文件,用户验证+移已修复,提交 b895c0161）**：forcepoint-pivot-1(29268B)、forum-mso-en4-102737(25727B)、forcepoint-selfseriesadd(8842B)——图表链 3 处值语义(BiffAttributeSimple_copy oSrc.val 守卫/CFRecordType.getStringById 空串/ChartNumNillable.data 初始化);
- **第二轮（2026-12-24 下午,biff5 族 3 文件全修,待用户复测）**:
  - **总根因①(最重):CFRecord.loadAnyData 不认基本类型 Class**——生成代码存在 `loadAnyData(byte.class,1)` 调用(ShortXLAnsiString.load_ 的 cch 读等 BIFF5 路径),方法只匹配包装类 Byte.class→永远走"Type not supported"返 null→`(byte)null` 强转 NPE→**BIFF5 字符串记录(Label/Style/WriteAccess 系)从未成功解析过**;修复=入口归一化 byte/short/int/long/float/double/char/boolean→包装类;
  - **总根因②:越界读返 null vs C++ 静默 no-op**——C++ operator>> 忽略 loadAnyData 返回值,checkFitRead 失败(throw 在 9.3.1 被注释)时 val 保持原值继续;Java 返 null 直接 NPE 炸整条记录读链(BIFF5 老文件大量 size=0/变体记录,如本文件 INTERFACEHDR size=0);修复=越界时返类型零值(近似"保持原值");
  - **写阶段崩溃:FontInfo.name/Font.fontName 无默认**——C++ `std::wstring fontName = L"calibri"`(Font.h:82)带默认值,Java 裸 null→FontInfo.serialize 的 name.isEmpty() NPE;修复=补默认;
  - 结果:biff5 745B 空壳→**114105B**(Sheet1/Sheet2,amount1/amount2/sum+E 列 341 个 =C6+D6 公式+1859 值,回读验证);chartx/chartx2 致命 NPE→**5307B**(vs x2t 6217B);
- **A 组定性修正**:原"BIFF5 记录变体=特性级缺口"不成立,8 文件 11 处缺陷全是值语义/误译家族;
- **已知遗留（selfseriesadd 验证时确认）**:chart series 引用/缓存值未迁——x2t bin 有 'Feuil1!$E$2:$E$7'+数值,我们 chart1.xml 0 个 ser;症状:CHARTFORMATS 在 ShtProps/AxesUsed/AxisParent 处流位置停在 Begin,Series/Begin/BRAI 等记录被逐个 skip;图表文件大概率同缺,**做图表系列链时一并查**;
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
