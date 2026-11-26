"""Extend the independent finance workbook with calculation/format variants."""
import argparse
import copy
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('source', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
S = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
ns = {'s':S}
q = lambda name: '{'+S+'}'+name
with zipfile.ZipFile(args.source) as archive:
    source = {n:archive.read(n) for n in archive.namelist()}
manifest = []
for variant in ['lowercase-formula','formula-spacing','shared-formula','fractional-font',
                'accounting-format','alignment','negative-date','precision',
                'alignment-distributed','alignment-justify','alignment-reading-rtl','alignment-fill','alignment-center-continuous']:
    data = dict(source)
    sheet = E.fromstring(data['xl/worksheets/sheet1.xml'])
    styles = E.fromstring(data['xl/styles.xml'])
    cells = {c.get('r'):c for c in sheet.findall('.//s:c',ns)}
    if variant == 'lowercase-formula':
        for formula in sheet.findall('.//s:f',ns): formula.text = formula.text.lower()
    elif variant == 'formula-spacing':
        cells['G4'].find('s:f',ns).text = 'ROUND( D4 * E4 * (1 + F4), 2 )'
    elif variant == 'shared-formula':
        for row in range(4,7):
            f = cells['G'+str(row)].find('s:f',ns);f.set('t','shared');f.set('si','0')
            if row == 4: f.set('ref','G4:G6')
            else: f.text = None
    elif variant == 'fractional-font':
        styles.find('s:fonts',ns)[1].find('s:sz',ns).set('val','11.25')
    elif variant == 'accounting-format':
        for cell in ['E4','G4']:
            xf = copy.deepcopy(styles.find('s:cellXfs',ns)[int(cells[cell].get('s','0'))])
            xf.set('numFmtId','44');collection=styles.find('s:cellXfs',ns)
            cells[cell].set('s',str(len(collection)));collection.append(xf);collection.set('count',str(len(collection)))
    elif variant == 'alignment':
        xf = styles.find('s:cellXfs',ns)[int(cells['H4'].get('s','0'))]
        align=E.SubElement(xf,q('alignment'),horizontal='distributed',vertical='distributed',textRotation='45',shrinkToFit='1',readingOrder='2')
        xf.set('applyAlignment','1')
    elif variant.startswith('alignment-'):
        horizontal = {'alignment-distributed':'distributed','alignment-justify':'justify',
                      'alignment-reading-rtl':'general','alignment-fill':'fill','alignment-center-continuous':'centerContinuous'}[variant]
        cell = cells['H4']; collection = styles.find('s:cellXfs',ns)
        xf = copy.deepcopy(collection[int(cell.get('s','0'))])
        E.SubElement(xf,q('alignment'),horizontal=horizontal,vertical='center',readingOrder='2' if variant=='alignment-reading-rtl' else '0')
        xf.set('applyAlignment','1');cell.set('s',str(len(collection)));collection.append(xf);collection.set('count',str(len(collection)))
        cell.set('t','inlineStr');cell.remove(cell.find('s:v',ns))
        E.SubElement(E.SubElement(cell,q('is')),q('t')).text = 'فاتورة 123 ABC' if variant=='alignment-reading-rtl' else '发票 已核验'
    elif variant == 'negative-date':
        cells['B4'].find('s:v',ns).text = '-1'
    elif variant == 'precision':
        cells['E4'].find('s:v',ns).text = '0.123456789012345'
        cells['G4'].find('s:v',ns).text = '1.67'
        cells['G7'].find('s:v',ns).text = '554.39'
        summary = E.fromstring(data['xl/worksheets/sheet2.xml'])
        for cell in summary.findall('.//s:c',ns):
            if cell.get('r') == 'B2':cell.find('s:v',ns).text='554.39'
            if cell.get('r') == 'B3':cell.find('s:v',ns).text='1445.61'
        data['xl/worksheets/sheet2.xml']=E.tostring(summary,encoding='utf-8',xml_declaration=True)
    data['xl/worksheets/sheet1.xml']=E.tostring(sheet,encoding='utf-8',xml_declaration=True)
    data['xl/styles.xml']=E.tostring(styles,encoding='utf-8',xml_declaration=True)
    file=args.output/(variant+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as archive:
        for n,value in data.items():archive.writestr(n,value)
    manifest.append({'id':'finance-'+variant,'format':'xlsx','file':str(file),'sheet':'费用台账',
                     'range':'A1:H11','cellChange':{'cell':'D4','value':15}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
print(args.output)
