import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { fileURLToPath, pathToFileURL } from 'node:url';

// Contract test with a route-local adapter, or replay a symbol-font edit with a private patched SDK.
const [output, replayOffice, symbolSource] = process.argv.slice(2);
assert.ok(output && Boolean(replayOffice) === Boolean(symbolSource),
    'Usage: node scripts/office/test-presentation-collaboration.mjs OUTPUT [PATCHED_OFFICE SYMBOL_SOURCE_PPTX]');
await fs.mkdir(output, { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'ppt-collaboration-'));
console.log('Evidence:', evidence);
const root = fileURLToPath(new URL('../../', import.meta.url));
const home = path.join(os.homedir(), '.local/share/docsys-dev');
const runtime = path.join(home, 'browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const source = await fs.readFile(new URL('./docsys-ai/presentation.js', import.meta.url), 'utf8');
const pluginSource = await fs.readFile(new URL('./docsys-ai/plugin.js', import.meta.url), 'utf8');
const sdk = replayOffice && await fs.readFile(path.join(replayOffice, 'sdkjs/slide/sdk-all.js'));
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-ppt-collaboration-' + Date.now() + '.pptx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { document:target.name, sourceSHA256:createHash('sha256').update(source).digest('hex'), requests:[], pageErrors:[], passed:false };
if (sdk) report.sdkSHA256 = createHash('sha256').update(sdk).digest('hex');
let peer;
function run(command, args) {
    const result = spawnSync(command, args, { encoding:'utf8', timeout:30000 });
    assert.equal(result.status, 0, result.error?.message || result.stderr);
    return result.stdout.trim();
}
async function api(route, form) {
    const body = await (await context.request.post(base + route, { form })).json();
    assert.ok(body.status === 'ok' || body.success === true, route + ': ' + (body.errorCode || body.msgInfo));
    return body.data;
}
async function upload(file) {
    const buffer = await fs.readFile(file);
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', {multipart:{...target,reposId:String(target.reposId),
        type:'1',size:String(buffer.length),uploadFile:{name:target.name,mimeType:'application/vnd.openxmlformats-officedocument.presentationml.presentation',buffer}}})).json();
    assert.equal(uploaded.status, 'ok');
}
async function open(ai = false) {
    const session = ai ? await browser.newContext({ viewport:{width:1440,height:1000} }) : context;
    const ticket = ai ? await api('/Bussiness/getAIOfficeTicket.do', target) : {};
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview:'office', urlStyle:'REST', ...(ai ? {aiTicket:ticket.ticket} : {}) });
    const page = await session.newPage();
    page.on('pageerror', error => report.pageErrors.push(error.message));
    if (sdk) await page.route('**/sdkjs/slide/sdk-all.js*', route =>
        route.fulfill({ contentType:'text/javascript', body:sdk }));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'presentation.js' || file === 'plugin.js') return route.fulfill({ contentType:'text/javascript', body:file === 'presentation.js' ? source : pluginSource });
        if (file === 'config.json') return route.fulfill({ json:{ name:'PPT collaboration test', guid, variations:[{
            description:'PPT collaboration test', url:'index.html', icons:[], EditorsSupport:['slide'], isVisual:false,
            isViewer:false, isModal:false, isInsideMode:false, initDataType:'none', initData:'', buttons:[] }] } });
        if (file === 'index.html') return route.fulfill({ contentType:'text/html', body:'<script src="../v1/plugins.js"></script><script src="plugin.js"></script><script src="presentation.js"></script>' });
        return route.continue();
    });
    const config = { documentType:'slide', type:'desktop', width:'100%', height:'100%',
        document:{ fileType:'pptx', title:target.name, key:String(link.key), url:new URL(link.fileLink, base + '/').href, permissions:{edit:true} },
        editorConfig:{ mode:'edit', lang:'zh-CN', user:{id:String(link.userId),name:link.realName || '项目汇报人'},
            callbackUrl:new URL(link.saveFileLink, base + '/').href, coEditing:{mode:'fast',change:false},
            plugins:{pluginsData:[pluginRoot + 'config.json'],autostart:[guid]} } };
    await page.route('**/ppt-collaboration.html', route => route.fulfill({ contentType:'text/html', body:
        '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base +
        '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<','\\u003c') +
        ';config.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",config);</script>' }));
    await page.goto(base + '/ppt-collaboration.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout:45000 });
    const plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot))
        || await page.waitForEvent('framenavigated', { predicate:frame => frame.url().startsWith(pluginRoot), timeout:45000 });
    await plugin.waitForFunction(() => window.docsysAI?.ready, undefined, {timeout:45000});
    return {page,plugin,key:String(link.key),editor:page.frames().find(frame => frame.url().includes('/presentationeditor/main/index.html'))};
}
async function command(client, request) {
    const call = { action:request.action, ops:request.ops, targets:request.targets, anchor:request.anchor };
    report.requests.push(call);
    try {
        if (['read','exec'].includes(request.action)) {
            const sources = await client.plugin.evaluate(() => window.docsysAI.command({action:'image_sources',documentType:'slide'}));
            request = { ...request, imageKeys:{} };
            for (const item of sources.images) {
                const url = new URL(item.url, base + '/');
                assert.equal(url.origin, new URL(base).origin);
                const response = await context.request.get(url.href);
                assert.ok(response.ok());
                const bytes = await response.body(), mime = bytes[0] === 137 ? 'image/png' : 'image/jpeg';
                request.imageKeys[item.source] = {hash:createHash('sha256').update(bytes).digest('hex'),
                    dataUrl:'data:' + mime + ';base64,' + bytes.toString('base64')};
            }
        }
        const result = await client.plugin.evaluate(request => window.docsysAI.command({ documentType:'slide', ...request }), request);
        call.result = request.action === 'read' ? { slideCount:result.slideCount } : result;
        return result;
    } catch (error) { call.error = error.message; throw error; }
}
async function select(client, slide, indices, textMode = null) {
    return client.editor.evaluate(({slide, indices, textMode}) => {
        const api = window.editor;
        api.goToPage(slide);
        const native = window.g_asc_plugins.api.GetPresentation().$D;
        const page = native.Le[slide], controller = page.An;
        controller.Xh();
        for (const index of indices) controller.yj(page.rg.Kc[index], 0);
        if (textMode !== null) {
            const object = page.rg.Kc[indices[0]];
            controller.selection.Ae = object;
            const body = object.Sg();
            if (textMode === 'highlight') body.ng();
        }
        native.Nz(); native.Gk(); native.Yo(); native.mf();
    }, {slide,indices,textMode});
}
async function view(client) {
    return client.editor.evaluate(() => {
        const native = window.g_asc_plugins.api.GetPresentation().$D;
        return { slide:native.jc, selected:native.qC().dd.map(item => String(item.Ya)),
            history:window.AscCommon.History.Sqb, modified:window.editor.isDocumentModified() };
    });
}
function edit(slide, index, text) {
    const shape = slide.shapes[index];
    return { op:'set_shape_text', slide:slide.index, shapeId:shape.id, expected:shape.expected, text };
}
async function flush(client) {
    const reportSave = { action:'save', beginning:Date.now() };
    report.requests.push(reportSave);
    await client.editor.evaluate(() => window.editor.asc_Save(true));
    await client.editor.waitForFunction(() => window.editor.P8 === true && !window.editor.isDocumentModified() && !window.AscCommon.History.L1(), undefined, { timeout:30000 });
    reportSave.completed = Date.now();
}
async function snapshot(client, label, javaHome) {
    const doc = await command(client, {action:'read'});
    const receipt = await api('/agent/office/snapshot', {vid:target.reposId,path:target.path,name:target.name});
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    const file = path.join(evidence, label + '.pptx');
    const expected = path.join(evidence, label + '.json');
    const result = path.join(evidence, label + '-verification.json');
    await fs.writeFile(file, bytes);
    await fs.writeFile(expected, JSON.stringify(doc));
    const verifier = path.join(root, 'WebRoot/WEB-INF/office-verifier');
    run(path.join(javaHome,'bin/java'), ['-Xmx512m','-cp',verifier+'/classes:'+verifier+'/lib/*',
        'com.DocSystem.agent.office.OfficeVerificationWorker','pptx',expected,file,result]);
    assert.equal(JSON.parse(await fs.readFile(result,'utf8')).verification?.status, 'VERIFIED');
    return file;
}

