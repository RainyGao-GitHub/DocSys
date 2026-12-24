# Office 文件无法打开/保存 问题排查方法与经验总结

> 2026-11-02 ~ 2026-11-07 会话沉淀。供后续 session 接续使用：新一批无法打开的 Office 文件逐个分析时的方法论、已修复清单、环境与纪律。

## 一、已完成的修复（背景知识，避免重复排查）

| 问题 | 根因 | 修复位置 | 状态 |
|---|---|---|---|
| Word 23 个文件无法打开 | ①VML 属性序列化丢空格 83 处 ②Copy 工厂裸 new 字段全 null（VarsCopy 生成器缺陷）③OLE data 为 null 拆箱 NPE ④假扩展名（.docx 实为 OLE2）检测单向 | Vml 包 13 类 / CDrawingConverter / WordprocessingDocument / detectActualFormat | ✅ 已上线（2.02.90） |
| Excel 打不开（自由团队后台接口.xls） | XLS 读取链 11 处生成器缺陷（VarsCopy/值成员未初始化/map operator[]/双迭代器） | MsBinaryFile/XLS + ODRAW + OfficeArtRecord 等 | ✅ 用户已提交 |
| Excel 编辑保存失败（sdkjs null.lF） | sdkjs 7.0.1 applyChanges 重放 bug（上游，C++ x2t 同崩） | sdk-all.js 的 lOe 函数包 try-catch 跳过单条 change（office-editor 仓库 d56a0149） | ✅ 已提交 |
| Excel 保存失败但文件正确 | xlsx→xls BIFF8 写出器产品从未实现（C++ 也没有），fallback 到 xlsx 是设计行为 | 无需修（提示降噪为可选项） | 📋 可选 |
| Linux PPT 打开弹"无法保存" | 旧启动脚本调 allthemesgen 失败写空壳 themes.js | 部署修复（war 拷回 themes 目录）+ 换新启动脚本 | ✅ 已恢复 |
| fontDir 丢斜杠（e6076535 回归） | 字体库预生成重构后 fontDir+"AllFonts.js" 丢分隔符 → config 找不到 → $ 未定义 → changes 全丢 | OfficeBase 三处 fontDir 补尾斜杠 | ✅ 已修复 |
| 保存失败通知（第1/2层） | —— | OfficeBase recordSaveFailure + BussinessController 两个新接口 + project.js/OfficeEditor.js 黄色警告条 | ✅ 已实现（待最终验证+提交） |
| MHT 假扩展名 .doc 无法打开（2020年度企业基础信息表.doc） | 文件实为税局网站生成的 MHT（头 `Content-Type: Multipart/related` **首字母大写**）挂 .doc 名：①上层 detectActualFormat 只认 PK↔OLE2 放行 → FormatFrom=DOC → OLE2 读取失败（ret=-2147216560，bin 不生成）；②FileConverter 的 isMultiPartsHtmlFormatFile indexOf 大小写敏感漏检（兜底 TXT 空壳）。C++ x2t 同样漏检（双参数模式产 56KB 无正文空壳） | OfficeBase.detectActualFormat 加 MHT 分支（前 512B 大小写不敏感双关键词 → "mht"，下游 getOfficeFileType/CanvasType("mht")=71/8193 现成）+ COfficeFileFormatChecker.isMultiPartsHtmlFormatFile 大小写不敏感化 | ✅ 命令行 E2E-PASS（2026-11-11，待 Eclipse touch/重启/浏览器实测/提交） |
| MHT 打开后 MIME 头混入正文 + 表格挤成窄竖条（同上文件，用户实测反馈） | ①CHtmlFile2_Private.mhtXhtml 又一处大小写敏感 indexOf("Content-Type: multipart/related") → 误走 htmlXhtml 兜底，`<html>` 前的 MIME 头全部变成正文文本（完整 MHT 解析器 HtmlToXhtml.mhtToXhtml 根本没被调用）；②表宽写出对任何正宽度硬编码 `w:type="pct"`（660px → 660/50=13.2% → 窄条；tcW 分支本来就正确区分 dxa/pct，tblW 分支没跟上）。两处 C++ 原版同错——该链上游从未走通所以从未暴露 | mhtXhtml 检测大小写不敏感化（1 行）；tblW 改为绝对宽度写 dxa（×10 封顶 31680，同 tcW 模式），百分比宽度维持 pct | ✅ E2E：MIME 残留=false、正文完整、tblW=6600 dxa+jc=center（2026-11-11，待实测/提交） |
| 张人才办（2018年第59号）领军人才创业项目计划书.doc 无法打开 | Table.Table_copy 里 `this.documentMapping.copy(oSrc.documentMapping)`——C++ 原型 `DocumentMapping*` 是**指针共享语义**（全部 Table/Row/Cell 共用同一解析上下文，_lastValidPapx 备份恢复依赖此共享），VarsCopy 生成器错生深拷贝调用：裸 new 的 dst.documentMapping 为 null → NPE（嵌套表格 TableCell.AddItem→Clone 触发） | Table.java:119 改共享赋值 `this.documentMapping = oSrc.documentMapping`（同 rows 修复模式，家族规律 #1/#2） | ✅ ret=0、317KB bin、正文关键词全命中（2026-11-12；注意 C++ x2t 对该文件本身也静默失败，修复定性依据=C++ 源码语义而非 x2t 行为） |
| 采购合同-奥普泰.doc 无法打开（两处连环缺陷） | ①WordDocument.LoadDocument 读 SttbfAtnBkmk extra 块按 6 字节（bmc2B+lTag4B）裸读，该文档实际 cbExtra=4 → ByteBuffer.wrap 越界（C++ 裸指针读堆垃圾不崩）；②PieceTable.GetChars 无 piece 匹配时 nullable 返回 null（C++ 是 new vector 空 vector 非 null）→ searchAnnotation 的 chars.length() NPE | WordDocument.java:1293 按块长截断读取（缺失置 0，同族守卫先例 searchBookmark）；PieceTable.GetChars 返回空串对齐 C++ 空 vector 语义 | ✅ ret=0、72KB bin、正文关键词全命中（2026-11-12；C++ x2t 同样静默失败） |
| 同上文件二次反馈：前端弹"处理文档期间出现错误"（bin 已下发但 sdkjs 解析失败） | **三处连环**：①TrackRevision.Write 的 Author/Date/UserId isEmpty() 在 null 上 NPE（C++ std::wstring 值成员=空串；bin 可选字段缺失合法，读出为 null）——Java 读回也炸，铁证；②**FormatUtils.GetIntFromBits 掩码失效**：`0xFFFFFFFF >> n` 在 Java 是算术右移（0xFFFFFFFF=-1 符号扩展→掩码恒全1），C++ unsigned 是逻辑右移——位域提取退化为裸右移，DTTM 修订日期全部高位污染（2025→3049、month→18396），83 个垃圾 w:date 写进 bin 疑似致前端崩；③ GetString 拼接正常、sprm 数据正常（插桩实证） | TrackRevision 四处加 null 守卫；GetIntFromBits 的 `>>` 改 `>>>`（一处修复，32 处调用全回正：DateAndTime/ListFormatOverrideLevel/SectionPropertiesMapping 的位域解码此前全在读污染值） | ✅ 83 个 w:date 全部正常化（2025-12-16/17）、bin→docx 读回干净、正文完好（2026-11-12，待浏览器实测） |
| 同上文件三次反馈：日期修复后前端仍报错（changesError: e.FYa is not a function @ sdk-all.js:7889 Kv.bt） | **前端 sdkjs 上游防御缺陷**：协作 changes 重放（Rf.jjf→Pa.R7 批注锁定事件→Kv.bt）拿批注 Id 查全局注册表 AscCommon.Mg，返回对象只判非空未判类型就调 `e.FYa()`（IsSolved，仅批注类有）→ 查到非批注对象即 TypeError。已排除：changes 残留（OfficeEdit 目录干净）、Redis 消息残留（redisEn=0）、getMessages 空、日期垃圾值（已修）；服务端 GraalJS apply_changes 打开同 bin 正常（不经过该前端路径） | 方案 A（用户裁定 2026-11-12）：sdk-all.js:7889 的 bt/Uga 两处加类型守卫 `("function"==typeof e.FYa)`，内嵌标记 `/*sdkjs-patch:commentLock-typeGuard*/`（word 版第二例 sdkjs 补丁，先例 lOe 在 cell 版） | ✅ 补丁已打+node 语法校验过；**用户实测生效（文件可打开）** |
| 02-测试报告模板.xls 无法打开（**扫雷 17 处，2026-11-13**） | 命令行"假成功"（bin 28KB 空壳）vs C++ x2t 675KB 完整——NPE 全被 BinReaderProcessor.readChild 吞掉致 sheet/GLOBALS 全空。**四大类**：①裸字段 null 家族×12（OfficeArtRecord.rh_own、PtgRef3d.rgce_loc、MergeCells.rgref、Obj.nts、FtNts.fSharedNote、SheetExtOptional.color、Note.note_sh、xlsx_comments_context.impl_+.Impl.current_、_drawing_state 的 object/fill/line/shadow/text/sheet_anchor、_fill.color、_line.fill、_text.margins、_anchor.absolute、OfficeArtCOLORREF.sColorRGB、_object 的 macro/link/fmlaRange）②**PtgRef3d 类型级移植错误**（rgce_loc 错用 XLSB.RgceLoc，C++ 是 XLS::RgceLoc）③**XlsConverter.convert 重载解析陷阱**（C++ `convert(SpContainer*, bool=false)` 默认参；Java 单参调用落到父类 convert(OfficeArtRecord) → case SpContainer 无限自递归 StackOverflow——identityHashCode 插桩实证）④**XLSBase.getColRowRef 错用 1-based getColAddress**（C++ MulBlank.cpp 语义 0-based (0,0)=A1；col=0 产 "@" → 读回 parseRefA NumberFormat 崩）⑤FillBackColor→FillColor CCE（C++ 指针重解释→Java 用共同基类）⑥_fill 构造 memset 按 32 字节越界（Java 元素级 fill）⑦CUtf8Converter.CHECK_HHHH 越界（C++ NUL 终止读 0 安全 vs Java charAt 抛异常——服务端保存链 saveDoc 同路径会炸） | 详见 office 仓库 19 文件 diff（XlsConverter/XLSBase/CUtf8Converter/ODRAW 系/oox drawing 系等），每处均有本文件样本实证触发 | ✅ ret=0、bin 507KB（C++ 675KB 量级）、GraalJS apply_changes 重放成功、bin→xlsx 读回通、回归全绿；**用户实测可正常打开** |
| 生活谷--物业生活服务平台2014.ppt 无法打开（2026-11-13） | 裸字段 null 家族×3：CMetaHeader.rcBounds/ptSize（读图片流 EMF 头）、ENHMETAHEADER3.rclBounds（VarsInit 里只放出了 rclFrame，rclBounds 还在注释）、TxBodyConverter.m_oShapeWriter（表格文本转换构造即调 SetElement） | CMetaHeader/ENHMETAHEADER3/TxBodyConverter 三处构造/VarsInit 补初始化 | ✅ ret=0、bin 1.8MB、正文全命中（生活谷/物业/服务平台/2014）、media 77/78（仅差 1 svg）、GraalJS 重放通（待浏览器实测/提交） |
| 同上文件二次反馈：能打开但后台报错+前端显示异常（2026-11-13） | **两类独立缺陷**：①`Invalid bitmap offset`×8——内嵌 image1.bmp 的 bfOffBits 写错（=2，应为 14+40+8=62），C++ GDI+ 宽容、Java ImageIO 严格拒绝 → ChangeBlack2ColorImage（黑转色图）失败；②`[Fatal Error] :1:4436`——**CShapeWriter:2490 的 `CommonBase.CorrectXmlString(strT)` 返回值被丢弃**（C++ 按引用修改；Java String 不可变）→ 页码字段占位符 `<#>` 未转义进 `<a:t>` → 母版/版式 XML 解析失败整块丢弃（前端显示问题的直接原因）；CDrawingConverter wordArt 路径同款×2 | ①CBgraFrame.OpenFile catch 里加 BMP 偏移修正重试（按 14+biSize+调色板重算 bfOffBits 写临时文件重读）；②`strT = CorrectXmlString(strT)` 接返回值×3 处（CShapeWriter/CDrawingConverter×2） | ✅ 两类错误 0、bin 1827995→1880497B（+52KB 页码字段等内容回归）、GraalJS 重放通、回归全绿（待浏览器实测/提交） |
| 同上文件三次反馈：显示仍有缺陷（用户以 Word 转换的 pptx 为基准对比，2026-11-14，**扫雷 6 处**） | 三重基准交叉验证定位：slides/media/masters 数量全一致，差异锁定 master txStyles（我们 titleSz=1800 无字体 vs C++ 4400+文档字体）。**四层连环**：①CRecordsContainer 工厂循环复用 oRec + CRecordTextMasterStyleAtom 的 `m_oHeader = oHeader` 引用赋值（C++ 值拷贝）→ 49 个样式记录共享最后一个 header → RecInstance 全变 2 → title/body 样式槽未填；②CTextCFRunRecord/CTextPFRunRecord 共 11 处 ReadWORD int 装箱进 nullable<Short>（C++ WORD 隐式截断）→ ConvertStyleLevel checkcast Short 崩（level5-8 被吞 → presentation.xml 的 dts lvl6-9 丢闭合标签 → pptx→bin 整读为空）；③pTheme.m_pStyles[0..3] 四槽共享同一对象（C++ 拷贝构造=深拷贝）→ ApplyAfter 相互覆盖；④CTextStyles.Copy 裸 new（m_pLevels null） | ①Copy(oHeader)；②11 处 (short)；③四槽各自 CTextStyles.Copy；④Copy 工厂先跑 CTextStyles_CTextStyles() | ✅ titleStyle 4400/Arial/宋体、bodyStyle 3200/2800/2400 与 C++ 完全对齐、bin 2245339B（+364KB）、CCE=0、GraalJS 重放通（待实测/提交）；dts 空（合法非残缺，次级遗留） |
| MHT 表格视觉丢失 + 宽度偏窄 + 表2 缺 tblW（第三轮，2026-11-12） | 四层：①CBorder 四边方法短路 OR（官方 2024-05-23 已修，移植源带病）→ border="1" 只设 left.width、四边 style 全空；②readTable 不 EqualSides 分支 `insert(35, GetId())` 裸插非法 XML（原版即坏）→ bin 链丢 tblW、边框规整为 none；③HTML 属性无单位值落 UnitMeasure.None 被当 pt（应=px），×10 系数又错（应 pt×20，660px→9900 dxa）；④pct 语义错（50% 应写 2500=50×50，而非 deviceW/2 点数） | CBorder 四边去短路；CBorderSide outset 映射直通；GetSubClass 属性规范化（width/height 裸数字补 px、border N→"Npx outset"，N=0 只补 px）；tblW/tcW 按单位分派重写（pct×50 / dxa×20）；删 insert hack | ✅ 用户实测确认（2026-11-12 提交） |
| MHT 文本层：字号减半/不居中/字体全变 Times New Roman/表2 内容被压扁（第四轮，2026-11-12 用户实测反馈 5 条） | ①R_Sz 直写 CDigit 的 pt 原值（"18.0"）缺 ×2（w:sz=半磅）；②td@align 只进 m_oDisplay.SetHAlign（表级 jc 消费），段落 jc 取 m_oText 的 text-align → 断链；③CXmlElement R_RFonts 硬编码 TNR、取到的字体名不用；④getFontLine 经 CDigit Empty→0.0 算出 w:line="0"，OnlyOffice 渲染器按 0 行高压扁内容（渲染器本身可信——word.docx 渲染正确，用户裁定） | CDocumentStyle.getFontSz（×2 半磅整数、px/%折算、空不写）+ 删 getFontLine 死分支（无 line-height 不写 w:line）；CXmlElement 用实际字体名写四槽；GetSubClass 块级 align→text-align 桥接（td/th/p/div/h1-h6） | ✅ 用户实测确认"效果非常好"（2026-11-12 提交） |
| **样式修复部署后前端弹"Office编辑器加载失败 errorCode=-100"→修复后又"一直加载中"（2026-11-14，两层独立缺陷）** | **第一因（毒 class，用户实测"一直加载中/只收心跳 h"的真凶）**：提交 5e598ba9 的 CPPTUserInfo.java 带进了插桩清理残骸——LoadMainMaster 里两个裸 `try {`（无 catch/finally，javac/ECJ 都报语法错）；Eclipse ECJ 遇编译错**仍生成 class**，运行时抛 `java.lang.Error: Unresolved compilation problems` → 穿透 `catch (Exception)` → **转换线程死亡且 openDocSyncLock 永不释放**（后续 auth 等锁 5×10s 全超时、无任何错误日志、前端永远收不到 documentOpen 也没错误 → 一直加载中）。**第二因（-100 弹窗本身）**：ws 断开 → afterConnectionClosed 立即 deleteParticipant（editorDataMap 却等 RemoveDocDataDelayTask 才清，双轨不同步）→ sdkjs 15s 重连带旧 sessionId 走 restore → `isParticipantActiveLocal` 误杀 → 前端 -100 | ①try 残骸恢复原结构（对照 5e598ba9^）；②OfficeBase.setOfficeEditorData restore 路径 participant 不存在不再拒绝，participant 由 auth 主流程 addParticipant 重建 | ✅ ret=0/8s/bin 2245339B + GraalJS ret=0 + 回归（**用户实测已可打开**）。**纠正**：ppt→bin 实测仅 8s。**遗留**：auth 同步转换期间 ws 无响应（restore 修复已兜住）；copyDir vdata not exists（VDoc 副本旁路非致命）；openDocSyncLock 无看门狗 |
| 同上文件四次反馈：ppt 能打开但**背景整体灰色 vs pptx 正确（浅灰白 F2F2F2 平铺纹理）**（2026-11-14，**连环 3 处**） | 以 C++ x2t 产物为仲裁基准（lt2 vs bg2 属等价表示非 bug）。**三处连环**：①`fillOpacity/fillBackOpacity/shadowOpacity` 的 `(BYTE)(std::min)(255,...)` 移植成 `(byte)` 直接赋 long——**255→-1** → ConvertColor 写出 `alpha=-392`（非法负值，前端渲染异常；lineOpacity 早已被修过同款 `&0xFF`，这三处是漏网）；②`CorrectColorScheme` 的 `oScheme = oArrayMem`——C++ vector& 引用参数拷贝到调用方，Java 只重绑定局部引用 → m_arColorScheme 保持 8 元素 → pattern 纹理 fillBlip 按修正索引 13-16 查色**越界/异常** → ChangeBlack2ColorImage 拿不到主题色（背景 F2F2F2 查不出）；③ChangeBlack2ColorImage 替换像素只改 m_pData 而 SaveFile 写缓存 image（旧像素）+ Java ImageIO **不支持写带 alpha 的 BMP**（TYPE_4BYTE_ABGR→"bmp" 返回 false 静默失败）→ 纹理图原样保留坏头 1bpp BMP（bfOffBits=2），前端无法渲染 → 灰底 | ①三处改 `((byte)Math.min(...)) & 0xFF`；②原地 clear+add 重填；③SaveFile 在 image==null 时从 m_pData 重建 + ChangeBlack2Color 替换后置空 image + ImageIO.write 失败时丢 alpha 合成 RGB 重写 | ✅ slide1 矩形2=`schemeClr lt2`（与 C++ 逐字一致）、矩形7/Shape9223/连接符=noFill（一致）、master1 bg=blipFill tile（一致）、image1.bmp=246B 24bpp、bin 2238485B、alpha=-392 全域归零、GraalJS 重放 ret=0（2026-11-14）**；五次反馈（黑斑）**：上版纹理 32 黑+F2F2F2 混合平铺出黑斑——源 1bpp 图是 50% 抖动图案，替换双色=Color1(srgb F2F2F2)+Color2(scheme lt1 查表失败=0)→白像素→黑；C++ 同时序同样查不到但坏头 BMP 读出全黑→全 F2F2F2（巧合出正确视觉）。修复=查表失败分支（else 链尾）前景色退化为背景色 rgbColor2=rgbColor1 → 64 像素全 F2F2F2 与 C++ 逐像素一致，GraalJS ret=0（待 Eclipse touch/重启/实测/提交） |
| 同上文件六次反馈：**ppt 表格渲染错乱**（合并泛滥/行列错位/边框丢失，2026-11-14，连环 2 处+1 上游） | PPT 老表格=binary 里 85 个 cell shape+190 条分隔线，**ProtoTable 按坐标反推**行列与合并（TableWriter.Convert）。**①TreeMap 事故（主因）**：C++ `std::map<double,double>`（红黑树按 key 有序）被移植成 HashMap——m_arrLeft/m_arrTop **无序** → fillCells 的顺序匹配（`top==m_arrTop.get(posRow)`）全乱 → 合并倒挂（posRightCol<posCol）泛滥（hMerge 39/vMerge 58 vs 基准 0/6）+ 列宽集合对但顺序乱（列错位）。**②边框标签漏 L（C++ 上游同错）**：TCell.SetLnName 的 lnL 分支写 `"a:ln"`（应为 `a:lnL`）——tcPr 里 a:ln 非法被前端忽略 → 左边框丢失。③lnB 实线 82/85（差 3，次级遗留）。另注：C++ x2t 对该文档未触发表格识别（产物无 graphicFrame），Java 侧表格链是已启用的移植增强——基准=PowerPoint 的 pptx | ①getWidth/getHeight 两处 HashMap→TreeMap（对齐 std::map 有序语义）；②`"a:ln"`→`"a:lnL"`（TCell.java，CRLF 文件用 python 字节级改避免行尾污染） | ✅ 5/5 含表格页结构与基准完全一致（行列/合并四元组逐页相等）、列宽顺序+值对齐（±1 舍入）、lnL 85/85、bin 2359997B、GraalJS 重放 ret=0、回归全绿（2026-11-14）；**用户实测表格已基本与 pptx 一致，与本地 PowerPoint 的剩余细节出入移交卡 `CURRENT_STATE_Slide文件显示与本地打开显示不一致.md`（疑 OnlyOffice 前端渲染）** |
| 自由团队--IT产品开发资源平台-2015-V1.00.ppt **能打开但内容全空**（2026-11-14，连环 2 处同类） | bin 仅 3915B 空壳（slides 全丢、presentation sldIdLst 空）：`CTheme.CalculateStyle/CalculateStyles` 的 **fontRef/eaFontRef/ansiFontRef（+复数版含 bulletFontRef）共 7 处** `short lFontIndex = fontRef.get(); if (lFontIndex < (short)m_arFonts.size())` ——C++ WORD（无符号）里 0xFFFF(未设置) 恒 ≥ size 安全跳过；Java `(short)` 后 0xFFFF=-1，`-1 < size` 通过 → `get(-1)` AIOOBE → 异常被 LoadDocument catch 吞 → FromDocument 中断 → slides 从未加载（同文件 symbolFontRef 早有 `&0xFFFF` 先例注释，这 7 处是漏网） | 7 处统一 `int lFontIndex = fontRef.get() & 0xFFFF; if (lFontIndex < m_arFonts.size())`（CTheme.java 两方法） | ✅ bin 3915B→117066B、slides 23/23、media 11/11、正文逐页与基准 pptx 一致（字数+内容抽样）、GraalJS 重放 ret=0/pptx 130034B、生活谷回归 bin 2359997B 不变、回归全绿（2026-11-14，待 Eclipse touch/重启/实测/提交） |
| 第4課 私の一日.ppt（21MB） | 与第2課 同款 init 注释缺失缺陷，**被同批修复直接覆盖** | 无需新改动 | ✅ 用户实测可正常打开（2026-11-14）——**Slide文件无法打开 目录全部样例通过** |
| **Excel 下载为 PDF 失败**（JS调用测试.xlsx，2026-11-16） | **"假失败"+截断半成品**：日志 `fromInputParams() Success` 是流程走完（719 行无条件打），真实失败在 `CDocument.SaveToStream` 抛异常被 catch **静默吞掉**（连 saveToStream/sign 两条日志都没有）→ output.pdf 只写了 17 个对象（33KB、无 %%EOF）但 ret=-2147216560。真根因：`CFontCidTrueType.m_mGlyphs` 的 C++ `map<unsigned short,bool>` 被移植成 `Map<Short,Boolean>`——**GID>32767（本例 39602）经 (short) 变负（-25934）**，GetWidthsAndGids 写 `pGlyphs[-25934]` AIOOBE（中文字体大字库触发）；且 Java 版**漏了 C++ 的守卫**（m_nGlyphsCount >= m_mGlyphs.size() 才填） | ①Map key Short→Integer、两处 put 去 (short) 强转；②消费端补 C++ 守卫+GID 边界检查；③SaveToFile 的 catch 从静默改 Log.error（吞异常是排查最大障碍） | ✅ 复现 pdf.bin 转换 ret=0、PDF 81158B 完整（%%EOF/startxref 齐全，此前 33KB 截断）；回归（2026-11-16，待 Eclipse touch/重启/实测） |
| **doc 表格显示混乱（文档管理系统企业版授权证书采购合同-V1.doc，2026-11-17，对照实验定案）** | 该 .doc 魔数实为 ZIP（docx 假扩展名）。**五轮对照实验**（V2删边距/V3加边距/V4合并run/V5删pStyle/双扩展名）逐一排除内容变量——**同一 V2 文件叫 .doc 乱、改叫 .docx 正常**（auth 日志 openCmd.format "doc" vs "docx" 铁证）→ **根因=前端 sdkjs 按文件名扩展名组装 openCmd.format**，format="doc" 时对 word bin 走不同渲染分支致表格混乱（服务端转换链本身完全正确，双链 bin 往返语义等价）。修复（服务端魔数下发+前端优先用）：①BussinessController.getDocOfficeLink 响应加 `realSuffix`（新增 getRealFileSuffixByMagic：PK↔OLE2 双向修正，仅 doc/docx/xls/xlsx/ppt/pptx，MHT 等不动）；②DocSys.js buildRequestParamStrForDoc/getDocInfoFromRequestParamStr 成对透传 realSuffix；③OfficeEditor.js fileType 优先取 realSuffix；④5 个 html bump v=20261117 | 3 文件 + 5 html（见上） | ⏳→✅（2026-11-17 用户实测：扩展名修复生效——V7 正常）；**第二层根因（同日 12 轮对照实验 V2-V24 定案）**：doc 源 **footer1.xml 页脚段落 `framePr w:h="32768"`**（固定高 2.27cm 的页码浮动框）——Word 打开/另存时按自动高度处理（另存规范化 h=0），**sdkjs 忠实执行非零 h 挤压正文区→表格重排混乱**（V23 改 h=0 即正常、V24 删空run 仍乱双向实锤；部件二分路径 V10/V11 定位非正文部件→V16 页面周边→V19 页脚→V21 footer1→V23/V24 分离出 h）。修复（转换链规范化，不动 sdkjs）：**BinaryHeaderFooterTableWriter.WriteHdrFtrItem** 写出前预处理——页眉页脚段落 framePr 的非零 H reset（对齐 Word 行为；正文 framePr 不受影响）。验证：原版 doc bin 190372→190360B（H 不再写出）、GraalJS 往返 ret=0 且 footer framePr 无 h、大回归全绿。**✅ 用户实测原版 V1.doc 表格显示正常；realSuffix 经论证保留（保存链不受影响——saveDoc 格式由服务端按文件名决定+失败 fallback、sdkjs documentFormatSave 恒 65 与 fileType 无关，55 例日志实证）；全部代码已提交 push（主仓库 7 文件 + office 仓库 BinaryHeaderFooterTableWriter）**。对照文件 V2-V24 保留在 Word文件中表格格式混乱/ 目录备查 |
| Preparation_of_Papers_in_Two_columns.doc 无法打开（2026-11-23） | `FormatUtils.MapValueToWideString` 的 C++ 参数是 **unsigned int**——`tbd.jc`（Tab 对齐字节 0xF8，Java 有符号读成 **-8**）通过 `value < size1` 上界检查（-8<7 为 true）→ `mapArray[-8]` AIOOBE（ParagraphPropertiesMapping.Apply 写 tab 时触发）。**signed-negative 无下界守卫**家族又一例 | **调用处按原始宽度零扩展**（`tbd.jc & 0xFF`、`tbd.tlc & 0xFF`，对齐 C++ `unsigned char`→`unsigned int` 提升；实证 0xF8 在 tlc → 产物 `w:leader="248"` 与 C++ 逐字一致——初版仅加 `value>=0` 守卫输出 -8 与 C++ 不符，经用户指正改为无符号语义）+ 函数内 `value >= 0` 守卫保留作通用防御 | ✅ ret=0/bin 40002B/正文完整（IEEE 双栏论文模板英文全文）/tab 值落位正常/GraalJS 重放 ret=0/回归全绿（2026-11-23，待 Eclipse touch/重启/实测/提交） |
| 第2課 私の家族.ppt（26MB 日文课件）**无法打开**（2026-11-14，剥洋葱 5 层） | 转换在 ReadDocumentPersists 阶段连环 NPE：①CRecordExHyperlinkContainer.m_exHyperlinkAtom（init 里初始化被注释掉）；②CRecordMouseInteractiveInfoContainer.interactiveInfoAtom（同款被注释）；③CInteractiveInfo 的 m_strAudioFileName/m_strHyperlink/m_strAudioName/m_macro 四个 String 全 null（C++ wstring=空串；WriteHyperlink:2814 .length() NPE）；④**CommonBase.reserve 模拟 C++ vector::reserve 却实现成"按 size 垫 null"**——m_arNotes=[null×order.size, 真实CSlide...]，WriteNotes get(0)=null NPE（全仓唯一调用点，安全改回 C++ 语义=只留容量不动元素）；⑤保存链 ExtraClrScheme.clrScheme 裸字段 null（bin 缺 clrScheme 子记录时 toXmlWriter:316 NPE，C++ 值成员） | ①②恢复 init 被注释的初始化；③四字段空串；④reserve 改回容量预留语义（删垫 null/截短逻辑）；⑤clrScheme 构造 ClrScheme.Init()（try-catch 包装） | ✅ 打开链 ret=0/bin 581743B/118 slides/66 media/日文正文完整；保存链 GraalJS ret=0/pptx 261154B；生活谷 2359997B 不变、自由团队 117066B 不变、回归全绿（2026-11-14，待 Eclipse touch/重启/实测/提交） |
| **FileConverter操作手册.docx 编辑后保存失败**（2026-11-19，两层独立缺陷叠加） | **第一层（AIOOBE 317404）**：上一轮保存成功后 apply_changes 把 media 图片拷回 changes/ 打进 changes.zip（版本历史，C++ 同款）→ 本轮保存原地复用 data/changes/（图片还在）→ getDoctXml（Java=C++ 原版同款无过滤）把目录**所有文件**列入 `<Change>` → CChangesWorker 把 PNG 二进制当 `<len>;<base64>"` 流解析——前 5 张尾部恰好有 0x22 干净收尾（已解出垃圾 change 污染重放），第 6 张（恰好 317404B=越界索引，铁证）无终止符 → 内层读越界（C++ 同样无守卫，靠读堆垃圾 UB"容忍"，Java 显性化崩溃）。**第二层（NPE）**：`nullable_bool.ToAttribute` 裸 `if(m_pPointer)`——C++ `bool*` 指针判空（null→空串），Java 装箱 Boolean 裸 if 自动拆箱 NPE（documentProtection 序列化触发） | ①getDoctXml 列 `<Change>` 只收 `.json`（图片留在磁盘，版本历史 zip 仍完整）；②Base64Decode 内层补 `cur.offset>=len` break（C++ 的 Base64Decode2 原版本就带此守卫，v1 漏了）+ 顺带恢复 Base64Decode2 被错误合并改烂的循环体（无调用方）；③`if (m_pPointer)` → `if (null != m_pPointer)` | ✅ 修复前命令行复现同款堆栈；修复后 withchanges ret=0/docx 2.9MB/正文关键词全中/media 11:11；enforcement="0" 保留（withchanges 空标签=sdkjs 重放语义，C++ DS 同款）；xlsx(AutoFilter)/ppt(S1) 交叉回归 ret=0；verify_doc_pipeline -Fast 全绿（2026-11-19，待 Eclipse touch/重启/服务端实测/提交） |
| **Word 打开挂死·上海交大学位论文模板.docx**（2026-12-25，四层连环+进程内取证新方法） | **主凶=OLE attr8(shapeId)**：COLEObject.toPPTY 写 9.x 新增 `WriteString2(8, m_sShapeId)`，部署 sdkjs 7.0.1 的 OLE attr switch（sdk-all.js word 版）只有 case 0..7 且无 default → attr8 值不消费被逐字节当 tag 误读，`_x0000_i1026` UTF16 的 0x00 命中 case0(GetString2) 按垃圾长度(0x00300078)狂读 → 前端死循环。**同有 attr8 的 para[140] 不挂=其后无大内容野扫描很快出界；[159] 后跟 3.4KB 公式二进制才致死**（tdf99631 家族再实证）。连带三处公式转换移植缺陷（此前 MathType 公式恒静默截断）：①IOutputDev.BeginChar(char) vs BinaryEquationWriter.BeginChar(short)+throws=签名漂移成重载非覆盖，恒打接口桩抛"接口未实现"截断输出；②RunManager.GetElem C++ 引用出参=局部重绑（坑 34 家族）；③String.valueOf(0xXXXX)×113 int 字面量十进制串（写"40"非"("） | ①COLEObject 停写 attr8/9（对齐 x2t 7.0.1；读侧 fromPPTY 保留）；②BeginChar 三处统一 char（C++ unsigned short 正确映射）；③GetElem 改 oRun.copy(...)；④113 处 (char) 强转。office 仓库 5 文件（COLEObject/MathEquation×4） | ✅ 公式输出与 x2t 7.0.1 **逐字节一致**(3469B)；GraalJS 重放 ret=0/8.5s/docx 53339B（对照 x2t 10s）；回归 -Fast 全 PASS；**用户实测浏览器正常打开**。**新取证方法**：DiagReplayOpen(2)（bin+空 changes→docx，apply_changes 与前端同一 reader，进程内复现挂死；watchdog context.close(true) 强关）+ 拼接二分（doctdiff.py/splice.py/rmattr8.py 在 build-test/word-hang/；注意 swapmath.py chain 含 pPr 有 bug 产出过假阴性 V6）；jstack 对 GraalJS 不给 JS 符号 |

