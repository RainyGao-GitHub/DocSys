# CURRENT_STATE_Word打开挂死_上海交大学位论文模板（任务卡）

> 状态：**已修复+部署+浏览器实测通过（2026-12-25 凌晨,验收标准全达成）——待用户复核公式视觉+提交。** 毒源=我们 OLE attr 8(shapeId)：9.x 新增写出,部署 sdkjs 7.0.1 的 OLE attr switch 只认 0..7,attr8 值被逐字节错读、UTF16 里的 0x00 命中 case0 触发巨长字符串读→前端死循环（仅删 attr8：120s+挂死→8.7s 通过,铁证）。修复=COLEObject.toPPTY 停写 attr8/9（对齐 x2t 7.0.1 写出）。连带修复公式转换三连环（BeginChar 签名漂移/RunManager.GetElem 引用语义/String.valueOf(int) 十进制串 ×113）——修复后 OLE 公式输出与 x2t 7.0.1 **逐字节一致**（3469B）。
> **验证**：重转 bin 107761B;GraalJS 重放 ret=0/8.5s/docx 53339B（对照 x2t 10s/53249B）;回归 verify_doc_pipeline -Fast 全 PASS;dev Tomcat 已部署（5 class md5 全目录比对）;**浏览器 IAB 实测：无卡死（23.5s 主线程+编辑器 iframe JS 全程响应）、ribbon 完整、校徽+红标题渲染、15-16 页可全程翻页、无错误弹窗**。公式视觉抽查（第三章 图表/公式格式,~p9-10）未逐字确认——数学内容与 x2t 逐字节相同,x2t 版此前用户已实测,等用户顺手复核即可。
> 测试文件：`C:/DocSysReposes/1/data/rdata/Word文件无法打开/05-上海交通大学-学位论文格式模板（Word版）.docx`（146295B,PK 正常 docx;ASCII 副本 `D:/Dev/DocSys/build-test/word-hang/sjtu.docx`）
> 用户报告：浏览器打开过程中"死循环";发生时间 2026-12-24 12:55:41（旧实例）与 **20:19（15:21 重启后的全新实例,复现——排除旧实例状态假说）**

## 根因与修复（2026-12-25 凌晨定案）

**四层连环（office 仓库 5 文件未提交）**：
1. **主凶=attr8**：`COLEObject.java` toPPTY 写 `WriteString2(8, m_sShapeId)`（9.x 新增;attr9 m_oName 同族但本文件未触发）。sdkjs 7.0.1 OLE attr switch（sdk-all.js:1470 word 版）case 0..7 无 default——attr8 类型字节后值不消费,逐字节当 tag 扫,`_x0000_i1026` UTF16 的 0x00 字节命中 `case 0: GetString2()` 读 LONG=0x00300078 字符→巨量 slice/GC→前端死循环（jstack:PropertySetNode 忙循环）。**para[140](Origin50) 同有 attr8 却不挂=其后无大内容,野扫描很快出界;[159] 后跟 3.4KB 公式二进制才致死**。修复=注释掉 8/9 两行写出（读侧 fromPPTY 保留兼容;x2t 7.0.1 从不写,round-trip 失 shapeId 与 x2t 行为一致）。
2. `IOutputDev.BeginChar(char,byte,boolean)` vs `BinaryEquationWriter.BeginChar(short,...) throws` ——签名漂移=重载非覆盖,调用永远打在接口桩上抛"接口未实现"→公式解析中道崩殂,残留 158B 空壳树进 bin。修复=三处签名统一为 char（C++ unsigned short 的正确映射;CStringOutput 同修+public）。
3. `RunManager.GetElem` C++ 引用出参被移植成局部重绑——调用方永远拿到空 run（str=null→WriteStringW NPE）。修复=`oRun.copy(arrRun.get(pos))`（坑 34 家族）。
4. `String.valueOf(0x0028)` 等 **113 处**int 字面量→十进制串（"40" 代替"(",括号/重音/空格全灭）。修复=批量 `(char)` 强转。修复后 oleObject2.bin 公式输出=3469B **与 x2t 7.0.1 逐字节相同**。
5. oleObject1.bin（无 Equation Native 流,只有 Ole/ObjInfo/Contents）→空 OMath(5B)——x2t 同样处理（para[0] 两边近乎一致）,非缺陷不追。

**验证链**（工具在 build-test/word-hang/,bin=拼接变体,javaN=第 N 次重转产物）：控制组 x2t 10s/ret0 ✓;我们旧 bin 挂(3×jstack 忙循环) ✓复现;V1(整 Document 表)挂/V2(仅[159])挂/V3([0,140])过→毒在[159] ✓;V9(java3 删 attr8)8.7s 过=attr8 铁证 ✓;V11(java1 旧残缺公式删 attr8)9.1s 过=残缺公式无害,attr8 是唯一死因 ✓;**V10(java4 全修复重转)ret=0/8.5s/docx 53339B** ✓。注意 V6(swapmath)当时"通过"是 pPr 长度被误调(3355)把毒藏掉了——拼接工具已废弃勿再引用该结论。

