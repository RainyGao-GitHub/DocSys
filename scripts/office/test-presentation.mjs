import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';

const [instance, runtime] = process.argv.slice(2);
const repositoryId = 1;
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
assert.equal(info.base_url, 'http://127.0.0.1:8102/DocSystem');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-8102-'));
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const tmp = await fs.mkdtemp(path.join(os.tmpdir(), 'docsys-presentation-'));
const base = info.base_url;
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const name = 'presentation-focused-' + Date.now() + '.pptx';
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext();
let page, plugin;
async function api(route, form) {
    const result = await (await context.request.post(base + route, { form })).json();
    assert.equal(result.status, 'ok', route + ': ' + result.msgInfo);
    return result.data;
}
function java(tool, args) {
    const result = spawnSync(path.join(info.java_home, 'bin', tool), args, { encoding: 'utf8', timeout: 30000 });
    if (result.error || result.status !== 0) throw new Error(result.error?.message || result.stderr);
    return result.stdout;
}
async function open(asAI = false) {
    const target = { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST' };
    const participantContext = asAI ? await browser.newContext() : context;
    let link;
    if (asAI) {
        const ticket = await api('/Bussiness/getAIOfficeTicket.do', target);
        const reply = await (await participantContext.request.post(base + '/Bussiness/getDocOfficeLink.do', { headers:{'X-Requested-With':'XMLHttpRequest'},form:{...target,aiTicket:ticket.ticket} })).json();
        assert.equal(reply.status,'ok'); link=reply.data;
    } else link = await api('/Bussiness/getDocOfficeLink.do', target);
    const download = await context.request.get(new URL(link.fileLink, base + '/').href);
    console.log('Fixture download', download.status(), (await download.body()).length);
    page = await participantContext.newPage();
    page.on('response', async response => {
        if (response.status() >= 400) console.log('HTTP', response.status(), new URL(response.url()).pathname.replace(/downloadDoc.*/, 'downloadDoc/[redacted]'));
    });
    page.on('pageerror', error => console.error('PAGE:', error.message));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'config.json') return route.fulfill({ contentType:'application/json', body:JSON.stringify({ name: 'Presentation test', guid, variations: [{ description: 'Presentation test', url: 'index.html', icons:[], EditorsSupport: ['slide'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script><script src="presentation.js"></script>' });
        if (file === 'plugin.js') return route.fulfill({ contentType: 'text/javascript', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8') });
        if (file === 'presentation.js') {
            let source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js', import.meta.url), 'utf8');
            return route.fulfill({ contentType:'text/javascript',body:source });
        }
        return route.continue();
    });
    const config = { documentType: 'slide', type: 'desktop', width: '100%', height: '100%', document: { fileType: 'pptx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } }, editorConfig: { mode: 'edit', lang: 'en', user: { id: String(link.userId), name: link.realName || 'Presentation focused verification' }, callbackUrl: new URL(link.saveFileLink, base + '/').href, coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/presentation-focused.html', route => route.fulfill({ contentType: 'text/html', body: '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script>' }));
    await page.goto(base + '/presentation-focused.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 }).catch(async error => {
        console.log(await Promise.all(page.frames().map(async frame => ({path:new URL(frame.url()).pathname,text:(await frame.locator('body').innerText()).slice(-1800)}))));
        throw error;
    });
    for (let i = 0; i < 100; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) return;
        await page.waitForTimeout(100);
    }
    console.log(page.frames().map(frame => new URL(frame.url()).pathname));
    throw new Error('PLUGIN_NOT_READY');
}
async function lockCases() {
    const human = {page,plugin};
    human.editor=page.frames().find(frame=>frame.url().includes('/presentationeditor/main/index.html'));
    await open(true);
    const ai = {page,plugin,editor:page.frames().find(frame=>frame.url().includes('/presentationeditor/main/index.html'))};
    const report = { sourceHash:createHash('sha256').update(await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js',import.meta.url))).digest('hex'), cases:[] };
    async function invoke(peer, request) {
        try { return {result:await peer.plugin.evaluate(request=>window.docsysAI.command(request),{documentType:'slide',...request}),receiptAt:Date.now()}; }
        catch(error) {return {error:error.message,receiptAt:Date.now()};}
    }
    async function read(peer) { const result=await invoke(peer,{action:'read'});assert.ok(result.result,result.error);return result.result.slides[0].shapes; }
    async function trace(peer, delay=0) {
        await peer.editor.evaluate(delay=>{
            const api=window.g_asc_plugins.api, native=api.GetPresentation().$D;
            window.lockTrace=[];window.lockDelay=delay;
            if(window.lockInstrumented)return;window.lockInstrumented=true;
            const request=api.pl.m4b;
            api.pl.m4b=function(blocks,callback){
                window.lockTrace.push({event:'request',at:Date.now(),blocks});
                const send=()=>request.call(this,blocks,function(result){window.lockTrace.push({event:'callback',at:Date.now(),granted:!!result.lock,error:!!result.error});callback?.(result);});
                if(window.lockDelay)setTimeout(send,window.lockDelay);else send();
            };
            const history=native.Nga,undo=native.Fra;
            native.Nga=function(){window.lockTrace.push({event:'history',at:Date.now()});return history.apply(this,arguments);};
            native.Fra=function(){window.lockTrace.push({event:'global-undo',at:Date.now()});return undo.apply(this,arguments);};
        },delay);
    }
    async function events(peer) { return peer.editor.evaluate(()=>({events:window.lockTrace,mode:{t9:AscCommon.Gd.t9,fast:AscCommon.Gd.pA},locks:window.g_asc_plugins.api.GetPresentation().$D.Le[0].rg.Kc.slice(0,2).map(s=>s.cg.ea)})); }
    try {
        await trace(ai,500);await trace(human);
        const shape=(await read(ai))[0];
        const receipt=await invoke(ai,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:shape.id,expected:shape.expected,text:'AI lock confirmation'}]});
        await page.waitForTimeout(800);
        report.cases.push({name:'delayed-real-server-confirmation',receipt:{...receipt,result:receipt.result&&{applied:receipt.result.applied,results:receipt.result.results}},trace:await events(ai),text:(await read(ai))[0].text});
        await trace(ai);
        const changed=(await read(ai))[0];
        const formatted=await invoke(ai,{action:'exec',ops:[{op:'set_shape_text_format',slide:0,shapeId:changed.id,expected:changed.expected,bold:true,size:32,color:'#123456',alignment:'center'}]});
        assert.equal(formatted.result?.complete,true);
        await trace(ai,500);await trace(human);
        const a=(await read(ai))[1],h=(await read(human))[1];
        const racing=invoke(ai,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:a.id,expected:a.expected,text:'AI competing'}]});
        await ai.editor.waitForFunction(()=>window.lockTrace.some(e=>e.event==='request'));
        const winner=await invoke(human,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:h.id,expected:h.expected,text:'Human competing'}]});
        const loser=await racing;
        await page.waitForTimeout(1000);
        report.cases.push({name:'same-shape-race',ai:{error:loser.error,applied:loser.result?.applied,results:loser.result?.results,receiptAt:loser.receiptAt},human:{error:winner.error,applied:winner.result?.applied},trace:await events(ai),humanTrace:await events(human),aiText:(await read(ai))[1].text,humanText:(await read(human))[1].text});
        const grant=report.cases[0].trace.events.find(e=>e.event==='callback'&&e.granted);
        assert.ok(grant);
        assert.ok(report.cases[0].trace.events.filter(e=>e.event==='history').every(e=>e.at>=grant.at));
        assert.ok(report.cases[0].receipt.receiptAt>=grant.at);
        assert.equal(loser.result?.applied,0);
        assert.equal(loser.result?.results[0].code,'CONFLICT');
        assert.equal(report.cases[1].aiText,'Human competing');
        assert.equal(report.cases[1].humanText,'Human competing');
        assert.ok(!report.cases[1].trace.events.some(e=>e.event==='history'||e.event==='global-undo'));
        // Select and enter text edit using the actual human page, then keep that selection active.
        await page.waitForTimeout(600);
        await trace(human);await trace(ai,500);
        await human.page.bringToFront();
        await human.editor.locator('#area_id').focus();
        await human.page.keyboard.press('Escape');await human.page.keyboard.press('Escape');
        const overlay=human.editor.locator('#id_viewer_overlay'),box=await overlay.boundingBox();
        const dimensions=await human.editor.evaluate(()=>{const p=window.g_asc_plugins.api.GetPresentation().$D;return {w:p.YA()*72/25.4,h:p.xC()*72/25.4};});
        const scale=Math.min((box.width-32)/dimensions.w,(box.height-32)/dimensions.h);
        await overlay.dblclick({position:{x:(box.width-dimensions.w*scale)/2+80*scale,y:(box.height-dimensions.h*scale)/2+155*scale}});
        await human.page.waitForTimeout(350);
        await human.page.keyboard.press('End');
        const stale=(await read(ai))[0];
        const naturalPending=invoke(ai,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:stale.id,expected:stale.expected,text:'Must not replace concurrent typing'}]});
        await ai.editor.waitForFunction(()=>window.lockTrace.some(e=>e.event==='request'));
        await human.page.keyboard.type(' HUMAN_LOCK',{delay:20});
        const naturalReceipt=await naturalPending;
        let naturalHuman,naturalAI;
        for(let attempt=0;attempt<60;attempt++) {
            naturalHuman=(await read(human))[0].text;naturalAI=(await read(ai))[0].text;
            if(naturalHuman===naturalAI&&naturalHuman.includes('HUMAN_LOCK'))break;
            await human.page.waitForTimeout(50);
        }
        const staleAfterSync=await invoke(ai,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:stale.id,expected:stale.expected,text:'Must not replace synchronized typing'}]});
        report.cases.push({name:'natural-keyboard-during-lock-wait',receipt:{error:naturalReceipt.error,applied:naturalReceipt.result?.applied,results:naturalReceipt.result?.results},staleAfterSync:{error:staleAfterSync.error,applied:staleAfterSync.result?.applied,results:staleAfterSync.result?.results},trace:await events(ai),humanText:naturalHuman,aiText:naturalAI});
        assert.equal(naturalHuman,naturalAI);assert.ok(naturalAI.includes('HUMAN_LOCK'));assert.ok(!naturalAI.includes('Must not'));
        assert.equal(naturalReceipt.result?.applied,0);assert.equal(naturalReceipt.result?.results[0].code,'CONFLICT');
        assert.equal(staleAfterSync.result?.applied,0);assert.equal(staleAfterSync.result?.results[0].code,'CONFLICT');
        assert.ok(!report.cases[2].trace.events.some(e=>e.event==='history'||e.event==='global-undo'));
        await trace(ai);await trace(human);
        // Fast mode releases typing locks quickly. Hold a real server lock while the UI stays in text edit.
        const humanHeld=await human.editor.evaluate(async()=>{
            const api=window.g_asc_plugins.api,p=api.GetPresentation().$D,s=p.Le[0],shape=s.rg.Kc[0];
            let value=api.pl.lm.pM[shape.Ya];
            if(!value||value.state!==2) {
                value=await new Promise(resolve=>api.pl.m4b([{type:1,slideId:s.Yna.Ib(),objId:shape.Ib(),guid:shape.Ib()}],resolve));
                if(!value.lock)throw Error('HUMAN_LOCK_DENIED');
            }
            return {serverState:api.pl.lm.pM[shape.Ya].state,shapeId:shape.Ya,editing:!!s.An.vj()};
        });
        const live=(await read(ai))[0];
        const held=await events(human);
        const denied=await invoke(ai,{action:'exec',ops:[{op:'set_shape_text',slide:0,shapeId:live.id,expected:live.expected,text:'Must not overwrite human lock'}]});
        report.cases.push({name:'human-keyboard-selection-lock',humanHeld,humanTrace:held,aiTrace:await events(ai),receipt:{error:denied.error,applied:denied.result?.applied,results:denied.result?.results},humanText:(await read(human))[0].text,aiText:(await read(ai))[0].text});
        assert.ok(report.cases[3].humanText.includes('HUMAN_LOCK'),'Human keyboard must edit the intended shape');
        assert.equal(humanHeld.serverState,2);assert.equal(humanHeld.editing,true);
        assert.match(denied.error||'',/CONFLICT_OR_BUSY/);
        assert.equal(report.cases[3].humanText,report.cases[3].aiText);
        assert.ok(!report.cases[3].aiTrace.events.some(e=>e.event==='history'||e.event==='global-undo'));
        console.log(JSON.stringify(report));
    } finally {
        await fs.writeFile(path.join(tmp,'locks.json'),JSON.stringify(report,null,2));
        console.log('Lock evidence:',path.join(tmp,'locks.json'));
        await ai.page.close();await human.page.close();
    }
}
async function command(request) {
    return plugin.evaluate(request => Promise.race([window.docsysAI.command(request), new Promise((_, reject) => setTimeout(() => reject(Error('COMMAND_TIMEOUT')), 15000))]), { ...request, documentType: 'slide' });
}
try {
    const classpath = path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*');
    const source = 'import org.apache.poi.xslf.usermodel.*;import java.awt.geom.Rectangle2D;import java.io.*;public class PresentationFixture{public static void main(String[] a)throws Exception{try(XMLSlideShow p=new XMLSlideShow()){XSLFSlide s=p.createSlide();for(String t:new String[]{"Original 中文 😀","Human untouched"}){XSLFTextBox b=s.createTextBox();b.setAnchor(new Rectangle2D.Double(40,40+s.getShapes().size()*100,500,80));b.clearText();XSLFTextParagraph para=b.addNewTextParagraph();XSLFTextRun r=para.addNewTextRun();r.setText(t);r.setFontFamily("Arial");r.setFontSize(20.0);XSLFTextRun tail=para.addNewTextRun();tail.setText(" mixed");tail.setBold(true);tail.setItalic(true);tail.setFontFamily("Arial");tail.setFontSize(24.0);}s.createTable(1,1);try(OutputStream o=new FileOutputStream(a[0])){p.write(o);}}}}';
    await fs.writeFile(path.join(tmp, 'PresentationFixture.java'), source);
    java('javac', ['-encoding', 'UTF-8', '-cp', classpath, '-d', tmp, path.join(tmp, 'PresentationFixture.java')]);
    java('java', ['-cp', tmp + ':' + classpath, 'PresentationFixture', path.join(tmp, 'fixture.pptx')]);
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const buffer = await fs.readFile(path.join(tmp, 'fixture.pptx'));
    const uploaded = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(repositoryId), path: '', name, type: '1', size: String(buffer.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.presentationml.presentation', buffer } } })).json();
    assert.equal(uploaded.status, 'ok', 'fixture upload: ' + uploaded.msgInfo);
    await open();
    if(process.env.PRESENTATION_LOCK_TEST) {
        await lockCases();
    } else {
        const first = await command({ action: 'read' });
        assert.ok(first.fonts.includes('Liberation Sans'));
        const initial = first.slides[0].shapes[0];
        assert.equal(first.slides[0].shapes[2].unsupported,true);
        assert.ok(!Object.hasOwn(first.slides[0].shapes[2],'expected'));
        assert.ok(initial.text.includes('Original 中文 😀'));
        assert.match(initial.expected,/^pptx-v1:[0-9a-f]{64}$/);
        assert.ok(!JSON.stringify(first).includes('binary'));
        const target = shape => ({slide:0,shapeId:shape.id,expected:shape.expected});
        const read = async () => (await command({action:'read'})).slides[0].shapes;
        const exec = async op => command({action:'exec',ops:[op]});
        const textChange = await exec({op:'set_shape_text',...target(initial),text:'AI 中文 😀\nSecond line'});
        assert.equal(textChange.complete,true,JSON.stringify(textChange));
        let shapes = await read();
        assert.equal(shapes[0].text,'AI 中文 😀\nSecond line');
        const formatted = await exec({op:'set_shape_text_format',...target(shapes[0]),bold:true,italic:true,font:'Liberation Sans',size:30,color:'#2468AC',alignment:'center'});
        assert.equal(formatted.complete,true,JSON.stringify(formatted));
        shapes = await read();
        assert.equal(shapes[0].paragraphs[0].alignment,'center');
        assert.ok(shapes[0].paragraphs.every(p=>p.runs.every(r=>r.format.bold&&r.format.size===30&&r.format.color==='#2468ac')));
        const conflict = await exec({op:'set_shape_text',...target(initial),text:'stale'});
        assert.equal(conflict.results[0].code,'CONFLICT');
        const other = await exec({op:'set_shape_text',...target(shapes[1]),text:'Human preserved'});
        assert.equal(other.complete,true);
        const editor = page.frames().find(frame=>frame.url().includes('/presentationeditor/main/index.html'));
        await editor.locator('#area_id').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(1500);
        await page.close();
        const leftAt=Date.now();
        java('javac',['-encoding','UTF-8','-cp',classpath,'-d',tmp,new URL('../acceptance/OfficeSheetsSlidesProbe.java',import.meta.url).pathname]);
        for (let attempt=0;attempt<45;attempt++) {
            const link=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
            const saved=await context.request.get(new URL(link.fileLink,base+'/').href);
            const persisted=path.join(tmp,'persisted.pptx');await fs.writeFile(persisted,await saved.body());
            const poi=JSON.parse(java('java',['-cp',tmp+':'+classpath,'OfficeSheetsSlidesProbe','read',persisted]));
            const title=poi.slides[0][0];
            if(title.text==='AI 中文 😀\nSecond line' && poi.slides[0][1].text==='Human preserved'
                && title.paragraphs.every(p=>p.alignment==='center'&&p.runs.filter(r=>r.text).every(r=>r.bold&&r.italic&&r.font==='Liberation Sans'&&r.size===30&&r.color==='#2468ac'))) {
                await fs.writeFile(path.join(tmp,'persisted-poi.json'),JSON.stringify(poi,null,2));break;
            }
            if(attempt===44)throw Error('PERSISTED_FILE_UNCHANGED');
            await new Promise(resolve=>setTimeout(resolve,1000));
        }
        await new Promise(resolve=>setTimeout(resolve,Math.max(0,26000-(Date.now()-leftAt))));
        await open();
        shapes = await read();
        await fs.writeFile(path.join(tmp,'reopened.json'),JSON.stringify(shapes,null,2));
        assert.equal(shapes[0].text,'AI 中文 😀\nSecond line');
        assert.equal(shapes[0].paragraphs[0].alignment,'center');
        assert.ok(shapes[0].paragraphs.every(p=>p.runs.every(r=>r.format.bold&&r.format.size===30&&r.format.color==='#2468ac')));
        assert.equal(shapes[1].text,'Human preserved');
        const batched = await command({action:'exec',ops:[{op:'set_shape_text',...target(shapes[0]),text:'First applied'},{op:'set_shape_text',...target(shapes[0]),text:'Stale second'},{op:'set_shape_text',...target(shapes[1]),text:'Skipped third'}]});
        assert.equal(batched.applied,1);
        assert.deepEqual(batched.results.map(r=>r.status),['applied','failed','skipped']);
        assert.equal((await read())[1].text,'Human preserved');
        shapes = await read();
        const font = await exec({op:'set_shape_text_format',...target(shapes[0]),font:'Liberation Sans',italic:true});
        assert.equal(font.complete,true);
        const fresh = await exec({op:'set_shape_text',...target((await read())[0]),text:'Before reopen'});
        assert.equal(fresh.complete,true);
        assert.equal((await read())[0].text,'Before reopen');
        const frame = page.frames().find(frame=>frame.url().includes('/presentationeditor/main/index.html'));
        await frame.locator('#area_id').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(1500);
        await page.close();
        const finalLeftAt=Date.now();
        for(let attempt=0;attempt<45;attempt++) {
            const link=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
            const saved=await context.request.get(new URL(link.fileLink,base+'/').href);
            const persisted=path.join(tmp,'final-persisted.pptx');await fs.writeFile(persisted,await saved.body());
            const poi=JSON.parse(java('java',['-cp',tmp+':'+classpath,'OfficeSheetsSlidesProbe','read',persisted]));
            if(poi.slides[0][0].text==='Before reopen') {
                await fs.writeFile(path.join(tmp,'final-persisted-poi.json'),JSON.stringify(poi,null,2));break;
            }
            if(attempt===44)throw Error('FINAL_PERSISTED_TEXT_MISMATCH');
            await new Promise(resolve=>setTimeout(resolve,1000));
        }
        await new Promise(resolve=>setTimeout(resolve,Math.max(0,26000-(Date.now()-finalLeftAt))));
        await open();
        const reopened = (await read())[0];
        console.log('Reopen identity:',JSON.stringify({before:fresh.results[0].shapeId,after:reopened.id}));
        assert.equal(reopened.text,'Before reopen');
        await fs.writeFile(path.join(tmp,'result.json'),JSON.stringify({passed:true,sourceHash:createHash('sha256').update(await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js',import.meta.url))).digest('hex'),checks:['Unicode and mixed run formatting','all format fields','unsupported shape','POI saved before reopen and 26s leave','preserved unrelated changes','stale conflict','stop first failure','second POI saved text before reopen']},null,2));
        console.log('Focused result:',path.join(tmp,'result.json'));
        console.log('PASS: real SDK Unicode read/text/format/unsupported shape/stale conflict/preserved unrelated text/stop first failure/save and reopen');
    }
} finally {
    await browser.close();
}