**家族规律**：绝大多数是"机械移植+人工修补"缺陷，三大模式：
1. **VarsCopy/值成员未初始化**（C++ 值成员构造即有，Java 裸 new 全 null）
2. **C++ 语义映射缺口**（shared_ptr 共享 vs null 上调方法、map operator[] 自动建条目、null→false 隐式转换）
3. **路径/拼接差异**（fontDir 尾斜杠、相对路径基准）

## 二、逐个分析新文件的标准流程（方法论）

### Step 0：信息收集（不动代码）
```
1. 文件本地路径 → python 读首 4 字节验魔数（D0CF11E0=OLE2、504B=ZIP）排除假扩展名
2. 若假扩展名（如 .docx 实为 OLE2）→ 先看 detectActualFormat 是否已覆盖该方向
3. 真格式 → 走 Step 1
```

### Step 1：命令行复现（DiagTiming 万能工具）
```
javac -g -encoding UTF-8 -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*" \
  -d src/com/DocSystem/websocket/office/test/bin src/.../test/DiagTiming.java
java -Xmx4g -Dfile.encoding=UTF-8 -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*;src/com/DocSystem/websocket/office/test/bin" \
  com.DocSystem.websocket.office.test.DiagTiming <输入文件> <输出目录> [temp|notemp] [fontDir] [formatFrom] [formatTo] [debug|withchanges]
```
- 格式常量：DOC=66 DOCX=65 XLS=258 XLSX=257 PPT=130 PPTX=129 BIN：word=8193 xls=8194 ppt=8195
- `debug` 出全量日志（落 `test/tmp/DiagTiming.log`）
- `withchanges`：输入 bin 旁放 `changes/changesN.json` 走 apply_changes（保存链复现）
- 注意：**输出目录要带尾斜杠或理解 DiagTiming 拼接规则**（outDir+"Editor.bin"）

