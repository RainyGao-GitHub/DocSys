import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import readline from 'node:readline';

// Generated fixture and route-local sources only. Never deploys or restarts a service.
const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
const base = new URL(info.base_url);
assert.equal(base.hostname, '127.0.0.1');
assert.notEqual(base.port, '8100');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-' + base.port + '-'));
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const { repositoryId } = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8'));
const stamp = Date.now();
const privateDir = path.join(instance, 'private/ppt-capabilities-v2-' + stamp);
const evidence = path.join(instance, 'evidence/ppt-capabilities-v2-' + stamp);
await fs.mkdir(privateDir, { recursive: true, mode: 0o700 });
await fs.mkdir(evidence, { recursive: true });
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const playwrightUrl = pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')).href;
const { chromium } = await import(playwrightUrl);
const source = await fs.readFile(new URL('../office/docsys-ai/presentation.js', import.meta.url), 'utf8');
const bridge = await fs.readFile(new URL('../office/docsys-ai/plugin.js', import.meta.url), 'utf8');
const entry = await fs.readFile(new URL('../office/docsys-ai/index.html', import.meta.url), 'utf8');
const configSource = await fs.readFile(new URL('../office/docsys-ai/config.json', import.meta.url), 'utf8');
const workerSource = (await fs.readFile(new URL('../browser/office-worker.mjs', import.meta.url), 'utf8'))
  .replace("from 'playwright-core'", 'from ' + JSON.stringify(playwrightUrl))
  .replace('page = await context.newPage();', 'page = await context.newPage(); page.on("pageerror", error => process.stderr.write("EDITOR: " + error.message + "\\n"));')
  .replace('await page.goto(editorUrl);', () =>
    'await page.route(pluginRoot + "presentation.js*", route => route.fulfill({contentType:"text/javascript",body:' + JSON.stringify(source) + '}));\n'
    + 'await page.route(pluginRoot + "index.html*", route => route.fulfill({contentType:"text/html",body:' + JSON.stringify(entry) + '}));\n'
    + 'await page.route(pluginRoot + "config.json*", route => route.fulfill({contentType:"application/json",body:' + JSON.stringify(configSource) + '}));\n'
    + 'await page.route(pluginRoot + "plugin.js*", route => route.fulfill({contentType:"text/javascript",body:' + JSON.stringify(bridge) + '}));\n'
    + 'await page.goto(editorUrl);');
