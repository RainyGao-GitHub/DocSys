"""Business workbook variants for fill and center-across-selection display."""
import argparse
import copy
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('source',type=Path)
parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
S='http://schemas.openxmlformats.org/spreadsheetml/2006/main';ns={'s':S};q=lambda n:'{'+S+'}'+n
with zipfile.ZipFile(args.source) as z:original={n:z.read(n) for n in z.namelist()}
manifest=[]
for variant in ['fill-text','fill-space-preserved','fill-number','fill-short','center-title','center-blocked','center-single','purchase-combined']:
    data=dict(original);sheet=E.fromstring(data['xl/worksheets/sheet1.xml']);styles=E.fromstring(data['xl/styles.xml'])
    cells={c.get('r'):c for c in sheet.findall('.//s:c',ns)};xfs=styles.find('s:cellXfs',ns)
    def style(address,horizontal):
        cell=cells[address];xf=copy.deepcopy(xfs[int(cell.get('s','0'))]);
        old=xf.find('s:alignment',ns)
        if old is not None:xf.remove(old)
        E.SubElement(xf,q('alignment'),horizontal=horizontal,vertical='center')
        xf.set('applyAlignment','1');cell.set('s',str(len(xfs)));xfs.append(xf);xfs.set('count',str(len(xfs)))
    def text(address,value):
        cell=cells[address]
        for child in list(cell):cell.remove(child)
        cell.set('t','inlineStr');E.SubElement(E.SubElement(cell,q('is')),q('t')).text=value
    if variant.startswith('fill'):
        style('H4','fill')
        if variant=='fill-number':
            cell=cells['H4'];cell.set('t','n')
            for child in list(cell):cell.remove(child)
            E.SubElement(cell,q('v')).text='12'
        else:text('H4','已验 ' if variant in ('fill-text','fill-space-preserved') else '此备注长于单元格可容纳范围')
        if variant=='fill-space-preserved':cells['H4'].find('s:is/s:t',ns).set('{http://www.w3.org/XML/1998/namespace}space','preserve')
    else:
        for address in (['A1'] if variant=='center-single' else ['A1','B1','C1','D1']):style(address,'centerContinuous')
        text('A1','采购报价确认表')
        if variant=='center-blocked':text('C1','审批签字')
        if variant=='purchase-combined':style('H4','fill');text('H4','已验');
    data['xl/worksheets/sheet1.xml']=E.tostring(sheet,encoding='utf-8',xml_declaration=True)
    data['xl/styles.xml']=E.tostring(styles,encoding='utf-8',xml_declaration=True)
    file=args.output/(variant+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for name,value in data.items():z.writestr(name,value)
    manifest.append({'id':variant,'format':'xlsx','file':str(file),'sheet':'费用台账','range':'A1:H11','cellChange':{'cell':'D4','value':15}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
print(args.output)
