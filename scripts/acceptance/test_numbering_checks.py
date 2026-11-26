"""Regress a real numbered-DOCX save plus mutations that must never pass."""
import argparse
import copy
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS, check_docx_numbering, check_original

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('source', type=Path)
parser.add_argument('saved', type=Path)
parser.add_argument('restored', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
w = '{' + NS['w'] + '}'
with zipfile.ZipFile(args.saved) as archive:
    original = {name: archive.read(name) for name in archive.namelist()}
cases = []

def check(name, file, expected, original=False):
    checks, facts = (check_original('docx-numbering', args.source, file) if original
                     else check_docx_numbering(args.source, file))
    actual = bool(checks) and all(checks.values())
    cases.append({'case':name, 'expectedPass':expected, 'passed':actual == expected, 'checks':checks, 'facts':facts})

def mutate(name, part, change):
    data = dict(original)
    root = E.fromstring(data[part])
    change(root)
    data[part] = E.tostring(root, encoding='utf-8', xml_declaration=True)
    path = args.output / (name + '.docx')
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as archive:
        for key, value in data.items(): archive.writestr(key, value)
    check(name, path, False)

check('real-save', args.saved, True)
check('real-undo', args.restored, True, True)
mutate('number-start', 'word/numbering.xml', lambda r: r.find('w:num/w:lvlOverride/w:startOverride', NS).set(w+'val', '9'))
mutate('number-suffix', 'word/numbering.xml', lambda r: r.find('w:abstractNum/w:lvl/w:suff', NS).set(w+'val', 'space'))
mutate('number-font', 'word/numbering.xml', lambda r: r.find('w:abstractNum/w:lvl/w:rPr/w:rFonts', NS).set(w+'ascii', 'Courier New'))
mutate('number-indent', 'word/numbering.xml', lambda r: r.find('w:abstractNum/w:lvl/w:pPr/w:ind', NS).set(w+'left', '1800'))
mutate('unused-authored-level', 'word/numbering.xml', lambda r: r.findall('w:abstractNum/w:lvl', NS)[2].find('w:numFmt', NS).set(w+'val', 'upperRoman'))
mutate('list-disabled', 'word/document.xml', lambda r: r.find('.//w:numPr/w:numId', NS).set(w+'val', '0'))
def split(root):
    numbered = root.findall('.//w:numPr/w:numId', NS)
    numbered[1].set(w+'val', '900')
data = dict(original)
document = E.fromstring(data['word/document.xml']); split(document)
numbering = E.fromstring(data['word/numbering.xml'])
duplicate = copy.deepcopy(numbering.find('w:num', NS)); duplicate.set(w+'numId', '900'); numbering.append(duplicate)
data['word/document.xml'] = E.tostring(document); data['word/numbering.xml'] = E.tostring(numbering)
path = args.output / 'split-list.docx'
with zipfile.ZipFile(path, 'w') as archive:
    for key, value in data.items(): archive.writestr(key, value)
check('split-list', path, False)
def title_font(root):
    title = next(s for s in root.findall('w:style', NS) if s.find('w:name', NS).get(w+'val') == 'Title')
    title.find('w:rPr/w:rFonts', NS).set(w+'eastAsia', '黑体')
mutate('title-font', 'word/styles.xml', title_font)
mutate('body-text', 'word/document.xml', lambda r: setattr(r.find('.//w:t', NS), 'text', '错误标题'))
mutate('table-width', 'word/document.xml', lambda r: r.find('.//w:tblGrid/w:gridCol', NS).set(w+'w', '5000'))
mutate('section-margin', 'word/document.xml', lambda r: r.find('.//w:pgMar', NS).set(w+'left', '100'))
report = {'passed':all(c['passed'] for c in cases), 'count':len(cases), 'cases':cases}
(args.output/'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2))
print(json.dumps({'passed':report['passed'], 'count':len(cases), 'unexpected':[c['case'] for c in cases if not c['passed']]}))
raise SystemExit(0 if report['passed'] else 1)
