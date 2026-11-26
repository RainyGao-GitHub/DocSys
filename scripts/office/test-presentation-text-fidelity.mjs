import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';

// Copy the input; test exact Unicode reads, saved files, collaboration and reopen.
const [output, fixture, adapter, sdk] = process.argv.slice(2);
assert.ok(output && fixture, 'Usage: node test-presentation-text-fidelity.mjs OUTPUT SOURCE_PPTX [ADAPTER_JS] [SDK_JS]');
const root = path.resolve(new URL('../../', import.meta.url).pathname);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
await fs.mkdir(output, { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'ppt-text-fidelity-'));
const source = await fs.readFile(adapter || new URL('./docsys-ai/presentation.js', import.meta.url), 'utf8');
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-ppt-text-' + Date.now() + '.pptx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target:{ ...target }, sourceSHA256: createHash('sha256').update(source).digest('hex'),
    scope: 'REAL_EDITOR_EXACT_UNICODE_SNAPSHOT_COLLABORATION_REOPEN', passed: false };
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
    let peer = await open();
    const before = await snapshot(peer, 'before');
    const second = await open();
    const title = before.slides[0].shapes[0];
    const replacement = '进展　汇报  A' + [0x2002, 0x2003, 0x2009, 0xa0, 9, 10]
        .map(code => String.fromCodePoint(code) + '事项😀').join('');
    const edit = await command(peer, { action: 'exec', ops: [{ op: 'set_shape_text', slide: 0, shapeId: title.id, expected: title.expected, text: replacement }] });
    await save('edit', edit); assert.equal(edit.complete, true);
    const after = await snapshot(peer, 'after');
    assert.equal(after.slides[0].shapes[0].text, replacement);
    let remote;
    for (let i = 0; i < 50; i++) {
        remote = await command(second, { action: 'read' });
        if (remote.slides[0].shapes[0].text === replacement) break;
        await second.page.waitForTimeout(100);
    }
    assert.equal(remote.slides[0].shapes[0].text, replacement); report.collaboration = true;
    const currentTitle = (await command(peer, { action: 'read' })).slides[0].shapes[0], titleFormat = currentTitle.paragraphs[0].runs[0].format;
    const titleEdit = await command(peer, { action: 'exec', ops: [{ op: 'set_shape_text', slide: 0,
        shapeId: currentTitle.id, expected: currentTitle.expected, text: '青禾项目　验收汇报',
        ...titleFormat, alignment: currentTitle.paragraphs[0].alignment, list: currentTitle.paragraphs[0].list }] });
    assert.equal(titleEdit.complete, true); await save('title-edit', titleEdit);
    await snapshot(peer, 'title-edited');
    await second.page.close(); await peer.page.close();
    let closed;
    for (let i = 0; i < 60; i++) {
        try { closed = await api('/agent/office/document-state', { vid: target.reposId, path: '', name: target.name }); }
        catch (error) {
            if (error.code !== 'OFFICE_BUSY') throw error;
            await new Promise(resolve => setTimeout(resolve, 500)); continue;
        }
        if (closed.repositoryUpdated && closed.source === 'REPOSITORY_FILE' && closed.editing.editors === 0) break;
        await new Promise(resolve => setTimeout(resolve, 500));
    }
    await save('closed-state', closed); assert.ok(closed.repositoryUpdated && closed.source === 'REPOSITORY_FILE');
    peer = await open(); const reopened = await snapshot(peer, 'reopened');
    assert.equal(reopened.slides[0].shapes[0].text, '青禾项目　验收汇报');
    for (const page of [2, 3]) {
        await peer.editor.evaluate(page => window.editor.goToPage(page - 1), page);
        await peer.page.waitForTimeout(300);
        await peer.page.screenshot({ path: path.join(evidence, 'page-' + page + '.png') });
    }
    const check = spawnSync('python3', ['-c', [
        'import sys,zipfile,xml.etree.ElementTree as E,json,re',
        'n={"p":"http://schemas.openxmlformats.org/presentationml/2006/main","a":"http://schemas.openxmlformats.org/drawingml/2006/main"}',
        'def texts(file):',
        ' z=zipfile.ZipFile(file);out=[]',
        ' names=sorted((s for s in z.namelist() if re.fullmatch(r"ppt/slides/slide[0-9]+.xml",s)),key=lambda s:int(re.search(r"slide([0-9]+).xml",s).group(1)))',
        ' for name in names:',
        '  root=E.fromstring(z.read(name))',
        '  out.append([["".join(t.text or "" for t in p.findall("a:r/a:t",n)) for p in sp.findall("p:txBody/a:p",n)] for sp in root.findall("p:cSld/p:spTree/p:sp",n)])',
        ' return out',
        'original=texts(sys.argv[1])',
        'for file in sys.argv[2:]:assert texts(file)==original,file',
        'print(json.dumps({"exactSavedTextPreserved":True,"filesChecked":len(sys.argv)-2}))'
    ].join(String.fromCharCode(10)), ...['source', 'before'].map(label => path.join(evidence, label + '.pptx'))], { encoding: 'utf8' });
    assert.equal(check.status, 0, check.stderr); report.fileChecks = JSON.parse(check.stdout);
    await peer.page.close();
    const ambiguousFixture = path.join(evidence, 'duplicate-context-source.pptx');
    const duplicated = spawnSync('python3', ['-c', [
        'import sys,zipfile',
        'with zipfile.ZipFile(sys.argv[1]) as src, zipfile.ZipFile(sys.argv[2],"w") as dst:',
        ' for name in src.namelist():',
        '  original={"ppt/slides/slide3.xml":"ppt/slides/slide1.xml","ppt/notesSlides/notesSlide3.xml":"ppt/notesSlides/notesSlide1.xml"}.get(name,name)',
        '  dst.writestr(name,src.read(original))'
    ].join(String.fromCharCode(10)), path.join(evidence, 'source.pptx'), ambiguousFixture], { encoding:'utf8' });
    assert.equal(duplicated.status, 0, duplicated.stderr);
    target.name = 'disposable-ppt-ambiguous-' + Date.now() + '.pptx';
    report.ambiguousTarget = { ...target };
    const duplicateBytes = await fs.readFile(ambiguousFixture);
    const duplicateUpload = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: {
        reposId:'1', path:'', name:target.name, type:'1', size:String(duplicateBytes.length),
        uploadFile:{ name:target.name, mimeType:'application/vnd.openxmlformats-officedocument.presentationml.presentation', buffer:duplicateBytes }
    } })).json();
    assert.equal(duplicateUpload.status, 'ok');
    peer = await open();
    const duplicateBefore = await snapshot(peer, 'duplicate-context-before');
    const duplicateTarget = duplicateBefore.slides[0].shapes[0];
    const duplicateEdit = await command(peer, { action:'exec', ops:[{ op:'set_shape_text', slide:0,
        shapeId:duplicateTarget.id, expected:duplicateTarget.expected, text:'青禾项目　验收汇报' }] });
    assert.equal(duplicateEdit.complete, true);
    await snapshot(peer, 'duplicate-context-edited');
    const otherPeer = await open();
    const duplicateAfter = await snapshot(otherPeer, 'duplicate-context-peer');
    assert.equal(duplicateAfter.slides[0].shapes[0].text, '青禾项目　验收汇报');
    assert.equal(duplicateAfter.slides[2].shapes[0].text, duplicateBefore.slides[2].shapes[0].text);
    report.identicalPageUnaffected = true;
    report.passed = true;
} catch (error) { report.error = error.message; process.exitCode = 1; console.error(error.message); }
finally { await save('result', report); await browser.close(); }
