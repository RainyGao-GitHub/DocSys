"""Independent list-preservation oracle negatives against real saved slides."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS

parser = argparse.ArgumentParser()
parser.add_argument('matrix', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
results = []

def check(label, case, file, expected):
    output = args.output/(label+'.json')
    result = subprocess.run([sys.executable, str(Path(__file__).with_name('ppt_numbering_checks.py')),
        '--before',str(args.matrix/case/'source.pptx'),'--after',str(file),'--output',str(output)],capture_output=True,text=True)
    report = json.loads(output.read_text())
    results.append({'case':label,'expectedPass':expected,'passed':report['passed']==expected and (result.returncode==0)==expected})

def mutate(label, case, update):
    with zipfile.ZipFile(args.matrix/case/'edited.pptx') as z:
        data = {name:z.read(name) for name in z.namelist()}
    root = E.fromstring(data['ppt/slides/slide2.xml']); update(root)
    data['ppt/slides/slide2.xml'] = E.tostring(root,encoding='UTF-8',xml_declaration=True)
    file = args.output/(label+'.pptx')
    with zipfile.ZipFile(file,'w') as z:
        for name,value in data.items():z.writestr(name,value)
    check(label,case,file,False)

case = 'ppt-numbering-start-five'
check('real-edit',case,args.matrix/case/'edited.pptx',True)
mutate('start-lost',case,lambda r:r.find('.//a:buAutoNum',NS).set('startAt','1'))
mutate('scheme-changed',case,lambda r:r.find('.//a:buAutoNum',NS).set('type','romanUcPeriod'))
def level(root):
    root.findall('.//p:sp',NS)[1].find('p:txBody/a:p/a:pPr',NS).set('lvl','2')
mutate('level-changed',case,level)
def remove_number(root):
    props=root.findall('.//p:sp',NS)[1].find('p:txBody/a:p/a:pPr',NS)
    props.remove(props.find('a:buAutoNum',NS)); E.SubElement(props,'{'+NS['a']+'}buNone')
mutate('number-removed',case,remove_number)
def wrong_text(root): root.findall('.//p:sp',NS)[1].find('.//a:t',NS).text='错误进度'
mutate('wrong-text',case,wrong_text)
def indent(root): root.findall('.//p:sp',NS)[1].find('p:txBody/a:p/a:pPr',NS).set('indent','0')
mutate('hanging-indent-lost',case,indent)
mutate('glyph-changed','ppt-numbering-bullet-char',lambda r:r.find('.//a:buChar',NS).set('char','•'))
def inherited(root): root.find('.//a:lstStyle/a:lvl1pPr/a:buAutoNum',NS).set('startAt','9')
mutate('inherited-start-changed','ppt-numbering-inherited',inherited)
def cancellation(root):
    props=root.findall('.//p:sp',NS)[1].findall('p:txBody/a:p/a:pPr',NS)[1]
    props.remove(props.find('a:buNone',NS))
mutate('cancellation-removed','ppt-numbering-disabled',cancellation)
report={'passed':all(r['passed'] for r in results),'count':len(results),'cases':results}
(args.output/'report.json').write_text(json.dumps(report,indent=2))
print(json.dumps(report));raise SystemExit(0 if report['passed'] else 1)
