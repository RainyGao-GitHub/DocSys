"""Independent themed-DOCX roundtrip and authored-loss negatives."""
import argparse
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS, check_docx_numbering, check_original

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('case_folder', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
w = '{' + NS['w'] + '}'
results = []

def run(label, file, expected, original=False):
    checks, facts = (check_original('docx-numbering', args.case_folder/'source.docx', file) if original
                     else check_docx_numbering(args.case_folder/'source.docx', file))
    actual = bool(checks) and all(checks.values())
    results.append({'case':label, 'passed':actual == expected, 'expectedPass':expected, 'checks':checks, 'facts':facts})

with zipfile.ZipFile(args.case_folder/'edited.docx') as z:
    saved = {name:z.read(name) for name in z.namelist()}

def mutate(label, part, update, expected=False):
    data = dict(saved)
    root = E.fromstring(data[part]); update(root)
    data[part] = E.tostring(root, encoding='UTF-8', xml_declaration=True)
    path = args.output/(label+'.docx')
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        for name, value in data.items(): z.writestr(name, value)
    run(label, path, expected)

for stage in ('edited', 'reopened', 'restored'):
    run(stage, args.case_folder/(stage+'.docx'), True, stage == 'restored')
mutate('theme-latin-font', 'word/theme/theme1.xml', lambda r:r.find('.//a:minorFont/a:latin', NS).set('typeface','Courier New'))
mutate('theme-script-font', 'word/theme/theme1.xml', lambda r:r.find('.//a:majorFont/a:font', NS).set('typeface','Wrong font'))
def remove_scripts(root):
    for family in root.findall('.//a:majorFont', NS):
        for node in family.findall('a:font', NS): family.remove(node)
mutate('lost-script-fonts', 'word/theme/theme1.xml', remove_scripts)
mutate('theme-color-channel', 'word/theme/theme1.xml', lambda r:r.find('.//a:accent2/a:srgbClr', NS).set('val','C0504E'))
mutate('theme-3d-angle', 'word/theme/theme1.xml', lambda r:r.find('.//a:lightRig/a:rot', NS).set('rev','0'))
mutate('theme-bevel', 'word/theme/theme1.xml', lambda r:r.find('.//a:bevelT', NS).set('w','1'))
def remove_scene(root):
    for style in root.findall('.//a:effectStyle', NS):
        for node in style.findall('a:scene3d', NS): style.remove(node)
mutate('lost-3d-scene', 'word/theme/theme1.xml', remove_scene)
mutate('gradient-range', 'word/theme/theme1.xml', lambda r:r.find('.//a:fillToRect', NS).set('t','0'))
mutate('gradient-rotation', 'word/theme/theme1.xml', lambda r:r.find('.//a:gradFill', NS).set('rotWithShape','0'))
def tint(root):
    next(n for n in root.findall('.//w:color', NS) if n.get(w+'themeTint')).set(w+'themeTint','7F')
mutate('tint-unit', 'word/document.xml', tint)
def font_reference(root):
    next(n for n in root.findall('.//w:rFonts', NS) if n.get(w+'asciiTheme')).set(w+'asciiTheme','majorHAnsi')
mutate('font-reference', 'word/document.xml', font_reference)
def cached_font(root):
    for node in root.findall('.//w:rFonts', NS):
        if node.get(w+'asciiTheme'): node.set(w+'ascii','Ignored cache')
mutate('ignored-literal-font', 'word/document.xml', cached_font, True)
def nondefault_map(root):
    root.find('w:clrSchemeMapping', NS).set(w+'accent1','accent2')
mutate('color-map-change', 'word/settings.xml', nondefault_map)
report = {'passed':all(r['passed'] for r in results), 'count':len(results), 'cases':results}
(args.output/'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2))
print(json.dumps({'passed':report['passed'], 'count':len(results), 'unexpected':[r['case'] for r in results if not r['passed']]}))
raise SystemExit(0 if report['passed'] else 1)
