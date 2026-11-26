---
name: xlsx
description: Create and edit Excel XLSX workbooks in the live editor - values, formulas, formatting, rows/columns, sheets, sort, filter, freeze panes, merge, conditional formats and native charts. 新建表格、修改数据或公式、整理表格、做汇总分析和图表时使用。
---

# Excel 表格

用 write_office 新建，用 office_read → office_edit 修改已打开的工作簿；参数、单位和限制以工具说明和 office_read 返回的 capabilities 为准。

## 工作方式

- 先用 office_read 按 sheet/sheetId 和 A1 range 一次读取整块明细（含表头）。省略 range 会读取当前工作表的已用区域。每次最多 1000 格；只有超限时才按连续行块拆读。直接使用返回的 cells、rows 与 rangeExpected，避免逐格调用。
- 回执逐项为 applied 即已在编辑器生效并自动保存：直接报告实际改动并结束。普通编辑不需要 office_verify、重复读取或截图；用户要求核对保存结果或其他区域时再用 office_verify。
- 回执里的 document 只是该操作附近的最新区域，不代表整张表；同一目标的后续修改用其中最新的 expected。
- failed、skipped、unknown 都不算完成。unknown 先读取核对，只补做缺的项，不重放整批。

## 保真原则

只改用户点名的单元格、行列、工作表、格式或对象，保留其余记录、公式和结构。

- 计算结果用公式表达（set_cell_formula），不要把算好的数写成常数——源数据再变时常数不会跟着更新。
- 删除记录用 delete_rows，传覆盖这些行的 rowReadExpected 和目标 row/count。一次读整块即可按其子区删行。不连续的行从下往上删，避免行号偏移。
- 批注使用编辑者身份，新建时用单元格签名，改删时用批注自身签名。

## 结构与分析操作

都是编辑器原生命令：公式引用、筛选按钮、图表数据会跟着变，和用户在界面上操作一样。

| 需求 | 操作 | expected |
| --- | --- | --- |
| 插入空行/空列 | insert_rows / insert_columns（插在 row/column 之前） | structure.expected |
| 删除整列 | delete_columns | structure.expected |
| 行列分组、取消分组、折叠、展开 | set_outline，start/end 为含端点的行号或列号，折叠时只指定明细 | outline.expected |
| 新增、修改、删除定义名称 | add_defined_name / change_defined_name / delete_defined_name，可选工作簿或单表作用域 | definedNamesExpected |
| 新建/改名工作表 | add_sheet / rename_sheet | workbookExpected / structure.expected |
| 删除/复制工作表 | delete_sheet / copy_sheet | sheets 中目标表的 expected |
| 移动工作表 | move_sheet | workbookExpected |
| 隐藏、显示或改标签颜色 | set_sheet_properties | sheets 中目标表的 propertiesExpected。标签菜单无法取消的深度隐藏用 hidden:"veryHidden" |
| 冻结表头 | freeze_panes（rows:1, columns:0；都为 0 取消） | structure.expected |
| 筛选按钮 | set_autofilter（整个数据区含表头）/ remove_autofilter | structure.expected |
| 排序 | sort_range（range 含表头时 hasHeader:true） | 同区域 rangeExpected |
| 合并单元格 | merge_cells / unmerge_cells | rangeExpected / structure.expected |
| 按条件标色 | add_conditional_format | structure.expected |
| 修改或删除已有条件格式 | set_conditional_format / delete_conditional_format | 目标表任意范围读回的 structure.conditionalFormats 中同项的 id、expected。只传要改的范围、规则或格式，rule 可直接复制读回的 rule |
| 设置/移除数据验证 | set_data_validation / remove_data_validation | 目标表的 validationExpected |
| 设置/移除超链接 | set_cell_hyperlink | 目标单元格 expected |
| 新建单元格批注 | add_cell_note | cells 中目标格的 expected |
| 修改/删除单元格批注 | edit_cell_note / delete_cell_note | comments 中目标批注的 expected |
| 新建图表 | insert_chart | structure.expected |
| 修改/删除已有图表 | set_chart / delete_chart | structure.charts 中目标图表的 chartExpected。配色、线型用 seriesStyles，轴格式和界限用 axisStyles |

