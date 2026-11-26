---
name: pptx
description: Create, edit and restyle PowerPoint PPTX presentations in the live editor - slide text, shapes, images, tables, slide order and contents slides. 新建或修改 PPT、调整页序、补目录、统一排版时使用。
---

# PPT 演示文稿

用 write_office 新建，用 office_read → office_edit 修改已打开的演示文稿；参数、单位和限制以工具说明和 office_read 返回的 capabilities 为准。

## 工作方式

- 局部修改只读取目标页（office_read 的 slide 参数）；整体排版先了解整稿结构、页面尺寸和主题字体。
- 回执逐项为 applied 即已在编辑器生效并自动保存：直接报告实际改动并结束。普通编辑不需要 office_verify、重复读取或截图；用户要求核对保存结果时再用 office_verify。
- 回执里的 document 是最新状态，下一步直接用其中的页 ID、对象 ID 和 expected；新增对象用回执给的 ID，不要猜。
- 同一批使用各目标的批首 expected。母版、版式、主题引起的继承变化不影响批首签名。同一批目标在执行前锁定。移动了页或兄弟对象后，后续步骤仍指向原目标。连续编辑同一目标可复用批首值。下一批使用最新回执。只改点名的格式。
- failed、skipped、unknown 都不算完成。unknown 先读取核对，只补做缺的项，不重放整批。
- 先做结构调整（增删页、复制、调序），再改页面内容——结构变化会让页序和引用变化，先定结构可以少重读。

## 保真原则

只用原生操作改用户点名的页面和对象，其余页面、文字、数据、图片、表格、备注和页序保持不变。修改已有对象时，原位使用该属性的原生操作，避免删除后重建外观相似的对象。不为方便而整页重建，也不重建整份 PPT 或删除、替换文件；工具做不到的（如替换整套主题），直接告诉用户。

## 流程图与方向

- insert_shape 可插入预设形状或直线连接符。连接相邻步骤时，直线从前一框右边到后一框左边，端点坐标用磅，要向前指就设 endArrow。里程碑图形可设实色填充，留出文字空间。
- 先批量插入连接线，再用回执的对象 ID 和最新页 expected 组合。组内对象有自己的 ID 和 expected，x/y 是组内坐标；取消组合使用组的 ID 和 expected。
- set_shape_rotation 的 flipH / flipV 分别设置水平和垂直翻转。先读当前状态，需要镜像时设为相反值。省略 rotation 保留角度。

## 填充、描边和阴影

- set_shape_style 原地调整形状外观。fill 可用实色或 none，也可传 solid、linear、radial、picture、pattern 对象。渐变按位置递增给 2–4 个色标，线性 90° 从上到下。set_slide_background 只改指定页，set_master_background 改共享背景。
- 已有线条和连接符用 lineDash、startArrow、endArrow 调整。大小用 startArrowSize 或 endArrowSize，宽度和长度可分别设定。保留连接位置。形状和图片可用 shadow 设置外阴影，none 移除。透明度用透明百分比，30 表示 30% 透明。
- 图片的 pixels 是源图像素 [宽, 高]，不需要用 Office 工具打开 PNG/JPEG。图片填充或背景的 source 也使用仓库文件。

## 页面结构

- 目录通常放在封面之后，按正文实际顺序列出真实章节；需要页码时以调整后的页序为准。
- 从 layouts 选 layoutId。双栏新页用 insert_slide 的 bodyColumns，按栏填写，栏内换行分段。新增页默认继承版式字体。已有页用 set_slide_layout，expected 取该页 layout.expected。仅标题和空白版式也会保留原有正文和对象。
- set_slide_size 用 size.expected，可选 16:9、4:3 或自定义宽高（磅）。编辑器按宽和高的变化缩放位置及对象边框，可能改变长宽比例，有越界时收回页内，字号不随页面尺寸成比例改变。
- set_theme_colors 从 themeColors.available 选配色，用 themeColors.expected；作用于全稿所用主题的配色。
- 全稿中西文主题字体用一次 set_theme_fonts，传 themeFonts.expected。major 是标题，minor 是正文。主题允许保存用户指定的未安装字体名，渲染时可能回退。读取到的局部字体即使与主题不同，也保留原有覆盖和继承关系。fontSource 标记主题或样式来源。原样回写同一字体或颜色时保留原来源。只有用户要求改局部字体时，才写入相应字体槽。
- 统一设置母版标题或正文时只改母版，保留各页继承关系及已有显式字体。同批用 masters 的 expected。set_master_text_style 改 title 或 body 的一级默认格式，set_master_background 改背景。用 insert_master_image、replace_master_image、insert_master_text_box、move_master_object、delete_master_object 改共享对象。坐标和尺寸用磅，母版图片只填宽度，高度按源图比例自动计算。
- 复制页会出现在原页之后，需要时再调序。
- 删除页至少保留一页；删除后按回执里的页序确认新的页码。
- 从报告制作汇报时，先读完来源，按各主要章节提取要点和关键数据，以「指标、数值、单位、期间」为一组。用页数决定如何合并相邻主题；删页、合并或精简后，用最后一次成稿读回核对这些要点和数字是否在幻灯片正文或原生表格、图表里。发现漏项先补齐；有取舍时说明具体遗漏。

## 文字与列表

