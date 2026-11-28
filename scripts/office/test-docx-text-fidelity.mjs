import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';

// Route a local adapter into a disposable document; leave deployed assets unchanged.
const [output, fixture, adapter] = process.argv.slice(2);
assert.ok(output && fixture, 'Usage: node scripts/office/test-docx-text-fidelity.mjs OUTPUT SOURCE_DOCX [PLUGIN_JS]');
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'docx-text-fidelity-'));
const source = await fs.readFile(adapter || new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-docx-fidelity-' + Date.now() + '.docx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target, sourceSHA256: createHash('sha256').update(source).digest('hex'), scope: 'REAL_EDITOR_LOCAL_ADAPTER_SAVED_SNAPSHOT_AND_REOPEN_NO_MODEL', passed: false };
let page, plugin, editor, editorInstance, debugSession;
async function api(route, form) {
    const response = await context.request.post(base + route, { form });
    const body = await response.json();
    assert.ok(body.status === 'ok' || body.success === true, route + ': ' + JSON.stringify(body));
    return body.data;
}
async function open() {
    editorInstance = String(Math.random());
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST' });
    page = await context.newPage();
    debugSession = await context.newCDPSession(page);
    await debugSession.send('Debugger.enable');
    debugSession.on('Debugger.paused', event => fs.writeFile(path.join(evidence,'paused-stack.json'),JSON.stringify(event,null,2)));
    page.on('pageerror', error => (report.pageErrors ||= []).push(error.message));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'plugin.js') return route.fulfill({ contentType: 'text/javascript', body: source });
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'DOCX test', guid, variations: [{ description: 'DOCX test', url: 'index.html', icons: [], EditorsSupport: ['word'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'word', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'docx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: 'DOCX fidelity test' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/docx-fidelity.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/docx-fidelity.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 });
    for (let i = 0; i < 150; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) break;
        await page.waitForTimeout(100);
    }
    assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready));
    editor = page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
}
async function command(request) {
    const label = request.action + (request.ops ? ':' + request.ops.map(op => op.op + ':' + (op.text ?? '')).join(',') : '');
    await fs.appendFile(path.join(evidence,'commands.jsonl'),JSON.stringify({label,status:'started',time:Date.now()}) + '\n');
    let commandTimer;
    const result = await Promise.race([plugin.evaluate(async request => {
        let timer;
        try { return await Promise.race([window.docsysAI.command({ ...request, documentType:'word',imageKeys:{} }),
            new Promise((_,reject) => { timer=setTimeout(() => reject(Error('COMMAND_TIMEOUT')),30000); })]); }
        finally { clearTimeout(timer); }
    }, { ...request, editorInstance }),new Promise((_,reject) => { commandTimer=setTimeout(() => { debugSession.send('Debugger.pause').catch(() => {});reject(Error('HOST_COMMAND_TIMEOUT')); },35000); })]).finally(() => clearTimeout(commandTimer));
    await fs.appendFile(path.join(evidence,'commands.jsonl'),JSON.stringify({label,status:'completed',time:Date.now()}) + '\n');
    return result;
}
async function snapshot(label) {
    await editor.evaluate(() => window.editor.asc_Save(true));
    await editor.waitForFunction(() => window.editor.P8 === true && !window.editor.isDocumentModified() && !window.AscCommon.History.L1(), undefined, { timeout: 30000 });
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.docx'), bytes);
    delete receipt.snapshotBase64;
    await fs.writeFile(path.join(evidence, label + '-receipt.json'), JSON.stringify(receipt, null, 2));
}
function verifySaved() {
    const script = [
        'import sys,zipfile,xml.etree.ElementTree as E,json',
        'ns={"w":"http://schemas.openxmlformats.org/wordprocessingml/2006/main"};w="{"+ns["w"]+"}"',
        'def inspect(file):',
        ' root=E.fromstring(zipfile.ZipFile(file).read("word/document.xml"));result=[]',
        ' def canonical(e):',
        '  if e is None:return None',
        '  attrs=dict(e.attrib)',
        '  if e.tag in [w+k for k in ["b","i","strike","caps","smallCaps"]]:attrs[w+"val"]="0" if attrs.get(w+"val") in ["false","0","off"] else "1"',
        '  return [e.tag,sorted(attrs.items()),sorted([canonical(c) for c in e],key=str)]',
        ' for p in root.findall(".//w:p",ns):',
        '  runs=[]',
        '  for run in p.findall("w:r",ns):',
        '   text="".join(t.text or "" for t in run.findall("w:t",ns))',
        '   if text:runs.append({"text":text,"properties":canonical(run.find("w:rPr",ns))})',
        '  result.append(runs)',
        ' return result',
        'before=inspect(sys.argv[1]);changed={"本周按原计划推进。":"本周完成接口联调，下周进入验收。","周宁":"李乔","11月16日":"11月17日"}',
        'for runs in before:',
        ' for run in runs:run["text"]=changed.get(run["text"],run["text"])',
        'for file in sys.argv[2:]:',
        ' actual=inspect(file)',
        ' assert actual==before,json.dumps({"file":file,"expected":before,"actual":actual},ensure_ascii=False)',
        'print(json.dumps({"savedRunPropertiesAndTextPreserved":True,"snapshots":len(sys.argv)-2}))'
    ].join(String.fromCharCode(10));
    const check = spawnSync('python3', ['-c', script, ...['before', 'after', 'reopened'].map(label => path.join(evidence, label + '.docx'))], { encoding: 'utf8' });
    assert.equal(check.status, 0, check.stderr);
    return JSON.parse(check.stdout);
}
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    const buffer = await fs.readFile(fixture);
    await fs.writeFile(path.join(evidence, 'source.docx'), buffer);
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name, type: '1', size: String(buffer.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer } } })).json();
    assert.equal(uploaded.status, 'ok');
    await open();
    report.before = await command({ action: 'read' });
    const nested = report.before.elements.find(e => e.type === 'table' && e.cells?.some(row => row.some(cell => cell.elements.some(e => e.type === 'table'))));
    if (nested) {
        const row = nested.cells.findIndex(row => row.some(cell => cell.elements.some(e => e.type === 'table')));
        const col = nested.cells[row].findIndex(cell => cell.elements.some(e => e.type === 'table'));
        const denied = await command({action:'exec',ops:[{op:'set_table_cell_text',table:nested.index,row,col,expectedText:nested.rows[row][col],text:'Replace'}]});
        assert.equal(denied.complete,false);assert.equal(denied.applied,0);assert.equal(denied.results[0].code,'UNSUPPORTED_CONTENT');
        assert.deepEqual((await command({action:'read'})).elements[nested.index].cells,nested.cells);
        report.nestedReplacementRejected=true;
    }

    await snapshot('before');
    const budget = report.before.elements.find(p => p.text === '预算上限：12000元。');
    if (budget) {
        const editedText = budget.text.replace('12000', '15000');
        report.edit = await command({ action:'exec', ops:[{ op:'set_paragraph_text', paragraph:budget.index, expectedText:budget.text, text:editedText }] });
        assert.equal(report.edit.complete, true);
        await snapshot('after');
        await page.close();
        await open();
        report.reopened = await command({ action:'read' });
        await snapshot('reopened');
        report.rangeEdits = [];
        for (const value of ['已核准：预算上限：12000元。','预算上限：12000元。已归档','🙂预算上限：12000元。','预算上限：元。','全部更新','']) {
            const state = await command({ action:'read' });
            const original = state.elements[budget.index];
            const receipt = await command({ action:'exec', ops:[{op:'set_paragraph_text',paragraph:original.index,expectedText:original.text,text:value}] });
            assert.equal(receipt.complete,true,JSON.stringify(receipt));
            assert.equal((await command({action:'read'})).elements[budget.index].text,value);
            await fs.writeFile(path.join(evidence,'range-edit-'+report.rangeEdits.length+'.json'),JSON.stringify(receipt,null,2));
            report.rangeEdits.push({text:value,passed:true});
        }

        for (const label of ['after','reopened']) {
            const check = spawnSync('python3', ['scripts/acceptance/office_journey_checks.py', '--scenario','docx-numbering',
                '--before',path.join(evidence,'source.docx'),'--after',path.join(evidence,label+'.docx'),
                '--output',path.join(evidence,label+'-checks.json')], { encoding:'utf8' });
            assert.equal(check.status,0,check.stdout + check.stderr);
        }
    } else {
    const conclusion = report.before.elements.find(p => p.text === '本周按原计划推进。');
    const table = report.before.elements.find(t => t.type === 'table' && t.rows.some(r => r[0] === '验收回归'));
    assert.ok(conclusion && table);
    const row = table.rows.findIndex(r => r[0] === '验收回归');
    report.edit = await command({ action: 'exec', ops: [
        { op: 'set_paragraph_text', paragraph: conclusion.index, expectedText: conclusion.text, text: '本周完成接口联调，下周进入验收。' },
        { op: 'set_table_cell_text', table: table.index, row, col: 1, expectedText: table.rows[row][1], text: '李乔' },
        { op: 'set_table_cell_text', table: table.index, row, col: 2, expectedText: table.rows[row][2], text: '11月17日' }
    ] });
    assert.equal(report.edit.complete, true);
    report.after = await command({ action: 'read' });
    await snapshot('after');
    await page.screenshot({ path: path.join(evidence, 'after.png') });
    await page.close();
    await open();
    report.reopened = await command({ action: 'read' });
    await snapshot('reopened');
    report.checks = verifySaved();
    for (const state of [report.after, report.reopened]) {
        const changed = state.elements.find(p => p.text === '本周完成接口联调，下周进入验收。');
        assert.deepEqual(changed.runs.filter(r => r.text).map(r => r.directFormat), conclusion.runs.filter(r => r.text).map(r => r.directFormat));
    }
    }
    assert.deepEqual(report.pageErrors || [], []);
    report.passed = true;
} catch (error) { report.error = error.message; process.exitCode = 1; console.error(error); }
finally {
    await new Promise(resolve => setTimeout(resolve,500));
    await fs.writeFile(path.join(evidence, 'result.json'), JSON.stringify(report, null, 2));
    await browser.close();
}
