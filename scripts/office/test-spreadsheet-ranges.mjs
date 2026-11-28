import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';
import vm from 'node:vm';
import { webcrypto } from 'node:crypto';

// Adapter control-flow checks use an explicit SDK double, never a live service.
async function unit(source) {
    const model = new Map();
    let reply, deny = false, failAt, merged, afterLock;
    const clone = value => value == null ? value : JSON.parse(JSON.stringify(value));
    const state = address => {
        if (!model.has(address)) model.set(address, { content: null, style: null });
        return model.get(address);
    };
    function letters(col) {
        let name = '';
        for (++col; col; col = Math.floor((col - 1) / 26)) name = String.fromCharCode(65 + (col - 1) % 26) + name;
        return name;
    }
    function bounds(address) {
        const parts = address.replaceAll('$', '').toUpperCase().split(':').map(part => {
            const [, name, row] = part.match(/^([A-Z]+)([0-9]+)$/);
            return [Number(row) - 1, [...name].reduce((n, c) => n * 26 + c.charCodeAt(0) - 64, 0) - 1];
        });
        const [a, b = a] = parts;
        return { ya: Math.min(a[0], b[0]), za: Math.min(a[1], b[1]), Wa: Math.max(a[0], b[0]), Za: Math.max(a[1], b[1]) };
    }
    function Cell(address) {
        this.address = address;
        this.Zh = { Hb: sheet.Hb, Gb: bounds(address), CR: () => clone(state(address).content),
            Owd: () => clone(state(address).style), zUa: () => true,
            Fca: content => {
                if (failAt === address) { failAt = undefined; throw Error('INJECTED_WRITE_FAILURE'); }
                state(address).content = clone(content);
            },
            Pk: style => { state(address).style = clone(style); },
            uCa: () => address === merged ? { Tla: () => 'A1:B2' } : null, $K: () => false, Ps: () => '',
            zM: () => ({ rCa: () => !!state(address).style?.bold, Ewa: () => false, Si: () => 'Arial', eB: () => 11, z2: () => null, E1a: () => 2, Efb: () => false, J1b: () => 0, clone() { return this; } }),
            JHa: () => ({ Lz: 0, wrap: !!state(address).style?.wrapText, uL: state(address).style?.verticalAlignment ?? 0 }),
            b0: () => ({ t: { jl: 0 }, r: { jl: 0 }, b: { jl: 0 }, qe: { jl: 0 } }), vY: () => ({}), Lyc: () => null, eha: () => 'General' };
    }
    Cell.prototype.GetAddress = function () { return this.address; };
    Cell.prototype.GetValue2 = function () { return state(this.address).content?.value.text ?? ''; };
    Cell.prototype.GetText = function () { return String(this.GetValue2()); };
    Cell.prototype.SetBold = function (bold) { state(this.address).style = { ...state(this.address).style, bold }; };
    Cell.prototype.SetWrapText = function (wrapText) { state(this.address).style = { ...state(this.address).style, wrapText }; };
    Cell.prototype.SetAlignVertical = function (verticalAlignment) { state(this.address).style = { ...state(this.address).style, verticalAlignment: { bottom: 0, center: 1, distributed: 2, justify: 3, top: 4 }[verticalAlignment] }; };
    Cell.prototype.GetColumnWidth = () => 8.43;
    const emptyRanges = { get: () => ({ all: [] }) };
    const sheet = { GetName: () => 'Data', GetIndex: () => 0,
        Hb: { Cd: () => 'stable-id', du: (row, col, callback) => callback({ Rd: state(letters(col) + (row + 1)).style }),
            LHb: (row, callback) => callback(null), lDa: (row, callback) => callback(null), dza: () => null, hkh: () => null, PD: {},
            FD: () => false, TJ: () => false, Jld() {}, EUc() {}, JG: [], H3: () => 1000, mW: () => 10, f5b: () => ({}), Fi: () => ({ Vy() {} }),
            Fh: [], Xo: [], Ug: [], TF: [], NQ: [], vC: emptyRanges, FI: emptyRanges,
            Qb: { L5a: () => null }, eN: {} },
        GetRange: address => new Cell(address), GetRangeByNumber: (row, col) => new Cell(letters(col) + (row + 1)),
        GetCols: column => new Cell(column + '1:' + column + '1048576') };
    globalThis.Api = { GetSheets: () => [sheet], GetSheet: name => name === 'Data' ? sheet : null, GetActiveSheet: () => sheet,
        zc: { Qf: () => ({ CVg: () => ({ yDa: null }), fUa: (column, row) => ({
            lk: () => state(letters(column) + (row + 1)).content?.value.type,
            ppb: () => true,
        }) }) }, fk: { Dh: { Qcb() {} } },
        asc_getPageOptions: () => ({ asc_getPageSetup: () => ({}), asc_getPageMargins: () => ({}),
            asc_getPrintTitlesHeight: () => '', asc_getPrintTitlesWidth: () => '' }),
        Rp: () => true, R0b() {}, hUc() {}, fUc: callback => callback(),
        cj: { ija: (...args) => args, ryb: () => false, lock: (locks, callback) => { if (afterLock) { const edit = afterLock; afterLock = null; edit(); } callback(!deny); } } };
    globalThis.Asc = { scope: {}, Range: class {}, dCa: { Ulb: 1 },
        aH: { Ta: 0, hl: 1, Z9a: 2, uab: 3, Qa: 4 }, c_oAscPatternType: { None: 0, Solid: 1 } };
    globalThis.window = globalThis;
    window.location = { origin: 'https://unit.invalid' };
    window.AscCommon = { eP: { String: 1, Number: 2, uha: 3 }, RPa: { xIa: 1, J$: 2 } };
    window.AscCommonExcel = { $ud: { Range: 1 }, IVa: function (formula, value) { this.Ll = formula; this.value = value; }, ora: function () {},
        rPe: function () {}, qPe: function () {}, f2b: { oca: 15 } };
    for (const name of ['s0', 'an', 'vb', 'lOc', 'ekd', 'rsb', 'FV', 'hp', 'Sh', 'jf', 'TT', 'qq', 'Srb', 'Y2b']) window.AscCommonExcel[name] = function () {};
    window.document = { querySelectorAll: () => [{ src: '/sdkjs-plugins/docsys-ai/', contentWindow: { postMessage: value => reply(value) } }] };
    eval(source);
    const command = request => new Promise(resolve => {
        reply = resolve; Asc.scope.request = encodeURIComponent(JSON.stringify(request));
        window.docsysAI.spreadsheetCommand();
    });
    const equal = (a, b, detail) => { if (JSON.stringify(a) !== JSON.stringify(b)) throw Error('Mismatch: ' + JSON.stringify([a, b]) + (detail ? ' ' + JSON.stringify(detail) : '')); };
    const read = async (range = 'A1:B2') => {
        const reply = await command({ action: 'read', range });
        if (reply.error) throw Error(reply.error);
        return reply.result;
    };
    const edit = async (op, fields = {}) => {
        const before = await read(fields.range || fields.cell || 'A1:B2');
        return command({ action: 'exec', ops: [{ op, sheetId: 'stable-id', range: 'A1:B2', expected: before.rangeExpected, ...fields }] });
    };
    const written = await edit('set_range_values', { values: [['=literal', 12], [false, null]] });
    equal(written.result.complete, true, written);
    equal((await read()).cells.map(c => c.value), ['=literal', 12, false, '']);
    const formatted = await edit('set_range_format', { bold: true });
    equal(formatted.result.complete, true, formatted);
    const wrapped = await edit('set_range_format', { wrapText: true, verticalAlignment: 'top' });
    equal(wrapped.result.complete, true, wrapped);
    equal((await read()).cells.every(c => c.format.wrapText && c.format.verticalAlignment === 'top'), true);
    equal((await edit('set_range_format', { wrapText: 'yes' })).result.results[0].code, 'INVALID_FORMAT');
    equal((await edit('set_range_format', { verticalAlignment: 'middle' })).result.results[0].code, 'INVALID_VERTICAL_ALIGNMENT');
    equal((await edit('set_range_format', { borders: { top: { style: 'bogus' } } })).result.results[0].code, 'INVALID_BORDERS');
    const cleared = await edit('clear_range');
    equal(cleared.result.complete, true, cleared);
    equal((await read()).cells.map(c => [c.value, c.format.bold]), [['', true], ['', true], ['', true], ['', true]]);
    const one = await read('A1');
    equal((await command({ action: 'exec', ops: [{ op: 'clear_cell', sheetId: 'stable-id', cell: 'A1', expected: one.cells[0].expected }] })).result.complete, true);
    equal((await edit('set_range_values', { values: [[1]] })).result.results[0].code, 'INVALID_VALUES');
    const conflict = (await edit('clear_range', { expected:'stale' })).result;
    equal(conflict.results[0].code,'CONFLICT'); equal(conflict.results[0].sheetId,'stable-id');
    const invalidThenValid = await command({action:'exec',ops:[{op:'clear_cell',sheet:'Data',cell:'A1',expected:'stale'},{op:'clear_cell',sheet:'Missing',cell:'A1',expected:'stale'}]});
    equal(invalidThenValid.result.results[1].status,'skipped'); equal(invalidThenValid.result.results[1].sheetId,undefined);
    merged = 'B2';
    const mergedBefore = await read();
    equal((await edit('set_range_values', { values: [[1, 2], [3, 4]] })).result.results[0].code, 'UNSUPPORTED_CELL');
    equal((await read()).cells, mergedBefore.cells);
    merged = undefined;
    const unmergedBefore = await read();
    failAt = 'B2';
    equal((await edit('set_range_values', { values: [[1, 2], [3, 4]] })).result.results[0].code, 'INJECTED_WRITE_FAILURE');
    equal((await read()).cells, unmergedBefore.cells);
    deny = true;
    equal((await edit('clear_range')).error, 'CONFLICT_OR_BUSY');
    equal((await read()).cells, unmergedBefore.cells);
    deny = false;
    afterLock = () => { state('B2').style = { ...state('B2').style, bold: false }; };
    equal((await edit('clear_range')).result.results[0].code, 'CONFLICT');
    equal((await read()).cells[3].format.bold, false);
    const large = await read('A1:A1001');
    equal(large.truncated, true); equal(large.rangeExpected, undefined);
    equal((await edit('clear_range', { range: 'A1:A1001', expected: 'stale' })).result.results[0].code, 'RANGE_TOO_LARGE');
    const thousand = await edit('set_range_values', { range: 'J1:J1000', values: Array.from({ length: 1000 }, (_, i) => [i]) });
    equal(thousand.result.complete, true, thousand);
    equal((await read('J1000')).cells[0].value, 999);
    return { passed: true, mode: 'sdk-double-no-service', checks: ['typed matrix', 'clear preserves style', 'clear_cell', 'matrix validation', 'stale expected', 'merged preflight', 'mid-operation rollback', 'lock refusal', 'expected recheck after lock', 'truncated read', '1000-cell limit'] };
}
if (process.argv[2] === '--unit') {
    const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
    const context = vm.createContext({ source, TextEncoder, setTimeout, crypto: webcrypto });
    console.log(JSON.stringify(await vm.runInContext('(' + unit.toString() + ')(source)', context)));
    process.exit(0);
}

