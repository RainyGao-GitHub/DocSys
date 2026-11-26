import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
assert.equal(info.base_url, 'http://127.0.0.1:8102/DocSystem');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-8102-'));
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const model = JSON.parse(await fs.readFile(path.join(instance, 'private/real-office-model.json'), 'utf8'));
const prior = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const base = info.base_url;
const stamp = Date.now();
const name = '上海科技大学-实时验收-' + stamp + '.docx';
const title = '上海科技大学协作验收';
const introduction = '上海科技大学注重科研创新和人才培养。';
const humanMarker = ' HUMAN_' + stamp;
const report = { scope: 'REAL_MODEL_AGENT_AND_HUMAN_KEYBOARD', model: model.modelName,
  modelVisionVerified: model.supportsVision, file: name, repositoryId: prior.repositoryId,
  fixture: 'SYNTHETIC_DOCX_NO_FORMULAS', checks: {}, confirmations: [], passed: false };
let human, chat, agentPage;
async function api(route, data, form = false, method = 'POST') {
  const response = await context.request.fetch(base + route, { method, ...(data ? { [form ? 'form' : 'data']: data } : {}) });
  const body = await response.json();
  assert.equal(response.status(), 200, 'HTTP failed for ' + route);
  assert.ok(body.success === true || body.status === 'ok', 'Application rejected ' + route);
  return body.data;
}
async function humanEditor() {
  const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: prior.repositoryId, path: '', name, preview: 'office', urlStyle: 'REST' }, true);
  const page = await context.newPage();
  const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-p0/';
  const config = { documentType: 'word', type: 'desktop', width: '100%', height: '100%',
    document: { fileType: 'docx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
    editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, base + '/').href,
      user: { id: String(link.userId), name: users.admin.name }, coEditing: { mode: 'fast', change: false },
      plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: ['asc.{CE7B2F38-9AB6-470F-9E60-E1C82F964AB0}'] } } };
  await page.route('**/real-human-editor.html', route => route.fulfill({ contentType: 'text/html',
    body: '<html><head><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
  await page.goto(base + '/real-human-editor.html');
  await page.waitForFunction(() => window.ready === true, undefined, { timeout: 45000 });
  let plugin;
  for (let i = 0; i < 150; i++) {
    plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
    if (plugin && await plugin.evaluate(() => window.p0?.ready).catch(() => false)) break;
    await page.waitForTimeout(100);
  }
  assert.ok(plugin, 'Human test reader failed to load');
  assert.equal(page.frames().some(frame => frame.url().includes('/sdkjs-plugins/docsys-ai/')), false);
  const command = operation => plugin.evaluate(operation => window.p0.command(operation), operation);
  const editor = page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
  return { page, editor, command };
}
async function snapshot() { return api('/agent/sessions/' + chat + '/run', undefined, false, 'GET'); }
function java(tool, parameters) {
  const result = spawnSync(path.join(info.java_home, 'bin', tool), parameters, { encoding: 'utf8', timeout: 30000 });
  assert.equal(result.status, 0, 'POI verification process failed');
  return result.stdout;
}
try {
  await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' }, true);
  const app = path.join(instance, 'runtime/tomcat/webapps/DocSystem');
  const probe = path.join(instance, 'private/real-poi');
  await fs.mkdir(probe, { recursive: true });
  const cp = path.join(app, 'WEB-INF/lib/*');
  java('javac', ['-encoding', 'UTF-8', '-cp', cp, '-d', probe,
    new URL('./OfficeCoEditP0Probe.java', import.meta.url).pathname, new URL('./OfficeCoEditOpsProbe.java', import.meta.url).pathname]);
  const fixturePath = path.join(probe, 'fixture.docx');
  java('java', ['-cp', probe + ':' + cp, 'OfficeCoEditP0Probe', 'create', fixturePath]);
  const fixture = await fs.readFile(fixturePath);
  const upload = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: {
    reposId: String(prior.repositoryId), path: '', name, type: '1', size: String(fixture.length),
    uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: fixture } } });
  assert.equal((await upload.json()).status, 'ok');
  const testPlugin = path.join(app, 'web/static/office-editor/sdkjs-plugins/docsys-p0');
  await fs.mkdir(testPlugin, { recursive: true });
  for (const file of ['config.json', 'index.html', 'p0.js']) await fs.copyFile(new URL('./office-coedit-p0/' + file, import.meta.url), path.join(testPlugin, file));
  human = await humanEditor();
  console.log(JSON.stringify({ phase: 'human-editor-ready' }));
  report.checks.humanUsesNoProductPlugin = true;
  agentPage = await context.newPage();
  await agentPage.goto(base + '/web/agent/index.html');
  await agentPage.locator('#appContainer.active').waitFor();
  await agentPage.locator('#modelSelect option[value="' + model.selector + '"]').waitFor({ state: 'attached' });
  await agentPage.selectOption('#modelSelect', model.selector);
  const [created] = await Promise.all([agentPage.waitForResponse(response => response.url().endsWith('/agent/sessions') && response.request().method() === 'POST'), agentPage.click('#newSessionBtn')]);
  chat = (await created.json()).data.sessionId;
  const prompt = '请直接完成以下DOCX实时协作编辑：仓库ID ' + prior.repositoryId + '，根目录path=""，name="' + name + '"。'
    + '先office_read读取活动文档。在最前插入标题“' + title + '”，标题居中、加粗、16磅；将Preserved introduction整段润色为“' + introduction + '”。'
    + '正文Human concurrent paragraph由真人同时编辑，完整保留它，不改动Preserved ending。'
    + '每次写前的expectedText必须来自office_read，不使用get_doc的磁盘索引。操作后再office_read核对，并office_screenshot检查版面。'
    + '通过确认卡执行，不要询问需求；只执行本请求，勿修改其他文件。最终说明编辑器内结果与磁盘保存的核验边界。';
  await agentPage.fill('#messageInput', prompt);
  await agentPage.click('#sendBtn');
  console.log(JSON.stringify({ phase: 'real-model-request-started' }));
  let typed = false, done, firstAppliedAt, firstHumanSeenAt, cursorVisible = false;
  const approved = new Set();
  const deadline = Date.now() + 240000;
  while (Date.now() < deadline) {
    const run = await snapshot();
    if (await agentPage.locator('#confirmModal.show').isVisible()) {
      const token = run?.confirmation?.confirmToken;
      if (token && !approved.has(token)) {
        const details = await agentPage.locator('#confirmMsg').innerText();
        assert.ok(details.includes(name) && details.includes('原文='), 'Office confirmation omitted concrete ops');
        report.confirmations.push({ operation: await agentPage.locator('#confirmOp').innerText(), details });
        await agentPage.screenshot({ path: path.join(instance, 'evidence/real-office-confirm-' + approved.size + '.png') });
        if (!typed) {
          const before = await human.command({ action: 'read' });
          const index = before.findIndex(paragraph => paragraph.text === 'Human concurrent paragraph');
          assert.ok(index >= 0);
          await human.command({ action: 'select', index });
          await human.editor.locator('#area_id').focus();
          await human.page.keyboard.press('ArrowLeft');
          // Keyboard input continues while the approved AI operation starts.
          await Promise.all([human.page.keyboard.type(humanMarker, { delay: 35 }), agentPage.click('#confirmApproveBtn')]);
          typed = true;
        } else await agentPage.click('#confirmApproveBtn');
        approved.add(token);
        console.log(JSON.stringify({ phase: 'office-confirmed', count: approved.size }));
      }
    }
    if (run?.steps?.some(step => step.name === 'office_edit' && step.status === 'success')) {
      firstAppliedAt ??= Date.now();
      const state = await human.command({ action: 'read' });
      if (state.some(paragraph => paragraph.text === title) && !firstHumanSeenAt) firstHumanSeenAt = Date.now();
      const labels = await human.editor.evaluate(display => [...document.querySelectorAll('div')].filter(element => element.childElementCount === 0 && element.textContent === display).map(element => {
        const rect = element.getBoundingClientRect(); return { width: rect.width, height: rect.height, y: rect.y };
      }), 'AI 助手（' + users.admin.name + '）');
      cursorVisible ||= labels.some(rect => rect.width > 0 && rect.height > 0 && rect.y > 100);
    }
    if (run && !['running', 'waiting_confirmation', 'cancelling'].includes(run.status)) { done = run; break; }
    await agentPage.waitForTimeout(150);
  }
  assert.ok(done, 'Real Agent did not finish before deadline');
  report.run = { status: done.status, answer: done.answer, steps: done.steps, meta: done.meta };
  console.log(JSON.stringify({ phase: 'real-model-run-finished', status: done.status,
    tools: done.steps.map(step => ({ name: step.name, status: step.status })) }));
  assert.ok(typed, 'No Office confirmation was executed');
  const edits = done.steps.filter(step => step.name === 'office_edit');
  assert.ok(edits.length > 0 && edits.every(step => step.status === 'success'), 'Real model edit failed');
  const firstRead = done.steps.findIndex(step => step.name === 'office_read' && step.status === 'success');
  const firstEdit = done.steps.findIndex(step => step.name === 'office_edit');
  const finalRead = done.steps.findLastIndex(step => step.name === 'office_read' && step.status === 'success');
  report.checks.realModelReadEditRead = firstRead >= 0 && firstRead < firstEdit && finalRead > firstEdit;
  report.checks.realConfirmationOps = approved.size >= 1;
  report.checks.realModelScreenshot = done.steps.some(step => step.name === 'office_screenshot' && step.status === 'success');
  report.synchronizationAfterReceiptMs = firstHumanSeenAt - firstAppliedAt;
  report.checks.liveHumanSyncWithin2s = firstHumanSeenAt != null && report.synchronizationAfterReceiptMs <= 2000;
  report.checks.visibleAICursor = cursorVisible;
  let live = await human.command({ action: 'read' });
  report.humanLive = live;
  assert.equal(live[0].text, title);
  assert.equal(live[0].alignment, 'center');
  assert.ok(live.some(paragraph => paragraph.text === introduction));
  assert.ok(live.some(paragraph => paragraph.text.includes(humanMarker) && paragraph.text.includes('Human concurrent paragraph')));
  assert.ok(live.some(paragraph => paragraph.text === 'Preserved ending'));
  const lastRead = [...done.steps].reverse().find(step => step.name === 'office_read' && step.status === 'success');
  assert.ok(lastRead?.data?.elements?.some(paragraph => paragraph.text.includes(humanMarker)), 'AI readback lost human input');
  report.checks.concurrentBidirectionalConvergence = true;
  await human.page.screenshot({ path: path.join(instance, 'evidence/real-office-human.png') });
  await agentPage.screenshot({ path: path.join(instance, 'evidence/real-office-agent.png'), fullPage: true });
  // Change the same paragraph after the model's read and before approving its stale write.
  const priorRun = done.id;
  const conflictMarker = ' CONFLICT_HUMAN_' + stamp;
  await agentPage.fill('#messageInput', '继续在同一个DOCX做一次冲突验收：先office_read，再仅调用一次office_edit，'
    + '把Preserved ending整段替换为AI conflict candidate，expectedText取自本次读取。'
    + '若出现CONFLICT，禁止重试或重新编辑，必须office_read核对并保留真人的修改后结束。不要修改其他段落。');
  await agentPage.click('#sendBtn');
  let conflictRun, conflictTyped = false;
  const conflictDeadline = Date.now() + 180000;
  console.log(JSON.stringify({ phase: 'real-same-paragraph-conflict' }));
  while (Date.now() < conflictDeadline) {
    const run = await snapshot();
    if (!run || run.id === priorRun) { await agentPage.waitForTimeout(150); continue; }
    if (run.status === 'waiting_confirmation' && await agentPage.locator('#confirmModal.show').isVisible()) {
      assert.equal(conflictTyped, false, 'The real model retried a conflicting write');
      const requested = run.steps.at(-1);
      assert.equal(requested.name, 'office_edit');
      assert.equal(requested.arguments.ops.length, 1);
      assert.equal(requested.arguments.ops[0].expectedText, 'Preserved ending');
      const current = await human.command({ action: 'read' });
      const index = current.findIndex(paragraph => paragraph.text === 'Preserved ending');
      assert.ok(index >= 0);
      await human.command({ action: 'select', index });
      await human.editor.locator('#area_id').focus();
      await human.page.keyboard.press('ArrowRight');
      await human.page.keyboard.type(conflictMarker, { delay: 20 });
      await human.page.keyboard.press('ArrowUp');
      await agentPage.waitForTimeout(700);
      await agentPage.click('#confirmApproveBtn');
      conflictTyped = true;
    }
    if (!['running', 'waiting_confirmation', 'cancelling'].includes(run.status)) { conflictRun = run; break; }
    await agentPage.waitForTimeout(150);
  }
  assert.ok(conflictRun && conflictTyped, 'Real same-paragraph conflict did not finish');
  const conflictingEdits = conflictRun.steps.filter(step => step.name === 'office_edit');
  assert.equal(conflictingEdits.length, 1, 'The real model retried the conflicting write');
  const conflict = conflictingEdits[0];
  assert.equal(conflict.status, 'failed');
  assert.equal(conflict.data.applied, 0);
  assert.equal(conflict.data.results[0].code, 'CONFLICT');
  live = await human.command({ action: 'read' });
  assert.ok(live.some(paragraph => paragraph.text === 'Preserved ending' + conflictMarker));
  assert.equal(live.some(paragraph => paragraph.text.includes('AI conflict candidate')), false);
  report.conflictRun = { status: conflictRun.status, steps: conflictRun.steps };
  report.checks.realHumanSameParagraphConflict = true;
  report.humanLiveAfterConflict = live;
  console.log(JSON.stringify({ phase: 'waiting-for-idle-save' }));
  await human.editor.locator('#area_id').focus();
  await human.page.keyboard.press('ControlOrMeta+s');
  await human.page.close();
  const leaveAt = Date.now();
  for (let i = 0; i < 150; i++) {
    const doc = await api('/Doc/getDoc.do', { reposId: prior.repositoryId, path: '', name, docType: 1 }, true);
    if (doc.docText?.includes(title) && doc.docText?.includes(humanMarker)) {
      report.persisted = JSON.parse(java('java', ['-cp', probe + ':' + cp, 'OfficeCoEditOpsProbe', doc.localRootPath + doc.path + doc.name]));
      report.savedAfterHumanLeftMs = Date.now() - leaveAt;
      break;
    }
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  assert.ok(report.persisted, 'Idle worker failed to save through normal collaboration channel');
  const savedTitle = report.persisted.paragraphs[0];
  assert.equal(savedTitle.text, title);
  assert.equal(savedTitle.alignment, 'CENTER');
  assert.ok(savedTitle.runs.filter(run => run.text).every(run => run.bold && run.size === 16));
  assert.deepEqual(report.persisted.paragraphs.map(paragraph => paragraph.text), live.map(paragraph => paragraph.text));
  report.checks.poiExactAndHumanPreserved = true;
  const history = await api('/web/static/office-editor/getOfficeDocHistoryList.do', { reposId: prior.repositoryId, path: '', name }, true);
  report.checks.aiVersionAuthor = history.some(entry => entry.userName === 'AI 助手 via ' + users.admin.name);
  report.passed = Object.values(report.checks).every(value => value === true);
} catch (error) {
  report.failure = error.message;
} finally {
  if (chat) {
    try {
      const run = await snapshot();
      if (run && ['running', 'waiting_confirmation', 'cancelling'].includes(run.status)) await api('/agent/sessions/' + chat + '/run/cancel', { runId: run.id });
    } catch { /* Preserve the original acceptance result. */ }
    try { await api('/agent/sessions/' + chat, undefined, false, 'DELETE'); }
    catch { report.cleanupFailed = true; report.passed = false; }
  }
  await browser.close();
  await fs.writeFile(path.join(instance, 'evidence/real-office.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify({ passed: report.passed, checks: report.checks, failure: report.failure }));
if (!report.passed) process.exitCode = 1;
