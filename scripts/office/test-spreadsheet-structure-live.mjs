import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

// Real editors on the local 8100 server, route-local XLSX adapter, no model.
// Runs every workbook-structure operation, verifies a peer editor and the saved snapshot,
const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-structure-live.mjs OUTPUT');
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
await fs.mkdir(path.resolve(output), { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'xlsx-structure-'));
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-xlsx-structure-' + Date.now() + '.xlsx' };
const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
const bridge = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const report = { target, evidence, scope: 'REAL_TWO_EDITOR_LOCAL_ADAPTER_NO_MODEL', sourceSha256: createHash('sha256').update(source).digest('hex'), checks: [], passed: false };
function check(name) { report.checks.push(name); console.log('PASS', name); }
const fixture = path.join(evidence, 'source.xlsx');
const python = spawnSync('python3', ['-c', `
import random, sys
from openpyxl import Workbook
from openpyxl.styles import Font, PatternFill
random.seed(7)
wb = Workbook(); ws = wb.active; ws.title = '销售明细'
ws.append(['月份', '地区', '产品线', '销售额(万元)', '去年同期(万元)', '负责人'])
for c in ws[1]: c.font = Font(bold=True, color='FFFFFF'); c.fill = PatternFill('solid', fgColor='2F5597')
people = {'华东': '陈立', '华南': '林芳', '华北': '王磊', '西南': '赵敏'}
for m in range(1, 7):
    for region in people:
        for line in ['办公软件', '云服务']:
            cur = round(random.uniform(40, 160), 1); ws.append([f'2026-{m:02d}', region, line, cur, round(cur * random.uniform(0.75, 1.25), 1), people[region]])
wb.save(sys.argv[1])`, fixture], { encoding: 'utf8' });
assert.equal(python.status, 0, python.stderr);
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
async function api(route, form) {
    const body = await (await context.request.post(base + route, { form })).json();
    assert.ok(body.status === 'ok' || body.success === true, route + ':' + JSON.stringify(body.error || body).slice(0, 400));
    return body.data;
}
async function open(ai) {
    const ticket = ai ? await api('/Bussiness/getAIOfficeTicket.do', target) : null;
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST', ...(ticket ? { aiTicket: ticket.ticket } : {}) });
    const page = await context.newPage();
    page.on('pageerror', error => { (report.pageErrors ||= []).push(error.message); console.error('PAGE', error.message); });
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'spreadsheet.js') return route.fulfill({ contentType: 'text/javascript', body: source });
        if (file === 'plugin.js') return route.fulfill({ contentType: 'text/javascript', body: bridge });
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'XLSX structure test', guid, variations: [{ description: 'XLSX structure test', url: 'index.html', icons: [], EditorsSupport: ['cell'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script><script src="spreadsheet.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'cell', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'xlsx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: ai ? 'AI structure test' : 'Human structure test' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/xlsx-structure-test.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/xlsx-structure-test.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 60000 });
    let plugin;
    for (let i = 0; i < 200; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready).catch(() => false)) break;
        await page.waitForTimeout(100);
    }
    assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready));
    const editor = page.frames().find(frame => frame.url().includes('/spreadsheeteditor/main/index.html'));
    const compile = await plugin.evaluate(() => {
        const slash = String.fromCharCode(92);
        try { new Function('(' + window.docsysAI.spreadsheetCommand.toString().split(slash).join(slash + slash) + ')();'); return true; } catch (error) { return error.message; }
    });
    assert.equal(compile, true, 'Serialized SDK command must compile');
    const command = request => plugin.evaluate(request => new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(Error('TEST_COMMAND_TIMEOUT:' + request.action)), 60000);
        window.docsysAI.command({ ...request, documentType: 'cell' }).then(value => { clearTimeout(timer); resolve(value); }, error => { clearTimeout(timer); reject(error); });
    }), request);
    const read = (sheet = '销售明细', range = 'A1:G49') => command({ action: 'read', sheet, range });
    return { page, editor, command, read };
}
async function flush(session) {
    await session.editor.waitForFunction(() => {
        const api = window.Asc.editor;
        api.asc_Save(true);
        return api.P8 === true && !api.asc_isDocumentModified() && !window.AscCommon.History.L1() && api.pl.lm.aBa === null && api.pl.lm.s_b === null;
    }, undefined, { timeout: 45000, polling: 200 });
}
async function snapshot(label) {
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const file = path.join(evidence, label + '.xlsx');
    await fs.writeFile(file, Buffer.from(receipt.snapshotBase64, 'base64'));
    const inspected = spawnSync('python3', ['-c', `
import json, sys, warnings
warnings.simplefilter('ignore')
from openpyxl import load_workbook
wb = load_workbook(sys.argv[1]); out = []
for ws in wb:
    rules = [(str(k.sqref), [r.type for r in v]) for k, v in ws.conditional_formatting._cf_rules.items()]
    out.append({'name': ws.title, 'freeze': ws.freeze_panes, 'filter': ws.auto_filter.ref, 'merged': sorted(str(r) for r in ws.merged_cells.ranges),
        'charts': len(ws._charts), 'rows': [[c for c in row] for row in ws.iter_rows(values_only=True)]})
import zipfile
z = zipfile.ZipFile(sys.argv[1]); xml = ''.join(z.read(n).decode('utf8') for n in z.namelist() if n.startswith('xl/worksheets/sheet'))
print(json.dumps({'sheets': out, 'cfRules': xml.count('cfRule '), 'cfFormulas': [s.split('</xm:f>')[0] for s in xml.split('<xm:f>')[1:]] + [s.split('</formula>')[0] for s in xml.split('<formula>')[1:]]}, ensure_ascii=False, default=str))`, file], { encoding: 'utf8' });
    assert.equal(inspected.status, 0, inspected.stderr);
    const parsed = JSON.parse(inspected.stdout);
    await fs.writeFile(path.join(evidence, label + '.json'), JSON.stringify(parsed, null, 2));
    return parsed;
}
const value = (state, address) => state.cells.find(cell => cell.address === address)?.value;
async function exec(session, ops) {
    const result = await session.command({ action: 'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    return result;
}
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    const buffer = await fs.readFile(fixture);
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name, type: '1', size: String(buffer.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer } } })).json();
    assert.equal(uploaded.status, 'ok');
    const ai = await open(true);
    const original = await ai.read('销售明细', 'A1:F49');
    const sheetId = original.sheet.id;
    assert.ok(original.structure?.expected && original.workbookExpected, 'read exposes structure and workbook expected');
    assert.deepEqual(original.structure.merges, []); assert.equal(original.structure.autoFilter, null);
    const stale = await ai.command({ action: 'exec', ops: [{ op: 'insert_columns', sheetId, column: 6, count: 1, expected: original.structure.expected.replace(/.$/, '0') }] });
    assert.equal(stale.applied, 0); assert.equal(stale.results[0].code, 'CONFLICT');
    check('stale structure expected is rejected before writes');
    // Insert a column after 去年同期 and fill it with a growth-rate formula.
    let state = await ai.read();
    let result = await exec(ai, [{ op: 'insert_columns', sheetId, column: 6, count: 1, expected: state.structure.expected }]);
    state = await ai.read();
    assert.equal(value(state, 'F1'), ''); assert.equal(value(state, 'G1'), '负责人');
    assert.match(result.changes[0].label, /插入 1 列/);
    const header = state.cells.find(cell => cell.address === 'F1');
    // Every record gets a same-row formula written in this session: the sort must move it with its row.
    await exec(ai, [{ op: 'set_cell_value', sheet: '销售明细', cell: 'F1', value: '同比增长率', expected: header.expected },
        ...Array.from({ length: 48 }, (_, i) => ({ op: 'set_cell_formula', sheet: '销售明细', cell: 'F' + (i + 2), formula: `=(D${i + 2}-E${i + 2})/E${i + 2}`,
            expected: state.cells.find(cell => cell.address === 'F' + (i + 2)).expected }))]);
    check('native column insertion shifts later columns and accepts new cells');
    // Sort by sales ascending, keeping the header: text sorts after numbers, so a sorted header would move down.
    state = await ai.read();
    const sales = state.cells.filter(cell => /^D([2-9]|[1-4][0-9])$/.test(cell.address)).map(cell => cell.value);
    result = await exec(ai, [{ op: 'sort_range', sheetId, range: 'A1:G49', keys: [{ column: 'D', order: 'ascending' }], hasHeader: true, expected: state.rangeExpected }]);
    state = await ai.read();
    const sortedSales = state.cells.filter(cell => /^D([2-9]|[1-4][0-9])$/.test(cell.address)).map(cell => cell.value);
    assert.deepEqual(sortedSales, [...sales].sort((a, b) => a - b));
    assert.equal(value(state, 'D1'), '销售额(万元)'); assert.equal(value(state, 'F1'), '同比增长率');
    for (let row = 2; row <= 49; row++) {
        const cell = state.cells.find(item => item.address === 'F' + row);
        assert.equal(cell.formula, `=(D${row}-E${row})/E${row}`, 'formula follows its row');
        assert.ok(Math.abs(cell.value - (value(state, 'D' + row) - value(state, 'E' + row)) / value(state, 'E' + row)) < 1e-9, 'formula recalculated at F' + row);
    }
    check('sort keeps the header and orders the key column');
    state = await ai.read();
    await exec(ai, [{ op: 'freeze_panes', sheetId, rows: 1, columns: 0, expected: state.structure.expected }]);
    state = await ai.read();
    await exec(ai, [{ op: 'set_autofilter', sheetId, range: 'A1:G49', expected: state.structure.expected }]);
    state = await ai.read();
    await exec(ai, [{ op: 'add_conditional_format', sheetId, range: 'A2:G49', rule: { type: 'expression', formula1: '=$D2<$E2' }, format: { fill: '#FFC7CE' }, expected: state.structure.expected }]);
    state = await ai.read();
    await exec(ai, [{ op: 'add_conditional_format', sheetId, range: 'D2:D49', rule: { type: 'dataBar', color: '#5B9BD5' }, expected: state.structure.expected }]);
    state = await ai.read();
    assert.deepEqual(state.structure.freeze, { rows: 1, columns: 0 });
    assert.equal(state.structure.autoFilter, 'A1:G49');
    assert.equal(state.structure.conditionalFormats.length, 2);
    check('freeze, autofilter and conditional formats are readable after writes');
    // New summary sheet with a native chart and a merged title.
    result = await exec(ai, [{ op: 'add_sheet', name: '地区汇总', expected: state.workbookExpected }]);
    const summaryId = result.results[0].sheetId;
    let summary = await ai.read('地区汇总', 'A1:B6');
    await exec(ai, [{ op: 'set_range_values', sheetId: summaryId, range: 'A1:B6', values: [['各地区上半年销售额', null], ['地区', '销售额'], ['华东', 1217.3], ['华南', 1120.5], ['华北', 1050.2], ['西南', 1066.0]], expected: summary.rangeExpected }]);
    summary = await ai.read('地区汇总', 'A1:B1');
    await exec(ai, [{ op: 'merge_cells', sheetId: summaryId, range: 'A1:B1', expected: summary.rangeExpected }]);
    summary = await ai.read('地区汇总', 'A1:B6');
    result = await exec(ai, [{ op: 'insert_chart', sheetId: summaryId, dataRange: 'A2:B6', chartType: 'column', anchor: 'D2', title: '各地区销售额', expected: summary.structure.expected }]);
    summary = await ai.read('地区汇总', 'A1:B6');
    assert.equal(summary.structure.charts.length, 1); assert.deepEqual(summary.structure.merges, ['A1:B1']);
    await exec(ai, [{ op: 'rename_sheet', sheetId: summaryId, name: '地区汇总表', expected: summary.structure.expected }]);
    check('new sheet, merge, native chart and rename succeed');
    await flush(ai);
    const peer = await open(false);
    const peerState = await peer.read('销售明细', 'A1:G3');
    assert.equal(value(peerState, 'F1'), '同比增长率'); assert.equal(peerState.structure.autoFilter, 'A1:G49');
    assert.equal((await peer.read('地区汇总表', 'A1:B3')).structure.charts.length, 1);
    check('peer editor receives structure changes');
    const changed = await snapshot('changed');
    const detail = changed.sheets.find(item => item.name === '销售明细'), table = changed.sheets.find(item => item.name === '地区汇总表');
    assert.ok(detail && table, 'snapshot keeps both sheets: ' + JSON.stringify(changed.sheets.map(item => item.name)));
    assert.equal(detail.rows[0][5], '同比增长率'); assert.equal(detail.rows[0][6], '负责人');
    assert.equal(detail.freeze, 'A2'); assert.equal(detail.filter, 'A1:G49');
    assert.ok(changed.cfRules >= 2, 'two conditional format rules saved');
    assert.ok(changed.cfFormulas.some(formula => formula.replaceAll('&lt;', '<').includes('$D2<$E2')), 'expression is a formula, not text: ' + JSON.stringify(changed.cfFormulas));
    assert.deepEqual(table.merged, ['A1:B1']); assert.equal(table.charts, 1);
    assert.equal(table.rows[2][0], '华东');
    const detailSales = detail.rows.slice(1).map(row => row[3]);
    assert.deepEqual(detailSales, [...detailSales].sort((a, b) => a - b));
    detail.rows.slice(1).forEach((row, index) => assert.equal(row[5], `=(D${index + 2}-E${index + 2})/E${index + 2}`, 'saved formula follows its row'));
    check('saved snapshot contains column, sort, freeze, filter, rules, sheet, merge and chart');
    report.passed = true;
} catch (error) {
    report.error = error.stack || String(error);
    console.error(error);
    process.exitCode = 1;
} finally {
    await fs.writeFile(path.join(evidence, 'report.json'), JSON.stringify(report, null, 2));
    await browser.close();
}