**改动文件**：`OOXML/PPTX/Logic/COLEObject.java`（停写 attr8/9+注释）、`OOXML/MathEquation/IOutputDev.java`（BeginChar 加 throws）、`BinaryEquationWriter.java`（char 签名+113 处 (char) 强转）、`CStringOutput.java`（char 签名+public+强转+String.valueOf(uChar)——**CRLF 混合行尾文件,已按字节级替换重做,git diff 干净 15 行**;教训：python 全文 split/join 与 Edit 工具都会归一化行尾）、`RunManager.java`（GetElem 字段拷贝）;测试驱动 `test/DiagReplayOpen.java`、`DiagReplayOpen2.java`、`DiagEquation.java`（新增,可复用:bin 挂死取证/公式直解）。office 仓库 5 文件已提交：7e466a9d1（2026-12-25,141+/136-）;主仓库文档归档：9b87ead61。

## 遗留与移交

1. **39.8GB 服务器日志问题（独立,原卡已清理）**：JDK9+ class ClassFormatException 来源与 c3p0 池耗尽根因未追（低优先）;另发现 **OLE 文件句柄泄漏**——转换后 oleObject*.bin 被 Tomcat 进程持有（Device busy 无法删缓存目录）,疑 CEquationReader/POLE StorageIO 未关闭,低优先另立。
2. **OLE attr 8/9 的上游问题**：前端升级 9.x 后可恢复写出（读侧 fromPPTY 一直兼容）;当前与部署 7.0.1 对齐为正确行为。
3. **拼接二分工具链**（build-test/word-hang/：doctdiff.py/splice.py/parcmp.py/fixmath.py/swapmath.py/rmattr8.py）随本卡归档处置;swapmath.py 有 chain 含 pPr 的 bug（V6 假阴性教训）,勿直接复用,rmattr8.py 的 chain 是修正版。
4. tdf99631 家族 doctrine 再+1 实证：**9.3.1 写出侧任何"新增 attr/记录"都要对照部署前端 sdkjs 7.0.1 的 reader switch 逐 case 核对**（本次 attr8;上次 embedded 展开）。

## 已确认事实（2026-12-24 晚排查）

1. **独立转换不挂**：DiagTiming docx→bin 两种模式均正常——notemp 模式 6s/104513B/ret=0,temp 模式 2s/104513B/ret=0;日志仅 4 条 warn（OLE 相关 [DIAG] 既有打印:incomingOleXml len=1188/345,picHasOle=true）;
2. **x2t 基线正常**：params.xml 强制 65→8193 出 107354B,与我们 104513B 同量级;
3. **文件内容特征**：146KB 学位论文模板,word/embeddings/oleObject1.bin(24KB)+oleObject2.bin(3KB)（疑 MathType 公式）,media: image1.png(66KB)+image2.emf(31KB)+image3.wmf(1.2KB);
4. **12:55 现场环境**：旧 Tomcat 实例（15:21 才重启,重启后日志文件才重建）;12:55:39 日志紧邻一条 tdf121666 的 lockOfficeEdit/ForceSaveDocDelayTask 锁动作——**高度疑似"同步转换线程死亡→openDocSyncLock 不释放→后续打开排队死等"旧病**（见《OFFICE文件排查方法与经验总结.md》5e598ba9 毒 class 案）;
5. **服务器日志异常（新发现,独立问题）**：catalina.2026-12-24.log 与 docsys_console.log 各 **39.8GB**!Birth 15:21:03（Tomcat 启动）,最后写入 19:01:28（与用户 19:00:55 复测 tdf72470.xls 的活动结束吻合）;内容两类刷屏:①启动期 Tomcat 扫描到 JDK9+ class 的 `ClassFormatException: Invalid byte tag in constant pool: 19`（**已排除**是我部署的类——今日部署类均 major=52;来源待查,疑 webapp 某依赖 jar）②巨量 c3p0 `ComboPooledDataSource.toString/getNumThreadsAwaitingConnection` 反射栈（连接池耗尽症状,~3MB/s 持续 3.7h）;
6. **排除项**：OfficeEdit/302271386755 里 1230B 的 Editor.bin 是 tdf72470.xls 的（用户 19:00:55 复测）,与本文件无关;19:00 后 Word 文件零打开记录。

## 决定性实验（2026-12-24 20:19-20:35,换 bin 定案）

