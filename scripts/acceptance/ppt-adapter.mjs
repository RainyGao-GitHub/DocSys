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
const source = await fs.readFile(new URL('../office/docsys-ai/presentation.js', import.meta.url), 'utf8');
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
  await api('/User/login.do', { userName: users.admin.name,
    pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
  const classpath = path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*');
  java('javac', ['-encoding', 'UTF-8', '-cp', classpath, '-d', privateDir,
    new URL('./OfficeSheetsSlidesProbe.java', import.meta.url).pathname]);
  java('java', ['-cp', privateDir + ':' + classpath, 'OfficeSheetsSlidesProbe', 'create', privateDir]);
  const name = 'ppt-adapter-' + stamp + '.pptx', buffer = await fs.readFile(path.join(privateDir, 'fixture.pptx'));
  const uploaded = await (await human.request.post(info.base_url + '/Doc/uploadDoc.do', {
    multipart: { reposId: String(repositoryId), path: '', name, type: '1', size: String(buffer.length),
      uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.presentationml.presentation', buffer } }
  })).json();
  assert.equal(uploaded.status, 'ok', uploaded.errorCode);
  report.fixture = name;
  // Upload returns before its repository indexing lock is released.
  await new Promise(resolve => setTimeout(resolve, 2000));
  await openHuman(name);
  await openWorker(name);
  const initial = await success('read');
  assert.equal(initial.full, true);
  assert.equal(initial.slideCount, 2);
  assert.ok(Math.abs(initial.width - 960) < 0.01 && Math.abs(initial.height - 540) < 0.01);
  assert.equal(initial.units, 'pt');
  assert.equal(initial.slideOrder.length, 2);
  assert.match(initial.structureExpected, /^pptx-v1:[0-9a-f]{64}$/);
  const selected = await success('read', { slide: 1 });
  assert.equal(selected.full, false);
  assert.equal(selected.slides.length, 1);
  assert.equal(selected.slides[0].index, 1);
  assert.deepEqual(selected.slideOrder, initial.slideOrder);
  assert.equal(selected.structureExpected, initial.structureExpected);
  for (const slide of initial.slides) for (const shape of slide.shapes) {
    for (const key of ['x', 'y', 'width', 'height']) assert.ok(Number.isFinite(shape[key]));
  }
  assert.equal((await call('read', { slide: 2 })).code, 'INVALID_SLIDE');
  assert.equal((await call('read', { slide: '1' })).code, 'INVALID_ARGUMENTS');
  check('targeted read retains complete order, dimensions and geometry');

  const first = initial.slides[0].shapes[0];
  const rewritten = await success('exec', { ops: [{ op: 'set_shape_text', ...target(0, first), text: 'Changed title 中文 😀\nNew second paragraph' }] });
  assert.equal(rewritten.complete, true);
  assert.equal(rewritten.document.slideCount, 2);
  assert.equal(rewritten.document.full, true);
  let shape = rewritten.document.slides[0].shapes[0];
  for (const paragraph of shape.paragraphs) {
    assert.equal(paragraph.alignment, first.paragraphs[0].alignment);
    assert.deepEqual(paragraph.runs[0].format, first.paragraphs[0].runs[0].format);
  }
  const format = await success('exec', { ops: [{ op: 'set_shape_text_format', ...target(0, shape), paragraph: 1,
    size: 23, italic: true, color: '#123456', alignment: 'right' }] });
  assert.equal(format.complete, true);
  shape = format.document.slides[0].shapes[0];
  assert.equal(shape.paragraphs[0].runs[0].format.size, 40);
  assert.equal(shape.paragraphs[1].runs[0].format.size, 23);
  assert.equal(shape.paragraphs[1].alignment, 'right');
  const repeated = await success('exec', { ops: [0, 1].map(paragraph => ({ op: 'set_shape_text_format',
    ...target(0, shape), paragraph, color: '#334455' })) });
  assert.equal(repeated.complete, true, 'Same-batch paragraph edits share the initial shape precondition');
  assert.equal(repeated.applied, 2);
  shape = repeated.document.slides[0].shapes[0];
  const combined = await success('exec', { ops: [{ op: 'set_shape_text', ...target(0, shape),
    text: shape.text + '\nThird', font: 'Liberation Sans', size: 26, bold: false, italic: false, color: '#2468ac', alignment: 'center' }] });
  assert.equal(combined.complete, true);
  for (const p of combined.document.slides[0].shapes[0].paragraphs) {
    assert.equal(p.runs[0].format.font, 'Liberation Sans');
    assert.equal(p.runs[0].format.size, 26);
    assert.equal(p.runs[0].format.color, '#2468ac');
    assert.equal(p.alignment, 'center');
  }
  check('text preserves dominant formatting and supports paragraph formatting');

  const layoutState = await success('read');
  let layoutShape = layoutState.slides[0].shapes[0];
  for (const fields of [{}, { width:0 }, { height:-1 }, { x:'12' }, { y:null }]) {
    const rejected = await success('exec', { ops:[{ op:'set_shape_geometry', ...target(0, layoutShape), ...fields }] });
    assert.equal(rejected.results[0].code, 'INVALID_GEOMETRY');
  }
  const moved = await success('exec', { ops:[{ op:'set_shape_geometry', ...target(0, layoutShape), x:52, y:36, width:820, height:105 }] });
  assert.equal(moved.complete, true);
  layoutShape = moved.document.slides[0].shapes[0];
  for (const [key, value] of Object.entries({ x:52, y:36, width:820, height:105 })) assert.ok(Math.abs(layoutShape[key] - value) < 0.001);
  assert.notEqual(layoutShape.expected, first.expected);
  assert.deepEqual(layoutShape.paragraphs, layoutState.slides[0].shapes[0].paragraphs);
  await success('flush');
  await synced(doc => Math.abs(doc.slides[0].shapes[0].width - 820) < 0.001);
  layoutShape = (await success('read')).slides[0].shapes[0];
  check('geometry validates points and synchronizes');
  const bullets = await success('exec', { ops:[{ op:'set_shape_text', ...target(0, layoutShape), text:'• Literal stays\n\nThird item', list:'bullet' }] });
  assert.equal(bullets.complete, true);
  assert.ok(bullets.document.slides[0].shapes[0].paragraphs.every(p => p.list === 'bullet'));
  const inherited = await success('exec', { ops:[{ op:'set_shape_text', ...target(0, bullets.document.slides[0].shapes[0]), text:'• Literal stays\n\nThird changed\n' }] });
  assert.ok(inherited.document.slides[0].shapes[0].paragraphs.every(p => p.list === 'bullet'), 'Default keeps inherited bullets, including blank paragraphs');
  const none = await success('exec', { ops:[{ op:'set_shape_text', ...target(0, inherited.document.slides[0].shapes[0]), text:inherited.document.slides[0].shapes[0].text, list:'none' }] });
  await fs.writeFile(path.join(privateDir, 'list-debug.json'), JSON.stringify({ bullets, inherited, none }, null, 2));
  assert.ok(none.document.slides[0].shapes[0].paragraphs.every(p => p.list === 'none'));
  assert.ok(none.document.slides[0].shapes[0].text.startsWith('• Literal stays'));
  const localList = await success('exec', { ops:[{ op:'set_shape_text_format', ...target(0, none.document.slides[0].shapes[0]), paragraph:2, list:'bullet' }] });
  assert.deepEqual(localList.document.slides[0].shapes[0].paragraphs.map(p => p.list), ['none','none','bullet','none']);
  await success('flush');
  await synced(doc => doc.slides[0].shapes[0].paragraphs[2].list === 'bullet');
  check('explicit lists preserve literal symbols and defaults, clear blank bullets and support paragraph styles');

  let state = await success('read');
  const misplaced = await success('exec', { ops: [{ op: 'set_shape_text', ...target(1, state.slides[0].shapes[0]), text: 'Wrong page' }] });
  assert.equal(misplaced.results[0].code, 'TARGET_NOT_ON_SLIDE');
  assert.equal(misplaced.document.slideCount, 2);
  const stale = await success('exec', { ops: [{ op: 'set_shape_text', ...target(0, first), expected: 'stale', text: 'Stale' }] });
  assert.equal(stale.results[0].code, 'CONFLICT');
  check('wrong-page target and stale state have distinct failures and fresh snapshots');

  const insertion = await success('exec', { ops: [{ op: 'insert_slide', afterSlideId: state.slideOrder[0].id,
    expected: state.structureExpected, title: 'Project review', body: 'Objectives\nResults\nNext steps',
    font: 'Liberation Sans', titleSize: 34, bodySize: 24, titleColor: '#112244', bodyColor: '#334455' }] });
  assert.equal(insertion.complete, true, JSON.stringify(insertion.results));
  state = insertion.document;
  assert.equal(state.full, true);
  assert.equal(state.slideCount, 3);
  assert.equal(state.slideOrder[1].id, insertion.results[0].slideId);
  assert.equal(insertion.results[0].shapeIds.length, 2);
  assert.equal(state.slides[1].shapes[0].text, 'Project review');
  assert.equal(state.slides[1].shapes[1].text, 'Objectives\nResults\nNext steps');
  assert.deepEqual(state.slides[0].shapes, (await success('read', { slide: 0 })).slides[0].shapes);
  assert.equal(state.slides[2].shapes[0].text, initial.slides[1].shapes[0].text);
  await synced(doc => doc.slideCount === 3 && doc.slides[1].shapes[0].text === 'Project review');
  assert.equal((await success('exec', { ops: [{ op: 'insert_slide', afterSlideId: state.slideOrder[0].id,
    expected: initial.structureExpected, title: 'Stale insertion', body: '' }] })).results[0].code, 'CONFLICT');
  check('real anchored insertion broadcasts to peer, preserves other slides and rejects stale structure');

  const flushed = await success('flush');
  assert.equal(flushed.saveAcknowledged, true);
  assert.equal(flushed.persistence, 'collaboration');
  assert.equal(flushed.saveStatus.localModified, false);
  assert.equal((await call('flush', { page: 1 })).code, 'INVALID_ARGUMENTS');
  assert.equal((await success('read')).slideCount, 3);
  check('native flush acknowledges collaboration without closing either editor');
  const snapshotReply = await (await human.request.post(info.base_url + '/agent/office/snapshot', {
    form: { vid: repositoryId, path: '', name }
  })).json();
  assert.equal(snapshotReply.success, true, 'Snapshot: ' + snapshotReply.errorCode + ' ' + snapshotReply.message);
  const snapshot = snapshotReply.data;
  assert.equal(snapshot.source, 'COLLABORATIVE_SNAPSHOT');
  assert.equal(snapshot.repositoryUpdated, false);
  assert.ok(snapshot.changesIndex > 0);
  const snapshotFile = path.join(privateDir, 'snapshot.pptx');
  await fs.writeFile(snapshotFile, Buffer.from(snapshot.snapshotBase64, 'base64'));
  const parsedSnapshot = JSON.parse(java('java', ['-cp', privateDir + ':' + classpath, 'OfficeSheetsSlidesProbe', 'read', snapshotFile]));
  assert.equal(parsedSnapshot.slides.length, 3);
  assert.equal(parsedSnapshot.slides[1][0].text, 'Project review');
  assert.equal(parsedSnapshot.slides[1][1].text, 'Objectives\nResults\nNext steps');
  await fs.writeFile(path.join(evidence, 'snapshot-poi.json'), JSON.stringify(parsedSnapshot, null, 2));
  report.snapshot = { sha256: snapshot.sha256, bytes: snapshot.bytes, changesIndex: snapshot.changesIndex, source: snapshot.source };
  check('server materializes current saved increments while both editors stay open');

  for (const number of [1, 2, 3]) {
    const shot = await success('screenshot', { page: number });
    assert.equal(shot.page, number); assert.equal(shot.pageCount, 3); assert.equal(shot.view, 'fit-page');
    await fs.writeFile(path.join(evidence, 'page-' + number + '.png'), Buffer.from(shot.png, 'base64'));
  }
  assert.equal((await call('screenshot', { page: 4 })).code, 'PAGE_OUT_OF_RANGE');
  assert.equal((await call('screenshot', { page: 0 })).code, 'INVALID_ARGUMENTS');
  check('worker screenshots navigate and repaint requested pages with validated bounds');

  state = await success('read');
  const durable = await success('exec', { ops: [{ op: 'insert_slide', afterSlideId: state.slideOrder[0].id,
    expected: state.structureExpected, title: 'Persistent inserted slide', body: 'Saved and reopened', font: 'Liberation Sans' }] });
  assert.equal(durable.complete, true);
  const durableShape = durable.document.slides[1].shapes[1];
  const durableLayout = await success('exec', { ops:[
    { op:'set_shape_geometry', ...target(1, durableShape), x:64, y:145, width:810, height:290 },
    { op:'set_shape_text', ...target(1, durableShape), text:'Saved and reopened\n• Literal retained\n', list:'none' }
  ] });
  assert.equal(durableLayout.complete, true);
  const durableNone = await success('exec', { ops:[{ op:'set_shape_text_format', ...target(1, durableLayout.document.slides[1].shapes[1]), list:'bullet', paragraph:1, size:22 }] });
  assert.equal(durableNone.complete, true);
  await success('flush');
  await closeWorker();
  await page.close();
  for (let attempt = 0; attempt < 45; attempt++) {
    const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST' });
    const response = await human.request.get(new URL(link.fileLink, info.base_url + '/').href);
    const savedFile = path.join(privateDir, 'saved.pptx');
    await fs.writeFile(savedFile, await response.body());
    const saved = JSON.parse(java('java', ['-cp', privateDir + ':' + classpath, 'OfficeSheetsSlidesProbe', 'read', savedFile]));
    if (saved.slides.length === 4 && saved.slides[1][0].text === 'Persistent inserted slide') {
      await fs.writeFile(path.join(evidence, 'saved-poi.json'), JSON.stringify(saved, null, 2));
      break;
    }
    assert.ok(attempt < 44, 'Inserted slide was not present in the persisted PPTX');
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  await openHuman(name);
  await openWorker(name);
  const reopened = await success('read');
  assert.equal(reopened.slideCount, 4);
  assert.equal(reopened.slides[1].shapes[0].text, 'Persistent inserted slide');
  const reopenedBody = reopened.slides[1].shapes[1];
  for (const [key,value] of Object.entries({ x:64,y:145,width:810,height:290 })) assert.ok(Math.abs(reopenedBody[key] - value) < 0.001);
  assert.equal(reopenedBody.text, 'Saved and reopened\n• Literal retained\n');
  assert.deepEqual(reopenedBody.paragraphs.map(p => p.list), ['none','bullet','none']);
  assert.equal(reopenedBody.paragraphs[1].runs[0].format.size, 22);
  check('inserted slide, geometry and explicit lists survive saved PPTX reopen');
  report.passed = true;
} catch (error) {
  report.error = error.stack;
  throw error;
} finally {
  await fs.writeFile(path.join(evidence, 'result.json'), JSON.stringify(report, null, 2));
  if (worker && worker.exitCode === null) {
    await call('close').catch(() => {});
    await Promise.race([workerExit, new Promise(resolve => setTimeout(resolve, 8000))]);
    if (worker.exitCode === null) worker.kill('SIGTERM');
  }
  await browser.close();
  console.log('Report:', path.join(evidence, 'result.json'));
}
