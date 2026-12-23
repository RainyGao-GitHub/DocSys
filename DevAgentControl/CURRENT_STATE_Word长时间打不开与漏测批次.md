# CURRENT_STATE_Word长时间打不开与漏测批次（任务卡）

> 状态：**任务一、任务二、tdf99631 浏览器卡死 全部完成,用户手动复核通过(2026-12-23)**（除 4 个加密文件按预期拒绝外,批内其余文件浏览器全部正常打开;卡死修复已提交 office 仓 8f99ebc36）
> 归属：**docx 转换性能(误报) + embedded OLE 递归转换 chart 缺失(真缺陷,已修) + 漏测批次存量缺陷 6 处(已修) + tdf99631 浏览器卡死(9.3.1 展开记录 vs sdkjs 7.0.1 前端不兼容,已用开关止血)**

## 基线纪律（用户定向,2026-12-23,长期有效）

- **Java 转换器行为基线 = study v9.3.1 源码**(部署 x2t.exe=7.0.1.37 是老版);
- x2t.exe 与 C++ 源码行为不一致时**优先以 9.3.1 为准**;仅当出现前端兼容性问题时才考虑参照 7.0.1 逻辑做兼容(届时可 checkout onlyoffice core v7.0.1 tag);
- ~~部署前端 7.0.1 已认识"embedded 展开内容"的 bin 格式,故展开行为的前端兼容风险低~~ **此论断已被 2026-12-23 实测证伪**:7.0.1 的 x2t.exe 根本不展开 embedded(写短记录),部署前端从未消费过 9.3.1 风格的展开记录 → tdf99631 浏览器卡死(见下节)。**凡 9.3.1 新增写入行为,落地前必须先确认部署前端读得懂**。

## 任务一结论（长时间打不开批,2 文件）

### 性能：非代码缺陷
- 热态(同 JVM 第二次):EE 645ms、tdf99631 1067ms,与 x2t(591/387ms)同量级;
- 首跑(冷进程)~2s;昨日基线 19922ms 为**环境首扫开销**(Defender 实时保护对新解压 .xls/.xlsx 的同步扫描,RealTimeProtectionEnabled=True 已确认;同 hash 二次不扫);
- **待用户确认**：服务端 20s 是否符合"新文档首次转换慢、同文档二次快"模式;若是,建议给 DocSys temp/数据目录加 Defender 排除。

### 产物 2.6 倍差异：embedded OLE 递归转换展开(对齐 9.3.1,保留)+ chart 缺失(已修)
- `COLEObject.toPPTY` 的 "test xls ole_file" 段(9.3.1 有、7.0.1 exe 无)做 embedded .xls→.xlsx 递归转换并把内容展开进 bin——**保留**(开关 `CONVERT_EMBEDDED_OLE_TO_OOXML=true`);
- 真缺陷:Java 的 `ConvertXls2Xlsx` **丢 chart**(embedded Excel Chart 转出无 chart1.xml)→ 本 session 已修,**EE 产物 chart1.xml 5776B vs x2t 单转 5717B,数据点 36/36 完全一致(Jan/Feb/Mar...)**;
- 残余次要差异:styles.xml 24285 vs 18359B(Java 多写部分 numFmt,无内容丢失)、workbook/sheet 尺寸±2%,可后续对照 v9.3.1 源码精修;
- tdf99631 回归:bin 26519B 不变,无退化。

### chart 修复实录（~30 只"打地鼠",按类型归并）
1. **C++ 值语义→Java null 五类批量修**(根因:C++ 成员值语义/智能指针构造即有效,Java 生成代码漏 new):
   - BaseObjectPtr 型成员 copy 改引用赋值(250 处/90 文件,XLS 包);
   - 未初始化集合成员补 new(491+ 处,Vector/Stack/LinkedList/Queue/Map 全类型);
   - `RECORD_LOAD_ANY_DATA(x)` 用到的结构体成员补 new(442 处/280 文件;抽象类 BiffStructure 声明的多态字段除外——readFields 里按类型赋子类);
   - nullable 成员直拷贝 `a.m_pPointer = oSrc.a.m_pPointer` → null 守卫引用赋值(92 处);
   - oox 包 StringWriter/结构成员(_drawing_state/_fill/_color/chart_content 等)补初始化;
