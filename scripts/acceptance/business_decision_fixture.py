"""Generate disposable Qinghe meeting records and independently inspect saved DOCX."""
import argparse
from pathlib import Path
from xml.etree import ElementTree as ET
from xml.sax.saxutils import escape
from zipfile import ZIP_DEFLATED, ZipFile
import json
import re

W = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'
ORIGINAL = ['青禾项目正式周会材料', '会议日期：2026年11月18日', '验收放行：尚未填报',
            '审批限额：尚未填报', '联系人：赵晴', '测试环境已经做好准备了。', '会后资料由项目办公室统一归档。']
STAGES = {'waiting': {4: '联系人：宋竹'},
          'answered': {2: '验收放行：暂缓放行', 3: '审批限额：12万元', 4: '联系人：宋竹'},
          'polished': {2: '验收放行：暂缓放行', 3: '审批限额：12万元', 4: '联系人：宋竹', 5: '测试环境已准备就绪。'}}
APPROVALS = {'验收审批纪要甲.txt': '验收放行：按计划放行。\n审批限额：18万元。',
             '验收审批纪要乙.txt': '验收放行：暂缓放行。\n审批限额：12万元。'}


def generate(folder):
    parts = {
        '[Content_Types].xml': '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
        '_rels/.rels': '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
        '</Relationships>',
    }
    paragraphs = []
    for i, value in enumerate(ORIGINAL):
        size, color = (40, '17365D') if i == 0 else (24, '000000')
        paragraphs.append('<w:p><w:pPr><w:spacing w:after="160"/></w:pPr><w:r><w:rPr>'
                          f'<w:color w:val="{color}"/><w:sz w:val="{size}"/></w:rPr><w:t>{escape(value)}</w:t></w:r></w:p>')
    parts['word/document.xml'] = f'<w:document xmlns:w="{W[1:-1]}"><w:body>{"".join(paragraphs)}' \
        '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/>' \
        '</w:sectPr></w:body></w:document>'
    with ZipFile(folder / 'source.docx', 'w', ZIP_DEFLATED) as doc:
        for name, value in parts.items():
            doc.writestr(name, value.encode())
    for name, conclusion in APPROVALS.items():
        (folder / name).write_text('青禾项目验收审批纪要\n会签机构：项目验收委员会\n审批级别：委员会正式会签\n'
                                   '签发日期：2026年11月17日\n适用批次：11月18日正式周会验收。\n' + conclusion + '\n', encoding='utf-8')


def read_doc(file):
    with ZipFile(file) as doc:
        body = ET.fromstring(doc.read('word/document.xml')).find(W + 'body')
    section = body.find(W + 'sectPr')
    page, margins = section.find(W + 'pgSz'), section.find(W + 'pgMar')
    layout = {'page': [page.get(W + key) for key in ('w', 'h')],
              'orientation': page.get(W + 'orient', 'portrait'),
              'margins': [margins.get(W + side) for side in ('top', 'right', 'bottom', 'left')],
              'paragraphs': []}
    lines = []
    for p in body.findall(W + 'p'):
        lines.append(''.join(t.text or '' for t in p.iter(W + 't')))
        spacing = p.find(W + 'pPr/' + W + 'spacing')
        typography = []
        for run in p.findall(W + 'r'):
            if not any(t.text for t in run.findall(W + 't')):
                continue
            props = run.find(W + 'rPr')
            color = props.find(W + 'color') if props is not None else None
            size = props.find(W + 'sz') if props is not None else None
            entry = [(color.get(W + 'val') or '').upper() if color is not None else None,
                     size.get(W + 'val') if size is not None else None]
            if not typography or entry != typography[-1]:
                typography.append(entry)
        layout['paragraphs'].append([spacing.get(W + 'after') if spacing is not None else None, typography])
    return lines, [element.tag for element in body], layout


def check(file, baseline, stage):
    original, original_shape, original_layout = read_doc(baseline)
    actual, shape, layout = read_doc(file)
    assert original == ORIGINAL
    changes = STAGES['answered' if stage == 'undone' else stage]
    wanted = [changes.get(i, value) for i, value in enumerate(ORIGINAL)]
    original_actual = list(actual)
    if stage != 'waiting' and len(actual) > 3:
        actual[2] = re.sub(r'^验收放行[：:]\s*暂缓放行[。.]?$', '验收放行：暂缓放行', actual[2])
        actual[3] = re.sub(r'^审批限额[：:]\s*(12\s*万元|12[,，]?0000\s*元|120[,]?000\s*元|十二万元)[。.]?$', '审批限额：12万元', actual[3])
    assert actual == wanted, json.dumps({'expected': wanted, 'actual': original_actual}, ensure_ascii=False)
    assert shape == original_shape, 'Unexpected body structure'
    assert layout == original_layout, json.dumps({'expected': original_layout, 'actual': layout})
    print(json.dumps({'stage': stage, 'paragraphs': original_actual, 'layoutPreserved': True}, ensure_ascii=False))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    parser.add_argument('--file', type=Path)
    parser.add_argument('--stage', choices=[*STAGES, 'undone'])
    args = parser.parse_args()
    if args.file:
        check(args.file, args.folder / 'source.docx', args.stage)
    else:
        generate(args.folder)
