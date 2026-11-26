---
name: docx
description: Create, edit and restyle Word DOCX reports, minutes, proposals and manuals in the live editor. 新建 Word 文档、修改正文或表格、按文种整体排版时使用。
metadata:
  category: document
  version: 2.0.0
  risk: safe
---

# Word 文档

用 write_office 新建，用 office_read → office_edit 修改已打开的文档；参数、单位和限制以工具说明和 office_read 返回的 capabilities 为准。

## 工作方式

- 先 office_read 拿到实时段落、表格、图片、可用样式和字体，再按用户要求批量 office_edit。get_doc 读的是仓库导出文件，不能代替实时引用。
- 回执逐项为 applied 即已在编辑器生效并自动保存：简短报告实际改动，用户要求原样保留的金额只报告保留结果。普通编辑不需要 office_verify、重复读取或截图；用户要求核对保存结果时再用 office_verify。
- 回执里的 document 是最新状态。对同一对象再次编辑，用最新 ID 和校验值。不同目标可以同批执行，正文段落和表格索引用批首读回定位。脚注的显示编号会变，始终用 notes[].id 和 expected 定位。
- failed 或 skipped 后核对最终结果，只补做缺的项。unknown 先只读核对实际状态，避免把已生效的编辑再做一遍。

## 保真原则

只用原生操作改用户点名的内容，其余文字、数据、图片、链接、批注、修订和格式保持不变。美化时调整样式和格式，不重写全文或重建表格——重写会悄悄丢掉局部格式、链接和批注。

工具做不到的（如其他复杂域），直接告诉用户哪里做不到；不要用纯文本替换复杂对象、删除重建或替换文件来“看起来做到了”，用户打开文件会发现结果和描述不符。

## 自动目录、批注和统一样式

- 在封面标题后插入目录用 insert_toc。编辑器根据一级至三级标题生成可更新的原生目录，定位用标题段落索引和旧文字。已有目录时保留原目录并说明。
- add_comment 的 quote 要逐字引用段落里只出现一次的原文，text 是批注。comments 显示作者、原文、批注以及回复。reply_comment 用现有批注的 id、text（传作 commentText）和 expected。
- 修订开关取 trackChanges.expected。开启后用 replace_text 精确替换要留下修订的词；正文 text 含删除痕迹，finalText（若存在）是接受修订后的文字。按 revisions.items 的作者、类型和位置确认目标，逐条接受或拒绝；只有明确要求处理全部才用 all 和 revisions.allExpected。
- edit_comment、delete_comment、resolve_comment 使用 comments 同一条的 id、text（传作 commentText）和 expected。解决保留原批注和回复，resolved=false 可重开。
- 新建段落或字符样式用 create_style（名称、基于哪个样式、可选的后续段落样式）。应用段落样式用 set_paragraph_format，可在创建后的同一个批次执行。正文通常叫 Normal，标题 2 通常叫 Heading 2，以 styleDefinitions 中的名称为准。用 firstLineChars 表示字符缩进，段前后及固定行高用 twips（1 磅 = 20 twips），line 表示倍数。
- 表单用 insert_content_control。空表格值格用 cells[行][列].elements 中的段落 id 作 cellParagraphId，旧文字为空串。可随插入提供 value，或从 contentControls 中读取控件后填值、删除。用 plainText 创建带提示的文本框，日期用 dateFormat，复选框值用 true/false。
- 同级标题需要统一字体、字号、颜色或段落边框、底纹、制表位时，用 set_style_format 修改 styleDefinitions 中相应的样式定义。三号是 16 pt。段落已有的局部直接格式仍优先。
- 用户点名的字体必须先与 fonts 核对。缺失时保持原字体，只做独立授权的目录、批注等改动，然后告知用户缺哪个字体，给出已安装的候选并问用户选哪一个，停下来等回复。相似的名字或字形不代表用户授权替换。
- 目录和新增批注可一起提交，与普通正文编辑分批。样式可与普通段落编辑同批。同一批内，段落和表格索引都来自这一批开始前的同一次读取。插入或删除后，后续操作仍指向原来的对象。下一批用最新读回定位。
- 按比例压缩时，用首次读回的 wordBodyLength.nonWhitespaceChars 换算目标长度。它按 Unicode 字符计数，排除空白、标题、表格。新总结按 paragraphs 里的对应段落单独计数。先写紧凑草稿并检查篇幅、保留的数字和结论，再批量改写。用最后回执计算「改后正文 ÷ 原正文」。与用户目标仍有差距时继续精炼或报告实测差距。
- 向文末追加时，从最新 document.elements 确认最后一个内容块。若它是表格，用 insert_paragraph_after_table，传入该表的 index（table）、expected、新段落 text 和可选 style。要先加标题再加段落，可在回执里找到新标题，用它作为下一步插入锚点。插完核对块顺序。
- 先改完正文，再追加总结。遇到 CONFLICT 时，从最新 document 取锚点索引和实际文字，只补做剩余事项。精简句子或概括表格时，把数字和指标、单位、期间、环比或同比、目标或实际值一起核对。

## 按文种组织

- 纪要：紧凑标题、会议基本信息、结论和待办；负责人、期限这类重复字段适合表格。短纪要不加封面。
- 报告与方案：标题和简短导语、分级章节、结论或建议；长文加页码，比较数据才用表格。
- 操作说明：任务和前提、原生编号步骤、必要的图示与题注；叙述段落不塞进表格。
- 已有模板决定文种和品牌格式；仅凭抽取的文字不能声称复刻了模板。