- set_shape_text 可同时改文字和格式，未变化的段落保留原有局部格式；只改样式用 set_shape_text_format，可指定单个段落。
- 局部东亚字体用 fontEastAsia，复杂文种字体用 fontComplexScript，和 font 一样可用已安装或文稿已有的字体。
- 读回显示解析后的文字格式。formatSource 按字段标记 explicit、master、layout 或 theme，继承字段仍报告有效值。fontSource 的 style 表示继承样式，+mj/+mn 表示主题标题/正文。主题字体回执的 inheritedFontRuns 按改动槽统计继承的文字片段。
- 局部格式用 textRange.exactText，文字在整个形状或单元格中唯一时可省略 paragraph。重复时指定段落（从 0 起）并给段内唯一原文或 start/end。同段两处分别提交，保留同一 shape.expected。段距用磅，lineSpacing 填 multiple 或 points。textBox 的内边距单位为磅，垂直居中用 anchor:middle，缩小文字用 autofit:shrink。
- 同一框末尾追加一段，用 set_shape_text 保留原段落文字并加换行，省略 font、size、color 即继承原样式。要给旧段加删除线时，可同一操作指定旧段 paragraph 和 strikethrough，避免新段继承删除线。
- 保留现有自动编号时可省略 list 或原样传 numbered。不要把编号数字写进正文。
- 正文已有“•”等纯文本符号时设 list:none，避免出现双重符号。
- set_slide_notes 用该页 id 和 notes.expected 写入完整备注，换行分段，空字符串清空。只改单句时，从 notes.text 原样带回其余文字。调整画布尺寸后仍可用原先读到的 notes.expected 和 layout.expected。

## 原生图表

- 使用 insert_slide_chart 新增柱形、折线或饼图。传入真实类别标签和每组数字、目标页的 expected、位置和尺寸。图表及源数据均可编辑。严禁用形状或截图拼出数据图表。
- 新建文件默认 16:9，应用统一字号、背景和强调色。write_office 的 theme 可统一设置字体、主文字色、背景色和强调色。

- 已有柱形、折线或饼图用 set_slide_chart，取对象 expected 和 chart。改数据时按类别顺序提交完整 series（每项 name、values），需要增删类别时同时提交完整 categories。类型、标题、图例、标签和颜色可在同一操作提交。

## 超链接

- set_slide_hyperlink 用 url 或 targetSlideId（二选一）。给文字加链接或修改已有链接时用 textRange.exactText 定位，原文在整个形状或单元格中唯一时可省略 paragraph，重复时需缩小范围。表格另传单格 tableRange 和 table.expected；整形状或图片点击链接传 objectClick:true，并省略 textRange。改显示文字传 text，移除链接并保留原文传 remove:true。

## 切换效果

- set_slide_transition 设置换页切换效果（淡入、推入、擦除等）、时长和换页方式。多页一起设置时，每页一个操作放进同一次 office_edit。
- 放映时跳过某页用 set_slide_hidden，取该页的 expected，hidden:false 可取消隐藏。
- 审阅用 add_slide_comment，可给整页批注或把批注标在指定对象旁，取该页 expected。回复、解决、删除用该页 comments 内的 id、原文和 expected。
- 节用 set_slide_section。sections 条目可原样提交为 rename，也可改 sectionName 或用 slideIds 移入所选页。add 不传 sectionId，move 仅移入所选页，remove 仅移除节。同批用 sectionsExpected。
- 对象动画用 set_slide_animation。animations 条目可原样提交为 change，移除或调序时取 animationIndex。add 传形状 ID 和效果，按播放顺序提交多项。同批用 animationsExpected。click 为单击，时长与延迟单位为秒。

## 原生表格

- 同一原生表格的结构、文字和边框优先放进同一个 ops 数组，复用批首 table.expected。先在计划中逐步更新行列顺序，再给每条操作填写当时的 tableRange。单元格用 A1，合并用 A1:B2，整行用 2:3，整列用 B:C。
- 插入是在指定行列之前。例如当前第 3 行后插入一行，使用 4:4。随后修改原第 4 行时，它已是第 5 行。合并区域的文字写入左上角。填字保留现有或继承的格式，仅按要求修改格式。
- 在合并区内增删行列会伸缩原合并区。删除纵向合并的首行但仍有剩余行时，合并文字和格式移到首个剩余格。再次合并时，矩形须完整包含与它相交的已有合并格。
- 表格插入点按目标行的现有文字和当前行号定位。纵向合并的续格也各占一行；同批先删行时，其后的行号要减去已删行数。
- 批次完成后用 layoutCheck 检查边界，只报告实际改动及有依据的检查结论。

## 版式质量

- 每页围绕一个要点；内容多时拆页或精简，而不是缩小字号堆满整页。
- 从标题 28–36 pt、正文 20–24 pt 起步，再按内容量和页面尺寸调整；长代码可更小，但不能溢出页面。
- 沿统一的左右边界对齐，标题和正文之间留出清晰间距；内容少的页适度放大正文，不要全部挤在左上角。
- set_shape_geometry 的 x、y、width、height 用磅，省略的字段保留原值。坐标空值表示当前读回未提供该几何值，先确认对象的位置依据再调整。
- 少用颜色：主色用于标题和重点，正文保持足够对比度。可选 fonts 中已安装的字体或文稿已有的字体。保留原字体时省略 font。
- 用原生列表、文本框和表格排版，不用空格、连续空行或分隔线字符模拟布局。

## 检查排版

新建或整体改版后，截取有代表性的页面自查遮挡、溢出和留白；用户要求检查时逐页查看。office_read 的页索引从 0 起，截图 page 从 1 起。每页 layoutCheck 会标出 OUT_OF_SLIDE（越界）、TEXT_OVERFLOW（溢出）和 TEXT_OCCLUDED（上层绘制区域压住下层文字行）。有问题先修正，再检查最新回执。unmeasured 标出自动检查未覆盖的对象。只报告已检查的页面。
