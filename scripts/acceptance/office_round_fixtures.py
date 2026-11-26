"""Generate the workbooks, reports and slide decks used in the Office journey."""
from datetime import date, timedelta
import random
import sys
from pathlib import Path
from zipfile import ZipFile

from docx import Document
from docx.enum.style import WD_STYLE_TYPE
from docx.shared import Cm, Pt as WordPt, RGBColor as DocxRGBColor
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.opc.packuri import PackURI
from docx.opc.part import Part
from lxml import etree
from openpyxl import Workbook
from openpyxl.chart import BarChart, Reference
from openpyxl.chart.data_source import AxDataSource, StrRef
from openpyxl.drawing.spreadsheet_drawing import AnchorMarker, TwoCellAnchor
from openpyxl.formatting.rule import CellIsRule, Rule
from openpyxl.styles import Alignment, Border, Color, Font, PatternFill, Side
from openpyxl.styles.differential import DifferentialStyle
from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.util import Inches, Pt


def sales(file):
    randomizer = random.Random(7)
    book = Workbook()
    sheet = book.active
    sheet.title = '销售明细'
    sheet.append(['月份', '地区', '产品线', '销售额(万元)', '去年同期(万元)', '负责人'])
    for cell in sheet[1]:
        cell.font = Font(bold=True, color='FFFFFF')
        cell.fill = PatternFill('solid', fgColor='2F5597')
        cell.alignment = Alignment(horizontal='center')
    owners = {'华东': '陈立', '华南': '林芳', '华北': '王磊', '西南': '赵敏'}
    for month in range(1, 7):
        for region, owner in owners.items():
            for line in ('办公软件', '云服务'):
                amount = round(randomizer.uniform(40, 160), 1)
                previous = round(amount * randomizer.uniform(0.75, 1.25), 1)
                sheet.append([f'2026-{month:02d}', region, line, amount, previous, owner])
    for column, width in zip('ABCDEF', [10, 8, 10, 14, 16, 8]):
        sheet.column_dimensions[column].width = width
    book.save(file)


