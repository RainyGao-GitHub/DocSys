# CURRENT_STATE_Excel转换挂死forum-mso-de-48440（任务卡）

> 状态：**已修复待用户浏览器复核（2026-12-24）**:20+ 分钟挂死 → **2 秒**转完(ret=0,25663B,FT 表+德语内容+图表,与用户 Office 截图一致);根因=ChartSheetSubstream rt_Obj case 一处**直译错误**(mandatory(ExternSheet) 应为 mandatory(objects)),已部署 dev Tomcat(md5 回验+清缓存+reload 200),嵌套仓改动待提交
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xls/长时间无法打开/forum-mso-de-48440.xls`（100KB,OLE 正常;单表 FT,德语瀑布图数据+1 嵌入图表,用户 Office 实测正常打开）

## 根因（2026-12-24 jstack 三采样定位）

- **误译点**：`ChartSheetSubstream.java` rt_Obj/rt_MsoDrawing case(物理 562 行,javac 行号 577——本文件 139 行前有 15 个孤立 `\r`,行号换算差 15):
  - C++(`ChartSheetSubstream.cpp:292-304`):`OBJECTS objects(true); if (proc.mandatory(objects)) { m_OBJECTS = ...; }`
  - Java 误译:`OBJECTS objects = OBJECTS.Init(true);`(构造后没用!)`if (proc.mandatory(ExternSheet.Init())) { m_ExternSheet = ...; }`——疑从隔壁 rt_ExternSheet case 抄串;**m_OBJECTS 字段整个被生成器漏掉**(仅存于文件内嵌 C++ 注释里);
- **死循环机理**:图表子流遇到 Obj/MsoDrawing 记录(本文件瀑布图带嵌入对象)→ case 要求 ExternSheet 类型→mandatory 失败(当前记录是 Obj,类型不匹配,getNextRecord 不消费不匹配记录)→克隆进 wanted_objects(**每轮 +1,列表无限膨胀**)→回到 while(true)→getNextRecordType 仍返回 rt_Obj→**无限循环**;jstack 三采样同帧(RUNNABLE @ BiffRecord.read:166→readChild:301 wanted_objects 重试),debug 字符串拼接(`reader.getClass()`)吃 CPU;
- **症状特征**:info 日志只打 ~76 行 skip(4.5KB)后**静默自旋**——日志停止≠转换推进,排查时别被"日志停了"误导。

## 修复（3 处,单文件 ChartSheetSubstream.java）

1. 补 `public BaseObject m_OBJECTS;` 字段(对齐 C++ BaseObjectPtr 成员);
2. copy 方法补 `this.m_OBJECTS = oSrc.m_OBJECTS;`(shared_ptr 共享赋值语义,同 m_ExternSheet 行);
3. case 块改回 `if (proc.mandatory(objects)) { m_OBJECTS = elements_.lastElement(); ... }`(带根因注释)。

## 验证

- **挂死文件**:ret=0 耗时=2s bin=25663B(x2t 基线 56534B,同量级);bin 含截图全部德语表头(steigend/fallend/unten/Null-Linie/Treppe/Fehler);回读 1 sheet **FT**+单元格数据+chart1/2/3(x2t 的 bin 是 v2 格式无 utf16 串不可直接对比字符串,x2t 内容量同源);
- **回归 10 样本全绿**:xor 1040402B/pivot-getpivotdata 12777B/tdf112501 36666B/pictureOrder 289946B/embedded-chart 5542B/selfseriesadd 7275B/pivot-1 29268B/tdf124525.xlsx 13077B 精确一致;XOR 加密组拒绝行为不变;
- **70G 日志源头**:即本挂死在服务端重试下的产物,根治=本修复;`record skipped` 已是 Log.info(从 C++ warning 降过级,本次排查立功,不再降级)。

## 环境与命令速查

沿用《CURRENT_STATE_Excel文件无法打开批次.md》全部速查;jstack 用 JDK17 的(`"/c/Program Files/Eclipse Adoptium/jdk-17.0.17.10-hotspot/bin/jstack.exe" <pid>`,jps 同目录);嵌套仓提交纪律同前。

## 验收标准

- ~~秒级转出 56KB 量级 bin~~ → **已达成**(2s/25663B);回归无新异常 → **已达成**;
- 用户浏览器复核(FT 表内容/图表显示)→ 待办;
- 嵌套仓提交 → 待办(与用户自提交习惯一致,或我代提交)。
