import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { live, python } from './word-handoff-live.mjs';

// A purchasing clerk maintains an order register and a separate review sheet.
const main = 'Orders', other = 'Review';
const find = { text:'Maple Trading', wholeCell:true };
const criteria = { values:['Maple Trading'] };
const rule = {type:'cellIs', operator:'greaterThan', formula1:'10'};
const valueFields = [{field:'Quantity', function:'sum'}];
const texts = {anchor:'E2',width:35,height:10,text:'Check open orders'};
const naming = {nameScope:'workbook',definedName:'OpenOrders'};
const source = {dataRange:'A1:B4',chartType:'column',anchor:'E2'};
const img = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jJRkAAAAASUVORK5CYII=','base64');
const dataUrl = 'data:image/png;base64,' + img.toString('base64');
const media = {dataUrl,hash:createHash('sha256').update(img).digest('hex')};
const cell = (d, addr = 'B2') => d.cells.find(c => c.address === addr);
// [proof selector, arguments, fixture preparation, peer deletion, writable readback]
const entries = {
    set_cell_value:['cells.B2',{cell:'B2',value:31}],
    set_cell_formula:['cells.B2',{cell:'B2',formula:'=SUM(B3:B4)'}],
    set_cell_format:['cells.B2',{cell:'B2',bold:true},null,null,'format'],
    clear_cell:['cells.B2',{cell:'B2'}],
    clear_range:['rangeExpected',{range:'A2:B3'}],
    delete_rows:['rowReadExpected',{row:2,count:1}],
    replace_matches:['find',{find,replacement:'Maple Supply'}],
    set_range_values:['rangeExpected',{range:'B2:B3',values:[[31],[45]]}],
    set_range_format:['rangeExpected',{range:'B2',locked:false},null,null,'format'],
    set_outline:['outline.expected',{axis:'row',start:2,end:3,outlineAction:'group'}],
    add_defined_name:['definedNamesExpected',{...naming,reference:"'Orders'!$A$1:$B$4"}],
    change_defined_name:['definedNamesExpected',{...naming,newName:'PendingOrders'},'add_defined_name','delete_defined_name'],
    delete_defined_name:['definedNamesExpected',naming,'add_defined_name','delete_defined_name'],
    set_row_height:['rows.2',{row:2,height:23}],
    set_column_width:['columns.2',{column:2,width:21}],
    set_row_hidden:['rows.2',{row:2,hidden:true}],
    set_column_hidden:['columns.2',{column:2,hidden:true}],
    insert_rows:['structure.expected',{row:2,count:1}],
    insert_columns:['structure.expected',{column:2,count:1}],
    insert_cells:['rangeEditExpected',{range:'B2',shift:'down'}],
    delete_cells:['rangeEditExpected',{range:'B2',shift:'up'}],
    copy_range:['rangeEditExpected',{range:'A2:B2',destination:'A6',pasteMode:'all'}],
    cut_range:['rangeEditExpected',{range:'A2:B2',destination:'A6'}],
    fill_series:['rangeEditExpected',{range:'B2:B5',seedRange:'B2:B3',fillMode:'series'}],
    delete_columns:['structure.expected',{column:2,count:1}],
    add_sheet:['workbookExpected',{name:'Archive'}],
    rename_sheet:['structure.expected',{name:'Purchase Orders'}],
    delete_sheet:['sheet.expected',{}],
    move_sheet:['workbookExpected',{toIndex:1}],
    copy_sheet:['sheet.expected',{name:'Archive',toIndex:2}],
    set_sheet_properties:['sheet.propertiesExpected',{tabColor:'#225588'},null,'delete_sheet','sheet'],
    freeze_panes:['structure.expected',{rows:1,columns:0}],
    set_autofilter:['structure.expected',{range:'A1:B4'}],
    remove_autofilter:['structure.expected',{},'set_autofilter'],
    set_filter_criteria:['structure.filter.expected',{range:'A1:B4',filterColumn:'A',criteria}],
    clear_filter_criteria:['structure.filter.expected',{filterColumn:'A'},'set_filter_criteria'],
    set_print_settings:['pageSetup.expected',{orientation:'landscape',paperSize:'A4',fit:{wide:1,tall:0}},null,null,'print'],
    sort_range:['rangeExpected',{range:'A1:B4',keys:[{column:'B',order:'ascending'}],hasHeader:true}],
    merge_cells:['rangeExpected',{range:'A6:B6'}],
    unmerge_cells:['structure.expected',{range:'A6:B6'},'merge_cells'],
    add_conditional_format:['structure.expected',{range:'B2:B4',rule,format:{fill:'#FFDDEE'}}],
    set_conditional_format:['cf',{rule:{...rule,formula1:'20'}},'add_conditional_format','delete_conditional_format','cf'],
    delete_conditional_format:['cf',{},'add_conditional_format','delete_conditional_format'],
    set_data_validation:['validationExpected',{range:'B2:B4',rule:{type:'whole',operator:'greaterThan',formula1:0}}],
    remove_data_validation:['validationExpected',{range:'B2:B4'},'set_data_validation','remove_data_validation'],
    set_cell_hyperlink:['cells.A2',{cell:'A2',url:'https://example.com/orders'},null,null,'link'],
    add_cell_note:['cells.B2',{cell:'B2',text:'Count confirmed'}],
    edit_cell_note:['note',{cell:'B2',text:'Count verified'},'add_cell_note','delete_cell_note','note'],
    delete_cell_note:['note',{cell:'B2'},'add_cell_note','delete_cell_note'],
    insert_chart:['structure.expected',source],
    create_excel_table:['structure.expected',{range:'A1:B4',tableName:'PurchaseRegister',tableStyle:'TableStyleMedium2'}],
    set_excel_table:['table',{range:'A1:B3'},'create_excel_table','convert_excel_table','table'],
    convert_excel_table:['table',{},'create_excel_table','convert_excel_table'],
    create_pivot_table:['structure.expected',{dataRange:'A1:B4',anchor:'E4',rowFields:['Supplier'],valueFields}],
    set_pivot_fields:['pivot',{rowFields:[],columnFields:['Supplier'],valueFields},'create_pivot_table','delete_pivot_table','pivot'],
    refresh_pivot_table:['pivot',{},'create_pivot_table','delete_pivot_table'],
    delete_pivot_table:['pivot',{},'create_pivot_table','delete_pivot_table'],
    set_sheet_protection:['protection.expected',{enabled:true,allow:{autoFilter:true}}],
    set_workbook_protection:['workbookProtection.expected',{enabled:true},null,'N/A: workbook cannot be deleted'],
    insert_sheet_image:['drawingsExpected',{anchor:'E2',width:25,dataUrl}],
    insert_sheet_text_box:['drawingsExpected',texts],
    insert_sheet_shape:['drawingsExpected',{...texts,shapeType:'rect'}],
    set_sheet_drawing:['drawing',{width:46},'insert_sheet_shape','delete_sheet_drawing','drawing'],
    delete_sheet_drawing:['drawing',{},'insert_sheet_shape','delete_sheet_drawing'],
    set_chart:['chart',{title:'Purchase quantities'},'insert_chart','delete_chart','chart'],
    delete_chart:['chart',{},'insert_chart','delete_chart'],
};
const schema = await fs.readFile(new URL('../../src/com/DocSystem/agent/tool/OfficeToolFactory.java', import.meta.url),'utf8');
const catalog = [...schema.matchAll(/"xlsx:([a-z_]+)\|/g)].map(match => match[1]).sort();
const adapterSource = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
const conflictTable = adapterSource.match(/var conflictExpectedFields = \{([^}]+)\};/u);
assert.ok(conflictTable, 'XLSX adapter is missing its CONFLICT-message table');
const conflictOps = new Set([...conflictTable[1].matchAll(/\b([a-z_]+):\s*'([^']+)'/g)]
    .filter(match => match[2].trim()).map(match => match[1]));
const missingConflictOps = catalog.filter(op => !conflictOps.has(op));
assert.equal(missingConflictOps.length, 0, 'XLSX CONFLICT-message table missing: ' + missingConflictOps.join(', '));
console.log('XLSX CONFLICT-message table: ' + catalog.length + '/' + catalog.length + ' catalog operations');
const bandTable = adapterSource.slice(adapterSource.indexOf('var bandMessages = {'), adapterSource.indexOf('var conflictExpectedFields'));
const failureMessages = new Set([...bandTable.matchAll(/([A-Z][A-Z0-9_]+):\s*'([^']+)'/g)].map(match => match[1]));
const commonMessages = schema.slice(schema.indexOf('private static String officeFailure'), schema.indexOf('private static final java.util.List<String> RANGE_EDITS'));
const xlsxMessages = schema.slice(schema.indexOf('private static String spreadsheetFailure'), schema.indexOf('private static ToolResult editResult'));
for (const match of (commonMessages + xlsxMessages).matchAll(/((?:case "[A-Z0-9_]+":\s*)+)(?:return|guidance\s*=)\s*"([^"]+)"/g)) {
    for (const [,code] of match[1].matchAll(/"([A-Z0-9_]+)"/g)) failureMessages.add(code);
}
for (const [,condition] of xlsxMessages.matchAll(/if \(([^\n]+?)\)\s*return "[^"\n]+"/g)) {
    if (!/\bcode\b/.test(condition)) continue;
    for (const [,code] of condition.matchAll(/"([A-Z][A-Z0-9_]+)"/g)) failureMessages.add(code);
}
if (schema.includes('"此操作要求先解除工作表保护。"')) failureMessages.add('SHEET_PROTECTED');
failureMessages.add('CONFLICT'); // The per-operation table above checks this message.
const failureCodes = new Set([...adapterSource.matchAll(/\b(?:fail|new Error)\(\s*['"]([A-Z][A-Z0-9_]+)['"]/g)].map(match => match[1]));
const missingFailureCodes = [...failureCodes].filter(code => !failureMessages.has(code)).sort();
assert.deepEqual(missingFailureCodes, [], 'XLSX failure-message table missing: ' + missingFailureCodes.join(', '));
console.log('XLSX failure-message table: ' + failureCodes.size + '/' + failureCodes.size + ' failure codes');
if (['--check-conflict-table','--check-failure-table'].includes(process.argv[2])) process.exit(0);

assert.deepEqual(Object.keys(entries).sort(),catalog,'Every catalog operation needs a conformance entry');
const [output = path.join(process.env.DOCSYS_HOME || '/tmp','evidence/C1/conformance'), caseFilter, opFilter] = process.argv.slice(2);
await fs.mkdir(output,{recursive:true});
const run = await live(output,'xlsx',adapterSource);
const sourceFile = path.join(run.evidence,'source.xlsx');
const results = {};
const testDocument = run.target.name.slice(0,-5);
let session;
const fixture = `
from openpyxl import Workbook
import sys
w = Workbook()
s = w.active
s.title = 'Orders'
for row in [('Supplier','Quantity'),('Maple Trading',26),('Cedar Supply',13),('Birch Logistics',8)]:
    s.append(row)
s['B2'].number_format = '0.00'
w.create_sheet('Review').append(['Purchase review'])
if len(sys.argv) > 2:
    w.security = None
w.save(sys.argv[1])
`;
const semantic = `
from openpyxl import load_workbook
from lxml.etree import _Element
from zipfile import ZipFile
from xml.etree import ElementTree
from pathlib import Path
from copy import copy
import json, sys
sys.path.insert(0, str(Path('scripts/acceptance').resolve()))
from office_round_checks import expense_chart_caches_match, expense_objects, weekly_print_semantics, weekly_print_state
w = load_workbook(sys.argv[1], rich_text=True)
def xml(obj):
    if obj is None:
        return None
    return xml_facts(obj if isinstance(obj, _Element) else obj.to_tree())
def xml_facts(node):
    return [node.tag, dict(node.attrib), node.text, [xml_facts(child) for child in node]]
def chart_xml(chart):
    tree = chart._write()
    for node in tree.iter():
        if node.tag in ('strRef', 'numRef', 'multiLvlStrRef') and node.find('f') is not None:
            for cache in list(node):
                if cache.tag in ('strCache', 'numCache', 'multiLvlStrCache'):
                    node.remove(cache)
        leader = node.find('showLeaderLines') if node.tag == 'dLbls' else None
        if leader is not None and leader.get('val') in ('0', 'false'):
            node.remove(leader)
    return xml(tree)
calculated = load_workbook(sys.argv[1], data_only=True)
for objects in expense_objects(sys.argv[1]).values():
    assert all(expense_chart_caches_match(chart, calculated, {}) for chart in objects['charts']), 'Chart cache does not match its source'
records = []
for index, s in enumerate(w):
    cells = {}
    for c in s._cells.values():
        if c.value is None and not c.has_style and not c.comment and not c.hyperlink:
            continue
        style = [xml(copy(a)) for a in [c.font,c.fill,c.alignment,c.border,c.protection]] if c.has_style else None
        cells[c.coordinate] = [c.data_type,str(c.value),style,c.number_format,
            [c.comment.text,c.comment.author] if c.comment else None,
            [c.hyperlink.target,c.hyperlink.location,c.hyperlink.tooltip] if c.hyperlink else None]
    with ZipFile(sys.argv[1]) as z:
        document = ElementTree.fromstring(z.read(f'xl/worksheets/sheet{index+1}.xml'))
    row_properties = {int(r.attrib['r']):r.attrib for r in document.findall('.//{*}sheetData/{*}row')}
    rows = {k:[v.height,bool(v.hidden),v.outlineLevel,bool(v.collapsed)] for k,v in s.row_dimensions.items()
            if v.hidden or v.outlineLevel or v.collapsed or row_properties[k].get('customHeight') in ('1','true')
            or v.height not in (None,s.sheet_format.defaultRowHeight)}
    properties = s.sheet_properties.to_tree()
    properties.remove(properties.find('pageSetUpPr'))
    outline = properties.find('outlinePr')
    for key, value in {'applyStyles':'0','showOutlineSymbols':'1','summaryBelow':'1','summaryRight':'1'}.items():
        if key not in outline.attrib:
            outline.set(key,value)
    print_facts = weekly_print_semantics(weekly_print_state(sys.argv[1],index))
    cols = {k:[v.width,bool(v.hidden),v.outlineLevel,bool(v.collapsed),v.min,v.max] for k,v in s.column_dimensions.items()}
    records.append([s.title,s.sheet_state,cells,rows,cols, sorted(map(str,s.merged_cells.ranges)),s.freeze_panes,
        xml(s.auto_filter),xml(s.protection),print_facts,str(s.print_area),s.print_title_rows,s.print_title_cols,
        [xml(t) for t in s.tables.values()], [xml(p) for p in s._pivots], [chart_xml(c) for c in s._charts],
        [xml(i.anchor) for i in s._images], [xml(r) for key in s.conditional_formatting for r in s.conditional_formatting[key]],
        xml(s.data_validations), xml_facts(properties), [xml(n) for n in s.defined_names.values()]])
print(json.dumps([records,[xml(n) for n in w.defined_names.values()],xml(w.security)],sort_keys=True))
`;
function proof(d, selector) {
    const selected = {
        'A2':() => cell(d,'A2'), 'B2':() => cell(d), rows:() => d.rows.find(r => r.row === 2),
        columns:() => d.columns.find(c => c.column === 2), cf:() => d.structure.conditionalFormats[0],
        note:() => d.comments[0], table:() => d.structure.tables[0], pivot:() => d.structure.pivots[0],
        drawing:() => d.drawings[0], chart:() => d.structure.charts[0],
    }[selector.startsWith('cells.') ? selector.split('.')[1] : selector.split('.')[0]];
    const object = selected ? selected() : selector.split('.').reduce((o,k) => o[k],d);
    assert.ok(object, selector + ' missing');
    return typeof object === 'string' ? {expected:object} :
        Object.fromEntries(Object.entries(object).filter(([k]) => ['expected','chartExpected'].includes(k)));
}
async function make(editor, name, extra = {}, sheet = main, readRange = 'A1:H8') {
    const [selector, args] = entries[name];
    if (selector === 'find') return {op:name,...args,...proof(await editor.command({action:'read',find}), 'expected'),...extra};
    const d = await editor.read(sheet,readRange);
    const locators = {
        cf:{ruleId:d.structure.conditionalFormats[0]?.id}, table:{tableName:d.structure.tables[0]?.name},
        pivot:{pivotName:d.structure.pivots[0]?.name}, drawing:{drawingId:d.drawings[0]?.id},
        chart:{chartId:d.structure.charts[0]?.id},
    };
    const loc = ['copy_range','cut_range'].includes(name) ? {destinationSheetId:d.sheet.id} : locators[selector];
    const selectedProof = selector.startsWith('cells.') ? 'cells.' + (extra.cell ?? args.cell) : selector;
    return {op:name,...(['add_sheet','set_workbook_protection'].includes(name) ? {} : {sheetId:d.sheet.id}),
        ...(name === 'create_pivot_table' ? {dataSheetId:d.sheet.id} : {}),...loc,...args,
        ...(extra.expected === undefined ? proof(d,selectedProof) : {}),...extra};
}
async function execute(editor, ops, expected = 'applied', index = ops.length - 1) {
    const r = await editor.command({action:'exec',ops,imageKeys:{[dataUrl]:media}});
    const result = r.results[index];
    assert.ok(result,JSON.stringify(r.results));
    assert.equal(expected === 'applied' ? result.status : result.code,expected,JSON.stringify(r.results));
    return r;
}
async function compareFiles(before, after) {
    const left = JSON.parse(python(semantic,before)), right = JSON.parse(python(semantic,after));
    assert.deepEqual(right,left);
}
const roundtrip = {
    format:d => cell(d).editableFormat,
    cf:d => {const {rule,format} = d.structure.conditionalFormats[0]; return {rule,format};},
    print:d => Object.fromEntries(Object.entries(d.pageSetup).filter(([k]) =>
        ['orientation','paperSize','margins','scalePercent','fit','printArea','repeatRows','repeatColumns','header','footer'].includes(k))),
    sheet:d => ({hidden:d.sheet.hidden,tabColor:d.sheet.tabColor || 'none'}),
    link:d => Object.fromEntries(Object.entries(cell(d,'A2').hyperlink).filter(([k,v]) => ['url','location','tooltip','displayText'].includes(k) && v != null)),
    note:d => ({text:d.comments[0].text}),
    table:d => Object.fromEntries(Object.entries(d.structure.tables[0]).filter(([k]) =>
        ['range','tableStyle','headerRow','bandedRows','bandedColumns','firstColumn','lastColumn','totalRow','totalFunctions'].includes(k))),
    pivot:d => Object.fromEntries(Object.entries(d.structure.pivots[0]).filter(([k]) =>
        ['rowFields','columnFields','filterFields','valueFields'].includes(k))),
    drawing:d => Object.fromEntries(Object.entries(d.drawings[0]).filter(([k]) => ['anchor','width','height'].includes(k))),
    chart:d => Object.fromEntries(Object.entries(d.structure.charts[0]).filter(([k]) =>
        ['dataRange','categoryRange','dataSheetId','seriesInRows','chartType','title','legend','anchor','width','height','seriesStyles','axisStyles'].includes(k))),
};
const independent = (e, on = other) => make(e,'set_cell_value',{cell:'B2',value:200},on);
const conflictNames = {
    'sheet.propertiesExpected':'set_sheet_properties','structure.expected':'freeze_panes','pageSetup.expected':'set_print_settings',
    'workbookExpected':'add_sheet','drawingsExpected':'insert_sheet_text_box','structure.filter.expected':'set_filter_criteria',
    'cf':'set_conditional_format','table':'set_excel_table','pivot':'set_pivot_fields','chart':'set_chart','drawing':'set_sheet_drawing',
    'definedNamesExpected':'add_defined_name','validationExpected':'set_data_validation','note':'edit_cell_note','outline.expected':'set_outline',
    'protection.expected':'set_sheet_protection','workbookProtection.expected':'set_workbook_protection',
    'rows.2':'set_row_height','columns.2':'set_column_width','find':'replace_matches',
    merge_cells:'merge_cells',remove_data_validation:'set_data_validation',set_cell_hyperlink:'set_cell_hyperlink',
};
const peerArgs = {
    set_cell_value:{value:99},set_sheet_properties:{tabColor:'#662299'}, freeze_panes:{rows:2},
    set_print_settings:{orientation:'landscape'},set_filter_criteria:{criteria:{values:['Cedar Supply']}},add_sheet:{name:'Prior orders'},add_defined_name:{definedName:'PriorOrders'},
    set_cell_format:{italic:true},set_cell_hyperlink:{url:'https://peer.example.com/orders'},
    set_data_validation:{rule:{type:'whole',operator:'greaterThan',formula1:1}},
    set_conditional_format:{rule:{...rule,formula1:'19'}},set_excel_table:{range:'A1:B4',tableStyle:'TableStyleMedium3'},
    set_pivot_fields:{rowFields:['Supplier'],columnFields:[],valueFields:[{field:'Quantity',function:'average'}]},
};
async function runCase(op, test) {
    const [selector,,setup,remove,fields] = entries[op];
    run.target.name = testDocument + '-' + op + '-' + test + '.xlsx';
    await run.upload(sourceFile);
    session = await run.open();
    if (setup) await execute(session,[await make(session,setup)]);
    if (fields === 'link' && test === 'readback') await execute(session,[await make(session,op)]);
    const edit = await make(session,op);
    if (test === 'a') {
        const disturber = 'Z1';
        const neighbor = op === 'fill_series' ? await make(session,'set_cell_value',{value:29})
            : await make(session,'set_cell_value',{cell:disturber,expected:cell(await session.read(main,disturber),disturber).expected,value:200});
        await execute(session,[neighbor,edit], 'applied', 0).then(r => assert.equal(r.results[1].status,'applied',JSON.stringify(r.results)));
    } else if (test === 'b') {
        const small = entries[op][1].range || 'A1:B4';
        const tightRange = small.includes('A6') || selector.includes('B2') || selector.startsWith('columns') || selector.startsWith('rows') ? 'A1:B6' : small;
        if (selector === 'rangeExpected' || selector === 'rowReadExpected') {
            await execute(session,[edit]);
            await session.page.close();
            run.target.name = testDocument + '-' + op + '-' + test + '-tight.xlsx';
            await run.upload(sourceFile);
            session = await run.open();
            if (setup) await execute(session,[await make(session,setup)]);
            await execute(session,[await make(session,op,{},main,tightRange)]);
        } else {
            const tight = await make(session,op,{},main,tightRange);
            assert.deepEqual(tight.expected ?? tight.chartExpected,edit.expected ?? edit.chartExpected);
        }
    } else if (test === 'partial-deleted-first') {
        await execute(session,[await make(session,'delete_sheet')]);
        const valid = await independent(session);
        const receipt = await execute(session,[edit,valid],'CONFLICT',0);
        assert.deepEqual(receipt.results.map(({status,code}) => [status,code]), [['failed','CONFLICT'],['skipped',undefined]]);
        assert.equal(receipt.applied,0);
        assert.equal(cell(await session.read(other,'B2')).expected,valid.expected);
    } else if (test === 'c' || test === 'd') {
        // Publish the new chart before the peer opens. Keep the original edit stale after deletion.
        if (op === 'set_chart' && test === 'd') await run.snapshot(op + '-' + test + '-fixture',session);
        const peer = await run.open(true);
        try {
            if (test === 'd') await execute(peer,[await make(peer,remove || 'delete_sheet')]);
            else {
                const change = ['set_cell_format','set_range_format'].includes(op) ? 'set_cell_format' : conflictNames[op] || conflictNames[selector] || 'set_cell_value';
                await execute(peer,[await make(peer,change,peerArgs[change])]);
            }
            // Save and wait for the original editor to receive the peer's changes.
            await run.snapshot(op + '-' + test + '-peer',peer);
            await execute(session,[edit],'CONFLICT');
        } finally { await peer.page.close(); }
    } else {
        const before = await run.snapshot(op + '-' + test + '-before',session);
        if (test === 'readback') {
            const read = await session.read(main,'A1:H8');
            const values = roundtrip[fields](read);
            await execute(session,[{...edit,...values}]);
            const after = await run.snapshot(op + '-' + test + '-after',session);
            await compareFiles(before,after);
            assert.deepEqual(roundtrip[fields](await session.read(main,'A1:H8')),values);
            return;
        }
    }
}
try {
    python(fixture,sourceFile);
    for (const op of catalog.filter(x => !opFilter || RegExp(opFilter).test(x))) {
        results[op] = {};
        const tests = ['a','b','c','d',...(op === 'set_cell_value' ? ['partial-deleted-first'] : []),...(entries[op][4] ? ['readback'] : [])];
        for (const test of tests.filter(x => !caseFilter || RegExp(caseFilter).test(x))) {
            try {
                const deletion = entries[op]?.[3];
                if (test === 'd' && deletion?.startsWith('N/A:')) results[op][test] = deletion;
                else { await runCase(op,test); results[op][test] = 'PASS'; }
            }
            catch (error) { results[op][test] = error.message; console.log('FAIL',op,test,error.message.split('\n')[0]); }
            finally { if (session) { await session.page.close(); session = undefined; } }
            await run.save('matrix.json',results);
        }
    }
} finally { await run.close(); }
const counts = Object.values(results).flatMap(Object.values);
const passed = counts.filter(x => x === 'PASS').length;
const notApplicable = counts.filter(x => x.startsWith('N/A:')).length;
const failed = counts.length - passed - notApplicable;
console.log('Matrix:',Object.keys(results).length,'operations,',passed,'PASS /',notApplicable,'N/A /',failed,'FAIL');
process.exitCode = failed ? 1 : 0;
