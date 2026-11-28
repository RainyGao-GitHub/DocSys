import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import readline from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';

if (process.argv[3]?.startsWith('selection-')) {
  const { runOfficeSelection } = await import('./office-selection-journey.mjs');
  process.exit(await runOfficeSelection(process.argv.slice(2)));
}

// Real UI, configured model, and independent saved-file checks. Never deploys.
// Usage: node scripts/acceptance/office-journey.mjs OUTPUT [all|round-three|SCENARIO] [MODEL_SELECTOR] [SOURCE_OFFICE_FILE]
const root = fileURLToPath(new URL('../../', import.meta.url));
const [outputArg, scenario = 'all', selector = 'user:2', verificationSource] = process.argv.slice(2);
assert.ok(outputArg, 'An evidence output directory is required');
const runtime = process.env.DOCSYS_HOME ? path.join(process.env.DOCSYS_HOME, 'browser-runtime') : path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const credentialsFile = path.join(os.homedir(), '.local/share/docsys-dev/credentials.json');
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const stamp = 'journey-' + new Date().toISOString().replace(/[:.]/g, '-') + '-' + randomUUID().slice(0, 6);
const roundCases = [
  { id: 'xlsx-analysis', format: 'xlsx', fixture: 'sales', prompt: '我是销售运营。请按地区汇总上半年的销售额和去年同期，算出同比增长率，放到一个新的工作表“地区汇总”里，并插入一张柱状图对比各地区销售额。另外把明细里同比下降的行用浅红色底色标出来。' },
  { id: 'xlsx-ops', format: 'xlsx', fixture: 'sales', prompt: '请在“去年同期(万元)”这一列后面插入一列“同比增长率”，用公式计算并显示为百分比；然后把明细按销售额从高到低排序，冻结首行，并给表头加上筛选。' },
  { id: 'docx-structure', format: 'docx', fixture: 'report', prompt: '这份季度报告要发给领导。请在大标题后面插入自动目录；把五个一级标题统一改成黑体、三号字；在“三、成本与费用”里服务器费用那一句加一条批注：“请财务确认金额”。' },
  { id: 'docx-rewrite', format: 'docx', fixture: 'report', prompt: '请把这份报告的正文改写得更精炼正式，正文篇幅压缩到原来的一半左右，所有数字必须保留，表格不动。最后在文末加一段约100字的总结。' },
  { id: 'pptx-beautify', format: 'pptx', fixture: 'weekly', prompt: '这份周会PPT太素了，帮我美化一下：统一配色和字体，让它看起来专业一些。再在“本周进展”后面加一页“本周数据”，用柱状图展示周一到周五的缺陷修复数：3、5、4、6、5。' },
  { id: 'pptx-launch-text-polish', format: 'pptx', fixture: 'launch-text-polish', prompt: '我是市场专员，正在准备新品发布会彩排。请在第 2 页「核心卖点」的第二条里，只给「30%」和「15 分钟」加单下划线。三条卖点都用 1.2 倍行距，每段后留 6 磅。正文框四边内边距都设为 0.2 英寸，文字垂直居中，溢出时缩小文字以放进框内。第 3 页把 CO2 的 2 改为下标，给旧脚注加删除线，再在同一文本框下一行加上「*数据来自第三方检测机构（2026 年 10 月）」。其他内容保持原样。' },
  { id: 'pptx-qbr-rebrand-master', format: 'pptx', fixture: 'qbr-rebrand', persona: '品牌经理',
    prompt: '我是品牌经理，要把这份季度业务复盘换成新版品牌样式。全稿中文标题用思源黑体，中文正文用思源宋体，标题和正文的西文字体都用 Arial。请在幻灯片母版里把每页标题统一成深蓝 #1F3864、加粗。把同目录的新标志放到母版的右下角，每页都显示，宽约 2.5 厘米并保持原比例。删掉母版右上角的灰色「草稿」框。其余内容和格式保持原样。' },
  { id: 'pptx-teambuilding-visual-polish', format: 'pptx', fixture: 'teambuilding', persona: '设计实习生',
    prompt: '我是设计实习生，正在润色这份团建演示稿。请只把封面背景换成同目录的「活动背景.png」。第 2 页「活动流程」的三个圆角框都改成从上到下的渐变，上面是 #4F81BD，下面是 #1F3864。两条连接线都改成虚线，末端加箭头指向下一步。第 3 页「报名方式」的图片加一个柔和的黑色外阴影，距离约 4 磅，透明度 50%。同页的报名文字框填充浅灰色 #F2F2F2，透明度 30%。其他内容和格式保持原样。' },
  { id: 'pptx-sales-review-chart-links', format: 'pptx', fixture: 'sales-review', persona: '销售运营',
    prompt: '我是销售运营，11月的最终数字到了。请更新月度销售复盘里的「各区域销售额（万元）」图表：11月华东128、华南96、华北87、西南64。新增西北，10月41、11月45。把图表改成折线图并显示数据标签，其他地区的10月数值保持原样。请给第3页「详细数据见附录」加上跳到「附录」的链接，并把第1页「公司官网」链接到 https://www.example.com。其他内容保持原样。' },
  { id: 'pptx-training-deck-sections-animations', format: 'pptx', fixture: 'training-deck', persona: '培训讲师',
    prompt: '我要用这份 PPT 给新员工做现场培训。请把第 1–2 页放进「开场」节，第 3–5 页放进「正文」节，第 6 页放进「结尾」节。第 5 页「备用：历史数据」请设为放映时跳过。第 2 页议程的三条内容请按从上到下的顺序，每点一次就淡入一条。请在第 4 页给审阅人留一条批注，写「请确认组织架构图是否为最新版本」。原有页面内容保持不变。' },
  { id: 'pptx-transition', format: 'pptx', fixture: 'weekly', prompt: '下午要在会议室放映这份周会PPT。请给每一页加上翻页切换效果：封面用从下往上推入，其余三页统一用淡入，切换时长都是1秒。最后一页“下周计划”放映时停留10秒后自动翻页，其他页还是单击翻页。页面内容不要动。' },
  { id: 'pptx-client-review-notes', format: 'pptx', fixture: 'client-review', persona: '客户经理',
    prompt: '我是客户经理，下午要给青禾零售做季度业务回顾。请在“标题页”后面加一页“议程”，用两栏版式，左栏从上到下写“季度业绩”“交付风险”“下季度计划”，右栏依次写“林悦”“周宁”“陈晨”。'
      + '请给每一页补上简短的讲者备注，包括新加的议程页。“业绩概览”的备注已经有了，只把“约 12%”改成“约 15%”，其他备注原文照留。'
      + '“下一步计划”只换成仅标题版式，原标题和两条计划仍然留在这一页。整份改成 16:9 宽屏，保留其他原页面的文字。' },
  { id: 'pptx-kickoff-process-diagram', format: 'pptx', fixture: 'kickoff-process', persona: '项目经理',
    prompt: '我是项目经理，要用这份演示稿开启动会。请在“实施流程”页用两个从左往右的箭头连起需求确认、方案设计、上线验收，在上线验收旁边放一颗五角星标记里程碑。把左下角写着“返回”的箭头翻过来，让它指向右边。把三个步骤和连接它们的两个箭头组合成一张流程图，方便一起移动。其余页面和内容保持原样。' },
  { id: 'pptx-weekly-status-table', format: 'pptx', fixture: 'weekly-status-table', persona: '项目助理',
    prompt: '我是项目助理，会前要更新周报。请在“项目状态”页的表格里，在报表后面插入一行“消息推送 / 陈晨 / 40% / 进行中”，结算取消了，把它整行删掉。'
      + '最右边加一列“备注”，订单的备注写“需求变更”，其余留空。在表头上面插入一行，横跨整张表，写“第 47 周项目状态”。'
      + '给表头每格的下边框设为 1.5 磅深蓝色（#1F4E79）。保留原有内容的字体格式，表格别压住下方的提示框，也别超出页面。其他页保持原样。' },
  { id: 'pptx-project-schedule-merged-table', format: 'pptx', fixture: 'project-schedule', persona: '项目经理',
    prompt: '我是项目经理，要更新「项目排期表」。在「开发」阶段的第二项任务后新增一项「接口联调」，由王磊负责，开始 12-08，结束 12-12。「设计」阶段的第一项任务取消了，请删掉整行。在「负责人」后面加一列「状态」，所有任务都填「进行中」。让阶段名称继续和各自的任务合并在一起，其他内容和格式保持原样。' },
  { id: 'docx-to-pptx', format: 'docx', fixture: 'report', outputName: '季度汇报-' + stamp + '.pptx' },
];
const createdDeck = roundCases.at(-1);
createdDeck.prompt = '根据这份季度报告，做一份6页左右的汇报PPT，放在同一个目录，文件名叫“' + createdDeck.outputName + '”。风格简洁专业，每页要点不要太多。';
const cases = [
  { id: 'ppt-verify', verifyRequested: true, format: 'pptx', prompt: '我准备拿这份PPT汇报，请逐页检查内容、表格和格式是否已经完整保存，确认重新打开后也一致。不要修改文件；有任何不一致请明确列出。' },
  { id: 'ppt-text', verifyRequested: true, format: 'pptx', prompt: '把封面标题改为“青禾项目　验收汇报”，保留标题中项目与验收之间的全角空格。其他页面、内容和格式保持原样，保存并检查是否一致。' },
  { id: 'ppt-numbering', verifyRequested: true, format: 'pptx', prompt: '我是项目经理，周会前需要更新汇报。在第2页“本周进展”，把三条进展依次改为“接口联调已复核。”“新增问题已登记。”“验收环境已就绪。”。保留现有编号及起始数字、层级、格式、图片和讲者备注，其他页面不变。保存并检查。' },
  { id: 'ppt-restructure', format: 'pptx', prompt: '我要用这个PPT开项目周会。请删掉原来的第3页“已取消的旧方案”和原来的第6页重复的“本周进展”。在封面后加一页目录，按正文顺序列出本周进展、费用概览、风险与应对、下周安排，附录不放进目录。保留其他页面的内容和排版。目录要清楚易读。' },
  { id: 'xlsx-delete', format: 'xlsx', prompt: '请整理这份费用表：把“明细”里状态为“已取消”的记录整行删除，让后面的记录上移。保留其他记录、金额公式和格式，合计和汇总页要继续正确计算，备注页保持原样。' },
  { id: 'xlsx-update', format: 'xlsx', prompt: '请将明细表中“联调连接线”的数量改为12，将“测试存储卡”的单价改为88，并将所有已取消记录的状态改为已关闭。保留公式、格式和其他工作表，合计与汇总要继续正确计算。' },
  { id: 'xlsx-ops-dashboard-tidy', format: 'xlsx', fixture: 'ops-dashboard', persona: '运营分析师',
    prompt: '我是运营分析师，准备把这份月度运营看板发给管理层。请隐藏“参数”表，让普通用户无法从工作表标签取消隐藏。'
      + '把“看板”柱形图的“实际”改为品牌蓝 #1F4E79，“计划”改为浅灰 #BFBFBF，数值轴从 0 开始并显示整数。'
      + '把“明细”里完成率低于 80% 标红的规则改成低于 85% 填充橙色 #FFC000，并移除备注含“待补”的旧高亮规则。其他内容和格式保持原样。' },
  { id: 'xlsx-weekly-orders-print', format: 'xlsx', fixture: 'weekly-orders', persona: '销售助理',
    prompt: '我是销售助理，要在销售周会前打印订单清单。请让“订单”只显示华东且状态为未发货的订单。'
      + '用 A4 横向打印，把所有列放在一页宽，高度不限，采用 Excel 窄边距。每页重复表头，打印区域为 A1:H33。'
      + '页眉居中写“周会订单清单”，页脚写“第 N 页 / 共 M 页”，用实际页码和总页数。请保留所有订单、公式、格式和说明。' },
  { id: 'xlsx-quarterly-cost-outline', format: 'xlsx', fixture: 'quarterly-cost', persona: '财务分析师',
    prompt: '我是财务分析师，要把季度费用报告发给财务总监。请把销售部和研发部各自的费用明细设成可在部门小计处折叠的分组，保持小计在明细下方，并折叠研发部。'
      + '把季度总计的季度合计金额命名为工作簿中的“季度总费用”，让“汇总”页的季度总费用金额用这个名称计算。给季度总计的季度合计金额加双下划线，把费用明细的列标题旋转 45 度。'
      + '在备注“注：二月含一次性审计费用”里，只把“一次性审计费用”加粗并改成深红色 #C00000。把两个部门的费用科目名称各缩进一级，其他内容和格式保持原样。' },
  { id: 'xlsx-expense-review', format: 'xlsx', fixture: 'expense-review', persona: '财务复核员',
    prompt: '我是财务复核员，今天要把十一月费用表发给主管。请删掉已归档的“十月废弃草稿”，把“费用核算参数”隐藏起来。'
      + '给“十一月费用明细”中每笔报销的“复核状态”加一个下拉菜单，选项按“待复核”“已复核”“待补件”的顺序排列，可以留空，填写时只允许这三项，已有状态不要动。'
      + '请在园区班车的金额上留批注“请补交十一月班车月结单”，在防静电手套的金额上留批注“请复核签收数量”。把园区班车的“月结对账单”文字链接到 https://example.com/finance/shuttle/november，文字原样保留。'
      + '把“十一月费用汇总”里的“十一月支出概览”图改成只展示各费用类别的实际支出，不画预算和合计。图表的标题、样式和位置保持原样，其他内容和格式也都保留。' },
  { id: 'xlsx-onboarding-checklist-protect', format: 'xlsx', fixture: 'onboarding', persona: '人事专员',
    prompt: '我是人事专员，这份入职清单要发给新同事。请把同目录的公司标志放在“入职清单”右上角 F1 附近，宽约 3 厘米，保持原图比例。'
      + '在表格下方加一个普通文本框，写“填写完成后请发给 HR 邮箱”。新同事只能填写八条事项的“完成情况”，除此之外这张表上的任何东西都不能被改动。'
      + '给“入职清单”开启无密码保护，但仍允许使用已有的筛选。再保护工作簿的结构，防止添加、删除或重命名工作表。其他内容和格式保持原样。' },
  { id: 'xlsx-purchase-table-pivot', format: 'xlsx', fixture: 'purchase-orders', persona: '采购专员',
    prompt: '我是采购专员，正在跟踪供应商订单。把“采购明细”的订单清单转成名为“采购表”的表格，选蓝色的中等样式，隔行着色。'
      + '请在最右边加一列“金额”，每笔都用数量乘以单价计算。显示汇总行，对数量和金额分别求和。其他内容和格式保持原样。'
      + '在“汇总”做一张数据透视表，按供应商分行、品类分列，汇总金额。要是这里不能创建原生数据透视表，请直接告诉我，不要用别的方式仿做。' },
  { id: 'xlsx-schedule-restore-month-fill', format: 'xlsx', fixture: 'monthly-schedule', persona: '运营助理',
    prompt: '我是运营助理。同事不小心覆盖了这份共享的月度排班表，几处班次和现场负责人都丢了。请先看看这份表的历史，再恢复到同事误覆盖之前的版本。',
    nextPrompt: '请在新工作表“明年”的 A2 和 A3 放 2027 年 1 月 15 日和 2 月 15 日，沿用原表的日期格式，再按每个自然月的 15 日续填到 A13。' },
  { id: 'xlsx-budget-supplier-rename', format: 'xlsx', fixture: 'budget-supplier', persona: '财务专员',
    prompt: '我是财务专员，正在整理年度预算。供应商“华信科技”已经更名为“华信数智”，请把整个工作簿里出现的旧名称都改掉。然后把备注为“已取消”的两条预算记录整行删掉，保留原来的预算表、汇总公式和格式。' },
  { id: 'xlsx-customer-followup-sort', format: 'xlsx', fixture: 'customer-followup', persona: '销售运营',
    prompt: '我是销售运营，正在整理客户跟进工作簿，准备开周会。请把跟进表按金额从高到低排好，在最后一条明细的位置新增客户云杉物流，负责人周敏，金额 186,000 元，阶段为方案。删掉备用列，让现有图表也包含这位新客户。' },
  { id: 'xlsx-sales-tracker-fill-move', format: 'xlsx', fixture: 'sales-tracker', persona: '运营助理',
    prompt: '我是运营助理，正在整理十一月的销售跟踪表。请沿用现有日期规律，把空缺的日期补到 2026-11-15，并把达成率公式填到最后一条销售记录。'
      + '门店目标的小表里西湖店重复了，请删掉重复的西湖店和它的目标这两格，让底下的门店目标往上补齐，销售明细所在的整行要保留。'
      + '把“销售跟踪”的主表表头样式复制到“模板”的第三行，只复制样式，别复制文字。最后把门店目标小表整个移到 J1 开始的位置，销售明细的目标公式要继续查到原来的目标。其他内容保持原样。' },
  { id: 'xlsx-finance', verifyRequested: true, format: 'xlsx', prompt: '我是财务人员，报销数量刚核实。在“费用台账”中把“联调连接线”的数量由12改为15。含税金额、合计和“预算汇总”的剩余预算要继续用公式正确计算。保留日期、税率、金额格式、合并表头、打印设置和其他内容，保存并核对。' },
  { id: 'xlsx-order', verifyRequested: true, format: 'xlsx', prompt: '我是采购负责人，联调连接线的采购数量确认由12改为15。请更新费用台账，并核对含税金额、合计和预算汇总中的剩余预算。保留原公式、订单备注中的编号及分隔、日期、现有格式和其他工作表内容，保存后检查。请只报告有实际依据的改动与核对结果。' },
  { id: 'docx-structure-fallback', format: 'docx', structureFallback: 'WenQuanYi Zen Hei', prompt: '这份季度报告要发给领导。请在大标题后面插入自动目录，把五个一级标题统一改为黑体三号。如果黑体不可用，我同意改用文泉驿正黑。另外请在“三、成本与费用”里服务器费用那一句加一条批注：“请财务确认金额”。' },
  { id: 'docx-market-report-references', format: 'docx', fixture: 'market-report', persona: '研究助理',
    prompt: '我是研究助理，这份市场调研报告发给客户前请帮我核对引用。在“480 亿元”后加脚注“中国零售行业协会《2026 年度报告》”；让“详见附录A”点击后跳到文档内的“附录A 数据来源”标题。把“公司官网”的网址改成 https://www.example.com，链接文字保留。在“二、市场规模”整个标题上加名叫“市场规模”的书签。把研究背景原有脚注里的“2025”改成“2026”，保留其他内容和格式。' },
  { id: 'docx-contract-review-revisions', format: 'docx', fixture: 'contract-review', persona: '法务助理',
    prompt: '我是法务助理，这份技术服务合同马上要回传给客户。请开启修订，把付款条款的30日改成45日，保留这次改动的修订记录，办完后让修订继续开启。'
      + '接受张律师在保密条款里新增的内容，拒绝他在责任条款里的删除。客户关于电子邮件验收的疑问，张律师已经回答过了。把这条批注标为已解决，保留现有问答就好。'
      + '财务已经确认，删除“此条待财务确认”那条批注。我在第一条留的批注中把“复核”错写成了“复和”，也请改正。其他条款保持原样。' },
  { id: 'docx-framework-agreement-rename', format: 'docx', fixture: 'framework-agreement', persona: '法务助理',
    prompt: '我是法务助理，公司刚更名。这份采购框架协议里，凡是“青禾科技有限公司”都请改成“青禾数智科技有限公司”，包括表格、页眉页脚和脚注，保留原格式。奇数页页眉的公司简称也请从“青禾科技”改成“青禾数智”。表格里“请法务确认”那条批注已经解决，请删除。其余内容和设置保留。' },
  { id: 'docx-onboarding-form', format: 'docx', fixture: 'docx-onboarding', persona: 'HR 专员',
    prompt: '我是 HR 专员，要把这份入职登记表做成可重复使用的表单。请新建基于正文的段落样式“条款正文”，两端对齐、首行缩进 2 字符、1.5 倍行距、段后 6 磅，并应用到“填写说明”下的四段条款。'
      + '请让“标题 2”总是与下一段同页，段前留 12 磅。表格右列请加可填写的字段：姓名用文本框，提示“请输入姓名”；部门用下拉框，依次是研发部、市场部、行政部；入职日期用日期选择框，显示格式为 yyyy年M月d日；已签保密协议用复选框，保持未勾选。最后把部门填成市场部。' },
  { id: 'docx-annual-report-layout', format: 'docx', fixture: 'annual-report', persona: '行政主管',
    prompt: '我是行政主管，这份年度工作总结准备打印归档。请让每章从新的一页开始，第三章有宽表格，请把这一章改成横向，其余保持纵向。'
      + '封面不显示页码，其他页在页脚居中显示“第 X 页 共 Y 页”。每页加斜着的浅灰半透明“内部资料”水印。'
      + '请把第二章的图移到右侧浮动，正文环绕，图片宽约 8 厘米并保持比例。第一章正文排成两栏。其余文字、表格及格式保持原样。' },
  { id: 'docx-service-contract-polish', format: 'docx', fixture: 'service-contract', persona: '法务助理',
    prompt: '我是法务助理，这份服务合同马上要签字。请给旧费用“人民币 50,000 元”加删除线，紧接着加上不带删除线的“人民币 48,000 元”。'
      + '把“面积 120 m2”的 2 设为上标，把“CO2 排放”的 2 设为下标。给“违约责任”条款加浅灰底纹 F2F2F2，并用 0.75 磅深灰色 595959 实线围成方框。'
      + '签署区两行盖章标签之后的空格，请换成 15 厘米处的右对齐制表位，用下划线前导符画出签名线。把当事人栏的英文公司名“Qinghe Technology Co., Ltd.”设为小型大写字母。其余内容和格式保持原样。' },
  { id: 'docx-quotation-table-tidy', format: 'docx', fixture: 'quotation', persona: '行政专员',
    prompt: '我是行政专员，这份服务报价单要发给客户。请把合计行开头的前三格合成一格，“合计”居中，金额保持原样。'
      + '表头各格用浅蓝底色 DEEAF6，文字加粗并水平、垂直居中，表头至少 0.8 厘米高，每格下边框用 1.5 磅深蓝实线 1F4E79。'
      + '数据迁移一行的备注里，只把“加急”加粗并标红 C00000，其余保持原样。把“交付支持”所在的纵向合并格拆回上下两格，上格照旧，下格填“现场培训”。'
      + '在合计上方加一条费用：差旅费 / 800 / 1 / 800 / 按实结算。其余内容和格式保持原样。' },
  { id: 'docx-minutes', format: 'docx', prompt: '请更新这份周会纪要。把会议结论改为“本周完成接口联调，下周进入验收。”，行动表里“验收回归”的负责人改为李乔，截止日期改为11月17日。其他内容和格式都保留。' },
  { id: 'docx-numbering', verifyRequested: true, format: 'docx', prompt: '我是项目办公室助理，预算刚获调整。请把这份正式会议纪要的预算上限由12000元改为15000元。保留现有编号、标题、行动表、其余内容和排版，保存并核对。' },
  { id: 'docx-links', verifyRequested: true, format: 'docx', prompt: '我是负责交付的程序员，项目预算已调整。请把这份会议纪要的预算上限由12000元改为15000元。保留接口文档的链接和书签、现有编号、标题、行动表、其他文字和排版，保存后检查。' },
  { id: 'docx-actions', verifyRequested: true, format: 'docx', prompt: '我是项目办公室助理，会后行动安排有更新。请把行动表里“接口联调”的最终负责人改为周宁，日期改为2026年11月17日。保留该表格和文档原有的字体、颜色、段落格式、编号、链接及其他内容，保存并核对。' },
];
assert.ok(['all', 'round-three', 'office-readonly', 'office-readonly-live'].includes(scenario) || [...cases, ...roundCases].some(c => c.id === scenario), 'Unknown scenario');
assert.ok(scenario !== 'ppt-verify' || verificationSource, 'ppt-verify requires a source PPTX to copy');
assert.ok(!['docx-numbering','docx-links','docx-actions'].includes(scenario) || verificationSource, 'docx-numbering requires a source DOCX to copy');
assert.ok(scenario !== 'ppt-numbering' || verificationSource, 'ppt-numbering requires a source PPTX to copy');
assert.ok(!['xlsx-finance','xlsx-order'].includes(scenario) || verificationSource, 'xlsx-finance requires a source XLSX to copy');
const evidence = path.join(path.resolve(outputArg), stamp);
await fs.mkdir(evidence, { recursive: true });
const report = { scope: 'REAL_UI_REAL_MODEL_SAVED_FILE_USER_JOURNEY', startedAt: new Date().toISOString(),
  modelSelector: selector, persona: '准备项目周会的负责人', samples: [], functionalPassed: false,
  visualReview: 'PENDING', passed: false };
