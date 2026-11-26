import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import {execFileSync, spawnSync} from 'node:child_process';
import {live} from './word-handoff-live.mjs';

const output = process.argv[2];
await fs.mkdir(output, {recursive:true});
const adapter = process.env.DOCSYS_X7_ADAPTER && await fs.readFile(new URL('./docsys-ai/spreadsheet.js',import.meta.url),'utf8');
const run = await live(output,'xlsx',adapter);
const source = path.join(run.evidence,'source.xlsx');
const python = process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3';
const scenario = 'xlsx-purchase-table-pivot', purchases = '采购明细', summary = '汇总';
let editor;
function py(...args) { const r = spawnSync(python,args,{encoding:'utf8'}); assert.equal(r.status,0,r.stderr || r.stdout); }
async function edit(ops) {
    const result = await editor.command({action:'exec',ops});
    assert.ok(result.complete,JSON.stringify(result.results || result));
    return result.document;
}
const read = (sheet = purchases, range = 'A1:G20') => editor.read(sheet,range);
const cell = (state,address) => state.cells.find(item => item.address === address);
async function check(label, original = false) {
    const file = await run.snapshot(label,editor), report = path.join(run.evidence,label+'-checks.json');
    const result = spawnSync(python,['scripts/acceptance/office_round_checks.py',scenario,source,file,report,...(original ? ['--expect-original'] : [])]);
    const facts = await fs.readFile(report,'utf8');
    assert.equal(result.status,0,facts);
    console.log('PASS',label);
}
async function reopen() { await editor.page.close(); await run.waitClosed(); editor = await run.open(); }
async function verifySummary(label, range) {
    const saved = await run.snapshot(label, editor);
    const observation = await editor.command({action:'read',sheet:summary,range,formatMode:'stored'});
    await run.save(label+'-observation.json',observation);
    const java = path.join(execFileSync('/usr/libexec/java_home',['-v','1.8'],{encoding:'utf8'}).trim(),'bin/java');
    const report = path.join(run.evidence,label+'-verification.json');
    execFileSync(java,['-cp','WebRoot/WEB-INF/office-verifier/classes:WebRoot/WEB-INF/office-verifier/lib/*',
        'com.DocSystem.agent.office.OfficeVerificationWorker','xlsx',path.join(run.evidence,label+'-observation.json'),saved,report]);
    const result = JSON.parse(await fs.readFile(report,'utf8'));
    assert.equal(result.verification?.status,'VERIFIED',JSON.stringify(result));
    return saved;
}
try {
    py('scripts/acceptance/office_round_fixtures.py','purchase-orders',source);
    await run.upload(source); editor = await run.open();
    let state = await read();
    await edit([{op:'create_excel_table',sheetId:state.sheet.id,range:'A1:F19',tableName:'采购表',tableStyle:'TableStyleMedium2',bandedRows:true,expected:state.structure.expected}]);
    state = await read();
    let table = state.structure.tables[0];
    const tableOp = (op, fields = {}) => ({op,sheetId:state.sheet.id,tableName:table.name,expected:table.expected,...fields});
    const deleteRead = await read(purchases,'A4:G4');
    assert.equal(typeof deleteRead.deleteRows.expected,'string');
    const deleted = await editor.command({action:'exec',ops:[{op:'delete_rows',sheetId:state.sheet.id,...deleteRead.deleteRows}]});
    assert.ok(deleted.complete,JSON.stringify(deleted));
    assert.equal((await read()).structure.tables[0].range,'A1:F18');
    state = await read(); table = state.structure.tables[0];
    await edit([tableOp('set_excel_table',{newName:'采购明细表',tableStyle:'TableStyleMedium9',bandedRows:false,range:'A1:F20'})]);
    table = (await read()).structure.tables[0];
    assert.deepEqual([table.name,table.style,table.bandedRows,table.range],['采购明细表','TableStyleMedium9',false,'A1:F20']);
    await edit([tableOp('convert_excel_table')]);
    await reopen();
    assert.equal((await read()).structure.tables.length,0);
    console.log('PASS table rename, resize, convert and native data-row delete');
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'purchase-table-filter-' + Date.now() + '.xlsx';
    await run.upload(source); editor = await run.open();
    state = await read();
    await edit([{op:'create_excel_table',sheetId:state.sheet.id,range:'A1:F19',tableName:'采购表',tableStyle:'TableStyleMedium2',bandedRows:true,expected:state.structure.expected}]);
    state = await read();
    await edit([{op:'insert_rows',sheetId:state.sheet.id,row:4,count:1,expected:state.structure.expected}]);
    state = await read(purchases,'A1:F20');
    assert.equal(state.structure.tables[0].range,'A1:F20');
    await edit([{op:'sort_range',sheetId:state.sheet.id,range:state.range,hasHeader:true,
        keys:[{column:'D',order:'descending'}],expected:state.rangeExpected}]);
    state = await read();
    table = state.structure.tables[0];
    await edit([{op:'set_filter_criteria',sheetId:state.sheet.id,tableName:table.name,filterColumn:'B',
        criteria:{values:['华兴供应']},expected:table.filter.expected}]);
    await run.snapshot('table-filtered',editor);
    await reopen();
    const filtered = await run.snapshot('table-filtered-reopened',editor);
    py('-c',
        'from openpyxl import load_workbook; import sys; s=load_workbook(sys.argv[1])["采购明细"]; t=s.tables["采购表"]; assert t.ref=="A1:F20" and t.autoFilter.ref==t.ref; f=t.autoFilter.filterColumn[0]; assert f.colId==1 and f.filters.filter==["华兴供应"]; q=[s.cell(r,4).value for r in range(2,20)]; assert q==sorted(q,reverse=True) and s["D20"].value is None; assert all(bool(s.row_dimensions[r].hidden)==(s.cell(r,2).value!="华兴供应") for r in range(2,21))',filtered);
    console.log('PASS table insertion, complete-body sort, native filter');
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'purchase-table-pivot-' + Date.now() + '.xlsx';
    await run.upload(source); editor = await run.open();
    state = await read();
    await edit([{op:'create_excel_table',sheetId:state.sheet.id,range:'A1:F19',tableName:'采购表',tableStyle:'TableStyleMedium2',bandedRows:true,expected:state.structure.expected}]);
    state = await read();
    const initial = state.structure.tables[0];
    assert.equal(initial.expected,(await read(purchases,'A1')).structure.tables[0].expected);
    const conflict = await editor.command({action:'exec',ops:[{op:'set_excel_table',sheetId:state.sheet.id,tableName:initial.name,tableStyle:'TableStyleMedium9',expected:'stale'}]});
    assert.equal(conflict.results[0].code,'CONFLICT');
    await edit([{op:'set_cell_value',sheetId:state.sheet.id,cell:'G1',value:'金额',expected:cell(state,'G1').expected},
        {op:'set_excel_table',sheetId:state.sheet.id,tableName:initial.name,range:'A1:G19',expected:initial.expected}]);
    state = await read();
    await edit(Array.from({length:18},(_,i) => ({op:'set_cell_formula',sheetId:state.sheet.id,cell:'G'+(i+2),formula:'=采购表[[#This Row],[数量]]*采购表[[#This Row],[单价]]',expected:cell(state,'G'+(i+2)).expected})));
    state = await read();
    await edit([{op:'insert_rows',sheetId:state.sheet.id,row:20,count:1,expected:state.structure.expected}]);
    state = await read();
    await edit([{op:'set_excel_table',sheetId:state.sheet.id,tableName:'采购表',totalRow:true,
        range:'A1:G20',
        totalFunctions:[{columnName:'数量',function:'sum'},{columnName:'金额',function:'sum'}],expected:state.structure.tables[0].expected}]);
    const dest = await read(summary,'A1');
    const pivotCreate = {op:'create_pivot_table',sheetId:dest.sheet.id,anchor:'A1',
        rowFields:['供应商'],columnFields:['品类'],valueFields:[{field:'金额',function:'sum'}],expected:dest.structure.expected};
    const plain = await verifySummary('before-rejection','A1:E7');
    for (const [source,code] of [
        [{sourceTable:'采购表',dataRange:'A1:G19',dataSheetId:state.sheet.id},'PIVOT_SOURCE_AMBIGUOUS'],
        [{dataRange:'A1:H19',dataSheetId:state.sheet.id},'PIVOT_SOURCE_HEADERS']
    ]) {
        const result = await editor.command({action:'exec',ops:[{...pivotCreate,...source}]});
        assert.equal(result.results[0].code,code,JSON.stringify(result.results));
    }
    const rejected = await verifySummary('after-rejection','A1:E7');
    // The force-save updates the package modification timestamp even when it stores no changes.
    py('-c', 'from zipfile import ZipFile; from lxml import etree; import sys; a,b=map(ZipFile,sys.argv[1:]); assert set(a.namelist()) == set(b.namelist()); core="docProps/core.xml"; assert all(a.read(n)==b.read(n) for n in a.namelist() if n!=core); roots=[etree.fromstring(z.read(core)) for z in (a,b)]; [r.remove(r.find("{http://purl.org/dc/terms/}modified")) for r in roots]; assert etree.tostring(roots[0])==etree.tostring(roots[1])',plain,rejected);
    await edit([{...pivotCreate,dataRange:'A1:G19',dataSheetId:state.sheet.id}]);
    const rangePivot = await read(summary,'A1:E7');
    assert.equal(rangePivot.structure.pivots[0].range,'A1:E7');
    await edit([{op:'delete_pivot_table',sheetId:rangePivot.sheet.id,pivotName:rangePivot.structure.pivots[0].name,expected:rangePivot.structure.pivots[0].expected}]);
    const cleared = await read(summary,'A1:E7');
    await edit([{...pivotCreate,anchor:'A3',expected:cleared.structure.expected,sourceTable:'采购表'}]);
    console.log('PASS rejected pivot leaves every saved package part intact and either source works');
    state = await read();
    await edit([{op:'set_excel_table',sheetId:state.sheet.id,tableName:'采购表',range:'A1:G20',expected:state.structure.tables[0].expected}]);
    state = await read();
    await edit([{op:'set_cell_value',sheetId:state.sheet.id,cell:'A20',value:'汇总',expected:cell(state,'A20').expected}]);
    const summaryBeforeRefresh = await read(summary,'A1:F12');
    const priorPivot = summaryBeforeRefresh.structure.pivots[0];
    await edit([{op:'refresh_pivot_table',sheetId:summaryBeforeRefresh.sheet.id,pivotName:priorPivot.name,expected:priorPivot.expected}]);
    await check('saved');
    await verifySummary('pivot-verification','A3:E9');
    await reopen(); await check('reopened');
    let pivot = (await read(summary,'A1:E12')).structure.pivots[0];
    const pivotOp = (op, fields = {}) => ({op,sheetId:pivotSheet,pivotName:pivot.name,expected:pivot.expected,...fields});
    const pivotSheet = (await read(summary,'A1')).sheet.id;
    await edit([pivotOp('set_pivot_fields',{columnFields:[],filterFields:['品类'],valueFields:[{field:'金额',function:'average'},{field:'数量',function:'count'}]})]);
    pivot = (await read(summary,'A1:E12')).structure.pivots[0];
    assert.deepEqual([pivot.columnFields,pivot.filterFields,pivot.valueFields],[[],['品类'],[{field:'金额',function:'average'},{field:'数量',function:'count'}]]);
    await edit([pivotOp('refresh_pivot_table')]);
    pivot = (await read(summary,'A1:E12')).structure.pivots[0];
    await edit([pivotOp('delete_pivot_table')]);
    assert.deepEqual((await read(summary,'A1')).structure.pivots,[]);
} finally { await run.close(); }