### Step 2：拿堆栈定位
- NPE → 直接看行号（注意 ECJ 编译的 Eclipse 部署 class 行号与 javac 有偏差）
- **被吞的 NPE（秒失败、无堆栈）**：`BinReaderProcessor.readChild` 的 catch 只 debug 级。临时给 catch 加 `Log.info` 打印堆栈，定位后删掉
- 无异常但卡死：后台跑 + `jstack <pid>` 抓栈（顶帧常被 JIT 内联，需多采样/全帧看非业务帧如 BitSet 构造=无限 new）

### Step 3：C++ x2t 交叉验证（定性金标准）
```
双参数形式（按扩展名定方向，已验证可用）：cd <office-editor部署目录>/server/FileConverter/bin && ./x2t.exe <输入> <输出Editor.bin> <fontDir/>
params.xml 形式（强制格式，2026-12-24 实测 xls→bin 方向可用，样例 build-test/xor-flat/t3/p.xml）：
  x2t.exe p.xml，内含 <m_sFileFrom>/<m_sFileTo>/<m_nFormatFrom>258</>/<m_nFormatTo>8194</>/<m_sFontDir/>
（注意 dst 路径打错会报 "Couldn't create temp folder" exit=1；x2t 退出码不可靠，成败只看产物）
```
- ⚠️ **双参数自动模式不能判定"能不能转"**（2026-12-24 实锤，Excel 加密裸流批教训）：非 OLE/非 PK 的 `.xls` 按扩展名兜底成 **CSV 通道**，加密二进制垃圾也"成功"出乱码 bin（bin/源尺寸恒比 ≈5.4~5.8×、bin 内全是乱码文本格、DOCY;v5 头≠真表格 XLSY 头都是指纹）——判定转换能力必须用 params.xml 强制 from=258 等真实格式（服务端打开链即强制格式，等价）
- x2t 也崩 → sdkjs 上游 bug（找 js 层修法：给分发点包 try-catch 跳过）
- x2t 成功 → 纯 Java 移植缺陷 → 对照 C++ 语义修 Java
- ⚠️ **"x2t 成功"必须再验产物内容**（bin 里搜正文关键词）：C++ 解压层逐 entry 容错（坏 entry 跳过、partial 输出保留），损坏 ZIP 也能"成功"产出**无正文空壳**（先例：win7配置GO.docx，1.8MB bin 全是样式表）——空壳≠可恢复
- ⚠️ **"bin 有内容"必须验 worksheets,样式串不算数**（2026-12-24 Excel selfseriesadd 教训）：xls 转出 4508B bin 含数字格式/字体名串,看着像"真内容",回读 `m_arWorksheets.size=0`——样式来自 GLOBALS FORMATTING 部分解析,链上 NPE 回滚后照样写出。验真工具:`office test DiagXlsBinRoundtrip <bin> <outdir>`（bin→xlsx 数 sheet）,或 bin 里搜 sheet 名/单元格值;**"GLOBALS substream hasn't been found"是回滚性误导错误**——mandatory(xls_document) 链上任意 NPE 都整体回滚出此报错+空壳(ret=0 假成功),开 debug 参数看真栈
- **"文件本体损坏"判定法**（先例：win7配置GO语言环境eclipse配置Go开发.docx，2026-11-12）：①python zipfile 报 Bad magic（EOCD/CD 偏移错）②逐 LFH 锚点分段解压统计（header 字段合理的 entry 独立解压仍 FAIL = 数据真坏）③用 CD 权威偏移+权威 csize 复核核心 entry（排除锚点法边界误判）④核心 entry（document.xml）DEFLATE 坏 + CD 条目被覆盖 + 膨胀错位 ⇒ 灾难性物理损坏，**无可修代码缺陷**，结论=文件坏了（找原始副本），别在代码侧修——Java 逐 entry 容错只能得到 C++ 同款空壳，反而误导用户