def weekly_orders(file):
    book = Workbook()
    sheet = book.active
    sheet.title = '订单'
    sheet.append(['订单号', '日期', '客户', '区域', '产品', '数量', '金额', '状态'])
    for cell in sheet[1]:
        cell.font = Font(name='Calibri', size=11, bold=True, color='FFFFFFFF')
        cell.fill = PatternFill('solid', fgColor='FF234269')
        cell.alignment = Alignment(horizontal='center')
    for column, width in zip('ABCDEFGH', [18, 15, 22, 10, 19, 10, 15, 14]):
        sheet.column_dimensions[column].width = width
    regions = ['华东', '华南', '华北']
    statuses = ['未发货', '已发货', '部分发货']
    products = ['便携扫码器', '热敏标签卷', '仓储手持终端', '条码打印机', '网线套件']
    customers = ['云桥商贸', '海棠物流', '禾川供应链', '嘉禾便利', '知行电子', '恒浦零售']
    for i in range(30):
        quantity = 2 + (i * 13) % 29
        sheet.append([f'SO-2611-{201 + i}', date(2026, 11, 16) + timedelta(days=i // 5),
                      customers[(i * 7 + i // 6) % 6], regions[i % 3], products[i % 5], quantity,
                      quantity * [186, 28.5, 899, 620, 48][i % 5], statuses[(i // 3 + i % 3) % 3]])
        sheet[f'B{i + 2}'].number_format = 'yyyy-mm-dd'
        sheet[f'G{i + 2}'].number_format = '#,##0.00'
    # A late order remains open in the East region.
    sheet['H29'] = '未发货'
    sheet['F33'] = '合计'
    sheet['G33'] = '=SUM(G2:G31)'
    sheet['G33'].number_format = '#,##0.00'
    sheet['G33'].font = Font(name='Calibri', size=11, bold=True)
    sheet.auto_filter.ref = 'A1:H31'
    notes = book.create_sheet('说明')
    notes.append(['本周订单清单说明'])
    notes.append(['数据截至 11 月 21 日 18:00。'])
    notes.append(['部分发货表示还有商品等待出库。'])
    notes.column_dimensions['A'].width = 41
    book.save(file)


def expense_review(file):
    book = Workbook()
    detail = book.active
    detail.title = '十一月费用明细'
    summary = book.create_sheet('十一月费用汇总')
    helper = book.create_sheet('费用核算参数')
    obsolete = book.create_sheet('十月废弃草稿')
    total_font = Font(bold=True, color=Color(theme=1))

    def heading(sheet, title, columns, widths):
        sheet.append([title])
        sheet.merge_cells(start_row=1, start_column=1, end_row=1, end_column=len(columns))
        sheet['A1'].font = Font(size=14, bold=True, color='FF203864')
        sheet.append(columns)
        for cell, width in zip(sheet[2], widths):
            cell.font = Font(bold=True, color='FFFFFFFF')
            cell.fill = PatternFill('solid', fgColor='FF203864')
            cell.alignment = Alignment(horizontal='center')
            sheet.column_dimensions[cell.column_letter].width = width

    def money(sheet, addresses):
        for row in sheet[addresses]:
            for cell in row:
                cell.number_format = '#,##0.00'

    heading(detail, '青禾项目十一月费用复核',
            ['单据编号', '费用项目', '数量', '单价（元）', '金额（元）', '复核状态', '凭证入口'],
            [14, 20, 10, 14, 14, 14, 22])
    for row, (item, quantity, price, status, voucher) in enumerate([
        ('打印纸', 4, 35.5, '已复核', '领用登记'),
        ('园区班车', 6, 45, '待复核', '月结对账单'),
        ('防静电手套', 12, 12.5, '待补件', '供应商送货单'),
        ('档案盒', 8, 8, '已复核', None),
        ('夜班出租车', 2, 36.5, '已复核', '出行凭证'),
        ('急救药箱', 2, 97, '待复核', None),
    ], 3):
        detail.append([f'BX-11{row - 2:02}', item, quantity, price, f'=C{row}*D{row}', status, voucher])
    detail.append(['合计', None, None, None, '=SUM(E3:E8)'])
    detail['A9'].font = detail['E9'].font = total_font
    money(detail, 'D3:E9')

    heading(summary, '青禾项目十一月费用汇总', ['费用类别', '实际支出（元）', '费用预算（元）'], [18, 20, 20])
    for row, (category, detail_rows) in enumerate([
        ('办公耗材', (3, 6)), ('差旅交通', (4, 7)), ('劳保防护', (5, 8)),
    ], 3):
        actual = '+'.join(f"'{detail.title}'!E{n}" for n in detail_rows)
        summary.append([category, '=' + actual, f"='{helper.title}'!B{row}"])
    summary.append(['合计', '=SUM(B3:B5)', '=SUM(C3:C5)'])
    for cell in summary[6][:3]:
        cell.font = total_font
    money(summary, 'B3:C6')

    heading(helper, '十一月核准预算', ['费用类别', '核准预算（元）'], [18, 20])
    helper.sheet_properties.tabColor = 'FF44846B'
    for record in [('办公耗材', 300), ('差旅交通', 450), ('劳保防护', 400)]:
        helper.append(record)
    money(helper, 'B3:B5')

    heading(obsolete, '十月预审稿（已归档）', ['费用项目', '预估（元）'], [22, 16])
    obsolete.append(['纸张耗材暂估', 130])
    obsolete.append(['城际出行暂估', 385.5])
    obsolete.append(['预估合计', '=SUM(B3:B4)'])
    money(obsolete, 'B3:B5')

    chart = BarChart(type='col', grouping='clustered')
    chart.title = '十一月支出概览'
    # openpyxl defaults the category axis to the left and hides both axes; Excel repairs that, this editor does not.
    chart.x_axis.axPos, chart.x_axis.delete, chart.y_axis.delete = 'b', False, False
    chart.add_data(Reference(summary, min_col=2, max_col=3, min_row=2, max_row=5), titles_from_data=True)
    categories = StrRef(f=f"'{summary.title}'!$A$3:$A$5")
    for series, color in zip(chart.series, ('158079', '899B9D')):
        series.cat = AxDataSource(strRef=categories)
        series.graphicalProperties.solidFill = color
    chart.anchor = TwoCellAnchor(_from=AnchorMarker(col=4, row=2), to=AnchorMarker(col=12, row=17))
    summary.add_chart(chart)

    book.save(file)


def ops_dashboard(file):
    book = Workbook()
    dashboard = book.active
    dashboard.title = '看板'
    detail = book.create_sheet('明细')
    parameters = book.create_sheet('参数')
    dashboard.append(['十一月区域运营月报'])
    dashboard.append(['地区', '计划', '实际'])
    detail.append(['十一月区域交付明细'])
    detail.append(['地区', '完成量', '完成率', '备注'])
    parameters.append(['十一月核准计划'])
    parameters.append(['地区', '计划量'])
    results = {}
    for row, (region, plan, delivered, note) in enumerate([
        ('华东', 100, 94, '正常'),
        ('华南', 100, 76, '待补签收单'),
        ('华北', 150, 126, '已对账'),
        ('西南', 50, 46, '正常'),
    ], 3):
        dashboard.append([region, plan, delivered])
        detail.append([region, delivered, f"=B{row}/'参数'!B{row}", note])
        detail[f'C{row}'].number_format = '0.0%'
        parameters.append([region, plan])
        results[f'C{row}'] = delivered / plan
    for sheet, widths in [(dashboard, [16, 12, 12]), (detail, [16, 12, 12, 22]), (parameters, [16, 12])]:
        sheet['A1'].font = Font(size=14, bold=True, color='FF203864')
        for cell, width in zip(sheet[2], widths):
            cell.font = Font(bold=True, color='FFFFFFFF')
            cell.fill = PatternFill('solid', fgColor='FF203864')
            cell.alignment = Alignment(horizontal='center')
            sheet.column_dimensions[cell.column_letter].width = width
    detail.conditional_formatting.add('C3:C6', CellIsRule(
        operator='lessThan', formula=['0.8'], fill=PatternFill('solid', fgColor='FFFF0000')))
    detail.conditional_formatting.add('D3:D6', Rule(
        type='containsText', operator='containsText', text='待补', formula=['NOT(ISERROR(SEARCH("待补",D3)))'],
        dxf=DifferentialStyle(fill=PatternFill('solid', fgColor='FFFFFF00'))))
    chart = BarChart(type='col', grouping='clustered')
    chart.title = '十一月计划与实际'
    chart.x_axis.axPos, chart.x_axis.delete, chart.y_axis.delete = 'b', False, False
    chart.y_axis.numFmt = '0.0'
    chart.y_axis.scaling.min = 50
    chart.add_data(Reference(dashboard, min_col=2, max_col=3, min_row=2, max_row=6), titles_from_data=True)
    for series, color in zip(chart.series, ('70AD47', 'ED7D31')):
        series.cat = AxDataSource(strRef=StrRef(f="'看板'!$A$3:$A$6"))
        series.graphicalProperties.solidFill = color
    chart.anchor = TwoCellAnchor(_from=AnchorMarker(col=4, row=2), to=AnchorMarker(col=13, row=18))
    dashboard.add_chart(chart)
    book.save(file)

    # openpyxl cannot author formula caches. Seed the fixture with the known calculations.
    sheet_part = 'xl/worksheets/sheet2.xml'
    with ZipFile(file) as package:
        parts = {name: package.read(name) for name in package.namelist()}
    xml = etree.fromstring(parts[sheet_part])
    for address, result in results.items():
        xml.find(f'.//{{*}}c[@r="{address}"]/{{*}}v').text = str(result)
    parts[sheet_part] = etree.tostring(xml)
    with ZipFile(file, 'w') as package:
        for name, data in parts.items():
            package.writestr(name, data)


def report(file):
    doc = Document()
    doc.add_heading('青禾项目 2026 年第三季度运营报告', 0)
    sections = [
        ('一、总体情况', ['本季度项目整体推进平稳，核心指标基本达成。',
                        '用户规模环比增长 18%，付费转化率提升至 6.2%。']),
        ('二、收入分析', ['三季度收入 1,284 万元，同比增长 22%。其中云服务占比首次超过 40%。',
                        '华东区仍是最大市场，但西南区增速最快。']),
        ('三、成本与费用', ['人力成本占比 58%，较上季度下降 3 个百分点。',
                         '服务器费用因迁移到新机房一次性增加 46 万元。']),
        ('四、风险与问题', ['客户续约周期变长，部分大客户延迟签约。', '新版本交付时间紧张，测试覆盖不足。']),
        ('五、下季度计划', ['完成 2.0 版本发布。', '启动西南区渠道合作。', '把客户续约率提升到 85%。']),
    ]
    for heading, paragraphs in sections:
        doc.add_heading(heading, 1)
        for paragraph in paragraphs:
            doc.add_paragraph(paragraph)
    table = doc.add_table(rows=0, cols=3)
    table.style = 'Table Grid'
    for values in [('指标', '目标', '实际'), ('收入(万元)', '1200', '1284'),
                   ('新增用户', '30000', '34120'), ('续约率', '85%', '79%')]:
        for cell, value in zip(table.add_row().cells, values):
            cell.text = value
    doc.save(file)


def market_report(file, adjacent=False):
    doc = Document()
    # This report uses its own three-style template. Do not bundle unrelated Quick Styles.
    styles = doc.styles.element
    for style in list(styles.findall(qn('w:style'))):
        if style.get(qn('w:styleId')) not in {'Normal', 'Title', 'Heading1'}:
            styles.remove(style)
    for name, size in [('Normal', 11), ('Title', 24), ('Heading 1', 16)]:
        style = doc.styles[name]
        for child in list(style.element):
            if child.tag != qn('w:name'):
                style.element.remove(child)
        style.font.size = WordPt(size)
        if name != 'Normal':
            style.base_style = doc.styles['Normal']
            style.next_paragraph_style = doc.styles['Normal']
            style.font.bold = True
            style.paragraph_format.space_after = Cm(0.21)
    outline = OxmlElement('w:outlineLvl')
    outline.set(qn('w:val'), '0')
    doc.styles['Heading 1'].element.get_or_add_pPr().append(outline)
    doc.add_heading('中国零售数字化市场调研报告', 0)
    doc.add_heading('一、研究背景', 1)
    p = doc.add_paragraph('本报告面向连锁零售企业，重点考察门店数字化采购和服务投入。')
    reference = OxmlElement('w:footnoteReference')
    reference.set(qn('w:id'), '1')
    # Word marks footnote references with the built-in character style, not direct formatting.
    note_style = doc.styles.add_style('footnote reference', WD_STYLE_TYPE.CHARACTER)
    note_style.font.superscript = True
    marker = p.add_run(style=note_style)
    marker._r.append(reference)
    notes = OxmlElement('w:footnotes')
    note = etree.SubElement(notes, qn('w:footnote'), {qn('w:id'): '1'})
    paragraph = etree.SubElement(note, qn('w:p'))
    ref_run = etree.SubElement(paragraph, qn('w:r'))
    etree.SubElement(etree.SubElement(ref_run, qn('w:rPr')), qn('w:rStyle'), {qn('w:val'): note_style.style_id})
    etree.SubElement(ref_run, qn('w:footnoteRef'))
    etree.SubElement(etree.SubElement(paragraph, qn('w:r')), qn('w:t')).text = '调研口径参照《中国零售数字化观察（2025）》公开版。'
    doc.part.relate_to(Part(PackURI('/word/footnotes.xml'),
                            'application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml', etree.tostring(notes)),
                       'http://schemas.openxmlformats.org/officeDocument/2006/relationships/footnotes')
    doc.add_paragraph('样本覆盖华东、华南与西南地区，访谈对象包括采购负责人和门店运营团队。')
    doc.add_heading('二、市场规模', 1)
    doc.add_paragraph('据行业协会统计，2026年市场规模约为 480 亿元')
    doc.add_paragraph('需求主要来自存量门店改造以及县域市场新开店计划。')
    doc.add_heading('三、竞争格局', 1)
    p = doc.add_paragraph('领先厂商集中在支付、库存与会员运营三个领域。')
    p.add_run('详见附录A')
    p.add_run('。')
    doc.add_heading('附录A 数据来源', 1)
    p = doc.add_paragraph('主要来源：公开行业报告、零售企业访谈与')
    p.add_run('样本核验记录').bold = True
    p.add_run('。')
    if adjacent:
        doc.add_table(1, 1).cell(0, 0).text = '到店监测：样本登记表。'
    p = doc.add_paragraph('报告编制单位：青禾研究。更多信息请访问')
    link = OxmlElement('w:hyperlink')
    link.set(qn('r:id'), p.part.relate_to('https://old.example.com',
        'http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink', is_external=True))
    r = etree.SubElement(link, qn('w:r'))
    rpr = etree.SubElement(r, qn('w:rPr'))
    etree.SubElement(rpr, qn('w:color'), {qn('w:val'): '0563C1'})
    etree.SubElement(rpr, qn('w:u'), {qn('w:val'): 'single'})
    etree.SubElement(r, qn('w:t')).text = '公司官网'
    p._p.append(link)
    p.add_run('。')
    doc.save(file)


def contract_review(file, author):
    doc = Document()
    doc.add_heading('技术服务合同', 0)
    doc.add_paragraph('合同编号：QH-2026-1122｜甲方：澄海科技有限公司｜乙方：青禾云服务有限公司')
    doc.add_heading('第一章 服务与交付', 1)
    scope = doc.add_paragraph('第一条 乙方负责部署日志分析平台，提供接口文档和操作培训。')
    doc.add_paragraph('第二条 服务期为合同生效之日起十二个月，乙方应按月提交服务报告。')
    acceptance = doc.add_paragraph('第三条 甲方应在收到交付材料后十个工作日内出具验收意见。')
    doc.add_heading('第二章 费用与结算', 1)
    doc.add_paragraph('第四条 技术服务费共计人民币贰拾捌万元整，含增值税。')
    doc.add_paragraph('第五条 甲方应在验收合格后30日内支付服务费。')
    finance = doc.add_paragraph('第六条 乙方应在付款前开具与合同金额一致的增值税专用发票。')
    doc.add_heading('第三章 保密与责任', 1)
    confidentiality = doc.add_paragraph('第七条 双方对履约中知悉的商业秘密承担保密义务。')
    liability = doc.add_paragraph('第八条 违约方应赔偿守约方因此遭受的实际损失。')
    doc.add_paragraph('第九条 因不可抗力无法履行的一方，应及时通知对方并提供证明。')
    doc.add_paragraph('第十条 因本合同产生的争议应先协商，协商不成的，由甲方住所地人民法院管辖。')
    date = '2026-11-21T02:30:00Z'
    for paragraph, kind, identity, message in [
        (confidentiality, 'ins', '10', '保密义务在合同终止后三年内有效。'),
        (liability, 'del', '11', '责任限额为本合同服务费总额。'),
    ]:
        revision = OxmlElement('w:' + kind)
        for key, value in [('id', identity), ('author', '张律师'), ('date', date)]:
            revision.set(qn('w:' + key), value)
        run = etree.SubElement(revision, qn('w:r'))
        etree.SubElement(run, qn('w:t' if kind == 'ins' else 'w:delText')).text = message
        paragraph._p.append(revision)

    client = doc.add_comment(acceptance.runs, '验收意见可以通过电子邮件出具吗？', author='客户')
    outdated = doc.add_comment(finance.runs, '此条待财务确认', author='张律师')
    own = doc.add_comment(scope.runs, '回传前复和接口文档清单。', author=author)
    reply = doc.comments.add_comment('可以，发送到合同载明的邮箱即可。', author='张律师')
    w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
    w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
    root = etree.Element(f'{{{w15}}}commentsEx', nsmap={'w15': w15})
    for index, comment in enumerate([client, outdated, own, reply], 1):
        comment._element.set(qn('w:date'), date)
        para_id = f'{index:08X}'
        comment.paragraphs[-1]._p.set(f'{{{w14}}}paraId', para_id)
        ext = etree.SubElement(root, f'{{{w15}}}commentEx', {f'{{{w15}}}paraId': para_id, f'{{{w15}}}done': '0'})
        if comment is reply:
            ext.set(f'{{{w15}}}paraIdParent', '00000001')
    part = Part(PackURI('/word/commentsExtended.xml'),
                'application/vnd.openxmlformats-officedocument.wordprocessingml.commentsExtended+xml',
                etree.tostring(root, encoding='UTF-8', xml_declaration=True), doc.part.package)
    doc.part.relate_to(part, 'http://schemas.microsoft.com/office/2011/relationships/commentsExtended')
    doc.save(file)


def service_contract(file):
    doc = Document()
    section = doc.sections[0]
    section.page_width, section.page_height = Cm(21), Cm(29.7)
    section.left_margin = section.right_margin = Cm(2.5)
    title = doc.styles.add_style('Contract Title', WD_STYLE_TYPE.PARAGRAPH)
    title.base_style = doc.styles['Normal']
    title.font.size = WordPt(22)
    title.font.bold = True
    title.font.color.rgb = DocxRGBColor.from_string('203864')
    doc.add_paragraph('服务合同', title).alignment = 1
    doc.add_paragraph('合同编号：QH-SV-2026-018')
    doc.add_paragraph('甲方：远山商贸有限公司')
    party = doc.add_paragraph('乙方：青禾科技有限公司（')
    party.add_run('Qinghe Technology Co., Ltd.')
    party.add_run('）')
    for i, (heading, body) in enumerate([
        ('服务范围', '乙方负责面积 120 m2 的展厅巡检，每月提交 CO2 排放记录。'),
        ('服务期限', '自双方盖章之日起六个月，每月提供一次巡检。'),
        ('费用与付款', '本合同服务费为人民币 50,000 元。甲方在收到发票后十五日内付款。'),
        ('验收', '甲方收到巡检报告后五个工作日内反馈。'),
        ('违约责任', '逾期交付超过十个工作日，守约方可书面要求整改。'),
        ('争议解决', '双方先行协商，协商不成的，向甲方所在地人民法院起诉。'),
    ], 1):
        paragraph = doc.add_paragraph()
        paragraph.add_run(f'{i}. {heading}：').bold = True
        paragraph.add_run(body)
    doc.add_paragraph('签署页')
    doc.add_paragraph('甲方（盖章）：' + ' ' * 12)
    doc.add_paragraph('乙方（盖章）：' + ' ' * 12)
    doc.save(file)


def quotation(file):
    doc = Document()
    doc.add_heading('青禾科技 · 服务报价单', 0)
    doc.add_paragraph('客户：远山商贸有限公司　　报价编号：QH-2026-1122')
    doc.add_paragraph('本报价自出具之日起十五日内有效，以下金额均为含税价。')
    values = [
        ['项目', '单价（元）', '数量', '金额（元）', '备注'],
        ['数据迁移', '3200', '1', '3200', '加急处理，三日内交付'],
        ['系统配置', '1500', '2', '3000', '含权限初始化'],
        ['交付支持', '1200', '1', '1200', '线上支持'],
        ['', '900', '1', '900', '两小时'],
        ['合计', '', '', '9100', '人民币'],
    ]
    table = doc.add_table(rows=len(values), cols=5)
    table.style = 'Table Grid'
    table.autofit = False
    for col, width in zip(table.columns, [3, 2.5, 1.5, 2.5, 5.5]):
        col.width = Cm(width)
        for cell in col.cells:
            cell.width = col.width
    for row, texts in zip(table.rows, values):
        for cell, value in zip(row.cells, texts):
            if value:
                cell.text = value
    note = table.cell(1, 4).paragraphs[0].runs[0]
    note.italic = True
    note.font.color.rgb = DocxRGBColor.from_string('595959')
    table.cell(3, 0).merge(table.cell(4, 0))
    doc.save(file)


def weekly(file):
    deck = Presentation()
    deck.slide_width = Inches(13.333)
    deck.slide_height = Inches(7.5)
    slide = deck.slides.add_slide(deck.slide_layouts[0])
    slide.shapes.title.text = '青禾项目周会'
    slide.placeholders[1].text = '2026 年第 47 周'
    for title, items in [
        ('本周进展', ['完成支付模块联调', '修复 23 个缺陷', '完成华南客户演示']),
        ('问题与风险', ['测试环境不稳定', '两名开发请假']),
        ('下周计划', ['发布 1.9 版本', '准备季度复盘材料']),
    ]:
        slide = deck.slides.add_slide(deck.slide_layouts[1])
        slide.shapes.title.text = title
        frame = slide.placeholders[1].text_frame
        frame.text = items[0]
        for item in items[1:]:
            frame.add_paragraph().text = item
    deck.save(file)


def client_review(file):
    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(10), Inches(7.5)
    cover = deck.slides.add_slide(deck.slide_layouts[0])
    cover.shapes.title.text = '标题页'
    cover.placeholders[1].text = '青禾零售 · 2026 年第三季度业务回顾'
    for title, items in [
        ('业绩概览', ['续约收入 280 万元', '新增 18 家门店，已完成 16 家上线', '服务满意度 96%']),
        ('问题与风险', ['两家门店的网络改造推迟到 10 月', '年底促销需要提前验证峰值容量']),
        ('下一步计划', ['10 月完成剩余门店上线', '11 月复核节前容量与应急预案']),
    ]:
        slide = deck.slides.add_slide(deck.slide_layouts[1])
        slide.shapes.title.text = title
        slide.placeholders[1].text = '\n'.join(items)
    deck.slides[1].notes_slide.notes_text_frame.text = '续约收入同比增长约 12%。\n新增门店数据已与客户运营团队对齐。'
    deck.save(file)


def kickoff_process(file):
    from pptx.dml.color import RGBColor
    from pptx.enum.shapes import MSO_SHAPE
    from pptx.enum.text import MSO_ANCHOR, PP_ALIGN
    from pptx.util import Pt

    deck = Presentation()
    deck.slide_width, deck.slide_height = Pt(960), Pt(540)
    cover = deck.slides.add_slide(deck.slide_layouts[0])
    cover.shapes.title.text = '青禾门店数字化项目启动会'
    cover.placeholders[1].text = '项目管理组 · 2026 年 11 月'
    page = deck.slides.add_slide(deck.slide_layouts[5])
    page.shapes.title.text = '实施流程'
    for x, y, w, h, preset, label in [
        (88, 215, 180, 70, MSO_SHAPE.RECTANGLE, '需求确认'),
        (352, 215, 180, 70, MSO_SHAPE.RECTANGLE, '方案设计'),
        (616, 215, 180, 70, MSO_SHAPE.RECTANGLE, '上线验收'),
        (88, 413, 134, 56, MSO_SHAPE.LEFT_ARROW, '返回'),
    ]:
        shape = page.shapes.add_shape(preset, Pt(x), Pt(y), Pt(w), Pt(h))
        shape.fill.solid()
        shape.fill.fore_color.rgb = RGBColor.from_string('214D72')
        shape.line.fill.background()
        frame = shape.text_frame
        frame.vertical_anchor = MSO_ANCHOR.MIDDLE
        frame.text = label
        frame.paragraphs[0].alignment = PP_ALIGN.CENTER
        font = frame.paragraphs[0].runs[0].font
        font.size = Pt(22 if preset == MSO_SHAPE.RECTANGLE else 17)
        font.color.rgb = RGBColor.from_string('FFFFFF')
    closing = deck.slides.add_slide(deck.slide_layouts[1])
    closing.shapes.title.text = '启动会决议'
    closing.placeholders[1].text = '周三前确认首批门店名单\n周五完成试点环境准备'
    deck.save(file)


def weekly_status_table(file):
    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(13.333333), Inches(7.5)

    def label(slide, value, x, y, w, h, size, bold=False):
        box = slide.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(h))
        run = box.text_frame.paragraphs[0].add_run()
        run.text = value
        run.font.size, run.font.bold = Pt(size), bold
        run.font.color.rgb = RGBColor.from_string('173653')

    def grid(slide, values, y, header_size=17):
        rows, cols = len(values), len(values[0])
        table = slide.shapes.add_table(rows, cols, Inches(1.0), Inches(y), Inches(8.0), Inches(rows * .50)).table
        for r, row in enumerate(values):
            for c, value in enumerate(row):
                cell = table.cell(r, c)
                cell.fill.solid()
                cell.fill.fore_color.rgb = RGBColor.from_string('DCE9F6' if r == 0 else 'F4F8FC' if r % 2 else 'FFFFFF')
                run = cell.text_frame.paragraphs[0].add_run()
                run.text = value
                run.font.size = Pt(header_size if r == 0 else 15 + c)
                run.font.bold = r == 0
                run.font.italic = r == 2 and c == 1
                run.font.color.rgb = RGBColor.from_string('173653')
        return table

    cover, status, next_steps = [deck.slides.add_slide(deck.slide_layouts[6]) for _ in range(3)]
    label(cover, '交付例会 · 周报', 1, 2, 11, .8, 34, True)
    label(cover, '第 47 周  /  项目治理委员会', 1, 3.05, 11, .6, 20)
    label(status, '项目状态', 1, .55, 8, .7, 30, True)
    table = grid(status, [('模块', '负责人', '进度', '状态'), ('登录', '林一', '100%', '已完成'),
                          ('订单', '周敏', '75%', '进行中'), ('报表', '李岚', '60%', '进行中'),
                          ('结算', '王宇', '20%', '待确认')], 1.65)
    table.columns[1].width = Inches(1.75)
    table.columns[0].width = Inches(2.25)
    label(status, '本周提示：发布窗口仍为周五下午。', 1, 4.52, 11, .6, 17)
    label(next_steps, '下周安排', 1, .55, 8, .7, 30, True)
    grid(next_steps, [('事项', '计划时间'), ('演练', '周二上午'), ('复盘', '周五下午')], 1.65)
    deck.save(file)


def quarterly_cost(file):
    book = Workbook()
    sheet = book.active
    sheet.title = '费用明细'
    sheet.append(['青禾科技 · 第一季度费用报告'])
    sheet.append(['注：二月含一次性审计费用'])
    sheet.append(['科目', '一月', '二月', '三月', '季度合计'])
    for department, expenses in [
        ('销售部', [('客户差旅', 12800, 9600, 14300), ('渠道推广', 21500, 18300, 24000),
                  ('展会服务', 8200, 12400, 6800), ('销售培训', 4800, 5200, 5400)]),
        ('研发部', [('云资源', 31800, 33700, 35400), ('测试设备', 15200, 17300, 11100),
                  ('审计与合规', 4700, 28700, 5100), ('技术订阅', 10500, 10500, 11100)]),
    ]:
        first = sheet.max_row + 1
        for item, *amounts in expenses:
            row = sheet.max_row + 1
            sheet.append([item, *amounts, f'=SUM(B{row}:D{row})'])
        sheet.append([department + '小计', *(f'=SUM({col}{first}:{col}{first+3})' for col in 'BCDE')])
    sheet.append(['季度总计', *(f'=SUM({col}8,{col}13)' for col in 'BCDE')])
    sheet.sheet_properties.outlinePr.summaryBelow = True
    sheet['A1'].font = Font(name='Arial', size=16, bold=True, color='FF203864')
    sheet['A2'].font = Font(name='Arial', size=11, italic=True, color='FF595959')
    for row in (3, 8, 13, 14):
        for cell in sheet[row]:
            cell.font = Font(name='Arial', size=11, bold=True, color='FFFFFFFF' if row == 3 else 'FF203864')
            cell.fill = PatternFill('solid', fgColor='FF305496' if row == 3 else 'FFE8EFF8')
    for row in sheet.iter_rows(min_row=4, min_col=2):
        for cell in row:
            cell.number_format = '#,##0'
    sheet.row_dimensions[3].height = 54
    sheet.column_dimensions['A'].width = 34
    for col in 'BCDE':
        sheet.column_dimensions[col].width = 15

    summary = book.create_sheet('汇总')
    summary.append(['季度费用概览', '金额（元）'])
    summary.append(['季度总费用', "='费用明细'!E14"])
    summary.append(['销售部', "=SUM('费用明细'!E4:E7)"])
    summary.append(['研发部', "=SUM('费用明细'!E9:E12)"])
    for cell in summary[1]:
        cell.font = Font(name='Arial', size=11, bold=True, color='FF203864')
    for row in range(2, 5):
        summary.cell(row, 2).number_format = '#,##0'
    summary.column_dimensions['A'].width = 24
    summary.column_dimensions['B'].width = 17
    book.save(file)


def sales_tracker(file):
    book = Workbook()
    sales = book.active
    sales.title = '销售跟踪'
    sales.append(['日期', '门店', '销售额', '目标', '达成率'])
    sales['G1'], sales['H1'] = '门店', '目标'
    for row, (store, target) in enumerate([('西湖店', 18000), ('西湖店', 18000), ('滨江店', 22500)], 2):
        sales.cell(row, 7, store)
        sales.cell(row, 8, target).number_format = '#,##0'
    for row, amount in enumerate([15680, 23192, 18429, 21932, 17645, 20457, 19806, 24520,
                                  16423, 20157, 18225, 22764, 15374, 21653, 18729], 2):
        if row <= 11:
            sales.cell(row, 1, date(2026, 11, row - 1)).number_format = 'yyyy-mm-dd'
        sales.cell(row, 2, '西湖店' if row % 2 == 0 else '滨江店')
        sales.cell(row, 3, amount).number_format = '#,##0'
        sales.cell(row, 4, f'=VLOOKUP(B{row},$G$2:$H$4,2,FALSE)').number_format = '#,##0'
        if row <= 8:
            sales.cell(row, 5, f'=C{row}/D{row}').number_format = '0.0%'
    template = book.create_sheet('模板')
    provenance = ((sales, (1, 2, 3, 4, 5, 7, 8), 'FF234F72'), (template, (1, 2, 3, 4, 5), 'FF648753'))
    for sheet, columns, color in provenance:
        for col in columns:
            cell = sheet.cell(1, col)
            cell.font = Font(name='Arial', size=11, bold=True, color='FFFFFFFF')
            cell.fill = PatternFill('solid', fgColor=color)
            cell.border = Border(bottom=Side(style='medium', color='222222'))
        for col in 'ABCDGJK':
            sheet.column_dimensions[col].width = 14
    book.save(file)

    # openpyxl does not calculate. Put the known business results into the source
    # formula caches so preservation is checked against actual workbook values.
    ns = '{http://schemas.openxmlformats.org/spreadsheetml/2006/main}'
    with ZipFile(file) as archive:
        entries = {entry: archive.read(entry) for entry in archive.namelist()}
    key = 'xl/worksheets/sheet1.xml'
    tree = etree.fromstring(entries[key])
    for row in range(2, 17):
        target = 18000 if row % 2 == 0 else 22500
        for col, value in [('D', target), ('E', sales[f'C{row}'].value / target)][:2 if row <= 8 else 1]:
            tree.find(f'.//{ns}c[@r="{col}{row}"]/{ns}v').text = str(value)
    entries[key] = etree.tostring(tree)
    with ZipFile(file, 'w') as archive:
        for entry, data in entries.items():
            archive.writestr(entry, data)


def launch_text_polish(file):
    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(13.333333), Inches(7.5)
    cover, features, evidence = [deck.slides.add_slide(deck.slide_layouts[6]) for _ in range(3)]

    def box(slide, name, x, y, w, h, size, words, color='173653'):
        shape = slide.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(h))
        shape.name = name
        frame = shape.text_frame
        frame.auto_size = 0
        frame.word_wrap = True
        frame._txBody.bodyPr.set('anchor', 't')
        run = frame.paragraphs[0].add_run()
        run.text = words
        run.font.size = Pt(size)
        run.font.color.rgb = RGBColor.from_string(color)
        return shape

    box(cover, 'Launch title', .85, 2.1, 11, 1.1, 44, '星野 Air 2 · 新品发布')
    box(cover, 'Launch subtitle', .85, 3.35, 11, .7, 25, '把全天续航装进随身设备', '256C85')
    box(cover, 'Rehearsal label', .85, 6.42, 11, .45, 15, '2026 年 11 月  /  发布会彩排', '256C85')
    box(features, 'Features title', .85, .65, 11, .85, 38, '核心卖点')
    body = box(features, 'Product highlights', .85, 2.0, 11.5, 1.35, 29, '机身减重，轻松放进通勤小包')
    for words in ('续航提升 30%，充电 15 分钟可用一天', '双麦克风降噪，室外通话也清楚'):
        p = body.text_frame.add_paragraph()
        run = p.add_run()
        run.text = words
        run.font.size = Pt(29)
        run.font.color.rgb = RGBColor.from_string('173653')
    for p in body.text_frame.paragraphs:
        props = p._p.get_or_add_pPr()
        props.set('marL', '365760')
        props.set('indent', '-228600')
        bullet = etree.SubElement(props, qn('a:buChar'))
        bullet.set('char', '•')
    body.text_frame.paragraphs[1].runs[0].font.bold = True
    box(features, 'Feature caption', .85, 5.35, 11, .55, 19, '从通勤到出差，一次充电覆盖一天。', '256C85')
    box(evidence, 'Evidence title', .85, .65, 11, .85, 38, '环境表现与检测依据')
    box(evidence, 'Emission label', .85, 2.4, 11, .9, 30, 'CO2 排放降低 20%', '256C85')
    box(evidence, 'Source footnote', .85, 5.65, 11, .95, 18, '*数据来自内部实验室测试')
    deck.save(file)


def onboarding(file):
    from PIL import Image, ImageDraw, ImageFont
    book = Workbook()
    sheet = book.active
    sheet.title = '入职清单'
    sheet.append(['青禾科技｜新员工入职清单'])
    sheet['A1'].font = Font(name='Calibri', size=18, bold=True, color='FF174138')
    sheet.row_dimensions[1].height = 34
    sheet.append(['事项', '负责人', '截止日期', '完成情况'])
    for cell in sheet[2]:
        cell.font = Font(name='Calibri', size=11, bold=True, color='FFFFFFFF')
        cell.fill = PatternFill('solid', fgColor='FF235648')
        cell.alignment = Alignment(horizontal='center', vertical='center')
    for index, (task, owner) in enumerate([
        ('提交入职资料', '林悦'), ('领取门禁卡', '周宁'), ('激活办公账号', '陈晨'), ('签收电脑和配件', '周宁'),
        ('完成信息安全培训', '张敏'), ('阅读员工手册', '林悦'), ('安排导师见面', '王凯'), ('确认试用期目标', '王凯'),
    ], 3):
        sheet.append([task, owner, date(2026, 11, 23) + timedelta(days=(index - 3) // 2), None])
        sheet[f'C{index}'].number_format = 'yyyy-mm-dd'
        sheet[f'D{index}'].fill = PatternFill('solid', fgColor='FFE6F2ED')
        sheet.row_dimensions[index].height = 23
    for col, width in zip('ABCD', (27, 13, 17, 19)):
        sheet.column_dimensions[col].width = width
    sheet.auto_filter.ref = 'A2:D10'
    notes = book.create_sheet('说明')
    for line in ['欢迎加入青禾科技！', '请先与各事项负责人确认具体办理时间。', '遇到问题可联系部门导师或人事专员。']:
        notes.append([line])
    notes['A5'] = "=COUNTA('入职清单'!A3:A10)"
    notes.column_dimensions['A'].width = 52
    book.save(file)
    logo = Image.new('RGB', (240, 90), '#174138')
    draw = ImageDraw.Draw(logo)
    draw.ellipse((21, 16, 68, 58), fill='#91DAB4')
    draw.line((25, 70, 56, 31), fill='#E6F2ED', width=5)
    draw.text((76, 27), 'QINGHE', fill='white', font=ImageFont.load_default(size=27))
    logo.save(file.with_suffix('.png'))


def qbr_rebrand(file):
    from PIL import Image, ImageDraw
    from pptx.shapes.shapetree import SlideShapes
    from pptx.oxml.ns import qn as ppt_qn

    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(13.333333), Inches(7.5)
    for i, (title, body) in enumerate([
        ('青禾供应链 · 季度业务回顾', '2026 年第三季度  /  品牌与运营复盘'),
        ('营收与利润', '季度营收 4,860 万元，同比增长 12%｜续约率 92%'),
        ('区域交付表现', '华东准时交付率 98.2%｜华南新增企业客户 16 家'),
        ('Q4 Priorities', '完成华东备货调整｜上线客户服务月报'),
    ]):
        slide = deck.slides.add_slide(deck.slide_layouts[0 if i == 0 else 1])
        slide.shapes.title.text = title
        slide.placeholders[1].text = body.replace('｜', chr(10))
        if i == 3:
            slide.shapes.title.text_frame.paragraphs[0].runs[0].font.name = 'Arial'

    master = deck.slide_masters[0]
    draft = SlideShapes(master.shapes._spTree, master).add_textbox(Inches(11.65), Inches(.2), Inches(1.45), Inches(.4))
    draft._element.nvSpPr.cNvPr.id = 101
    draft.name = '旧草稿标记'
    draft.text = '草稿'
    draft.text_frame.auto_size = 0
    draft.text_frame.paragraphs[0].runs[0].font.color.rgb = RGBColor.from_string('999999')
    draft.text_frame.paragraphs[0].runs[0].font.size = Pt(16)
    theme = next(rel.target_part for rel in master.part.rels.values() if rel.reltype.endswith('/theme'))
    xml = etree.fromstring(theme.blob)
    xml.find('.//' + ppt_qn('a:majorFont') + '/' + ppt_qn('a:latin')).set('typeface', 'Calibri Light')
    theme.blob = etree.tostring(xml)
    deck.save(file)

    logo = Image.new('RGBA', (300, 100))
    draw = ImageDraw.Draw(logo)
    draw.rounded_rectangle((0, 0, 299, 99), radius=16, fill='#163F3A')
    draw.ellipse((25, 20, 85, 80), fill='#94DBA4')
    draw.polygon([(39, 63), (72, 36), (64, 63)], fill='#163F3A')
    draw.text((105, 24), ' QINGHE ', fill='white', font=ImageDraw.ImageFont.load_default(size=32))
    logo.save(file.with_name('青禾新标志.png'))


def framework_agreement(file, probe=False, variants=False):
    from docx import Document
    from docx.enum.text import WD_ALIGN_PARAGRAPH
    from docx.opc.constants import RELATIONSHIP_TYPE as RT
    from docx.opc.packuri import PackURI
    from docx.opc.part import Part
    from docx.oxml import OxmlElement
    from docx.oxml.ns import qn
    from lxml import etree

    old = '青禾科技有限公司'
    doc = Document()
    doc.settings.odd_and_even_pages_header_footer = True
    cover = doc.sections[0]
    cover.different_first_page_header_footer = True
    cover.first_page_header.paragraphs[0]
    doc.add_heading('采购框架协议', 0)
    doc.add_paragraph('采购方：华南恒远实业有限公司')
    doc.add_paragraph('协议编号：CG-2026-037')
    section = doc.add_section()
    section.different_first_page_header_footer = False
    section.header.is_linked_to_previous = False
    section.even_page_header.is_linked_to_previous = False
    section.footer.is_linked_to_previous = False
    header = section.header.paragraphs[0]
    header.add_run('青禾科技').bold = True
    header.add_run(' · 采购框架协议')
    section.header.add_paragraph('供应商存档：' + old)
    section.even_page_header.paragraphs[0].add_run('保密')
    footer = section.footer.paragraphs[0]
    footer.alignment = WD_ALIGN_PARAGRAPH.CENTER
    footer.add_run('第 ')
    for char_type, instruction in [('begin', None), (None, ' PAGE '), ('separate', None), (None, None), ('end', None)]:
        run = footer.add_run('2' if char_type is None and instruction is None else '')
        if char_type:
            node = OxmlElement('w:fldChar')
            node.set(qn('w:fldCharType'), char_type)
            run._r.append(node)
        elif instruction:
            node = OxmlElement('w:instrText')
            node.text = instruction
            run._r.append(node)
    footer.add_run(' 页')
    doc.add_heading('一、合同主体及供货范围', 1)
    p = doc.add_paragraph('本协议供应方为')
    p.add_run(old).bold = True
    p.add_run('，负责办公耗材的供应及售后服务。')
    p = doc.add_paragraph('订单由' + old + '在两个工作日内确认。')
    ref = OxmlElement('w:footnoteReference')
    ref.set(qn('w:id'), '1')
    p.add_run()._r.append(ref)
    doc.add_paragraph('如需调整交付计划，' + old + '须提前书面告知采购方。')
    table = doc.add_table(rows=2, cols=2)
    table.style = 'Table Grid'
    table.cell(0, 0).text = '事项'
    table.cell(0, 1).text = '责任与要求'
    table.cell(1, 0).text = '验收与结算'
    p = table.cell(1, 1).paragraphs[0]
    p.add_run(old + '提交送货单；' + old + '留存')
    anchor = p.add_run('签收记录')
    p.add_run('。')
    comment = doc.add_comment(anchor, '请法务确认', author='王宁', initials='WN')
    w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
    w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
    comment.paragraphs[-1]._p.set(f'{{{w14}}}paraId', '00000001')
    extensions = etree.Element(f'{{{w15}}}commentsEx', nsmap={'w15': w15})
    etree.SubElement(extensions, f'{{{w15}}}commentEx', {f'{{{w15}}}paraId': '00000001', f'{{{w15}}}done': '1'})
    doc.part.relate_to(Part(PackURI('/word/commentsExtended.xml'),
                            'application/vnd.openxmlformats-officedocument.wordprocessingml.commentsExtended+xml', etree.tostring(extensions)),
                       'http://schemas.microsoft.com/office/2011/relationships/commentsExtended')
    if probe:
        doc.add_comment(header.runs[0], '页眉校对', author='王宁')
        from io import BytesIO
        from PIL import Image
        picture = BytesIO()
        Image.new('RGB', (20, 10), '#217786').save(picture, 'PNG')
        picture.seek(0)
        marked = p.add_run()
        marked.add_picture(picture)
        doc.add_comment(marked, '印章位置', author='王宁')
    notes = OxmlElement('w:footnotes')
    note = etree.SubElement(notes, qn('w:footnote'), {qn('w:id'): '1'})
    paragraph = etree.SubElement(note, qn('w:p'))
    etree.SubElement(etree.SubElement(paragraph, qn('w:r')), qn('w:footnoteRef'))
    etree.SubElement(etree.SubElement(paragraph, qn('w:r')), qn('w:t')).text = old + '的通知地址以附件为准。'
    doc.part.relate_to(Part(PackURI('/word/footnotes.xml'),
                            'application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml', etree.tostring(notes)), RT.FOOTNOTES)
    if variants:
        doc.add_page_break()
        doc.add_heading('二、订单归档', 1)
        doc.add_paragraph('SKU / sku / SKUs，采购编号按原样归档。')
    doc.save(file)


def docx_onboarding(file):
    from docx import Document
    doc = Document()
    doc.add_heading('新员工入职登记表', 0)
    doc.add_heading('填写说明', 2)
    for clause in ('请按身份证件填写姓名。', '部门以人事部发出的录用通知为准。',
                   '入职日期填写实际报到日期。', '签署保密协议后，请勾选确认。'):
        doc.add_paragraph(clause)
    doc.add_heading('基本信息', 2)
    table = doc.add_table(rows=4, cols=2, style='Table Grid')
    for row, label in zip(table.rows, ('姓名', '部门', '入职日期', '已签保密协议')):
        row.cells[0].text = label
    doc.add_paragraph('人事部签字：')
    doc.save(file)


def annual_report(file):
    from docx import Document
    from docx.enum.text import WD_ALIGN_PARAGRAPH
    from docx.shared import Cm, Pt, RGBColor
    from docx.enum.style import WD_STYLE_TYPE
    from PIL import Image, ImageDraw

    chart = Path(file).with_name('年度服务量.png')
    image = Image.new('RGB', (720, 360), '#f7fafc')
    draw = ImageDraw.Draw(image)
    draw.text((42, 18), 'Quarterly service volume', fill='#183f57', font_size=26)
    draw.line((45, 295, 678, 295), fill='#a1b4c0', width=2)
    for index, value in enumerate((180, 215, 253, 286)):
        x, y = 80 + index * 155, 295 - int(value * .8)
        draw.rectangle((x, y, x + 90, 294), fill='#217786')
        draw.text((x + 29, y - 23), str(value), fill='#183f57', font_size=18)
        draw.text((x + 28, 308), f'Q{index + 1}', fill='#183f57', font_size=20)
    image.save(chart)
    doc = Document()
    section = doc.sections[0]
    section.page_width, section.page_height = Cm(21), Cm(29.7)
    section.left_margin = section.right_margin = Cm(2.2)
    section.top_margin = section.bottom_margin = Cm(2.4)
    section.footer.paragraphs[0]
    cover_style = doc.styles.add_style('Report Cover', WD_STYLE_TYPE.PARAGRAPH)
    cover_style.base_style = doc.styles['Normal']
    cover_style.font.size = Pt(28)
    cover_style.font.bold = True
    cover_style.font.color.rgb = RGBColor.from_string('173F57')
    for value, style in [('年度工作总结', 'Report Cover'), ('运营管理部', 'Subtitle'), ('2026 年 11 月 23 日', 'Normal')]:
        p = doc.add_paragraph(value, style)
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    doc.add_heading('一、流程改进', 1)
    for text in [
        '本年度完成了接待、会议和资产借用三个流程的梳理。各岗位统一使用新版交接清单，减少了临时询问和重复登记。',
        '会议保障实行周排期与临时预约分流。运营组记录取消原因和临时变更情况，每月抽查会议物资归还记录。',
        '采购申请统一由项目经理复核。各组为常用耗材设置了最低库存提醒，月底汇总异常订单和退款记录。',
        '下一年度将继续跟踪高频事项的处理时间，重点优化跨组交接和新同事的操作指引。',
    ]:
        doc.add_paragraph(text)
    doc.add_heading('二、服务统计', 1)
    p = doc.add_paragraph()
    p.add_run().add_picture(str(chart), width=Cm(6))
    p.add_run('四个季度共处理 934 件服务申请。下半年增加了设备巡检和访客引导两项服务，现场问题都在当天登记。例行复盘中，运营组记录了每类事项的受理时间、复核人和完成时间。第四季度较第一季度多处理 106 件，增长主要来自园区开放日和新员工集中入职。')
    doc.add_paragraph('图 1　各季度服务申请量', 'Caption')
    doc.add_heading('三、年度数据', 1)
    doc.add_paragraph('以下按工作类别列出年度服务数据，供预算复核及打印归档。')
    rows = [('工作类别', '一季度', '二季度', '三季度', '四季度', '年度合计', '复核部门'),
            ('会议保障', '70', '85', '98', '108', '361', '综合事务组'),
            ('设施巡检', '60', '67', '76', '89', '292', '物业联络组'),
            ('访客服务', '50', '63', '79', '89', '281', '现场服务组')]
    table = doc.add_table(rows=0, cols=7)
    table.style = 'Table Grid'
    table.autofit = False
    for column, width in zip(table.columns, (3.5, 2.7, 2.7, 2.7, 2.7, 3.1, 4.2)):
        column.width = Cm(width)
    for index, row in enumerate(rows):
        for cell, column, value in zip(table.add_row().cells, table.columns, row):
            cell.width = column.width
            run = cell.paragraphs[0].add_run(value)
            run.font.size = Pt(10)
            if not index:
                run.bold = True
                run.font.color.rgb = RGBColor.from_string('173F57')
    doc.save(file)
def teambuilding(file):
    from PIL import Image, ImageDraw
    from pptx.enum.shapes import MSO_CONNECTOR, MSO_SHAPE
    from pptx.enum.text import MSO_ANCHOR, PP_ALIGN

    background = Image.new('RGB', (960, 540), '#EEF6FD')
    art = ImageDraw.Draw(background)
    art.ellipse((590, 70, 1270, 750), fill='#BCD8EF')
    art.ellipse((680, 210, 1180, 710), fill='#A9C9E4')
    background.save(file.with_name('活动背景.png'))
    picture = Image.new('RGB', (480, 300), '#EAF4E8')
    art = ImageDraw.Draw(picture)
    art.ellipse((320, 30, 386, 96), fill='#F7BF69')
    art.polygon([(0, 255), (151, 80), (308, 255), (383, 145), (480, 235), (480, 300), (0, 300)], fill='#639483')
    art.polygon([(127, 189), (151, 80), (219, 155), (177, 140), (156, 155)], fill='#FAFCF6')
    photo = file.with_name('徒步路线.png')
    picture.save(photo)

    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(13.333333), Inches(7.5)
    cover, flow, signup = [deck.slides.add_slide(deck.slide_layouts[6]) for _ in range(3)]
    cover.background.fill.solid()
    cover.background.fill.fore_color.rgb = RGBColor.from_string('FFFFFF')

    def label(slide, text, x, y, w, h, size, color='1F3864', box=False):
        bounds = [Inches(n) for n in (x, y, w, h)]
        shape = slide.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, *bounds) if box else slide.shapes.add_textbox(*bounds)
        tf = shape.text_frame
        tf.auto_size = 0
        tf.vertical_anchor = MSO_ANCHOR.MIDDLE
        paragraph = tf.paragraphs[0]
        paragraph.alignment = PP_ALIGN.CENTER if box else PP_ALIGN.LEFT
        run = paragraph.add_run()
        run.text = text
        run.font.name = 'Arial'
        run.font.size = Pt(size)
        run.font.color.rgb = RGBColor.from_string(color)
        return shape

    label(cover, '秋日同行 · 团队建设日', .9, 2.35, 10, 1.2, 40)
    label(cover, '11 月 28 日  /  云岭公园  /  运营与设计团队', .9, 3.7, 10, .65, 20)
    label(flow, '活动流程', .9, .75, 10, 1, 32)
    boxes = [label(flow, title, x, 2.65, 3, 1.5, 23, 'FFFFFF', True)
             for title, x in zip(('09:30 集合', '10:00 徒步', '12:00 午餐'), (1, 5.15, 9.3))]
    for box in boxes:
        box.fill.solid()
        box.fill.fore_color.rgb = RGBColor.from_string('4F81BD')
        box.line.fill.background()
    for left, right in zip(boxes, boxes[1:]):
        y = left.top + left.height // 2
        connector = flow.shapes.add_connector(MSO_CONNECTOR.STRAIGHT, left.left + left.width, y, right.left, y)
        connector.begin_connect(left, 3)
        connector.end_connect(right, 1)
        connector.line.color.rgb = RGBColor.from_string('304A63')
        connector.line.width = Pt(2.5)
    label(signup, '报名方式', .9, .75, 10, 1, 32)
    signup.shapes.add_picture(str(photo), Inches(1), Inches(2.25), width=Inches(5.4))
    label(signup, '请于 11 月 25 日前联系行政组报名', 7, 2.75, 5.4, 1.3, 20)
    deck.save(file)



def project_schedule(file):
    from pptx.dml.color import RGBColor
    from pptx.enum.text import MSO_ANCHOR
    from pptx.util import Pt

    deck = Presentation()
    deck.slide_width, deck.slide_height = Pt(960), Pt(540)

    def label(slide, value, y, size, color):
        run = slide.shapes.add_textbox(Pt(53), Pt(y), Pt(854), Pt(size + 18)).text_frame.paragraphs[0].add_run()
        run.text = value
        run.font.name, run.font.size = 'Arial', Pt(size)
        run.font.color.rgb = RGBColor.from_string(color)

    cover = deck.slides.add_slide(deck.slide_layouts[6])
    label(cover, '青禾零售系统升级', 153, 44, '193650')
    label(cover, '项目管理组    2026 年 12 月', 231, 21, '286B70')
    page = deck.slides.add_slide(deck.slide_layouts[6])
    label(page, '项目排期表', 47, 34, '193650')
    label(page, '实施计划  /  2026 年 12 月', 99, 17, '286B70')
    table = page.shapes.add_table(6, 5, Pt(60), Pt(148), Pt(674), Pt(270)).table
    for column, width in zip(table.columns, (110, 230, 110, 112, 112)):
        column.width = Pt(width)
    values = [
        ('阶段', '任务', '负责人', '开始', '结束'),
        ('设计', '需求梳理', '林悦', '12-01', '12-02'),
        ('', '交互评审', '周宁', '12-02', '12-04'),
        ('开发', '登录模块', '陈晨', '12-04', '12-07'),
        ('', '订单接口', '李岚', '12-05', '12-08'),
        ('', '上线准备', '赵琳', '12-13', '12-15'),
    ]
    table.cell(1, 0).merge(table.cell(2, 0))
    table.cell(3, 0).merge(table.cell(5, 0))
    for r, row in enumerate(values):
        for c, value in enumerate(row):
            if not value:
                continue
            cell = table.cell(r, c)
            cell.vertical_anchor = MSO_ANCHOR.MIDDLE
            cell.fill.solid()
            cell.fill.fore_color.rgb = RGBColor.from_string('193650' if not r else 'DCECEB' if not c else 'F1F6FA' if r % 2 else 'FFFFFF')
            for part in (('订单', '接口') if value == '订单接口' else (value,)):
                run = cell.text_frame.paragraphs[0].add_run()
                run.text = part
                run.font.name, run.font.size = 'Arial', Pt(18 if not r or c < 3 else 17)
                run.font.bold = not r or not c or part == '接口'
                run.font.color.rgb = RGBColor.from_string('FFFFFF' if not r else '193650')
    deck.save(file)


def training_deck(file):
    from pptx.dml.color import RGBColor
    from pptx.oxml.xmlchemy import OxmlElement
    from pptx.util import Inches, Pt

    deck = Presentation()
    deck.slide_width, deck.slide_height = Inches(13.333), Inches(7.5)

    def label(slide, name, text, x, y, w, size, color, bold=False, bullet=False):
        shape = slide.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(.58 if size < 32 else 1))
        shape.name = name
        p = shape.text_frame.paragraphs[0]
        if bullet:
            props = p._p.get_or_add_pPr()
            props.set('marL', str(Inches(.33)))
            props.set('indent', str(-Inches(.29)))
            item = OxmlElement('a:buChar')
            item.set('char', '•')
            props.append(item)
        run = p.add_run()
        run.text = text
        run.font.name = 'Arial'
        run.font.size = Pt(size)
        run.font.bold = bold
        run.font.color.rgb = RGBColor.from_string(color)

    pages = [
        ('新员工入职培训', ('青禾科技 · 人力与组织发展', '欢迎加入团队｜2026 年 11 月')),
        ('课程议程', ('认识公司与各业务团队', '了解组织架构和协作流程', '交流答疑与入职行动')),
        ('公司介绍｜我们是谁', ('我们为零售客户提供库存与履约软件', '产品、交付与客户成功三支团队共同服务客户')),
        ('公司介绍｜组织架构', ('总经理办公室', '产品研发部  ·  客户交付部  ·  人力与组织发展部', '入职第一周请先联系直属主管与带教伙伴')),
        ('备用：历史数据', ('2024 年：服务 38 家客户，上线 12 个项目', '2025 年：服务 52 家客户，上线 17 个项目')),
        ('问答', ('有哪些流程希望我们再演示一遍？', '培训结束后可在入职群提交未解决的问题。')),
    ]
    for index, (title, body) in enumerate(pages):
        slide = deck.slides.add_slide(deck.slide_layouts[6])
        label(slide, 'Slide title', title, .85, 1.02, 11.7, 39, '142F45', True)
        label(slide, 'Training label', '青禾科技   /   人才发展', .88, .52, 10.7, 16, '0A776D', True)
        for row, text in enumerate(body):
            label(slide, ('Agenda item ' if index == 1 else 'Content ') + str(row + 1), text, .92, 2.63 + row * .82,
                  11.2, 22, '304E62', bullet=index == 1)
        label(slide, 'Slide footer', f'新员工培训  /  {index + 1:02d}', .88, 6.71, 10.7, 14, '577484')
    deck.save(file)


def budget_supplier(file):
    from openpyxl.workbook.defined_name import DefinedName
    from openpyxl.worksheet.table import Table, TableFormula, TableStyleInfo

    book = Workbook()
    detail = book.active
    detail.title = '预算明细'
    detail.append(['部门', '供应商', '项目', '预算金额', '备注'])
    departments = ['信息技术', '行政管理', '客户服务', '市场运营']
    suppliers = ['远川办公', '启明咨询', '安和服务', '诚达设备']
    projects = ['设备维护', '服务续约', '办公物资', '系统升级', '人员培训']
    for i in range(20):
        detail.append([departments[i % 4], '华信科技' if i in (1, 3, 5, 8, 13, 16) else suppliers[i % 4],
                       f'{projects[i // 4]} · {i % 4 + 1:02d}', 3400 + i * 615 + i % 3 * 125,
                       '已取消' if i in (3, 11) else '华信科技补充报价' if i in (4, 14) else '已纳入预算'])
    detail.append(['预算总额', None, None, '=SUBTOTAL(109,预算表[预算金额])'])
    table = Table(displayName='预算表', ref='A1:E22', totalsRowCount=1, totalsRowShown=True)
    table._initialise_columns()
    for column, cell in zip(table.tableColumns, detail[1]):
        column.name = cell.value
    table.tableColumns[0].totalsRowLabel = '预算总额'
    table.tableColumns[3].totalsRowFunction = 'custom'
    table.tableColumns[3].totalsRowFormula = TableFormula(attr_text='SUBTOTAL(109,预算表[预算金额])')
    table.autoFilter.ref = 'A1:E21'
    table.tableStyleInfo = TableStyleInfo(name='TableStyleMedium2', showRowStripes=True)
    detail.add_table(table)
    book.defined_names.add(DefinedName('预算合计', attr_text='SUM(预算表[预算金额])'))
    summary = book.create_sheet('汇总')
    summary.append(['部门', '年度预算'])
    for i, department in enumerate(departments, 2):
        summary.append([department, f'=SUMIF(预算表[部门],A{i},预算表[预算金额])'])
    summary.append(['合计', '=预算合计'])
    summary['A8'], summary['B8'] = '重点供应商', '华信科技'
    for sheet, widths, money in ((detail, (16, 18, 23, 17, 25), 'D'), (summary, (18, 18), 'B')):
        for letter, width in zip('ABCDE', widths):
            sheet.column_dimensions[letter].width = width
        for cell in sheet[1]:
            cell.font = Font(name='Arial', bold=True, color='FFFFFFFF')
            cell.fill = PatternFill('solid', fgColor='FF25486A')
        for row in range(2, sheet.max_row + 1):
            if isinstance(sheet[f'{money}{row}'].value, (int, float)) or sheet[f'{money}{row}'].data_type == 'f':
                sheet[f'{money}{row}'].number_format = '#,##0.00'
    book.save(file)


def sales_review(file):
    from io import BytesIO
    from PIL import Image, ImageDraw
    from pptx.chart.data import CategoryChartData
    from pptx.enum.chart import XL_CHART_TYPE, XL_LEGEND_POSITION

    deck = Presentation()
    deck.slide_width, deck.slide_height = Pt(960), Pt(540)
    cover, sales, details, appendix = [deck.slides.add_slide(deck.slide_layouts[6]) for _ in range(4)]

    def textbox(slide, text, x, y, width, height, size, color='17365D', bold=False):
        shape = slide.shapes.add_textbox(Pt(x), Pt(y), Pt(width), Pt(height))
        run = shape.text_frame.paragraphs[0].add_run()
        run.text, run.font.size, run.font.bold = text, Pt(size), bold
        run.font.color.rgb = RGBColor.from_string(color)

    textbox(cover, '青禾零售 · 11 月销售复盘', 55, 150, 850, 70, 38, bold=True)
    textbox(cover, '销售运营部  /  2026年11月', 55, 235, 700, 45, 21)
    textbox(cover, '公司官网', 55, 420, 215, 42, 20, '196B72')
    textbox(sales, '区域业绩', 55, 28, 840, 56, 32, bold=True)
    data = CategoryChartData()
    data.categories = ['华东', '华南', '华北', '西南']
    data.add_series('10月', [102, 86, 79, 52])
    data.add_series('11月', [120, 91, 82, 60])
    chart = sales.shapes.add_chart(XL_CHART_TYPE.COLUMN_CLUSTERED, Pt(64), Pt(102), Pt(832), Pt(376), data).chart
    chart.has_title = True
    chart.chart_title.text_frame.text = '各区域销售额（万元）'
    chart.has_legend = True
    chart.legend.position = XL_LEGEND_POSITION.BOTTOM
    # Use the axis sides generated by PowerPoint for a horizontal category axis.
    chart.category_axis._element.xpath('c:axPos')[0].set('val', 'b')
    chart.value_axis._element.xpath('c:axPos')[0].set('val', 'l')
    textbox(details, '数据口径', 55, 28, 840, 56, 32, bold=True)
    textbox(details, '销售额按已确认订单统计，金额单位为万元。', 55, 135, 850, 52, 22)
    textbox(details, '详细数据见附录', 55, 235, 430, 53, 25, '196B72')
    logo = Image.new('RGB', (200, 80), '#196B72')
    art = ImageDraw.Draw(logo)
    art.ellipse((22, 12, 78, 68), fill='#AEE3A5')
    art.polygon([(36, 49), (66, 24), (61, 57)], fill='#196B72')
    art.text((92, 33), 'QINGHE', fill='white')
    stream = BytesIO(); logo.save(stream, format='PNG'); stream.seek(0)
    details.shapes.add_picture(stream, Pt(730), Pt(412), Pt(160))
    textbox(appendix, '附录', 55, 28, 840, 56, 32, bold=True)
    textbox(appendix, '订单纳入规则', 55, 100, 840, 40, 22)
    rows = [['订单状态', '统计处理'], ['月内已确认', '计入当月'], ['取消或退货', '按月末状态剔除'], ['待复核', '次月确认后补录']]
    table = appendix.shapes.add_table(len(rows), 2, Pt(63), Pt(167), Pt(830), Pt(230)).table
    for row, values in enumerate(rows):
        for col, value in enumerate(values):
            run = table.cell(row, col).text_frame.paragraphs[0].add_run()
            run.text, run.font.size, run.font.bold = value, Pt(20), row == 0
    deck.save(file)


def monthly_schedule(file):
    from datetime import datetime

    book = Workbook()
    sheet = book.active
    sheet.title = '月度排班'
    sheet.append(['值班日期', '早班', '晚班', '班次数'])
    for month in range(1, 13):
        sheet.append([datetime(2026, month, 15) if month <= 2 else None,
                      ('林悦', '陈晨', '周宁')[month % 3], ('赵雨', '宋雪')[month % 2],
                      f'=COUNTA(B{month + 1}:C{month + 1})'])
    for column, width in zip('ABCDE', (18, 14, 14, 12, 18)):
        sheet.column_dimensions[column].width = width
    header = Font(bold=True, color='FFFFFFFF')
    fill = PatternFill('solid', fgColor='FF25486A')
    for cell in sheet[1]:
        cell.font, cell.fill = header, fill
    for cell in sheet['A'][1:]:
        cell.number_format = 'yyyy-mm-dd'
    book.create_sheet('说明')['A1'] = '每月十五日安排两班，有变动请联系运营组。'
    book.save(file.with_name('v1.xlsx'))
    sheet['E1'] = '现场负责人'
    sheet['E1'].font, sheet['E1'].fill = header, fill
    for month in range(1, 13):
        sheet.cell(month + 1, 1).value = datetime(2026, month, 15)
        sheet.cell(month + 1, 5).value = '何静' if month % 2 else '许帆'
    book.save(file.with_name('v2.xlsx'))
    for coordinate in ('B4', 'C6', 'B9', 'C11'):
        sheet[coordinate].value = None
    for cell in sheet['E']:
        cell.value = None
    book.save(file)


def purchase_orders(file):
    book = Workbook()
    page = book.active
    page.title = '采购明细'
    page.append(['订单号', '供应商', '品类', '数量', '单价', '下单日期'])
    suppliers = ['青禾办公', '华兴供应', '海川实业', '星野贸易']
    categories = ['办公用品', '包装耗材', '设备配件']
    for i in range(18):
        page.append([f'PO-2611-{81+i:03d}', suppliers[(i + i//8) % 4], categories[i % 3],
                     3 + i * 13 % 38, 12.5 + i * 17 % 94, date(2026, 11, 3) + timedelta(days=i)])
        page[f'E{i+2}'].number_format = '#,##0.00'
        page[f'F{i+2}'].number_format = 'yyyy-mm-dd'
    for col, width in zip('ABCDEFG', (18, 17, 17, 10, 12, 16, 14)):
        page.column_dimensions[col].width = width
    book.create_sheet('汇总')
    book.save(file)


def customer_followup(file):
    from openpyxl.comments import Comment
    from openpyxl.worksheet.filters import AutoFilter
    from openpyxl.worksheet.table import Table, TableColumn, TableFormula, TableStyleInfo

    book = Workbook()
    page = book.active
    page.title = '2026 华东'
    headers = ['客户', '负责人', '金额', '阶段', '备用', '金额万元']
    page.append(headers)
    for name, owner, amount, stage, spare in [
        ('海棠商贸', '陈晨', 258000, '方案', '补寄材料'),
        ('北辰零售', '方宁', 415000, '报价', None),
        ('青禾供应链', '林悦', 207000, '接洽', '优先回访'),
        ('澄江科技', '赵雨', 376000, '方案', None),
        ('远川实业', '宋雪', 286000, '接洽', None),
        ('嘉禾便利', '许帆', 335000, '报价', '确认排期'),
        ('星浦电气', '何静', 222000, '方案', None),
        ('松涛电子', '周宁', 306000, '报价', None),
    ]:
        page.append([name, owner, amount, stage, spare, '=跟进表[[#This Row],[金额]]/10000'])
        page.cell(page.max_row, 3).number_format = '#,##0'
    page.append(['合计', None, '=SUBTOTAL(109,跟进表[金额])'])
    page['C10'].number_format = '#,##0'
    for row, note in [(2, '周三补寄选型材料'), (4, '下周确认预算范围'), (7, '复核首批门店排期')]:
        page[f'A{row}'].comment = Comment(note, '销售运营')
    for row, slug in [(3, 'beichen'), (8, 'xingpu')]:
        page[f'A{row}'].hyperlink = f'https://example.com/accounts/{slug}'
    columns = [TableColumn(id=i, name=name) for i, name in enumerate(headers, 1)]
    columns[0].totalsRowLabel = '合计'
    columns[2].totalsRowFunction = 'sum'
    columns[-1].calculatedColumnFormula = TableFormula(attr_text='[@金额]/10000')
    page.add_table(Table(displayName='跟进表', ref='A1:F10', totalsRowCount=1, totalsRowShown=True,
                         autoFilter=AutoFilter(ref='A1:F9'), tableColumns=columns,
                         tableStyleInfo=TableStyleInfo(name='TableStyleMedium2', showRowStripes=True)))
    for col, width in zip('ABCDEF', (17, 12, 14, 11, 15, 14)):
        page.column_dimensions[col].width = width
    chart = BarChart(type='col', grouping='clustered', overlap=0, gapWidth=70)
    chart.title = '客户跟进金额'
    chart.legend = None
    chart.x_axis.axPos, chart.y_axis.axPos = 'b', 'l'
    chart.x_axis.delete = chart.y_axis.delete = False
    chart.add_data(Reference(page, min_col=3, min_row=1, max_row=9), titles_from_data=True)
    chart.series[0].cat = AxDataSource(strRef=StrRef(f="'2026 华东'!$A$2:$A$9"))
    page.add_chart(chart, 'H2')
    book.create_sheet('说明')['A1'] = '金额以人民币元计，供周会确认跟进优先级。'
    book.save(file)


if __name__ == '__main__':
    {'sales': sales, 'weekly-orders': weekly_orders, 'quarterly-cost': quarterly_cost, 'expense-review': expense_review, 'ops-dashboard': ops_dashboard, 'report': report, 'weekly': weekly,
     'client-review': client_review, 'kickoff-process': kickoff_process, 'weekly-status-table': weekly_status_table,
     'market-report': market_report, 'contract-review': contract_review, 'sales-tracker': sales_tracker, 'launch-text-polish': launch_text_polish, 'service-contract': service_contract, 'docx-onboarding': docx_onboarding, 'annual-report': annual_report, 'framework-agreement': framework_agreement, 'quotation': quotation, 'onboarding': onboarding, 'purchase-orders': purchase_orders,
     'qbr-rebrand': qbr_rebrand, 'teambuilding': teambuilding, 'sales-review': sales_review, 'budget-supplier': budget_supplier, 'training-deck': training_deck, 'project-schedule': project_schedule, 'monthly-schedule': monthly_schedule, 'customer-followup': customer_followup}[sys.argv[1]](Path(sys.argv[2]), *sys.argv[3:])
