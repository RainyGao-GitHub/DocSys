"""Formula case equivalence must not hide literal/reference/operation changes."""
import json
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as E
import zipfile
from office_journey_checks import NS, formula_identity

source, saved, output = map(Path, sys.argv[1:])
output.mkdir(parents=True, exist_ok=False)
cases = []
for left, right, same in [
    ('sum(a1:b2)', 'SUM(A1:B2)', True),
    ('IF(A1=1,"Ab","cd")', 'if(a1=1,"Ab","cd")', True),
    ('IF(A1=1,"Ab","cd")', 'IF(A1=1,"AB","cd")', False),
    ('"a""B"', '"a""b"', False),
    ("'Vendor''s Ledger'!a1", "'Vendor''s Ledger'!A1", True),
    ('SUM(A1:A2)', 'SUM(A1:A3)', False),
    ('A1+B1', 'A1-B1', False),
    ('$A$1', 'A1', False),
    ('A1 B1', 'A1B1', False),
]:
    cases.append({'case':[left,right], 'passed':(formula_identity(left)==formula_identity(right))==same})

def check(label, file, expected):
    report = output/(label+'.json')
    result = subprocess.run([sys.executable,str(Path(__file__).with_name('finance_checks.py')),
        '--before',str(source),'--after',str(file),'--output',str(report)],capture_output=True,text=True)
    observed = json.loads(report.read_text())
    cases.append({'case':label,'passed':observed['passed']==expected and (result.returncode==0)==expected})

check('real-save',saved,True)
with zipfile.ZipFile(saved) as archive: original={n:archive.read(n) for n in archive.namelist()}
for label, formula, expected in [('upper-case','ROUND(D4*E4*(1+F4),2)',True),
        ('changed-reference','ROUND(D5*E4*(1+F4),2)',False),
        ('changed-operation','ROUND(D4*E4*(1-F4),2)',False),
        ('added-constant','ROUND(D4*E4*(1+F4),2)+0',False)]:
    data=dict(original);root=E.fromstring(data['xl/worksheets/sheet1.xml'])
    root.find('.//s:c[@r="G4"]/s:f',NS).text=formula
    data['xl/worksheets/sheet1.xml']=E.tostring(root)
    file=output/(label+'.xlsx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as archive:
        for name,value in data.items():archive.writestr(name,value)
    check(label,file,expected)
report={'passed':all(c['passed'] for c in cases),'count':len(cases),'cases':cases}
(output/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
print(json.dumps(report,ensure_ascii=False))
raise SystemExit(0 if report['passed'] else 1)
