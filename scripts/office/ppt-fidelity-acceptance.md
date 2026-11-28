# PPT 保存保真回归记录（2026-11-12）

本切片未提交、未部署、未重启 8100；没有修改 Office adapters 或 scripts/dev.py。

最终构建：`/tmp/docsys-ppt-fidelity-build-20261112-final/`。

| 产物 | SHA-256 |
| --- | --- |
| mxsdoc.jar | a58cd8974e71926e30423a8ff96f9f43faefc5c25b6e08f559783641156c4c8d |
| sdkjs/slide/sdk-all.js | bccd2e85640cc0338472e0d73f9ab527a36666176f943774ea2b5dea9d23a73d |

重复干净构建与候选 c 的 jar、SDK 字节相同；原有 Binary_rPrReader/Writer overlay 保留，其回归通过。build.json 记录四个引擎类、输入文件和 SDK 的 hash，其余转换引擎仍为固定发布依赖。

## 修复范围

- 外仓 `OOXML/PPTX/Logic/FontCollection.java`：恢复导出当前字体集合的 script/typeface 映射。
- 外仓 `OOXML/PPTX/Logic/TextFont.java`：恢复 pitchFamily、charset、panose 写出。
- 外仓合计新增 5 行、删除 24 行；准确补丁 `/tmp/docsys-ppt-fidelity-office-source.patch`。开始时外仓干净，没有覆盖其他改动。
- 本仓 `build_backend.py`：保留现有 rPr overlay，增加两个字体类的源码编译及固定依赖名称适配，输出固定版本 slide SDK 的读写补丁。
- SDK 补丁仅修复已复现的备注过滤、字体映射及元数据、百分比间距、kerning 和母版断行/标点布尔属性的读写与复制。没有原 OOXML 回填。主动修改主题和备注后的最终值已单独验证。

## 部署接入

由主线在 dev.py 的部署流程中调用 `office.build_backend.patched_presentation_sdk(content)`，将返回 bytes 写到部署目录 `web/static/office-editor/sdkjs/slide/sdk-all.js`。浏览器和 native 重放必须使用同一份 SDK。

函数检查原版 SHA-256 `281fbd6e5b3a2a449b8b2a307a622321901a60bd95e9ff71ee6b6fb0333d9df0`，成品固定为上表 hash；重复传入成品直接返回，未知版本拒绝。四项检查已通过。SDK 和新 jar 需要配套集成。

```bash
python3 scripts/office/build_backend.py \
  --websocket-source /Users/freopen/Code/DocSys-websocket \
  --office-source /Users/freopen/Code/DocSys-Office \
  --base-engine /Users/freopen/.local/share/docsys-dev/deployments/2026-11-11-docx-0f9op_3t/previous/DocSystem/WEB-INF/lib/mxsdoc.jar \
  --output /tmp/docsys-ppt-fidelity-build-new
```

## 回归及证据

1. `/tmp/docsys-ppt-fidelity-regression-20261112-e/result.json`：67/67。新标准 body 备注、普通文本框备注、标准业务 fixture、原始失败文件，均覆盖直接导出、空增量保存、保存后重开。独立 OOXML 核验主题/母版、备注和保留内容；旧引擎对照明确检出原损失。另在当前内存模型修改 Hans/Latin 字体、间距、kerning、正文和备注，删除一页，再导出重开。
2. `/tmp/docsys-ppt-fidelity-adapter-20261112-final/ppt-insert-locks-fcPG5d/result.json`：真实浏览器、原 adapter、测试页面局部加载补丁 SDK；复制、撤销复制、删除、撤销删除通过。继续完成插目录、非连续删页、保存截图后修改、旧预期冲突拒绝、文字/几何撤销和继续编辑。
3. 同目录 `fidelity-files.json`：20/20。五个浏览器模型阶段均用隔离新转换器导出；核验页数、主题/母版、备注、文字/字体/图片/表格。媒体是浏览器模型的配套资源，不是回填主题或内容。
4. 已查看目录页截图，正文显示正常，无明显遮挡或溢出。未进行所有页面、全部主题字体的视觉验收。

```bash
python3 scripts/office/test_ppt_fidelity.py \
  --build /tmp/docsys-ppt-fidelity-build-20261112-final \
  --base-engine /Users/freopen/.local/share/docsys-dev/deployments/2026-11-11-docx-0f9op_3t/previous/DocSystem/WEB-INF/lib/mxsdoc.jar \
  --source /Users/freopen/.local/share/docsys-dev/journey-loop-20261112/journey-2026-11-12T03-32-45-699Z-1fb9d3/ppt-restructure/source.pptx \
  --output /tmp/docsys-ppt-fidelity-regression-new

/Users/freopen/.local/share/docsys-dev/browser-runtime/driver/node \
  scripts/office/test-ppt-fidelity-adapter.mjs \
  /tmp/docsys-ppt-fidelity-build-20261112-final \
  /tmp/docsys-ppt-fidelity-regression-20261112-e/journey.pptx \
  /tmp/docsys-ppt-fidelity-adapter-new
```

## 差异判定与边界

- script 字体丢失、备注页 8→0、spcPct 20000→spcPts 0、kern 丢失，均为实际损失；母版断行属性及字体元数据丢失也不能视为合法格式化。回归没有放宽这些条件。
- 布尔值 `true/1`、空默认节点、动态字段显示缓存，按既有 oracle 的语义规则比较。第二次导入新增的空 `p:timing` 没有属性、文字或动画节点，回归显式记录该等价节点；非空 timing 不被忽略。
- 表格行高每次往返损失 1 EMU，业务 fixture 两次往返从 660400 到 660398，约 0.00016 pt。沿用 oracle 单次 1 EMU 容差，逐轮比较；累计原始差异保留在报告中，没有修改共享 oracle。不能据此宣称任意次数往返无漂移。
- 双编辑器协作、跨客户端属性历史传播、全套撤销后服务端保存与仓库重开、部署后的真实模型原任务，仍未在本切片验收。单浏览器结构撤销命令与独立导出文件通过，不等于上述链路全通过。
