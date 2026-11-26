import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';

// Copy the input; verify script fonts and empty paragraphs through editing, saving, and collaboration.
const [output, fixture, adapter, sdk] = process.argv.slice(2);
assert.ok(output && fixture, 'Usage: node test-presentation-verification.mjs OUTPUT SOURCE_PPTX [ADAPTER_JS] [SDK_JS]');
const root = path.resolve(new URL('../../', import.meta.url).pathname);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
await fs.mkdir(output, { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'ppt-verification-'));
const source = await fs.readFile(adapter || new URL('./docsys-ai/presentation.js', import.meta.url), 'utf8');
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-ppt-text-' + Date.now() + '.pptx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target:{ ...target }, sourceSHA256: createHash('sha256').update(source).digest('hex'),
    scope: 'REAL_EDITOR_SCRIPT_FONTS_EMPTY_PARAGRAPH_SAVE_COLLABORATION_REOPEN', passed: false };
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
    if (sdk) await page.route('**/sdkjs/slide/sdk-all.js*', async route =>
        route.fulfill({ contentType: 'text/javascript', body: await fs.readFile(sdk, 'utf8') }));
    page.on('pageerror', error => (report.pageErrors ||= []).push(error.message));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'presentation.js') return route.fulfill({ contentType: 'text/javascript', body: source });
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'PPT text test', guid, variations: [{ description: 'PPT text test', url: 'index.html', icons: [], EditorsSupport: ['slide'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../v1/plugins.js"></script><script src="plugin.js"></script><script src="presentation.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'slide', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'pptx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: { id: String(link.userId), name: 'PPT text fidelity' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/ppt-text-fidelity.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/ppt-text-fidelity.html');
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
    return { page, plugin, editor: page.frames().find(frame => frame.url().includes('/presentationeditor/main/index.html')) };
}
async function command(peer, request) {
    const sources = await peer.plugin.evaluate(() => window.docsysAI.command({ action: 'image_sources', documentType: 'slide' }));
    const imageKeys = {};
    for (const item of sources.images) {
        const url = new URL(item.url, base + '/');
        assert.equal(url.origin, new URL(base).origin);
        const response = await context.request.get(url.href); assert.ok(response.ok());
        const bytes = await response.body(), mime = bytes[0] === 137 ? 'image/png' : 'image/jpeg';
        imageKeys[item.source] = { hash: createHash('sha256').update(bytes).digest('hex'),
            dataUrl: 'data:' + mime + ';base64,' + bytes.toString('base64') };
    }
    return peer.plugin.evaluate(request => window.docsysAI.command(request), { ...request, documentType: 'slide', imageKeys });
}
async function snapshot(peer, label) {
    await peer.editor.evaluate(() => window.editor.asc_Save(true));
    await peer.editor.waitForFunction(() => window.editor.P8 === true && !window.editor.isDocumentModified() && !window.AscCommon.History.L1(), undefined, { timeout: 30000 });
    const document = await command(peer, { action: 'read' }); await save(label, document);
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.pptx'), bytes); delete receipt.snapshotBase64;
    await save(label + '-receipt', receipt);
    const result = spawnSync(path.join(javaHome, 'bin/java'), ['-Xmx512m', '-cp', verifier + '/classes:' + verifier + '/lib/*',
        'com.DocSystem.agent.office.OfficeVerificationWorker', 'pptx', path.join(evidence, label + '.json'),
        path.join(evidence, label + '.pptx'), path.join(evidence, label + '-verification.json')], { encoding: 'utf8', timeout: 30000 });
    assert.equal(result.status, 0, result.stderr);
    const verified = JSON.parse(await fs.readFile(path.join(evidence, label + '-verification.json')));
    assert.equal(verified.verification?.status, 'VERIFIED', JSON.stringify(verified));
    return document;
}
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    const buffer = await fs.readFile(fixture); await fs.writeFile(path.join(evidence, 'source.pptx'), buffer);
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name, type: '1', size: String(buffer.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.presentationml.presentation', buffer } } })).json();
    assert.equal(uploaded.status, 'ok');
    let peer = await open(); const before = await snapshot(peer, 'before');
    const targetSlide = before.slides.at(-1), shape = targetSlide.shapes.find(s => s.paragraphs?.length > 1);
    const replacement = '中文开头 English العربية' + String.fromCharCode(10,10) + '结束段落';
    const edit = await command(peer, { action: 'exec', ops: [{ op: 'set_shape_text', slide: targetSlide.index, shapeId: shape.id, expected: shape.expected, text: replacement, size: 20, color: '#17365d' }] });
    await save('edit', edit); assert.equal(edit.complete, true);
    const after = await snapshot(peer, 'edited-empty-paragraph');
    const editedShape = after.slides.at(-1).shapes.find(s => s.id === shape.id);
    assert.equal(editedShape.paragraphs[1].text, ''); assert.equal(editedShape.paragraphs[1].runs.length, 1);
    assert.equal(editedShape.paragraphs[1].runs[0].format.size, 20);
    const second = await open(); const remote = await snapshot(second, 'collaborator');
    assert.equal(remote.slides.at(-1).shapes.find(s => s.name === shape.name).text, replacement);
    const foreign = before.slides[0].shapes[0].paragraphs[0].runs[0].format;
    report.fontSlots = foreign; report.collaboration = true;
    await second.page.close(); await peer.page.close();
    for (let i=0;i<90;i++) {
        let saved; try { saved=await api('/agent/office/document-state',{vid:1,path:'',name:target.name}); } catch(error) { if(error.code!=='OFFICE_BUSY')throw error; }
        if(saved?.repositoryUpdated && saved.source==='REPOSITORY_FILE' && saved.editing.editors===0) { await save('closed-state',saved);break; }
        if(i===89)throw Error('File did not materialize'); await new Promise(resolve=>setTimeout(resolve,500));
    }
    peer=await open();const reopened=await snapshot(peer,'reopened');
    assert.equal(reopened.slides.at(-1).shapes.find(s=>s.name===shape.name).text,replacement);
    report.passed=true;
} catch(error) { report.error=error.stack; process.exitCode=1; }
finally {await save('report',report);await browser.close();}
