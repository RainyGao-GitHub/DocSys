"""Independent negative checks for spreadsheet alignment preservation."""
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
with zipfile.ZipFile(args.case/'edited.xlsx') as z: original={n:z.read(n) for n in z.namelist()}
results=[]
def check(label,file,expected):
    output=args.output/(label+'.json')
    result=subprocess.run([sys.executable,str(Path(__file__).with_name('finance_checks.py')),
        '--before',str(args.case/'source.xlsx'),'--after',str(file),'--output',str(output)],capture_output=True,text=True)
    report=json.loads(output.read_text())
    results.append({'case':label,'passed':report['passed']==expected and (result.returncode==0)==expected})
check('real-save',args.case/'edited.xlsx',True)
for key,value in [('horizontal','justify'),('readingOrder','0'),('textRotation','0'),('shrinkToFit','0'),('vertical','bottom')]:
    data=dict(original);styles=E.fromstring(data['xl/styles.xml'])
    target=next(a for a in styles.findall('s:cellXfs/s:xf/s:alignment',NS) if a.get('horizontal')=='distributed')
    target.set(key,value);data['xl/styles.xml']=E.tostring(styles)
    file=args.output/(key+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for name,content in data.items():z.writestr(name,content)
    check(key,file,False)
report={'passed':all(r['passed'] for r in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report))
raise SystemExit(0 if report['passed'] else 1)
