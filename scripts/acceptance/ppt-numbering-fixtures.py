"""Numbered business-slide variants, independently authored in OOXML."""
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
A = 'http://schemas.openxmlformats.org/drawingml/2006/main'
ns = {'a': A, 'p': 'http://schemas.openxmlformats.org/presentationml/2006/main'}
q = lambda name: '{' + A + '}' + name
with zipfile.ZipFile(args.source) as z:
    source = {name:z.read(name) for name in z.namelist()}
cases = []
for name, scheme, start, inherited in [
        ('decimal', 'arabicPeriod', 1, False), ('start-five', 'arabicPeriod', 5, False),
        ('roman', 'romanUcPeriod', 3, False), ('letters', 'alphaLcParenBoth', 2, False),
        ('chinese', 'ea1ChsPeriod', 3, False), ('inherited', 'arabicParenR', 4, True),
        ('levels', 'arabicPeriod', 1, False), ('disabled', 'arabicPeriod', 1, True),
        ('bullet-char', None, None, False)]:
    data = dict(source)
    root = E.fromstring(data['ppt/slides/slide2.xml'])
    body = root.findall('.//p:sp', ns)[1].find('p:txBody', ns)
    paragraphs = body.findall('a:p', ns)
    for i, p in enumerate(paragraphs):
        props = p.find('a:pPr', ns)
        if props is None: props = E.Element(q('pPr')); p.insert(0, props)
        for child in list(props):
            if E.QName(child).localname.startswith('bu'): props.remove(child)
        level = i % 3 if name == 'levels' else 0
        props.set('lvl', str(level)); props.set('marL', str((level + 1) * 342900)); props.set('indent', '-285750')
        target = props
        if inherited:
            style = body.find('a:lstStyle', ns)
            if style is None: style = E.Element(q('lstStyle')); body.insert(1, style)
            target = style.find('a:lvl1pPr', ns)
            if target is None: target = E.SubElement(style, q('lvl1pPr'))
        if i == 0 or not inherited:
            if scheme: E.SubElement(target, q('buAutoNum'), type=scheme, startAt=str(start))
            else: E.SubElement(target, q('buChar'), char='◆')
        if name == 'disabled' and i == 1: E.SubElement(props, q('buNone'))
    data['ppt/slides/slide2.xml'] = E.tostring(root, encoding='UTF-8', xml_declaration=True)
    path = args.output/('ppt-numbering-'+name+'.pptx')
    with zipfile.ZipFile(path,'w',zipfile.ZIP_DEFLATED) as z:
        for part, value in data.items(): z.writestr(part,value)
    cases.append({'id':'ppt-numbering-'+name,'format':'pptx','file':str(path.resolve()),
                  'textChange':{'slide':1,'shape':1,'text':'接口联调已复核。\n新增问题已登记。\n验收环境已就绪。'},'screenshotPage':2})
(args.output/'manifest.json').write_text(json.dumps(cases,ensure_ascii=False,indent=2))
print(json.dumps({'cases':len(cases),'manifest':str(args.output/'manifest.json')}))
