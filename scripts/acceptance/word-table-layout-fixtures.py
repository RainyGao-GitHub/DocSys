"""Independent table layout and decoration cases for saved-file fidelity."""
import argparse
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser = argparse.ArgumentParser()
parser.add_argument('source', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
W = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
ns = {'w': W}
q = lambda name: '{' + W + '}' + name
with zipfile.ZipFile(args.source) as package:
    source = {name: package.read(name) for name in package.namelist()}
manifest = []
for name in ['cell-shading', 'cell-borders', 'table-borders', 'height-exact', 'height-minimum', 'cell-margins']:
    data = dict(source)
    doc = E.fromstring(data['word/document.xml'])
    table = doc.find('.//w:tbl', ns)
    row = table.findall('w:tr', ns)[1]
    cell = row.findall('w:tc', ns)[1]
    pr = cell.find('w:tcPr', ns)
    if pr is None:
        pr = E.Element(q('tcPr'))
        cell.insert(0, pr)
    if name == 'cell-shading':
        for old in pr.findall('w:shd', ns):
            pr.remove(old)
        E.SubElement(pr, q('shd'), {q('val'): 'clear', q('color'): 'auto', q('fill'): 'DDEEFF'})
    if name.endswith('borders'):
        parent = pr if name == 'cell-borders' else table.find('w:tblPr', ns)
        tag = 'tcBorders' if name == 'cell-borders' else 'tblBorders'
        for old in parent.findall('w:' + tag, ns):
            parent.remove(old)
        borders = E.SubElement(parent, q(tag))
        for edge in ['top', 'left', 'bottom', 'right'] + (['insideH', 'insideV'] if name == 'table-borders' else []):
            E.SubElement(borders, q(edge), {q('val'): 'single', q('sz'): '12', q('space'): '0', q('color'): '336699'})
    if name.startswith('height-'):
        row_pr = row.find('w:trPr', ns)
        if row_pr is None:
            row_pr = E.Element(q('trPr'))
            row.insert(0, row_pr)
        E.SubElement(row_pr, q('trHeight'), {q('val'): '720', q('hRule'): 'exact' if name == 'height-exact' else 'atLeast'})
    if name == 'cell-margins':
        margins = E.SubElement(pr, q('tcMar'))
        for edge, value in [('top', '160'), ('left', '200'), ('bottom', '180'), ('right', '220')]:
            E.SubElement(margins, q(edge), {q('w'): value, q('type'): 'dxa'})
        align = pr.find('w:vAlign', ns)
        if align is None:
            align = E.SubElement(pr, q('vAlign'))
        align.set(q('val'), 'center')
    data['word/document.xml'] = E.tostring(doc)
    file = args.output / (name + '.docx')
    with zipfile.ZipFile(file, 'w', zipfile.ZIP_DEFLATED) as package:
        for part, value in data.items():
            package.writestr(part, value)
    manifest.append({'id': 'table-' + name, 'format': 'docx', 'file': str(file),
                     'textChange': {'before': '预算上限：12000元。', 'after': '预算上限：15000元。'}})
(args.output / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
print(args.output)