### Step 4：修复原则（CLAUDE.md 已沉淀，重申关键）
- **测试覆盖决定修改方式**：覆盖不到的代码禁止批量替换；聚焦单文件精准修
- C++ 语义对照三条：shared_ptr→共享赋值、值成员→初始化、map[]→computeIfAbsent
- 修后必跑：最小复现 + `verify_doc_pipeline.ps1 -Fast` + 用户浏览器实测
- 编译：`-g -encoding UTF-8 -d WebRoot/WEB-INF/classes`，**javac 后 Eclipse 需 touch 源文件让 ECJ 重编再 publish**（手动复制 class 到 wtpwebapps 会被 Eclipse 构建覆盖，不可靠）

### Step 5：前端问题（浏览器现象）
- in-app browser 测试慢且易有假阳性（弹窗可能是 JS alert 不进 DOM 快照；渲染进程忙到 screenshot 超时）
- 优先让用户实测；需要线上证据时用户拿日志（debug 模式）来分析
- 改 project.js 必 bump 两 html 版本号（缓存纪律）；DocSys.js/OfficeEditor.js 同理（office 三变体页）

## 三、本会话踩过的坑（防再踩）

0. **服务端打开链 `checkFileFormat=false`**（OfficeBase.convertOfficeFileToBin 内显式关闭）：转换方向**完全**由 `detectActualFormat + getOfficeFileType/getOfficeCanvasType(ext)` 决定，FileConverter 内部 `isOfficeFile` 的内容检测改写**不参与打开链** ⇒ 一切「假扩展名」类问题必须修**上层 detectActualFormat**；只修 COfficeFileFormatChecker 对打开链无效（但可消除其他 checkFileFormat=true 路径的盲区，本例两处都修了）。
1. **WebRoot/WEB-INF/classes 里的旧测试 class 优先于 test/bin**（DiagTiming 曾因此假复现）——测试前 `rm WebRoot/WEB-INF/classes/com/.../test/你的测试类.class`
2. **Git Bash sed -i 会把 CRLF 全改 LF** 污染整文件 → 用 perl -pi（字节级保留）或 python hex 转义（`\x22\x5c`）替换；替换后必 git diff 验证只动了目标行
3. **python 重写代码块时拼接偏移量错误**吃掉相邻代码（cessUser.do 事故）→ 大块重写后必 grep 相邻方法的注解完整性
4. **sdkjs 前后端共用**：sdk-all.js 浏览器也加载，绝不能通过隐藏/删除它来制造服务端失败
5. **触发保存失败的正确方法**：破坏部署目录 `server/FileConverter/bin/DoctRenderer.config`（把某 file 行指向 .NOTEXIST，备份 .testbak）——只影响服务端 apply_changes，前端/打开不受影响
6. **Eclipse 环境**：它用自己的 ECJ 构建+publish；我 javac 到工作区 classes 后，需用户在 Eclipse touch 源文件（触发 ECJ 重编）+ 重启 Tomcat 才真正生效
7. **保存链 changes 数据在** `OfficeEdit/<docId>/<dockey>/orgChanges/`（保存失败时移入 ErrorChanges<时间>/ 归档）
8. _Lang() 只支持 3 参（str1,connectStr,str2），多参调用被静默截断——多段文案直接用 + 拼接
9. **x2t.exe 退出码不可靠**：连打印 usage 都返回 88，转换成败只能看产物文件是否生成；交叉验证优先用**双参数形式** `x2t <in> <out.bin> <fontDir>`（按扩展名定方向，已验证可用）——params.xml 形式对**部分方向可用**（2026-11-20 实测 257→513 xlsx→PDF 可用出完整产物；早前"无输出无产物"是别的方向，遇到双参数不识别方向如 →PDF 时可先试 params.xml）。
10. **大小写敏感匹配是格式检测的常见盲区**：C++ `std::string::find`/Java `indexOf` 都敏感，而真实文件头大小写不定（本例 `Multipart/related`）。修法：两侧统一 toLowerCase（⚠️ 目标串也要小写——只转一侧反而把原本能匹配的弄坏，本例实测踩过）。
11. **位运算符移植陷阱：`>>` vs `>>>`**：C++ `unsigned` 的逻辑右移移植成 Java 必须写 `>>>`（`>>` 对负数符号扩展）。先例：GetIntFromBits 的 `0xFFFFFFFF >> n` 掩码恒全 1 → 位域提取退化裸右移（DTTM 日期 2025→3049）。**任何 0xFFFFFFFF/位掩码表达式 grep 一遍 `>>`**。
12. **CRLF 文件别用整文件重写工具改单行**（Edit/python 文本模式都会把 CRLF 统一成 LF，制造整文件假 diff）——用 python **二进制模式**（rb/wb）字节级替换；改后必 `git diff --stat` 核对变动行数（本例 TrackRevision 610 行假 diff 教训）。
13. **XLS 链"假成功"鉴别**：bin 体积远小于 C++ x2t 产物（28KB vs 675KB）= 内容全丢（NPE 被 readChild catch 吞掉不报错）——**xls 文件必须对比 bin 体积/正文关键词**，ret=0 不算过。
14. **C++ 默认参数 + 重载 → Java 移植陷阱**：`convert(X*, bool=false)` 的单参调用在 Java 落到父类单参方法（自己）→ switch 分派无限自递归。**修法**：显式补默认参。鉴别特征：StackOverflow 且堆栈同一行号重复。
15. **同一函数名多命名空间版本（XLS::RgceLoc vs XLSB::RgceLoc、CSVWriter getColAddress vs MulBlank getColRowRef）**——生成器/移植容易 import 错版本；对照 C++ 原文注释区的命名空间限定逐个核对。
16. **C++ NUL 终止缓冲 vs Java String**：C++ 越界读 0（条件自然失败），Java charAt 抛异常（CHECK_HHHH 教训）——字符串扫描函数移植必须补边界守卫。
17. **C++ 引用修改函数 → Java 调用丢弃返回值**：`CorrectXmlString(strT)` 类转义/变换函数 C++ 按引用改入参，Java 移植后返回值必须接收（`strT = CorrectXmlString(strT)`）——丢弃即静默失效（fld 占位符 `<#>` 未转义致 XML 解析炸、内容整块丢）。**grep 所有"调用后仍用原变量"的变换函数调用**。
18. **内嵌图片格式病数据**：BMP 的 bfOffBits 可能被当年生成器写错（=2）——C++ GDI+ 宽容、Java ImageIO 严格。修法：catch 后按 14+biSize+调色板 重算偏移写临时文件重试（CBgraFrame.tryReadBmpWithFixedOffset 先例）。
19. **会话状态双轨清理不同步（errorCode=-100 家族）**：ws 断开瞬间 afterConnectionClosed 会 `deleteParticipant`（participants 立删），而 editorDataMap 要等 RemoveDocDataDelayTask（20s 且可被取消）才清——**凡用 participant 存在性判断"用户是否还在"的逻辑都会误杀 sdkjs 断线重连**（重连默认 delay=15s，auth 带旧 sessionId 走 restore）。鉴别特征：日志 `isParticipantActiveLocal() [...] 不存在` + `setOfficeEditorData() 用户不存在或已被移除` + 前端 errorCode=-100 弹窗；重连与首连的区分证据 = 新 handshake 时间 − sessionId 内嵌 timestamp ≈ 15s。相关事实：首开无缓存文档时 auth 的 openCmd 分支在 openDocSyncLock 内**同步**转换（ppt 实测约 8s，正常不慢；但若转换线程死亡则锁泄漏，见坑 21）；锁等待 5 次×10s=50s 超时；sdkjs 重连 attempts:50 兜底。
20. **日志时间线分析技巧（本次 -100 定位实战）**：①秒级时间戳不够时用 sessionId 内嵌 timestamp（dockey-<ts>-wsId）精确对齐；②clearOfficeEditCache 的 delDir 列表可反推转换现场结构（data/<t1>/<t2>/pptx_unpacked=NExtractTools 自动临时目录，m_sTempDir=null 时建于 bin 旁）；③jstack 现场验证"线程卡死"假设（本次证明转换线程已死但锁还在=毒 class 铁证）；④`convertOfficeFileToBin formatFrom:...` 日志是转换起点的权威标记，缺失=转换未被调用；⑤**Java 版 ppt→bin 是两段**：`ppt2pptx_dir`（先解成 pptx 目录，这就是 pptx_unpacked 的来源）→ pptx→bin——不要以为是 pptx 假扩展名。
21. **ECJ 毒 class（最阴险的一类事故）**：Eclipse 编译器遇到语法错误**照样生成 class 文件**，内容是运行时抛 `java.lang.Error: Unresolved compilation problems` 的桩——不启动报错、不部署报错，**直到撞上那行代码才炸**，且 Error 穿透 `catch (Exception)` → 线程静默死亡 + 锁泄漏 + 无任何错误日志（前端表现为永远"加载中"）。**纪律**：①javac 全批改动文件必须一次编过再提交（提交前 `javac -d /tmp/check` 干跑验证语法）；②插桩清理后必查 try/catch 配对完整性（本次 5e598ba9 事故=清理脚本删了 catch 体留下裸 try，且 DiagTiming 验证时跑的是旧 class 未暴露）；③"加载中+只收心跳 h+无错误日志+等锁 state:1 详情显示旧时间"是毒 class/锁泄漏的组合指纹——jstack 找不到持锁线程即实锤。
22. **基准仲裁要用 C++ x2t 产物而非"正确显示"的 pptx**：PowerPoint 另存的 pptx 与 x2t 系对同一 PPT binary 的表达可不同但视觉等价（本例 bg2 vs lt2 经 clrMap 指向同一 theme 槽）；差异判定标准=C++ 产物（同源转换器语义）。**对比方法**：把 Java 产物与 C++ x2t 产物分别解包，逐形状比对 fill（solidFill 的 schemeClr/srgbClr/alpha、noFill）、master 的 p:bg、media 文件像素（python 解 BMP/PNG 像素对比）。
23. **`(BYTE)` 截断家族再+3（alpha 三连）**：`Alpha = (byte)Math.min(255, x)` 直接赋 long——255→-1。**已修 4 处**：lineOpacity（前人）、fillOpacity/fillBackOpacity/shadowOpacity（本次）。**grep 纪律**：`Alpha.*= (byte)` 一律 `((byte)...) & 0xFF`。
24. **vector& 引用参数输出陷阱（CorrectColorScheme 实锤）**：C++ `void f(vector& v) { v = other; }` 拷贝到调用方；Java `void f(Vector v) { v = other; }` 只重绑定局部引用——**输出参数语义必须原地 clear+add**。grep 纪律：Java 方法内 `参数名 = 局部容器` 的模式全查一遍。
25. **ImageIO 两大静默坑**：①**读**坏头 BMP 抛 IIOException 可 catch 兜底（已有 tryReadBmpWithFixedOffset），但**返回 null 不抛**时不进 catch——img==null 也要走兜底分支；②**写**带 alpha 的 BMP 直接返回 false 不抛（TYPE_4BYTE_ABGR→"bmp" 不支持）——ImageIO.write 返回值必须检查并兜底（丢 alpha 合成 RGB 重写）。另：CBgraFrame 的像素级修改只落 m_pData，SaveFile 写缓存 image——**改完 m_pData 必须置空 image** 强制重建。
26. **std::map 有序性依赖（TreeMap 事故）**：C++ `std::map` 迭代=按 key 升序，Java 移植随手用 HashMap 则迭代序随机——**凡后续逻辑依赖遍历顺序（坐标表/有序收集/去重排序）的一律 TreeMap**。本例：ProtoTable 列/行坐标表无序 → 表格合并推导倒挂泛滥+列宽乱序。grep 纪律：`new HashMap` 出现在"构建坐标/索引/有序集合"语境时逐个核对 C++ 原版容器类型。
27. **生成器 init 区被注释的初始化=裸字段 null 富矿**：`//this.m_exHyperlinkAtom = new ...` 这类被注释行就是 C++ 值成员的对应物——**遇到 NPE 先查该类 init() 有没有成片被注释的初始化行**，恢复即可（本日五连：ExHyperlink/MouseInteractive/InteractiveInfo 四 String/ExtraClrScheme.clrScheme）。**甄别法（2026-12-19 Vml 家族 25→18 实修沉淀）**：被注释的 new 行要先分型——原语类型（double/int/String）注释正确（Java 零值天然等价 C++ 值语义）；**"enum 风险"字段查声明类型再定**（本例 7 个全是 public int，无需修；真 Java enum 引用才需对齐 C++ 0 值成员）；只有**对象类型且同 init 内无活 Init()** 才是真缺陷（18 处实修清单见 LibreOffice 新卡）。另：**CommonBase.reserve 的"垫 null"实现是 C++ reserve 语义错误模拟**（reserve 只留容量不动 size）——凡见到 `= CommonBase.reserve(arr, n)` 后按索引 get 的模式要警惕 null 元素。
28. **USHORT 家族再+1（GID）**：PDF 字体子集的 GID 是 unsigned short——凡 `Map<Short,...>`/`(short)gid` 的模式，GID>32767 必变负。修法：Integer key + 去 (short)。另：**SaveToStream 类的 catch 静默吞异常是"假失败/半成品文件"的温床**——写文件链路的 catch 一律打日志（本例 33KB 无 %%EOF 的截断 PDF+错误码，静默 catch 让日志看起来"几乎成功"）。
29. **页眉页脚 framePr 固定高度陷阱**：老文档页脚页码常用 `<w:framePr w:h="32768">`（固定高浮动框）——**Word 视为自动高度**（另存规范化 h=0），**sdkjs 忠实执行**导致正文区被挤压（表格重排混乱）。转换链已规范化（WriteHdrFtrItem）。鉴别路径：表格混乱但正文/样式/设置全部等价时，**查 header/footer 的 framePr**。另：**部件级二分法**（正常 docx 底座逐部件换入嫌疑部件）是"内容等价但显示不同"类问题的定位利器（V10-V24 共 15 轮 2 小时定位到单属性）。
30. **changes 目录不是纯 changes 目录**：apply_changes 成功后会把 media 图片拷回 changes/ 打进 changes.zip（版本历史机制，C++ 同款）→ **下一轮保存原地复用该目录时图片还在**，而 getDoctXml（C++ 原版同款）无过滤列全部文件给 CChangesWorker 当 change 流解析（PNG 二进制被当 `<len>;<base64>"` 流解码）。鉴别特征：保存链 AIOOBE 的**索引值=changes 目录里某个图片的文件大小**。已修（只列 .json）。另记住：`<Change>` 列表唯一消费者是 CChangesWorker，图片本体 sdkjs 从 ImagesDirectory（bin 旁 media/）取。**影响面是全家族**：getDoctXml 被 apply_changes（保存）、doct_bin2pdf（打印/预览）、doct_bin2epub/fb2/html（导出）共用——修一处全治好（先例：issue IKWODZ 的打印/预览失败随保存卡修复同日消失，真·修复前基线 doct_bin2pdf:3093 同款 AIOOBE 实证）。**对照实验基线纪律**：用户提交后 HEAD 前移，"修复前基线"必须取 `<fixcommit>^`，且 `-verbose:class` 验证 scratch class 真被加载。
31. **装箱 Boolean 裸 if 拆箱 NPE 家族**：C++ nullable 的 `m_pPointer` 是**指针**，`if (m_pPointer)`=判空；Java 移植成装箱类型后同样写法=**自动拆箱**，null 时 NPE。先例：nullable_bool.ToAttribute（documentProtection 序列化炸保存链）。grep 纪律：`if (m_pPointer)`/`if (xxx.m_pPointer)` 的装箱类型（Boolean/Integer/Long）一律 `!= null` 显式判空（同族：坑 16 NUL 终止、坑 11 `>>>`——都是"C++ 隐式行为直译成 Java 崩溃"）。
32. **GraalJS `js.nashorn-compat` 的 ES5 陷阱（2026-11-20 Excel 打印卡实锤）**：nashorn-compat=true 会**默认把 ecmascript-version 压到 5**——ES5 无原生 Promise → sdkjs 的 Closure polyfill 注册器（`nh("Promise",...)`，factory 首行 `if(Ha)return Ha`）装入自制 Promise 垫片 → 垫片调度器 `var de=kh.setTimeout` 在**模块加载时按值捕获**了 native.js 的空桩 setTimeout → **所有 Promise 异步链永不执行**（症状：cell 编辑器 zc 渲染器 null → xlsx 转 PDF 全炸 `null.Lbi`；更隐蔽的：保存链**静默丢内容**——definedNames/筛选状态/activeTab）。修复=对齐 C++ V8（完整 ES6+）：Engine 显式 `.option("js.ecmascript-version","latest")`。**排查教训**：①"引擎不排干微任务"的初步结论要用**独立最小 Context 探针**验证（默认选项下排干正常——真实环境测到的 mt=0 是垫片行为，不是引擎行为）；②尾部注入"同步化 setTimeout 适配器"无效——`de` 按值捕获早于注入；③凡 sdkjs 在服务端有"异步/deferred/Promise"行为异常，先查 `String(Promise)` 是不是 `function Da`（垫片标志）。另：Nashorn 模式（ES5.1）下该缺陷依旧，属已知边界。
33. **同一文件多套二进制语义并存——"大部分命令正常"不能证明共享工具函数正确（2026-11-20 Word 预览卡实锤）**：`NSOnlineOfficeBinToPdfStatic` 里 Path 命令**内联**写 `readInt()/100000.0`（正确：metafile 的 double=4 字节定点）、ctHyperlink/ctLink 却调 `readDouble` 函数（错：8 字节 IEEE754）→ 每坐标多读 4 字节流错位；同理字符串有三套语义（doct bin=U32+压缩位；metafile=UShort 字符数+UTF16；metafile 文本命令=U32 字节数+UTF16），`readString` 张冠李戴用了 doct bin 版。**冷路径（超链接/表单域/文档信息）的移植质量可能完全烂尾**——毒 class（C++ virtual 残留/丢常量表/错配 .m_pPointer 访问器）+ 错语义叠加，首次触达才连环爆（本例三层连环：readString→readDouble→CAnnotation 毒 class）。**纪律**：改共享读取函数前①枚举全部调用点逐一对 C++ 基准（本例 28 个调用点全 UShort 语义才敢一刀切）；②"旧语义从未工作"可数学论证时（非空字符串必越界）风险为零；③修复后产物与 C++ x2t 做**内容逐项对齐**（URI/Annots/Link/关键词计数）+ 基线掩码对比（PDF 差异应仅在 /CreationDate）。
34. **生成器"改名漏改调用目标"自递归（2026-12-19 春招简历 docx 实锤，坑 14 新形态）**：C++ 同名重载（fromXML(reader)/fromXML(node)）移植时生成器把**实现体**改名成 `SpTree_fromXML(...)`、外面留**包装器**——包装器/构造器里如果调用目标没跟着改就是**同签名自递归**（StackOverflowError，帧全被淹没看不到入口）。特征：SOE + 同一行号无限重复 + "从没被走过的代码路径首次触达"。入口帧找回法：①`-Xss228k` 压栈失败（帧窗口盖满=递归太省栈，每帧小）；②插桩打首次调用栈（`new Throwable().getStackTrace()`+static flag）。修法=包装器改调 `Xxx_fromXML`。**全库扫描**（同参自递归方法体正则）证明仅 SpTree 一处。同案例另两层：坑 26/27 的 init 被注释（CRoundRect.m_oArcSize）、坑 16 B 类 substr→substring 的**表达式形态**（`substr(nStartPos, nEndPos-nStartPos)`——先例卡 B 类扫描只匹配直接变量形态漏了这类）。
35. **bin 正文关键词验证必须用 UTF-16LE（2026-12-19）**：DoctBin 的文字编码是 UTF-16LE——用 UTF-8 搜关键词全 0 是**假阴性**，会误判"内容全丢假成功"（xls 链假成功鉴别坑 13 的 doc 版陷阱）。搜 bin 正文一律 utf-16-le（可同时试 utf-8 排除）。
36. **classes 里旧 class 行号偏移（2026-12-19）**：NPE 堆栈报 :288 但该行是**注释**——部署 classes 里的 class 是旧源码编译的行号表（ECJ/历史版本），**遇到"报错行是注释"先重编该文件再跑**，行号即对齐（真因 :279）。javap -c -l 对比字节码与行号表可提前发现不一致。
37. **回归基准漂移的二分归因流程（2026-12-19）**：verify_doc_pipeline 报"输出大小漂移"时——**逐处逆向本批修复→重跑→看是否回基准**：回=该修复所致（继续鉴定新旧哪个对）；全不回=漂移来自更早批次（本例-544B 归因上 session tab leader 修复，二分逆遍本 session 三处均不回）。归因明确后按脚本注释流程更新基准并注明日期与归因。

