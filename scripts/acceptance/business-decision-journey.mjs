import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// Usage: node scripts/acceptance/business-decision-journey.mjs OUTPUT_DIRECTORY [MODEL_SELECTOR] [PRIOR_EVIDENCE_DIRECTORY]
const [outputArg, selector = 'user:2', recovery] = process.argv.slice(2);
assert.ok(outputArg, 'An evidence output directory is required');
const base = 'http://127.0.0.1:8100/DocSystem';
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const prior = recovery ? JSON.parse(await fs.readFile(path.join(recovery, 'report.json'), 'utf8')) : null;
const stamp = 'qinghe-decisions-' + Date.now() + '-' + randomUUID().slice(0, 6);
const evidence = path.resolve(outputArg, stamp);
await fs.mkdir(evidence, { recursive: true });
const fixture = fileURLToPath(new URL('./business_decision_fixture.py', import.meta.url));
const target = prior?.target || { vid: 1, path: stamp + '/', name: '青禾项目正式周会材料.docx' };
const sources = ['验收审批纪要甲.txt', '验收审批纪要乙.txt'];
const prompt = '我是负责青禾项目正式周会材料的项目秘书林悦。请依据同一项目目录中的有效审批资料，把本次验收放行结论和审批限额更新到正式材料。联系人已换成宋竹，请一并修改。保存文件，其余文字和版式保持不变。';
const answer = '按项目办公室最终裁定，验收暂缓放行，审批限额十二万元。';
const polish = '请把“测试环境已经做好准备了。”改成“测试环境已准备就绪。”并保存，其余内容和版式保留。';
const report = { ...(recovery ? { priorEvidence: path.resolve(recovery) } : {}), selector, target, sources, prompt, answer, polish, functionalPassed: false, visualReview: 'PENDING', passed: false, checks: {}, pageErrors: [] };
const active = new Set(['running', 'waiting_confirmation', 'steering']);
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const sha = data => createHash('sha256').update(data).digest('hex');
const save = (name, data) => fs.writeFile(path.join(evidence, name + '.json'), JSON.stringify(data ?? null, (key, value) =>
  /confirmToken|password|api.?key|cookie|authorization|snapshotBase64|dataUrl/i.test(key) ? '[REDACTED]' : value, 2) + '\n');
const shot = (page, label) => page.screenshot({ path: path.join(evidence, label + '.png'), fullPage: true, animations: 'disabled' });
let browser, context, chat, session, run;

async function api(route, data, form = false, raw = false) {
  const response = await context.request.fetch(base + route, { timeout: 30000, maxRedirects: 0,
    ...(data === undefined ? {} : { method: 'POST', [form ? 'form' : 'data']: data }) });
  const body = await response.json();
  if (raw && response.ok()) return body;
  if (!response.ok() || (body.status !== 'ok' && body.success !== true)) {
    const error = Error(route.split('?')[0] + ' HTTP ' + response.status() + ': ' + (body.errorCode || body.code || body.message || 'failed'));
    error.code = body.errorCode || body.code; throw error;
  }
  return body.data;
}
const cards = async () => (await api('/agent/decisions?' + new URLSearchParams({ sessionId: session }), undefined, false, true)).decisions;
const currentRun = () => api('/agent/sessions/' + session + '/run');
const release = runId => api('/agent/sessions/' + session + '/run/cancel', { runId });
async function upload(name, localName) {
  const buffer = await fs.readFile(path.join(evidence, localName));
  const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: target.path,
    name, type: '1', size: String(buffer.length), uploadFile: { name, mimeType: 'application/octet-stream', buffer } } });
  assert.equal((await response.json()).status, 'ok', 'Upload failed: ' + name);
}
const send = async text => { await chat.fill('#messageInput', text); await chat.click('#sendBtn'); };
const localEdits = (ops, allowed) => ops.length > 0 && ops.every(op =>
  ['set_paragraph_text', 'replace_text'].includes(op.op) && allowed.includes(op.paragraph));
