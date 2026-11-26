import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';

// Financial cell editing, collaboration on a disposable workbook.
const [output, fixture, adapter, sdk] = process.argv.slice(2);
assert.ok(output && fixture, 'Usage: node test-spreadsheet-finance.mjs OUTPUT SOURCE_XLSX [ADAPTER_JS] [SDK_JS]');
const root = path.resolve(new URL('../../', import.meta.url).pathname);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
await fs.mkdir(output, { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'xlsx-finance-'));
const source = await fs.readFile(adapter || new URL('./docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-finance-' + Date.now() + '.xlsx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target:{ ...target }, sourceSHA256: createHash('sha256').update(source).digest('hex'),
    scope: 'REAL_EDITOR_FINANCE_COLLABORATION_AND_UNDO', passed: false };
const javaHome = spawnSync('/usr/libexec/java_home', ['-v', '1.8'], { encoding: 'utf8' }).stdout.trim();
const verifier = path.join(root, 'WebRoot/WEB-INF/office-verifier');
async function save(label, data) { await fs.writeFile(path.join(evidence, label + '.json'), JSON.stringify(data, null, 2)); }
async function api(route, form) {
    const body = await (await context.request.post(base + route, { form })).json();
    if (!(body.status === 'ok' || body.success === true)) {
        const error = Error(route + ': ' + (body.errorCode || body.msgInfo));
        error.code = body.errorCode; throw error;
    }
    return body.data;
}
async function open() {
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST' });
    const page = await context.newPage();
    if (sdk) await page.route('**/sdkjs/cell/sdk-all.js*', async route =>
        route.fulfill({ contentType: 'text/javascript', body: await fs.readFile(sdk, 'utf8') }));
    page.on('pageerror', error => (report.pageErrors ||= []).push(error.message));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'spreadsheet.js') return route.fulfill({ contentType: 'text/javascript', body: source });
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'Finance test', guid, variations: [{ description: 'Finance test', url: 'index.html', icons: [], EditorsSupport: ['cell'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../v1/plugins.js"></script><script src="plugin.js"></script><script src="spreadsheet.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'cell', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'xlsx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: 'Finance test' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/xlsx-finance.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/xlsx-finance.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 });
    let plugin;
    for (let i = 0; i < 450; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) break;
        await page.waitForTimeout(100);
    }
    if (!plugin || !await plugin.evaluate(() => window.docsysAI?.ready)) {
        await save('editor-open-failure', { frames:page.frames().map(frame => frame.url()) });
        await page.screenshot({ path:path.join(evidence, 'editor-open-failure.png') });
    }
    assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready));
    return { instance:String(Math.random()), page, plugin, editor: page.frames().find(frame => frame.url().includes('/spreadsheeteditor/main/index.html')) };
}
async function command(peer, request) {
    return peer.plugin.evaluate(request => window.docsysAI.command(request), { ...request, editorInstance:peer.instance, documentType:'cell' });
}
async function snapshot(peer, label) {
    await peer.editor.evaluate(() => window.Asc.editor.asc_Save(true));
    await peer.editor.waitForFunction(() => window.Asc.editor.P8 === true && !window.Asc.editor.asc_isDocumentModified() && !window.AscCommon.History.L1(), undefined, { timeout: 30000 });
    const document = await command(peer, { action: 'read', sheet:'费用台账',range:'A1:H11' }); await save(label, document);
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.xlsx'), bytes); delete receipt.snapshotBase64;
    await save(label + '-receipt', receipt);
    const result = spawnSync(path.join(javaHome, 'bin/java'), ['-Xmx512m', '-cp', verifier + '/classes:' + verifier + '/lib/*',
        'com.DocSystem.agent.office.OfficeVerificationWorker', 'xlsx', path.join(evidence, label + '.json'),
        path.join(evidence, label + '.xlsx'), path.join(evidence, label + '-verification.json')], { encoding: 'utf8', timeout: 30000 });
    assert.equal(result.status, 0, result.stderr);
    const verified = JSON.parse(await fs.readFile(path.join(evidence, label + '-verification.json')));
    assert.equal(verified.verification?.status, 'VERIFIED', JSON.stringify(verified));
    return document;
}


