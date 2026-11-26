import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';

const [priorFile,output,filter='all',suffix='']=process.argv.slice(2);
assert.ok(priorFile&&output);await fs.mkdir(output,{recursive:true});
const prior=JSON.parse(await fs.readFile(priorFile));
const runtime=path.join(os.homedir(),'.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH=path.join(runtime,'browsers');
const {chromium}=await import(pathToFileURL(path.join(runtime,'node_modules/playwright-core/index.mjs')));
const browser=await chromium.launch({headless:true});const context=await browser.newContext({viewport:{width:1440,height:1000}});if(process.argv.includes('--local-page'))await context.route('**/web/agent/index.html?**',async route=>route.fulfill({contentType:'text/html',body:await fs.readFile(new URL('../../WebRoot/web/agent/index.html',import.meta.url))}));
const base='http://127.0.0.1:8100/DocSystem',results=[];
const save=(name,value)=>fs.writeFile(path.join(output,name),JSON.stringify(value,null,2));
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const terminal=['completed','partial','failed','cancelled','rejected','interrupted'];
async function api(route,data,form=false){const r=await context.request.fetch(base+route,{method:data===undefined?'GET':'POST',...(data===undefined?{}:form?{form:data}:{data})});const j=await r.json();assert.ok(r.ok()&&(j.success||j.status==='ok'),route);return j.data;}
async function open(item){const p=await context.newPage();await p.goto(base+'/web/agent/index.html?'+new URLSearchParams({ctxVid:'1',ctxName:item.folder,ctxKind:'dir'}));await p.locator('#appContainer.active').waitFor();const chat=p.locator('.session-item[data-id="'+item.sessionId+'"]');await chat.waitFor({state:'attached'});if(!(await chat.getAttribute('class')).includes('active')){await p.click('#sessionToggleBtn');await chat.click();}await p.waitForFunction(id=>state.sessionId===id&&!state.isSessionChanging,item.sessionId);return p;}
async function file(item,name){const d=await api('/Doc/getDoc.do',{reposId:1,path:item.folder+'/',name,docType:1},true);return fs.readFile(path.join(d.localRootPath,d.path,d.name),'utf8');}
async function runTask(item,p,prompt,outputs,queued){
 const old=await api('/agent/sessions/'+item.sessionId+'/run');await p.fill('#messageInput',prompt);await p.click('#sendBtn');let run,firstId,queueSent=false;const approvals=new Set();const start=Date.now();
 while(Date.now()-start<600000){run=await api('/agent/sessions/'+item.sessionId+'/run');if(run&&run.id!==old?.id){
  firstId ||= run.id;
  if(queued&&!queueSent&&run.status==='waiting_confirmation'){
   await p.click('#confirmSteerBtn');await p.selectOption('#runInputMode','queue');await p.fill('#messageInput',queued);await p.click('#sendBtn');
   await p.waitForFunction(()=>state.messages.some(m=>m.inputs?.some(i=>i.mode==='queue'&&i.status==='pending')));queueSent=true;await p.reload();await p.locator('#appContainer.active').waitFor();await p.waitForFunction(id=>state.sessionId===id,item.sessionId);
  }
  if(run.status==='waiting_confirmation'&&!approvals.has(run.confirmation.confirmToken)){
   const s=run.steps.at(-1),a=s.arguments||{};const ok=['write_office','office_edit'].includes(s.name)&&a.vid===1&&a.path===item.folder+'/'&&outputs.includes(a.name);
   await p.locator('#confirmModal.show').waitFor();await p.click(ok?'#confirmApproveBtn':'#confirmRejectBtn');approvals.add(run.confirmation.confirmToken);assert.ok(ok,'Unexpected write '+s.name);
  }
  if(terminal.includes(run.status)&&(!queued||queueSent&&run.id!==firstId))break;
 }await pause(500);}
 await save(item.id+'-run.json',run);assert.equal(run.status,'completed');if(queued)assert.ok(queueSent&&run.id!==firstId);
 await p.waitForFunction(()=>!state.isGenerating);await p.screenshot({path:path.join(output,item.id+'-chat.png'),fullPage:true,animations:'disabled'});return run;
}
try{
 const c=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json')));await api('/User/login.do',{userName:c.username,pwd:Buffer.from(c.password).toString('base64'),rememberMe:'0'},true);
 const tasks=[{id:'office',name:'正式会议纪要.docx',prompt:'请根据最终会议纪要，在同一文件夹新建“正式会议纪要.docx”，用于内部发送。标题居中，正文分为会议结论、行动表和下次会议。行动表要有事项、最终负责人和日期，采用会后更正信息。预算、验收日期和测试截图要求都要保留，排版清楚。保存后检查。'},
 {id:'merchant',name:'采购测算.xlsx',prompt:'请根据原始采购需求和三家报价，在同一文件夹新建“采购测算.xlsx”。每家一行，列出显示器单价、数量、扩展坞单价、数量、税率、运费、含税总价、交期、保修和是否合格。含税总价要用公式计算，含税报价不要重复加税；另列预算和推荐乙方案的预算余额，也用公式计算。金额保留两位小数，表头清楚。保存后检查。'}];
 for(const task of tasks.filter(t=>filter==='all'||t.id===filter)){
  const originalName=task.name;task.name=task.name.replace(/(\.[a-z]+)$/,'-'+(suffix||Date.now())+'$1');task.prompt=task.prompt.replaceAll(originalName,task.name);const item=prior.cases.find(c=>c.id===task.id);let p;const result={id:task.id,name:task.name,folder:item.folder,passed:false};results.push(result);
  try{p=await open(item);const run=await runTask(item,p,task.prompt,[task.name]);result.runId=run.id;result.status=run.status;
   await api('/agent/sessions/'+item.sessionId+'/run/cancel',{runId:run.id});await p.close();p=null;
   let state;for(let i=0;i<100;i++){try{state=await api('/agent/office/document-state',{vid:1,path:item.folder+'/',name:task.name},true);}catch(error){if(i===99)throw error;await pause(500);continue;}if(state.repositoryUpdated&&state.source==='REPOSITORY_FILE'&&state.editing.editors===0)break;await pause(500);}
   assert.ok(state.repositoryUpdated&&state.source==='REPOSITORY_FILE'&&state.editing.editors===0);await save(task.id+'-closed.json',state);
   const doc=await api('/Doc/getDoc.do',{reposId:1,path:item.folder+'/',name:task.name,docType:1},true);await fs.copyFile(path.join(doc.localRootPath,doc.path,doc.name),path.join(output,task.name));result.passed=true;
  }catch(error){result.error=error.stack;if(p)await p.screenshot({path:path.join(output,task.id+'-failure.png')}).catch(()=>{});}
  finally{if(p)await p.close();await save('report.json',results);}console.log(JSON.stringify(result));
 }
}finally{await browser.close();await save('report.json',results);}
process.exitCode=results.every(r=>r.passed)?0:1;
