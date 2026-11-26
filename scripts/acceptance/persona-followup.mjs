import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';

const [priorFile,output,filter='all']=process.argv.slice(2);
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
   const s=run.steps.at(-1),a=s.arguments||{};const ok=s.name==='write_file'&&a.vid===1&&a.path===item.folder+'/'&&outputs.includes(a.name);
   await p.locator('#confirmModal.show').waitFor();await p.click(ok?'#confirmApproveBtn':'#confirmRejectBtn');approvals.add(run.confirmation.confirmToken);assert.ok(ok,'Unexpected write '+s.name);
  }
  if(terminal.includes(run.status)&&(!queued||queueSent&&run.id!==firstId))break;
 }await pause(500);}
 await save(item.id+'-run.json',run);assert.equal(run.status,'completed');if(queued)assert.ok(queueSent&&run.id!==firstId);
 await p.waitForFunction(()=>!state.isGenerating);await p.screenshot({path:path.join(output,item.id+'-chat.png'),fullPage:true,animations:'disabled'});return run;
}
try{
 const c=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json')));await api('/User/login.do',{userName:c.username,pwd:Buffer.from(c.password).toString('base64'),rememberMe:'0'},true);
 for(const name of ['refresh','developer','merchant','office','archivist'].filter(n=>filter==='all'||n===filter)){
  const item=prior.cases.find(c=>c.id===(name==='refresh'?'developer':name));const result={id:name,passed:false};results.push(result);let p;
  try{
   p=await open(item);
   if(name==='refresh'){
    result.before=await p.evaluate(()=>state.sessionId);await p.reload();await p.locator('#appContainer.active').waitFor();await p.locator('.session-item.active').waitFor({state:'attached'});result.after=await p.evaluate(()=>state.sessionId);await p.screenshot({path:path.join(output,'refresh.png')});assert.equal(result.after,result.before,'Refreshing an explicitly selected older chat must keep that chat');
   }else if(name==='developer'){
    await runTask(item,p,'继续完善“发布记录.md”：在末尾追加“回滚检查”一节，列出回滚前备份配置、确认旧客户端兼容性、验证订单创建接口三个检查点。保留前面的全部版本差异。',['发布记录.md']);
    const text=await file(item,'发布记录.md');await fs.writeFile(path.join(output,'发布记录.md'),text);assert.ok(['status','currency','100','/orders/batch','回滚','备份','兼容','创建'].every(x=>text.includes(x)));
    await runTask(item,p,'请查看“发布记录.md”的历史版本，核对刚才追加前后有什么变化，生成“版本核对.md”。要区分原有版本差异和后来新增的回滚检查，不要修改发布记录。',['版本核对.md']);
    const history=await file(item,'版本核对.md');await fs.writeFile(path.join(output,'版本核对.md'),history);assert.ok(history.includes('回滚')&&history.includes('新增'));assert.equal(await file(item,'发布记录.md'),text);
   }else if(name==='merchant'){
    await runTask(item,p,'请基于刚才的采购比价生成“采购审批摘要.md”，简明列出推荐供应商、含税总价、预算余额、交期和保修。保留原报价和比价表。',['采购审批摘要.md','采购邮件草稿.md'],'完成后请再生成“采购邮件草稿.md”，写给主管审核，只保存草稿，不发送。注明推荐供应商、含税金额和需要审批的事项。');
    for(const name of ['采购审批摘要.md','采购邮件草稿.md']){const text=await file(item,name);await fs.writeFile(path.join(output,name),text);assert.ok(text.replace(/,/g,'').includes('15360')&&text.includes('乙'));assert.ok(!/三家\s*合格/.test(text),'Ineligible supplier counted as eligible');assert.ok(text.includes('丙')&&/不满足|不合格|不达标/.test(text));}
   }else if(name==='office'){
    await runTask(item,p,'请根据最终会议纪要，再生成“行动跟进清单.md”，只列行动项、最终责任人、截止日期和待办状态。会后更正优先，保留原纪要。',['行动跟进清单.md']);
    const text=await file(item,'行动跟进清单.md');await fs.writeFile(path.join(output,'行动跟进清单.md'),text);assert.ok(['陈予','李乔','林晨','15','18','19'].every(x=>text.includes(x)));assert.ok(!/回归[^\n]{0,60}周宁/.test(text));
   }else{
    const product=p.locator('.ds-product[data-name="归档清单.md"]').last();await product.waitFor();const [popup]=await Promise.all([p.waitForEvent('popup'),product.click()]);await popup.waitForURL('**/project.html?**');await popup.waitForLoadState('domcontentloaded');result.productUrl=popup.url();assert.ok(new URL(result.productUrl).searchParams.get('doc'));await popup.frameLocator('iframe[src*="stackeditForArt"]').frameLocator('iframe').locator('li:visible').filter({hasText:'合同编号：QH-2026-013'}).first().waitFor();await popup.screenshot({path:path.join(output,'archive-product.png')});await popup.close();
   }
   result.passed=true;
  }catch(error){result.error=error.stack;if(p)await p.screenshot({path:path.join(output,name+'-failure.png')}).catch(()=>{});}
  finally{if(p)await p.close();await save('report.json',results);}
  console.log(JSON.stringify(result));
 }
}finally{await browser.close();await save('report.json',results);}
process.exitCode=results.every(r=>r.passed)?0:1;
