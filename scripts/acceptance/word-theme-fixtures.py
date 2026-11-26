"""Generate themed business DOCX copies with independent OOXML definitions."""
import argparse
import copy
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser = argparse.ArgumentParser()
parser.add_argument('source', type=Path)
parser.add_argument('theme_source', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
W = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
A = 'http://schemas.openxmlformats.org/drawingml/2006/main'
R = 'http://schemas.openxmlformats.org/package/2006/relationships'
C = 'http://schemas.openxmlformats.org/package/2006/content-types'
ns = {'w': W, 'a': A}
q = lambda name: '{' + W + '}' + name
with zipfile.ZipFile(args.source) as z:
    original = {name: z.read(name) for name in z.namelist()}
with zipfile.ZipFile(args.theme_source) as z:
    theme = E.fromstring(z.read('word/theme/theme1.xml'))
for family, latin in [('majorFont', 'Arial'), ('minorFont', 'Carlito')]:
    node = theme.find('a:themeElements/a:fontScheme/a:' + family, ns)
    node.find('a:latin', ns).set('typeface', latin)
    node.find('a:ea', ns).set('typeface', '宋体')
    node.find('a:cs', ns).set('typeface', 'Arial')
original['word/theme/theme1.xml'] = E.tostring(theme, encoding='UTF-8', xml_declaration=True)
relationships = E.fromstring(original['word/_rels/document.xml.rels'])
E.SubElement(relationships, '{' + R + '}Relationship', Id='rIdTheme',
             Type='http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme', Target='theme/theme1.xml')
original['word/_rels/document.xml.rels'] = E.tostring(relationships, encoding='UTF-8', xml_declaration=True)
types = E.fromstring(original['[Content_Types].xml'])
E.SubElement(types, '{' + C + '}Override', PartName='/word/theme/theme1.xml',
             ContentType='application/vnd.openxmlformats-officedocument.theme+xml')
original['[Content_Types].xml'] = E.tostring(types, encoding='UTF-8', xml_declaration=True)
manifest = []
for name, font, color, modifier, inherited in [
        ('major-accent', 'majorHAnsi', 'accent1', {}, False),
        ('minor-tint', 'minorHAnsi', 'accent2', {'themeTint': '80'}, False),
        ('major-shade', 'majorHAnsi', 'accent3', {'themeShade': 'BF'}, False),
        ('style-tint', 'majorHAnsi', 'accent1', {'themeTint': '80'}, True),
        ('theme-over-literal', 'majorHAnsi', 'accent4', {}, False)]:
    data = dict(original)
    document, styles = E.fromstring(data['word/document.xml']), E.fromstring(data['word/styles.xml'])
    p = next(p for p in document.findall('.//w:p', ns) if '预算上限：12000元。' == ''.join(p.itertext()))
    run = p.find('w:r', ns)
    props = run.find('w:rPr', ns)
    if props is None: props = E.SubElement(run, q('rPr'))
    for n in list(props):
        if n.tag in (q('rFonts'), q('color')): props.remove(n)
    fonts = E.SubElement(props, q('rFonts'), {q('asciiTheme'): font, q('hAnsiTheme'): font, q('eastAsia'): '宋体', q('cs'): 'Arial'})
    if name == 'theme-over-literal':
        fonts.set(q('ascii'), 'Courier New'); fonts.set(q('hAnsi'), 'Courier New')
    E.SubElement(props, q('color'), {q('val'): 'FF0000', q('themeColor'): color, **{q(k): v for k, v in modifier.items()}})
    if inherited:
        style = E.SubElement(styles, q('style'), {q('styleId'): 'Budget', q('type'): 'paragraph'})
        E.SubElement(style, q('name'), {q('val'): 'Budget'})
        E.SubElement(style, q('basedOn'), {q('val'): 'Normal'})
        style.append(copy.deepcopy(props))
        run.remove(props)
        p.find('w:pPr/w:pStyle', ns).set(q('val'), 'Budget')
    data['word/document.xml'] = E.tostring(document, encoding='UTF-8', xml_declaration=True)
    data['word/styles.xml'] = E.tostring(styles, encoding='UTF-8', xml_declaration=True)
    path = args.output / ('word-theme-' + name + '.docx')
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        for part, value in data.items(): z.writestr(part, value)
    manifest.append({'id': 'word-theme-' + name, 'format': 'docx', 'file': str(path.resolve()),
                     'textChange': {'before': '预算上限：12000元。', 'after': '预算上限：15000元。'}})
(args.output / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
print(json.dumps({'cases': len(manifest), 'manifest': str(args.output / 'manifest.json')}))
