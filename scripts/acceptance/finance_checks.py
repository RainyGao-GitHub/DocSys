"""Independent finance workbook oracle: formulas, dates, merges and untouched styles."""
import argparse
import json
import math
from pathlib import Path
import zipfile
from office_journey_checks import NS, inspect_xlsx, evaluate, semantic_differences, xml

parser = argparse.ArgumentParser()
parser.add_argument('--before',type=Path,required=True)
parser.add_argument('--after',type=Path,required=True)
parser.add_argument('--output',type=Path,required=True)
parser.add_argument('--expect-original',action='store_true')
args=parser.parse_args()
report={'passed':False,'checks':{},'before':str(args.before),'after':str(args.after),'expectOriginal':args.expect_original}
try:
    before,after=inspect_xlsx(args.before),inspect_xlsx(args.after)
    assert list(before)==['费用台账','预算汇总','说明']
    assert before['费用台账']['cells']['D4']['value']==12
    if not args.expect_original: before['费用台账']['cells']['D4']['value']=15
    cache_errors=[]
    for label,book in [('expected',before),('actual',after)]:
        for sheet,data in book.items():
            for address,cell in data['cells'].items():
                if cell['formula'] is None: continue
                value=evaluate(book,sheet,address)[0]
                if label=='actual' and (not isinstance(cell['value'],(float,int)) or not math.isclose(cell['value'],value,abs_tol=1e-9)):
                    cache_errors.append({'sheet':sheet,'cell':address,'expected':value,'actual':cell['value']})
                cell['value']=value
    systems=[]
    for path in [args.before,args.after]:
        with zipfile.ZipFile(path) as z:
            prop=xml(z,'xl/workbook.xml').find('s:workbookPr',NS)
            systems.append(prop is not None and prop.get('date1904','0') in ('1','true'))
    differences=semantic_differences(before,after,'workbook',40)
    report.update(checks={'sourceFixture':True,'dateSystemPreserved':systems[0]==systems[1],
                         'formulasRecalculated':not cache_errors,'onlyRequestedQuantityChanged':not differences},
                  differences=differences,cacheErrors=cache_errors,dateSystems=systems,
                  totals={'detail':after['费用台账']['cells']['G7']['value'],'remaining':after['预算汇总']['cells']['B3']['value']})
    report['passed']=all(report['checks'].values())
except Exception as error: report['error']=str(error)
args.output.write_text(json.dumps(report,ensure_ascii=False,indent=2))
print(json.dumps({'passed':report['passed'],'error':report.get('error'),'failed':[k for k,v in report['checks'].items() if not v]}))
raise SystemExit(0 if report['passed'] else 1)
