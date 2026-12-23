# CURRENT_STATE_Word长时间打不开与漏测批次（任务卡）

> 状态：**任务一、任务二均完成,最终回归验证中**（2026-12-23 第二 session;chart 链路全线打通 + 漏测批次 6 处存量缺陷修复,等 verify_doc_pipeline 终验后提交）
> 归属：**docx 转换性能(误报) + embedded OLE 递归转换 chart 缺失(真缺陷,已修) + 漏测批次存量缺陷 6 处(已修)**

## 基线纪律（用户定向,2026-12-23,长期有效）

- **Java 转换器行为基线 = study v9.3.1 源码**(部署 x2t.exe=7.0.1.37 是老版);
- x2t.exe 与 C++ 源码行为不一致时**优先以 9.3.1 为准**;仅当出现前端兼容性问题时才考虑参照 7.0.1 逻辑做兼容(届时可 checkout onlyoffice core v7.0.1 tag);
- 部署前端 7.0.1 已认识"embedded 展开内容"的 bin 格式(tdf99631 类原生 xlsx 嵌入在 7.0.1 同样展开),故展开行为的前端兼容风险低。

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
