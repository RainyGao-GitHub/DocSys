"""Check the order-note rich text and its formatting independently of the live adapter."""
import argparse
import json
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E

parser=argparse.ArgumentParser();parser.add_argument('case',type=Path);parser.add_argument('--stages',nargs='+',default=['rich-restored','edited','reopened','restored']);args=parser.parse_args()
ns={'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
def inspect(path):
    with zipfile.ZipFile(path) as z:
        cell=E.fromstring(z.read('xl/worksheets/sheet1.xml')).find('.//s:c[@r="H4"]',ns)
        rich=cell.find('s:is',ns) if cell.get('t')=='inlineStr' else E.fromstring(z.read('xl/sharedStrings.xml'))[int(cell.find('s:v',ns).text)]
        result=[]
        for run in rich.findall('s:r',ns):
            text=run.find('s:t',ns);value=text.text or ''
            if text.get('{http://www.w3.org/XML/1998/namespace}space')!='preserve':value=value.strip(' \r\n')
            bold=run.find('s:rPr/s:b',ns);color=run.find('s:rPr/s:color',ns)
            result.append({'text':value,'bold':bold is not None and bold.get('val','1') not in ('0','false'),
                           'color':color.get('rgb')[-6:].upper() if color is not None else None})
        return result
source=inspect(args.case/'source.xlsx');checks={}
for stage in args.stages:checks[stage]=inspect(args.case/(stage+'.xlsx'))==source
report={'passed':all(checks.values()),'checks':checks,'source':source}
(args.case/'richtext-independent.json').write_text(json.dumps(report,ensure_ascii=False,indent=2));print(json.dumps(report,ensure_ascii=False))
raise SystemExit(0 if report['passed'] else 1)
