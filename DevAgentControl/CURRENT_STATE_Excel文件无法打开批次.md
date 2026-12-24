# CURRENT_STATE_Excel文件无法打开批次（任务卡）

> 状态：**全部终态(2026-12-23)。xlsx 7 文件闭环(office仓 a7f59abf2,用户验证);xls 31 文件修复(office仓 a692550e9,用户复测已移入已修复/);剩 8 文件核验确认当前打不开(见下),用户将移入无法修复/**
> 归属：**xlsx 通道(7 文件,OOXML 解析) + xls 通道(39 文件,BIFF 二进制解析)——用户定向:两个通道分开处理、分开解决,不要混在一个批次里**
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xlsx/`（7 个）与 `.../xls/`（39 个）;顶层"已修复/"是用户已验证通过的,不要再测
>
> **仓库纪律(2026-12-23 用户定向)**:office 代码唯一受控处 = `D:/Dev/DocSys/src/com/DocSystem/websocket/office`(**嵌套独立 git 仓**,须进入该目录 commit/查历史,远端 gitee DocSys-Office);`D:/Dev/DocSys-Office` 旧克隆已弃用待删(历史备份:`D:/Dev/DocSys-Office-backup-20261223.bundle`)。本卡 Excel 批提交号 a7f59abf2(xlsx)/a692550e9(xls)均为嵌套仓提交

## xlsx 通道结论（已闭环,2026-12-23;office仓(嵌套仓 src/com/DocSystem/websocket/office) a7f59abf2,用户手动验证通过）

7 文件 → 4 簇,3 根因修复 + 2 合理拒绝:
1. **ZLibZipUtils.UnzipToDir 重写**:旧实现流式 ZipInputStream 读本地头,C++ 基线(minizip)按**中央目录**迭代——遇 (a)0字节 deflate 伪目录条目(无尾斜杠,如 tdf124525 的 `_rels`)(b)本地头带数据描述符(flag bit3,different-column-width)抛 "invalid stored block lengths",前者整包失败、后者**静默截断**(4/10 条目,879B 假 bin)。改 java.util.zip.ZipFile(CD 读法,JDK8 实测两文件全条目可读);另加**确定性增强**:0字节无斜杠条目若为其它条目路径前缀→按目录处理(C++ minizip 落成同名文件后其下所有文件被静默丢弃,这正是 x2t 对 tdf124525 出 651B 空壳的机理;Excel/python 均按目录理解)。
2. **MemoryStream.ReadBytes 无符号回绕**:流读穿后 C++ `m_Size-m_Position` 无符号回绕成巨大值→越界读垃圾不崩;Java 负数→arraycopy 负长度 AIOOBE。等价修复:负差视为"读满 count"(位置推进同 C++),越界内容以 0 填充。activex_checkbox/tdf111980。
3. **CCell.parseRefA atoi 语义**:C++ `atoi("1_1")`=1 从不抛;Integer.parseInt 抛 NumberFormatException 中断转换(tdf122336 的非法引用 `r="1_1"`,LO 老 bug 导出物)。两个重载都改为 atoiFrom 截断语义。
4. **CVE-2017-0199-1/2 合理拒绝**:熵 7.96 加密存储、全文件无 PK/OLE 魔数,x2t 7.0.1 同拒(exit 88);服务端 ret=错误码零异常,前端表现与 Word 批加密样本一致(等待态)。
- 验证:5/5 ret=0 零异常,bin 尺寸与 x2t 同量级(tdf124525 13077B **优于 x2t 空壳**);浏览器抽验 tdf124525(Sheet1/2/3 页签)/tdf111980/tdf122336(内容"Uitvoeringsdatum"可见)全开;docx/xlsx 正常文件回归通过(UnzipToDir 共享路径)。
- **x2t.exe 调用陷阱**:必须在自身 bin 目录下运行(找 DoctRenderer.config),否则好文件也只出 651B 全零空壳且 exit=0;参数是**两个独立 argv**(src dst fontdir),不是 "src;dst"。

## xls 通道进展（31/39 已修复,2026-12-23;office仓 a692550e9;已部署 dev Tomcat 25 类 md5 回验）

39 文件 → 9 簇,8 根因全部是移植缺陷(五类值语义家族为主),31 文件 ret=0 零异常:
1. **BiffString.str_ 无初始化**(C++ std::wstring 默认空串;Java null):`value().isEmpty()` 系列 NPE——PIVOTVIEW.serialize 的 stError(透视表 7 文件+forum-mso-en4-243595/147004/258437+tdf112501)。
2. **CellRangeRef/CellRef.to_string_cache 同病**+**clear() 被译成 `= null`**(应为 `= ""`,3+5 处):PtgRefN/ref.toString 链。
3. **_drawing_state 系列值成员漏构造**(C++ ctor 语义):`_line.fill`(_line() ctor: fill.color 黑色/join=-1/endcap=-1)、`_anchor.absolute`、`_shadow.color/highlight`(0x7f 灰)、`_text.margins`(lr=0x16530/tb=0xb298)及 content/style 等空串——set_line_color/set_sheet_anchor/set_shadow_color 9+5 文件 NPE 簇。
4. **_color.sRGB 无初始化**:同族。
5. **external_items.add_control_props/add_control_activeX 的 wstring& 出参丢失**(Java String 不可变,调用方 target 恒空):rels 指向 `ctrlProps/` 无文件名→ctrlProp 文件打开失败→WriteControls 的 m_oFormControlPr null→NPE;activeX bin 同病。改 String[] 单元素数组传出。**同族潜在缺陷:find_image 的 oox_target/isInternal 出参也未传出(未修,无实证崩溃)。
6. **GlobalsSubstream Vector setSize 填 null**(C++ vector<wstring>(n) 填空串):PtgNameX.assemble 取元素 isEmpty() NPE;另 PtgName.ptg/ParsedFormula 栈顶 null 归一、_xti.link/SUPBOOK.sExternPathLink 空串化。
7. **TxO 两处 substr(pos,count) 误译 substring(begin,end-begin)**(Word 批同款陷阱):SIOOBE -4/-34;**FormatRun.ich unsigned short 误用 Java short**(0xFFDE→-34),改 int + `&0xFFFF`(注意:字段类型改动需重编所有引用类,否则 NoSuchFieldError)。
8. **XlsConverter 漏译 `if (!obj) continue;` 守卫**(C++ 1274 有,Java 丢):pictureOrder obj null NPE;xlsx_drawing_context.serialize_text 的 else 块 10 处属性误写外层已闭节点(C++ CP_XML_ATTR 宏打最内层开放节点;Java 子节点开立会终结父节点开标签→"Tag already closed")。
- **xor.xls 判定反转**:任务卡预期合理拒绝,实测 **x2t 也转出 1.7MB**(BIFF XOR 混淆无需密码即可解);我们修后转出 1MB,与 x2t 一致,不是拒绝项。
- 回归:xlsx 通道 7 文件复跑不受影响;docx 2 样本正常。

### 遗留项分流（2026-12-24 建三张独立任务卡,后续在各自卡内推进）

- 《CURRENT_STATE_ExcelXOR加密裸流支持.md》——**已闭环（2026-12-24 用户确认）**:21 加密裸流样本（fail 2+pass 19）=合理拒绝,与 x2t 强制 XLS 通道等价（自动模式"能转"=CSV 兜底乱码假象,x2t 对照必须用 XML 参数强制格式,勿用 2-argv）;用户已确认移入 无法修复/（与 Word/PPT 加密样本口径一致）;xor.xls OLE+XOR 内容已验真明文;**注意:pass 目录≠能打开（LibreOffice 语境 pass=不引起崩溃,用户澄清）**;
- 《CURRENT_STATE_Excel老格式空壳与静默拒绝调研.md》——GLOBALS 族 5（biff5/chartx/chartx2/102737/forcepoint-pivot-1）+ OLE 静默拒 2（ofz14120/ofz5527）+ 假 .xls 路由 2（fdo55572-1/tdf158483）;
- 《CURRENT_STATE_Excel转换挂死forum-mso-de-48440.md》——挂死 20+ 分钟 vs x2t 秒转;独立分析不混做;连带 70G 日志源头治理。

### xls 子目录核验（fail/pass/长时间无法打开,34 文件,2026-12-24 复跑+x2t 对照）

用户要求核验三个历史分类子目录,结论(2026-12-24 修正):~~1 能开 + 33 打不开~~ **0 能开 + 34 打不开(当时口径)**——"能开 1:forcepoint-selfseriesadd(4508B 真内容)"系**误判**:4508B bin 只有样式表,bin 回读 worksheets=0,浏览器实测打不开(用户复测反馈);根因=图表链 NPE 回滚(见下"selfseriesadd 修复"),同日修复后转出 8842B 真内容(3 sheet+2 chart+数据):
- **forcepoint-selfseriesadd 修复(2026-12-24,3 处值语义,office 嵌套仓提交 b895c0161;用户浏览器验证 3 文件全开已移 已修复/)**:①BiffAttributeSimple_copy 补 oSrc.val 守卫(C++ boost::optional 值成员永有效;Fbi.ifnt 裸 new 未走 Init 链,clone 模板路径 copyVal NPE);②CFRecordType.getStringById 未知记录类型返空串(C++ std::map::operator[] 语义,Java null 致 rec_name.length() NPE);③ChartNumNillable.data 值成员初始化+copy 补 union 拷贝(C++ union 值成员);**连带复活老格式卡 A 组 3 文件**(forcepoint-pivot-1 29268B/forum-mso-en4-102737 25727B/selfseriesadd 8842B);遗留:chart series 引用未迁(详见老格式卡);
- **核验方法论教训**:bin 尺寸+样式串≠真内容(数字格式/字体名来自 GLOBALS FORMATTING,部分解析即可带出);验真须查 worksheets(回读工具 `office test DiagXlsBinRoundtrip` 已建:bin→xlsx 看 m_arWorksheets.size)或浏览器实测;"GLOBALS substream hasn't been found"是回滚性误导错误;
- **XOR 加密裸流 21**(fail 2 + pass CVE/EDB 19):熵 7.98 非 OLE,我们 StorageIO 拒;~~x2t 全能转真内容~~ **2026-12-24 推翻:那批 bin 是 2-argv 自动模式 CSV 兜底乱码假象(bin/源恒比 5.4~5.8×);强制 from=258 时 x2t 同拒(exit=89 零产物)=合理拒绝,详见 XOR 加密裸流卡终局结论**;
- **GLOBALS 族空壳 1**:forcepoint-pivot-1(OLE,745B 空 vs x2t 23234B),同 biff5 族;
- **OLE 静默拒绝 2**:ofz14120-1/ofz5527-1(正 OLE 头但零日志拒,x2t 30802/26454B)——**第三类缺口待查**;
- **残缺 fuzz 8**:crash-2/3/4/5/6、ofz49713/14101/20904——x2t 也只有空壳(1004~1865B),无有效内容;
- **转换挂死 1:forum-mso-de-48440**——Java 转换 20+ 分钟未完成(日志停在 record skipped 循环),x2t 秒转 56534B;**真性能缺陷(疑似死循环),与 Word 批 Defender 首扫假象不同性质,后续应单独排查**。

### xls 通道遗留（8 文件,已核验确认打不开,移入无法修复/;2026-12-23 复跑+用户浏览器实测双重确认）

**归档说明**:前 5 个 x2t 能转(本轮无法修复,非永久——BIFF5 GLOBALS 解析与 XML2003 路由两个特性缺口,做特性时可捞回重测);后 3 个 x2t 也只有空内容(截断/残缺样本)。

- **BIFF5/老版本 GLOBALS 族 4**:biff5(745B 空壳 vs x2t 151287B)、chartx、chartx2(vs 6217B)、forum-mso-en4-102737(vs 37962B)——`proc.mandatory(GlobalsSubstream)` 失败→"GLOBALS substream hasn't been found",BIFF5 记录变体支持是特性级缺口;
- **假 .xls 扩展 2**:fdo55572-1、tdf158483 实为 **XML Spreadsheet 2003**(`<?xml...<?mso-application`),需格式路由到 XML 通道(x2t 对前者 6000B、后者 651B 空壳);
- **裸 BIFF 流 2 —— 已全部修复（2026-12-24 晚,嵌套仓 e6577d430+e48f50ab6,用户浏览器验证通过,Excel 测试样例批次收官）**:tdf72470(90B 裸 BIFF2)、tdf144732(266B 裸 BIFF8/sheetjs 生成)非 OLE 容器;~~x2t 出 2217/2001B 近空壳~~ 系 2-argv 自动模式 CSV 兜底假象,强制 from=258 实测:tdf144732 x2t 出 1246B 真内容、tdf72470 x2t 拒(exit=89)。**7 处缺陷链修复**:①FileStreamCacheReader.file_ 值成员初始化被注释→入口 NPE;②CFRecord(CFileBinary) 构造器 C++ `pos+4<=size` 误译成 `<`→最后一条记录永远读不到→type 0x0000 空记录无限循环(2.4万+轮,debug 日志爆 82MB);③同处 type_id_(rt_EOF) 成员初始化漏译;④isEOF 逻辑反转(!size→!=0);⑤docProps_files app/core_content_ 裸 null(C++ wstring 默认空串,裸流无 SummaryInformation)→write NPE;⑥CodePageMapper codepage 0(裸流分支默认)抛 UnsupportedCharsetException,C++ 是 locale 回退从不抛→补回退链(0→默认字符集,未知→cp 别名→默认);⑦Xnum_copy 漏拷 union 8 字节 buf→所有 NUMBER 单元格克隆后 double 恒 0(全局性,此前文件碰巧用 RK 记录未暴露);另 tdf72470 追加:BIFF2 DIMENSIONS 记录类型 0x0000 与 WorksheetSubstream 循环哨兵 rt_NONE 撞型→解析提前终止(C++ 同,=x2t 不支持 BIFF2 的原因),Version==0x0200 时跳过该记录继续。tdf144732 回读 10 单元格+8 字符串与 x2t 完全一致(41689.4375/3.14159 真值);tdf72470 回读 3 行(name/阿拉伯文按声明 codepage 1256/空串——用户本机 Excel 显示"糜汮 walid"系 BIFF2 走系统 GBK 的另一种诠释,tdf724472 样本即阿语测试件,我们与 C++ 一致按声明码页);已知差异:首个 Label 之前的 NUMBER/BOOLERR 记录被丢(x2t 9.3.1 的 WorksheetSubstream CELLTABLE 触发 case 不含 rt_Number/rt_BoolErr,忠实移植;仅影响 sheetjs 类"无 ROW 记录"非常规文件);51 文件回归基线全部精确一致;附带工具:test/DiagRawBiffRecords(裸流记录逐条打印探针)。


## 基线纪律（用户定向,长期有效,沿用 Word 批）

- **Java 转换器行为基线 = study v9.3.1 源码**（`D:/Dev/onlyoffice-study/core/`）;部署 x2t.exe=7.0.1.37 是老版,行为不一致时优先 9.3.1;
- 仅当出现**前端兼容性问题**（浏览器打不开/卡死）才参照 7.0.1 逻辑做兼容;
- 前车之鉴（tdf99631 卡死）:**9.3.1 新增写入行为落地前必须确认部署前端 sdkjs 7.0.1 读得懂**;Excel 侧尤其注意 chart/透视表等新增 bin 记录。

## 文件清单

### xlsx 通道（7 个,先做）
CVE-2017-0199-1.xlsx、CVE-2017-0199-2.xlsx（exploit 样本,含 OLE/external link）、activex_checkbox.xlsx、different-column-width-excel2010.xlsx、tdf111980_radioButtons.xlsx、tdf122336.xlsx、tdf124525.xlsx

### xls 通道（39 个,后做）
- BIFF5 老格式:biff5.xls
- 图表:chartx.xls、chartx2.xls、embedded-chart.xls
- 透视表 7 个:pivot-getpivotdata、pivot_row_header、pivottable_{bool,date,double,string}_field_filter、pivottable_dates_grouping
- 论坛样本 9 个:forum-{en-29552,fr-59757,mso-de-37362,mso-en4-102737/109082/147004/243595/258437}、fdo55572-1
- 控件/形状:tdf79542_radioGroupBox、tdf170285_controlsInGroupShape、hiddenShape、emptyAnchor(229KB)、activex 系
- 其它:cell-borders、cell-multi-line、cellformat、external_named_function、file-with-png-image、named-ranges-global、pictureOrder、sumproductTest、tdf112501、tdf120177、tdf158483、universal-content
- 极小/特殊:tdf72470.xls(90B)、tdf144732.xls(266B)——可能是截断/残缺样本
- **xor.xls(972KB)——文件名暗示 XOR 混淆加密(BIFF 老加密),预期合理拒绝,参照 Word 批 Encrypted 判定**

## 工作流程（Word 三批验证过的闭环,照抄）

1. **批量复现**：DiagTiming 逐个跑,收 `ret=`+异常栈,按异常聚类(Word 批 16 文件聚成 8 根因,效率关键);
2. **-Xint 精确栈**(JIT 内联会偏移行号);
3. **对照 9.3.1 源码定位**:xlsx 侧 C++ 在 `core/OOXML/Spreadsheet/`,xls 侧在 `core/MsBinaryFile/Xls/`(XLS 包 Java 侧已在 4320d794b 做过 ~1300 处值语义批量修复+chart 链路修通,存量缺陷应比 Word 的 DocFile 少,但通道级 bug 可能仍在);
4. 修复(五类值语义缺陷+语义级 bug 分类见《OFFICE文件排查方法与经验总结.md》);
5. 全批复跑 ret=0 + 零异常 → 部署 → 浏览器抽验 → 提交 → 更新任务卡。

## 环境与命令速查（完整继承,含 Word 批全部陷阱）

### 跑法（关键:Excel 必须显式覆盖格式!DiagTiming.detectFormat 只认 DOC/DOCX 魔数,PK 头会被误判成 DOCX=65）
```bash
CP="D:/Dev/DocSys/src/com/DocSystem/websocket/office/test/bin;D:/Dev/DocSys/WebRoot/WEB-INF/classes;D:/Dev/DocSys/WebRoot/WEB-INF/lib/*"
# xlsx: from=257(0x101) to=8194(0x2002 CANVAS_EXCEL)   xls: from=258(0x102) to=8194
java -cp "$CP" com.DocSystem.websocket.office.test.DiagTiming "C:/.../xxx.xlsx" "<outDir>/" "" "D:/Dev/DocSys/WebRoot/web/static/office-editor/server/FileConverter/bin/" 257 8194
# 第3参占位(notemp)、第4参字体目录、第5/6参十进制覆盖 from/to;xlsx→257 8194,xls→258 8194
```

### 编译（必须 --release 8:运行时 JDK8,javac 是 JDK17）
```bash
"/c/Program Files/Eclipse Adoptium/jdk-17.0.17.10-hotspot/bin/javac.exe" --release 8 -encoding UTF-8 -nowarn \
  -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*" -d WebRoot/WEB-INF/classes <files...>
# 错误数必须看重定向日志grep(勿用管道$?);中文错误GBK编码
```

### 部署 dev Tomcat（服务在跑,8100）
- webapp:`C:/TomcatForDocSysDev/docsys/tomcat/webapps/DocSystem`;
- **拷 class 严禁 `Foo*.class` 通配**(会拿 FooFactory.class 覆盖 Foo.class→NoClassDefFoundError,Word 批实测踩过):逐 basename 拷贝+md5 回验;
- 生效:touch `WEB-INF/web.xml` 触发重载(~30-45s),curl 轮询 200;
- 测前清 bin 缓存:`rm -rf /c/DocSysReposes/1/data/OfficeEdit/*`;
- 浏览器验证:僵死标签 evaluate/snapshot 会全超时,**开新标签**重走导航。

### 诊断陷阱（全部实战验证过）
- **孤立 `\r` 行号陷阱**:源码含 lone CR 时 javac 把它当换行,栈行号≠grep 物理行(换算:物理行号前的`\n`数+lone`\r`数);
- **arraycopy count=0 陷阱**:srcPos 越界时 count=0 照样抛 AIOOBE,钳位后仍需 `if(count>0)` 守卫;
- **uint64→long**:负 pos/seek 在 C++ 无符号下变巨大值被守卫拦截返回 0,Java 有符号除法骗过守卫(StreamIO pos<0 已修,其它 POLE/XLS 位置照此思路);
- **byte≠unsigned char**:生成代码的 byte 读表字段,≥0x80 变负,`& 0xFF` 无符号化;
- **RECORD_LOAD_ANY_DATA/值成员漏 new**:XLS 包已批量修过,但新位置照五类缺陷清单查;
- x2t.exe 退出码不可靠看产物;Defender 首扫 20s/文件属正常(同 hash 二次不扫);
- 毒 class:MsBinaryFile/CRYPT/BinaryCodec_RCF.java 不可重编译(编译列表 grep -v 排除)。

### 参照与环境
- 9.3.1 study 源码:`D:/Dev/onlyoffice-study/core/`(XLSX: OOXML/Spreadsheet;XLS: MsBinaryFile/Xls);
- x2t.exe 基线(仅行为参考):`WebRoot/web/static/office-editor/server/FileConverter/bin/`;
- 经验总结:DevAgentControl/OFFICE文件排查方法与经验总结.md(六节起为五类值语义缺陷+工具坑);
- Word 批完整实录:CURRENT_STATE_Word长时间打不开与漏测批次.md(三批,提交 4320d794b/8f99ebc36/83cc92a6f)。

## 验收标准（沿用 Word 批）

- 全批 ret=0、bin 生成、零异常(含被 catch 吞的——grep 运行输出 Exception 计数);
- 浏览器抽验每根因簇至少 1 个,编辑器完整渲染(菜单/页签可见);
- 加密/损坏样本(xor.xls、90B/266B 截断样本)允许合理拒绝,但需与 x2t 对照判定并记录;
- 用户手动复核全批后才算闭环。
