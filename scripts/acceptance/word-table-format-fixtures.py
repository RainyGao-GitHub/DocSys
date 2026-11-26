"""Independent Word table character and conditional-style fixtures."""
import argparse
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser=argparse.ArgumentParser();parser.add_argument('source',type=Path);parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
W='http://schemas.openxmlformats.org/wordprocessingml/2006/main';ns={'w':W};q=lambda n:'{'+W+'}'+n
with zipfile.ZipFile(args.source) as z:source={n:z.read(n) for n in z.namelist()}
manifest=[]
for name in ['direct','paragraph','header-style','row-bands','column-style','corner-style','combined-style','nested']:
    data=dict(source);doc=E.fromstring(data['word/document.xml']);styles=E.fromstring(data['word/styles.xml']);table=doc.find('.//w:tbl',ns)
    target=table.find('w:tr[2]/w:tc[2]/w:p',ns);run=target.find('w:r',ns)
    if name=='direct':
        props=E.Element(q('rPr'));run.insert(0,props);E.SubElement(props,q('color'),{q('val'):'C00000'});E.SubElement(props,q('b'));E.SubElement(props,q('sz'),{q('val'):'27'})
    if name=='paragraph':
        props=target.find('w:pPr',ns);E.SubElement(props,q('jc'),{q('val'):'center'});E.SubElement(props,q('ind'),{q('left'):'180'})
    if name.endswith('style') or name=='row-bands':
        normal=next(s for s in styles.findall('w:style',ns) if s.get(q('styleId'))=='Normal')
        color=normal.find('w:rPr/w:color',ns)
        if color is not None:normal.find('w:rPr',ns).remove(color)
        style=E.SubElement(styles,q('style'),{q('type'):'table',q('styleId'):'ActionTable'})
        E.SubElement(style,q('name'),{q('val'):'Action Table'})
        props=table.find('w:tblPr',ns);props.insert(0,E.Element(q('tblStyle'),{q('val'):'ActionTable'}))
        look=props.find('w:tblLook',ns);look.set(q('val'),'04A0')
        for condition,color in [('wholeTable','000000'),('firstRow','C00000'),('band1Horz','007000'),('band2Horz','0000CC'),('firstCol','A04000'),('nwCell','AA00AA')]:
            if condition!='wholeTable' and name!='combined-style' and not (name=='header-style' and condition=='firstRow' or name=='row-bands' and condition.startswith('band') or name=='column-style' and condition=='firstCol' or name=='corner-style' and condition in ['firstRow','firstCol','nwCell']):continue
            rule=E.SubElement(style,q('tblStylePr'),{q('type'):condition});rpr=E.SubElement(rule,q('rPr'));E.SubElement(rpr,q('color'),{q('val'):color})
            if condition!='wholeTable':E.SubElement(rpr,q('i'))
    if name=='nested':
        cell=table.find('w:tr[2]/w:tc[1]',ns);nested=E.Element(q('tbl'));pr=E.SubElement(nested,q('tblPr'));E.SubElement(pr,q('tblLook'),{q('val'):'0600'});grid=E.SubElement(nested,q('tblGrid'));E.SubElement(grid,q('gridCol'),{q('w'):'2000'})
        row=E.SubElement(nested,q('tr'));tc=E.SubElement(row,q('tc'));p=E.SubElement(tc,q('p'));r=E.SubElement(p,q('r'));pr=E.SubElement(r,q('rPr'));E.SubElement(pr,q('b'));E.SubElement(r,q('t')).text='验收记录'
        cell.insert(1,nested)
    data['word/document.xml']=E.tostring(doc);data['word/styles.xml']=E.tostring(styles);file=args.output/(name+'.docx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for part,value in data.items():z.writestr(part,value)
    manifest.append({'id':'table-'+name,'format':'docx','file':str(file),'textChange':{'before':'预算上限：12000元。','after':'预算上限：15000元。'}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2));print(args.output)
