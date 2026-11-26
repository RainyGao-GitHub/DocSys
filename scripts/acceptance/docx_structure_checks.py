"""Generate and independently inspect the quarterly report used for Word acceptance."""
import argparse
import json
from pathlib import Path
from zipfile import ZipFile
from docx import Document
from docx.oxml.ns import qn
from docx.shared import Pt, RGBColor
from lxml import etree

TITLE = '青禾云服务第三季度运营报告'
HEADINGS = ['一、季度概览', '二、服务质量', '三、成本与费用', '四、风险与应对', '五、下季度计划']
QUOTE = '本季度服务器费用为18.6万元。'
COMMENT = '请财务确认金额'
REPLY = '已核对采购台账，金额属实。'
FONT = 'WenQuanYi Zen Hei'
COLOR = '17365D'


def fixture(file):
    doc = Document()
    doc.add_heading(TITLE, 0)
    for heading, text in zip(HEADINGS, ['签约客户达到32家。', '核心服务可用率为99.95%。',
            QUOTE + '数据库续费已列入下季预算。', '保留两周应急容量。', '优先完成华东机房迁移。']):
        doc.add_heading(heading, 1)
        doc.add_paragraph(text)
    table = doc.add_table(2, 2)
    table.style = 'Table Grid'
    for row, values in zip(table.rows, [('事项', '负责人'), ('机房巡检', '林凡')]):
        for cell, value in zip(row.cells, values):
            cell.text = value
    doc.add_paragraph('内部资料，请勿外传。').runs[0].italic = True
    normal = doc.styles['Heading 1'].font
    normal.name = 'Arial'
    normal.size = Pt(14)
    normal.color.rgb = RGBColor.from_string('365F91')
    doc.save(file)


def inspect(file):
    doc = Document(file)
    style, = [s for s in doc.styles if s.name.casefold() == 'heading 1']
    rpr = style.element.xpath('./w:rPr')[0]
    fonts = rpr.xpath('./w:rFonts')[0]
    with ZipFile(file) as archive:
        names = set(archive.namelist())
        root = etree.fromstring(archive.read('word/document.xml'))
        body = root.find(qn('w:body'))
        fields = []
        bookmarks = [node.get(qn('w:name')) for node in root.iter(qn('w:bookmarkStart'))]
        for index, child in enumerate(body):
            codes = ''.join(node.text or '' for node in child.iter(qn('w:instrText')))
            if codes.lstrip().startswith('TOC '):
                fields.append(dict(index=index, code=codes, text=''.join(node.text or '' for node in child.iter(qn('w:t'))),
                                   fieldTypes=[node.get(qn('w:fldCharType')) for node in child.iter(qn('w:fldChar'))]))
        anchored, active = {}, set()
        for node in root.iter():
            identifier = node.get(qn('w:id'))
            if node.tag == qn('w:commentRangeStart'):
                active.add(identifier)
                anchored[identifier] = ''
            elif node.tag == qn('w:commentRangeEnd'):
                active.discard(identifier)
            elif node.tag == qn('w:t'):
                for key in active:
                    anchored[key] += node.text or ''
        comments = []
        if 'word/comments.xml' in names:
            for node in etree.fromstring(archive.read('word/comments.xml')).iter(qn('w:comment')):
                comments.append(dict(author=node.get(qn('w:author')), text=''.join(t.text or '' for t in node.iter(qn('w:t'))),
                                     anchor=anchored.get(node.get(qn('w:id'))),
                                     paragraphId=next((p.get('{http://schemas.microsoft.com/office/word/2010/wordml}paraId') for p in node.iter(qn('w:p'))), None)))
        reply_links = []
        if 'word/commentsExtended.xml' in names:
            ns = '{http://schemas.microsoft.com/office/word/2012/wordml}'
            reply_links = [[n.get(ns + 'paraId'), n.get(ns + 'paraIdParent')] for n in etree.fromstring(archive.read('word/commentsExtended.xml')) if n.get(ns + 'paraIdParent')]
    return dict(paragraphs=[[p.text, p.style.name.casefold(), [[r.text,r.italic,r.bold,r.font.name] for r in p.runs if r.text]] for p in doc.paragraphs],
                tables=[[[cell.text for cell in row.cells] for row in table.rows] for table in doc.tables],
                headingStyle=dict(font=style.font.name, eastAsia=fonts.get(qn('w:eastAsia')), size=style.font.size.pt,
                                  sizeCs=int(rpr.xpath('./w:szCs')[0].get(qn('w:val'))) / 2,
                                  color=str(style.font.color.rgb)), fields=fields, bookmarks=bookmarks, comments=comments, replyLinks=reply_links)


def comparable(paragraphs):
    # Comment markers can split equivalent runs. Compare per-character properties.
    return [[text, style, [[ch, *properties] for run, *properties in runs for ch in run]] for text, style, runs in paragraphs]


def verify(before, after, original=False, font=None, color=None, reply=False, size=16):
    source, actual = inspect(before), inspect(after)
    checks = dict(body=comparable(source['paragraphs']) == comparable(actual['paragraphs']), tables=source['tables'] == actual['tables'])
    target = dict(source['headingStyle'])
    if not original:
        if size is not None:
            target['size'] = target['sizeCs'] = size
        if font:
            target.update(font=font, eastAsia=font)
        if color:
            target['color'] = color
    checks['headingStyle'] = actual['headingStyle'] == target
    fields = actual['fields']
    checks['nativeToc'] = not fields if original else len(fields) == 1 and fields[0]['index'] == 1 and all(
        value in fields[0]['fieldTypes'] for value in ['begin','separate','end']) and all(heading in fields[0]['text'] for heading in HEADINGS)
    checks['bookmarks'] = actual['bookmarks'] == source['bookmarks'] if original else set(source['bookmarks']).issubset(actual['bookmarks'])
    comments = actual['comments']
    checks['comment'] = not comments if original else len(comments) == (2 if reply else 1) and comments[0]['text'] == COMMENT and comments[0]['anchor'] == QUOTE and bool(comments[0]['author'])
    if reply and not original:
        checks['reply'] = len(comments) == 2 and comments[1]['text'] == REPLY and bool(comments[1]['author']) and [comments[1]['paragraphId'],comments[0]['paragraphId']] in actual['replyLinks']
    return dict(passed=all(checks.values()), checks=checks, facts=actual)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--generate', type=Path)
    parser.add_argument('--before', type=Path)
    parser.add_argument('--after', type=Path)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--expect-original', action='store_true')
    parser.add_argument('--expect-font')
    parser.add_argument('--expect-color')
    parser.add_argument('--expect-reply', action='store_true')
    args = parser.parse_args()
    if args.generate:
        fixture(args.generate)
        return 0
    result = verify(args.before, args.after, args.expect_original, args.expect_font, args.expect_color, args.expect_reply)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    return 0 if result['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