## 四、环境速查

- 开发实例 `C:\TomcatForDocSysDev`（PublishDev.bat 发布）；`C:\MxsDoc` 正式实例默认不碰（用户明确授权时可访问）
- Eclipse 工作区 `D:\EclipseProject\EclipseWorkspaceForDocSys`，部署目录 `.metadata/.plugins/org.eclipse.wst.server.core/tmp0/wtpwebapps/DocSystem`
- 正式库 sqlite：`C:/MxsDoc/docsys/tomcat/DocSystem.db`（repos/doc/doc_lock 表）；文档物理路径 `C:/DocSysReposes/<vid>/data/rdata/`
- 提交归属：office 核心 `git -C src/com/DocSystem/websocket/office`；office-editor 嵌套仓库 `WebRoot/web/static/office-editor`；主仓库前端 js/html；测试 test 仓库
- sdkjs 版本 7.0.1 build 37；字体库 bin/AllFonts.js+font_selection.bin（包瘦身不再随包，运行时生成）；sdk-all.cache 由 js 生成（js 是源，删 cache 自动重建）
- Office 保存三通道：服务端保存（bin+changes 重放，apply_changes 走 GraalJS + sdk-all.js）/ 前端另存为（浏览器内存态直接序列化，不重放）/ isOnlyOfficeUsed 模式（外部 x2t.exe）

