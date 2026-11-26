# Agent 跨聊天 Office 占用修复

## 问题与修复

2026-11-12 10:11，用户在新聊天要求删除《上海科技大学-人物信息汇总.xlsx》的“报考动机”类别。上一聊天的任务已经结束，但 AI 编辑实例仍处于 120 秒空闲保留期。新聊天的 6 次实时读取及 1 次截图均被 DOCUMENT_BUSY 拒绝，未发生写入。

提交 `a60ddd3ea` 修复了以下行为：

- 同一用户在另一聊天读取同一文件时，如果旧任务已经结束、没有排队任务、没有在途 Office 调用，并且实例未在关闭，则直接转移现有编辑实例。无需等待空闲回收，也无需关闭人工编辑器。截图、核验保存和撤销预检使用同样规则。写入和关闭操作不能直接接管另一聊天的实例。
- 已运行的任务、待执行的追加消息、保存关闭中的实例及其他用户的聊天仍保留原有隔离。交接使用会话锁的非阻塞获取，避免两个聊天撤销时互相等待；旧聊天的停止操作不会关闭已经转移的实例。
- Office 占用错误说明具体原因，并要求停止当前无效重复调用。未知写入回执仍禁止重放。核验器自己的详细诊断保留。
- 只完成读取而未成功写入时，回复明确显示“没有成功的写入”。
- XLSX 工具首次描述和能力回执明确：clear_range 清空内容并保留格式、行位置；当前不支持删除整行并上移后续行，不得承诺整行删除。

本次没有操作用户原始文件中的类别内容。

## 验证

12 个相关测试类最终通过，无断言跳过。覆盖生命周期、会话持久化、取消、追加消息、收尾、工具契约、Office 核验和 MVC 注册。核心 4 类共 1,372 项检查：

| 测试类 | 通过检查数 |
| --- | ---: |
| TestOfficeCoEditLifecycle | 176 |
| TestAgentRunService | 640 |
| TestRunSteering | 221 |
| TestOfficeToolFactory | 335 |

同一用户新聊天立即接手、跨用户隔离、执行中及保存中拒绝交接、授权撤销、旧聊天取消、撤销预检接回、排队任务保留归属、双向交接不死锁均有回归覆盖。锁实现改用 ReentrantLock 后，相关并发测试将线程等待状态断言从 BLOCKED 更新为 WAITING；最终均通过。

测试报告：

- `/private/var/folders/kt/3gsqxtds2lj8mmr89fgwpqnm0000gn/T/docsys-agent-tests-52o1w1ec/report.json`：接口、工具目录及核心首轮。
- `/private/var/folders/kt/3gsqxtds2lj8mmr89fgwpqnm0000gn/T/docsys-agent-tests-jd08_zns/report.json`：6 类相关测试通过；RunSteering 当时的旧线程状态断言失败，已在下一报告修正。
- `/private/var/folders/kt/3gsqxtds2lj8mmr89fgwpqnm0000gn/T/docsys-agent-tests-koygo_u1/report.json`：核心 4 类最终全部通过。

生产构建通过：431 个业务源码及独立 Office 核验进程。

## 8100 真实验收

使用既有 `user:2 / deepseek-flash`，实际 Agent HTTP/SSE、实际 Office worker、手动权限模式下精确核对工具参数后确认，未使用模拟模型。验收脚本：`scripts/acceptance/office-chat-handoff.py`。

1. 聊天 A 在一次性 XLSX 的 Data!A1:B2 写入“基本信息/保留、报考动机/待删除”，并独立核验。
2. 聊天 B 在 A 结束后 6.521 秒读到当前值，清空 A2:B2，再次核验。两轮使用同一个 worker PID 90354，排除了等待 120 秒回收后重开的情况。
3. B 撤销自己的清空，保留 A 的写入；A 再从 B 接回实例撤销自己的写入。两次撤销均成功，后续真实模型只读核验及快照检查通过。
4. 四份 XLSX 快照的哈希和保存水位均核对通过。Data!D5、Other 工作表及其他区域保留。模型配置未变。

首次验收在最后删除临时文件时因退出后的延迟保存未完成而失败；功能、两次撤销及快照检查已全部通过。随后只读确认 REPOSITORY_CURRENT，删除临时文件并通过目录列表确认不存在，两个测试聊天也已删除。脚本现已加入删除前等待保存状态及删除后列表核对；这段清理流程在本轮以独立 HTTP 检查完成，未重复执行整套模型验收。

最终证据：`devDocs/验收证据/Office跨聊天交接-2026-11-12/result.json`。原始测试快照保留于 `/Users/freopen/.local/share/docsys-dev/deployments/office-handoff-20261112-110113/acceptance/`。验收是确定范围的内容清空，不证明 XLSX 整行删除能力，也没有人工编辑器并发输入的视觉验收。

交付前另一个并行任务部署了 `4a402248e` 并重启服务；复查本次三个核心类源码及部署产物仍一致。在新 PID 91532 上完整重跑同一真实模型验收，接手间隔 6.054 秒，四轮全部 completed、两次撤销成功、四份快照全部通过。清理阶段的只读 document-state 在延迟保存期间返回 HTTP 409；保存结束后确认 REPOSITORY_CURRENT，再删除并核对不存在。脚本已针对这一明确的只读暂忙响应等待；模型操作及未知写入均未重试。第二份报告为同目录 `result-after-restart.json`，原始快照在上述部署目录的 `acceptance-after-restart/`。

## 部署

等待当时 8100 上已有任务结束，核对 PID 78201 为项目开发 Tomcat，发送 SIGTERM 并确认端口释放。按 build、deploy、run 顺序更新。

- 地址：<http://127.0.0.1:8100/DocSystem/>
- 本轮初次启动 PID：90243；经并行任务重启后，交付时 PID：91532。
- 初次部署日志：`/Users/freopen/.local/share/docsys-dev/deployments/office-handoff-20261112-110113/startup.log`。
- 当前运行日志：`/Users/freopen/.local/share/docsys-dev/deployments/journey-loop-20261112/startup.log`。
- 停止：先 `lsof -nP -iTCP:8100 -sTCP:LISTEN` 核对仍为本项目进程，再 `kill -TERM 91532`（若后续重启，应使用新 PID）。

首页、Agent 页面 HTTP 200，部署的三个核心类与本轮构建哈希一致，以上真实验收全部在新版 8100 上完成。工作区其他并行任务的修改未纳入本次提交。