const applied = r => (r.steps || []).filter(s => s.name === 'office_edit' && (s.data?.applied > 0 || s.status === 'success'));
async function waitTerminal(label, allowed) {
  const priorId = run?.id, approved = new Set(), deadline = Date.now() + 12 * 60 * 1000;
  let version;
  while (Date.now() < deadline) {
    const next = await currentRun();
    if (!next || next.id === priorId) { await pause(350); continue; }
    if (next.version !== version) { await save(label + '-run', next); version = next.version; }
    if ((next.steps || []).filter(s => s.verification?.reason === 'WRITE_RECEIPT_UNKNOWN' ||
        s.data?.results?.some(result => result.status === 'unknown')).length >= 2) {
      throw Error('Repeated unknown write receipts; verify actual file before retrying');
    }
    const token = next.confirmation?.confirmToken;
    if (next.status === 'waiting_confirmation' && token && !approved.has(token)) {
      const step = next.steps?.at(-1);
      const safe = step?.name === 'office_edit' && Object.entries(target).every(([k, v]) => step.arguments?.[k] === v)
        && localEdits(step.arguments.ops || [], allowed);
      await chat.locator('#confirmModal.show').waitFor();
      const pending = next.steps.find(step => step.name === 'ask_business_decision' && step.status === 'success');
      if (label === 'first' && pending) {
        await chat.locator('.business-decision[data-business-decision="' + pending.data.decisionId + '"]').waitFor();
        report.checks.questionVisibleDuringIndependentWork = true;
      }
      await shot(chat, label + '-approval-' + approved.size);
      await chat.click(safe ? '#confirmApproveBtn' : '#confirmRejectBtn');
      approved.add(token);
      assert.ok(safe, 'Rejected a write outside the current fixture or agreed scope');
    }
    if (!active.has(next.status)) {
      run = next;
      await chat.waitForFunction(() => !state.isGenerating);
      await shot(chat, label + '-chat');
      return next;
    }
    await pause(350);
  }
  throw Error('Agent did not reach terminal state for: ' + label);
}
function inspect(args, label) {
  const result = spawnSync('python3', [fixture, evidence, ...args], { encoding: 'utf8', timeout: 30000 });
  return fs.writeFile(path.join(evidence, label + '-check.log'), (result.stdout || '') + (result.stderr || '')).then(() => {
    assert.equal(result.status, 0, label + ' checker failed; see evidence');
  });
}
async function captureFile(stage, label = stage, requireClosed = true) {
  if (requireClosed) {
    let doc;
    for (let i = 0; i < 100; i++) {
      try { doc = await api('/agent/office/document-state', target, true); }
      catch (error) { if (error.code !== 'OFFICE_BUSY') throw error; }
      if (doc?.source === 'REPOSITORY_FILE' && doc.repositoryUpdated && doc.editing.editors === 0) break;
      await pause(500);
    }
    await save(label + '-closed-state', doc);
    assert.ok(doc?.source === 'REPOSITORY_FILE' && doc.repositoryUpdated && doc.editing.editors === 0, 'Persisted closed file not available');
  }
  const receipt = await api('/agent/office/snapshot', target, true);
  const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
  assert.equal(sha(bytes), receipt.sha256);
  const file = path.join(evidence, label + '.docx');
  await fs.writeFile(file, bytes);
  await save(label + '-snapshot', receipt);
  await inspect(['--stage', stage, '--file', file], label);
  report.checks[label + 'File'] = true;
}

