import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';
import { createHash, randomUUID } from 'node:crypto';

// Exercise the actual screenshot worker against a real AI editor and inspect its rendered thumbnails.
const [output, fixture, workerFile] = process.argv.slice(2);
assert.ok(output && fixture, 'Usage: node test-presentation-thumbnails.mjs OUTPUT SOURCE_PPTX [WORKER_MJS]');
const root = path.resolve(new URL('../../', import.meta.url).pathname);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
await fs.mkdir(output, { recursive: true });
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'ppt-thumbnails-'));
const source = await fs.readFile(new URL('./docsys-ai/presentation.js', import.meta.url), 'utf8');
const base = 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'disposable-ppt-thumbnails-' + Date.now() + '.pptx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target:{ ...target }, sourceSHA256: createHash('sha256').update(source).digest('hex'),
    captures:[], scope: 'REAL_AI_EDITOR_WORKER_SCREENSHOTS_SAVE_REOPEN', passed: false };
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
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', target);
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST', aiTicket:ticket.ticket });
    const page = await context.newPage();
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
            customization:{autosave:true,compactHeader:true}, coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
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
    return { instance:String(Math.random()), page, plugin, editor: page.frames().find(frame => frame.url().includes('/presentationeditor/main/index.html')) };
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
    return peer.plugin.evaluate(request => window.docsysAI.command(request), { ...request, editorInstance:peer.instance, documentType: 'slide', imageKeys });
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


const workerSource = await fs.readFile(workerFile || new URL('../browser/office-worker.mjs',import.meta.url),'utf8');
report.workerHash = createHash('sha256').update(workerSource).digest('hex');
const sandbox = vm.createContext({createHash,randomUUID,Buffer,process,URL});
vm.runInContext(workerSource.replace(/^import .*;\n/gm,'').split('const input = readline.createInterface')[0]
    + '\nglobalThis.testWorker={execute,bind(p,b){page=p;plugin=b;documentType="slide";}};', sandbox);
let peer;
async function inspect(label) {
    const info=await peer.editor.evaluate(()=>{
        const t=window.editor.Ea.VR;
        return {page:window.editor.getCurrentPage()+1,pending:t.yzc,thumbnails:t.Io.slice(t.L$,t.K$+1).map(item=>{
            let ink=0;
            if(item.uN){const c=item.uN.image,pixels=c.getContext('2d').getImageData(0,0,c.width,c.height).data;
                for(let i=0;i<pixels.length;i+=4)if(pixels[i+3]&&Math.min(pixels[i],pixels[i+1],pixels[i+2])<220)ink++;}
            return {index:item.Zj,ready:!item.bkf&&!!item.uN&&item.uN.image.width===item.right-item.left&&item.uN.image.height===item.bottom-item.top,ink};
        })};
    });report.captures.push({label,...info});
}
async function screenshots(label) {
    sandbox.testWorker.bind(peer.page,peer.plugin);
    const capture=peer.page.screenshot.bind(peer.page);
    peer.page.screenshot=async options=>{await inspect(label);return capture(options);};
    try{
        const count=await peer.editor.evaluate(()=>window.editor.getCountPages());
        for(let page=1;page<=count;page++){
            const image=await sandbox.testWorker.execute({id:page,action:'screenshot',params:{page}});
            await fs.writeFile(path.join(evidence,label+'-'+String(page).padStart(2,'0')+'.png'),Buffer.from(image.png,'base64'));
        }
    }finally{peer.page.screenshot=capture;}
}
function independent(label){
    const expected=path.join(evidence,'expected.pptx');
    const generate=spawnSync('python3',['-c',[
        'import sys,zipfile,xml.etree.ElementTree as E',
        'with zipfile.ZipFile(sys.argv[1]) as z: data={n:z.read(n) for n in z.namelist()}',
        'r=E.fromstring(data["ppt/slides/slide1.xml"]); t=r.find(".//{http://schemas.openxmlformats.org/drawingml/2006/main}t")',
        'assert t.text=="青禾项目周报"; t.text="青禾项目　验收汇报"; data["ppt/slides/slide1.xml"]=E.tostring(r)',
        'with zipfile.ZipFile(sys.argv[2],"w") as z:',
        ' for n,b in data.items():z.writestr(n,b)'
    ].join(String.fromCharCode(10)),fixture,expected],{encoding:'utf8'});
    assert.equal(generate.status,0,generate.stderr);
    const result=spawnSync('python3',[path.join(root,'scripts/acceptance/office_journey_checks.py'),'--scenario','ppt-text',
        '--before',expected,'--after',path.join(evidence,label+'.pptx'),'--output',path.join(evidence,label+'-checks.json'),
        '--expect-original'],{encoding:'utf8'});
    assert.equal(result.status,0,result.stdout+result.stderr);
}
try {
    console.log('Evidence:',evidence);
    const credentials=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json'),'utf8'));
    await api('/User/login.do',{userName:credentials.username,pwd:Buffer.from(credentials.password).toString('base64'),rememberMe:'0'});
    const buffer=await fs.readFile(fixture);await fs.writeFile(path.join(evidence,'source.pptx'),buffer);
    const uploaded=await (await context.request.post(base+'/Doc/uploadDoc.do',{multipart:{reposId:'1',path:'',name:target.name,type:'1',size:String(buffer.length),uploadFile:{name:target.name,mimeType:'application/octet-stream',buffer}}})).json();assert.equal(uploaded.status,'ok');
    peer=await open();await screenshots('opened');const before=await snapshot(peer,'opened');independent('opened',true);
    const title=before.slides[0].shapes[0];
    const edit=await command(peer,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:title.id,expected:title.expected,text:'青禾项目　验收汇报'}]});
    assert.equal(edit.complete,true);await screenshots('edited');await snapshot(peer,'edited');independent('edited');
    await peer.page.close();
    for(let n=0;n<90;n++){
        let state;
        try { state=await api('/agent/office/document-state',{vid:1,path:'',name:target.name}); }
        catch(error){if(error.code!=='OFFICE_BUSY'||n===89)throw error;await new Promise(r=>setTimeout(r,500));continue;}
        if(state.repositoryUpdated&&state.editing.editors===0)break;
        assert.notEqual(n,89,'Repository save did not materialize');await new Promise(r=>setTimeout(r,500));
    }
    peer=await open();await screenshots('reopened');await snapshot(peer,'reopened');independent('reopened');
    assert.deepEqual(report.pageErrors || [], []);
    report.passed=report.captures.length===before.slides.length*3&&report.captures.every(c=>!c.pending&&c.thumbnails.length>0&&c.thumbnails.every(t=>t.ready&&t.ink>0));
    assert.equal(report.passed,true,'Screenshot captured pending or blank business-slide thumbnails');
} catch(error){report.error=error.stack;process.exitCode=1;console.error(error);}
finally{await save('report',report);await browser.close();console.log(JSON.stringify({passed:report.passed,captures:report.captures.length,evidence}));}
