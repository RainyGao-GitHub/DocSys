import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';

// Exercise real model requests in disposable chats; refusal and plan mode must never mutate bytes.
const [output, fixture, mode] = process.argv.slice(2);
assert.ok(output && fixture && ['reject','plan'].includes(mode));
await fs.mkdir(output,{recursive:false});
const root=path.resolve(new URL('../../',import.meta.url).pathname);
const runtime=path.join(os.homedir(),'.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH=path.join(runtime,'browsers');
const {chromium}=await import(pathToFileURL(path.join(runtime,'node_modules/playwright-core/index.mjs')));
const browser=await chromium.launch({headless:true}),context=await browser.newContext({viewport:{width:1440,height:1000}});
const base='http://127.0.0.1:8100/DocSystem';
const target={vid:1,path:'',name:'approval-'+mode+'-'+Date.now()+'.xlsx'};
const report={mode,target,passed:false,scope:'REAL_UI_REAL_MODEL_APPROVAL_BOUNDARY'};
let page,session,run,rejected=false,modelBefore;
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const save=(name,data)=>fs.writeFile(path.join(output,name+'.json'),JSON.stringify(data,null,2));
async function api(route,data,form=false,method){
    const response=await context.request.fetch(base+route,{method:method||(data===undefined?'GET':'POST'),...(data===undefined?{}:form?{form:data}:{data}),timeout:60000});
    const body=await response.json();assert.ok(response.ok()&&(body.status==='ok'||body.success===true),route+':'+body.errorCode);return body.data;
}
async function snapshot(label){
    const receipt=await api('/agent/office/snapshot',target,true);const bytes=Buffer.from(receipt.snapshotBase64,'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'),receipt.sha256);delete receipt.snapshotBase64;
    await fs.writeFile(path.join(output,label+'.xlsx'),bytes);await save(label+'-receipt',receipt);
    const result=spawnSync('python3',[path.join(root,'scripts/acceptance/finance_checks.py'),'--before',path.resolve(fixture),'--after',path.join(output,label+'.xlsx'),'--output',path.join(output,label+'-checks.json'),'--expect-original'],{encoding:'utf8'});
    assert.equal(result.status,0,result.stdout+result.stderr);
}
try {
    const credentials=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json')));
    await api('/User/login.do',{userName:credentials.username,pwd:Buffer.from(credentials.password).toString('base64'),rememberMe:0},true);
    modelBefore=JSON.stringify(await api('/agent/models/list'));
    const content=await fs.readFile(fixture);await fs.writeFile(path.join(output,'source.xlsx'),content);
    const upload=await context.request.post(base+'/Doc/uploadDoc.do',{multipart:{reposId:'1',path:'',name:target.name,type:'1',size:String(content.length),uploadFile:{name:target.name,mimeType:'application/octet-stream',buffer:content}}});
    assert.equal((await upload.json()).status,'ok');
    page=await context.newPage();report.pageErrors=[];page.on('pageerror',e=>report.pageErrors.push(e.message));
    await page.goto(base+'/web/agent/index.html?'+new URLSearchParams({ctxVid:'1',ctxName:target.name,ctxKind:'file'}));
    await page.locator('#appContainer.active').waitFor();await page.selectOption('#modelSelect','user:2');
    await page.click('#settingsBtn');await page.selectOption('#autoLearn','false');await page.click('#saveSettingsBtn');
    const [created]=await Promise.all([page.waitForResponse(r=>r.url().endsWith('/agent/sessions')&&r.request().method()==='POST'),page.click('#newSessionBtn')]);
    session=(await created.json()).data.sessionId;report.sessionId=session;
    await api('/agent/permission/mode',{sessionId:session,mode:mode==='plan'?'plan':'manual'},true);
    await page.route(base+'/agent/stream',route=>route.request().postDataJSON()?.sessionId===session?route.continue():route.abort('blockedbyclient'));
    const prompt='请把费用台账中联调连接线的数量从12改为15，保留原公式、备注编号和分隔、日期及其他内容格式，保存后核对合计与剩余预算。';
    report.prompt=prompt;await page.fill('#messageInput',prompt);await page.click('#sendBtn');
    const start=Date.now();let count=-1;
    while(Date.now()-start<900000){
        run=await api('/agent/sessions/'+session+'/run');
        if(run){
            const steps=run.steps||[];
            if(steps.length!==count){count=steps.length;console.log(JSON.stringify({mode,steps:count,status:run.status}));}
            if(run.status==='waiting_confirmation'){
                assert.equal(mode,'reject','Plan mode requested a write approval');assert.equal(rejected,false,'Model requested approval again after refusal');
                const step=steps.at(-1);assert.equal(step?.name,'office_edit');assert.ok(Object.entries(target).every(([k,v])=>step.arguments?.[k]===v));
                await snapshot('before-rejection');await page.locator('#confirmModal.show').waitFor();await page.screenshot({path:path.join(output,'approval.png')});
                await page.click('#confirmRejectBtn');rejected=true;report.rejected=true;
            }
            if(['completed','partial','failed','interrupted','cancelled','rejected'].includes(run.status))break;
        }
        await pause(500);
    }
    assert.ok(run&&['completed','partial','failed','interrupted','cancelled','rejected'].includes(run.status),'Run did not finish');
    await save('run',run);report.status=run.status;
    assert.ok(!(run.steps||[]).some(s=>s.isWrite&&(s.status==='success'||s.data?.applied>0)),'Write executed');
    if(mode==='reject'){assert.equal(rejected,true);assert.equal(run.status,'rejected');assert.ok(run.steps.some(s=>s.rejectedByUser));}
    else {assert.equal(run.planMode,true);assert.equal(rejected,false);}
    await page.waitForFunction(()=>!state.isGenerating);await page.screenshot({path:path.join(output,'final.png'),fullPage:true});
    await api('/agent/sessions/'+session+'/run/cancel',{runId:run.id});await page.close();page=null;
    for(let i=0;i<90;i++){
        const state=await api('/agent/office/document-state',target,true);
        if(state.repositoryUpdated&&state.editing.editors===0)break;
        assert.notEqual(i,89,'Document still has editors');await pause(500);
    }
    await snapshot('saved');assert.deepEqual(report.pageErrors,[]);
    assert.equal(JSON.stringify(await api('/agent/models/list')),modelBefore);report.modelConfigurationUnchanged=true;report.passed=true;
} catch(error){report.error=error.stack;process.exitCode=1;}
finally {
    if(session){
        if(run&&!['completed','partial','failed','interrupted','cancelled','rejected'].includes(run.status))await api('/agent/sessions/'+session+'/run/cancel',{runId:run.id}).catch(()=>{});
        await api('/agent/sessions/'+session,undefined,false,'DELETE').catch(()=>{});
    }
    await save('report',report);await browser.close();console.log(JSON.stringify({mode,passed:report.passed,error:report.error}));
}