// Uses a fresh fixture, an independent Chromium and browser-only plugin routes.
const instance = process.argv[2];
const runtime = process.argv[3];
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
const endpoint = new URL(info.base_url);
assert.equal(endpoint.hostname, '127.0.0.1');
assert.notEqual(endpoint.port, '8100');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-' + endpoint.port + '-'));
let repositoryId = 1;
try { repositoryId = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8')).repositoryId; } catch (error) { if (error.code !== 'ENOENT') throw error; }
// Run serially on an existing isolated instance; never starts or deploys a server.
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext();
const base = info.base_url;
const root = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
async function api(route, form) {
    const reply = await context.request.post(base + route, { form });
    const body = await reply.json();
    assert.equal(body.status, 'ok', route + ': ' + body.msgInfo);
    return body.data;
}
try {
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const name = 'spreadsheet-plugin-' + Date.now() + '.xlsx';
    let fixture = spawnSync('python3', ['-c', `
import io,sys,zipfile
b=io.BytesIO()
with zipfile.ZipFile(b,'w',zipfile.ZIP_DEFLATED) as z:
 z.writestr('[Content_Types].xml','<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>')
 z.writestr('_rels/.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
 z.writestr('xl/workbook.xml','<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>')
 z.writestr('xl/_rels/workbook.xml.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>')
 z.writestr('xl/worksheets/sheet1.xml','<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:C2"/><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Initial</t></is></c><c r="B1"><v>42</v></c><c r="C1" t="b"><v>1</v></c></row><row r="2"><c r="A2"><f>B1+1</f><v>43</v></c></row></sheetData></worksheet>')
sys.stdout.buffer.write(b.getvalue())
`]);
    assert.equal(fixture.status, 0);
    const uploaded = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(repositoryId), path: '', name, type: '1', size: String(fixture.stdout.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: fixture.stdout } } });
    assert.equal((await uploaded.json()).status, 'ok');
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: repositoryId, path: '', name });
    const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: ticket.ticket });
    let config = { documentType: 'cell', type: 'desktop', document: { fileType: 'xlsx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } }, editorConfig: { mode: 'edit', lang: 'en', user: { id: String(link.userId), name: link.realName }, callbackUrl: new URL(link.saveFileLink, base + '/').href, coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [root + 'config.json'], autostart: [guid] } } };
    await context.route(root + 'config.json', async route => route.fulfill({ contentType: 'application/json', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/config.json', import.meta.url), 'utf8') }));
    await context.route(root + 'index.html*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="spreadsheet.js"></script><script>Asc.plugin.init=function(){window.ready=true;};window.addEventListener("message",function(e){if(e.source===parent && e.origin===location.origin && e.data.type==="docsys-ai-result")window.reply=e.data;});</script>' }));
    await context.route(root + 'spreadsheet.js*', async route => route.fulfill({ contentType: 'text/javascript', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8') }));
    let page = await context.newPage();
    page.on('pageerror', error => console.error(error.message));
    await context.route('**/spreadsheet-test.html', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html><head><meta charset="utf-8"></head><body style="height:100vh;margin:0"><div id="editor" style="height:100%"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(base + '/spreadsheet-test.html');
    await page.waitForFunction(() => window.ready, null, { timeout: 45000 });
    let editor = page.frames().find(f => f.url().includes('/spreadsheeteditor/main/index.html'));
    await editor.waitForFunction(() => window.g_asc_plugins?.api?.GetActiveSheet, null, { timeout: 45000 });
    {
        let plugin;
        for (let i = 0; i < 150; i++) {
            plugin = page.frames().find(f => f.url().startsWith(root));
            if (plugin) break;
            await page.waitForTimeout(100);
        }
        if (!plugin) console.log(await editor.evaluate(() => ({ paths: [...document.querySelectorAll('iframe')].map(f => new URL(f.src).pathname), plugins: window.Asc.editor.aL && Object.keys(window.Asc.editor.aL), body: document.body.innerText.slice(-1500) })));
        assert.ok(plugin, 'Plugin frame missing');
        await plugin.waitForFunction(() => window.ready && window.docsysAI?.spreadsheetCommand);
        async function command(request) {
            return plugin.evaluate(async request => {
                window.reply = null;
                Asc.scope.request = encodeURIComponent(JSON.stringify(request));
                Asc.scope.requestId = 'test:' + Math.random();
                Asc.plugin.info.interface = true;
                let acknowledged = false;
                Asc.plugin.callCommand(window.docsysAI.spreadsheetCommand, false, false, function () { acknowledged = true; });
                const deadline = Date.now() + 15000;
                while ((!window.reply || !acknowledged) && Date.now() < deadline) await new Promise(resolve => setTimeout(resolve, 20));
                if (!window.reply || !acknowledged) throw Error('COMMAND_TIMEOUT:' + request.action + ':response=' + !!window.reply + ':ack=' + acknowledged);
                return window.reply;
            }, request);
        }
        const result = await command({ action: 'read', range: 'A1:C2' });
        assert.ok(result.result, JSON.stringify(result));
        const read = async (range = 'A1:C2') => {
            const reply = await command({ action: 'read', sheet: 'Data', range });
            assert.ok(reply.result, JSON.stringify(reply));
            return reply.result;
        };
        const get = async cell => (await read(cell)).cells[0];
        const exec = async (cell, op, extra) => {
            const current = await get(cell);
            const reply = await command({ action: 'exec', ops: [{ op, sheet: 'Data', cell, expected: current.expected, ...extra }] });
            assert.equal(reply.result?.complete, true, JSON.stringify(reply));
        };
        const initial = await read('A1:C2');
        const sheetId = initial.sheet.id;
        async function edit(op, range, fields = {}, expectError) {
            const before = await read(range);
            const reply = await command({ action: 'exec', ops: [{ op, sheetId,
                ...(op === 'clear_cell' ? { cell: range, expected: before.cells[0].expected } : { range, expected: before.rangeExpected }), ...fields }] });
            if (expectError) {
                assert.equal(reply.result?.results[0].code || reply.error, expectError);
                assert.deepEqual((await read(range)).cells, before.cells);
            } else {
                assert.equal(reply.result?.complete, true, JSON.stringify(reply));
            }
            return reply;
        }
        assert.match(initial.rangeExpected, /^xlsx-v1:[a-f0-9]{64}$/);
        const large = await read('A1:A1001');
        assert.equal(large.truncated, true);
        assert.equal(large.rangeExpected, undefined);
        await edit('set_range_values', 'A1:C2', { values: [['=literal 中文', 12, false], [null, '', 0]] });
        let current = await read('A1:C2');
        assert.deepEqual(current.cells.map(c => c.value), ['=literal 中文', 12, false, '', '', 0]);
        assert.ok(current.cells.every(c => c.formula === null));
        await edit('set_range_format', 'A1:C2', { bold: true, fill: '#ABCDEF', numberFormat: '0.00' });
        current = await read('A1:C2');
        assert.ok(current.cells.every(c => c.format.bold && c.format.fill === '#ABCDEF'));
        await edit('clear_cell', 'A1');
        assert.equal((await get('A1')).value, '');
        assert.equal((await get('A1')).format.bold, true);
        await edit('clear_range', 'A1:C2');
        current = await read('A1:C2');
        assert.ok(current.cells.every(c => c.value === '' && c.format.bold));
        await edit('set_range_values', 'A1:C2', { values: [[1, 2]] }, 'INVALID_VALUES');
        await edit('set_range_format', 'A1:C2', {}, 'FORMAT_REQUIRED');
        await edit('set_range_format', 'A1:C2', { fill: 'red' }, 'INVALID_COLOR');
        await edit('clear_range', 'A1:C2', { expected: initial.rangeExpected }, 'CONFLICT');
        const tooLarge = await command({ action: 'exec', ops: [{ op: 'clear_range', sheetId, range: 'A1:A1001', expected: 'stale' }] });
        assert.equal(tooLarge.result?.results[0].code || tooLarge.error, 'RANGE_TOO_LARGE');
        const thousand = await edit('set_range_values', 'J1:J1000', { values: Array.from({ length: 1000 }, (_, i) => [i]) });
        assert.equal((await get('J1000')).value, 999);
        // A later unsupported merged cell must prevent any earlier writes in the range.
        await editor.evaluate(() => window.g_asc_plugins.api.GetSheet('Data').GetRange('B5:C5').Merge(false));
        await edit('clear_range', 'A5:C5', {}, 'UNSUPPORTED_CELL');
        await editor.evaluate(() => window.g_asc_plugins.api.GetSheet('Data').GetRange('B5:C5').UnMerge());
        const persisted = await edit('set_range_values', 'D8:F9', { values: [['保存中文', 3, true], [null, '=literal', 0]] });
        const saved = await read('D8:F9');
        assert.equal(await editor.evaluate(() => AscCommon.History.M_d), 0);
        await editor.locator('#ws-canvas').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(1500);
        await page.close();
        await new Promise(resolve => setTimeout(resolve, 26000));
        const newTicket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: repositoryId, path: '', name });
        const newLink = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: newTicket.ticket });
        config.document.key = String(newLink.key);
        config.document.url = new URL(newLink.fileLink, base + '/').href;
        config.editorConfig.callbackUrl = new URL(newLink.saveFileLink, base + '/').href;
        config.editorConfig.user = { id: String(newLink.userId), name: newLink.realName };
        page = await context.newPage();
        await page.goto(base + '/spreadsheet-test.html');
        await page.waitForFunction(() => window.ready, null, { timeout: 45000 });
        for (let i = 0; i < 150; i++) {
            plugin = page.frames().find(f => f.url().startsWith(root));
            if (plugin && await plugin.evaluate(() => window.ready && !!window.docsysAI?.spreadsheetCommand).catch(() => false)) break;
            await page.waitForTimeout(100);
        }
        const reopened = await read('D8:F9');
        assert.deepEqual(reopened.cells.map(({ expected, ...cell }) => cell), saved.cells.map(({ expected, ...cell }) => cell));
        console.log(JSON.stringify({ passed: true, mode: 'pinned-sdk-single-editor',
            checks: ['typed matrix and null clearing', 'clear preserves format', 'range format', 'stale expected', 'invalid matrix and format', '1000-cell boundary', 'merged range preflight', 'saved content after close/reopen'],
            sheetStableAfterReopen: reopened.sheet.id === saved.sheet.id,
            notCovered: ['independent human editor broadcast and lock rejection', 'repository snapshot verification', 'shared Java schema'] }));
    }
} finally {
    await context.close();
    await browser.close();
}