async function replaySnapshot(client, label, javaHome, empty = false) {
    const officeEdit = path.join(home, 'data/DocSysReposes/1/data/OfficeEdit');
    const caches = [];
    for (const id of await fs.readdir(officeEdit)) {
        const candidate = path.join(officeEdit,id,client.key);
        if (await fs.stat(path.join(candidate,'data/Editor.bin')).catch(() => null)) caches.push(candidate);
    }
    assert.equal(caches.length,1,'The disposable document must have exactly one editor cache');
    const cache = caches[0], dir = path.join(evidence,label), journal = path.join(cache,'orgChanges');
    await fs.mkdir(path.join(dir,'data/changes'),{recursive:true});
    await fs.copyFile(path.join(cache,'data/Editor.bin'),path.join(dir,'data/Editor.bin'));
    if (empty) await fs.writeFile(path.join(dir,'data/changes/changes0.json'),'[]');
    else {
        const index = await fs.readFile(path.join(journal,'changesIndex'),'utf8');
        const changes = (await fs.readdir(journal)).filter(name => /^[0-9]+[.]orgChanges$/.test(name));
        assert.ok(Number(index) > 0 && changes.length,'The edited file requires a real nonempty journal');
        for (const name of changes) await fs.copyFile(path.join(journal,name),path.join(dir,'data/changes/changes'+name.split('.')[0]+'.json'));
        assert.equal(await fs.readFile(path.join(journal,'changesIndex'),'utf8'),index);
        await fs.writeFile(path.join(dir,'captured-changesIndex'),index);
    }
    const deployed = path.join(home,'apache-tomcat-9.0.123/webapps/DocSystem/WEB-INF');
    const result = spawnSync(path.join(javaHome,'bin/java'),['-Xmx512m','-cp',path.join(deployed,'classes')+':'+path.join(deployed,'lib/*'),
        'com.DocSystem.agent.office.OfficeSnapshotConversion',client.key,dir,'pptx','8195','129',path.join(replayOffice,'server/FileConverter/bin')],
        {encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
    await fs.writeFile(path.join(dir,'conversion.log'),(result.stdout || '')+(result.stderr || ''));
    assert.equal(result.status,0,result.error?.message || 'Private conversion failed; see conversion.log');
    return path.join(dir,'snapshot.pptx');
}
async function symbolCase(javaHome) {
    const original = path.join(evidence,'first-acceptance-source.pptx');
    await fs.copyFile(symbolSource,original);
    await upload(original);
    peer = await open();
    const writer = await open(true);
    const initial = await command(writer,{action:'read'});
    assert.equal(initial.slides[0].shapes[0].text,'项目周报');
    assert.equal(initial.slides[1].shapes[0].text,'项目周报');
    const noop = await replaySnapshot(writer,'no-op',javaHome,true);
    await select(peer,0,[0]);
    const picked = await command(peer,{action:'selection'});
    await select(peer,1,[]);
    const title = '青禾项目｜第47周进展';
    const edited = await command(writer,{action:'exec',targets:[picked.anchor],ops:[edit(initial.slides[0],0,title)]});
    assert.equal(edited.complete,true);
    await flush(writer);
    const saved = await replaySnapshot(writer,'edited',javaHome);
    await writer.page.context().close();
    await peer.page.close();
    target.name = target.name.replace('.pptx','-reopened.pptx');
    await upload(saved);
    peer = await open();
    assert.equal((await command(peer,{action:'read'})).slides[0].shapes[0].text,title);
    const reopened = await replaySnapshot(peer,'reopened-no-op',javaHome,true);
    run('python3',['-c', `from zipfile import ZipFile
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.openxmlformats.org/drawingml/2006/main}"

def deck(path):
    with ZipFile(path) as package:
        pages = [ET.fromstring(package.read(f"ppt/slides/slide{i}.xml")) for i in (1, 2)]
    return [([n.text for n in p.iter(A + "t")],
             [r.find(A + "sym").attrib if r.find(A + "sym") is not None else None for r in p.iter(A + "rPr")]) for p in pages]

source, noop, saved, reopened = map(deck, sys.argv[1:5])
assert all(len(fonts) == 3 and all(font and font.get("typeface") for font in fonts) for _, fonts in source), source
assert noop == source, (source, noop)
source[0][0][0] = sys.argv[5]
assert saved == source, (source, saved)
assert reopened == saved, (saved, reopened)
`, original, noop, saved, reopened, title]);
}

async function collaborationCase(javaHome) {
    const classpath = path.join(root, 'WebRoot/WEB-INF/lib/*');
    const fixture = path.join(evidence, 'source.pptx');
    run(path.join(javaHome,'bin/javac'), ['-encoding','UTF-8','-cp',classpath,'-d',evidence,path.join(root,'scripts/acceptance/OfficeJourneyFixture.java')]);
    run(path.join(javaHome,'bin/java'), ['-Djava.awt.headless=true','-cp',evidence+':'+classpath,'OfficeJourneyFixture','pptx',fixture]);
    await upload(fixture);
    peer = await open();
    const writer = await open(true);
    const start = await command(writer, {action:'read'});
    const today = start.slides[1], archive = start.slides[5];
    assert.equal(today.shapes[0].text, '本周进展');
    assert.equal(today.shapes[0].text, archive.shapes[0].text);
    assert.equal(today.shapes[2].text, archive.shapes[2].text);
    await select(peer, 1, [0], 'caret');
    await assert.rejects(command(peer,{action:'selection'}), /NO_SELECTION/);
    await select(peer, 1, [0], 'highlight');
    await assert.rejects(command(peer,{action:'selection'}), /UNSUPPORTED_SELECTION/);
    await select(peer, 1, [0]);
    const single = await command(peer,{action:'selection'});
    assert.equal(single.preview, today.shapes[0].text);
    assert.equal(single.anchor.objects.length, 1);
    await select(peer, 1, [0,2]);
    const picked = await command(peer,{action:'selection'});
    assert.match(picked.label, /第 2 页.*2 个对象/);
    assert.equal(picked.preview, [today.shapes[0].text, today.shapes[2].text].join('\n'));
    await select(peer, 5, []);
    await select(writer, 5, []);
    const newTitle = '本周验收进展';
    const newFooter = '青禾项目 · 仅限周会交流';
    const valid = [edit(today,0,newTitle),edit(today,2,newFooter)];
    const before = await view(writer);
    for (const [targets,ops,error] of [
        [[], valid, /INVALID_SCOPE/],
        [[picked.anchor], [valid[0], edit(archive,0,'不可误改历史记录')], /SCOPE_VIOLATION/],
        [[picked.anchor], [valid[0], edit(today,1,'不可误改正文')], /SCOPE_VIOLATION/],
        [[picked.anchor], [valid[0], {op:'duplicate_shape',slide:today.index,shapeId:today.shapes[0].id,expected:today.shapes[0].expected}], /SCOPE_VIOLATION/],
    ]) await assert.rejects(command(writer,{action:'exec',targets,ops}), error);
    assert.deepEqual(await view(writer), before);
    const edited = await command(writer,{action:'exec',targets:[picked.anchor],ops:valid});
    assert.equal(edited.complete,true);
    assert.deepEqual(edited.changes.map(c => [c.group,c.before,c.after]),[
        ['第 2 页',today.shapes[0].text,newTitle],['第 2 页',today.shapes[2].text,newFooter]]);
    assert.equal(edited.document.slides[1].shapes[1].text, today.shapes[1].text);
    assert.equal(edited.document.slides[5].shapes[0].text, archive.shapes[0].text);
    assert.equal(edited.document.slides[5].shapes[2].text, archive.shapes[2].text);
    await flush(writer);
    const saved = await snapshot(writer,'saved',javaHome);
    run('python3', ['-c', `from zipfile import ZipFile
import sys, xml.etree.ElementTree as ET

def texts(file, page):
    with ZipFile(file) as archive:
        tree = ET.fromstring(archive.read(f"ppt/slides/slide{page}.xml"))
    return [n.text for n in tree.iter("{http://schemas.openxmlformats.org/drawingml/2006/main}t")]

old, new = sys.argv[1:3]
a = texts(old, 2)
a[0], a[-1] = sys.argv[3:5]
assert texts(new, 2) == a, texts(new, 2)
for page in (1, 3, 4, 5, 6, 7, 8):
    assert texts(new, page) == texts(old, page), page
`, fixture, saved, newTitle, newFooter]);
    await writer.page.context().close();
    await peer.page.close();
    peer = await open();
    assert.equal((await command(peer,{action:'read'})).slides[1].shapes[0].text,newTitle);
    await select(peer,5,[]);
    const history = await view(peer);
    assert.deepEqual(await command(peer,{action:'locate',anchor:edited.changes[0].anchor}),{located:true});
    const located = await view(peer);
    assert.equal(located.slide,1);
    assert.equal(located.selected.length,1);
    assert.equal(located.modified,history.modified);
    assert.equal(located.history,history.history);
    assert.equal((await command(peer,{action:'selection'})).preview,newTitle);
    await peer.editor.evaluate(() => new Promise(resolve => window.editor.fUc(() =>
        requestAnimationFrame(() => requestAnimationFrame(resolve)))));
    report.paint = await peer.editor.evaluate(() => {
        const canvas = document.getElementById('id_viewer_overlay');
        const { data } = canvas.getContext('2d').getImageData(0,0,canvas.width,canvas.height);
        return { overlayDrawn:data.some((value,index) => index % 4 === 3 && value !== 0) };
    });
    assert.equal(report.paint.overlayDrawn,true,'Locate must draw visible selection handles');
    await peer.page.screenshot({ path:path.join(evidence,'located.png') });
    await assert.rejects(command(peer,{action:'locate',anchor:picked.anchor}), /ANCHOR_EXPIRED/);
    await peer.page.close();
    // SDK duplication allocates new drawing IDs; write two identical page bodies instead.
    const duplicates = path.join(evidence,'indistinguishable-pages.pptx');
    run('python3', ['-c', "from zipfile import ZipFile\nimport sys\nwith ZipFile(sys.argv[1]) as source, ZipFile(sys.argv[2], \"w\") as output:\n    for entry in source.namelist():\n        name = \"ppt/slides/slide6.xml\" if entry == \"ppt/slides/slide7.xml\" else entry\n        output.writestr(entry, source.read(name))", fixture, duplicates]);
    target.name = target.name.replace('.pptx','-identical-pages.pptx');
    report.ambiguousDocument = target.name;
    await upload(duplicates);
    peer = await open();
    await select(peer,5,[0]);
    const ambiguous = await command(peer,{action:'selection'});
    assert.equal(ambiguous.anchor.pageKey,null);
    await select(peer,6,[]);
    assert.deepEqual(await command(peer,{action:'locate',anchor:ambiguous.anchor}),{located:true});
    assert.equal((await view(peer)).slide,5);
    await peer.page.close();
    peer = await open();
    const copies = await command(peer,{action:'read'});
    assert.equal(copies.slides[5].shapes[0].text,copies.slides[6].shapes[0].text);
    await assert.rejects(command(peer,{action:'locate',anchor:ambiguous.anchor}), /ANCHOR_EXPIRED/);
    await assert.rejects(command(peer,{action:'exec',targets:[ambiguous.anchor],
        ops:[edit(copies.slides[5],0,'不可猜测页面')]}), /SCOPE_TARGET_EXPIRED/);
}

try {
    const javaHome = run('/usr/libexec/java_home', ['-v','1.8']);
    const credentials = JSON.parse(await fs.readFile(path.join(home,'credentials.json'),'utf8'));
    await api('/User/login.do', {userName:credentials.username,pwd:Buffer.from(credentials.password).toString('base64'),rememberMe:'0'});
    await (sdk ? symbolCase(javaHome) : collaborationCase(javaHome));
    report.passed = true;
} catch (error) {
    report.failure = error.stack;
    if (peer) await peer.page.screenshot({path:path.join(evidence,'failure.png')}).catch(() => {});
    throw error;
} finally {
    await fs.writeFile(path.join(evidence,'report.json'), JSON.stringify(report,null,2));
    await browser.close();
}