- 先读目标表，按表格中的对应字段取签名。结构改变后用回执 document 中的最新签名，缺少目标时再读。新建或复制工作表后，写入前读取新表的目标区域。
- sheets 按位置给出所有工作表的 ID、名称、隐藏和标签颜色。移动和复制的 toIndex 从 0 起，表示最终位置，复制可用当前工作表数量追加到末尾。每次读取的 sheets 都含删除、复制需要的 expected，以及只校验隐藏状态和标签颜色的 propertiesExpected。删除使其他表中引用该表的公式出现 #REF!，审批前要说清。始终保留一张可见工作表。
- 验证签名按整张工作表计算。读完整表后可直接修改其中一列，同一写入批次可复用该表的签名。dataValidations 仍只列出与读取范围相交的规则。
- 下拉菜单用 list 规则，简短固定选项用 items，工作簿内现有清单用 sourceRange。范围里已有的值保持原样，规则和提示由 dataValidations 读回。
- items 按输入顺序显示，每项非空，避免前导空格、逗号和控制字符，合计长度含分隔符最多 255 字符。sourceRange 只用单行或单列，可引用同一工作簿的其他表，如 `'选项'!$A$2:$A$5`。
- whole 是整数，decimal 是小数，date 是日期，textLength 是文字长度。比较规则传 operator 和 formula1，between/notBetween 额外传 formula2。边界可用数字或以 = 开头的公式，日期可用 Excel 日期序列值或 `=DATE(2026,11,1)`。custom 只传 formula1，以范围左上角为基准写公式。errorAlert 的 stop 禁止无效输入，warning 和 information 允许用户继续。
- 超链接的外部 URL 与工作簿内位置二选一。保留现有单元格内容时省略 displayText，remove:true 会移除链接并保留内容。
- 修改图表时，用同一条记录的 id 和 chartExpected，只传要改的字段。数据在另一张表时传 dataSheetId。值和分类不相邻时，dataRange 选含表头的值区，categoryRange 选不含表头的分类区。
- 若只保留已有图表的某个系列，可给出包含系列表头和数据的区域，原分类和系列样式会保留。图表读回的范围仍可能包含分类列。
- “把满足条件的行标红/标出”用 add_conditional_format，不要逐行 set_range_format：规则一次覆盖整片区域，数据改了颜色自动跟着变。整行标色用 expression，公式以区域左上角为基准并锁定列，例如区域 A2:G49、公式 `=$D2<$E2`。
- 按地区等单条件汇总优先使用 SUMIF，多条件用 SUMIFS。一次读取汇总区域取得各格 expected，把各行汇总公式和同比公式作为多个 set_cell_formula 放入同一个 office_edit 的 ops，公式以 = 开头。标签可用同批 set_cell_value 写入。公式随明细自动更新。用写入回执中的计算值，避免按组、按单元格调用 calculate。
- 图表数据区域包含首行系列名和首列分类，例如 A2:C6；图表放在数据旁边的空白单元格（anchor），不要盖住数据。
- 假设库存明细的 C 列是仓库、H 列是数量，汇总表 B4 是仓库名，数量公式可写为 `=SUMIF('库存明细'!$C$2:$C$90,B4,'库存明细'!$H$2:$H$90)`。根据实际表名和列改引用，相邻汇总行使用同一来源范围。
- 排序前确认区域包含整张数据表的所有列，避免只排一列导致记录错位；有合并单元格的区域不能排序。
- 排序回执可能仍显示旧的公式计算值。如果答复需要引用排序后的具体结果，等影响数据的编辑结束后，按同一工作表和范围一次读回相关记录及公式列。逐行把公式值和对应记录对上，再引用当前值。
- 插入列后，原来的列号会右移，后续操作重新读取再定位。

## 保护和绘图

- 先完成数据、格式和对象的编辑，再开启保护。用 set_range_format 的 locked:false 解锁允许填写的区域。allow 只列用户允许的操作。仅允许填表时，保持 editObjects 的默认禁止。允许使用已有筛选只需 allow.autoFilter:true。工作表和工作簿保护分别使用 protection.expected 和 workbookProtection.expected。
- 工作表文本框用 insert_sheet_text_box。图片和形状用单元格 anchor，宽高以毫米计。图片来源为同仓库 PNG/JPEG。只指定宽度又要求保持原比例时，填写 width 并省略 height。插入回执与 drawings 的 pixels 是原图的 [宽, 高] 像素，可和实际毫米宽高核对。新增对象用 drawingsExpected，同批插入复用批首值。改删用 drawings 中同一对象的 id 和 expected。

## 删除整行

1. 读取覆盖待删行的区域，复制 rowReadExpected。row/count 填实际要删除的连续行，sheetId 取 sheet.id。
2. 缺少 rowReadExpected 时，查看 deleteRows 的诊断。所读区域包含表头或汇总行时，仍可只提交其中的普通数据行。
3. 多段不连续的行分次删除：每次删完后行号会移动，下一段要重新读取定位，避免删错记录。

## 单元格移位、粘贴和填充

- 只删除一块区域并上移或左移时用 delete_cells，插入区域用 insert_cells。移动整块用 cut_range，保留来源用 copy_range。仅复制格式用 pasteMode:formats，剪切会原生更新引用。目的地址填左上角。
- fill_series 的 range 包含种子和要填的新格。相对公式用最后一格作 seedRange 向下填充，重复数值或文字选 repeat。fill_series 对日期值按固定日差外推。按自然月或年续填可向下填充 EDATE 公式（步长为月数，年数乘 12），或直接写入日期值。
- 写明确指定的种子日期时，可写 Excel 日期序列值并设置 numberFormat。新表同时沿用原表日期列宽，避免显示为井号。
- 这些任务优先调用原生操作，逐格写值、清空旧位置或手工改公式都会改变语义。以上操作用批首读取的 rangeEditExpected，同批可先写种子再续填。复制、剪切和移位会核对可能改到的区域。后续位置按前一步执行完后的坐标填写。

