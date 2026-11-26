# PPT / Excel 产物质量 skills 调研

调研日期：2026-11-11。已直接读取公开 SKILL.md、关联脚本和许可证；未安装或执行第三方 skill，未把外部规则接入生产 Agent。

结论：优先参考 Anthropic 的 pptx、xlsx；参考 Baoyu 的受众分析、大纲与风格规则。把这些规则适配到 DocSys 已有 office_read / office_edit / office_screenshot，不在活动协作期间用外部库覆盖磁盘文件。

## 已核实的候选

| 候选 | 当日生态参考 | 适合借鉴 | 对 DocSys 的取舍 |
| --- | --- | --- | --- |
| [Anthropic pptx](https://github.com/anthropics/skills/tree/2c5958ecac7cee2b583967a2c4981d0f4a75c579/skills/pptx) | [skills.sh](https://www.skills.sh/anthropics/skills/pptx) 约 25.2 万安装；仓库约 19.2 万 stars | 模板分析、文字层级、配色和间距、可编辑图表、逐页渲染、溢出检查、文件结构验证 | 最适合作为可编辑 PPT 质量流程的参考；其 pptxgenjs/OOXML 离线写入路径不能直接用于已打开的协作文件 |
| [Anthropic xlsx](https://github.com/anthropics/skills/tree/2c5958ecac7cee2b583967a2c4981d0f4a75c579/skills/xlsx) | [skills.sh](https://www.skills.sh/anthropics/skills/xlsx) 约 19.6 万安装；同一仓库 | 真实公式、重算与错误扫描、输入和公式区分、数值格式、来源/假设、保留现有样式 | 与当前单元格值/公式/格式操作贴合；应借鉴校验目标，重算采用活动编辑器而不是原地覆盖 XLSX |
| [Baoyu slide-deck](https://github.com/JimLiu/baoyu-skills/tree/ca703c2d7c2c4399a1dc0cf82224f8551e05a96d/skills/baoyu-slide-deck) | [skills.sh](https://www.skills.sh/jimliu/baoyu-skills/baoyu-slide-deck) 约 3.17 万安装；仓库约 2.75 万 stars | 受众决定密度、每页叙事目标、视觉描述、统一风格说明、分阶段生成和局部重做 | 借鉴规划层；不直接采用整页图片输出，因为文字和图表将失去原生对象级编辑能力 |

安装量与 stars 只作来源成熟度的辅助信息，不证明在 DocSys 中有效。已核查 GitHub API 和源文件，不依据目录站摘要断言能力。

Anthropic 本次核对的两个 skill 各自 LICENSE.txt 为 Apache-2.0；Baoyu 仓库为 MIT。若后续复制或改造代码，应保留相应许可、版权和修改说明；实际分发版本须再次确认许可证。此处只作研究。

## PPT：最值得借鉴的内容

### 先为每页定义目的和布局

Baoyu 的 [outline-template.md](https://github.com/JimLiu/baoyu-skills/blob/ca703c2d7c2c4399a1dc0cf82224f8551e05a96d/skills/baoyu-slide-deck/references/outline-template.md) 为每页记录叙事目标、关键内容、视觉与布局；全稿只保留一份风格说明。其 [design-guidelines.md](https://github.com/JimLiu/baoyu-skills/blob/ca703c2d7c2c4399a1dc0cf82224f8551e05a96d/skills/baoyu-slide-deck/references/design-guidelines.md) 按新手、专家、管理层等受众调节密度，而不是为所有材料套同一模板。

可以适配为：先确定受众、主题、篇幅和现有模板；每页写一个中心结论，再选择对比、流程、数据、图文等结构。用户已经给清楚要求时直接执行，不照搬其多轮确认机制。

### 可编辑对象优先，视觉检查与结构检查分开

Anthropic 要求原生图表保持可编辑，并在生成后分别检查内容、OOXML 和每页渲染结果。其 [验证器](https://github.com/anthropics/skills/blob/2c5958ecac7cee2b583967a2c4981d0f4a75c579/skills/pptx/scripts/office/validators/pptx.py) 实际检查关系、布局、图表与幻灯片结构，不只是“文件能打开”。模板输出可基于原文件区分继承错误和新引入错误。

适合 DocSys 的检查清单：内容完整且无占位符、标题与正文层级一致、无溢出或遮挡、对齐/留白合理、图表仍可编辑、保存重开结果一致。现有截图只覆盖当前视口；要保证整套 PPT 的视觉质量，还需要逐页截图/预览能力。

### 不照搬特定环境的参数与审美禁令

Anthropic 中颜色不带 #、画布英寸尺寸等规则属于 pptxgenjs；DocSys 当前 color 使用 #RRGGBB，字号单位是磅，必须遵守自己的工具契约。它列出的字体替代问题基于其 LibreOffice 环境，不能当作本机字体结论。两套 skill 对下划线装饰等规则还有不同偏好，适配时应以用户模板、可读性和实际渲染为准。

Baoyu 的 [merge-to-pptx.ts](https://github.com/JimLiu/baoyu-skills/blob/ca703c2d7c2c4399a1dc0cf82224f8551e05a96d/skills/baoyu-slide-deck/scripts/merge-to-pptx.ts) 实际通过 addImage 把整页图片装入 PPTX，另加备注。它能提供设计灵感和独立插图，不能代替当前要求的人与 Agent 原生文字协作。

## Excel：最值得借鉴的内容

### 同时检查公式、值和业务含义

Anthropic 要求派生数据保留公式，输入/假设明确标注，数值类型与显示格式分开。重算通过只能证明公式能求值，不能证明范围和引用正确。因此先验证少量代表性公式，再扩展；合计、比例、跨表引用应能用已知样本复算。

DocSys 可以直接采用：编辑前读取当前公式和格式；数字写为数值，百分比以小数存储；计算单元格用公式；修改后读回公式、结果、显示文字，检查错误值和依赖更新。现有文件的约定优先，不能为了统一颜色覆盖人的设计或公式。

### 将格式当作信息表达

新建表格应有清晰标题和单位、输入区域、计算区域、合计行、合理精度；适当用填充色、加粗和数字格式区分层级。财务模型可借鉴输入蓝字、公式黑字、关键假设底色等约定，但不强迫所有工作簿采用财务配色。

对供人填写的新表提供简短填写说明和示例行；修改现有表时不能擅自塞入示例数据。硬编码假设应说明来源或标明用户提供。

### 借鉴校验目标，替换离线执行方式

[recalc.py](https://github.com/anthropics/skills/blob/2c5958ecac7cee2b583967a2c4981d0f4a75c579/skills/xlsx/scripts/recalc.py) 使用 LibreOffice 原地重写文件，再用 openpyxl 检查缓存错误。SKILL.md 特别指出 errors_found 仍可退出 0，不能只看进程退出码。

它还明确提醒 openpyxl 的 data_only=True 保存会丢掉公式，外部工作簿链接在重新保存/重算后可能损坏。对 XLOOKUP、动态数组等函数的限制是它的 LibreOffice 和文件生成流程限制，不应直接移植为 DocSys 禁用清单。

脚本本身也有边界：缓存错误扫描是传统错误字符串子串匹配，可能把普通文字计作错误，也未单独识别 #SPILL!、#CALC!；[office/validate.py](https://github.com/anthropics/skills/blob/2c5958ecac7cee2b583967a2c4981d0f4a75c579/skills/xlsx/scripts/office/validate.py#L142-L148) 的 XLSX 分支明确跳过 XSD 校验后退出 0。不能把“有 validate.py”当成 XLSX 完整验证。

当前协作模式由活动编辑器负责重算，office_read 可以同时返回 formula、value、text；后续质量 skill 应通过这条链路核对。另行生成新文件可以采用离线渲染/校验，但要在进入仓库前完成，并保留可编辑数据。

## 对当前 DocSys 的落地建议

当前源码事实：OfficeDocWriter 的新建 PPTX 只接受 slides/title/bullets，使用固定文本框；新建 XLSX 只接受 sheet/rows。实时工具已经支持单格公式/格式与 PPT 文本形状，但未支持完整模板布局、图表或行列尺寸。ExternalSkillExecutor 对没有 __main__.py / CLI Command 的 skill 走 guidanceOnly，不能因为把 SKILL.md 上传了就认为其中脚本已执行。

建议顺序：

1. **先适配两份质量指导 skill。** PPT 负责受众、内容结构、统一样式与检查清单；Excel 负责类型、公式、单位、样式和复核。输出仍由现有受控工具执行，并保留当前确认、冲突和撤销机制。
2. **补齐最影响质量的工具。** PPT 优先模板复用、预设可编辑布局、形状位置与尺寸、原生图表；Excel 优先区域批量格式、行高列宽、冻结标题、筛选与原生图表。仅靠当前标题/要点 spec，很难输出专业布局。
3. **建立可观察的质量检查。** PPT 逐页图像检查加溢出/遮挡验证；Excel 公式错误扫描、抽样业务计算、保存重开核对。截图工具调用成功与模型实际看过像素须分开；当前真实 deepseek-flash 未声明视觉能力。

本次只完成调研，没有安装这三套 skill，也没有把它们接入 DocSys。下一轮实现可以基于上述适配点定义小而明确的范围。

## 来源与复查

- Anthropic 源码固定版本：2c5958ecac7cee2b583967a2c4981d0f4a75c579；已读 pptx/SKILL.md、xlsx/SKILL.md、各自 LICENSE.txt、PPT 验证器及 XLSX 重算实现。
- Baoyu 固定版本：ca703c2d7c2c4399a1dc0cf82224f8551e05a96d；已读 skill、设计指南、大纲模板、PPT 合成实现和 MIT LICENSE。
- 查询了公开 openai/skills 的 main tree（49f948faa9258a0c61caceaf225e179651397431），本次未发现 slides/spreadsheets 相关目录；不将网上转载同名 skill 标作该仓库当前官方内容。本地产品内置的文档技能是另一分发渠道。
- [OpenAI Google Sheets skill](https://github.com/openai/plugins/blob/d420d13051bffe4543ed39e30fa46b87148e47dd/plugins/google-drive/skills/google-sheets/SKILL.md) 可参考精确范围编辑和类型/公式回读，但使用 Google Sheets 连接器，不能直接当作 XLSX 本地执行器；所查路径未确认明确许可证。
- [Microsoft SkillOpt spreadsheet](https://github.com/microsoft/SkillOpt/blob/3ae30a42b1a202872feb39937563a5c5a8659672/ckpt/spreadsheetbench/gpt5.5_skill.md) 实际存在，仓库 MIT，但属于测评优化产物，偏向将结果写成字面值；不宜作为实时公式表格规范。另一 Microsoft 仓库中的 Anthropic 副本保留旧专有许可证，不能按根目录 MIT 直接复制其 skill。
- 在支持 Skills CLI 的开发助手中，目录页给出的命令为 npx skills add https://github.com/anthropics/skills --skill pptx，以及同命令的 --skill xlsx。它们不是 DocSys 安装或执行命令，本轮未运行。
