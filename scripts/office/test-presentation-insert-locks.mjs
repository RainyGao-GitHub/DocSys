import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import readline from 'node:readline';
import { spawn, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';

// ADAPTER_JS selects the route-local implementation; SOURCE_PPTX is a copied input.
// Without SOURCE_PPTX, generate the business fixture with OfficeJourneyFixture.
const [outputArg, adapterArg, sourcePptxArg] = process.argv.slice(2);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const adapterPath = adapterArg || new URL('./docsys-ai/presentation.js', import.meta.url);
assert.ok(outputArg, 'Usage: node test-presentation-insert-locks.mjs OUTPUT [ADAPTER_JS] [SOURCE_PPTX]');
const info = { base_url: 'http://127.0.0.1:8100/DocSystem' };
info.java_home = spawnSync('/usr/libexec/java_home', ['-v', '1.8'], { encoding: 'utf8' }).stdout.trim();
const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
const users = { admin: { name: credentials.username, password: credentials.password } };
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
await fs.mkdir(path.resolve(outputArg),{recursive:true});
const tmp = await fs.mkdtemp(path.join(path.resolve(outputArg), 'ppt-insert-locks-'));
const base = info.base_url;
const name = 'disposable-ppt-insert-locks-' + Date.now() + '.pptx';
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext();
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
// Route-local code and newly generated repository documents only; no deployment or model mocks.
const report = { name, sourceHash: createHash('sha256').update(await fs.readFile(adapterPath)).digest('hex'), checks: [], calls:[], passed: false };
let worker, sequence=0;
const pending=new Map();
function call(action,params={}) { return new Promise((resolve,reject)=>{
    const id=++sequence,timer=setTimeout(()=>reject(Error('WORKER_TIMEOUT')),65000);
    pending.set(id,result=>{clearTimeout(timer);resolve(result);});
    worker.stdin.write(JSON.stringify({id,action,params})+'\n');
}); }
async function command(request) {
    const {action,...params}=request,reply=await call(action,params);
    report.calls.push({action,success:reply.success,code:reply.code,data:reply.data});
    if(!reply.success)throw Error(reply.code);
    return reply.data;
}
try {
    console.log('Evidence:',tmp);
    const classpath = path.resolve('WebRoot/WEB-INF/lib/*');
    if (sourcePptxArg) await fs.copyFile(sourcePptxArg,path.join(tmp,'source.pptx'));
    else {
        java('javac',['-encoding','UTF-8','-cp',classpath,'-d',tmp,new URL('../acceptance/OfficeJourneyFixture.java',import.meta.url).pathname]);
        java('java',['-Djava.awt.headless=true','-cp',tmp+':'+classpath,'OfficeJourneyFixture','pptx',path.join(tmp,'source.pptx')]);
    }
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const buffer=await fs.readFile(path.join(tmp,'source.pptx'));
    const uploaded=await (await context.request.post(base+'/Doc/uploadDoc.do',{multipart:{reposId:'1',path:'',name,type:'1',size:String(buffer.length),uploadFile:{name,mimeType:'application/vnd.openxmlformats-officedocument.presentationml.presentation',buffer}}})).json();
    assert.equal(uploaded.status,'ok');
    const source=await fs.readFile(adapterPath,'utf8');
    const traced=source.replace('var presentation = Api.GetPresentation(), native = presentation.$D;',
        'var presentation = Api.GetPresentation(), native = presentation.$D; if (!native.docsysTrace) { native.docsysTrace=true; var mapImages=native.aDa; native.aDa=function(map){ console.error("PPT_IMAGES",JSON.stringify(map),"saved",AscCommon.History.Sqb); return mapImages.call(this,map); }; }');
    const diagnosed=traced.replace("function fail(code) { throw new Error(code); }", 
        "function fail(code) { if(code === 'CONFLICT_OR_BUSY') console.error('PPT_BUSY',new Error().stack,JSON.stringify({editable:native.vL(),globalLock:AscCommon.Gd.Wra(),transport:Api.pl.lm.Nfb(),slides:native.Le.map(s=>({id:s.Ya,lock:s.Yna.cg.ea,shapes:s.rg.Kc.map(x=>({id:x.Ya,lock:x.cg.ea,held:Api.pl.lm.pM[x.Ya]}))}))})); throw new Error(code); }")
        .replace("if (!result || !result.lock || result.error) { finish('CONFLICT_OR_BUSY');", "console.error('PPT_GRANT',JSON.stringify({block:item.block,result:result})); if (!result || !result.lock || result.error) { finish('CONFLICT_OR_BUSY');");
    const workerSource=(await fs.readFile(new URL('../browser/office-worker.mjs',import.meta.url),'utf8'))
        .replace("from 'playwright-core'",'from '+JSON.stringify(pathToFileURL(path.join(runtime,'node_modules/playwright-core/index.mjs')).href))
        .replace('page = await context.newPage();', 'page = await context.newPage(); page.on("console",msg=>process.stderr.write(msg.text()+"\\n"));')
        .replace('await page.goto(editorUrl);', () => 'await page.route(pluginRoot+"presentation.js*",route=>route.fulfill({contentType:"text/javascript",body:'+JSON.stringify(diagnosed)+'})); await page.goto(editorUrl);');
    const workerPath=path.join(tmp,'office-worker.mjs'); await fs.writeFile(workerPath,workerSource);
    worker=spawn(path.join(runtime,'bin/node'),[workerPath],{env:{...process.env,PLAYWRIGHT_BROWSERS_PATH:path.join(runtime,'browsers')}});
    const workerLog=await fs.open(path.join(tmp,'worker.log'),'w'); worker.stderr.on('data',bytes=>workerLog.write(bytes)); worker.on('exit',()=>{for(const cb of pending.values())cb({success:false,code:'WORKER_EXITED'});pending.clear();});
    readline.createInterface({input:worker.stdout}).on('line',line=>{const reply=JSON.parse(line);pending.get(reply.id)?.(reply);pending.delete(reply.id);});
    const ticket=await api('/Bussiness/getAIOfficeTicket.do',{reposId:1,path:'',name});
    assert.equal((await call('open',{baseUrl:base,reposId:1,path:'',name,ticket:ticket.ticket})).success,true);
    const initial=await command({action:'read'});
    report.failedFont=await command({action:'exec',ops:[{op:'insert_slide',afterSlideId:initial.slides[0].id,
        expected:initial.structureExpected,title:'目录',body:'本周进展\n费用概览\n风险与应对\n下周安排',font:'Calibri'}]});
    assert.equal(report.failedFont.results[0].code,'FONT_NOT_AVAILABLE');
    const inserted=await command({action:'exec',ops:[{op:'insert_slide',afterSlideId:initial.slides[0].id,
        expected:initial.structureExpected,title:'目录',body:'本周进展\n费用概览\n风险与应对\n下周安排',font:'Carlito',titleSize:30,bodySize:26,titleColor:'#243746',bodyColor:'#243746'}]});
    assert.equal(inserted.complete,true);
    const beforeDelete=await command({action:'read'}), obsolete=beforeDelete.slides.find(s=>s.shapes.some(x=>x.text==='已取消的旧方案'));
    const deleted=await command({action:'exec',ops:[{op:'delete_slide',slideId:obsolete.id,expected:obsolete.expected}]});
    assert.equal(deleted.complete,true);
    const duplicated=(await command({action:'read'})).slides.filter(s=>s.shapes.some(x=>x.text==='本周进展')).at(-1);
    assert.equal((await command({action:'exec',ops:[{op:'delete_slide',slideId:duplicated.id,expected:duplicated.expected}]})).complete,true);
    assert.equal((await call('flush')).success,true);
    report.screenshot=await call('screenshot',{page:2});
    assert.equal(report.screenshot.success,true);
    await fs.writeFile(path.join(tmp,'after-delete.png'),Buffer.from(report.screenshot.data.png,'base64'));
    delete report.screenshot.data.png;
    const live=await command({action:'read'}), slide=live.slides.find(s=>s.id===inserted.results[0].slideId), shape=slide.shapes[1];
    try {
        report.edit=await command({action:'exec',ops:[{op:'set_shape_text',slide:slide.index,shapeId:shape.id,expected:shape.expected,
            text:'01 本周进展\n02 费用概览\n03 风险与应对\n04 下周安排'}]});
        assert.equal(report.edit.complete,true);
    } catch(error) { report.editError=error.message; throw error; }
    const reread=await command({action:'read'}), heading=reread.slides[1].shapes[0];
    report.geometry=await command({action:'exec',ops:[{op:'set_shape_geometry',slide:1,shapeId:heading.id,expected:heading.expected,x:48,y:34,width:864,height:64}]});
    assert.equal(report.geometry.complete,true);
    const stale=await command({action:'exec',ops:[{op:'set_shape_text',slide:slide.index,shapeId:shape.id,expected:shape.expected,text:'Must not replace fresh text'}]});
    assert.equal(stale.complete,false); assert.equal(stale.results[0].code,'CONFLICT');
    report.finalDocument=await command({action:'read'});
    assert.equal(report.finalDocument.slideCount,7);
    assert.equal(report.finalDocument.slides[1].shapes[1].text,'01 本周进展\n02 费用概览\n03 风险与应对\n04 下周安排');
    for (const kept of initial.slides.filter(s=>s.index!==2 && s.index!==5)) {
        const after=report.finalDocument.slides.find(s=>s.id===kept.id);
        assert.deepEqual(after.shapes,kept.shapes,'Unrelated slide content and formatting must be preserved');
    }
    for (let repeat=0;repeat<3;repeat++) {
        assert.equal((await call('flush')).success,true);
        const screenshot=await call('screenshot',{page:2}); assert.equal(screenshot.success,true);
        await fs.writeFile(path.join(tmp,'after-edit-'+repeat+'.png'),Buffer.from(screenshot.data.png,'base64'));
    }
    const afterScreenshots=await command({action:'read'});
    assert.deepEqual(afterScreenshots,report.finalDocument,'Screenshots must not mutate the document');
    const continued=await command({action:'exec',ops:[{op:'set_shape_text',slide:1,shapeId:afterScreenshots.slides[1].shapes[1].id,expected:afterScreenshots.slides[1].shapes[1].expected,text:'01 本周进展\n02 费用概览\n03 风险与应对\n04 下周安排'}]});
    assert.equal(continued.complete,true);
    report.checks=['insert + two noncontiguous deletes','autosave then screenshot then edit new text and geometry','stale expectation rejected','unrelated text/geometry/styles/image hashes/table cells preserved','three saved screenshots do not mutate document','continue editing after screenshots'];
    report.passed=true;
    console.log(JSON.stringify({passed:true,checks:report.checks,evidence:tmp}));
} catch(error) { report.error=error.message;process.exitCode=1;console.error(error); }
finally {
    await fs.writeFile(path.join(tmp,'result.json'),JSON.stringify(report,null,2));
    if(worker && worker.exitCode===null){await call('close');worker.stdin.end();}
    await browser.close();
}
