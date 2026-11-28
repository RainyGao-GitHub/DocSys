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
const privateReplay = process.argv.includes('--private-replay');
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-delete-rows-live.mjs OUTPUT');
const root = fileURLToPath(new URL('../../', import.meta.url));
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'xlsx-delete-rows-'));
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-xlsx-delete-rows-' + Date.now() + '.xlsx' };
const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
const bridge = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const report = { target, evidence, scope: 'REAL_TWO_EDITOR_LOCAL_ADAPTER_NO_MODEL', sourceSha256: createHash('sha256').update(source).digest('hex'), checks: [], passed: false };
report.snapshotMode = privateReplay ? 'PRIVATE_CONVERTER_PATCH_THEN_NEW_DOCUMENT_REOPEN' : 'DEPLOYED_HTTP_SNAPSHOT';
function check(name) { report.checks.push(name); console.log('PASS', name); }
function run(executable, args) {
    const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 60000 });
    assert.equal(result.status, 0, result.stderr); return result.stdout.trim();
}
const javaHome = run('/usr/libexec/java_home', ['-v', '1.8']);
const classes = path.join(evidence, 'classes'); await fs.mkdir(classes);
const classpath = path.join(root, 'WebRoot/WEB-INF/lib/*');
const replayOffice = path.join(evidence, 'office');
if (privateReplay) {
    const office = path.join(root, 'WebRoot/web/static/office-editor');
    for (const asset of ['sdkjs/common/Native/native.js', 'sdkjs/common/Native/jquery_native.js',
        'web-apps/vendor/xregexp/xregexp-all-min.js', 'web-apps/vendor/jquery/jquery.min.js',
        'sdkjs/cell/sdk-all-min.js', 'sdkjs/common/libfont/js/fonts.js', 'server/FileConverter/bin/AllFonts.js',
        'server/FileConverter/bin/font_selection.bin', 'server/FileConverter/bin/DoctRenderer.config', 'sdkjs/cell/sdk-all.js']) {
        await fs.mkdir(path.dirname(path.join(replayOffice, asset)), { recursive: true });
        await fs.copyFile(path.join(office, asset), path.join(replayOffice, asset));
    }
    run('python3', [path.join(root, 'scripts/office/patch_sdk.py'), path.join(replayOffice, 'sdkjs/cell/sdk-all.js')]);
}
run(path.join(javaHome, 'bin/javac'), ['-encoding', 'UTF-8', '-cp', classpath, '-d', classes, path.join(root, 'scripts/acceptance/OfficeJourneyFixture.java')]);
const fixture = path.join(evidence, 'source.xlsx');
run(path.join(javaHome, 'bin/java'), ['-Djava.awt.headless=true', '-cp', classes + path.delimiter + classpath, 'OfficeJourneyFixture', 'xlsx', fixture]);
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
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'XLSX rows test', guid, variations: [{ description: 'XLSX rows test', url: 'index.html', icons: [], EditorsSupport: ['cell'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script><script src="spreadsheet.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'cell', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'xlsx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: ai ? 'AI rows test' : 'Human rows test' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/xlsx-rows-test.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/xlsx-rows-test.html');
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
    const command = request => plugin.evaluate(request => new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(Error('TEST_COMMAND_TIMEOUT:' + request.action)), 30000);
        window.docsysAI.command({ ...request, documentType: 'cell' }).then(
            value => { clearTimeout(timer); resolve(value); }, error => { clearTimeout(timer); reject(error); });
    }), request);
    const read = (sheet = '明细', range = 'A1:G12') => command({ action: 'read', sheet, range });
    return { page, plugin, editor, command, read, key: String(link.key) };
}
async function flush(session) {
    await session.editor.waitForFunction(() => {
        const api = window.Asc.editor;
        // Native autosave may wait for the peer's save lock; use the product flush protocol.
        api.asc_Save(true);
        return api.P8 === true && !api.asc_isDocumentModified() && !window.AscCommon.History.L1()
            && api.pl.lm.aBa === null && api.pl.lm.s_b === null;
    }, undefined, { timeout: 30000, polling: 100 });
    await session.editor.waitForFunction(() => window.Asc.editor.cj.Rod.length === 0, undefined, { timeout: 10000 });
}
async function snapshot(label, session) {
    if (privateReplay) {
        const editRoot = path.join(os.homedir(), '.local/share/docsys-dev/data/DocSysReposes/1/data/OfficeEdit');
        const candidates = [];
        for (const id of await fs.readdir(editRoot)) {
            const candidate = path.join(editRoot, id, session.key);
            if (await fs.stat(candidate).catch(() => null)) candidates.push(candidate);
        }
        assert.equal(candidates.length, 1, 'Exactly one cache for this disposable document key');
        const cache = candidates[0], temporary = path.join(evidence, label + '-replay');
        await fs.mkdir(path.join(temporary, 'data/changes'), { recursive: true });
        await fs.copyFile(path.join(cache, 'data/Editor.bin'), path.join(temporary, 'data/Editor.bin'));
        const index = await fs.readFile(path.join(cache, 'orgChanges/changesIndex'), 'utf8');
        const changes = (await fs.readdir(path.join(cache, 'orgChanges'))).filter(name => /^[0-9]+[.]orgChanges$/.test(name));
        for (const name of changes) await fs.copyFile(path.join(cache, 'orgChanges', name), path.join(temporary, 'data/changes/changes' + name.split('.')[0] + '.json'));
        assert.equal(await fs.readFile(path.join(cache, 'orgChanges/changesIndex'), 'utf8'), index, 'Frozen collaboration journal');
        const deployed = path.join(os.homedir(), '.local/share/docsys-dev/apache-tomcat-9.0.123/webapps/DocSystem/WEB-INF');
        const conversion = spawnSync(path.join(javaHome, 'bin/java'), ['-Xmx512m', '-XX:MaxMetaspaceSize=128m', '-Djava.awt.headless=true',
            '-cp', path.join(deployed, 'classes') + path.delimiter + path.join(deployed, 'lib/*'),
            'com.DocSystem.agent.office.OfficeSnapshotConversion', session.key, temporary, 'xlsx', '8194', '257', path.join(replayOffice, 'server/FileConverter/bin')],
            { encoding: 'utf8', timeout: 60000, maxBuffer: 4 * 1024 * 1024 });
        await fs.writeFile(path.join(evidence, label + '-conversion.log'), conversion.stdout + conversion.stderr);
        assert.equal(conversion.status, 0, 'Private native conversion failed; see log');
        await fs.copyFile(path.join(temporary, 'snapshot.xlsx'), path.join(evidence, label + '.xlsx'));
        return;
    }
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.xlsx'), bytes);
    delete receipt.snapshotBase64;
    await fs.writeFile(path.join(evidence, label + '-receipt.json'), JSON.stringify(receipt, null, 2));
}
async function synced(session, predicate, sheet, range) {
    for (let i = 0; i < 150; i++) {
        const state = await session.read(sheet, range);
        if (predicate(state)) return state;
        await session.page.waitForTimeout(100);
    }
    throw Error('Peer did not converge');
}
const value = (state, address) => state.cells.find(cell => cell.address === address)?.value;
const formula = (state, address) => state.cells.find(cell => cell.address === address)?.formula;
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    async function uploadFixture() {
        const buffer = await fs.readFile(fixture);
        const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name, type: '1', size: String(buffer.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer } } })).json();
        assert.equal(uploaded.status, 'ok');
    }
    await uploadFixture();
    let ai = await open(true), peer = await open(false);
    const before = await ai.read(), summaryBefore = await ai.read('汇总', 'A1:B3'), notesBefore = await ai.read('备注', 'A1:A3');
    report.before = { before, summaryBefore, notesBefore };
    const state = await ai.read('明细', 'A3:G3');
    if (!state.deleteRows?.expected) report.structure = await ai.editor.evaluate(() => Asc.editor.fk.vi.map(m => ({name:m.Si(),arrays:['Fh','Ug','NQ','Xo','TF','KE','Ct','NV','rq'].map(k=>[k,m[k].length]),iz:!!m.iz,Wi:!!m.Wi,modelRows:m.H3(),names:m.Qb.Dh.kX})));
    assert.ok(state.deleteRows?.expected, JSON.stringify(state.deleteRows));
    const op = { op: 'delete_rows', sheetId: state.sheet.id, ...state.deleteRows };
    const held = await peer.editor.evaluate(async () => {
        const api = Asc.editor, id = api.GetSheet('备注').Hb.Cd();
        const lock = api.cj.ija(AscCommonExcel.$ud.Range, null, id, {c1:1,r1:4,c2:1,r2:4});
        window.rowsRelease = api.pl.lm.rDb; api.pl.lm.rDb = function () {};
        window.rowsSave = api.Gka; api.Gka = function () {};
        window.rowsHeld = lock;
        return await new Promise(resolve => api.cj.lock([lock], resolve));
    });
    assert.equal(held,true);
    await ai.editor.waitForFunction(() => Asc.editor.cj.irc.length > 0);
    await assert.rejects(ai.command({action:'exec',ops:[op]}), /CONFLICT_OR_BUSY/);
    assert.equal(value(await ai.read(),'A3'),'QH-002');
    assert.equal(await peer.editor.evaluate(() => {
        const api = Asc.editor, held = !!api.cj.BOh(window.rowsHeld,AscCommon.RPa.J$);
        api.pl.lm.rDb = window.rowsRelease; api.Gka = window.rowsSave;return held;
    }),true);
    await peer.page.close();
    await ai.editor.waitForFunction(() => Asc.editor.cj.irc.length === 0);
    peer = await open(false);
    check('peer range lock on another sheet rejects structural delete without writes');
    const changed = await ai.command({ action: 'exec', ops: [op] });
    report.changed = changed;
    assert.equal(changed.complete, true, JSON.stringify(changed));
    check('native whole-row delete accepted');
    const after = await ai.read();
    assert.equal(value(after, 'A3'), 'QH-003');
    assert.equal(formula(after, 'G3'), '=E3*F3');
    assert.equal(value(after, 'G10'), value(before, 'G11') - value(before, 'G3'));
    assert.equal(formula(await ai.read('汇总', 'B2'), 'B2'), '=明细!G10');
    await flush(ai);
    await synced(peer, state => value(state, 'A3') === 'QH-003');
    check('peer observes shifted rows and dependent formulas');
    async function writePeerNote() {
        const human = await peer.read('备注', 'B5');
        assert.equal((await peer.command({ action: 'exec', ops: [{op:'set_cell_value',sheet:'备注',cell:'B5',value:'人工补充凭证',expected:human.cells[0].expected}] })).complete, true);
        await flush(peer);
        await synced(ai, state => value(state, 'B5') === '人工补充凭证', '备注', 'B5');
        assert.equal(value(await ai.read('备注', 'B5'), 'B5'), '人工补充凭证');
    }
    await writePeerNote();
    check('native structural locks released after flush');
    await ai.page.close(); await peer.page.close();
    target.name = 'disposable-xlsx-mixed-delete-' + Date.now() + '.xlsx';
    await uploadFixture(); ai = await open(true); peer = await open(false);
    await writePeerNote();
    async function recordCell(address, text) {
        const state = await ai.read('明细',address);
        const result = await ai.command({action:'exec',ops:[{op:'set_cell_value',sheet:'明细',cell:address,value:text,expected:state.cells[0].expected}]});
        assert.equal(result.complete, true, JSON.stringify(result));
        await flush(ai);
    }
    async function recordHeight(row,height) {
        const state = await ai.read('明细','A'+row);
        const result = await ai.command({action:'exec',ops:[{op:'set_row_height',sheetId:state.sheet.id,row,height,expected:state.rows[0].expected}]});
        assert.equal(result.complete, true, JSON.stringify(result));
        await flush(ai);
    }
    await recordCell('B5','AI edited surviving description');
    await recordHeight(5,35);
    for (const row of [8,6,3]) {
        const next = await ai.read('明细', 'A' + row + ':G' + row);
        const result = await ai.command({ action: 'exec', ops: [{ op:'delete_rows',sheetId:next.sheet.id,...next.deleteRows }] });
        assert.equal(result.complete, true, JSON.stringify(result));
        await flush(ai);
    }
    assert.equal(value(await ai.read(),'G8'),919);
    assert.equal(formula(await ai.read('汇总','B2'),'B2'),'=明细!G8');
    check('three noncontiguous row deletions update totals and summary');
    await recordCell('B4','AI edited after deletion');
    await recordCell('J4','AI temporary marker');
    await recordHeight(4,39);
    await flush(ai);
    await snapshot('deleted', ai);
    await fs.writeFile(path.join(evidence,'before-reopen.json'),JSON.stringify(await ai.read('明细','A1:G12')));
    await ai.page.close(); await peer.page.close();
    if (!privateReplay) {
        // Closing both participants starts asynchronous repository materialization.
        // Reopen after that normal save has finished, as the product journey does.
        let saved;
        for (let attempt = 0; attempt < 90; attempt++) {
            const response = await context.request.post(base + '/agent/office/document-state', {
                form: { vid: target.reposId, path: target.path, name: target.name } });
            const body = await response.json();
            if (!body.success) {
                assert.equal(body.errorCode, 'OFFICE_BUSY');
            } else {
                saved = body.data;
                if (saved.repositoryUpdated && saved.source === 'REPOSITORY_FILE' && saved.editing.editors === 0) break;
            }
            await new Promise(resolve => setTimeout(resolve, 1000));
        }
        assert.ok(saved?.repositoryUpdated && saved.source === 'REPOSITORY_FILE' && saved.editing.editors === 0,
            'Repository materialization did not finish before reopening');
        await fs.writeFile(path.join(evidence, 'materialized-state.json'), JSON.stringify(saved, null, 2));
    }
    if (privateReplay) {
        target.name = 'disposable-xlsx-materialized-' + Date.now() + '.xlsx';
        const buffer = await fs.readFile(path.join(evidence, 'deleted.xlsx'));
        const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: {reposId:'1',path:'',name:target.name,type:'1',size:String(buffer.length),uploadFile:{name:target.name,mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',buffer}} })).json();
        assert.equal(uploaded.status,'ok');
    }
    ai = await open(true); peer = await open(false);
    await fs.writeFile(path.join(evidence,'after-reopen.json'),JSON.stringify(await ai.read('明细','A1:G12')));
    assert.equal(value(await ai.read(), 'A3'), 'QH-003');
    assert.equal(value(await ai.read(),'G8'),919);
    assert.equal(formula(await ai.read('汇总','B2'),'B2'),'=明细!G8');
    assert.equal((await ai.read('明细','A4')).rows[0].height,39);
    assert.equal(value(await ai.read('明细','J4'),'J4'),'AI temporary marker');
    assert.equal(value(await ai.read('备注','B5'),'B5'),'人工补充凭证');
    const humanTail = await peer.read('明细','B4');
    const tailEdit = await peer.command({action:'exec',ops:[{op:'set_cell_value',sheet:'明细',cell:'B4',value:'人工修改尾部',expected:humanTail.cells[0].expected}]});
    assert.equal(tailEdit.complete,true);await flush(peer);
    await synced(ai,state=>value(state,'B4')==='人工修改尾部');
    assert.equal(value(await ai.read(),'B4'),'人工修改尾部');
    check('peer tail edit synchronizes after reopening');
    report.passed = true;
} catch (error) { report.error = error.stack; process.exitCode = 1; console.error(error); }
finally {
    await fs.writeFile(path.join(evidence, 'result.json'), JSON.stringify(report, null, 2));
    await context.close(); await browser.close();
}
