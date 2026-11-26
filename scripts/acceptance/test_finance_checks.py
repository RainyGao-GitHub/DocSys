"""Finance oracle negatives: dates, formulas, merges, currency and print setup."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS

parser=argparse.ArgumentParser()
parser.add_argument('case',type=Path)
parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
with zipfile.ZipFile(args.case/'edited.xlsx') as z: original={name:z.read(name) for name in z.namelist()}
results=[]
def check(label,file,expected):
    out=args.output/(label+'.json')
    p=subprocess.run([sys.executable,str(Path(__file__).with_name('finance_checks.py')),'--before',str(args.case/'source.xlsx'),
                      '--after',str(file),'--output',str(out)],capture_output=True,text=True)
    r=json.loads(out.read_text());results.append({'case':label,'expectedPass':expected,'passed':r['passed']==expected and (p.returncode==0)==expected})
def mutate(label,part,fn,expected=False):
    data=dict(original);root=E.fromstring(data[part]);fn(root);data[part]=E.tostring(root,encoding='UTF-8',xml_declaration=True)
    file=args.output/(label+'.xlsx')
    with zipfile.ZipFile(file,'w') as z:
        for name,value in data.items():z.writestr(name,value)
    check(label,file,expected)
check('real-edited',args.case/'edited.xlsx',True)
mutate('date-system','xl/workbook.xml',lambda r:r.find('s:workbookPr',NS).set('date1904','0'))
mutate('date-value','xl/worksheets/sheet1.xml',lambda r:setattr(r.find('.//s:c[@r="B4"]/s:v',NS),'text','44877'))
mutate('tax-rate','xl/worksheets/sheet1.xml',lambda r:setattr(r.find('.//s:c[@r="F4"]/s:v',NS),'text','0.12'))
mutate('stale-cache','xl/worksheets/sheet1.xml',lambda r:setattr(r.find('.//s:c[@r="G4"]/s:v',NS),'text','474.6'))
def formula(root):
    cell=root.find('.//s:c[@r="G4"]',NS);cell.remove(cell.find('s:f',NS))
mutate('formula-replaced','xl/worksheets/sheet1.xml',formula)
mutate('merge-bounds','xl/worksheets/sheet1.xml',lambda r:r.find('s:mergeCells/s:mergeCell',NS).set('ref','A1:G1'))
mutate('merge-count','xl/worksheets/sheet1.xml',lambda r:r.find('s:mergeCells',NS).set('count','2'))
mutate('paper-size-added','xl/worksheets/sheet1.xml',lambda r:r.find('s:pageSetup',NS).set('paperSize','9'))
def currency(root):
    next(n for n in root.findall('s:numFmts/s:numFmt',NS) if '￥' in n.get('formatCode','')).set('formatCode','0.00')
mutate('currency-lost','xl/styles.xml',currency)
def date_format(root):
    next(n for n in root.findall('s:cellXfs/s:xf',NS) if n.get('numFmtId')=='14').set('numFmtId','15')
mutate('date-format-changed','xl/styles.xml',date_format)
def omit_count(root):root.find('s:mergeCells',NS).attrib.pop('count',None)
mutate('equivalent-merge-count','xl/worksheets/sheet1.xml',omit_count,True)
report={'passed':all(r['passed'] for r in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report));raise SystemExit(0 if report['passed'] else 1)
