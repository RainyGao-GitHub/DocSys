import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import fs from 'node:fs/promises';
import path from 'node:path';
import {live,python} from './word-handoff-live.mjs';
const [output, variant] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-sheet-objects-live.mjs OUTPUT [drawings]');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const fixture = path.join(run.evidence, 'source.xlsx');
const names = variant === 'drawings' ? ['带复核标记', '命名范围'] : ['图表', '图片', '条件格式', '验证', '链接', '备注', '合并', '业务表', '受保护'];
const acceptance = fileURLToPath(new URL('../acceptance', import.meta.url));
if (variant === 'drawings') python(String.raw`
from sys import argv
from xlsxwriter import Workbook
with Workbook(argv[1]) as book:
    book.add_worksheet('清单').write_formula('A1', '=ExpenseActual', None, 12)
    marks = book.add_worksheet(argv[2])
    marks.insert_textbox('D2', '已复核', {'fill': {'color': '#A4DCCD'}})
    amounts = book.add_worksheet(argv[3])
    amounts.write('A1', 12)
    book.define_name('ExpenseActual', f'={argv[3]}!$A$1')
`,fixture,...names);
else python(String.raw`
from openpyxl import Workbook
from openpyxl.chart import BarChart, Reference
from openpyxl.chart.data_source import AxDataSource,StrRef
from openpyxl.drawing.image import Image
from openpyxl.formatting.rule import FormulaRule
from openpyxl.styles import PatternFill
from openpyxl.worksheet.datavalidation import DataValidation
from openpyxl.worksheet.table import Table,TableStyleInfo
from openpyxl.worksheet.hyperlink import Hyperlink
from openpyxl.comments import Comment
from PIL import Image as PILImage, ImageDraw
from io import BytesIO
from sys import argv
w=Workbook(); w.active.title='清单'
for title in argv[2:]:
 s=w.create_sheet(title); s.append(['项目','金额']); s.append(['发票',12]); s.append(['文具',8])
 if title=='图表':
  c=BarChart(); c.title='归档金额';c.x_axis.axPos='b';c.y_axis.axPos='l';c.add_data(Reference(s,min_col=2,min_row=1,max_row=3),titles_from_data=True);c.series[0].cat=AxDataSource(strRef=StrRef(f="'图表'!$A$2:$A$3"));s.add_chart(c,'D2')
 if title=='图片':
  im=PILImage.new('RGB',(22,18),'#E09943');ImageDraw.Draw(im).rectangle((3,2,18,14),fill='#19687D');data=BytesIO();im.save(data,format='PNG');data.seek(0);s.add_image(Image(data),'D2')
 if title=='条件格式': s.conditional_formatting.add('B2:B3',FormulaRule(formula=['B2>10'],fill=PatternFill('solid',fgColor='FFAA3311')))
 if title=='验证':
  v=DataValidation(type='list',formula1='"完成,补录"',allow_blank=True,errorTitle='请选择',showErrorMessage=True);s.add_data_validation(v);v.add('C2:C3')
 if title=='链接': s['A2'].hyperlink=Hyperlink(ref='A2',target='https://example.com/account/receipt',tooltip='查原件')
 if title=='备注': s['B2'].comment=Comment('复核备注','财务主管')
 if title=='合并': s.merge_cells('A5:B5');s['A5']='归档附件'
 if title=='业务表':
  t=Table(displayName='ExpenseRegister',ref='A1:B3');t.tableStyleInfo=TableStyleInfo(name='TableStyleMedium9',showRowStripes=True);s.add_table(t)
 if title=='受保护':
  s.protection.set_password('review')
  s.protection.sort=False
w.save(argv[1])
`,fixture,...names);
function inspect(file){
 return JSON.parse(python(String.raw`
import json, sys, hashlib
from zipfile import ZipFile
from openpyxl import load_workbook
from lxml import etree
sys.path.insert(0,sys.argv[2])
from office_round_checks import expense_sheet_parts, expense_annotations, relationships, XLSX_NS
w=load_workbook(sys.argv[1]); result={}
with ZipFile(sys.argv[1]) as package:
 parts=expense_sheet_parts(package)
 for s in w:
  part=parts[s.title]
  xml=etree.fromstring(package.read(part))
  shapes=[]
  for kind, drawing, _ in relationships(package,part).values():
   if kind=='drawing':
    graphics=etree.fromstring(package.read(drawing))
    for shape in graphics.xpath('//*[local-name()="sp"]'):
     shapes.append([shape.xpath('.//*[local-name()="t"]/text()'),
                    shape.xpath('./*[local-name()="spPr"]/*[local-name()="solidFill"]/*[local-name()="srgbClr"]/@val'),
                    shape.xpath('../*[local-name()="from" or local-name()="to"]/*/text()')])
  conditional=[]
  for entry in xml.xpath('.//s:conditionalFormatting | .//x14:conditionalFormatting',namespaces=XLSX_NS):
   for r in entry.xpath('./s:cfRule | ./x14:cfRule',namespaces=XLSX_NS):
    color=(r.xpath('.//s:fgColor/@rgb',namespaces=XLSX_NS) or
           ([w._differential_styles.styles[int(r.get('dxfId'))].fill.fgColor.rgb] if r.get('dxfId') else []))
    conditional.append((entry.get('sqref') or entry.findtext('xm:sqref',namespaces=XLSX_NS),r.get('type'),
                        r.xpath('./s:formula/text() | ./xm:f/text()',namespaces=XLSX_NS),[x[-6:] for x in color]))
  result[s.title]={
   'cells':list(s.values),
   'charts':[[[(x.tx.strRef.f,x.cat.strRef.f,x.val.numRef.f) for x in c.series], c.anchor._from.col,c.anchor._from.row] for c in s._charts],
   'images':[(hashlib.sha256(i._data()).hexdigest(), i.anchor._from.col,i.anchor._from.row) for i in s._images],
   'shapes':shapes,
   'conditionalFormats':conditional,
   'protection':dict(s.protection) if s.protection.sheet else None,
   'namedRanges': {name: definition.attr_text for name, definition in w.defined_names.items()} if s.title=='清单' else {},
   'merges':sorted(map(str,s.merged_cells.ranges)),
   'tables':[(t.displayName,t.ref,t.tableStyleInfo.name if t.tableStyleInfo else None) for t in s.tables.values()],
   **expense_annotations(package,part,xml)
  }
print(json.dumps(result,ensure_ascii=False,default=str))
`,file,acceptance));
}
let e;
const checks = [];
function pass(label) { checks.push(label); console.log('PASS', label); }
async function capture(label) {
    const state = inspect(await run.snapshot(label, e));
    await run.save(label + '-facts.json', state);
    return state;
}
async function reopen() {
    await e.page.close(); await run.waitClosed(); e = await run.open();
}
async function edit(op, name) {
    const doc = await e.read('清单', 'A1');
    const sheet = doc.sheets.find(item => item.name === name);
    const result = await e.command({ action:'exec', ops:[{ op, sheetId:sheet.id, expected:sheet.expected,
        ...(op === 'copy_sheet' ? { name:name+'副本', toIndex:doc.sheets.length } : {}) }] });
    assert.ok(result.complete, JSON.stringify(result.results));
}
try {
    await run.upload(fixture); e = await run.open();
    const original = inspect(fixture);
    await run.save('source-facts.json', original);
    for (const name of names) await edit('delete_sheet', name);
    assert.deepEqual(Object.keys(await capture('deleted')), ['清单']);
    await reopen();
    assert.deepEqual(Object.keys(await capture('deleted-reopened')), ['清单']);
    pass('sheet deletion and its result persist after reopening');
    await e.page.close(); await run.waitClosed();
    run.target.name = 'sheet-copies-' + Date.now() + '.xlsx';
    await run.upload(fixture); e = await run.open();
    for (const name of names) await edit('copy_sheet', name);
    function verifyCopies(book) {
        assert.deepEqual(book['清单'], original['清单']);
        for (const name of names) {
            assert.deepEqual(book[name], original[name]);
            const copy = book[name+'副本'], expected = structuredClone(original[name]);
            expected.charts = expected.charts.map(([series, col, row]) =>
                [series.map(refs => refs.map(ref => ref.replace(name, name+'副本'))), col, row]);
            if (expected.tables.length) {
                assert.notEqual(copy.tables[0][0], expected.tables[0][0], 'The copy needs a distinct Excel table name');
                expected.tables[0][0] = copy.tables[0][0];
            }
            assert.deepEqual(copy, expected, name);
        }
    }
    verifyCopies(await capture('copied'));
    await reopen();
    verifyCopies(await capture('copied-reopened'));
    pass('native copies preserve objects, update local chart references, without touching originals');
    await run.save('result.json', { passed:true, checks });
} catch (error) {
    await run.save('result.json', { passed:false, checks, error:error.stack });
    throw error;
} finally { await run.close(); }