## 排版质量

- 层次靠样式：标题用 Title，章节用 Heading1–3，题注用 Caption；同级元素字号、段距、对齐一致。
- 未指定视觉方向时采用克制的专业排版：A4、约 25 mm 页边距、正文 11 pt、1.35 倍行距。
- 用段前段后间距、原生列表和分页控制布局，不用空格、连续空行或手写“•”模拟。
- 强调只给关键短语；避免整页加粗或大面积彩色文字。
- 表格列宽按内容分配：编号、日期列窄，说明列宽。美化表格优先用可用表格样式加 headerRow/bandedRows；单元格已有直接底色或边框时样式可能不生效，需要单独处理。
- 只在有真实素材时插图（用户仓库中的 PNG/JPEG），不编造图片或图表。

新建示例 spec：

~~~json
{"pageNumbers":true,"paragraphs":[{"text":"项目实施方案","style":"Title"},{"text":"目标与交付","style":"Heading1"},{"runs":[{"text":"本期交付：","bold":true},{"text":"完成已确认的需求并验收。"}]},{"text":"核对需求与负责人","list":"numbered"},{"text":"实施并记录验收结果","list":"numbered"},{"table":[["阶段","交付物","负责人"],["实施","可验证的工作成果","项目组"]],"columnWidths":[2,5,2]}]}
~~~

## 容易出错的地方

- 段落、页面尺寸和页边距用 twips（20 twips = 1 pt，567 ≈ 1 cm），图片宽高用毫米，两者不要混用。
- 正文和单元格中按范围设置删除线、上下标、字距和大小写，用 set_text_format，优先用 find 精确匹配段内唯一的原文。原文重复时再使用 start/end。插入新价格后再给旧价加删除线，避免新文字继承删除线。
- 边框、底纹和制表位用 set_paragraph_format，读回同段的 borders、fill、tabs 是直接格式。宽度用磅，制表位用 twips。签名线使用一个真正的 Tab 字符和右对齐、underscore 前导符，不插入一排下划线。
- 表格结构和单元格格式取批次开始时的表格 expected。同批行列坐标按前一项操作后的网格填写。横向拆分须沿已有网格线。merge_table_cells 用 row、col、endRow、endCol 指定从 0 起且包含终点的矩形；rows 和 columns 是 split_table_cell 的拆分数量。拆分时 col 取该行实际格下标。grid.cells 标出 gridColumn、gridSpan、rowSpan 和纵向续接格，续接格不可单独写。
- set_table_cell_format 可整行设底色、边框、纵横对齐和行高，指定 col 时只改该格，行高仍作用于整行。行高填毫米，编辑器将最小高度向上取整。插入完整明细行用 insert_table_row 的 values。
- 单元格内可新增、删除、改写或排版段落，至少保留一个段落。cellParagraphId 和 expectedText 取同一 cells[row][col].elements 段落的 id 和 text，省略 paragraph。

## 检查排版

新建或整篇改版后，按 pageCount 截取有代表性的页面自查分页、表格换行和图片位置；用户要求检查时逐页查看。只报告实际看到的结果。

## 文档引用

- 先看 hyperlinks、bookmarks、notes。文内跳转先用 add_bookmark 给目标标题建书签，再用 add_hyperlink 为原文范围指向 bookmarkName，可在同一批完成。整段书签省略 start/end。edit_hyperlink 只改网址时省略 text，remove_hyperlink 保留文字。
- insert_cross_reference 写入原生 REF/PAGEREF，可引用书签或标题。insert_note 的 offset 从目标段落 text 计算，设在要标注文字之后。用 notes 同一条的 id、expected 和原 text 定位 edit_note/delete_note，改某个词时保留剩余文字。

## 打印版式

- 用 insert_section_break 在章节首段前分节。多个分节符可同批提交。分节回执的 sections 按顺序列出左右两节及各自的 startsAt/endsAt。按实际范围选节设置页面。正文分栏时，确认目标节从正文开始，标题所在节保持单栏。
- 页码用 set_page_numbers，按节写入原生域。后续未单独设置页脚的节继承上一节的默认页脚。封面单独一节时，从第一章所在节开始添加页码。set_header/set_footer 可按 sections[].id、variant（default 默认或奇数页、title 首页、even 偶数页）和 regionParagraph 改指定段落。expectedText 从 headerVariants/footerVariants 的对应 paragraphs 复制，域由编辑器保留。set_watermark 新增或更新文字水印，remove_watermark 专门移除水印。
- 已有图片用 set_image_layout，宽高与偏移用毫米，要求保留比例时只传用户指定的一边，不填写另一边。右侧文字环绕用 square 与相对页边距右对齐。用 shapes 的身份和校验值定位文本框与形状。
- 打印版式完成后只简报用户要求和回执已证实的结果。无需复述分节符数量、域指令、锚点或用户没指定的精确尺寸。

- 全文换名先用 office_read 的 find（text、可选 matchCase/wholeWord），再用相同 find 和返回的 expected 调 replace_matches。省略 matchIds 替换全部，指定时从 matches 复制 id。修订开启时会记录插入和删除。全文全名和局部简称要改成不同文字时，先替换完整名称，再查找简称，仅选择指定位置的匹配项。