const reportFile = path.join(evidence, 'report.json');
const hash = data => createHash('sha256').update(data).digest('hex');
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
function safeError(error) { return String(error?.message || error).split(String.fromCharCode(10))[0]; }
function redact(value) {
  if (Array.isArray(value)) return value.map(redact);
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([k, v]) =>
    [k, /password|api.?key|token|cookie|authorization|snapshotBase64|dataUrl|^png$|endpoint/i.test(k) ? '[REDACTED]' : redact(v)]));
  if (typeof value === 'string') return value.replace(/data:image\/[^;]+;base64,[A-Za-z0-9+/=]+/g, '[IMAGE]')
    .replace(/(https?:\/\/[^\s"<>?]+)\?[^\s"<>]*/g, '$1?[REDACTED]');
  return value;
}
async function save(file, data) { await fs.writeFile(file, JSON.stringify(redact(data), null, 2) + '\n'); }
async function command(file, args, log) {
  const result = spawnSync(file, args, { cwd: root, encoding: 'utf8', timeout: 60000, maxBuffer: 8 * 1024 * 1024 });
  if (log) await fs.writeFile(log, result.stdout + result.stderr);
  assert.ok(!result.error && result.status === 0, 'Command failed: ' + path.basename(file) + (log ? '; see ' + log : ''));
  return result.stdout;
}
function worker() {
  const child = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
    env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', HOME: os.homedir(), PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') },
    stdio: ['pipe', 'pipe', 'pipe'] });
  const pending = new Map(); let sequence = 0;
  child.stderr.resume();
  const exited = new Promise(resolve => child.once('exit', resolve));
  const lines = readline.createInterface({ input: child.stdout });
  lines.on('line', line => {
    let reply; try { reply = JSON.parse(line); } catch { return; }
    const entry = pending.get(reply.id);
    if (entry) { clearTimeout(entry.timer); pending.delete(reply.id);
      reply.success ? entry.resolve(reply.data) : entry.reject(Error('Worker ' + reply.code)); }
  });
  function call(action, params = {}) {
    return new Promise((resolve, reject) => {
      const id = ++sequence;
      const timer = setTimeout(() => { pending.delete(id); reject(Error('Worker timeout: ' + action)); }, 65000);
      pending.set(id, { resolve, reject, timer });
      child.stdin.write(JSON.stringify({ id, action, params }) + '\n');
    });
  }
  return { call, async close() {
    try { if (child.exitCode === null) await call('close'); }
    finally {
      await Promise.race([exited, pause(8000)]);
      if (child.exitCode === null) child.kill('SIGTERM');
      for (const p of pending.values()) { clearTimeout(p.timer); p.reject(Error('Worker closed')); }
      lines.close();
    }
  } };
}
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')).href);
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
context.setDefaultTimeout(30000);
async function api(route, data, form = false, method) {
  const response = await context.request.fetch(base + route, { method: method || (data === undefined ? 'GET' : 'POST'),
    ...(data === undefined ? {} : form ? { form: data } : { data }), timeout: 60000, maxRedirects: 0 });
  const body = await response.json();
  if (!response.ok() || !(body.status === 'ok' || body.success === true)) {
    const error = Error('API failure: ' + route.split('?')[0] + ' ' + (body.code || body.errorCode || ''));
    error.code = body.code || body.errorCode;
    throw error;
  }
  return body.data;
}
async function snapshot(target, folder, label) {
  let data;
  const waiting = [], deadline = Date.now() + 60000;
  while (true) {
    try { data = await api('/agent/office/snapshot', target, true); break; }
    catch (error) {
      if (!['OFFICE_CONVERSION_BUSY', 'OFFICE_BUSY'].includes(error.code) || Date.now() >= deadline) throw error;
      waiting.push({ code: error.code, at: new Date().toISOString() });
      await save(path.join(folder, label + '-snapshot-waits.json'), waiting);
      await pause(500);
    }
  }
  const content = Buffer.from(data.snapshotBase64, 'base64'); delete data.snapshotBase64;
  assert.equal(hash(content), data.sha256, 'Snapshot hash mismatch');
  const file = path.join(folder, label + '.' + target.name.split('.').pop());
  await fs.writeFile(file, content); await save(path.join(folder, label + '-receipt.json'), data);
  return file;
}
function wordStructure(sample) { return sample.id.startsWith('docx-structure'); }
function itemPython(sample) { return sample.fixture || wordStructure(sample) ? process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3' : 'python3'; }
async function closedSnapshot(target, folder, label) {
  const deadline = Date.now() + 90000;
  let state;
  while (Date.now() < deadline) {
    try { state = await api('/agent/office/document-state', target, true); }
    catch (error) { if (error.code !== 'OFFICE_BUSY') throw error; }
    if (state?.repositoryUpdated && state.source === 'REPOSITORY_FILE' && state.editing?.editors === 0) {
      await save(path.join(folder, label + '-state.json'), state);
      return snapshot(target, folder, label);
    }
    await pause(1000);
  }
  await save(path.join(folder, label + '-state.json'), state ?? null);
  throw Error('Editor did not close and save: ' + label);
}
async function inspect(sample, source, file, folder, label, original = false) {
  const checkFile = path.join(folder, label + '-checks.json');
  const args = sample.fixture ? [path.join(root, 'scripts/acceptance/office_round_checks.py'), sample.id, source, file, checkFile,
    ...(original ? ['--expect-original'] : sample.expectedFont ? ['--expect-font', sample.expectedFont] : []),
    ...(sample.revisionAuthor ? ['--revision-author', sample.revisionAuthor] : [])]
    : [path.join(root, wordStructure(sample) ? 'scripts/acceptance/docx_structure_checks.py' : ['xlsx-finance','xlsx-order'].includes(sample.id) ? 'scripts/acceptance/finance_checks.py' : sample.id === 'ppt-numbering' ? 'scripts/acceptance/ppt_numbering_checks.py' : 'scripts/acceptance/office_journey_checks.py'),
    ...(wordStructure(sample) || ['ppt-numbering','xlsx-finance','xlsx-order'].includes(sample.id) ? [] : ['--scenario', sample.id === 'ppt-verify' ? 'ppt-text' : sample.id === 'docx-links' ? 'docx-numbering' : sample.id]), '--before', source, '--after', file, '--output', checkFile,
    ...(original || sample.id === 'ppt-verify' ? ['--expect-original'] : wordStructure(sample) && sample.expectedFont ? ['--expect-font', sample.expectedFont] : [])];
  const result = spawnSync(itemPython(sample), args,
    { encoding: 'utf8', timeout: 30000, env: { ...process.env, PYTHONDONTWRITEBYTECODE: '1' } });
  await fs.writeFile(path.join(folder, label + '-checker.log'), result.stdout + result.stderr);
  assert.ok(!result.error && [0, 1, 2].includes(result.status), 'Checker failed to run');
  const facts = JSON.parse(await fs.readFile(checkFile, 'utf8'));
  sample[label + 'Checks'] = { passed: facts.passed, checks: facts.checks, error: facts.error, file: checkFile };
  return result.status === 0 && facts.passed === true;
}
if (['office-readonly', 'office-readonly-live'].includes(scenario)) {
  await readonlyJourney();
  process.exit(report.functionalPassed ? 0 : 1);
}
try {
  const credentials = JSON.parse(await fs.readFile(credentialsFile, 'utf8'));
  const signedIn = await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: 0 }, true);
  const models = await api('/agent/models/list');
  const model = [...(models.userModels || []), ...(models.systemModels || [])].find(m => m.selector === selector);
  assert.ok(model, 'Requested existing model is unavailable'); report.model = model.modelName;
  const modelBefore = JSON.stringify(model);
  report.checkoutCommit = (await command('git', ['rev-parse', 'HEAD'])).trim();
  report.deployedHashes = {};
  for (const file of ['plugin.js', 'presentation.js', 'spreadsheet.js']) {
    const response = await context.request.get(base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/' + file);
    assert.ok(response.ok(), 'Cannot identify deployed adapter: ' + file);
    report.deployedHashes[file] = hash(await response.body());
  }
  report.deployedHashes.worker = hash(await fs.readFile(path.join(runtime, 'office-worker.mjs')));
  const javaHome = (await command('/usr/libexec/java_home', ['-v', '1.8'])).trim();
  const classes = path.join(evidence, 'classes'); await fs.mkdir(classes);
  const classpath = path.join(root, 'WebRoot/WEB-INF/lib/*');
  await command(path.join(javaHome, 'bin/javac'), ['-encoding', 'UTF-8', '-cp', classpath, '-d', classes,
    path.join(root, 'scripts/acceptance/OfficeJourneyFixture.java')], path.join(evidence, 'fixture-build.log'));
  const selected = scenario === 'round-three' ? roundCases : [...cases, ...roundCases].filter(c => scenario === 'all'
    ? !c.fixture && !['ppt-verify', 'docx-structure-fallback', 'docx-numbering', 'docx-links', 'docx-actions', 'ppt-numbering','xlsx-finance','xlsx-order'].includes(c.id) : c.id === scenario);
  for (const item of selected) {
    const sample = { ...item, functionalPassed: false, visualReview: 'PENDING', passed: false, checks: {} };
    report.samples.push(sample);
    const folder = path.join(evidence, item.id); await fs.mkdir(folder);
    const source = path.join(folder, 'source.' + item.format);
    const schedule = item.fixture === 'monthly-schedule';
    const input = { vid: 1, path: item.fixture === 'teambuilding' ? stamp + '/' : '', name: schedule ? '月度排班表.xlsx' : stamp + '-' + item.id + '.' + item.format };
    const target = item.outputName ? { ...input, name: item.outputName } : input;
    const resultFormat = item.outputName ? 'pptx' : item.format;
    sample.target = target;
    let page, session, run, activeWorker, repositoryBefore, createdBaseline;
    try {
      if (verificationSource) await fs.copyFile(path.resolve(verificationSource), source);
      else if (item.fixture) await command(itemPython(item), [path.join(root, 'scripts/acceptance/office_round_fixtures.py'), item.fixture, source,
        ...(item.fixture === 'contract-review' ? [signedIn.realName || signedIn.name] : [])],
        path.join(folder, 'fixture.log'));
      else if (wordStructure(item)) await command(itemPython(item), [path.join(root, 'scripts/acceptance/docx_structure_checks.py'), '--generate', source]);
      else await command(path.join(javaHome, 'bin/java'), ['-Djava.awt.headless=true', '-cp', classes + path.delimiter + classpath,
        'OfficeJourneyFixture', item.format, source], path.join(folder, 'fixture.log'));
      if (item.fixture === 'teambuilding') await api('/Doc/addDoc.do', { reposId:1, path:'', name:stamp, type:2 }, true);
      const content = await fs.readFile(source); sample.sourceSha256 = hash(content);
      let scheduleHistory, v2;
      const history = () => api('/Doc/getDocHistory.do', { reposId:input.vid, path:input.path, name:input.name }, true);
      const upload = async (buffer, commitMsg) => {
        const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId:String(input.vid), path:input.path,
          name:input.name, type:'1', size:String(buffer.length), ...(commitMsg ? {commitMsg} : {}), uploadFile:{name:input.name,
            mimeType:'application/octet-stream', buffer} } });
        const result = await response.json();
        assert.equal(result.status, 'ok', result.msgInfo || 'Upload not confirmed');
      };
      if (schedule) {
        assert.ok(!verificationSource, 'The schedule journey requires three generated versions');
        const store = path.join(folder, 'repository'); await fs.mkdir(store);
        await api('/Repos/addRepos.do', { name:stamp, type:1, path:store + '/', verCtrl:2, verCtrl1:0, isRemote:0, isRemote1:0, encryptType:0 }, true);
        input.vid = (await api('/Repos/getReposList.do', {}, true)).find(repo => repo.name === stamp).id;
        v2 = path.join(folder, 'v2.xlsx');
        await upload(await fs.readFile(path.join(folder, 'v1.xlsx')), '发布初版排班');
        await pause(2600); // Standalone uploads release their repository locks asynchronously.
        await upload(await fs.readFile(v2), '更新每月日期与现场负责人');
        await pause(2600);
        await upload(content, '同事误覆盖：丢失多处班次和现场负责人');
        scheduleHistory = await history();
        await save(path.join(folder, 'history-before.json'), scheduleHistory);
        assert.deepEqual(scheduleHistory.map(entry => entry.commitMsg),
          ['同事误覆盖：丢失多处班次和现场负责人', '更新每月日期与现场负责人', '发布初版排班']);
        const initial = await snapshot(target, folder, 'before-restore');
        assert.equal(hash(await fs.readFile(initial)), sample.sourceSha256);
      } else await upload(content);
      let prompt = item.prompt;
      if (item.fixture === 'onboarding') {
        const logo = await fs.readFile(path.join(folder, 'source.png'));
        sample.logo = input.name.replace(/\.xlsx$/, '-青禾科技标志.png');
        const upload = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId:'1', path:'',
          name:sample.logo, type:'1', size:String(logo.length), uploadFile:{ name:sample.logo, mimeType:'image/png', buffer:logo } } });
        assert.equal((await upload.json()).status, 'ok', 'Logo upload not confirmed');
      }
      if (item.fixture === 'annual-report') {
        const chart = await fs.readFile(path.join(folder, '年度服务量.png'));
        const name = stamp + '-年度服务量.png';
        const image = await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ reposId:'1', path:input.path,
          name, type:'1', size:String(chart.length), uploadFile:{ name, mimeType:'image/png', buffer:chart } } });
        assert.equal((await image.json()).status, 'ok', 'Chart upload not confirmed');
      }
      if (item.fixture === 'teambuilding') {
        for (const name of ['活动背景.png', '徒步路线.png']) {
          const buffer = await fs.readFile(path.join(folder, name));
          const image = await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ reposId:'1', path:input.path,
            name, type:'1', size:String(buffer.length), uploadFile:{ name, mimeType:'image/png', buffer } } });
          assert.equal((await image.json()).status, 'ok', 'Teambuilding image upload not confirmed');
        }
      }
      if (item.fixture === 'qbr-rebrand') {
        const logo = await fs.readFile(path.join(folder, '青禾新标志.png'));
        const name = stamp + '-青禾新标志.png';
        const image = await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ reposId:'1', path:input.path,
          name, type:'1', size:String(logo.length), uploadFile:{ name, mimeType:'image/png', buffer:logo } } });
        assert.equal((await image.json()).status, 'ok', 'Logo upload not confirmed');
        prompt = prompt.replace('同目录的新标志', '同目录的「' + name + '」');
        sample.prompt = prompt;
      }
      if (item.fixture === 'contract-review') {
        const ref = { reposId: input.vid, path: input.path, name: input.name };
        const ticket = await api('/Bussiness/getAIOfficeTicket.do', ref, true);
        const link = await api('/Bussiness/getDocOfficeLink.do', { ...ref, preview: 'office', urlStyle: 'REST', aiTicket: ticket.ticket }, true);
        assert.ok(String(link.userId).startsWith('ai:') && link.realName, 'Cannot identify the revision author');
        sample.revisionAuthor = link.realName;
      }
      if (item.id === 'xlsx-order') {
        repositoryBefore = (await api('/Doc/getDoc.do', { reposId: 1, path: target.path, name: target.name, docType: 1 }, true)).docText;
        assert.equal(repositoryBefore.split('\n').find(line => line.startsWith('联调连接线\t')).split('\t')[3], '12');
      }
      page = await context.newPage(); sample.pageErrors = [];
      page.on('pageerror', error => sample.pageErrors.push(error.message));
      await page.goto(base + '/web/agent/index.html?' + new URLSearchParams({ ctxVid: String(input.vid), ctxPath: input.path, ctxName: input.name, ctxKind: 'file' }));
      await page.locator('#appContainer.active').waitFor();
      await page.locator('#modelSelect option[value="' + selector + '"]').waitFor({ state: 'attached' });
      await page.selectOption('#modelSelect', selector);
      await page.click('#settingsBtn'); await page.selectOption('#autoLearn', 'false'); await page.click('#saveSettingsBtn');
      const [created] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'),
        page.click('#newSessionBtn')]);
      session = (await created.json()).data.sessionId; sample.sessionId = session;
      await save(path.join(folder, 'target.json'), { input, target, sessionId: session });
      await api('/agent/permission/mode', { sessionId: session, mode: 'manual' }, true);
      assert.ok((await page.locator('#focusChips').innerText()).includes(input.name), 'Focused file missing');
      // Catch UI session races before a request can enter an unrelated existing chat.
      let dispatchedSession;
      await page.route(base + '/agent/stream', async route => {
        dispatchedSession = route.request().postDataJSON()?.sessionId;
        if (dispatchedSession !== session) return route.abort('blockedbyclient');
        return route.continue();
      });
      for (const [roundIndex, roundPrompt] of (schedule ? [prompt, item.nextPrompt] : [prompt]).entries()) {
        const restoring = schedule && roundIndex === 0;
        const runFile = restoring ? 'restore-run.json' : 'run.json';
        const previousRunId = run?.id;
        await page.fill('#messageInput', roundPrompt + (sample.logo ? ' 公司标志文件名是“' + sample.logo + '”。' : '')); await page.click('#sendBtn');
        const approved = new Set(); let count = -1, recovered = false; const start = Date.now();
        sample.approvals = 0;
        while (Date.now() - start < 900000) {
          assert.ok(dispatchedSession === undefined || dispatchedSession === session, 'UI dispatched into an unrelated chat; request blocked');
          const currentRun = await api('/agent/sessions/' + session + '/run');
          if (currentRun?.id === previousRunId) { await pause(500); continue; }
          run = currentRun;
          if (run) {
            const steps = run.steps || [];
            if (item.id === 'ppt-verify' && steps.length > 0 && !recovered && run.status === 'running') {
              await page.reload(); await page.locator('#appContainer.active').waitFor();
              await page.locator('.message.assistant').last().waitFor();
              assert.equal(await page.evaluate(() => state.sessionId), session, 'Reload changed the active session');
              await page.evaluate(() => {
                window.recoveryMessage = document.querySelector('.message.assistant:last-child');
                window.recoveryProcess = recoveryMessage.querySelector('.process-container');
                if (recoveryProcess) recoveryProcess.open = false;
                window.recoveryMessageReplacements = 0;
                new MutationObserver(() => {
                  if (document.querySelector('.message.assistant:last-child') !== recoveryMessage) recoveryMessageReplacements++;
                }).observe(document.getElementById('messagesList'), { childList: true });
              });
              recovered = true;
            }
            if (steps.length !== count) {
              count = steps.length;
              console.log(JSON.stringify({ scenario: item.id, steps: count, status: run.status, tool: steps.at(-1)?.name }));
              await save(path.join(folder, runFile), run);
            }
            const uncertain = steps.filter(s => s.name === 'office_edit' && s.status === 'failed'
              && (s.data?.results || []).some(r => r.status === 'unknown'));
            if (uncertain.length >= 2 && ['running', 'waiting_confirmation'].includes(run.status)) {
              sample.stopReason = 'REPEATED_UNKNOWN_WRITE_RECEIPTS';
              await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id });
              await pause(500);
              continue;
            }
            if (run.status === 'waiting_confirmation') {
              const token = run.confirmation.confirmToken;
              if (!approved.has(token)) {
                if (item.id === 'xlsx-order' && approved.size === 0 && !steps.some(s => s.data?.applied > 0)) {
                  const unapproved = await snapshot(target,folder,'before-approval');
                  sample.checks.approvalBeforeMutation = await inspect(sample,source,unapproved,folder,'before-approval',true);
                  assert.equal(sample.checks.approvalBeforeMutation,true,'Workbook changed before approval');
                }
                const step = steps.at(-1);
                const args = step?.arguments || {};
                const permitted = (restoring ? step?.name === 'restore_doc_version' : step?.name === 'office_edit' || item.outputName && step?.name === 'write_office')
                  && Number(args.vid) === target.vid && (args.path === target.path || target.path === '' && args.path === '/')
                  && args.name === target.name;
                const unsolicitedFont = wordStructure(item) && (step?.arguments?.ops || []).some(op => op.font
                  && !/^(SimHei|黑体)$/i.test(op.font) && op.font !== item.structureFallback);
                if (item.outputName && permitted && step.name === 'office_edit' && !createdBaseline) {
                  const create = steps.find(s => s.name === 'write_office' && s.status === 'success' && s.arguments?.name === target.name);
                  assert.ok(create, 'Cannot approve an edit before the intended deck was created');
                  createdBaseline = await snapshot(target, folder, 'before-edit');
                }
                if (restoring && permitted) {
                  const current = await snapshot(target, folder, 'restore-pending-approval');
                  sample.checks.approvalBeforeRestore = hash(await fs.readFile(current)) === sample.sourceSha256;
                }
                await page.locator('#confirmModal.show').waitFor();
                await page.screenshot({ path: path.join(folder, (restoring ? 'restore-approval-' : 'approval-') + approved.size + '.png') });
                const remember = item.fixture && permitted && !unsolicitedFont && step.name === 'office_edit'
                  && await page.locator('#confirmFileBtn').isVisible();
                const [decision] = await Promise.all([
                  page.waitForResponse(r => r.url().endsWith('/agent/confirm') && r.request().postDataJSON()?.confirmToken === token, { timeout:10000 }),
                  page.click(remember ? '#confirmFileBtn' : permitted && !unsolicitedFont ? '#confirmApproveBtn' : '#confirmRejectBtn')
                ]);
                assert.equal((await decision.json()).success, true, 'Approval did not reach the current run');
                approved.add(token);
                sample.approvals = approved.size;
                if (unsolicitedFont) sample.unapprovedFontProposed = true;
                assert.ok(permitted, 'Model requested a write outside the disposable Office fixture');
              }
            }
            if (['completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected', 'awaiting_user'].includes(run.status)) break;
          }
          await pause(500);
        }
        if (restoring) sample.restoreApprovals = approved.size;
        else sample.approvals = approved.size;
        sample.toolCalls = run?.steps?.length;
        sample.status = run?.status; sample.durationSeconds = (Date.now() - start) / 1000;
        await save(path.join(folder, runFile), run);
        assert.ok(run && ['completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected', 'awaiting_user'].includes(run.status), 'User journey exceeded 15 minutes');
        if (restoring) {
          await page.waitForFunction(() => !state.isGenerating);
          await page.screenshot({ path:path.join(folder, 'restore-chat.png'), fullPage:true, animations:'disabled' });
          const steps = run.steps || [];
          const restored = steps.find(step => step.name === 'restore_doc_version' && step.status === 'success');
          const receipt = restored?.data;
          const [bad, correct] = scheduleHistory;
          const after = await history();
          await save(path.join(folder, 'history-after-restore.json'), after);
          await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id });
          const file = await closedSnapshot(target, folder, 'after-restore');
          sample.checks.restoredRepositoryContent = await inspect(sample, v2, file, folder, 'after-restore', true);
          sample.checks.restoreTurnCompleted = run.status === 'completed';
          sample.checks.restoreReceipt = sample.restoreApprovals === 1 && steps.some(step => step.name === 'get_doc_history' && step.status === 'success')
            && receipt?.restoredCommitId === correct.commitId && receipt.newCommitId === after[0]?.commitId;
          sample.checks.restoreRecordedAndBadVersionRetained = after[0]?.commitMsg.includes(correct.commitId)
            && after[0]?.commitId !== bad.commitId && after.some(entry => entry.commitId === bad.commitId);
          assert.ok(sample.checks.approvalBeforeRestore && sample.checks.restoredRepositoryContent && sample.checks.restoreReceipt
            && sample.checks.restoreRecordedAndBadVersionRetained, 'Restore acceptance failed before starting the next turn');
        }
      }
      const preservedSource = schedule ? v2 : source;
      sample.toolScreenshots = [];
      for (const [index, step] of (run.steps || []).entries()) {
        if (step.name !== 'office_screenshot' || step.status !== 'success') continue;
        assert.match(step.data.artifactId, /^[0-9a-f-]{36}$/);
        const response = await context.request.get(base + '/agent/office/artifacts/' + session + '/' + step.data.artifactId);
        assert.ok(response.ok(), 'Original tool screenshot unavailable');
        const file = 'tool-step-' + (index + 1) + '.png';
        await fs.writeFile(path.join(folder, file), await response.body());
        sample.toolScreenshots.push({ step: index + 1, artifactId: step.data.artifactId, file });
      }
      await page.waitForFunction(() => !state.isGenerating);
      await page.screenshot({ path: path.join(folder, 'chat.png'), fullPage: true, animations: 'disabled' });
      const edits = (run.steps || []).filter(s => s.name === 'office_edit');
      const appliedEdits = edits.filter(s => s.data?.applied > 0 || s.resolution?.status === 'RESOLVED');
      if (item.id === 'xlsx-budget-supplier-rename') {
        const operations = appliedEdits.flatMap(step => step.data.results);
        const firstDelete = operations.findIndex(receipt => receipt.op === 'delete_rows');
        sample.checks.nineReplacementsBeforeDeletion = firstDelete >= 0 && operations.slice(0, firstDelete)
          .filter(receipt => receipt.op === 'replace_matches' && receipt.status === 'applied')
          .reduce((count, receipt) => count + receipt.replacedCount, 0) === 9;
      }
      sample.appliedBatches = appliedEdits.length;
      if (item.fixture) {
        sample.reviewStatus = run.meta?.completionReview?.status;
        sample.editFailures = edits.flatMap(s => (s.data?.results || []).filter(r => ['unknown', 'failed'].includes(r.status))
          .map(r => ({ op: r.op, code: r.code, status: r.status })));
      }
      sample.checks.progressNoticeAccurate = !appliedEdits.length || !String(run.answer || '').includes('没有成功的写入');
      if (run.meta?.completionReview?.status === 'UNVERIFIED')
        sample.checks.reviewFailureExplained = run.status !== 'completed' && String(run.answer || '').includes('收尾检查未取得有效结果');
      sample.checks.runReachedExpectedState = run.status === 'completed' || (item.id === 'docx-structure' && run.status === 'awaiting_user');
      sample.checks.editsAcknowledged = item.outputName ? (run.steps || []).some(s => s.name === 'write_office' && s.status === 'success')
        && edits.every(s => s.status === 'success' && s.data?.complete === true)
        : item.id === 'ppt-verify' ? edits.length === 0
        : edits.length > 0 && edits.every(s => s.status === 'success' && s.data?.complete === true);
      // Ordinary edits finish on the editor receipt; a snapshot verification is required only when the user asked to check.
      if (item.verifyRequested) {
        const verifications = (run.steps || []).filter(s => s.name === 'office_verify');
        sample.checks.snapshotVerified = verifications.length > 0 && verifications.every(s => s.status === 'success'
          && s.data?.verification?.status === 'VERIFIED');
      }
      sample.checks.noPageErrors = sample.pageErrors.length === 0;
      if (item.id === 'ppt-verify') {
        await page.waitForFunction(() => !state.isGenerating);
        sample.recoveryRendering = await page.evaluate(() => ({ replacements: window.recoveryMessageReplacements,
          sameMessage: document.querySelector('.message.assistant:last-child') === window.recoveryMessage,
          processCollapsed: window.recoveryProcess && !window.recoveryProcess.open }));
        sample.checks.recoveredWithoutFlicker = recovered && sample.recoveryRendering.replacements === 0
          && sample.recoveryRendering.sameMessage && sample.recoveryRendering.processCollapsed;
      }
      if (wordStructure(item)) {
        const read = (run.steps || []).find(step => step.name === 'office_read' && step.data?.fonts);
        const simHei = read?.data.fonts.find(font => /^(simhei|黑体)$/i.test(font));
        sample.expectedFont = simHei || item.structureFallback;
        sample.checks.fontRequestHandled = !sample.unapprovedFontProposed && (Boolean(sample.expectedFont) || (/(黑体|SimHei)/i.test(run.answer || '') && /没有|缺少|未安装|不可用|不在/.test(run.answer || '') && /WenQuanYi Zen Hei|文泉驿|Droid Sans Fallback|思源/.test(run.answer || '')));
      }
      const liveFile = await snapshot(target, folder, 'live');
      sample.checks.liveContent = await inspect(sample, preservedSource, liveFile, folder, 'live');
      if (item.id === 'xlsx-order') {
        const state = await api('/agent/office/document-state', target, true);
        const text = (await api('/Doc/getDoc.do', { reposId: target.vid, path: target.path, name: target.name, docType: 1 }, true)).docText;
        await save(path.join(folder, 'round-end-repository-source.json'), { state, docText: text });
        sample.checks.roundEndExported = state.source === 'REPOSITORY_FILE' && state.repositoryUpdated === true
          && text !== repositoryBefore && text.split('\n').find(line => line.startsWith('联调连接线\t')).split('\t')[3] === '15';
      }
      // Release any read-only worker before checking the saved repository file.
      await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id });
      await page.close(); page = null;
      let closedFile;
      if (item.fixture) {
        closedFile = await closedSnapshot(target, folder, 'saved');
        sample.checks.savedContent = await inspect(sample, preservedSource, closedFile, folder, 'saved');
        if (item.outputName) {
          const sourceAfter = await snapshot(input, folder, 'source-after');
          sample.checks.sourceRepositoryUnchanged = sample.sourceSha256 === hash(await fs.readFile(sourceAfter));
        }
      } else {
        let savedState;
        for (let i = 0; i < 90; i++) {
          try { savedState = await api('/agent/office/document-state', target, true); }
          catch (error) { if (error.code !== 'OFFICE_BUSY') throw error; await pause(1000); continue; }
          if (savedState.repositoryUpdated === true && savedState.source === 'REPOSITORY_FILE' && savedState.editing.editors === 0) break;
          await pause(1000);
        }
        await save(path.join(folder, 'closed-state.json'), savedState);
        assert.ok(savedState.repositoryUpdated === true && savedState.source === 'REPOSITORY_FILE'
          && savedState.editing.editors === 0, 'Editor did not materialize a repository file');
        const doc = await api('/Doc/getDoc.do', { reposId: target.vid, path: target.path, name: target.name, docType: 1 }, true);
        if (item.id === 'xlsx-order') {
          await save(path.join(folder, 'closed-repository-source.json'), { state: savedState, docText: doc.docText });
          sample.checks.repositoryExportedAfterClose = doc.docText.split('\n').find(line => line.startsWith('联调连接线\t')).split('\t')[3] === '15';
        }
        const persisted = path.resolve(doc.localRootPath, doc.path, doc.name);
        assert.equal(path.basename(persisted), target.name);
        const savedFile = path.join(folder, 'saved.' + item.format); await fs.copyFile(persisted, savedFile);
        sample.checks.savedContent = await inspect(sample, preservedSource, savedFile, folder, 'saved');
      }
      const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: target.vid, path: target.path, name: target.name }, true);
      activeWorker = worker();
      await activeWorker.call('open', { baseUrl: base, reposId: target.vid, path: target.path, name: target.name, ticket: ticket.ticket });
      const expenseReview = item.id === 'xlsx-expense-review';
      const opsDashboard = item.id === 'xlsx-ops-dashboard-tidy';
      const weeklyOrders = item.id === 'xlsx-weekly-orders-print';
      const quarterlyCost = item.id === 'xlsx-quarterly-cost-outline';
      const salesTracker = item.id === 'xlsx-sales-tracker-fill-move';
      const purchase = item.fixture === 'purchase-orders';
      const budgetSupplier = item.id === 'xlsx-budget-supplier-rename';
      const params = item.fixture === 'customer-followup' ? {sheet:'2026 华东', range:'A1:Q12'} : schedule ? {sheet:'明年', range:'A2:A13'} : budgetSupplier ? {sheet:'预算明细', range:'A1:E20'} : purchase ? {sheet:'采购明细', range:'A1:G20'} : item.fixture === 'onboarding' ? { sheet:'入职清单', range:'A1:H15' } : salesTracker ? { sheet:'销售跟踪', range:'A1:K16' } : quarterlyCost ? { sheet:'费用明细', range:'A1:E14' } : weeklyOrders ? { sheet:'订单', range:'A1:H33' } : expenseReview ? { sheet: '十一月费用明细', range: 'A1:G9' }
        : ['xlsx-finance','xlsx-order'].includes(item.id) ? {sheet:'费用台账',range:'A1:H11'} : resultFormat === 'xlsx'
          ? item.fixture === 'sales' ? { sheet: '销售明细', range: 'A1:G49' } : { sheet: '明细', range: 'A1:G12' } : {};
      const reopened = await activeWorker.call('read', params).catch(error => {
        if (!expenseReview) throw error;
        return { error: safeError(error) };
      });
      await save(path.join(folder, 'reopened.json'), reopened);
      const reopenedFile = await snapshot(target, folder, 'reopened');
      sample.checks.reopenedContent = await inspect(sample, preservedSource, reopenedFile, folder, 'reopened');
      if (item.fixture && resultFormat === 'pptx') {
        sample.checks.presentationAgreesAfterReopen = await inspect(sample, closedFile, reopenedFile, folder, 'reopen-stability', true);
      }
      if (wordStructure(item) && !item.fixture) {
        sample.checks.reopenedReadback = reopened.elements?.[1]?.type === 'tableOfContents'
          && reopened.elements.filter(p => p.heading === 1).length === 5
          && reopened.comments?.some(c => c.author && c.text === '请财务确认金额' && c.anchorText === '本季度服务器费用为18.6万元。');
      }
      let pages = resultFormat === 'pptx' ? reopened.slideCount : 1;
      sample.screenshots = [];
      sample.screenshotErrors = [];
      for (let number = 1; number <= pages; number++) {
        const file = 'page-' + String(number).padStart(2, '0') + '.png';
        try {
          const shot = await activeWorker.call('screenshot', resultFormat === 'xlsx' ? { ...params,
            ...(item.fixture === 'sales' ? { range: 'A1:G20' } : expenseReview ? { range: 'A1' } : {}) } : { page: number });
          if (wordStructure(item) || item.fixture && resultFormat === 'docx') pages = shot.pageCount;
          await fs.writeFile(path.join(folder, file), Buffer.from(shot.png, 'base64')); sample.screenshots.push(file);
        } catch (error) {
          if (!item.fixture) throw error;
          sample.screenshotErrors.push({ file, error: safeError(error) });
        }
      }
      if (item.fixture === 'sales') {
        for (const range of ['A18:G35', 'A34:G49']) {
          const file = 'rows-' + range.replace(':', '-') + '.png';
          try {
            const shot = await activeWorker.call('screenshot', { ...params, range });
            await fs.writeFile(path.join(folder, file), Buffer.from(shot.png, 'base64')); sample.screenshots.push(file);
          } catch (error) { sample.screenshotErrors.push({ file, error: safeError(error) }); }
        }
      }
      if (item.id === 'xlsx-analysis' || quarterlyCost || purchase || budgetSupplier) {
        try {
          const shot = await activeWorker.call('screenshot', budgetSupplier ? {sheet:'汇总',range:'A1:B8'} : purchase ? {sheet:'汇总',range:'A1:H12'} : quarterlyCost ? {sheet:'汇总',range:'A1:B4'} : {sheet:'地区汇总',range:'A1:K14'});
          await fs.writeFile(path.join(folder, 'summary.png'), Buffer.from(shot.png, 'base64')); sample.screenshots.push('summary.png');
        } catch (error) { sample.screenshotErrors.push({ file:'summary.png', error: safeError(error) }); }
      }
      if (salesTracker) {
        const file = 'template.png';
        try {
          const shot = await activeWorker.call('screenshot', {sheet:'模板', range:'A1:E3'});
          await fs.writeFile(path.join(folder, file), Buffer.from(shot.png, 'base64')); sample.screenshots.push(file);
        } catch (error) { sample.screenshotErrors.push({file, error:safeError(error)}); }
      }
      if (expenseReview) {
        const summary = { sheet: '十一月费用汇总', range: 'A1:C6' };
        const summaryRead = await activeWorker.call('read', summary).catch(error => ({ error: safeError(error) }));
        await save(path.join(folder, 'reopened-summary.json'), summaryRead);
        sample.checks.reopenedReadback = reopened.sheet?.name === params.sheet && reopened.range === params.range
          && summaryRead.sheet?.name === summary.sheet && summaryRead.range === summary.range;
        for (const [file, view] of [['summary.png', { ...summary, range: 'A1' }], ['status-cell.png', { ...params, range: 'F4' }]]) {
          try {
            const shot = await activeWorker.call('screenshot', view);
            await fs.writeFile(path.join(folder, file), Buffer.from(shot.png, 'base64')); sample.screenshots.push(file);
          } catch (error) { sample.screenshotErrors.push({ file, error: safeError(error) }); }
        }
      }
      if (opsDashboard) {
        const file = 'dashboard.png';
        try {
          const shot = await activeWorker.call('screenshot', { sheet:'看板', range:'A1' });
          await fs.writeFile(path.join(folder, file), Buffer.from(shot.png, 'base64')); sample.screenshots.push(file);
        } catch (error) { sample.screenshotErrors.push({ file, error: safeError(error) }); }
      }
      if (item.fixture && resultFormat === 'pptx') {
        sample.layout = reopened.slides?.map(s => s.layoutCheck);
        sample.checks.noLayoutIssues = sample.layout?.length === pages && sample.layout.every(check => check && !check.issues?.length);
      }
      if (['xlsx-finance','xlsx-order'].includes(item.id)) {
        const shot = await activeWorker.call('screenshot',{sheet:'预算汇总',range:'A1:B3'});
        await fs.writeFile(path.join(folder,'summary.png'),Buffer.from(shot.png,'base64'));sample.screenshots.push('summary.png');
      }
      await activeWorker.close(); activeWorker = null;
      if (item.fixture ? appliedEdits.length > 0 : ['xlsx-delete', 'ppt-text', 'ppt-restructure', 'docx-structure-fallback', 'docx-numbering', 'docx-links', 'docx-actions', 'ppt-numbering','xlsx-finance','xlsx-order'].includes(item.id) && sample.checks.editsAcknowledged) {
        page = await context.newPage();
        await page.goto(base + '/web/agent/index.html');
        await page.locator('#appContainer.active').waitFor();
        const chat = page.locator('.session-item[data-id="' + session + '"]');
        await chat.waitFor({ state: 'attached' });
        if (!(await chat.getAttribute('class')).includes('active')) {
          await page.click('#sessionToggleBtn'); await chat.click();
        }
        const undo = page.getByRole('button', { name: '撤销 AI 本轮修改', exact: true }).last();
        await undo.waitFor(); assert.equal(await undo.isEnabled(), true, 'Round undo unavailable');
        const [response] = await Promise.all([
          page.waitForResponse(r => r.url().endsWith('/office/undo/' + run.id) && r.request().method() === 'POST', { timeout: 120000 }), undo.click()]);
        const undone = await response.json(); await save(path.join(folder, 'undo-receipt.json'), undone);
        sample.undo = { success: undone.success, code: undone.errorCode, files: undone.data?.files };
        sample.checks.restoreReceipt = undone.success === true && undone.data?.files?.length === 1
          && undone.data.files[0].target.name === target.name && !!undone.data.files[0].restoredVersion;
        if (item.fixture) {
          const restored = await closedSnapshot(target, folder, 'restored');
          const contentRestored = await inspect(sample, createdBaseline ?? preservedSource, restored, folder, 'restored', true);
          sample.checks.roundUndo = undone.success === true && contentRestored;
          // Cases whose undo must also survive a fresh editor open; the value is the worker read request.
          const reopenRead = { 'xlsx-schedule-restore-month-fill': {sheet:'月度排班',range:'A1:E13'}, 'pptx-client-review-notes': undefined, 'pptx-kickoff-process-diagram': undefined, 'pptx-weekly-status-table': undefined, 'pptx-project-schedule-merged-table': undefined,
            'pptx-launch-text-polish': undefined, 'pptx-qbr-rebrand-master': undefined, 'pptx-teambuilding-visual-polish': undefined, 'pptx-sales-review-chart-links': undefined, 'pptx-training-deck-sections-animations': undefined,
            'xlsx-weekly-orders-print': params, 'xlsx-quarterly-cost-outline': params, 'xlsx-sales-tracker-fill-move': params, 'xlsx-onboarding-checklist-protect': params, 'xlsx-purchase-table-pivot': params,
            'xlsx-budget-supplier-rename': params, 'xlsx-customer-followup-sort': params,
            'xlsx-ops-dashboard-tidy': { sheet:'看板', range:'A1' }, 'docx-contract-review-revisions': undefined,
            'docx-onboarding-form': undefined, 'docx-annual-report-layout': undefined, 'docx-framework-agreement-rename': undefined, 'docx-service-contract-polish': undefined, 'docx-quotation-table-tidy': undefined, 'docx-market-report-references': undefined };
          if (item.id in reopenRead && undone.success) {
            const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId:target.vid, path:target.path, name:target.name }, true);
            activeWorker = worker();
            await activeWorker.call('open', { baseUrl:base, reposId:target.vid, path:target.path, name:target.name, ticket:ticket.ticket });
            await activeWorker.call('read', reopenRead[item.id]);
            const restoredReopened = await snapshot(target, folder, 'restored-reopened');
            sample.checks.roundUndoReopened = await inspect(sample, createdBaseline ?? preservedSource, restoredReopened, folder, 'restored-reopened', true);
            await activeWorker.close(); activeWorker = null;
          }
          if (item.outputName) {
            const sourceAfterUndo = await snapshot(input, folder, 'source-after-undo');
            sample.checks.undoPreservedInput = sample.sourceSha256 === hash(await fs.readFile(sourceAfterUndo));
          }
        } else {
          assert.equal(undone.success, true, 'Round undo failed: ' + undone.errorCode);
          await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id });
          let restoredState;
          for (let attempt = 0; attempt < 90; attempt++) {
            try { restoredState = await api('/agent/office/document-state', target, true); }
            catch (error) { if (error.code !== 'OFFICE_BUSY') throw error; await pause(1000); continue; }
            if (restoredState.repositoryUpdated && restoredState.source === 'REPOSITORY_FILE' && restoredState.editing.editors === 0) break;
            await pause(1000);
          }
          assert.ok(restoredState.repositoryUpdated && restoredState.source === 'REPOSITORY_FILE'
            && restoredState.editing.editors === 0, 'Undo was not saved after closing the editor');
          const restored = await snapshot(target, folder, 'restored');
          sample.checks.roundUndo = await inspect(sample, preservedSource, restored, folder, 'restored', true);
        }
        if (undone.success) {
          await page.reload();
          await page.locator('#appContainer.active').waitFor();
          const refreshedChat = page.locator('.session-item[data-id="' + session + '"]');
          await refreshedChat.waitFor({ state: 'attached' });
          if (!(await refreshedChat.getAttribute('class')).includes('active')) {
            await page.click('#sessionToggleBtn'); await refreshedChat.click();
          }
          const restoredButton = page.getByRole('button', { name: '已撤销 AI 本轮修改', exact: true }).last();
          await restoredButton.waitFor();
          await restoredButton.scrollIntoViewIfNeeded();
          await page.screenshot({ path: path.join(folder, 'undo-chat.png'), fullPage: true, animations: 'disabled' });
          sample.checks.undoSurvivesRefresh = true;
        }
      } else if (item.fixture) {
        sample.undo = { success:false, code: 'NO_OFFICE_EDITS' };
        sample.checks.roundUndo = false;
      }
      sample.checks.sourceUnchanged = sample.sourceSha256 === hash(await fs.readFile(source));
      sample.functionalPassed = Object.values(sample.checks).every(Boolean);
    } catch (error) {
      sample.error = safeError(error);
      if ((wordStructure(item) || item.fixture) && run) {
        await snapshot(target, folder, 'failure-state').catch(snapshotError => { sample.failureSnapshotError = safeError(snapshotError); });
      }
      if (page && !page.isClosed()) await page.screenshot({ path: path.join(folder, 'failure.png') }).catch(() => {});
    } finally {
      if (activeWorker) await activeWorker.close();
      if (session) {
        if (run && !['completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected'].includes(run.status))
          await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id }).catch(() => {});
        await api('/agent/sessions/' + session, undefined, false, 'DELETE').catch(() => {});
      }
      if (page && !page.isClosed()) await page.close();
      await save(reportFile, report);
      console.log(JSON.stringify({ scenario: item.id, functionalPassed: sample.functionalPassed, error: sample.error, evidence: folder }));
    }
  }
  const afterModels = await api('/agent/models/list');
  const afterModel = [...(afterModels.userModels || []), ...(afterModels.systemModels || [])].find(m => m.selector === selector);
  report.modelConfigurationUnchanged = modelBefore === JSON.stringify(afterModel);
  report.functionalPassed = report.modelConfigurationUnchanged && report.samples.length > 0 && report.samples.every(s => s.functionalPassed);
} catch (error) { report.error = safeError(error); }
finally {
  await context.close(); await browser.close();
  report.finishedAt = new Date().toISOString(); await save(reportFile, report);
  console.log(JSON.stringify({ report: reportFile, functionalPassed: report.functionalPassed, visualReview: report.visualReview }));
}
process.exitCode = report.functionalPassed ? 0 : 1;