2. **逐点修**:LPWideString.is_wide_rec、ParsedFormula.rgcb、Rgce.cce/sequence、GelFrame 的 continue_records Map 语义(C++ operator[] 自动插入空 list→Java get 返回 null)、FillShadeColors.complex、FrtHeaderOld.grbitFrt、_fill 的 _color×2/nullable×4、PtgArea/PtgArea3d 的 **RgceArea XLS/XLSB 同名类 import 混淆**(生成器错 import XLSB 版,area 字段应为 XLS 版;PtgRef3d 有手工修正先例);
3. **语义级修复**:`BinReaderProcessor.checkNextRecord(short,int)` 未覆盖基类 `(int,int)` 签名(重载≠覆盖,虚调用落入基类抛异常)→ 改 int 签名+调用处 short cast;`memset(texture_crop,0,0,4*8)` 字节数/元素数混淆(C++ 4*8 字节=4 个 double);`CellRef` 缺 equals(C++ operator== 只比 row+column,SIIndex.serialize 用 == 恒 false 导致 chart 数据缓存全丢)→ 加 equals 并替换比较;XlsConverter fillColor/fillColorExt case 的 C 风格兄弟类型强转 → 共同基类 OfficeArtFOPTE;
4. **毒 class 案例(坑 21 新证)**:`MsBinaryFile/CRYPT/BinaryCodec_RCF.java` 调 `DigestMD5.Raw/copy`,但源码里 DigestMD5 的这些方法**只在注释块**(classes 里的旧 class 是完整版编译的)——**该文件不能重编译**,guard 批量脚本要排除 CRYPT 目录(已回退)。

## 验证状态
- [x] EE/tdf DiagTiming ret=0,2s/752ms,debug 模式 0 异常;
- [x] EE 产物 entry 级对照:15 entry 中 7 个尺寸接近差异(styles/chart±1%);
- [x] verify_doc_pipeline.ps1 -Fast **全 PASS**(两轮:Binary_rPrWriter 改动后复验含保存链路);
- [x] office 仓已提交:**4320d794b**(948 文件,chart+漏测批次全部修复);
- [x] 主仓 DevAgentControl 文档已更新提交。

## 任务二:漏测批次（已完成判定,2026-12-23）

23 文件 x2t 基线 + Java 对照全跑完,**总判定:19 通过(尺寸±1~7%)/4 加密同拒/4 假扩展通道外/1 Java 优于 x2t**:
- **4 加密 OLE2**:x2t 全拒,Java 4/4 拒(同拒=合理)。其中 **Encrypted_MSO2007 原崩**(旧版加密残留 WordDocument 流名→误入 ww8 解析),已在 `COfficeDocFile.LoadFromFile` 入口加 EncryptionInfo 流检测防御,现优雅返回 -2147216560;
- **19 个真 docx**:首轮 19 个中 **13 过 + 6 崩**,崩因全为存量缺陷,修复 6 处后 **19/19 通过**:
  1. `Binary_rPrWriter` nullable 解引用丢失(C++ `*rPr->m_oShadowExt` 直传 nullable→WriteRecord1 CCE)——**一处修复 19 文件受益**(文字阴影普遍存在);
  2. `PPTXBase.GetColorWithEffect` 的 `substring(pos1+1, pos2-pos1-1)` 误译 C++ `substr(pos,count)` 语义(越界 -6/-7)——fdo80997/tdf81345;
  3. `CSectPrChange.m_pSecPr` 解析 w:sectPr 时未初始化(C++ 构造即 new)——n830205;
  4. `GetDrawingMainProps` 链三处:局部 `strWrapPointsResult=null`(C++ 空串) + `relativeFrom` nullable 空值(C++ operator* 返回空 T)——tdf78902;
  5. `FormFieldData.FFData/HFD` 值成员未初始化 + `CDecimalNumber` 全串 parseInt(C++ stoi 前缀解析,"0.0"→0)——tdf79435_legacyInputFields.doc(ww8);
  6. 同上 MSO2007 加密防御;