## 五、接续清单（新 session 起手）

1. 读本文件 + CLAUDE.md（会话恢复协议）
2. 新的无法打开文件 → 按本文件 §二 标准流程逐个分析
3. 2026-11-11 MHT 假扩展名修复（2020年度企业基础信息表.doc）**已全部收尾（2026-11-12 用户实测确认）**，四轮修复详录见 §一 最后三行与归档卡 `已完成/CURRENT_STATE_MHT格式打开与Word本地打开不一致.md`（含官方 core 仓库溯源结论：移植源=2023-06 `HtmlFile2/htmlfile2.cpp` 老代；CBorder 短路为官方 2024-05 已修的带病移植；normalizeHtmlAttrValue 属性语义层为双方都缺的全新补齐；老 readTable 已被官方重写丢弃）。**可复用方法**：①"渲染器可信"裁定——显示差异一律回溯到我们 bin 里的值，用 word.docx 参照经同一 bin 链（DiagTiming 65→8193→65）做结构对比断言；②HtmlFile2 的样式链三级排查：GetSubClass 属性收集 → CCompiledStyle.AddStyle 分派 → CDocumentStyle/CXmlElement 写出。
4. 挂起的已知边界（MHT 卡遗留，遇到样本再修）：tr/tbody 的 align 行级继承未桥接；line-height 换算系数可疑（None→×24、Percent→×0.24，w:line 单位=1/240 行）；docDefaults=Arial 22（原版固有）vs 参照 Times New Roman——是否对齐属产品决策；td@height→trHeight 不做（对齐参照，Word 另存也丢）
4. 上一 session 遗留待办：
   - 保存失败通知（第1/2层）的最终验证与提交（清单见上一 session 末尾）
   - 可选项：Excel 保存"xlsx fallback 成功但报错"提示降噪、changesErrorHandler 降级加固、extractAllForZipFile 大小校验
   - OdfFileStatic.java:82 编译失败烙死的死类（独立隐患）
   - sdkjs 补丁升级时的重打提醒（sdk-all.js 无版本控制资产档案，补丁标记搜 "sdkjs-patch"）：**word 版 sdk-all.js:7889 commentLock-typeGuard（2026-11-12）** + cell 版 lOe（d56a0149）；**sdk-all-min.js 未打**（浏览器实测路径用 sdk-all.js）；改 sdk-all.js 后用户须硬刷新（无版本号参数，走启发式缓存）

