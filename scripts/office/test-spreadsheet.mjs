import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';

// Uses a fresh fixture, an independent Chromium and browser-only plugin routes.
const instance = process.argv[2];
const runtime = process.argv[3];
const probe = process.argv.includes('--probe');
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
assert.equal(info.base_url, 'http://127.0.0.1:8102/DocSystem');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-8102-'));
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
    if (process.env.SPREADSHEET_POI_FIXTURE) {
        const poi = spawnSync(path.join(info.java_home, 'bin/javac'), ['-encoding', 'UTF-8', '-cp', path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*'), '-d', path.join(instance, 'private'), new URL('../acceptance/OfficeSheetsSlidesProbe.java', import.meta.url).pathname], { encoding: 'utf8' });
        assert.equal(poi.status, 0, poi.stderr);
        const created = spawnSync(path.join(info.java_home, 'bin/java'), ['-cp', path.join(instance, 'private') + ':' + path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*'), 'OfficeSheetsSlidesProbe', 'create', path.join(instance, 'private')], { encoding: 'utf8' });
        assert.equal(created.status, 0, created.stderr);
        fixture = { stdout: await fs.readFile(path.join(instance, 'private/fixture.xlsx')) };
    }
    const uploaded = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name, type: '1', size: String(fixture.stdout.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: fixture.stdout } } });
    assert.equal((await uploaded.json()).status, 'ok');
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: 1, path: '', name });
    const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: 1, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: ticket.ticket });
    const config = { documentType: 'cell', type: 'desktop', document: { fileType: 'xlsx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } }, editorConfig: { mode: 'edit', lang: 'en', user: { id: String(link.userId), name: link.realName }, callbackUrl: new URL(link.saveFileLink, base + '/').href, coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [root + 'config.json'], autostart: [guid] } } };
    await context.route(root + 'config.json', async route => route.fulfill({ contentType: 'application/json', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/config.json', import.meta.url), 'utf8') }));
    await context.route(root + 'index.html*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="spreadsheet.js"></script><script>Asc.plugin.init=function(){window.ready=true;};window.addEventListener("message",function(e){if(e.source===parent && e.origin===location.origin && e.data.type==="docsys-ai-result")window.reply=e.data;});</script>' }));
    await context.route(root + 'spreadsheet.js*', async route => route.fulfill({ contentType: 'text/javascript', body: probe ? 'window.docsysAI={};' : await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8') }));
    let page = await context.newPage();
    page.on('pageerror', error => console.error(error.message));
    await context.route('**/spreadsheet-test.html', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html><head><meta charset="utf-8"></head><body style="height:100vh;margin:0"><div id="editor" style="height:100%"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(base + '/spreadsheet-test.html');
    await page.waitForFunction(() => window.ready, null, { timeout: 45000 });
    let editor = page.frames().find(f => f.url().includes('/spreadsheeteditor/main/index.html'));
    await editor.waitForFunction(() => window.g_asc_plugins?.api?.GetActiveSheet, null, { timeout: 45000 });
    if (probe) {
        console.log(JSON.stringify(await editor.evaluate(() => {
            var api = window.g_asc_plugins.api, r = api.GetActiveSheet().GetRange('A1'), raw = r.Zh;
            var c = raw.CR(), style = raw.Owd();
            return { sheet: { id: raw.Hb.Cd(), name: api.GetActiveSheet().GetName() }, content: c, style, font: raw.zM(), align: raw.JHa(), format: raw.eha(), types: AscCommon.c_oAscCellValueType, locks: { keys: Object.keys(api.cj), create: String(api.cj.ija), lock: String(api.cj.lock) }, history: { transaction: AscCommon.History, start: String(api.R0b), end: String(api.sgc) } };
        }), (key, value) => key === 'history' ? { start: value.start, end: value.end } : value, 2));
    } else {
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
        const parserProbe = await editor.evaluate(() => {
            const sdk = window.AscCommonExcel, cell = window.g_asc_plugins.api.GetSheet('Data').GetRange('A1').Zh;
            return ['=SUM(', '= sum( 1 , 2 )', '=sum(1,2)', '= 1 + 2 ', '="a b"&"C"', '=SUM(1+1', '=1/0'].map(input => {
                const formula = new sdk.NDa(input.slice(1), new sdk.JGb(cell.Hb, cell.Gb.ya, cell.Gb.za), cell.Hb);
                const result = new sdk.I3b();
                const parsed = formula.parse(false, false, result);
                return { input, parsed, error: result.error ?? null, canonical: parsed ? formula.OQ() : null };
            });
        });
        console.log(JSON.stringify({ formulaParserProbe: parserProbe }));
        await exec('A1', 'set_cell_formula', { formula: '=1+1' });
        const beforeInvalid = await get('A1');
        const invalidExisting = await command({ action: 'exec', ops: [{ op: 'set_cell_formula', sheet: 'Data', cell: 'A1', formula: '=SUM(', expected: beforeInvalid.expected }] });
        const afterInvalid = await get('A1');
        console.log(JSON.stringify({ existingFormulaRegression: { requested: '=SUM(', before: beforeInvalid.formula, after: afterInvalid.formula, applied: invalidExisting.result?.applied, complete: invalidExisting.result?.complete, results: invalidExisting.result?.results, unchanged: beforeInvalid.expected === afterInvalid.expected } }));
        assert.equal(invalidExisting.result?.complete, false, 'Invalid formula must not succeed because the old formula survived');
        assert.equal(invalidExisting.result.applied, 0);
        assert.equal(invalidExisting.result.results[0].code, 'INVALID_FORMULA');
        assert.deepEqual(afterInvalid, beforeInvalid);
        for (const [input, canonical, value] of [
            ['= sum( 1 , 2 )', '=SUM(1,2)', 3],
            ['=sum(1,2)', '=SUM(1,2)', 3],
            ['= 1 + 2 ', '=1+2', 3],
            ['= "a b" & "C"', '="a b"&"C"', 'a bC'],
            ['=1/0', '=1/0', '#DIV/0!']
        ]) {
            await exec('A1', 'set_cell_formula', { formula: input });
            const current = await get('A1');
            assert.equal(current.formula, canonical);
            assert.equal(current.value, value);
            assert.deepEqual(current.format, beforeInvalid.format);
        }
        await exec('G1', 'set_cell_value', { value: 4 });
        await exec('G2', 'set_cell_value', { value: 6 });
        await exec('H1', 'set_cell_formula', { formula: '=A1*10' });
        await exec('A1', 'set_cell_formula', { formula: '= sum( g1 , g2 )' });
        assert.equal((await get('A1')).formula, '=SUM(G1,G2)');
        assert.equal((await get('A1')).value, 10);
        assert.equal((await get('H1')).value, 100);
        await exec('G1', 'set_cell_value', { value: 5 });
        assert.equal((await get('A1')).value, 11);
        assert.equal((await get('H1')).value, 110);
        const beforeLinkedFailure = await get('A1');
        const linkedFailure = await command({ action: 'exec', ops: [{ op: 'set_cell_formula', sheet: 'Data', cell: 'A1', formula: '=SUM(', expected: beforeLinkedFailure.expected }] });
        assert.equal(linkedFailure.result?.results[0].code, 'INVALID_FORMULA');
        assert.equal(linkedFailure.result.applied, 0);
        assert.deepEqual(await get('A1'), beforeLinkedFailure);
        assert.equal((await get('H1')).value, 110);
        console.log(JSON.stringify({ formulaRegressionPassed: true, checks: ['reject invalid replacement of existing formula', 'SDK canonical spaces and lowercase', 'preserve string literal spaces and case', 'valid calculation error accepted', 'preserve direct style', 'dependency recalculation'] }));
        assert.equal(result.result.sheets[0].name, 'Data');
        if (!process.env.SPREADSHEET_POI_FIXTURE) {
            assert.equal(result.result.cells.find(c => c.address === 'B1').value, 42);
            assert.equal(result.result.cells.find(c => c.address === 'C1').value, true);
            assert.equal(result.result.cells.find(c => c.address === 'A2').formula, '=B1+1');
        }
        assert.equal((await read('A1:Z100')).cells.length, 1000);
        assert.equal((await read('A1:Z100')).truncated, true);
        for (const value of ['=1+2', '00123', 'TRUE', '2026-11-11', "'quoted", '中文\\路径', '', 123.5, false, true]) {
            await exec('D1', 'set_cell_value', { value });
            const current = await get('D1');
            assert.equal(current.value, value);
            assert.equal(current.formula, null);
        }
        await exec('D1', 'set_cell_format', { bold: true, italic: true, font: 'Arial', size: 20, color: '#123456', fill: '#ABCDEF', numberFormat: '@', alignment: 'center' });
        const formatted = await get('D1');
        assert.deepEqual(Object.fromEntries(['bold', 'italic', 'font', 'size', 'color', 'fill', 'numberFormat', 'alignment'].map(key => [key, formatted.format[key]])), { bold: true, italic: true, font: 'Arial', size: 20, color: '#123456', fill: '#ABCDEF', numberFormat: '@', alignment: 'center' });
        await exec('D1', 'set_cell_formula', { formula: '=B1+2' });
        const formula = await get('D1');
        assert.equal(formula.formula, '=B1+2');
        assert.deepEqual(formula.format, formatted.format);
        const a = await get('E1'), b = await get('E2');
        const beforeBadFormula = await get('D1');
        const partial = await command({ action: 'exec', ops: [
            { op: 'set_cell_value', sheet: 'Data', cell: 'E1', value: 7, expected: a.expected },
            { op: 'set_cell_value', sheet: 'Data', cell: 'E2', value: 8, expected: 'stale' },
            { op: 'set_cell_value', sheet: 'Data', cell: 'E3', value: 9, expected: b.expected }
        ] });
        assert.equal(partial.result.applied, 1);
        assert.deepEqual(partial.result.results.map(r => r.status), ['applied', 'failed', 'skipped']);
        assert.equal(partial.result.results[1].code, 'CONFLICT');
        assert.equal((await get('E2')).value, '');
        const badFormula = await command({ action: 'exec', ops: [{ op: 'set_cell_formula', sheet: 'Data', cell: 'D1', formula: '=SUM(', expected: (await get('D1')).expected }] });
        assert.equal(badFormula.result?.complete, false);
        assert.deepEqual(await get('D1'), beforeBadFormula);
        assert.deepEqual((await command({ action: 'image_sources' })).result, { images: [] });
        await exec('D4', 'set_cell_value', { value: 'Literal =123 中文' });
        const stringType = await editor.evaluate(() => AscCommon.eP.String);
        const content = { array: null, formula: null, value: {
            type: 'ora', fields: { Hd: null, text: 'Literal =123 中文', type: stringType, vn: null }
        } };
        const input = JSON.stringify(['cell', null, 'state', content, null, null, null]);
        assert.equal((await get('D4')).expected, 'xlsx-v1:' + createHash('sha256').update(input).digest('hex'));
        const priorSheet = (await read()).sheet;
        assert.equal(await editor.evaluate(() => AscCommon.History.M_d), 0, 'SDK transaction closed');
        await editor.locator('#ws-canvas').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(1500);
        await page.close();
        await new Promise(resolve => setTimeout(resolve, 26000));
        const newTicket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: 1, path: '', name });
        const newLink = await api('/Bussiness/getDocOfficeLink.do', { reposId: 1, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: newTicket.ticket });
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
        assert.equal((await get('D4')).value, 'Literal =123 中文');
        const reopenedSheet = (await read()).sheet;
        console.log(JSON.stringify({ passed: true, expectedLength: (await get('D4')).expected.length, sheetStableAfterClose: reopenedSheet.id === priorSheet.id, checks: ['typed values and literal strings', 'bounded read', 'all format fields', 'formula in text-formatted cell', 'stop-on-first-failure receipts', 'invalid formula rollback', 'SHA-256 matches node crypto', 'saved content after editor close/reopen'] }));
    }
} finally {
    await context.close();
    await browser.close();
}
