"""Verify saved Word links/defaults and reject content or formatting loss."""
import argparse
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS, check_docx_numbering, check_original

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('matrix', type=Path)
parser.add_argument('output', type=Path)
parser.add_argument('--retry', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
w = '{' + NS['w'] + '}'
r = '{' + NS['r'] + '}'
cases = []

def check(name, source, file, expected, restored=False):
    checks, facts = (check_original('docx-numbering', source, file) if restored
                     else check_docx_numbering(source, file))
    passed = bool(checks) and all(checks.values())
    cases.append({'case':name, 'expectedPass':expected, 'passed':passed == expected, 'facts':facts})

def mutate(fixture, name, part, change):
    folder = (args.retry / fixture if args.retry and (args.retry / fixture / 'restored.docx').exists() else args.matrix / fixture)
    with zipfile.ZipFile(folder / 'edited.docx') as z:
        data = {n:z.read(n) for n in z.namelist()}
    root = E.fromstring(data[part]); change(root)
    data[part] = E.tostring(root, encoding='utf-8', xml_declaration=True)
    file = args.output / (name + '.docx')
    with zipfile.ZipFile(file, 'w', zipfile.ZIP_DEFLATED) as z:
        for n, content in data.items(): z.writestr(n, content)
    check(name, folder/'source.docx', file, False)

for original in sorted(args.matrix.glob('word-*')):
    folder = args.retry / original.name if args.retry and (args.retry / original.name / 'restored.docx').exists() else original
    for stage in ('edited', 'reopened', 'restored'):
        check(folder.name+'-'+stage, folder/'source.docx', folder/(stage+'.docx'), True, stage=='restored')

def url(root):
    next(n for n in root if n.get('Type', '').endswith('/hyperlink')).set('Target', 'https://example.com/wrong')

mutate('word-external-link', 'changed-url', 'word/_rels/document.xml.rels', url)
mutate('word-external-link', 'missing-relationship', 'word/document.xml',
       lambda root: root.find('.//w:hyperlink', NS).set(r+'id','missing'))
mutate('word-internal-link', 'changed-anchor', 'word/document.xml',
       lambda root: root.find('.//w:hyperlink', NS).set(w+'anchor','Wrong'))
def remove_bookmark(root):
    for parent in root.iter():
        for child in list(parent):
            if child.tag in (w+'bookmarkStart',w+'bookmarkEnd'): parent.remove(child)
mutate('word-internal-link', 'removed-bookmark', 'word/document.xml', remove_bookmark)
mutate('word-external-link', 'changed-tooltip', 'word/document.xml',
       lambda root: root.find('.//w:hyperlink', NS).set(w+'tooltip','Wrong help'))
def spaces(root):
    node = root.find('.//w:hyperlink/w:r/w:t', NS)
    node.text = node.text.replace('　',' ').replace(' ',' ')
mutate('word-link-unicode', 'lost-unicode-spaces', 'word/document.xml', spaces)
def defaults(root):
    for style in root.findall('w:style', NS):
        if style.get(w+'type') == 'paragraph':
            style.set(w+'default','1' if style.find('w:name',NS).get(w+'val') == 'Normal' else '0')
mutate('word-default-false', 'wrong-default-style', 'word/styles.xml', defaults)
mutate('word-default-false', 'lost-language', 'word/styles.xml',
       lambda root: root.find('w:docDefaults/w:rPrDefault/w:rPr',NS).remove(root.find('w:docDefaults/w:rPrDefault/w:rPr/w:lang',NS)))
mutate('word-budget-mixed-runs', 'changed-run-format', 'word/document.xml',
       lambda root: next(p for p in root.findall('.//w:p',NS) if ''.join(n.text or '' for n in p.findall('.//w:t',NS)) == '预算上限：15000元。').find('w:r/w:rPr/w:b',NS).set(w+'val','0'))
report = {'passed':all(c['passed'] for c in cases), 'count':len(cases), 'cases':cases}
(args.output/'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2))
print(json.dumps({'passed':report['passed'], 'count':len(cases), 'unexpected':[c['case'] for c in cases if not c['passed']]}))
raise SystemExit(0 if report['passed'] else 1)