38. **fuzz 样例的"合理拒绝 vs 真缺陷"判定（2026-12-20 hang 系列 19 个实锤）**：LibreOffice hang-*/CVE-* 是构造攻击文件，验收标准是"**不挂死+受控拒绝**"而非"能打开"。判定法=**C++ x2t 双参数交叉**：x2t 60s 无产物 ⇒ Java 秒拒/爆栈快速失败都是合理归宿（C++ 更糟）。真缺陷三类修复模式：①**StackOverflowError 穿透 catch(Exception)**——深嵌套容器炸弹爆栈后 Error 杀 websocket 线程（毒 class 同症状）；修法=转换入口 `catch (Throwable)`（Log.error 只有 String/Exception 重载，用字符串拼接+printStackTrace）。②**"上界有下界无"守卫家族**——`if (index >= size)` 到处都是，负索引全裸奔（POLE StreamIO/AllocTable.follow 连中两枪）；凡二进制解析的索引守卫 grep 补 `p < 0 ||`。③**`Stream.Init` 返 null vs 调用点 `fail()` 约定断裂**——Java Init 在流不存在时返回 null（C++ new 永不 null、异常路径），177 个调用点里 13 处判 null、其余照 C++ 写 `pStm.fail()` 直接 NPE；**不动 Init 语义**（13 处依赖），逐案在调用点补 `pStm == null || pStm.fail()`。④**写链 null 值成员**——fuzz 的 null 主题串穿到 WriteStringXML 裸 `.length()`；写链入口 null→空串对齐 C++ 空 wstring。

