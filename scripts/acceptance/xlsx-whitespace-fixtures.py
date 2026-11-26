"""Independent workbook text whitespace fixtures."""
import argparse
from pathlib import Path
import json
import zipfile
import xml.etree.ElementTree as E
parser=argparse.ArgumentParser();parser.add_argument('source',type=Path);parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
with zipfile.ZipFile(args.source) as z:source={n:z.read(n) for n in z.namelist()}
ns={'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'};q=lambda n:'{'+ns['s']+'}'+n
cases=[('default-leading',' 订单-001',False),('default-both',' 订单-001 ',False),('preserve-leading',' 订单-001 ',True),
       ('preserve-tab','订单\t001',True),('preserve-newline','订单\n001',True),('default-tab','订单\t001',False),('shared-preserve',' 订单-001 ',True),('shared-default',' 订单-001 ',False),('rich-mixed','',False),('rich-styled','',False)]
manifest=[]
for name,text,preserve in cases:
    data=dict(source);root=E.fromstring(data['xl/worksheets/sheet1.xml']);cell=root.find('.//s:c[@r="H4"]',ns);cell.set('t','inlineStr')
    for child in list(cell):cell.remove(child)
    node=E.SubElement(E.SubElement(cell,q('is')),q('t'));node.text=text
    if preserve:node.set('{http://www.w3.org/XML/1998/namespace}space','preserve')
    if name.startswith('shared-'):
        strings=E.fromstring(data['xl/sharedStrings.xml']);item=E.SubElement(strings,q('si'));item.append(node)
        cell.remove(cell.find('s:is',ns));cell.set('t','s');E.SubElement(cell,q('v')).text=str(len(strings)-1)
        strings.set('count',str(int(strings.get('count','0'))+1));strings.set('uniqueCount',str(len(strings)))
        data['xl/sharedStrings.xml']=E.tostring(strings)
    if name in ('rich-mixed','rich-styled'):
        inline=cell.find('s:is',ns);inline.remove(node)
        for index,(value,keep) in enumerate([(' 订单-',False),('001\t',True),(' 已核验 ',True)]):
            run=E.SubElement(inline,q('r'))
            if name=='rich-styled':
                props=E.SubElement(run,q('rPr'))
                E.SubElement(props,q('b'),val='1' if index==1 else '0')
                E.SubElement(props,q('color'),rgb=['FF000000','FFFF0000','FF007000'][index])
            node=E.SubElement(run,q('t'));node.text=value
            if keep:node.set('{http://www.w3.org/XML/1998/namespace}space','preserve')

    data['xl/worksheets/sheet1.xml']=E.tostring(root);file=args.output/(name+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for n,value in data.items():z.writestr(n,value)
    manifest.append({'id':name,'format':'xlsx','file':str(file),'sheet':'费用台账','range':'A1:H11','cellChange':{'cell':'D4','value':15}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
print(args.output)
