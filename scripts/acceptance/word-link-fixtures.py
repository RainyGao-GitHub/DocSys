"""Independent Word hyperlink and default-style business fixtures."""
import argparse
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser=argparse.ArgumentParser()
parser.add_argument('source',type=Path)
parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
W='http://schemas.openxmlformats.org/wordprocessingml/2006/main'
R='http://schemas.openxmlformats.org/officeDocument/2006/relationships'
P='http://schemas.openxmlformats.org/package/2006/relationships'
ns={'w':W};q=lambda n:'{'+W+'}'+n
with zipfile.ZipFile(args.source) as z:source={n:z.read(n) for n in z.namelist()}
manifest=[]
for name in ['default-true','default-one','default-false','default-on','default-off','default-absent','external-link','external-r-prefix','internal-link','link-unicode','budget-link','budget-mixed-runs','programmer-delivery']:
    data=dict(source);doc=E.fromstring(data['word/document.xml']);styles=E.fromstring(data['word/styles.xml'])
    rels=E.fromstring(data['word/_rels/document.xml.rels'])
    paragraph=next(p for p in doc.findall('.//w:p',ns) if ''.join(p.itertext())=='预算上限：12000元。')
    if name.startswith('default-'):
        paragraph.find('w:pPr',ns).remove(paragraph.find('w:pPr/w:pStyle',ns))
        normal=next(s for s in styles.findall('w:style',ns) if s.get(q('styleId'))=='Normal')
        if name == 'default-absent': normal.attrib.pop(q('default'), None)
        else: normal.set(q('default'),{'default-one':'1','default-true':'true','default-false':'false','default-on':'on','default-off':'off'}[name])
        normal.find('w:rPr/w:sz',ns).set(q('val'),'28')
    else:
        body=doc.find('w:body',ns);p=E.Element(q('p'));props=E.SubElement(p,q('pPr'));E.SubElement(props,q('pStyle'),{q('val'):'Normal'})
        r=E.SubElement(p,q('r'));E.SubElement(r,q('t')).text='接口文档：'
        link=E.SubElement(p,q('hyperlink'),nsmap={'r':R} if name=='external-r-prefix' else None)
        if name=='internal-link':
            link.set(q('anchor'),'Budget');E.SubElement(paragraph,q('bookmarkStart'),{q('id'):'5',q('name'):'Budget'});E.SubElement(paragraph,q('bookmarkEnd'),{q('id'):'5'})
        else:
            link.set('{'+R+'}id','rIdApiDocs');E.SubElement(rels,'{'+P+'}Relationship',Id='rIdApiDocs',Type=R+'/hyperlink',Target='https://example.com/api/v2?section=orders&lang=zh',TargetMode='External')
        r=E.SubElement(link,q('r'));pr=E.SubElement(r,q('rPr'));E.SubElement(pr,q('color'),{q('val'):'0563C1'});E.SubElement(pr,q('u'),{q('val'):'single'})
        E.SubElement(r,q('t')).text='订单　API'+chr(160)+'说明' if name=='link-unicode' else '订单接口说明'
        r=E.SubElement(p,q('r'));E.SubElement(r,q('t')).text='（请保留链接）'
        body.insert(3,p)
        if name == 'programmer-delivery':
            E.SubElement(paragraph,q('bookmarkStart'),{q('id'):'5',q('name'):'Budget'})
            E.SubElement(paragraph,q('bookmarkEnd'),{q('id'):'5'})
        if name == 'budget-link':
            for child in list(paragraph):
                if child.tag != q('pPr'): paragraph.remove(child)
            budget_link=E.SubElement(paragraph,q('hyperlink'),{'{'+R+'}id':'rIdApiDocs'})
            for value in ['预算上限：','12000','元。']:
                run=E.SubElement(budget_link,q('r'));E.SubElement(run,q('t')).text=value
        if name == 'budget-mixed-runs':
            for child in list(paragraph):
                if child.tag != q('pPr'): paragraph.remove(child)
            for value,bold in [('预算上限：',True),('12000',False),('元。',True)]:
                run=E.SubElement(paragraph,q('r'));props=E.SubElement(run,q('rPr'))
                E.SubElement(props,q('b'),{q('val'):'1' if bold else '0'});E.SubElement(run,q('t')).text=value

    for part,node in [('word/document.xml',doc),('word/styles.xml',styles),('word/_rels/document.xml.rels',rels)]:data[part]=E.tostring(node,encoding='UTF-8',xml_declaration=True)
    f=args.output/('word-'+name+'.docx')
    with zipfile.ZipFile(f,'w',zipfile.ZIP_DEFLATED) as z:
        for part,value in data.items():z.writestr(part,value)
    manifest.append({'id':'word-'+name,'format':'docx','file':str(f),'textChange':{'before':'预算上限：12000元。','after':'预算上限：15000元。'}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2));print(args.output)
