# CURRENT_STATE_Excel文件无法打开批次（任务卡）

> 状态：**待开始**（2026-12-23 建卡;Word 三批已全部闭环,Excel 是新战场）
> 归属：**xlsx 通道(7 文件,OOXML 解析) + xls 通道(39 文件,BIFF 二进制解析)——用户定向:两个通道分开处理、分开解决,不要混在一个批次里**
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xlsx/`（7 个）与 `.../xls/`（39 个）;顶层"已修复/"是用户已验证通过的,不要再测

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
