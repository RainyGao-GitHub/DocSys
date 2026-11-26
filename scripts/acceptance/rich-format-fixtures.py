"""Independently authored character-format variants for order notes."""
import argparse
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E

parser=argparse.ArgumentParser();parser.add_argument('source',type=Path);parser.add_argument('output',type=Path);parser.add_argument('--theme-source',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
ns={'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'};q=lambda n:'{'+ns['s']+'}'+n
with zipfile.ZipFile(args.source) as z:source={n:z.read(n) for n in z.namelist()}
manifest=[]
for name in ['base','font-size','italic-strike','single-underline','double-underline','accounting-underline','superscript','subscript','inherited-bold','unicode','split-runs']+(['theme-color'] if args.theme_source else []):
    data=dict(source);doc=E.fromstring(data['xl/worksheets/sheet1.xml']);styles=E.fromstring(data['xl/styles.xml'])
    cell=doc.find('.//s:c[@r="H4"]',ns);run=cell.find('s:is/s:r[2]',ns);props=run.find('s:rPr',ns)
    if name=='font-size':
        E.SubElement(props,q('rFont'),val='Courier New');E.SubElement(props,q('sz'),val='13.25')
    if name=='italic-strike':
        E.SubElement(props,q('i'),val='1');E.SubElement(props,q('strike'),val='1')
    if name in ['single-underline','double-underline','accounting-underline']:
        E.SubElement(props,q('u'),val={'single-underline':'single','double-underline':'double','accounting-underline':'singleAccounting'}[name])
    if name in ['superscript','subscript']:E.SubElement(props,q('vertAlign'),val=name)
    if name=='inherited-bold':
        font=styles.find('s:fonts',ns)[1];E.SubElement(font,q('b'),val='1');props.remove(props.find('s:b',ns))
    if name=='theme-color':
        with zipfile.ZipFile(args.theme_source) as z:data['xl/theme/theme1.xml']=z.read('xl/theme/theme1.xml')
        rels=E.fromstring(data['xl/_rels/workbook.xml.rels']);R='http://schemas.openxmlformats.org/package/2006/relationships'
        E.SubElement(rels,'{'+R+'}Relationship',Id='rIdRichTheme',Type='http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme',Target='theme/theme1.xml')
        data['xl/_rels/workbook.xml.rels']=E.tostring(rels)
        types=E.fromstring(data['[Content_Types].xml']);E.SubElement(types,'{http://schemas.openxmlformats.org/package/2006/content-types}Override',PartName='/xl/theme/theme1.xml',ContentType='application/vnd.openxmlformats-officedocument.theme+xml')
        data['[Content_Types].xml']=E.tostring(types)
        color=props.find('s:color',ns);color.attrib.clear();color.set('theme','4');color.set('tint','0.4')
    if name=='unicode':run.find('s:t',ns).text='001🙂　'
    if name=='split-runs':
        import copy
        duplicate=copy.deepcopy(run);run.find('s:t',ns).text='0';duplicate.find('s:t',ns).text='01\t'
        parent=cell.find('s:is',ns);parent.insert(2,duplicate)
    data['xl/worksheets/sheet1.xml']=E.tostring(doc);data['xl/styles.xml']=E.tostring(styles)
    file=args.output/(name+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for part,value in data.items():z.writestr(part,value)
    manifest.append({'id':'rich-'+name,'file':str(file),'format':'xlsx','sheet':'费用台账','range':'A1:H11','cellChange':{'cell':'D4','value':15}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2));print(args.output)