## 表格质量

- 编辑已有表格时沿用原有约定：数字格式、字体、颜色、对齐方式和公式写法与相邻单元格一致。
- 新建表格：write_office 只写入基础数据，之后用 office_edit 补上计算列公式、表头加粗与底色、金额/百分比/日期的数字格式、合适的列宽，需要时冻结表头、加筛选。
- 写完公式后看回执里的 value 和 text：出现 #REF!、#DIV/0!、#VALUE! 等错误要修正后再交付。
- 要说工作表里有某行（如合计行），先核对最终读回是否包含该行。聊天里另算的合计可注明是补充分析。无法从最终读回核对的可选数字省略。
- 文本以等号开头时用 set_cell_value 写入，会保持为文本。

## 容易出错的地方

- 范围写入用覆盖目标的 rangeExpected，可用整块读回的值改其中的子区。移位、复制、剪切、续填用工作簿的 rangeEditExpected，两个字段都要原样复制。
- 跨表改名先用 office_read，只传文件参数和 find（含 text，可选 matchCase、wholeCell、lookIn）。再用 replace_matches 传同一 find 和返回的 expected。省略 matchCells 替换全部，指定时从 matches 复制 sheetId 和 cell。values 查询会找到公式的结果，替换时用公式文本或修改来源来保留公式。用户指定先后顺序时，依该顺序执行各项操作。
- 批量写入的 values 中，null 清空内容并保留格式，以等号开头的字符串仍是文本。边框按单元格四边设置，未指定的边保持原样。
- 分组可在同一批中用同一份 outline.expected 先分组再折叠。outline 列出各层范围、汇总行列和折叠状态。定义名称使用带表名的绝对引用或公式，可在同一批中先建名称再写引用它的公式。
- 沿用现有格式时，editableFormat 只含可直接写回的参数。format 还包含显示及继承信息。
- 同一排表头或相邻格使用相同格式时，读取完整目标范围取 rangeExpected，再用 set_range_format 批量设置。可设双下划线、删除线、上下标、缩进、旋转和缩小填充。
- 局部富文本用 set_cell_format 或 set_range_format 的 richText（范围内每格都须有唯一匹配），例如 [{"text":"注意","bold":true,"color":"#C00000"}]。只传需要改变的唯一原文及其格式，其余片段自动保留。
- mergedRange 为 null 表示单元格未合并。pageSetup.paperSizeSpecified 为 false 表示文件未指定纸型，返回的毫米尺寸是编辑器默认值。按读回的实际状态报告。
- 行高单位是磅，列宽单位是 Excel 字符宽度；行号、列号都从 1 开始。
- 恢复隐藏的行列要设 hidden:false，不要用零尺寸代替。
- 工作簿关闭重开后 sheetId 可能变化，需要重新读取。

## 检查显示效果

用户要求检查时，用 office_screenshot 按 sheet/range 截取有代表性的局部，查看文字截断、换行、对齐和边框；大范围截图不代表展示了所有单元格。

## 筛选与打印

- 按条件显示行用 set_filter_criteria，每列一项，跨列同时满足。取 structure.filter.expected，筛选已存在时省略 range，否则传含表头的数据区。每次写后从回执 document 更新签名。clear_filter_criteria 可清指定列或全部列，保留筛选箭头。
- Excel 表格筛选指定 tableName，使用对应 structure.tables[].filter.expected。排序选择完整数据区并排除汇总行，仅重排可见行，批注、链接随行移动。
- 有汇总行的 Excel 表格可在汇总行前插入数据行，也可删除末条数据行并保留其他数据行。删整列保留其余表格列定义。结构变化之后按新坐标定位，后续写单元格前重新读取。
- set_print_settings 使用 pageSetup.expected，只传要改的字段。适应一页宽用 fit {wide:1,tall:0}。Excel 窄边距（英寸）为左右 0.25、上下 0.75、页眉页脚 0.3。页脚用“第 &P 页 / 共 &N 页”。

## Excel 表格与数据透视表

- create_excel_table 从含真实表头的区域创建表格。蓝色中等样式可用 TableStyleMedium2。先写好新列标题，再用 set_excel_table 的 range 拓宽。开启 totalRow 会自动在表格下方加入一行，创建时 range 只包含表头和数据。无需用 insert_rows 预留。用 totalFunctions 设置汇总，columnName 填表头文字而非列字母。已有表格用 structure.tables 对应记录的 name 和 expected。合计行显示时，调整范围需包含它。公式可用单元格引用或完整结构化引用，比如 采购表[[#This Row],[数量]]。convert_excel_table 保留区域内的数据。
- create_pivot_table 用目标表的 structure.expected。来源二选一。可只填工作簿内唯一的 sourceTable，或一起填 dataSheetId 和含表头的 dataRange。sheetId 指定透视表所在工作表。按源列标题选择行、列、筛选和值字段。原生透视表从目标 sheet 的 structure.pivots 读回，改字段、刷新或删除用该对象的 name 和 expected。为筛选字段在透视表上方留出行。
