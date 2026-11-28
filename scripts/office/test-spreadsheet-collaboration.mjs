import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { fileURLToPath, pathToFileURL } from 'node:url';

// Disposable workbook, two independent editors, route-local XLSX adapter only.
// Never deploys, changes accounts, or restarts the running server.
const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-collaboration.mjs OUTPUT');
const root = fileURLToPath(new URL('../../', import.meta.url));
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'xlsx-collaboration-'));
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-xlsx-collaboration-' + Date.now() + '.xlsx' };
const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
const bridge = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const report = { target, evidence, scope: 'REAL_TWO_EDITOR_LOCAL_ADAPTER_NO_MODEL', sourceSha256: createHash('sha256').update(source).digest('hex'), checks: [], passed: false };
function check(name) { report.checks.push(name); console.log('PASS', name); }
function run(executable, args) {
    const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 60000 });
    assert.equal(result.status, 0, result.stderr); return result.stdout.trim();
}
const fixture = path.join(evidence, 'source.xlsx');
{
    const javaHome = run('/usr/libexec/java_home', ['-v', '1.8']);
    const classes = path.join(evidence, 'classes'); await fs.mkdir(classes);
    const classpath = path.join(root, 'WebRoot/WEB-INF/lib/*');
    run(path.join(javaHome, 'bin/javac'), ['-encoding', 'UTF-8', '-cp', classpath, '-d', classes, path.join(root, 'scripts/acceptance/OfficeJourneyFixture.java')]);
    run(path.join(javaHome, 'bin/java'), ['-Djava.awt.headless=true', '-cp', classes + path.delimiter + classpath, 'OfficeJourneyFixture', 'xlsx', fixture]);
}
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
async function api(route, form) {
    const response = await context.request.post(base + route, { form });
    const body = await response.json();
    assert.ok(body.status === 'ok' || body.success === true, route + ':' + JSON.stringify(body.error || body));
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
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'XLSX collaboration test', guid, variations: [{ description: 'XLSX collaboration test', url: 'index.html', icons: [], EditorsSupport: ['cell'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script><script src="spreadsheet.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'cell', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'xlsx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: ai ? 'AI collaboration test' : 'Human collaboration test' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/xlsx-collaboration-test.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/xlsx-collaboration-test.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 });
    let plugin;
    for (let i = 0; i < 150; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) break;
        await page.waitForTimeout(100);
    }
    assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready));
    const editor = page.frames().find(frame => frame.url().includes('/spreadsheeteditor/main/index.html'));
    const compile = await plugin.evaluate(() => {
        const slash = String.fromCharCode(92);
        const serialized = '(' + window.docsysAI.spreadsheetCommand.toString().split(slash).join(slash + slash) + ')();';
        try { new Function(serialized); return { ok: true }; }
        catch (error) { return { ok: false, error: error.message, source: serialized }; }
    });
    if (!compile.ok) {
        await fs.writeFile(path.join(evidence, 'invalid-serialized-command.js'), compile.source);
        throw Error('SDK command compilation failed: ' + compile.error);
    }
    const command = async request => {
        const event = { actor: ai ? 'ai' : 'human', request };
        (report.trace ||= []).push(event);
        try {
            event.result = await plugin.evaluate(request => new Promise((resolve, reject) => {
                const timer = setTimeout(() => reject(Error('TEST_COMMAND_TIMEOUT:' + request.action)), 30000);
                window.docsysAI.command({ ...request, documentType: 'cell' }).then(
                    value => { clearTimeout(timer); resolve(value); }, error => { clearTimeout(timer); reject(error); });
            }), request);
            return event.result;
        } catch (error) {
            event.error = error.message;
            throw error;
        }
    };
    const read = (sheet = '明细', range = 'A1:G12') => command({ action: 'read', sheet, range });
    return { page, plugin, editor, command, read, key: String(link.key) };
}
async function flush(session, waitForRangeLocks = true) {
    await session.editor.waitForFunction(() => {
        const api = window.Asc.editor;
        // Native autosave may wait for the peer's save lock; use the product flush protocol.
        api.asc_Save(true);
        const transport = api.pl.lm;
        return transport.Nfb() === window.AscCommon.y8b.K8a && api.P8 === true
            && !api.asc_isDocumentModified() && !window.AscCommon.History.L1()
            && transport.aBa === null && transport.s_b === null;
    }, undefined, { timeout: 30000, polling: 100 });
    if (waitForRangeLocks) await session.editor.waitForFunction(() => window.Asc.editor.cj.Rod.length === 0, undefined, { timeout: 10000 });
}
async function snapshot(label) {
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.xlsx'), bytes);
    delete receipt.snapshotBase64;
    await fs.writeFile(path.join(evidence, label + '-receipt.json'), JSON.stringify(receipt, null, 2));
    return receipt;
}
function verifySnapshot(label, changed) {
    const code = [
        'import sys',
        'sys.path.insert(0, sys.argv[1])',
        'from office_journey_checks import inspect_xlsx',
        'before, after = map(inspect_xlsx, sys.argv[2:4])',
        'assert list(before) == list(after), (list(before), list(after))',
        'if sys.argv[4] == "yes":',
        '    for address in ("D3", "D4"):',
        '        cell = before["明细"]["cells"][address]',
        '        assert cell["type"] == "text"',
        '        cell["value"] = "待复核"',
        'for name in before:',
        '    assert before[name] == after[name], (name, [k for k in before[name] if before[name][k] != after[name][k]])'
    ].join('\n');
    run('python3', ['-B', '-c', code, path.join(root, 'scripts/acceptance'), fixture,
        path.join(evidence, label + '.xlsx'), changed ? 'yes' : 'no']);
}
async function synced(session, predicate, sheet, range) {
    for (let i = 0; i < 150; i++) {
        const state = await session.read(sheet, range);
        if (predicate(state)) return state;
        await session.page.waitForTimeout(100);
    }
    throw Error('Peer did not converge');
}
const detail = '明细', history = '备注', status = '待复核';
async function cellOp(session, sheet, cell, value) {
    const observed = await session.read(sheet, cell);
    return { op: 'set_cell_value', sheet, sheetId: observed.sheet.id, cell, value, expected: observed.cells[0].expected };
}
const value = (document, address) => document.cells.find(cell => cell.address === address)?.value;
const values = document => document.cells.map(({ expected, ...cell }) => cell);
const screenshots = async (session, name) => session.page.screenshot({ path: path.join(evidence, name + '.png') });
async function upload(file) {
    const buffer = await fs.readFile(file);
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: {
        reposId: '1', path: '', name: target.name, type: '1', size: String(buffer.length),
        uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer }
    } })).json();
    assert.equal(uploaded.status, 'ok');
}
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    await upload(fixture);
    const human = await open(false), ai = await open(true);
    const initial = await ai.read(detail), old = await ai.read(history, 'A1:G12'), summary = await ai.read('汇总','A1:B3');
    await human.command({ action:'view', sheet: detail, range: 'D3:D4' });
    const selected = await human.command({ action:'selection' });
    report.selection = selected;
    assert.match(selected.preview, /D3：已取消/);
    assert.match(selected.preview, /D4：已确认/);
    assert.deepEqual(selected.anchor.ranges, ['D3:D4']);
    assert.equal(selected.anchor.sheetName, detail);
    assert.match(selected.anchor.proof, /^xlsx-anchor-v1:/);
    await screenshots(human, 'human-selection');
    await human.command({action:'view', sheet:history, range:'A3'});
    assert.deepEqual((await human.command({action:'selection'})).anchor.ranges,['A3']);
    await ai.command({action:'view', sheet:history, range:'A1'});
    const beforeLocate = await ai.editor.evaluate(() => [AscCommon.History.Na, AscCommon.History.Rl.length]);
    assert.deepEqual(await ai.command({action:'locate', anchor:selected.anchor}), {located:true});
    const located = await ai.command({action:'selection'});
    assert.equal(located.anchor.sheetName, detail);
    assert.deepEqual(located.anchor.ranges,['D3:D4']);
    assert.notEqual(located.anchor.sheetInstance, selected.anchor.sheetInstance);
    assert.deepEqual(await ai.editor.evaluate(() => [AscCommon.History.Na, AscCommon.History.Rl.length]), beforeLocate);
    await ai.command({action:'view', sheet:history, range:'A1'});
    check('human anchor switches independent AI editor to the exact sheet and range without history');

    const first = await cellOp(ai, detail, 'D3', status), second = await cellOp(ai, detail, 'D4', status);
    await assert.rejects(ai.command({action:'exec', targets:[], ops:[first]}), /INVALID_SCOPE/);
    await assert.rejects(ai.command({action:'exec', targets:[selected.anchor], ops:[first, await cellOp(ai, detail, 'D5', status)]}), /SCOPE_VIOLATION/);
    await assert.rejects(ai.command({action:'exec', targets:[selected.anchor], ops:[first, await cellOp(ai, history, 'D4', status)]}), /SCOPE_VIOLATION/);
    await assert.rejects(ai.command({action:'exec', targets:[selected.anchor], ops:[first, {...second, op:'set_cell_formula', formula:'=SEQUENCE(2)'}]}), /SCOPE_VIOLATION/);
    assert.deepEqual(values(await ai.read(detail)), values(initial));
    const write1 = await ai.command({action:'exec', targets:[selected.anchor, selected.anchor], ops:[first]});
    assert.ok(write1.complete, JSON.stringify(write1));
    assert.deepEqual(write1.changes.map(c => [c.group,c.anchor.sheetName,c.anchor.ranges,c.before,c.after]), [['工作表「明细」',detail,['D3'],'文本：已取消','文本：待复核']]);
    await flush(ai);
    await synced(human, doc => value(doc,'D3') === status, detail);
    const edit = await human.command({action:'exec',ops:[await cellOp(human,detail,'D4','凭证待补')]});
    await flush(human);
    await synced(ai, doc => value(doc,'D4') === '凭证待补', detail);
    // Even a fresh edit precondition cannot override the original selection binding.
    await assert.rejects(ai.command({action:'exec', targets:[selected.anchor], ops:[await cellOp(ai,detail,'D4',status)]}), /SCOPE_TARGET_EXPIRED/);
    await human.command({action:'exec',ops:[await cellOp(human,detail,'D4','已确认')]});
    await flush(human);
    await synced(ai,doc => value(doc,'D4') === '已确认', detail);
    const write2 = await ai.command({action:'exec', targets:[selected.anchor], ops:[second]});
    assert.ok(write2.complete, JSON.stringify(write2));
    assert.deepEqual(write2.changes.map(c => [c.anchor.ranges,c.before,c.after]), [[['D4'],'文本：已确认','文本：待复核']]);
    report.writes = [write1.changes, write2.changes];
    await flush(ai);
    const edited = await synced(human, doc => value(doc,'D4') === status, detail);
    assert.equal(await human.editor.evaluate(() => Asc.editor.GetActiveSheet().GetName()),history);
    const updated = values(initial).map(cell => ['D3','D4'].includes(cell.address) ? {...cell,value:status,text:status} : cell);
    assert.deepEqual(values(edited),updated);
    assert.deepEqual(values(await human.read(history,'A1:G12')),values(old));
    assert.deepEqual(values(await human.read('汇总','A1:B3')),values(summary));
    await assert.rejects(ai.command({action:'exec',targets:[write1.changes[0].anchor],ops:[await cellOp(ai,detail,'D3','不应写入')]}), /INVALID_SCOPE/);
    assert.deepEqual(await human.command({action:'locate',anchor:write1.changes[0].anchor}),{located:true});
    assert.deepEqual((await human.command({action:'selection'})).anchor.ranges,['D3']);
    assert.deepEqual(await human.command({action:'locate',anchor:write2.changes[0].anchor}),{located:true});
    assert.deepEqual((await human.command({action:'selection'})).anchor.ranges,['D4']);
    await screenshots(human,'located-change');
    check('separate AI writes reuse the same human anchor; intervening user value is rejected even with fresh expected');
    check('real change receipt locates in the human editor; unselected same-state cells, formulas, types and other sheets are unchanged');

    await human.editor.evaluate(() => {
        const api = Asc.editor, target = api.GetSheet('明细');
        api.zc.mch(['D3','D5','D3'].map(address => target.GetRange(address).Zh));
    });
    const multi = await human.command({action:'selection'});
    assert.deepEqual(multi.anchor.ranges,['D3','D5']);
    assert.equal(multi.preview.split('\n').length,2);
    await assert.rejects(ai.command({action:'exec',targets:[multi.anchor],ops:[{
        op:'set_range_values',sheetId:initial.sheet.id,range:'D3:D5',values:[[status],[status],[status]],expected:(await ai.read(detail,'D3:D5')).rangeExpected
    }]}),/SCOPE_VIOLATION/);
    assert.deepEqual(await human.command({action:'locate',anchor:multi.anchor}),{located:true});
    assert.deepEqual(await human.editor.evaluate(() => Asc.editor.GetActiveSheet().Hb.Fj.Lf.map(r => r.ya)),[2,4]);
    await screenshots(human,'disjoint-selection');
    // Excel forbids duplicate names, so create an ambiguous model only for the cross-editor resolver check.
    await ai.editor.evaluate(() => { const s=Asc.editor.GetSheet('备注').Hb; window.collabNameBefore=s.yA; s.yA='明细'; });
    try {
        await assert.rejects(ai.command({action:'locate',anchor:multi.anchor}),/ANCHOR_EXPIRED/);
        await assert.rejects(ai.command({action:'exec',targets:[multi.anchor],ops:[first]}),/SCOPE_TARGET_EXPIRED/);
    } finally { await ai.editor.evaluate(() => { Asc.editor.GetSheets().find(s=>s.Hb.yA==='明细' && s.GetIndex()===1).Hb.yA=window.collabNameBefore; }); }
    check('duplicate areas are normalized; disjoint selection retains the gap; duplicate sheet names are rejected');

    await snapshot('changed');
    verifySnapshot('changed', true);
    check('independent saved-file comparison preserves formulas, types, styles and other sheets');
    // Reopen an independently materialized copy of the saved XLSX.
    const originalName=target.name;
    await ai.page.close(); await human.page.close();
    const saved = await fs.readFile(path.join(evidence,'changed.xlsx'));
    target.name = 'disposable-xlsx-collaboration-reopen-' + Date.now() + '.xlsx';
    const uploadedSaved = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name, type: '1', size: String(saved.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer:saved } } })).json();
    assert.equal(uploadedSaved.status,'ok');
    const reopened = await open(false);
    assert.deepEqual(values(await reopened.read(detail)),updated);
    await assert.rejects(reopened.command({action:'locate',anchor:selected.anchor}),/ANCHOR_EXPIRED/);
    await assert.rejects(reopened.command({action:'exec',targets:[selected.anchor],ops:[await cellOp(reopened,detail,'D4','不应写入')]}),/SCOPE_TARGET_EXPIRED/);
    assert.deepEqual(await reopened.command({action:'locate',anchor:write2.changes[0].anchor}),{located:true});
    await screenshots(reopened,'reopened-change');
    report.reopened = target.name;
    target.name = originalName;
    check('saved copy reopens with changes; stale initial anchor expires; final change anchor resolves');
    report.passed = true;
} catch (error) { report.error = error.stack; process.exitCode = 1; console.error(error); }
finally {
    await fs.writeFile(path.join(evidence,'result.json'),JSON.stringify(report,null,2));
    await context.close(); await browser.close();
}
