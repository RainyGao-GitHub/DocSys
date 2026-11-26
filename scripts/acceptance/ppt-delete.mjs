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
const privateDir = path.join(instance, 'private/ppt-adapter-' + stamp);
const evidence = path.join(instance, 'evidence/ppt-adapter-' + stamp);
await fs.mkdir(privateDir, { recursive: true, mode: 0o700 });
await fs.mkdir(evidence, { recursive: true });
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const playwrightUrl = pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')).href;
const { chromium } = await import(playwrightUrl);
const source = (await fs.readFile(new URL('../office/docsys-ai/presentation.js', import.meta.url), 'utf8'))
  .replace("persistence: 'live-session', formatAdapter:", "locks:JSON.parse(JSON.stringify(Api.pl.lm.pM)), deleteLocks:native.Le.map(function(s){return {id:s.Ya,lock:s.Yna.Ya,state:s.Yna.cg.ea};}), persistence: 'live-session', formatAdapter:");
const bridge = await fs.readFile(new URL('../office/docsys-ai/plugin.js', import.meta.url), 'utf8');
const workerSource = (await fs.readFile(new URL('../browser/office-worker.mjs', import.meta.url), 'utf8'))
  .replace("from 'playwright-core'", 'from ' + JSON.stringify(playwrightUrl))
  .replace('await page.goto(editorUrl);', () =>
    'await page.route(pluginRoot + "presentation.js", route => route.fulfill({contentType:"text/javascript",body:' + JSON.stringify(source) + '}));\n'
    + 'await page.route(pluginRoot + "plugin.js", route => route.fulfill({contentType:"text/javascript",body:' + JSON.stringify(bridge) + '}));\n'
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
  await page.route(pluginRoot + 'presentation.js', route => route.fulfill({ contentType: 'text/javascript', body: source }));
  await page.route(pluginRoot + 'plugin.js', route => route.fulfill({ contentType: 'text/javascript', body: bridge }));
  const config = { documentType: 'slide', width: '100%', height: '100%',
    document: { fileType: 'pptx', title: name, key: String(link.key), url: new URL(link.fileLink, info.base_url + '/').href, permissions: { edit: true } },
    editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, info.base_url + '/').href,
      user: { id: String(link.userId), name: link.realName }, coEditing: { mode: 'fast', change: false },
      plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: ['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}'] } } };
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
  await openFixture(name + '-lock.pptx');
  const initial=await success('read');
  await fs.writeFile(path.join(privateDir,'images.json'),JSON.stringify(await humanCommand({action:'image_sources'}),null,2));
  assert.equal(initial.slideCount,4);
  const titles = doc=>doc.slides.map(s=>s.shapes[0].text);
  async function remove(doc,index,expected=doc.slides[index].expected) {
    return success('exec',{ops:[{op:'delete_slide',slideId:doc.slides[index].id,expected}]});
  }
  assert.ok(initial.slides.every(s=>/^pptx-v1:[0-9a-f]{64}$/.test(s.expected)));
  // Flush both participants before acquiring a real target-slide deletion lock.
  await success('flush');await page.waitForTimeout(1000);
  const lockBefore=await success('read');
  const held=await editor.evaluate(async()=>{
    const api=window.g_asc_plugins.api,slide=api.GetPresentation().$D.Le[2];
    // Keep this deliberate lock fixture held; idle autosave otherwise releases it immediately.
    window.releaseHeldTestLock=api.pl.lm.rDb; api.pl.lm.rDb=function(){};
    const result=await new Promise(resolve=>api.pl.m4b([{type:2,val:slide.Yna.Ib(),guid:slide.Yna.Ib()}],resolve));
    if(!result.lock)return false;slide.Yna.cg.gJ(window.AscCommon.Gba,false);window.AscCommon.Gd.ilb(slide.Yna);return {id:String(slide.Ya),lock:slide.Yna.Ib(),result,state:api.pl.lm.pM[slide.Yna.Ib()]};
  });
  assert.ok(held,'Peer must own server-granted deletion lock');
  assert.equal(held.state.state,2);
  const blocked=await call('exec',{ops:[{op:'delete_slide',slideId:lockBefore.slides[2].id,expected:lockBefore.slides[2].expected}]});
  const stillHeld=await editor.evaluate(()=>{const api=window.g_asc_plugins.api,slide=api.GetPresentation().$D.Le[2];
    const held=api.pl.lm.pM[slide.Yna.Ib()]?.state===2;api.pl.lm.rDb=window.releaseHeldTestLock;return held;});
  assert.equal(stillHeld,true,'Peer lock must remain held during contention');
  const peer=await humanCommand({action:'read'});
  await fs.writeFile(path.join(privateDir,'lock-debug.json'),JSON.stringify({held,before:lockBefore,peer,blocked},null,2));
  assert.equal(blocked.success,false);assert.equal(blocked.code,'CONFLICT_OR_BUSY');
  assert.equal((await success('read')).slideCount,4);
  check('real coedit target-slide deletion lock rejects competing deletion');
  await closeWorker(); await page.close();
  for(const index of [0,2,3]) {
    await openFixture(index === 0 ? name : name + '-' + index + '.pptx');
    const before=await success('read'), removed=await remove(before,index);
    assert.equal(removed.complete,true,JSON.stringify(removed.results));
    assert.equal(removed.results[0].deletedSlideId,before.slides[index].id);
    assert.deepEqual(removed.document.slides.map(s=>s.id),before.slides.filter((s,i)=>i!==index).map(s=>s.id));
    if(index===0)assert.equal(titles(removed.document)[0],'Contents');
    await synced(doc=>doc.slideCount===3);
    await closeWorker(); await page.close();
  }
  check('delete first/middle/last by stable id; cover deletion promotes contents');
  await openHuman(name); await openWorker(name);
  const before=await success('read');
  const changed=await success('exec',{ops:[{op:'set_shape_text',...target(0,before.slides[0].shapes[0]),text:'Updated contents'}]});
  assert.notEqual(changed.document.slides[0].expected,before.slides[0].expected);
  const stale=await remove(changed.document,0,before.slides[0].expected);
  assert.equal(stale.results[0].code,'CONFLICT');
  assert.equal(stale.document.slideCount,3);
  check('full-page precondition detects later text changes with unchanged slide structure');
  await success('flush'); await closeWorker(); await page.close();
  async function persisted(count,title) {
    for(let attempt=0;attempt<45;attempt++){
      const link=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
      const response=await human.request.get(new URL(link.fileLink,info.base_url+'/').href);
      const file=path.join(privateDir,'saved.pptx'); await fs.writeFile(file,await response.body());
      const saved=JSON.parse(java('java',['-cp',privateDir+':'+classpath,'OfficeSheetsSlidesProbe','read',file]));
      if(saved.slides.length===count&&saved.slides[0][0].text===title)return saved;
      assert.ok(attempt<44,'PPTX not persisted'); await new Promise(resolve=>setTimeout(resolve,1000));
    }
  }
  await persisted(3,'Updated contents');
  await openHuman(name);await openWorker(name);
  const reopened=await success('read');
  assert.deepEqual(titles(reopened),['Updated contents','Middle','End']);
  check('delete survives PPTX save/reopen');
  for(let i=0;i<2;i++)assert.equal((await remove(await success('read'),1)).complete,true);
  const last=await remove(await success('read'),0);
  assert.equal(last.results[0].code,'LAST_SLIDE_REQUIRED');assert.equal(last.document.slideCount,1);
  check('last slide cannot be deleted');
  report.passed=true;
} catch(error) {report.error=error.stack;throw error;} finally {
  await fs.writeFile(path.join(evidence,'result.json'),JSON.stringify(report,null,2));
  if(worker&&worker.exitCode===null){await call('close').catch(()=>{});await Promise.race([workerExit,new Promise(resolve=>setTimeout(resolve,8000))]);if(worker.exitCode===null)worker.kill('SIGTERM');}
  await browser.close();console.log('Report:',path.join(evidence,'result.json'));
}
