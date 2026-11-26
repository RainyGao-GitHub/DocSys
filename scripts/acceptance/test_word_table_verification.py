"""Real table snapshots and damage cases for the production independent verifier."""
import argparse
import copy
import json
from pathlib import Path
import subprocess
import zipfile
from lxml import etree as E

parser=argparse.ArgumentParser();parser.add_argument('matrix',type=Path);parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
root=Path(__file__).resolve().parents[2];verifier=root/'WebRoot/WEB-INF/office-verifier'
java=subprocess.check_output(['/usr/libexec/java_home','-v','1.8'],text=True).strip()+'/bin/java'
W='http://schemas.openxmlformats.org/wordprocessingml/2006/main';ns={'w':W};q=lambda n:'{'+W+'}'+n
results=[]
def check(label,data,state,expected):
    file=args.output/(label+'.docx');observation=args.output/(label+'.json');report=args.output/(label+'-verification.json')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for name,value in data.items():z.writestr(name,value)
    observation.write_text(json.dumps(state,ensure_ascii=False))
    subprocess.run([java,'-Xmx512m','-cp',str(verifier/'classes')+':'+str(verifier/'lib/*'),
        'com.DocSystem.agent.office.OfficeVerificationWorker','docx',str(observation),str(file),str(report)],check=True,capture_output=True)
    v=json.loads(report.read_text())['verification'];results.append({'case':label,'status':v['status'],'expected':expected,'passed':v['status']==expected})
for case in ['direct','paragraph','combined-style','nested']:
    folder=args.matrix/('table-'+case)
    with zipfile.ZipFile(folder/'edited.docx') as z:data={n:z.read(n) for n in z.namelist()}
    state=json.loads((folder/'edited.json').read_text());check(case+'-real',data,state,'VERIFIED')
    if case=='direct':
        for key,value in [('color','0000FF'),('b','false'),('sz','34')]:
            modified=dict(data);doc=E.fromstring(data['word/document.xml']);run=doc.find('.//w:tbl/w:tr[2]/w:tc[2]/w:p/w:r',ns);run.find('w:rPr/w:'+key,ns).set(q('val'),value)
            modified['word/document.xml']=E.tostring(doc);check('changed-'+key,modified,state,'MISMATCH')
        missing=copy.deepcopy(state);next(x for x in missing['elements'] if x['type']=='table').pop('cells');check('missing-cell-observation',data,missing,'INCOMPLETE')
    if case=='paragraph':
        modified=dict(data);doc=E.fromstring(data['word/document.xml']);doc.find('.//w:tbl/w:tr[2]/w:tc[2]/w:p/w:pPr/w:ind',ns).set(q('left'),'360')
        modified['word/document.xml']=E.tostring(doc);check('changed-indent',modified,state,'MISMATCH')
    if case=='combined-style':
        modified=dict(data);styles=E.fromstring(data['word/styles.xml']);rule=styles.find('.//w:tblStylePr[@w:type="nwCell"]/w:rPr/w:i',ns);rule.set(q('val'),'false')
        modified['word/styles.xml']=E.tostring(styles);check('changed-corner-rule',modified,state,'MISMATCH')
    if case=='nested':
        modified=dict(data);doc=E.fromstring(data['word/document.xml']);doc.find('.//w:tbl/w:tr/w:tc/w:tbl/w:tr/w:tc/w:p/w:r/w:rPr/w:b',ns).set(q('val'),'false')
        modified['word/document.xml']=E.tostring(doc);check('changed-nested-bold',modified,state,'MISMATCH')
report={'passed':all(x['passed'] for x in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report));raise SystemExit(0 if report['passed'] else 1)