await fs.writeFile(path.join(privateDir, 'office-worker.mjs'), workerSource);
const browser = await chromium.launch({ headless: true });
const human = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
let worker, workerExit, page, plugin, editor, sequence = 0;
const pending = new Map();
const report = { scope: 'PINNED_SDK_REAL_COEDIT_AND_WORKER_NO_MODEL', checks: [], evidence, passed: false };
function check(name) { report.checks.push(name); console.log('PASS', name); }
async function api(route, form) {
  const response = await human.request.post(info.base_url + route, { form });
  const reply = await response.json();
  assert.ok(response.ok() && (reply.status === 'ok' || reply.success === true), route + ': ' + reply.errorCode);
  return reply.data;
}
function java(tool, args) {
  const result = spawnSync(path.join(info.java_home, 'bin', tool), args, { encoding: 'utf8', timeout: 30000 });
  assert.equal(result.status, 0, result.stderr);
  return result.stdout;
}
function call(action, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++sequence;
    const timer = setTimeout(() => { pending.delete(id); reject(Error(action + ' timed out')); }, 65000);
    pending.set(id, result => { clearTimeout(timer); resolve(result); });
    worker.stdin.write(JSON.stringify({ id, action, params }) + '\n');
  });
}
async function success(action, params) {
  if (action === 'exec') {
    const flushed = await call('flush');
    assert.equal(flushed.success, true);
  }
  const result = await call(action, params);
  assert.equal(result.success, true, action + ': ' + JSON.stringify(result));
  return result.data;
}
async function openWorker(name) {
  worker = spawn(path.join(runtime, 'bin/node'), [path.join(privateDir, 'office-worker.mjs')], {
    env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }
  });
  workerExit = once(worker, 'exit');
  worker.on('exit', () => {
    for (const callback of pending.values()) callback({ success: false, code: 'WORKER_EXITED' });
    pending.clear();
  });
  worker.stderr.on('data', bytes => process.stderr.write(bytes));
  readline.createInterface({ input: worker.stdout }).on('line', line => {
    const reply = JSON.parse(line), callback = pending.get(reply.id);
    pending.delete(reply.id); callback?.(reply);
  });
  const target = { reposId: repositoryId, path: '', name };
  const ticket = await api('/Bussiness/getAIOfficeTicket.do', target);
  await success('open', { baseUrl: info.base_url, ...target, ticket: ticket.ticket });
}
async function closeWorker() {
  await success('close');
  assert.equal((await workerExit)[0], 0);
  worker = null;
}
async function openHuman(name) {
  const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST' });
  const pluginRoot = info.base_url + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
  page = await human.newPage();
  await page.route(pluginRoot + 'index.html*', route => route.fulfill({ contentType:'text/html', body:entry }));
  await page.route(pluginRoot + 'config.json*', route => route.fulfill({ contentType:'application/json', body:configSource }));
  await page.route(pluginRoot + 'presentation.js*', route => route.fulfill({ contentType: 'text/javascript', body: source }));
  await page.route(pluginRoot + 'plugin.js*', route => route.fulfill({ contentType: 'text/javascript', body: bridge }));
  const config = { documentType: 'slide', width: '100%', height: '100%',
    document: { fileType: 'pptx', title: name, key: String(link.key), url: new URL(link.fileLink, info.base_url + '/').href, permissions: { edit: true } },
    editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, info.base_url + '/').href,
      user: { id: String(link.userId), name: link.realName }, coEditing: { mode: 'fast', change: false },
      plugins: { pluginsData: [pluginRoot + 'config.json*'], autostart: ['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}'] } } };
  const url = info.base_url + '/ppt-adapter-fixture.html';
  await page.route(url, route => route.fulfill({ contentType: 'text/html', body:
    '<style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="'
    + info.base_url + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config='
    + JSON.stringify(config).replaceAll('<', '\\u003c')
    + ';config.events={onDocumentReady:function(){window.ready=true}};window.docEditor=new DocsAPI.DocEditor("editor",config)</script>' }));
  await page.goto(url);
  await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 });
  for (let i = 0; i < 100; i++) {
    plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
    if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) break;
    await page.waitForTimeout(100);
  }
  assert.ok(plugin);
  editor = page.frames().find(frame => frame.url().includes('/presentationeditor/main/index.html'));
}
const humanCommand = request => plugin.evaluate(request => window.docsysAI.command({ documentType: 'slide', ...request }), request);
const target = (slide, shape) => ({ slide, shapeId: shape.id, expected: shape.expected });
async function synced(predicate) {
  for (let i = 0; i < 60; i++) {
    const state = await humanCommand({ action: 'read' });
    if (predicate(state)) return state;
    await page.waitForTimeout(100);
  }
  await fs.writeFile(path.join(evidence,'peer-timeout.json'),JSON.stringify(await humanCommand({action:'read'}),null,2));
  throw Error('Human peer did not observe the expected state');
}
try {
  await api('/User/login.do', { userName:users.admin.name,
    pwd:Buffer.from(users.admin.password).toString('base64'), rememberMe:'0' });
  const classpath = path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*');
  const fixtureSource = `import org.apache.poi.xslf.usermodel.*;import org.apache.poi.sl.usermodel.*;import java.awt.*;import java.awt.geom.*;import java.io.*;import java.util.Base64;
public class DeleteFixture { public static void main(String[] a)throws Exception {try(XMLSlideShow p=new XMLSlideShow()){
 p.setPageSize(new Dimension(960,540));String[] names={"Cover","Contents","Middle","End"};
 byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==");
 XSLFPictureData image=p.addPicture(png,PictureData.PictureType.PNG);
 for(String name:names){XSLFSlide s=p.createSlide();XSLFTextBox b=s.createTextBox();b.setAnchor(new Rectangle2D.Double(40,40,500,90));
 XSLFTextRun r=b.getTextParagraphs().get(0).addNewTextRun();r.setText(name);r.setFontFamily("Liberation Sans");r.setFontSize(32.0);r.setBold(true);
 XSLFAutoShape shape=s.createAutoShape();shape.setShapeType(ShapeType.ELLIPSE);shape.setAnchor(new Rectangle2D.Double(40,160,100,80));shape.setFillColor(Color.BLUE);
 XSLFPictureShape pic=s.createPicture(image);pic.setAnchor(new Rectangle2D.Double(200,160,90,80));}
 try(OutputStream o=new FileOutputStream(a[0])){p.write(o);}java.awt.image.BufferedImage bi=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB);bi.setRGB(0,0,0x00ff00);javax.imageio.ImageIO.write(bi,"png",new File(a[0]+".png"));}}}`;
  await fs.writeFile(path.join(privateDir,'DeleteFixture.java'),fixtureSource);
  java('javac',['-encoding','UTF-8','-cp',classpath,'-d',privateDir,path.join(privateDir,'DeleteFixture.java')]);
  await fs.writeFile(path.join(privateDir,'TableSavedProbe.java'),'import org.apache.poi.xslf.usermodel.*;import java.io.*;public class TableSavedProbe {public static void main(String[]a)throws Exception {try(XMLSlideShow p=new XMLSlideShow(new FileInputStream(a[0]))){for(XSLFShape s:p.getSlides().get(0).getShapes())if(s instanceof XSLFTable)for(XSLFTableRow r:((XSLFTable)s).getRows())for(XSLFTableCell c:r.getCells())System.out.println(c.getText());}}}');
  java('javac',['-encoding','UTF-8','-cp',classpath,'-d',privateDir,path.join(privateDir,'TableSavedProbe.java')]);
  java('java',['-cp',privateDir+':'+classpath,'DeleteFixture',path.join(privateDir,'fixture.pptx')]);
  java('javac',['-encoding','UTF-8','-cp',classpath,'-d',privateDir,new URL('./OfficeSheetsSlidesProbe.java',import.meta.url).pathname]);
  const name = 'ppt-delete-' + stamp + '.pptx', buffer = await fs.readFile(path.join(privateDir,'fixture.pptx'));
  report.fixture = name;
  async function openFixture(name) {
    const uploaded = await (await human.request.post(info.base_url+'/Doc/uploadDoc.do',{multipart:{reposId:String(repositoryId),path:'',name,type:'1',size:String(buffer.length),
      uploadFile:{name,mimeType:'application/vnd.openxmlformats-officedocument.presentationml.presentation',buffer}}})).json();
    assert.equal(uploaded.status,'ok',uploaded.msgInfo);
    await new Promise(resolve=>setTimeout(resolve,2000));
    await openHuman(name); await openWorker(name);
  }
  await openFixture(name + '-editing.pptx');
  let doc = await success('read');
  await fs.writeFile(path.join(privateDir,'initial.json'),JSON.stringify(doc,null,2));
  const titles = doc=>doc.slides.map(s=>s.shapes[0].text);
  async function exec(ops) { const result=await success('exec',{ops}); assert.equal(result.complete,true,JSON.stringify(result.results)); return result; }
  const anchor = (doc,index=0)=>({slideId:doc.slides[index].id,expected:doc.slides[index].expected});
  report.initial=doc;
  const image=doc.slides[0].shapes.find(s=>s.type==='image');
  assert.ok(image.imageHash);
  const replacementBytes=await fs.readFile(path.join(privateDir,'fixture.pptx.png'));
  const replacement='data:image/png;base64,'+replacementBytes.toString('base64');
  let changed=await exec([{op:'set_shape_rotation',...target(0,image),rotation:37}]);doc=changed.document;
  assert.equal(doc.slides[0].shapes.find(s=>s.id===image.id).rotation,37);
  check('image rotation preserves original object');
  changed=await exec([{op:'replace_slide_image',...target(0,doc.slides[0].shapes.find(s=>s.type==='image')),dataUrl:replacement}]);doc=changed.document;
  const replaced=doc.slides[0].shapes.find(s=>s.id===image.id);assert.ok(replaced.imageHash&&replaced.imageHash!==image.imageHash);
  assert.equal(replaced.x,image.x);assert.equal(replaced.width,image.width);
  await synced(peer=>peer.slides[0].shapes.find(s=>s.id===image.id));
  check('replace existing native image bytes preserving identity/geometry');
  changed=await exec([{op:'duplicate_shape',...target(0,doc.slides[0].shapes[0]),x:100,y:300}]);doc=changed.document;
  const copy=doc.slides[0].shapes.find(s=>s.id===changed.results[0].shapeId);
  assert.equal(copy.text,'Cover');assert.ok(Math.abs(copy.x-100)<0.001);
  check('native shape duplication');
  const order=doc.slides[0].shapes.map(s=>s.id);
  changed=await exec([{op:'reorder_shape',...target(0,doc.slides[0].shapes[0]),toIndex:2}]);doc=changed.document;
  assert.deepEqual(doc.slides[0].shapes.map(s=>s.id),[order[1],order[2],order[0],...order.slice(3)]);
  check('native object order');
  changed=await exec([{op:'insert_slide_table',...anchor(doc),x:40,y:300,width:480,height:120,values:[['A','B'],['C','D']]}]);doc=changed.document;
  const table=doc.slides[0].shapes.find(s=>s.type==='table');assert.ok(table);
  assert.ok(Math.abs(table.height-120)<0.001);assert.ok(table.table.rows.every(r=>Math.abs(r.height-60)<0.001));
  assert.deepEqual(table.table.rows.map(r=>r.cells.map(c=>c.text)),[['A','B'],['C','D']]);
  await fs.writeFile(path.join(evidence,'table-read.json'),JSON.stringify(table,null,2));
  check('native editable table insertion and read');
  changed=await exec([{op:'set_slide_table_cell',...target(0,table),row:1,column:0,text:'Changed',bold:true,size:24,color:'#123456',fill:'#abcdef',verticalAlignment:'center'}]);doc=changed.document;
  const edited=doc.slides[0].shapes.find(s=>s.type==='table').table.rows[1].cells[0];
  assert.equal(edited.text,'Changed');assert.equal(edited.fill,'#abcdef');assert.equal(edited.verticalAlignment,'center');
  assert.equal(edited.paragraphs[0].runs[0].format.bold,true);
  await fs.writeFile(path.join(evidence,'edited-table.json'),JSON.stringify(doc,null,2));
  changed=await exec([{op:'set_slide_table_cell',...target(0,doc.slides[0].shapes.find(s=>s.type==='table')),row:1,column:0,fill:'none'}]);
  assert.equal(changed.document.slides[0].shapes.find(s=>s.type==='table').table.rows[1].cells[0].fill,'none');
  {
    const shape=doc.slides[0].shapes[0];
    changed=await exec([{op:'set_shape_rotation',...target(0,shape),rotation:18}]);doc=changed.document;
    const stale=await success('exec',{ops:[{op:'duplicate_shape',...target(0,shape)}]});assert.equal(stale.complete,false);assert.equal(stale.results[0].code,'CONFLICT');
    check('full native expected rejects stale object state before duplication');
  }
  check('native table cell text, run formatting and fill');
  await closeWorker(); await page.close();
  await openFixture(name); doc=await success('read');
  changed=await exec([{op:'set_shape_rotation',...target(0,doc.slides[0].shapes[1]),rotation:23}]);doc=changed.document;
  changed=await exec([{op:'reorder_shape',...target(0,doc.slides[0].shapes[1]),toIndex:0}]);doc=changed.document;
  changed=await exec([{op:'replace_slide_image',...target(0,doc.slides[0].shapes.find(s=>s.type==='image')),dataUrl:replacement}]);doc=changed.document;
  const savedImageHash=doc.slides[0].shapes.find(s=>s.type==='image').imageHash;
  changed=await exec([{op:'insert_slide_table',...anchor(doc),x:40,y:300,width:480,height:120,values:[['Metric','Value'],['Score','42']]}]);doc=changed.document;
  changed=await exec([{op:'set_slide_table_cell',...target(0,doc.slides[0].shapes.at(-1)),row:1,column:1,text:'Saved cell',bold:true,italic:true,size:24,color:'#123456',fill:'#abcdef',verticalAlignment:'center'}]);doc=changed.document;
  changed=await exec([{op:'set_slide_table_cell',...target(0,doc.slides[0].shapes.at(-1)),row:1,column:0,fill:'none'}]);doc=changed.document;
  await success('flush');
  await fs.writeFile(path.join(evidence,'native-layout.json'),JSON.stringify(await editor.evaluate(()=>window.g_asc_plugins.api.GetPresentation().$D.Le[0].rg.Kc.filter(s=>s.Mc).map(s=>({x:s.x,y:s.y,width:s.ab,height:s.bb,transform:s.la.kb.bb,Ht:s.Mc.Ht,rows:s.Mc.aa.map(r=>({preferred:r.fa.od}))}))),null,2));
  await fs.writeFile(path.join(evidence,'read.json'),JSON.stringify(await success('read'),null,2));
  const snapshot=await api('/agent/office/snapshot',{vid:repositoryId,path:'',name});
  assert.ok(snapshot.snapshotBase64);await fs.writeFile(path.join(evidence,'snapshot.pptx'),Buffer.from(snapshot.snapshotBase64,'base64'));
  await synced(peer=>peer.slides[0].shapes.some(s=>s.type==='table'&&s.table.rows[1].cells[1].text==='Saved cell'));
  check('peer observes native table cell edits');
  await closeWorker();await page.close();
  for(let attempt=0;attempt<45;attempt++) {
    const link=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
    const response=await human.request.get(new URL(link.fileLink,info.base_url+'/').href);
    const file=path.join(evidence,'saved.pptx');await fs.writeFile(file,await response.body());
    const saved=java('java',['-cp',privateDir+':'+classpath,'TableSavedProbe',file]);
    if(saved.includes('Saved cell'))break;
    assert.ok(attempt<44,'New table did not persist');await new Promise(resolve=>setTimeout(resolve,1000));
  }
  await openHuman(name);await openWorker(name);
  const reopened=await success('read');await fs.writeFile(path.join(evidence,'reopened-read.json'),JSON.stringify(reopened,null,2));
  assert.equal(reopened.slides[0].shapes.find(s=>s.type==='image').imageHash,savedImageHash);
  assert.ok(Math.abs(reopened.slides[0].shapes[0].rotation-23)<0.001);
  const savedTable=reopened.slides[0].shapes.find(s=>s.type==='table');assert.equal(savedTable.table.rows[1].cells[1].text,'Saved cell');
  assert.equal(savedTable.table.rows[1].cells[1].fill,'#abcdef');
  assert.equal(savedTable.table.rows[1].cells[0].fill,'none');
  check('replacement image bytes, rotation, object order and table text/format survive repository save and reopen');
  await fs.writeFile(path.join(evidence,'reopened.png'),await page.screenshot());
  report.passed=true;
} catch(error) {report.error=error.stack;throw error;} finally {
  await fs.writeFile(path.join(evidence,'result.json'),JSON.stringify(report,null,2));
  if(worker&&worker.exitCode===null){await call('close').catch(()=>{});await Promise.race([workerExit,new Promise(resolve=>setTimeout(resolve,8000))]);if(worker.exitCode===null)worker.kill('SIGTERM');}
  await browser.close();console.log('Report:',path.join(evidence,'result.json'));
}
