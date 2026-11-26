"""Reject display fixes that modify source values, merges or alignment declarations."""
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
with zipfile.ZipFile(args.case/'edited.xlsx') as z:original={n:z.read(n) for n in z.namelist()}
results=[]
def check(label,file,expected):
    output=args.output/(label+'.json')
    result=subprocess.run([sys.executable,str(Path(__file__).with_name('finance_checks.py')),
        '--before',str(args.case/'source.xlsx'),'--after',str(file),'--output',str(output)],capture_output=True,text=True)
    report=json.loads(output.read_text());results.append({'case':label,'passed':report['passed']==expected and (result.returncode==0)==expected})
check('real-save',args.case/'edited.xlsx',True)
def repeat(root):
    next(n for n in root.findall('.//s:t',NS) if n.text=='已验').text='已验已验已验'
def merge(root):
    ns='{'+NS['s']+'}'
    E.SubElement(E.SubElement(root,ns+'mergeCells',count='1'),ns+'mergeCell',ref='A1:D1')
def alignment(value):
    def change(root):
        next(n for n in root.findall('.//s:alignment',NS) if n.get('horizontal')==value).set('horizontal','left')
    return change
for label,part,mutate in [('repeated-value','xl/sharedStrings.xml',repeat),
        ('merged-title','xl/worksheets/sheet1.xml',merge),
        ('fill-lost','xl/styles.xml',alignment('fill')),
        ('center-lost','xl/styles.xml',alignment('centerContinuous'))]:
    data=dict(original);root=E.fromstring(data[part]);mutate(root);data[part]=E.tostring(root)
    file=args.output/(label+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for name,value in data.items():z.writestr(name,value)
    check(label,file,False)
report={'passed':all(x['passed'] for x in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report))
raise SystemExit(0 if report['passed'] else 1)