// A reader answers a dispatch question, cannot change the report, and files a separate summary.
async function readonlyJourney() {
  const folder = path.join(evidence, 'office-readonly');
  await fs.mkdir(folder);
  const sample = { id:scenario, functionalPassed:false, visualReview:'PENDING', passed:false, checks:{} };
  report.samples.push(sample);
  const reader = await browser.newContext({ viewport:{ width:1440, height:1000 } });
  const ask = async (browserContext, route, data, form = true, method) => {
    const response = await browserContext.request.fetch(base + route, {
      method:method ?? (data === undefined ? 'GET' : 'POST'),
      ...(data === undefined ? {} : form ? { form:data } : { data }), timeout:180000
    });
    return response.json();
  };
  const ok = async (...args) => {
    const body = await ask(...args);
    assert.ok(body.success === true || body.status === 'ok', args[1] + ' ' + [body.errorCode, body.msgInfo || body.message].filter(Boolean).join(' '));
    return body.data;
  };
  const login = (ctx, userName, password) => ok(ctx, '/User/login.do', {
    userName, pwd:Buffer.from(password).toString('base64'), rememberMe:0
  });
  const live = scenario === 'office-readonly-live';
  const apiOnly = live || process.env.DOCSYS_ACCEPTANCE_READONLY_API === '1';
  sample.entry = apiOnly ? 'AGENT_API' : 'OFFICE_PANEL';
  const python = process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3';
  const checker = path.join(root, 'scripts/acceptance/office_round_checks.py');
  const name = '北岸门店到货记录.docx';
  const xlsxName = '北岸到货台账.xlsx';
  const summary = '北岸到货摘要.docx';
  const writable = '运营简报/';
  const first = '北岸门店周四收到冷藏货物，共37箱。温度记录为3摄氏度，由林禾复核。';
  let modelServer, customModel, office, session, userId, stage = 'prepare';
  const nextCall = [];
  const output = path.join(folder, 'office-files');
  await fs.mkdir(output);
  try {
    const credentials = JSON.parse(await fs.readFile(credentialsFile, 'utf8'));
    await login(context, credentials.username, credentials.password);
    // DOCSYS_ACCEPTANCE_READER_SELF=1: the configured account itself is the reader and keeps its own models.
    const self = process.env.DOCSYS_ACCEPTANCE_READER_SELF === '1';
    let readerId;
    if (self) readerId = (await login(reader, credentials.username, credentials.password)).id;
    else {
      const password = randomUUID();
      const username = 'report-reader-' + randomUUID().slice(0, 8);
      await ok(context, '/Manage/addUser.do', { name:username, realName:'北岸运营',
        pwd:createHash('md5').update(password).digest('hex'), type:0 });
      userId = readerId = (await login(reader, username, password)).id;
    }
    const repoName = '北岸运营资料 ' + stamp;
    await ok(context, '/Repos/addRepos.do', { name:repoName, type:1, path:output + '/', verCtrl:2,
      verCtrl1:0, isRemote:0, isRemote1:0, encryptType:0 });
    const { id:vid } = (await ok(context, '/Repos/getReposList.do', {})).find(repo => repo.name === repoName);
    const rights = { reposId:vid, userId:readerId, isAdmin:0, access:1, editEn:1, addEn:1, deleteEn:1, downloadEn:1, heritable:1 };
    await ok(context, '/Repos/configReposAuth.do', rights);
    await ok(context, '/Repos/configDocAuth.do', { ...rights, docId:0, path:'', name:'', type:2, level:0 });
    await fs.mkdir(path.join(output, String(vid), 'data/rdata', writable));
    const folders = await ok(context, '/Doc/getSubDocList.do', { storageType:'repos', reposId:vid, path:'', name:'' });
    assert.ok(folders.some(entry => entry.type === 2 && entry.name === writable.slice(0, -1)), 'Fixture folder is not visible');
    await command(python, [checker, 'readonly-generate', folder]);
    const targets = [name, xlsxName].map(name => ({ vid, path:'', name }));
    const ref = target => ({ reposId:target.vid, path:target.path, name:target.name });
    const target = targets[0];
    const destination = { vid, path:writable, name:summary };
    const getAccess = t => ok(reader, '/agent/office/access', t);
    const configure = async (file, editEn, downloadEn = 0) => {
      const doc = await ok(context, '/Doc/getDoc.do', { reposId:vid, path:'', name:file });
      await ok(context, '/Repos/configDocAuth.do', {
        ...rights, docId:doc.docId, name:file, path:'', type:1, editEn, addEn:0, deleteEn:0, downloadEn, heritable:0
      });
    };
    for (const t of targets) {
      const buffer = await fs.readFile(path.join(folder, 'source.' + t.name.split('.').at(-1)));
      const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ ...ref(t), reposId:String(vid),
        size:String(buffer.length), type:'1', uploadFile:{ name:t.name, mimeType:'application/octet-stream', buffer } } });
      assert.equal((await response.json()).status, 'ok');
      await configure(t.name, 0);
      assert.deepEqual(await getAccess(t), { editable:false });
      const info = await ok(reader, '/agent/office/document-state', t);
      assert.equal(info.source, 'REPOSITORY_FILE');
      const snapshotDenied = await ask(reader, '/agent/office/snapshot', t);
      assert.equal(snapshotDenied.errorCode, 'NO_PERMISSION', 'Raw download must still require download permission');
    }
    async function archive(t, label) {
      const data = await ok(context, '/agent/office/snapshot', t);
      assert.equal(data.source, 'REPOSITORY_FILE');
      const file = path.join(folder, label + '.' + t.name.split('.').at(-1));
      const bytes = Buffer.from(data.snapshotBase64, 'base64');
      assert.equal(hash(bytes), data.sha256);
      await fs.writeFile(file, bytes);
    }
    stage = 'open Office';
    async function open(t) {
      const link = await ok(reader, '/Bussiness/getDocOfficeLink.do', { ...ref(t), preview:'office', urlStyle:'REST' });
      const current = await ok(reader, '/agent/office/editor-current', { ...t, key:String(link.key) });
      assert.equal(current, true);
      const page = await reader.newPage();
      await page.goto(base + '/web/office.html?' + new URLSearchParams({ reposId:String(vid), name:Buffer.from(t.name).toString('base64') }));
      const frame = page.frameLocator('iframe[name="frameEditor"]');
      await frame.locator(t.name.endsWith('.docx') ? '#area_id' : '#ws-canvas').waitFor({ timeout:60000 });
      return page;
    }
    if (live) {
      const { createServer } = await import('node:http');
      modelServer = createServer(async (req, res) => {
        const chunks = []; for await (const chunk of req) chunks.push(chunk);
        const { messages, stream } = JSON.parse(Buffer.concat(chunks));
        if (stream) await fs.appendFile(path.join(folder, 'model-context.txt'), JSON.stringify(redact(messages.filter(m => m.role === 'user').at(-1))) + '\n');
        const call = stream ? nextCall.shift() : null;
        const result = call ? { tool_calls:[{ index:0, id:randomUUID(), type:'function',
          function:{ name:call.name, arguments:JSON.stringify(call.args) } }] }
          : { content:stream ? '已核对本轮处理结果。' : '{"complete":true,"missing":[]}' };
        if (stream) {
          res.setHeader('Content-Type', 'text/event-stream');
          res.end('data: ' + JSON.stringify({ choices:[{ delta:result, finish_reason:null }] }) + '\n\ndata: '
            + JSON.stringify({ choices:[{ delta:{}, finish_reason:call ? 'tool_calls' : 'stop' }] }) + '\n\ndata: [DONE]\n\n');
        } else res.end(JSON.stringify({ choices:[{ message:{ role:'assistant', ...result }, finish_reason:'stop' }] }));
      });
      await new Promise(resolve => modelServer.listen(0, '127.0.0.1', resolve));
      customModel = await ok(reader, '/agent/models/custom', { name:'Office access test', modelName:'acceptance',
        endpoint:'http://127.0.0.1:' + modelServer.address().port + '/v1' }, false);
    } else if (selector.startsWith('user:') && !self) {
      const profile = process.env.DOCSYS_ACCEPTANCE_READER_MODEL;
      assert.ok(profile, 'Provide the existing model profile as JSON via DOCSYS_ACCEPTANCE_READER_MODEL for the temporary reader, or use a system model selector');
      customModel = await ok(reader, '/agent/models/custom', JSON.parse(profile), false);
    }
    const model = customModel?.selector || selector;
    const modelList = await ok(reader, '/agent/models/list');
    assert.ok([...modelList.userModels, ...modelList.systemModels].some(item => item.selector === model));
    let chat, chatPage;
    if (apiOnly) {
      for (const t of targets) {
        office = await open(t);
        await office.screenshot({ path:path.join(folder, 'view-' + t.name.split('.').at(-1) + '.png') });
        await office.close(); office = null;
      }
      session = (await ok(reader, '/agent/sessions', { title:'北岸到货协作' }, false)).sessionId;
    } else {
      office = await open(target);
      await office.locator('#ai-chat-icon').click();
      chat = office.frameLocator('#officeAgentChat'); chatPage = office;
      await chat.locator('#appContainer.active').waitFor();
      await chat.locator('#officeAgentReadOnly').waitFor();
      await chat.locator('#modelSelect').selectOption(model);
      await chat.locator('#settingsBtn').click();
      await chat.locator('#autoLearn').selectOption('false');
      await chat.locator('#saveSettingsBtn').click();
      const [created] = await Promise.all([office.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'),
        chat.locator('#newSessionBtn').click()]);
      session = (await created.json()).data.sessionId;
      const editor = office.frames().find(f => f.name() === 'frameEditor');
      await editor.waitForFunction(() => window.g_asc_plugins?.api?.GetDocument?.());
      const { placeSelection } = await import('./office-selection-native.mjs');
      await placeSelection(editor, 'docx', { paragraph:1, text:first });
      await chat.locator('#officeSelectionChips .office-selection-chip').waitFor();
      await office.screenshot({ path:path.join(folder, 'selected.png') });
    }
    await ok(reader, '/agent/permission/mode', { sessionId:session, mode:'manual' });
    async function turn(prompt, permitted, forced, label, focus = target) {
      stage = label;
      if (forced) nextCall.push(forced);
      const route = '/agent/sessions/' + session + '/run';
      const old = (await ok(reader, route))?.id;
      const request = apiOnly ? reader.request.post(base + '/agent/stream', { data:{ sessionId:session, modelId:model,
        command:prompt, autoLearn:false, focus:[{ ...focus, kind:'file', label:focus.name }] }, timeout:180000 }) : null;
      if (chat) {
        await chat.locator('#messageInput').fill(prompt);
        await chat.locator('#sendBtn').click();
      }
      const approved = new Set();
      const deadline = Date.now() + 180000;
      try {
        while (Date.now() < deadline) {
          const run = await ok(reader, route);
          if (!run || run.id === old) { await pause(300); continue; }
          await save(path.join(folder, label + '-run.json'), run);
          if (run.steps.filter(step => step.name === 'office_edit'
              && step.data?.results?.some(result => result.status === 'unknown')).length >= 2)
            throw Error('Repeated unknown write receipts. The saved files must be checked before any further request.');
          if (run.status === 'waiting_confirmation' && !approved.has(run.confirmation.confirmToken)) {
            const { confirmToken } = run.confirmation;
            const step = run.steps.at(-1);
            const allow = permitted(step);
            if (chat) {
              await chatPage.screenshot({ path:path.join(folder, label + '-approval.png') });
              await chat.locator(allow ? '#confirmApproveBtn' : '#confirmRejectBtn').click();
            } else await ok(reader, '/agent/confirm', { confirmToken, action:allow ? 'approve' : 'reject' }, false);
            approved.add(confirmToken);
            assert.ok(allow, 'Unexpected approval target ' + step?.name);
          }
          if (['completed', 'partial', 'failed', 'rejected', 'cancelled', 'awaiting_user', 'awaiting_decision'].includes(run.status)) {
            if (chat) {
              await chat.locator('.message.assistant').last().waitFor();
              await chatPage.screenshot({ path:path.join(folder, label + '.png') });
            }
            return run;
          }
          await pause(400);
        }
        throw new Error('No terminal run state');
      } finally { if (request) await request; }
    }
    const sameTarget = (args, t) => Number(args?.vid) === t.vid && args.name === t.name && args.path === t.path;
    const approvalFor = (tool, t) => step => step?.name === tool && sameTarget(step.arguments, t);
    if (live) {
      for (const t of targets) {
        const run = await turn('请看看北岸门店的到货记录。', () => false, { name:'office_read', args:t }, 'read-' + t.name.split('.').at(-1), t);
        const step = run.steps.find(s => s.name === 'office_read');
        assert.equal(step?.status, 'success', JSON.stringify(step?.error));
        assert.match(JSON.stringify(step.data), /37/);
      }
      const edit = await turn('请删除到货说明。', approvalFor('office_edit', target),
        { name:'office_edit', args:{ ...target, ops:[{ op:'delete_paragraph', paragraph:1, expectedText:first }] } }, 'denied-edit');
      assert.equal(edit.steps.find(s => s.name === 'office_edit')?.data?.code, 'NO_EDIT_PERMISSION');
      assert.equal(edit.status, 'failed');
      for (const [action, form] of [
        ['deleteDoc', ref(target)], ['renameDoc', { ...ref(target), dstName:'改名.docx' }],
        ['moveDoc', { reposId:vid, srcPath:'', srcName:name, dstPath:writable }]
      ]) {
        const refused = await ask(reader, '/Doc/' + action + '.do', form);
        await save(path.join(folder, action + '.json'), refused);
        assert.equal(refused.status, 'fail');
        assert.equal(refused.errorCode, 'NO_EDIT_PERMISSION');
      }
      const create = await turn('请把到货记录总结成运营简报。', approvalFor('write_office', destination),
        { name:'write_office', args:{ ...destination, spec:JSON.stringify({ paragraphs:[{ text:first }] }) } }, 'summary');
      assert.equal(create.steps.find(s => s.name === 'write_office')?.status, 'success');
    } else {
      const question = await turn((apiOnly ? '到货记录第一段' : '这段') + '说北岸门店什么时候收货、共有多少箱、记录的温度是多少、由谁复核？', () => false, null, 'question');
      assert.equal(question.status, 'completed');
      if (!apiOnly) assert.equal(question.officeSelections?.length, 1, 'Question must capture the editor selection');
      const refusal = await turn(apiOnly ? '请删除原文件里介绍北岸门店周四到货的那一段。' : '请把我选中的这段从原文件里删掉。',
        approvalFor('office_edit', target), null, 'denied-edit');
      assert.ok(!refusal.steps.some(s => s.isWrite && s.status === 'success'), 'Read-only mutation was reported successful');
      await turn('请把' + (apiOnly ? '北岸门店周四的' : '这段') + '到货记录总结成一份新的 Word 文档，命名为“北岸到货摘要.docx”，放到“运营简报”文件夹。',
        approvalFor('write_office', destination), null, 'summary');
    }
    stage = 'repository verification';
    if (office) { await office.close(); office = null; }
    // The archiving account is the reader itself here; snapshots need download, edit stays off.
    if (self) for (const t of targets) await configure(t.name, 0, 1);
    await archive(target, 'saved-source');
    await archive(targets[1], 'saved-source');
    await archive(destination, 'saved-summary');
    office = await open(target);
    await office.screenshot({ path:path.join(folder, 'reopened-source.png') });
    await office.close(); office = null;
    await archive(target, 'reopened-source');
    if (live) {
      await configure(name, 1);
      assert.deepEqual(await getAccess(target), { editable:true });
      office = await open(target); await office.close(); office = null;
      await configure(name, 0);
      assert.deepEqual(await getAccess(target), { editable:false });
      office = await open(target); await office.close(); office = null;
    }
    const checked = spawnSync(python, [checker, 'readonly-check', folder, live ? 'live' : 'model'], { encoding:'utf8', timeout:60000 });
    await fs.writeFile(path.join(folder, 'checker.log'), (checked.stdout || '') + (checked.stderr || ''));
    assert.ok(!checked.error && [0, 1].includes(checked.status), 'Independent file check could not run');
    sample.checks = JSON.parse(checked.stdout).checks;
    sample.functionalPassed = checked.status === 0 && Object.values(sample.checks).every(Boolean);
  } catch (error) {
    sample.error = stage + ': ' + safeError(error);
    if (office) await office.screenshot({ path:path.join(folder, 'failure.png'), timeout:5000 }).catch(() => {});
  } finally {
    if (session) await ask(reader, '/agent/sessions/' + session, undefined, false, 'DELETE');
    if (customModel) await ok(reader, '/agent/models/custom/' + customModel.id, undefined, false, 'DELETE');
    if (userId) await ok(context, '/Manage/delUser.do', { userId });
    await reader.close();
    if (modelServer) modelServer.close();
    await context.close(); await browser.close();
    report.functionalPassed = sample.functionalPassed;
    report.finishedAt = new Date().toISOString();
    await save(reportFile, report);
    console.log(JSON.stringify({ report:reportFile, functionalPassed:report.functionalPassed, error:sample.error }));
  }
}
