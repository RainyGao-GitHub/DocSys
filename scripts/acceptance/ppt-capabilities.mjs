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
const privateDir = path.join(instance, 'private/ppt-capabilities-' + stamp);
const evidence = path.join(instance, 'evidence/ppt-capabilities-' + stamp);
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
  assert.ok(response.ok() && reply.status === 'ok', route + ': ' + reply.errorCode);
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
 try(OutputStream o=new FileOutputStream(a[0])){p.write(o);}}}}`;
  await fs.writeFile(path.join(privateDir,'DeleteFixture.java'),fixtureSource);
  java('javac',['-encoding','UTF-8','-cp',classpath,'-d',privateDir,path.join(privateDir,'DeleteFixture.java')]);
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
  assert.ok(doc.slides.every(s=>s.background && s.shapes.every(shape=>shape.expected&&shape.style&&shape.type!=='unsupported')));
  check('mixed text, vector and image expose IDs, geometry, expected and style');
  let changed=await exec([{op:'move_slide',slideId:doc.slides[0].id,toIndex:3,expected:doc.structureExpected}]);
  assert.deepEqual(titles(changed.document),['Contents','Middle','End','Cover']);
  assert.equal(changed.results[0].slideId,doc.slides[0].id);
  await synced(peer=>titles(peer).join('|')===titles(changed.document).join('|'));
  doc=changed.document;
  check('native move and peer broadcast');
  changed=await exec([{op:'duplicate_slide',...anchor(doc,3)}]);
  assert.equal(changed.document.slideCount,5); assert.equal(changed.document.slides[4].shapes.length,3);
  assert.equal(changed.results[0].slideId,changed.document.slides[4].id);
  await synced(peer=>peer.slideCount===5);
  doc=changed.document;
  check('duplicate mixed slide, peer broadcast');
  changed=await exec([{op:'insert_text_box',...anchor(doc),x:30,y:280,width:300,height:80,text:'New box\nSecond line',font:'Liberation Sans',size:24,color:'#123456',bold:true}]);
  let shape=changed.document.slides[0].shapes.at(-1);
  assert.equal(changed.results[0].shapeId,shape.id); assert.equal(shape.text,'New box\nSecond line');
  assert.equal(shape.paragraphs[0].runs[0].format.size,24); assert.equal(shape.paragraphs[0].runs[0].format.bold,true);
  await synced(peer=>peer.slides[0].shapes.some(s=>s.text==='New box\nSecond line'));
  doc=changed.document;
  check('insert text box with native text/font/color');
  changed=await exec([{op:'insert_shape',...anchor(doc),shapeType:'ellipse',x:300,y:300,width:100,height:60,fill:'#11aa33',lineColor:'#123456',lineWidth:2}]);
  shape=changed.document.slides[0].shapes.at(-1);
  await fs.writeFile(path.join(privateDir,'style.json'),JSON.stringify(shape,null,2));
  assert.equal(shape.style.fill,'#11aa33'); assert.equal(shape.style.lineColor,'#123456'); assert.equal(shape.style.lineWidth,2);
  assert.equal(shape.shapeType,'ellipse');
  doc=changed.document;
  check('insert ellipse with fill and stroke');
  changed=await exec([{op:'set_shape_style',...target(0,doc.slides[0].shapes[1]),fill:'none',lineColor:'none',lineWidth:3}]);
  shape=changed.document.slides[0].shapes[1];
  assert.deepEqual(shape.style,{fill:'none',lineColor:'none',lineWidth:3});
  assert.notEqual(shape.expected,doc.slides[0].shapes[1].expected);
  doc=changed.document;

  check('remove fill/stroke, expected tracks style');
  changed=await exec([{op:'set_slide_background',...anchor(doc),fill:'#abcdef'}]);
  assert.equal(changed.document.slides[0].background.fill,'#abcdef');
  await synced(peer=>peer.slides[0].background.fill==='#abcdef');
  doc=changed.document;
  check('slide background native lock, broadcast');
  for(const type of ['shape','image']) {
    const before=doc, index=before.slides[0].shapes.findIndex((shape, i)=>i>0 && shape.type===type);
    changed=await exec([{op:'delete_shape',...target(0,doc.slides[0].shapes[index])}]);
    assert.equal(changed.results[0].deletedShapeId,before.slides[0].shapes[index].id);
    assert.equal(changed.document.slides[0].shapes.length,before.slides[0].shapes.length-1);
    await synced(peer=>peer.slides[0].shapes.length===changed.document.slides[0].shapes.length);
    doc=changed.document;
  }
  check('delete vector and picture');
  changed=await exec([{op:'insert_slide_image',...anchor(doc),x:300,y:300,width:100,height:60,dataUrl:'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg=='}]);
  assert.equal(changed.document.slides[0].shapes.at(-1).type,'image');
  const imageId=changed.results[0].shapeId;
  await synced(peer=>peer.slides[0].shapes.some(shape=>shape.id===imageId));
  doc=changed.document;
  check('private dataUrl image insertion');
  await closeWorker(); await page.close();
  await openFixture(name); doc=await success('read');
  changed=await exec([{op:'insert_text_box',...anchor(doc),x:30,y:280,width:300,height:60,text:'Saved Caption',font:'Liberation Sans',size:24}]);
  doc=changed.document;
  changed=await exec([{op:'insert_shape',...anchor(doc),shapeType:'rect',x:400,y:300,width:100,height:60,text:'Saved Shape',fill:'#11aa33',lineColor:'#123456',lineWidth:2}]);
  doc=changed.document;
  changed=await exec([{op:'set_slide_background',...anchor(doc),fill:'#abcdef'}]); doc=changed.document;
  changed=await exec([{op:'move_slide',slideId:doc.slides[0].id,toIndex:3,expected:doc.structureExpected}]); doc=changed.document;
  changed=await exec([{op:'duplicate_slide',slideId:doc.slides[3].id,expected:doc.slides[3].expected}]); doc=changed.document;
  assert.equal(doc.slideCount,5);
  await success('flush'); await closeWorker(); await page.close();
  let saved;
  for(let attempt=0;attempt<45;attempt++) {
    const link=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
    const response=await human.request.get(new URL(link.fileLink,info.base_url+'/').href);
    const file=path.join(privateDir,'saved-capabilities.pptx'); await fs.writeFile(file,await response.body());
    saved=JSON.parse(java('java',['-cp',privateDir+':'+classpath,'OfficeSheetsSlidesProbe','read',file]));
    if(saved.slides.length===5 && saved.slides[0][0].text==='Contents') break;
    assert.ok(attempt<44,'New presentation capabilities did not persist');
    await new Promise(resolve=>setTimeout(resolve,1000));
  }
  await openHuman(name); await openWorker(name);
  const reopened=await success('read');
  assert.deepEqual(reopened.slides.map(s=>s.shapes[0].text),['Contents','Middle','End','Cover','Cover']);
  for(const slide of reopened.slides.slice(3)) {
    assert.equal(slide.background.fill,'#abcdef');
    assert.ok(slide.shapes.some(s=>s.text==='Saved Caption'));
    const rectangle=slide.shapes.find(s=>s.text==='Saved Shape'); assert.ok(rectangle);
    assert.deepEqual(rectangle.style,{fill:'#11aa33',lineColor:'#123456',lineWidth:2});
    assert.ok(Math.abs(rectangle.x-400)<0.001 && Math.abs(rectangle.width-100)<0.001);
  }
  check('new objects, RGB styles, background, moved and duplicated pages survive repository save and reopen');
  report.passed=true;
} catch(error) {report.error=error.stack;throw error;} finally {
  await fs.writeFile(path.join(evidence,'result.json'),JSON.stringify(report,null,2));
  if(worker&&worker.exitCode===null){await call('close').catch(()=>{});await Promise.race([workerExit,new Promise(resolve=>setTimeout(resolve,8000))]);if(worker.exitCode===null)worker.kill('SIGTERM');}
  await browser.close();console.log('Report:',path.join(evidence,'result.json'));
}
