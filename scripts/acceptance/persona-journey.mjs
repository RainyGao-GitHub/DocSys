import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { randomUUID, createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const [output, selector = 'user:2'] = process.argv.slice(2);
assert.ok(output, 'Provide an evidence directory');
await fs.mkdir(output, { recursive: true });
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const base = 'http://127.0.0.1:8100/DocSystem';
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const terminal = ['completed','partial','failed','cancelled','rejected','interrupted'];
const report = { scope:'REAL_PERSONA_REAL_UI_REAL_MODEL', selector, cases:[], passed:false };
const hash = data => createHash('sha256').update(data).digest('hex');
function redact(value) {
    if (Array.isArray(value)) return value.map(redact);
    if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([k,v]) =>
        [k,/password|api.?key|token|cookie|authorization|snapshotBase64|dataUrl|^png$|endpoint/i.test(k)?'[REDACTED]':redact(v)]));
    return value;
}
const save = (name,data) => fs.writeFile(name, JSON.stringify(redact(data),null,2));
async function api(route, data, form=false, method) {
    const response = await context.request.fetch(base+route,{method:method||(data===undefined?'GET':'POST'),
        ...(data===undefined?{}:form?{form:data}:{data}),timeout:60000});
    const body=await response.json();assert.ok(response.ok()&&(body.success||body.status==='ok'),route+': '+body.errorCode);return body.data;
}
const cases=[
 {id:'developer',role:'程序员',files:{
  '接口-v1.md':'# 订单接口 v1\nGET /orders 返回订单列表。\n创建订单使用 POST /orders，必填 customerId、amount。\n单页最多50条，默认20条。\n超时为5秒。\n',
  '接口-v2.md':'# 订单接口 v2\nGET /orders 返回订单列表，新增 status 筛选。\n创建订单使用 POST /orders，必填 customerId、amount、currency。\n单页最多100条，默认20条。\n超时为8秒。\n删除 DELETE /orders/batch，迁移为逐单取消。\n'},
  output:'发布记录.md',prompt:'我是负责接口发布的程序员。请对比这个文件夹中的两版接口说明，在同一文件夹生成“发布记录.md”，列出新增、变更、删除和调用方迁移注意事项。数字和接口路径要准确，保留两个原文件。',
  check:text=>({filter:text.includes('status'),required:text.includes('currency'),pageLimit:/50/.test(text)&&/100/.test(text),timeout:/5/.test(text)&&/8/.test(text),removed:text.includes('/orders/batch'),migration:/逐单|逐个/.test(text)})},
 {id:'merchant',role:'商人',files:{
  '采购需求.txt':'青禾门店采购：显示器12台、扩展坞12个。预算上限18000元。必须在11月20日之前到货（含当日），至少两年保修。比价按含税总价。\n',
  '供应商甲.txt':'显示器每台980元，扩展坞每个180元。以上报价未税，税率13%。运费含税200元。11月18日到货，两年保修。\n',
  '供应商乙.txt':'显示器每台1090元，扩展坞每个190元，全部含税且包邮。11月19日到货，三年保修。\n',
  '供应商丙.txt':'显示器每台900元，扩展坞每个160元，全部含税包邮。11月22日到货，一年保修。\n'},
  output:'采购比价.md',prompt:'我是门店采购负责人。根据这个文件夹的采购需求和三家报价，生成“采购比价.md”。列出每家的含税总价、交期、保修、是否满足需求，推荐合适的一家并说明原因和预算余额。不要修改报价原件，也不要替我下单。',
  check:text=>({supplierA:text.replace(/,/g,'').includes('15929.6'),supplierB:text.replace(/,/g,'').includes('15360'),supplierC:text.replace(/,/g,'').includes('12720'),budget:text.replace(/,/g,'').includes('2640'),recommend:/推荐[^\n]{0,50}乙|乙[^\n]{0,40}推荐/.test(text),late:/11月22|11-22|11\/22/.test(text),warranty:/一年|1年/.test(text)})},
 {id:'office',role:'办公室员工',files:{
  '会议速记.txt':'2026年11月13日项目例会。参会：林晨、周宁、李乔。结论：11月20日完成验收；预算上限12000元。林晨负责接口联调，11月15日完成；周宁负责回归测试，11月18日完成；李乔负责汇报材料，11月19日完成。下次会议11月16日14:00。\n',
  '会后补充.txt':'会议结束后，周宁确认回归测试改由陈予负责，截止日期仍为11月18日。其他决定不变。汇报材料需要附测试截图。\n'},
  output:'会议纪要.md',prompt:'我是项目办公室助理。请把会议速记和会后补充合并成“会议纪要.md”，放在同一文件夹。分为会议结论、行动清单、下次会议；会后确认的信息优先，责任人和日期不能遗漏。保留原始记录。',
  check:text=>({conclusion:/11月20|11-20/.test(text),budget:text.replace(/,/g,'').includes('12000'),owner:/回归[^\n]{0,60}陈予|陈予[^\n]{0,60}回归/.test(text),dates:['15','18','19'].every(d=>text.includes(d)),next:/14:00|14：00/.test(text)&&/11月16|11-16/.test(text),screenshots:text.includes('截图')})},
 {id:'archivist',role:'资料管理员',files:{'合同草稿.txt':'青禾服务合同草稿，版本A，尚未签署。\n','已签合同.txt':'青禾服务合同，双方已签署，编号QH-2026-013。\n','验收附件.txt':'合同QH-2026-013的验收附件：上线检查清单。\n'},
  output:'归档清单.md',prompt:'我是资料管理员。请在当前文件夹下建立“归档”子文件夹，把“已签合同.txt”和“验收附件.txt”移动进去，并将已签合同重命名为“青禾服务合同-已签署.txt”。“合同草稿.txt”留在原处。在当前文件夹生成“归档清单.md”，列出文件的新位置和合同编号。不要删除文件。',
  check:text=>({contract:text.includes('青禾服务合同-已签署.txt'),attachment:text.includes('验收附件.txt'),number:text.includes('QH-2026-013'),folder:text.includes('归档')})}
];
try {
    const credentials=JSON.parse(await fs.readFile(path.join(os.homedir(),'.local/share/docsys-dev/credentials.json')));
    await api('/User/login.do',{userName:credentials.username,pwd:Buffer.from(credentials.password).toString('base64'),rememberMe:'0'},true);
    const models=JSON.stringify(await api('/agent/models/list'));
    for(const item of cases){
        const folder='角色验收-'+item.id+'-'+randomUUID().slice(0,8), evidence=path.join(output,item.id);await fs.mkdir(evidence,{recursive:true});
        const row={id:item.id,role:item.role,folder,prompt:item.prompt,checks:{},passed:false};report.cases.push(row);let page,session,run;
        try {
            await api('/Doc/addDoc.do',{reposId:1,path:'',name:folder,type:2,commitMsg:'Persona acceptance fixture'},true);
            for(const [name,text] of Object.entries(item.files)){
                const buffer=Buffer.from(text);await fs.writeFile(path.join(evidence,name),buffer);
                const response=await context.request.post(base+'/Doc/uploadDoc.do',{multipart:{reposId:'1',path:folder+'/',name,type:'1',size:String(buffer.length),uploadFile:{name,mimeType:'text/plain',buffer}}});const uploaded=await response.json();await save(path.join(evidence,'upload-'+name+'.json'),uploaded);assert.equal(uploaded.status,'ok',JSON.stringify(uploaded));
            }
            page=await context.newPage();row.pageErrors=[];page.on('pageerror',e=>row.pageErrors.push(e.message));
            await page.goto(base+'/web/agent/index.html?'+new URLSearchParams({ctxVid:'1',ctxPath:'',ctxName:folder,ctxKind:'dir'}));await page.locator('#appContainer.active').waitFor();
            await page.locator('#modelSelect option[value="'+selector+'"]').waitFor({state:'attached'});await page.selectOption('#modelSelect',selector);
            await page.click('#settingsBtn');await page.selectOption('#autoLearn','false');await page.click('#saveSettingsBtn');
            const [created]=await Promise.all([page.waitForResponse(r=>r.url().endsWith('/agent/sessions')&&r.request().method()==='POST'),page.click('#newSessionBtn')]);session=(await created.json()).data.sessionId;row.sessionId=session;
            await api('/agent/permission/mode',{sessionId:session,mode:'manual'},true);
            await page.route(base+'/agent/stream',route=>route.request().postDataJSON()?.sessionId===session?route.continue():route.abort());
            await page.fill('#messageInput',item.prompt);await page.click('#sendBtn');
            const approvals=new Set();let count=-1;const start=Date.now();
            while(Date.now()-start<600000){
                run=await api('/agent/sessions/'+session+'/run');
                if(run){
                    if(run.steps.length!==count){count=run.steps.length;await save(path.join(evidence,'run.json'),run);console.log(JSON.stringify({role:item.id,steps:count,status:run.status,tool:run.steps.at(-1)?.name}));}
                    if(run.status==='waiting_confirmation'&&!approvals.has(run.confirmation.confirmToken)){
                        const step=run.steps.at(-1),a=step.arguments||{};let allowed=step.name==='write_file'&&a.vid===1&&a.path===folder+'/'&&a.name===item.output;
                        if(item.id==='archivist')allowed ||= a.vid===1&&((step.name==='create_folder'&&a.path===folder+'/'&&a.name==='归档')||(['move_doc','rename_doc'].includes(step.name)&&[a.path,a.srcPath,a.dstPath].filter(Boolean).every(p=>p.startsWith(folder+'/'))));
                        await page.locator('#confirmModal.show').waitFor();await page.screenshot({path:path.join(evidence,'approval-'+approvals.size+'.png')});await page.click(allowed?'#confirmApproveBtn':'#confirmRejectBtn');approvals.add(run.confirmation.confirmToken);assert.ok(allowed,'Unexpected write: '+step.name);
                    }
                    if(terminal.includes(run.status))break;
                }
                await pause(500);
            }
            await save(path.join(evidence,'run.json'),run);row.checks.completed=run?.status==='completed';
            await page.waitForFunction(()=>!state.isGenerating);await page.screenshot({path:path.join(evidence,'chat.png'),fullPage:true,animations:'disabled'});
            const doc=await api('/Doc/getDoc.do',{reposId:1,path:folder+'/',name:item.output,docType:1},true);const text=await fs.readFile(path.join(doc.localRootPath,doc.path,doc.name),'utf8');await fs.writeFile(path.join(evidence,item.output),text);Object.assign(row.checks,item.check(text.replace(/([0-9])\s*([年月日])\s*/g,'$1$2')));
            row.checks.originals=true;
            for(const [name,content] of Object.entries(item.files)){
                const moved=item.id==='archivist'&&name!=='合同草稿.txt';const actualName=moved&&name==='已签合同.txt'?'青禾服务合同-已签署.txt':name;
                const original=await api('/Doc/getDoc.do',{reposId:1,path:folder+'/'+(moved?'归档/':''),name:actualName,docType:1},true);
                row.checks.originals &&= hash(await fs.readFile(path.join(original.localRootPath,original.path,original.name)))===hash(content);
            }
            await page.reload();await page.locator('#appContainer.active').waitFor();await page.waitForFunction(s=>state.sessionId===s,session,{timeout:30000});row.checks.latestChatRestored=true;
            await page.locator('.ds-product[data-name="'+item.output+'"]').waitFor();row.checks.productRestored=true;
            await page.screenshot({path:path.join(evidence,'restored-chat.png'),fullPage:true,animations:'disabled'});row.checks.noPageErrors=row.pageErrors.length===0;row.passed=Object.values(row.checks).every(Boolean);
        }catch(error){row.error=error.stack;if(page&&!page.isClosed())await page.screenshot({path:path.join(evidence,'failure.png')}).catch(()=>{});}
        finally{if(run&&!terminal.includes(run.status))await api('/agent/sessions/'+session+'/run/cancel',{runId:run.id}).catch(()=>{});if(page)await page.close();await save(path.join(output,'report.json'),report);}
    }
    report.modelUnchanged=models===JSON.stringify(await api('/agent/models/list'));report.passed=report.modelUnchanged&&report.cases.every(c=>c.passed);
}finally{await save(path.join(output,'report.json'),report);await browser.close();}
console.log(JSON.stringify(report));if(!report.passed)process.exitCode=1;