## 六、C++→Java 移植五类值语义缺陷与基线纪律（2026-12-23，embedded chart 链路修复实录）

**基线纪律（用户定向）**：Java 转换器行为基线 = study v9.3.1 源码；x2t.exe(7.0.1) 与源码不一致时优先 9.3.1，除非前端兼容问题才参照 7.0.1。前端 7.0.1 已支持 embedded 展开的 bin 格式（原生 xlsx 嵌入同展开）。

**五类系统性 null 缺陷（生成器通病，批量修法）**：
1. `BaseObjectPtr`(boost::shared_ptr) 成员 `.copy()` 深拷贝 → 空指针 NPE；修=引用赋值（C++ 拷贝构造即指针共享）；
2. 集合值成员（std::vector 等）漏 new → addAll/copy NPE；修=声明处 `= new Xxx<>()`；
3. `RECORD_LOAD_ANY_DATA(x)` 宏展开为 `CFRecord_LoadAnyData(record, x)`，C++ x 是值成员永非空，Java x=null 即 NPE；修=声明处 new（抽象类 BiffStructure 声明的多态字段除外，readFields 按类型赋子类）；
4. nullable 直拷贝 `a.m_pPointer = oSrc.a.m_pPointer` 双端任一 null 即 NPE；修=null 守卫引用赋值；
5. oox 包 StringWriter/嵌套结构成员（_drawing_state/_fill/_color 等）漏初始化。
   - 通用守卫（不改已工作语义）：`if (this.x != null && oSrc.x != null) this.x.copy(oSrc.x); else this.x = oSrc.x;`

**语义级陷阱（逐个排雷）**：
- 同名类 XLS/XLSB 双包（RgceArea/RgceLoc）：生成器可能错 import XLSB 版，字段类型应为 XLS 版（PtgRef3d 有手工修正先例；PtgArea/PtgArea3d 本日同修）；
- C++ `map::operator[]` 自动插入空值 vs Java `Map.get` 返回 null（GelFrame.continue_records）；
- 虚方法覆盖：子类签名 `checkNextRecord(short,int)` ≠ 基类 `(int,int)`（重载不覆盖），虚调用落入基类抛"未被重载"；
- C++ `memset(p,0,4*8)` 字节数 vs Java `Arrays.fill` 元素个数；
- C++ `operator==` 值比较 vs Java `==` 引用比较（CellRef.equals 只比 row+column，SIIndex chart 缓存全靠它）；
- C 风格兄弟类型强转（FillColor/FillColorExt）→ Java 用共同基类引用。

**毒 class 新证（坑 21）**：`MsBinaryFile/CRYPT/BinaryCodec_RCF.java` 调 `DigestMD5.Raw/copy`，源码里这些方法只在注释块（classes 旧 class 是完整版编译产物）——该文件不可重编译，批量修改脚本必须排除 CRYPT 目录。

**工具与流程坑**：
- 编译验证必须 `${PIPESTATUS[0]}` 或重定向检查——`| head` 后 `$?` 是 head 的，会吞 javac 失败（本日假通过三轮）；
- javac 中文错误=GBK 编码，grep 匹配不到"错误"，重定向后用 python 按 gbk 解析；
- NPE 栈行号 JIT 内联下会偏移，`-Xint` 拿精确栈；结果反常先 `ls -la` 对比 class/源码时间戳；
- 批量改 Java 源：字节级+行首锚定（`(?m)^`）+泛型禁止跨行（`[^;=]` 含 \n）+行尾 `[ \t]*\r?$` 兼容 CRLF；改后 `git diff --ignore-cr-at-eol --stat` 核对量级；
- Defender 实时扫描新解压 .xls/.xlsx 可达 20s/文件（同 hash 缓存后消失）——"首跑极慢、复跑快"先怀疑它；
- DiagTimingDual 同 JVM 双跑区分冷启动与真实耗时。