try {
    console.log('Evidence:',evidence);
    const credentials=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json'),'utf8'));
    await api('/User/login.do',{userName:credentials.username,pwd:Buffer.from(credentials.password).toString('base64'),rememberMe:'0'});
    const buffer=await fs.readFile(fixture);await fs.writeFile(path.join(evidence,'source.xlsx'),buffer);
    const uploaded=await (await context.request.post(base+'/Doc/uploadDoc.do',{multipart:{reposId:'1',path:'',name:target.name,type:'1',size:String(buffer.length),uploadFile:{name:target.name,mimeType:'application/octet-stream',buffer}}})).json();assert.equal(uploaded.status,'ok');
    let peer=await open(),before=await snapshot(peer,'before'),other=await open();
    const title=before.cells.find(c=>c.address==='A1'),neighbor=before.cells.find(c=>c.address==='B1');
    if(title.format.alignment==='centerContinuous'&&neighbor.value==='') {
        const change=await command(peer,{action:'exec',ops:[{op:'set_cell_value',sheet:'费用台账',cell:'B1',expected:neighbor.expected,value:'临时签字'}]});
        assert.equal(change.complete,true);await save('center-neighbor-edit',change);await snapshot(peer,'center-blocked');
        await command(peer,{action:'view',sheet:'费用台账',range:'A1:H4'});await peer.page.screenshot({path:path.join(evidence,'center-blocked.png')});
        report.centerNeighborEdit=true;
    }
    const note=before.cells.find(c=>c.address==='H4');
    if(note.value==='订单-001'+String.fromCharCode(9)+' 已核验 ') {
        const change=await command(peer,{action:'exec',ops:[{op:'set_cell_value',sheet:'费用台账',cell:'H4',expected:note.expected,value:'临时备注'}]});
        assert.equal(change.complete,true);await save('rich-edit',change);await snapshot(peer,'rich-edited');
        report.richTextEdit=true;
    }
    const special=before.cells.find(c=>c.address==='H4');
    if (['distributed','fill','centerContinuous'].includes(special.format.alignment)) {
        const formatEdit=await command(peer,{action:'exec',ops:[{op:'set_cell_format',sheet:'费用台账',cell:'H4',expected:(await command(peer,{action:'read',sheet:'费用台账',range:'H4'})).cells[0].expected,alignment:'left'}]});
        assert.equal(formatEdit.complete,true,JSON.stringify(formatEdit.results));
        await save('alignment-edit',formatEdit);
        const editedAlignment=await snapshot(peer,'alignment-edited');
        assert.equal(editedAlignment.cells.find(c=>c.address==='H4').format.alignment,'left');
        report.alignmentEdit=true;
    }
    const quantity=before.cells.find(c=>c.address==='D4');
    const rejected=await command(peer,{action:'exec',ops:[{op:'set_cell_value',sheet:'费用台账',cell:'D4',expected:quantity.expected.slice(0,-4),value:15}]});
    await save('rejected',rejected);
    assert.equal(rejected.complete,false);assert.equal(rejected.applied,0);assert.equal(rejected.results[0].code,'CONFLICT');
    assert.equal(rejected.results[0].sheetId,before.sheet.id);
    assert.equal(rejected.document.cells.find(c=>c.address==='D4').value,12);
    assert.ok(Object.hasOwn(rejected.document.cells.find(c=>c.address==='D4'),'formula'));
    report.rejectedTargetBound=true;
    const edit=await command(peer,{action:'exec',ops:[{op:'set_cell_value',sheet:'费用台账',cell:'D4',expected:quantity.expected,value:15}]});
    assert.equal(edit.complete,true);await save('edit',edit);await snapshot(peer,'edited');
    let remote;
    for(let n=0;n<50;n++){remote=await command(other,{action:'read',sheet:'费用台账',range:'D4'});if(remote.cells[0].value===15)break;await other.page.waitForTimeout(100);}
    assert.equal(remote.cells[0].value,15);report.collaboration=true;
    await other.page.close();await peer.page.close();
    for(let n=0;n<90;n++){
        let state;try{state=await api('/agent/office/document-state',{vid:1,path:'',name:target.name});}
        catch(error){if(error.code!=='OFFICE_BUSY'||n===89)throw error;await new Promise(r=>setTimeout(r,500));continue;}
        if(state.repositoryUpdated&&state.editing.editors===0)break;
        assert.notEqual(n,89);await new Promise(r=>setTimeout(r,500));
    }
    peer=await open();await snapshot(peer,'reopened');
    for(const label of ['edited','reopened']){
        const check=spawnSync('python3',[path.join(root,'scripts/acceptance/finance_checks.py'),'--before',fixture,
            '--after',path.join(evidence,label+'.xlsx'),'--output',path.join(evidence,label+'-checks.json')],{encoding:'utf8'});assert.equal(check.status,0,check.stdout+check.stderr);
    }
    await command(peer,{action:'view',sheet:'费用台账',range:'A1:H11'});
    await peer.page.screenshot({path:path.join(evidence,'reopened.png')});
    assert.deepEqual(report.pageErrors||[],[]);report.passed=true;
} catch(error){report.error=error.stack;process.exitCode=1;console.error(error);}
finally{await save('report',report);await browser.close();}
