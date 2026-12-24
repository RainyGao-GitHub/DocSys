# CURRENT_STATE_Excel转换挂死forum-mso-de-48440（任务卡）

> 状态：**待开始**（2026-12-24 建卡,**独立分析,不与其它 Excel 遗留项混做**——用户定向）
> 测试文件：`C:/DocSysReposes/1/data/rdata/Excel文件无法打开/xls/长时间无法打开/forum-mso-de-48440.xls`（100KB,OLE 正常）

## 现象与已固化的证据（2026-12-24）

- **Java 转换挂死级慢**：DiagTiming（from=258 to=8194）跑 **20+ 分钟未完成**,日志停在大量 `The record has been skipped (RK/Formula/MulBlank/...)` 刷屏后不再前进（时间戳 07:24:43 后无输出）,诊断进程被手动 kill;
- **x2t 秒级转完**：exit=0 bin=56534B 真内容（基线存 `D:/Dev/DocSys/build-test/excel-xls-diag/x2tsub_forum-mso-de-48440.bin`）;
- **性质**：真性能缺陷（疑似死循环/平方级循环),不是格式不支持——与 Word 批"长时间打不开"的 Defender 首扫假象**完全不同**;
- **连带问题**：挂死期间转换器往 stdout 狂刷 "record skipped" ——这是 `docsys_console.log` 一天涨到 70G 的主要推手之一（已给 `docsys_start_hidden.bat` 加启动轮转兜底,但源头未治）。

## 排查思路

1. 复现挂死（DiagTiming 后台跑）,期间 **jstack 抓线程栈**（或 -Xint 跑配 jdb stop）定位循环点——record skipped 刷屏说明 BIFF 记录遍历没推进,疑:记录偏移回退/某 record read 后位置不动导致 while 真循环,或 Substream 循环依赖;
2. 对照 9.3.1 `core/MsBinaryFile/XlsFile/Format` 相应记录处理（RK/Formula/MulBlank 的 skip 分支与流位置推进逻辑）;
3. 修死循环本身;顺带评估 "record skipped" 日志降级（Log.error→debug/计数化）,治 70G 日标源头;
4. 验收:该文件秒级~十秒级转出 56KB 量级 bin,全 39+34 样本回归无新异常。

## 环境与命令速查

沿用《CURRENT_STATE_Excel文件无法打开批次.md》全部速查;jstack 用运行 Tomcat 的 JDK8（`C:/TomcatForDocSysDev/docsys/tomcat/java/jre/bin` 若无 jstack 则用 DiagTiming 独立进程配 jdb）;嵌套仓提交纪律同前。
