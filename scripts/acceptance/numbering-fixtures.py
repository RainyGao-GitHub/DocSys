"""Generate numbering inheritance variants from an independently authored business DOCX."""
import argparse
import copy
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser = argparse.ArgumentParser()
parser.add_argument('source', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=True)
W = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
ns = {'w': W}
q = lambda name: '{' + W + '}' + name
with zipfile.ZipFile(args.source) as archive:
    original = {name: archive.read(name) for name in archive.namelist()}
manifest = []

def create(name, update):
    data = dict(original)
    doc = E.fromstring(data['word/document.xml'])
    numbering = E.fromstring(data['word/numbering.xml'])
    styles = E.fromstring(data['word/styles.xml'])
    paragraphs = doc.xpath('.//w:p[w:pPr/w:numPr]', namespaces=ns)
    num_id = paragraphs[0].find('w:pPr/w:numPr/w:numId', ns).get(q('val'))
    num = numbering.xpath('./w:num[@w:numId="' + num_id + '"]', namespaces=ns)[0]
    abstract_id = num.find('w:abstractNumId', ns).get(q('val'))
    abstract = numbering.xpath('./w:abstractNum[@w:abstractNumId="' + abstract_id + '"]', namespaces=ns)[0]
    update(paragraphs, num, abstract, styles)
    for part, tree in [('word/document.xml', doc), ('word/numbering.xml', numbering), ('word/styles.xml', styles)]:
        data[part] = E.tostring(tree, xml_declaration=True, encoding='UTF-8', standalone=True)
    target = args.output / (name + '.docx')
    with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as archive:
        for part, content in data.items(): archive.writestr(part, content)
    manifest.append({'id': name, 'format': 'docx', 'file': str(target.resolve()),
                     'textChange': {'before': '预算上限：12000元。', 'after': '预算上限：15000元。'}})

create('numbering-base', lambda *args: None)

def restart(paragraphs, num, abstract, styles):
    num.find('w:lvlOverride/w:startOverride', ns).set(q('val'), '5')
create('numbering-restart-five', restart)

def override(paragraphs, num, abstract, styles):
    entry = num.find('w:lvlOverride', ns)
    level = copy.deepcopy(abstract.find('w:lvl', ns))
    level.find('w:numFmt', ns).set(q('val'), 'upperRoman')
    level.find('w:lvlText', ns).set(q('val'), '%1)')
    level.find('w:pPr/w:ind', ns).set(q('left'), '1080')
    entry.append(level)
create('numbering-level-override', override)

def inherited(paragraphs, num, abstract, styles):
    style = E.SubElement(styles, q('style'), {q('type'): 'paragraph', q('styleId'): 'ActionList'})
    E.SubElement(style, q('name'), {q('val'): 'Action List'})
    E.SubElement(style, q('basedOn'), {q('val'): 'Normal'})
    pr = E.SubElement(style, q('pPr'))
    pr.append(copy.deepcopy(paragraphs[0].find('w:pPr/w:numPr', ns)))
    for paragraph in paragraphs:
        local = paragraph.find('w:pPr', ns)
        local.remove(local.find('w:numPr', ns))
        local.find('w:pStyle', ns).set(q('val'), 'ActionList')
create('numbering-style-inherited', inherited)

def levels(paragraphs, num, abstract, styles):
    for index, paragraph in enumerate(paragraphs):
        paragraph.find('w:pPr/w:numPr/w:ilvl', ns).set(q('val'), str(index % 3))
create('numbering-multiple-levels', levels)

def cancelled(paragraphs, num, abstract, styles):
    paragraphs[0].find('w:pPr/w:numPr/w:numId', ns).set(q('val'), '0')
create('numbering-disabled', cancelled)
for suffix in ('tab', 'space', 'nothing'):
    def suffix_variant(paragraphs, num, abstract, styles, value=suffix):
        for level in abstract.findall('w:lvl', ns): E.SubElement(level, q('suff'), {q('val'): value})
    create('numbering-suffix-' + suffix, suffix_variant)

(args.output/'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
print(json.dumps({'cases': len(manifest), 'manifest': str(args.output/'manifest.json')}))