- **tdf79435_legacy**:x2t 7.0.1 拒,Java 修后转出 7115B,**FORMTEXT 表单域内容完整**(UTF-16 抽取验证)——按 9.3.1 基线判 Java 优,非缺陷;
- **4 假扩展**(fdo79969_xlsb/xlsm、fdo80523_pptm/sldm):实为 xlsb/xlsm/pptm/sldm 内容,服务端按 realSuffix 走 excel/ppt 通道,**word 通道对其的行为不在本批范围**;注意 xlsm/pptm/sldm 走 word 通道会出"伪成功" bin(内容错位),仅 xlsb 崩——建议服务端 realSuffix 甄别保持健壮(已有先例逻辑)。

## tdf99631 浏览器卡死（已闭环,2026-12-23;用户手动复核通过）

- **现象**：浏览器打开 tdf99631.docx 编辑器灰色空转,整个标签页卡死(domSnapshot/screenshot 双超时=渲染进程忙死)。
- **根因**：**前端不适配,即基线定向时预见的风险成真**。该 docx 内嵌原生 xlsx(MsPackage 路径),9.3.1 的转换逻辑会把 embedded 内容展开写进 bin(styles/xf 区记录,如 PivotStyleLight16 后 0x70 长记录);部署 sdkjs 7.0.1 前端不认识这种结构 → 解析死循环。服务端无卡死(bin 26555B 正常生成交付,卡死纯前端)。
- **证据链**：变体 B(跳过 MsPackage 展开)二分定位正常;字节锚点对比 Heading+310 处发散(Java 展开版写 0x70 长记录 vs x2t 7.0.1 写 0x26 短记录——7.0.1 exe 本就无展开逻辑)。
- **修复**：`COLEObject.java` 新增 `EMBEDDED_MSPACKAGE_EXPAND = false` 开关(带根因注释),MsPackage 展开退回图片+引用(maskFile)呈现,行为与 7.0.1 一致;`CONVERT_EMBEDDED_OLE_TO_OOXML=true` 保留(.xls→.xlsx 递归转换本身不受影响)。
- **终验**：清 bin 缓存后浏览器实测 tdf99631.docx 与 EmbeddedExcelChart.docx 均正常打开、编辑器完整渲染(菜单/字体/页码/缩放俱全);**用户手动复核(2026-12-23):除 4 个 Encrypted_* 按预期拒绝(加密,x2t 同拒)外,批内其余文件浏览器全部正常打开**。
- **后续兼容任务**：前端升级 9.x,或 checkout onlyoffice core 7.0.1 tag 参照 BinXlsxRW 写入器做兼容写入,届时恢复 `EMBEDDED_MSPACKAGE_EXPAND=true`。

## 第三批：根目录 16 文件（已修复+浏览器抽验通过,2026-12-23 晚;office 仓 83cc92a6f）

用户在 rdata/Word文件无法打开/ 根目录新放 16 文件(2 docx + 14 ww8 .doc),Java 全崩,聚类为 **8 根因**,全部按 9.3.1 对照修复:

| # | 根因 | 文件 | 修复 |
|---|---|---|---|
| ① | std 样式名解析:`byte characterCount` 有符号(≥0x80 乘2变负)+截断记录越界读(C++ 越界读垃圾不崩) | fdo68967/tdf106541/tdf112535 | 无符号化+按真实缓冲钳位(含 size 参数被 cbStd 虚高、memcpy count=0 但 srcPos 越界仍抛两层陷阱) |
| ② | `m_textPathStyle` 值语义漏 new(std::wstring 构造即有效) | tdf111480/tdf114308/tdf117885/tdf91687 | VMLShapeMapping_init 补 new |
| ③ | `ShapeType.Textpath` 同上(String 默认 null) | shapes-line-ellipse/tdf115896 | 补 `Textpath=""` |
| ④ | GetShapeContainer:9.3.1 的 dynamic_cast+空值+越界守卫被移植丢弃,盲 cast+Children[i] | tdf113399/tdf134618/tdf72511 | 按行移植守卫(含外层 iter.container 判空) |
| ⑤ | CDocument 构造条件漏译:9.3.1 是 `fileName=="document" \|\| !current`,Java 只留名字判断 | tdf104713(主部件是 trial.xml 无 document.xml) | 补 current 判空分支 |
| ⑥ | CDocProtect `new Integer(空属性)`(C++ XmlUtils::GetInteger 空→0) | tdf120852 | 换 XmlUtilsBase.GetInteger(StrictOOXML 批 320 处的漏网点) |
| ⑦ | POLE StreamIO:seek(-1)(FIB 脏字段)在 C++ uint64 下变巨大值→索引守卫拦住返回0,Java long 下 -1/512=0 过守卫、-1%512=-1 崩 arraycopy | tdf59896 | `if(pos<0) return 0;`(uint64 语义等价) |
| ⑧ | `m_sTextBoxStyle` 值语义漏 new(同②) | tdf79553 | TextboxMapping_init 补 new;另修 saveBigBlocks 越界写(被 catch 吞的 IOBE) |

- **验证**:16/16 ret=0、bin 全生成、零异常;浏览器抽验 tdf113399/tdf104713/fdo68967(①④⑤ 各一)全部完整渲染;已部署 dev Tomcat(class md5 校验)+清 bin 缓存。
- **部署陷阱实录**:拷 class 用 `Foo*.class` 通配把 `ShapeTypeFactory.class` 覆盖到 `ShapeType.class`(类名错位→NoClassDefFoundError);部署必须逐 basename 拷贝+md5 回验。旧标签渲染进程僵死后 evaluate/snapshot 全超时,需开新标签。
- **行号陷阱实录**:源码含孤立 `\r` 时 javac 把它当换行,栈行号与 grep 物理行号偏移(StyleSheetDescription 物理819=栈831);换算:`\n数 + 该位置前孤立\r数`。

## 环境与命令速查(增量)

- 编译验证**必须用 `${PIPESTATUS[0]}` 或重定向后检查**(管道后 $? 是 tail/grep 的;本日曾因 `| head` 吞掉 javac 失败误判通过,导致旧 class 跑了三轮假结果);
- javac 中文错误输出是 GBK:重定向到文件后 `python -I` 按 gbk 解析(grep 匹配不到"错误");
- 行号诊断:NPE 栈行号在 JIT 内联/复杂控制流下可能偏移数行,**-Xint 可拿精确栈**;class 与源码不符时先 `ls -la` 比时间戳;
- 批量脚本改 Java 源:必须**字节级+行首锚定+禁止跨行泛型**(`[^;=]` 匹配 \n 会吞方法签名;行尾 `[ \t]*\r?$` 兼容 CRLF),改完 `git diff --ignore-cr-at-eol --stat` 核对真实改动量;
- DiagTimingDual(office/test/bin)同 JVM 双次转换,区分冷启动/真实耗时。

## 前置纪律(沿用)

- 部署 x2t.exe 退出码不可靠,看产物;**但行为基线优先 9.3.1 源码**(见上);
- 修复必须全批一次编过;改动 classes 后 Eclipse 需 touch 源文件再 publish;
- 测试 class 勿留在 WebRoot/WEB-INF/classes;
- dev Tomcat 已停止(用户 Eclipse WTP 用 8100)。
