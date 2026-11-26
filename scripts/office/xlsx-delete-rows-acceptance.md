# XLSX 整行删除切片交付 — 2026-11-12

## 状态

原生整行删除、结构冲突预检、双编辑器协作和原生文件转换后的重新打开均已通过本切片测试。测试路由加载工作区 adapter；转换使用私有目录中的补丁 SDK。未提交、未部署、未重启 8100，尚不构成部署后 HTTP 快照及真实模型验收通过。

## 契约

操作：delete_rows；参数：sheetId、row、count、expected；可选 sheet 用于一致性检查。不允许 cell/range/column。

- row 从 1 开始，count 为连续整行数，取值 1～1000。
- 精确读取待删行，例如 office_read 的 A3:G4 返回 deleteRows:{row:3,count:2,expected:…}。令牌校验覆盖这些行的所有存储列和行属性；删除影响整行，包含读取范围之外的列。
- 运行边界：row + count <= 10001；各表模型最多 10,000 行；工作簿最多 10,000 个存储单元格；序列化结构快照最多 1 MiB。超出返回 ROW_STRUCTURE_TOO_LARGE。Java 的物理坐标 schema 可保持 Excel 上限。
- 普通读取即使遇到不支持的结构，也继续返回 cells、rows、columns、rangeExpected；仅 deleteRows 返回 supported:false 和明确错误码。

## 支持边界

工作簿中存在合并、结构化表/筛选、绘图、批注、透视表、条件格式、超链接、数据验证、命名范围、数组公式、分组行等结构时，明确返回 UNSUPPORTED_ROW_STRUCTURE。普通公式、跨表公式、常规样式、行高和隐藏行使用原生模型移动。

结构操作获取各表原生工作表锁，覆盖跨表公式变化。授予后重查工作表集合、结构和 expected。标准保存/flush 释放锁。

持久化只对签名做两项有证据的规范化：非自定义自动行高缓存，以及 Solid 填充未使用的背景色。前景色、其他填充、内容和公式继续严格校验。

## SDK 补丁

patch_sdk.py 增加行删除/插入历史重放的 native 判断，跳过转换进程中不存在的浏览器视图更新，保留数据与公式重放。

- 原始 SDK SHA-256：c2369882f23f5b35665b092ea45b79f8e98c586c3524a6f937a45d0a57614212
- 新补丁输出 SHA-256：2d0a2d629e128f4f9b8230568c71b214045cf1a71be42c8709c1b129ce6b9d5f

现有 scripts/dev.py deploy 调用 patched_cell_sdk()，读取源 WebRoot/web/static/office-editor/sdkjs/cell/sdk-all.js 并写入部署副本对应路径。无需改 jar 或重新构建固定引擎 jar。补丁验证固定输入/输出 hash、幂等、未知与半补丁输入拒绝。

readDimension 同时纳入 Russell 的定点修复：通过 lDa 获取实际行的 nativeHeight/autoHeight/customHeight；不把 LHb 返回的默认行当成真实行。dimensionSnapshot 不变。

## 最终证据

- /tmp/xlsx-delete-rows-Ni46TA/result.json：9 项真实双编辑器检查通过，包括真实跨表区域锁拒绝、flush 释放、三次非连续删行、跨文件物化重开。
- /tmp/xlsx-delete-rows-Ni46TA/ooxml-check.json：独立解析最终 XLSX；所有原始值、类型、公式恢复，人工备注 B5 保留。
- /tmp/xlsx-delete-rows-Ni46TA/reopened-restored.xlsx：最终恢复文件。
- /tmp/xlsx-delete-rows-native-final.json：原生 SDK + adapter 离线回归通过。50 次删除批次在第 5 次写入前拒绝，前 4 次都有日志并全部恢复；回复 2,088,357 字节、日志 2,084,025 字节。
- node scripts/office/test-spreadsheet-ranges.mjs --unit：通过。
- PYTHONDONTWRITEBYTECODE=1 python3 scripts/office/test_patch_sdk.py：2 tests 通过。
- JavaScript 语法检查和 git diff --check：通过。

## 主线集成文件

本切片修改：

- scripts/office/docsys-ai/spreadsheet.js
- scripts/office/patch_sdk.py
- scripts/office/test-spreadsheet-ranges.mjs（仅补 lDa 测试替身）

本切片新增：

- scripts/office/test-spreadsheet-delete-rows.mjs
- scripts/office/test-spreadsheet-delete-rows-live.mjs
- scripts/office/test_patch_sdk.py
- 本文件

plugin.js 与所有 Java 文件均未由本切片修改。scripts/office/build_backend.py、PPT/Word SDK 补丁及 fixtures 属于其他并行工作，不纳入本切片清单。live 测试使用主线 scripts/acceptance/OfficeJourneyFixture.java 创建隔离费用表。

## 部署后验证

### 2026-11-12 预算函数的真实桥接编译回归（未部署）

- 根因：OnlyOffice callCommand 把函数源码中的反斜杠加倍后再 eval；预算函数的 Unicode 区间正则因此抛出 Range out of order in character class。SDK 吞掉异常，插件没有结果回执，所有 XLSX 读取最终超时。
- 真实浏览器旧版对照：/tmp/xlsx-delete-rows-CIyFqT/result.json；实际 eval 源码：/tmp/xlsx-delete-rows-CIyFqT/serialized-command.js。使用全新 disposable 文件，仅 route 插桩测试浏览器中的 SDK，未部署。
- 修复：journalBytes 直接计算 UTF-8 字节数与 Unicode 转义的长度差额，不生成转义字符串、不使用 Unicode 正则；保持预算上界。live runner 增加 SDK 源码变换后的编译预检、30 秒命令超时和预算拒绝检查。
- 修复后 /tmp/xlsx-delete-rows-FndjA7/result.json：10 项真实双编辑器检查全部通过，包括首次 read、peer 锁冲突、删行与跨表公式、同步、人工备注保留、关闭重开。运行使用部署后的 HTTP snapshot，但 adapter 为测试浏览器加载的当前工作区源码；未部署到 8100，未提交。
