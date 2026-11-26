"""Reject lost order digits and explicitly preserved separators in saved XLSX."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as E
import zipfile
from office_journey_checks import NS

parser=argparse.ArgumentParser();parser.add_argument('matrix',type=Path);parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False);results=[]
def check(label,source,file,expected):
    output=args.output/(label+'.json')
    p=subprocess.run([sys.executable,str(Path(__file__).with_name('finance_checks.py')),
        '--before',str(source),'--after',str(file),'--output',str(output)],capture_output=True,text=True)
    report=json.loads(output.read_text());results.append({'case':label,'passed':report['passed']==expected and (p.returncode==0)==expected})
for name,original,replacement in [('default-leading','订单-001','订单-00'),('default-both','订单-001','订单-00'),
        ('preserve-leading',' 订单-001 ','订单-001'),('preserve-tab','订单\t001','订单001'),
        ('preserve-newline','订单\n001','订单001'),('default-tab','订单\t001','订单001')]:
    folder=args.matrix/name;check(name+'-saved',folder/'source.xlsx',folder/'edited.xlsx',True)
    with zipfile.ZipFile(folder/'edited.xlsx') as z:data={n:z.read(n) for n in z.namelist()}
    root=E.fromstring(data['xl/sharedStrings.xml']);nodes=[n for n in root.findall('.//s:t',NS) if n.text==original]
    if len(nodes)!=1:raise AssertionError('Expected unique order text: '+name)
    nodes[0].text=replacement;data['xl/sharedStrings.xml']=E.tostring(root)
    file=args.output/(name+'-damaged.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for part,content in data.items():z.writestr(part,content)
    check(name+'-damaged',folder/'source.xlsx',file,False)
report={'passed':all(r['passed'] for r in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report))
raise SystemExit(0 if report['passed'] else 1)