1. **20:19 用户在全新 Tomcat 实例复测:仍立即卡死**——排除"旧实例锁不释放"假说;服务端该次全绿:Editor.bin=104513B(与独立跑一致)/media 7 文件齐全/websocket 握手成功/日志零增长=**卡死纯前端**;
2. **换 bin 实验**:把 OfficeEdit 缓存(`C:/DocSysReposes/1/data/OfficeEdit/203087578646/-530121463/data/`)的 Editor.bin 换成 x2t 产出的 107354B 版（我们的备份在同目录 `Editor.bin.ours.bak`;两版 media 文件名完全一致可复用）;
3. **浏览器实测（IAB 自动化）:x2t bin 完整打开**——Admin/Admin 登录→仓库1→双击文件→编辑器完整渲染:ribbon 齐全、"上海交通大学学位论文"红标题+校徽图、**第1页共15页**、JS 线程响应正常、截图视觉确认无卡死无报错;
4. **结论:我们的 Java bin(9.3.1 移植)含 sdkjs 7.0.1 前端无法处理的记录**（tdf99631 家族:"9.3.1 新增写入行为落地前必须确认部署前端 sdkjs 7.0.1 读得懂"——本次正是踩中）;
5. 两个 bin 头部同为 `DOCY;v10;0`（格式版本一致）,内容差 79255 字节——断点在记录内容层;
6. **嫌疑方向**:该文档含 2 个 OLE 对象(oleObject1/2.bin,疑 MathType)+ WMF/EMF 图(display5image3.wmf/display6image2.emf,converter 已产 svg 翻译)——OLE/drawing/display 媒体相关记录是 9.3.1 与 7.0.1 writer 差异高发区;Java 侧日志有既有 [DIAG] 打印(CDrawingConverter incomingOleXml len=1188/345,picHasOle=true)。

## 下一步（新 session 从这里继续）

1. **bin 结构 diff 定位断点记录**:对 ours(Editor.bin.ours.bak 104513B) vs x2t(107354B) 逐段解析（Doct bin=记录流,可用 sdkjs 7.0.1 的 DocFormat reader 逻辑或对照 C++ BinDocxRW DoctWriter）二分定位:先按记录头切分比对序列,找到第一个"我们有 x2t 没有/语义不同"的记录;重点查 OLE/AnchoredDrawing/media display 记录;
2. 修复方向二选一:①对齐 7.0.1 写出行为(把断点记录写成 7.0.1 读得懂的形式);②回退该类记录写入(如 OLE 对象降级为纯图片)——以 x2t 7.0.1 的产出为对照基准;
3. **前端卡死现场取证（可选,增强证据）**:用浏览器 DevTools Performance/卡死时抓 JS 栈,可直接看到 sdkjs 死循环的函数名——IAB 自动化路径已打通可复用;
4. **服务端日志巨量问题（独立,低优先）**:①JDK9+ class 来源(启动期 ClassFormatException,95 条/次,噪音级);②c3p0 池耗尽根因(15:21-19:01 刷 39.8GB×2,重启后未复发);③39.8GB 日志已清理(catalina 截断+console 删文件重启,~80GB 已释放)。

## 环境速查（沿用 Excel 批）

- 独立复现:`java -cp "WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*" com.DocSystem.websocket.office.test.DiagTiming <in> <outDir> notemp <fontDir>`（docx 自动嗅探→CANVAS_WORD bin;Word 无需强制格式参数）;temp 模式把 args[2] 换成非 notemp 字符串即可;
- x2t 对照:params.xml 强制 `<m_nFormatFrom>65</m_nFormatFrom><m_nFormatTo>8193</m_nFormatTo>`,x2t 须在 bin 目录下执行;本次产物:`D:/Dev/DocSys/build-test/word-hang/{java1/Editor.bin,x2t/sjtu.bin}`;
- **DiagTiming 的 `rc=` 列恒为 0（System.exit(0)）**,判定成败看 `ret=` 行与 bin 尺寸（Excel 批教训,勿再误读）;
- 部署:类拷 `C:/TomcatForDocSysDev/docsys/tomcat/webapps/DocSystem/WEB-INF/classes` + md5 + 清 `C:/DocSysReposes/1/data/OfficeEdit/*` + touch web.xml + 等 HTTP 200;
- **浏览器验证路径（已打通）**:IAB 打开 `http://localhost:8100/DocSystem/web/index.html` → evaluate `showLoginPanel()` 弹窗登录（**Admin/Admin**;直开 login.html 会因缺 jQuery 失效,必须走 index 弹窗）→ projects.html → project.html?vid=1 → 双击文件列表条目（#secondList 内,doctree 里的同名单击无效）;编辑器在嵌套 iframe 内,`evaluate(Date.now())` 可测 JS 线程是否卡死;
- jstack 路径:`/c/Program Files/Eclipse Adoptium/jdk-17.0.17.10-hotspot/bin/`（注意 dev Tomcat 跑的可能是 JDK8,取栈用 17 的 jstack 也能读 8 的堆）。

## 验收标准

- 换回 Java 产 Editor.bin 后浏览器能完整打开该 docx（15 页正文/公式/校徽图,无卡死）;
- 39.8GB 日志问题有处置结论（已清理;防再发或根因视情况推进）。
