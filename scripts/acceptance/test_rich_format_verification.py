"""Exercise the isolated production verifier against real rich text and damaged variants."""
import argparse
import copy
import json
from pathlib import Path
import subprocess
import zipfile
import xml.etree.ElementTree as E

parser=argparse.ArgumentParser();parser.add_argument('case',type=Path);parser.add_argument('output',type=Path)
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
root=Path(__file__).resolve().parents[2];verifier=root/'WebRoot/WEB-INF/office-verifier'
java=subprocess.check_output(['/usr/libexec/java_home','-v','1.8'],text=True).strip()+'/bin/java'
observed=json.loads((args.case/'edited.json').read_text());results=[]
with zipfile.ZipFile(args.case/'edited.xlsx') as z:original={n:z.read(n) for n in z.namelist()}
ns={'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'};q=lambda n:'{'+ns['s']+'}'+n
def check(name,data,state,expected):
    file=args.output/(name+'.xlsx');observation=args.output/(name+'.json');report=args.output/(name+'-verification.json')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for part,value in data.items():z.writestr(part,value)
    observation.write_text(json.dumps(state,ensure_ascii=False))
    subprocess.run([java,'-Xmx512m','-cp',str(verifier/'classes')+':'+str(verifier/'lib/*'),
        'com.DocSystem.agent.office.OfficeVerificationWorker','xlsx',str(observation),str(file),str(report)],check=True,capture_output=True)
    result=json.loads(report.read_text())['verification']
    results.append({'case':name,'status':result['status'],'expected':expected,'passed':result['status']==expected})
check('real-save',original,observed,'VERIFIED')
for tag,attributes in [('color',{'rgb':'FF0000FF'}),('b',{'val':'false'}),('sz',{'val':'14'}),
                       ('rFont',{'val':'Courier New'}),('i',{'val':'1'}),('strike',{'val':'1'}),
                       ('u',{'val':'double'}),('vertAlign',{'val':'superscript'})]:
    data=dict(original);strings=E.fromstring(data['xl/sharedStrings.xml'])
    run=next(r for r in strings.findall('.//s:r',ns) if r.findtext('s:t',None,ns)=='001\t')
    props=run.find('s:rPr',ns);node=props.find('s:'+tag,ns)
    if node is None:node=E.SubElement(props,q(tag))
    node.attrib.clear();node.attrib.update(attributes);data['xl/sharedStrings.xml']=E.tostring(strings)
    check('changed-'+tag,data,observed,'MISMATCH')
state=copy.deepcopy(observed);cell=next(c for c in state['cells'] if c['address']=='H4');cell.pop('textRuns')
check('missing-observation',original,state,'INCOMPLETE')
state=copy.deepcopy(observed);cell=next(c for c in state['cells'] if c['address']=='H4');cell['textRuns'][1]['start']-=1
check('overlapping-observation',original,state,'MISMATCH')
data=dict(original);strings=E.fromstring(data['xl/sharedStrings.xml']);parent=next(si for si in strings if any(r.findtext('s:t',None,ns)=='001\t' for r in si.findall('s:r',ns)))
run=parent.findall('s:r',ns)[1];duplicate=copy.deepcopy(run);run.find('s:t',ns).text='0';duplicate.find('s:t',ns).text='01\t';parent.insert(2,duplicate)
data['xl/sharedStrings.xml']=E.tostring(strings);check('equivalent-split',data,observed,'VERIFIED')
data=dict(original);strings=E.fromstring(data['xl/sharedStrings.xml']);parent=next(si for si in strings if any(r.findtext('s:t',None,ns)=='001\t' for r in si.findall('s:r',ns)))
text=''.join(n.text or '' for n in parent.findall('.//s:t',ns))
for child in list(parent):parent.remove(child)
E.SubElement(parent,q('t'),{'{http://www.w3.org/XML/1998/namespace}space':'preserve'}).text=text
data['xl/sharedStrings.xml']=E.tostring(strings);check('lost-run-formatting',data,observed,'MISMATCH')
report={'passed':all(r['passed'] for r in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2));print(json.dumps(report))
raise SystemExit(0 if report['passed'] else 1)