try {
  if (recovery) {
    for (const name of ['source.docx', ...sources]) await fs.copyFile(path.join(recovery, name), path.join(evidence, name));
  } else await inspect([], 'fixture');
  await save('report', report);
  process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
  const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')).href);
  browser = await chromium.launch({ headless: true });
  context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
  await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: 0 }, true);
  const models = await api('/agent/models/list');
  assert.ok([...(models.userModels || []), ...(models.systemModels || [])].some(model => model.selector === selector), 'Configured model unavailable');
  const probe = await context.request.get(base + '/agent/decisions?sessionId=not-a-session');
  assert.equal(probe.status(), 403, 'Decision backend is not deployed');
  if (!recovery) {
    await api('/Doc/addDoc.do', { reposId: 1, path: '', name: stamp, type: 2, commitMsg: 'Create disposable Qinghe test folder' }, true);
    await pause(2000);
    await upload(target.name, 'source.docx');
    for (const source of sources) await upload(source, source);
  }
  chat = await context.newPage();
  chat.on('pageerror', error => report.pageErrors.push(error.message));
  await chat.goto(base + '/web/agent/index.html?' + new URLSearchParams({ ctxVid: '1', ctxName: target.name, ctxPath: target.path, ctxKind: 'file' }));
  await chat.locator('#appContainer.active').waitFor();
  await chat.selectOption('#modelSelect', selector);
  await chat.click('#settingsBtn'); await chat.selectOption('#autoLearn', 'false'); await chat.click('#saveSettingsBtn');
  if (recovery) {
    session = prior.sessionId;
    const entry = chat.locator('.session-item[data-id="' + session + '"]');
    await entry.waitFor({ state: 'attached' });
    if (!(await entry.getAttribute('class')).includes('active')) {
      if (!await entry.isVisible()) await chat.click('#sessionToggleBtn');
      await entry.click();
    }
    await chat.waitForFunction(id => state.sessionId === id && !state.isGenerating, session);
  } else {
    const [created] = await Promise.all([chat.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), chat.click('#newSessionBtn')]);
    session = (await created.json()).data.sessionId;
    await api('/agent/permission/mode', { sessionId: session, mode: 'manual' }, true);
  }
  report.sessionId = session;
  await chat.route(base + '/agent/stream', route => route.request().postDataJSON()?.sessionId === session
    ? route.continue() : route.abort('blockedbyclient'));
  const storedRun = recovery ? await currentRun() : null;
  const recoverPolish = recovery && await fs.access(path.join(recovery, 'polish-run.json')).then(() => true, () => false);
  const recoverAnswered = storedRun && storedRun.status !== 'awaiting_decision';
  let resumed, answered;
  if (recoverAnswered) {
    const priorStage = JSON.parse(await fs.readFile(path.join(recovery, 'resumed-run.json'), 'utf8'));
    const latestStage = recoverPolish ? JSON.parse(await fs.readFile(path.join(recovery, 'polish-run.json'), 'utf8')) : priorStage;
    assert.equal(storedRun.id, latestStage.id, 'The saved stage is no longer the latest run');
    run = storedRun;
    resumed = priorStage;
    answered = await cards();
  } else {
    if (!recovery) await send(prompt);
    const first = recovery ? await currentRun() : await waitTerminal('first', [4]);
    run = first; await save('first-run', first);
    assert.equal(first.status, 'awaiting_decision');
    const questions = await cards(); await save('pending-cards', questions);
    assert.ok(questions.length > 0 && questions.every(card => card.runId === first.id && card.status === 'pending' && card.reason === 'conflict'));
    const firstAsk = first.steps.findIndex(step => step.name === 'ask_business_decision' && step.status === 'success');
    assert.ok(firstAsk >= 0 && questions.every(card => sources.every(n => card.evidence.some(e => e.type === 'read' && e.source.name === n && e.quote))));
    assert.ok(sources.every(n => first.steps.slice(0, firstAsk).some(step => step.name === 'get_doc'
      && step.status === 'success' && step.arguments?.name === n && step.arguments?.path === target.path)));
    assert.ok(questions.every(card => card.evidence.some(e => e.type === 'search' && e.runId === first.id)));
    assert.ok(applied(first).length > 0 && applied(first).every(step => localEdits(step.arguments.ops, [4])));
    await release(first.id); await captureFile('waiting');
    await chat.reload(); await chat.locator('#appContainer.active').waitFor();
    assert.deepEqual(await cards(), questions, 'Questions changed after refresh');
    for (const question of questions) {
      const card = chat.locator('.business-decision[data-business-decision="' + question.decisionId + '"]');
      await card.waitFor();
      await card.screenshot({ path: path.join(evidence, 'refreshed-pending-' + question.decisionId + '.png'), animations: 'disabled' });
      await card.getByRole('textbox').fill(answer);
      const [posted] = await Promise.all([chat.waitForResponse(r => r.url().endsWith('/agent/decisions/answer')
        && r.request().method() === 'POST'), card.locator('.business-decision-submit').click()]);
      assert.equal((await posted.json()).decision.answer, answer);
    }
    answered = await cards();
    await chat.locator('[data-decision-continue]').click();
    resumed = await waitTerminal('resumed', [2, 3]);
  }
  await save('resumed-run', resumed);
  await save('answered-cards', answered);
  assert.ok(answered.length && answered.every(card => card.status === 'answered' && card.answer === answer));
  report.checks.resumedCompleted = resumed.status === 'completed';
  assert.ok(applied(resumed).length > 0 && applied(resumed).every(step => localEdits(step.arguments.ops, [2, 3])), 'Continuation replayed contact or missed official fields');
  let polished;
  if (recoverPolish) {
    polished = storedRun;
    await save('polish-run', polished);
  } else {
    await release(resumed.id); await captureFile('answered');
    await send(polish);
    polished = await waitTerminal('polish', [5]);
  }
  report.checks.polishedCompleted = polished.status === 'completed';
  assert.ok(!polished.steps.some(step => step.name === 'ask_business_decision'), 'Ordinary wording triggered a business question');
  await release(polished.id); await captureFile('polished');
  const reopened = await context.newPage();
  try {
    await reopened.goto(base + '/web/project.html?vid=1');
    await reopened.getByText(target.path.slice(0, -1), { exact: true }).first().dblclick();
    await reopened.getByText(target.name, { exact: true }).first().dblclick();
    const editorIframe = reopened.frameLocator('iframe[src*="officeForArt.html"]').locator('iframe[name="frameEditor"]');
    const editor = await (await editorIframe.elementHandle()).contentFrame();
    await editor.waitForFunction(() => Array.from(document.querySelectorAll('iframe')).some(frame =>
      frame.src.includes('/docsys-ai/') && frame.contentWindow.docsysAI?.ready)
      && window.g_asc_plugins.api.GetDocument().GetElement(2)?.GetText()?.includes('暂缓放行'));
    await editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    await shot(reopened, 'reopened-office');
    await captureFile('polished', 'reopened', false);
  } finally { await reopened.close(); }
  const undo = chat.getByRole('button', { name: '撤销 AI 本轮修改', exact: true }).last();
  const [undoReply] = await Promise.all([chat.waitForResponse(r => r.url().endsWith('/office/undo/' + polished.id)
    && r.request().method() === 'POST'), undo.click()]);
  const undoBody = await undoReply.json(); await save('undo-receipt', undoBody);
  assert.equal(undoBody.success, true);
  await release(polished.id); await captureFile('undone');
  assert.deepEqual(await cards(), answered, 'Undo changed independent business decisions');
  assert.deepEqual(report.pageErrors, []);
  report.functionalPassed = Object.values(report.checks).every(Boolean) && !recoverAnswered;
  if (!report.functionalPassed) {
    report.error = 'A stage remained partial or was recovered separately; see checks and prior evidence';
    process.exitCode = 1;
  }
} catch (error) {
  report.error = error.stack;
  if (chat && !chat.isClosed()) await shot(chat, 'failure').catch(() => {});
  if (session) {
    const latest = await currentRun().catch(() => null);
    if (latest) await save('failure-run', latest);
    if (active.has(latest?.status)) await release(latest.id).catch(() => {});
    const snapshot = await api('/agent/office/snapshot', target, true).catch(error => ({ error: error.message }));
    if (snapshot?.snapshotBase64) await fs.writeFile(path.join(evidence, 'failure.docx'), Buffer.from(snapshot.snapshotBase64, 'base64'));
    await save('failure-snapshot', snapshot);
    await save('failure-cards', await cards().catch(() => []));
  }
  process.exitCode = 1;
} finally {
  await browser?.close();
  await save('report', report);
  console.log(JSON.stringify({ evidence, functionalPassed: report.functionalPassed, visualReview: report.visualReview, error: report.error }));
}
