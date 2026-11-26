import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { setTimeout as pause } from 'node:timers/promises';
import { selectionCases, nativeSelection, placeSelection, showSavedPage, verifyLocations } from './office-selection-native.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const base = 'http://127.0.0.1:8100/DocSystem';
const dev = path.join(os.homedir(), '.local/share/docsys-dev');
const runtime = path.join(dev, 'browser-runtime');
const terminal = new Set(['completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected', 'undone', 'awaiting_decision']);
const snapshotBusy = new Set(['OFFICE_BUSY', 'OFFICE_SAVING', 'OFFICE_CONVERSION_BUSY', 'OFFICE_SAVE_INCOMPLETE']);
const usage = 'node scripts/acceptance/office-journey.mjs OUTPUT selection-all|selection-word|selection-word-beyond|selection-ppt|selection-excel|selection-fixtures [MODEL_SELECTOR]';
const digest = bytes => createHash('sha256').update(bytes).digest('hex');

function redact(key, value) {
  if (/password|api.?key|token|cookie|authorization|snapshotBase64|dataUrl|^png$|endpoint/i.test(key)) return '[REDACTED]';
  if (typeof value !== 'string') return value;
  return value.replace(/data:[^;\s]+;base64,[A-Za-z0-9+/=]+/g, '[INLINE_DATA]')
    .replace(/(https?:\/\/[^\s"<>?]+)\?[^\s"<>]*/g, '$1?[REDACTED]');
}

async function save(file, data) {
  await fs.writeFile(file, JSON.stringify(data, redact, 2) + '\n');
}

function command(executable, args) {
  return spawnSync(executable, args, { cwd: root, encoding: 'utf8', timeout: 60000,
    env: { ...process.env, PYTHONDONTWRITEBYTECODE: '1' } });
}

async function successfulCommand(executable, args, log) {
  const result = command(executable, args);
  if (log) await fs.writeFile(log, (result.stdout ?? '') + (result.stderr ?? ''));
  assert.equal(result.status, 0, result.error?.message || result.stderr || 'Command failed: ' + executable);
  return result.stdout.trim();
}

async function inspect(format, folder, source, candidate, label, original = false) {
  const output = path.join(folder, label + '-checks.json');
  const result = command('python3', ['scripts/acceptance/office_selection_checks.py', format, '--before', source,
    '--after', candidate, '--output', output, ...(original ? ['--expect-original'] : [])]);
  await fs.writeFile(path.join(folder, label + '-checker.log'), (result.stdout ?? '') + (result.stderr ?? ''));
  assert.ok([0, 1, 2].includes(result.status), result.error?.message || result.stderr || 'Independent checker did not finish');
  const report = JSON.parse(await fs.readFile(output, 'utf8'));
  return result.status === 0 && report.passed === true;
}

async function generate(evidence, samples) {
  const classes = path.join(evidence, 'classes');
  await fs.mkdir(classes);
  const java = await successfulCommand('/usr/libexec/java_home', ['-v', '1.8']);
  const poi = path.join(root, 'WebRoot/WEB-INF/lib/*');
  await successfulCommand(path.join(java, 'bin/javac'), ['-encoding', 'UTF-8', '-cp', poi, '-d', classes,
    'scripts/acceptance/OfficeSelectionFixture.java'], path.join(evidence, 'fixture-build.log'));
  for (const sample of samples) {
    await fs.mkdir(sample.folder);
    const source = path.join(sample.folder, 'source.' + sample.format);
    await successfulCommand(path.join(java, 'bin/java'), ['-Djava.awt.headless=true', '-cp', classes + path.delimiter + poi,
      'OfficeSelectionFixture', sample.format, source], path.join(sample.folder, 'fixture.log'));
    sample.checks.sourceFixture = await inspect(sample.format, sample.folder, source, source, 'source', true);
    assert.ok(sample.checks.sourceFixture, 'Generated source failed independent fixture checks: ' + source);
    sample.sourceSha256 = digest(await fs.readFile(source));
    await fs.writeFile(path.join(sample.folder, 'request.txt'), sample.prompt + '\n');
  }
}

function createApi(context) {
  return async function api(route, options = {}) {
    const response = await context.request.fetch(base + route, { timeout: 30000, maxRedirects: 0, ...options });
    const body = await response.json();
    if (!response.ok() || !(body.success === true || body.status === 'ok')) {
      const error = new Error(route + ': ' + (body.errorCode || body.code || response.status()));
      error.code = body.errorCode || body.code;
      throw error;
    }
    return body.data;
  };
}

async function snapshot(api, target, folder, label, requireRepository = false) {
  const deadline = Date.now() + 60000;
  const waits = [];
  let receipt;
  while (true) {
    try {
      receipt = await api('/agent/office/snapshot', { method: 'POST', form: target });
      break;
    } catch (error) {
      if (!snapshotBusy.has(error.code)) throw error;
      waits.push({ code: error.code, at: new Date().toISOString() });
      await save(path.join(folder, label + '-snapshot-waits.json'), waits);
      if (Date.now() >= deadline) throw error;
      await pause(500);
    }
  }
  const { snapshotBase64, ...metadata } = receipt;
  await save(path.join(folder, label + '-receipt.json'), metadata);
  const file = path.join(folder, label + path.extname(target.name));
  const bytes = Buffer.from(snapshotBase64, 'base64');
  await fs.writeFile(file, bytes);
  assert.equal(digest(bytes), receipt.sha256, 'Snapshot receipt does not match the saved bytes');
  if (requireRepository) assert.equal(receipt.source, 'REPOSITORY_FILE', 'Snapshot did not come from the repository file');
  return file;
}

async function waitForRepository(api, target, folder, label) {
  const until = Date.now() + 90000;
  const observations = [];
  while (Date.now() < until) {
    let state;
    try { state = await api('/agent/office/document-state', { method: 'POST', form: target }); }
    catch (error) {
      if (!snapshotBusy.has(error.code)) throw error;
      state = { code: error.code };
    }
    const prior = observations.at(-1)?.state;
    if (JSON.stringify(prior) !== JSON.stringify(state)) {
      observations.push({ at: new Date().toISOString(), state });
      await save(path.join(folder, label + '-state.json'), observations);
    }
    if (state.source === 'REPOSITORY_FILE' && state.repositoryUpdated === true && state.editing.editors === 0) return;
    await pause(1000);
  }
  throw new Error('Closing the editors did not produce a current repository file; see ' + label + '-state.json');
}

function capturePageErrors(page, sample, label) {
  page.on('pageerror', error => sample.pageErrors.push({ page: label, message: error.message, stack: error.stack }));
}

async function openOffice(context, target, sample, label) {
  const page = await context.newPage();
  capturePageErrors(page, sample, label);
  const name = encodeURIComponent(Buffer.from(target.name, 'utf8').toString('base64'));
  try {
    await page.goto(base + '/web/office.html?reposId=1&name=' + name);
    await page.locator('#officeAgentAdd').waitFor({ timeout: 60000 });
    const selector = 'iframe[name="frameEditor"]';
    await page.locator(selector).waitFor({ timeout: 60000 });
    const editor = await (await page.locator(selector).elementHandle()).contentFrame();
    await editor.waitForFunction(format => {
      const api = window.g_asc_plugins?.api;
      const ready = Array.from(document.querySelectorAll('iframe')).some(frame =>
        frame.src.includes('/docsys-ai/') && frame.contentWindow.docsysAI?.ready);
      if (!ready || !api) return false;
      if (format === 'docx') return api.GetDocument().GetElementsCount() > 0;
      if (format === 'pptx') return api.GetPresentation().$D.Le.length > 0;
      return api.GetActiveSheet() != null;
    }, sample.format, { timeout: 60000 });
    return { page, editor, chat: page.frameLocator('#officeAgentChat') };
  } catch (error) {
    await page.screenshot({ path: path.join(sample.folder, label + '-open-failure.png'), timeout: 5000 }).catch(() => {});
    await page.close();
    throw error;
  }
}

async function shot(page, sample, name) {
  const file = name + '.png';
  await page.screenshot({ path: path.join(sample.folder, file), animations: 'disabled', timeout: 10000 });
  sample.screenshots.push(file);
}

async function readChips(chat) {
  const chips = chat.locator('#officeSelectionChips .office-selection-chip');
  return chips.evaluateAll(nodes => nodes.map(node => ({ text: node.innerText.trim(), title: node.getAttribute('title'),
    descriptions: Array.from(node.querySelectorAll('[title]'), child => child.getAttribute('title')) })));
}

async function captureSelections(office, item, sample) {
  const { page, editor, chat } = office;
  const observations = { target: await placeSelection(editor, item.format, item.target) };
  const initialTarget = item.selectionOnly === 'reference' ? item.reference : item.target;
  await placeSelection(editor, item.format, initialTarget);
  await page.locator('#officeAgentAdd').click();
  await page.locator('#officeAgentChat').waitFor();
  await chat.locator('#appContainer.active').waitFor();
  const chips = chat.locator('#officeSelectionChips .office-selection-chip');
  await chips.first().waitFor();
  const targetChips = await readChips(chat);
  assert.equal(targetChips.length, 1);
  assert.match(JSON.stringify(targetChips[0]), /选中内容/);
  assert.doesNotMatch(JSON.stringify(targetChips[0]), /修改目标|参考资料/);
  if (item.format === 'xlsx') assert.match(JSON.stringify(targetChips[0]), /当期费用/);
  const initialPreview = item.selectionOnly === 'reference' ? item.reference.text : item.before;
  assert.ok(JSON.stringify(targetChips[0]).includes(initialPreview), 'The selected preview does not include the selected content');
  if (item.reference) {
    observations.reference = await placeSelection(editor, item.format, item.reference);
    if (item.selectionOnly !== 'reference') {
      await page.locator('#officeAgentAdd').click();
      await chips.nth(1).waitFor();
    }
  }
  observations.chips = await readChips(chat);
  assert.equal(observations.chips.length, item.selectionOnly === 'reference' ? 1 : item.reference ? 2 : 1);
  assert.deepEqual(observations.chips[0], targetChips[0]);
  if (item.reference && item.selectionOnly !== 'reference') {
    const preview = JSON.stringify(observations.chips[1]);
    assert.match(preview, /选中内容/);
    assert.doesNotMatch(preview, /修改目标|参考资料/);
    assert.ok(preview.includes(item.reference.text), 'The reference preview does not identify the selected paragraph');
  }
  await shot(page, sample, 'selection-chips');
  observations.distractor = await placeSelection(editor, item.format, item.distractor);
  observations.afterSwitch = await readChips(chat);
  await save(path.join(sample.folder, 'selections.json'), observations);
  await shot(page, sample, 'selection-chips-after-switch');
  assert.deepEqual(observations.afterSwitch, observations.chips, 'Changing the live editor selection changed the fixed chat chips');
  return observations.chips;
}

async function newChat(office, api, sample, selector) {
  const { page, chat } = office;
  await chat.locator('#modelSelect').selectOption(selector);
  const [created] = await Promise.all([
    page.waitForResponse(response => response.url() === base + '/agent/sessions' && response.request().method() === 'POST'),
    chat.locator('#newSessionBtn').click(),
  ]);
  const reply = await created.json();
  assert.equal(reply.success, true, 'Could not create an independent chat');
  const session = reply.data.sessionId;
  sample.sessionId = session;
  await api('/agent/permission/mode', { method: 'POST', form: { sessionId: session, mode: sample.permissionMode || 'manual' } });
  return session;
}

async function monitorRun(office, api, session, target, sample, dispatch) {
  const { page, chat } = office;
  const route = '/agent/sessions/' + encodeURIComponent(session) + '/run';
  const approvals = new Set();
  sample.approvalMessages = [];
  const deadline = Date.now() + 900000;
  let previous;
  while (Date.now() < deadline) {
    if (dispatch.error) throw new Error(dispatch.error);
    const run = await api(route);
    if (run?.id) {
      sample.runId = run.id;
      if (JSON.stringify(run) !== previous) {
        previous = JSON.stringify(run);
        await save(path.join(sample.folder, 'run.json'), run);
      }
      const steps = run.steps ?? [];
      const unknown = steps.filter(s => s.name === 'office_edit' &&
        (s.data?.results ?? []).some(result => result.status === 'unknown'));
      if (unknown.length >= 2) throw new Error('Repeated unknown write receipts; no edit will be retried');
      if (terminal.has(run.status)) return run;
      if (run.status === 'waiting_confirmation') {
        const token = run.confirmation?.confirmToken;
        assert.ok(token, 'Missing write confirmation token');
        if (!approvals.has(token)) {
          const step = steps.at(-1);
          const permitted = step?.name === 'office_edit'
            && Object.entries(target).every(([key, value]) => step.arguments?.[key] === value);
          await chat.locator('#confirmModal.show').waitFor();
          sample.approvalMessages.push(await chat.locator('#confirmModal.show').innerText());
          await save(path.join(sample.folder, 'approval-messages.json'), sample.approvalMessages);
          await shot(page, sample, 'approval-' + (approvals.size + 1));
          await chat.locator(permitted ? '#confirmApproveBtn' : '#confirmRejectBtn').click();
          assert.ok(permitted, 'Rejected a write not targeting the disposable fixture');
          approvals.add(token);
        }
      }
    }
    await pause(500);
  }
  throw new Error('The real model did not finish within 15 minutes; no edit will be retried');
}

async function sendPrompt(office, item, selector, session, target, sample) {
  const dispatch = {};
  // Observe the real request without supplying any scope, anchor, preview or content payload.
  await office.page.route(base + '/agent/stream', async route => {
    const payload = route.request().postDataJSON();
    await save(path.join(sample.folder, 'dispatch.json'), payload);
    if (payload?.sessionId !== session || payload?.modelId !== selector || payload?.command !== item.prompt || payload?.autoLearn !== false) {
      dispatch.error = 'Blocked chat submission: session, real model, natural-language prompt or learning setting differed';
      await route.abort('blockedbyclient');
      return;
    }
    const selections = payload.officeSelections;
    const previews = item.selectionOnly === 'reference' ? [item.reference.text]
      : item.reference ? [item.before, item.reference.text] : [item.before];
    if (!Array.isArray(selections) || selections.length !== previews.length || selections.some((selection, index) =>
      Object.keys(selection).sort().join(',') !== 'anchor,document,label,preview' || !selection.preview?.includes(previews[index]) || !selection.anchor
      || !Object.entries(target).every(([key, value]) => selection.document?.[key] === value))) {
      dispatch.error = 'Blocked chat submission: the product did not send the captured Office selections';
      await route.abort('blockedbyclient');
      return;
    }
    dispatch.sent = true;
    await route.continue();
  });
  await office.chat.locator('#messageInput').fill(item.prompt);
  await office.chat.locator('#sendBtn').click();
  return dispatch;
}

async function locateChanges(office, item, sample) {
  const { page, editor, chat } = office;
  const links = chat.locator('.office-change-locate');
  await links.first().waitFor();
  const count = await links.count();
  const observations = [];
  for (let index = 0; index < count; index++) {
    // Start each click on the identically named item on the other page/sheet or historical paragraph.
    const prior = await placeSelection(editor, item.format, item.distractor);
    const link = links.nth(index);
    await link.click();
    let selected, status;
    const deadline = Date.now() + 12000;
    do {
      selected = await nativeSelection(editor, item.format);
      status = await page.locator('#officeAgentStatus').innerText();
      if (status === '已定位到改动' && JSON.stringify(selected) !== JSON.stringify(prior)) break;
      await pause(100);
    } while (Date.now() < deadline);
    observations.push({ prior, selected, status, button: await link.innerText() });
    await save(path.join(sample.folder, 'locations.json'), observations);
    await shot(page, sample, 'located-' + (index + 1));
    assert.equal(status, '已定位到改动', 'The product did not confirm the locate click');
  }
  verifyLocations(item, observations.map(e => e.selected));
}

async function checkSaveCard(office, sample) {
  const card = office.chat.locator('.office-result');
  const labels = card.locator('.office-change-head span');
  await labels.first().waitFor();
  const statuses = await labels.allTextContents();
  await save(path.join(sample.folder, 'save-card.json'), statuses);
  return statuses.every(status => status.trim() === '保存已核验 · 协作快照'
    || status.trim() === '保存已核验 · 仓库已更新');
}

async function reopenForScreens(context, item, sample, target, label) {
  const office = await openOffice(context, target, sample, label);
  try {
    const views = item.format === 'docx' ? [null] : item.format === 'pptx' ? [0, 1] : item.sheets;
    for (let i = 0; i < views.length; i++) {
      await showSavedPage(office.editor, item.format, views[i]);
      await shot(office.page, sample, label + '-view-' + (i + 1));
    }
    return office;
  } catch (error) {
    await office.page.close();
    throw error;
  }
}

async function undoInChat(context, sample) {
  const page = await context.newPage();
  capturePageErrors(page, sample, 'undo');
  try {
    const session = encodeURIComponent(sample.sessionId);
    await page.goto(base + '/web/agent/index.html?chatSessionId=' + session);
    await page.locator('.session-item.active[data-id="' + session + '"]').waitFor({ state: 'attached' });
    const undo = page.getByRole('button', { name: '撤销 AI 本轮修改', exact: true });
    await undo.waitFor();
    const [response] = await Promise.all([
      page.waitForResponse(r => r.url() === base + '/agent/sessions/' + session + '/office/undo/' + encodeURIComponent(sample.runId)
        && r.request().method() === 'POST'), undo.click(),
    ]);
    const receipt = await response.json();
    await save(path.join(sample.folder, 'undo-receipt.json'), receipt);
    await page.locator('.office-undo-footer').filter({ has: undo.or(page.getByRole('button',
      { name: '已撤销 AI 本轮修改', exact: true })) }).scrollIntoViewIfNeeded();
    await shot(page, sample, 'undo-chat');
    assert.equal(receipt.success, true, 'Chat undo did not succeed: ' + (receipt.errorCode || receipt.message));
    await page.reload();
    const undone = page.getByRole('button', { name: '已撤销 AI 本轮修改', exact: true });
    await undone.waitFor();
    await undone.scrollIntoViewIfNeeded();
    await shot(page, sample, 'undo-chat-reloaded');
  } finally { await page.close(); }
}

async function runSample(context, api, item, sample, selector) {
  const folder = sample.folder;
  const target = { vid: 1, path: '', name: path.basename(path.dirname(folder)) + '-' + item.id + '.' + item.format };
  const source = path.join(folder, 'source.' + item.format);
  const snapshotCheck = async (label, original = false, requireRepository = false) =>
    inspect(item.format, folder, source, await snapshot(api, target, folder, label, requireRepository), label, original);
  sample.target = target;
  sample.permissionMode = item.permissionMode || 'manual';
  let office, run, upload, stopped = false;
  const runRoute = () => '/agent/sessions/' + encodeURIComponent(sample.sessionId) + '/run';
  const stop = async () => {
    if (!sample.runId || stopped) return;
    const receipt = await api(runRoute() + '/cancel', { method: 'POST', data: { runId: sample.runId } });
    stopped = true;
    await save(path.join(folder, 'editor-release-receipt.json'), receipt);
  };
  const stage = async (name, action) => {
    try { sample.checks[name] = (await action()) !== false; }
    catch (error) { sample.checks[name] = false; sample.errors[name] = error.message; }
    return sample.checks[name];
  };
  try {
    const buffer = await fs.readFile(source);
    const reply = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '',
      name: target.name, type: '1', size: String(buffer.length), uploadFile: { name: target.name, buffer, mimeType: 'application/octet-stream' } } });
    assert.ok(reply.ok() && (await reply.json()).status === 'ok', 'Upload not confirmed');
    upload = true;
    sample.checks.uploadedOriginal = await snapshotCheck('uploaded', true, true);
    assert.ok(sample.checks.uploadedOriginal, 'Uploaded copy differs from the source');
    office = await openOffice(context, target, sample, 'open');
    await office.page.locator('#officeAgentToggle').click();
    const session = await newChat(office, api, sample, selector);
    const chips = await captureSelections(office, item, sample);
    sample.checks.fixedNativeChips = true;
    const beforeSend = await readChips(office.chat);
    await save(path.join(folder, 'chips-before-send.json'), beforeSend);
    assert.deepEqual(beforeSend, chips, 'The fixed chips changed before the message was sent');
    const dispatch = await sendPrompt(office, item, selector, session, target, sample);
    await stage('changedSelectionAfterSend', async () => {
      const submitted = office.chat.locator('.message.user').last();
      await submitted.locator('.office-selection-chip').first().waitFor();
      await office.chat.locator('#officeSelectionChips').waitFor({state: 'hidden'});
      const frozen = await submitted.locator('.office-selection-chip').allTextContents();
      const next = await placeSelection(office.editor, item.format, item.target);
      await placeSelection(office.editor, item.format, item.distractor);
      assert.deepEqual(await submitted.locator('.office-selection-chip').allTextContents(), frozen);
      await save(path.join(folder, 'after-send-selection.json'), {frozen, next});
    });
    await stage('realModelCompleted', async () => {
      run = await monitorRun(office, api, session, target, sample, dispatch);
      sample.runStatus = run.status;
      assert.ok(dispatch.sent && run.status === 'completed', 'The real model run did not complete: ' + run.status);
      if (item.beyondSelection) assert.ok(sample.approvalMessages.some(message => message.includes('超出你在文档中选中的范围')),
        'The out-of-selection write did not show the required confirmation');
    });
    if (!run) await stage('releasedAfterInterruptedRun', stop);
    await stage('chatScreenshot', () => shot(office.page, sample, 'chat-result'));
    const edits = run?.steps?.filter(step => step.name === 'office_edit') ?? [];
    sample.checks.writeReceipts = edits.length > 0 && edits.every(step => step.status === 'success' && step.data?.complete === true
      && step.data?.applied > 0 && step.data.results?.every(result => result.status === 'applied'));
    const verifications = run?.steps?.filter(step => step.name === 'office_verify') ?? [];
    // Excel can verify several ranges; require a real acknowledged save, not the model's answer.
    sample.checks.saveReceipt = verifications.some(step => step.status === 'success' && step.data?.saveAcknowledged === true
      && step.verification?.status === 'VERIFIED');
    await stage('liveFile', () => snapshotCheck('live'));
    if (run) {
      await stage('resultSaveLabels', () => checkSaveCard(office, sample));
      await stage('locate', () => locateChanges(office, item, sample));
    }
    const closed = await stage('closed', async () => {
      await office.page.close();
      office = undefined;
      await stop();
      await waitForRepository(api, target, folder, 'closed');
    });
    if (!closed) return;
    await stage('savedFile', () => snapshotCheck('saved', false, true));
    await stage('reopened', async () => {
      office = await reopenForScreens(context, item, sample, target, 'reopened');
      return snapshotCheck('reopened');
    });
    if (office) { await office.page.close(); office = undefined; }
    if (!run || !edits.some(step => step.data?.results?.some(result => result.status === 'applied'))
        || edits.some(step => step.data?.results?.some(result => result.status === 'unknown'))) {
      sample.skipped.undo = 'The run has no known applied operation or has unknown write receipts';
      return;
    }
    await stage('undoChat', () => undoInChat(context, sample));
    await stage('undoSavedFile', async () => {
      await api(runRoute() + '/cancel', { method: 'POST', data: { runId: run.id } });
      await waitForRepository(api, target, folder, 'undo-closed');
      return snapshotCheck('undo-saved', true, true);
    });
    await stage('undoReopened', async () => {
      office = await reopenForScreens(context, item, sample, target, 'undo-reopened');
      return snapshotCheck('undo-reopened', true);
    });
  } catch (error) {
    sample.errors.journey = error.message;
    if (office && !office.page.isClosed()) await stage('failureScreenshot', () => shot(office.page, sample, 'failure'));
    if (upload && !sample.runId) await stage('failureFile', () => snapshotCheck('failure-state', true));
  } finally {
    if (office && !office.page.isClosed()) await office.page.close();
    if (sample.sessionId && !stopped) await stage('releasedDuringCleanup', stop);
    // Keep the disposable document and its new chat available for reproduction, including on failure.
    sample.checks.noPageErrors = sample.pageErrors.length === 0;
    sample.checks.sourceUnchanged = sample.sourceSha256 === digest(await fs.readFile(source));
    sample.functionalPassed = Object.keys(sample.errors).length === 0 && Object.keys(sample.skipped).length === 0
      && Object.values(sample.checks).every(Boolean);
  }
}

export async function runOfficeSelection([output, scenario, selector = 'user:2']) {
  assert.ok(output, usage);
  const fixturesOnly = scenario === 'selection-fixtures';
  const cases = selectionCases.filter(item => fixturesOnly || scenario === 'selection-all' || item.id === scenario);
  assert.ok(cases.length, usage);
  await fs.mkdir(path.resolve(output), { recursive: true });
  const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'office-selection-'));
  const reportPath = path.join(evidence, 'report.json');
  console.log(JSON.stringify({ evidence, report: reportPath }));
  const report = { scope: fixturesOnly ? 'LOCAL_FIXTURES_ONLY' : 'REAL_UI_REAL_MODEL_NATIVE_SELECTION',
    startedAt: new Date().toISOString(), modelSelector: fixturesOnly ? null : selector, functionalPassed: false,
    visualReview: fixturesOnly ? 'NOT_RUN' : 'PENDING', passed: false,
    samples: cases.map(item => ({ id: item.id, persona: item.persona, format: item.format, prompt: item.prompt,
      folder: path.join(evidence, item.id), checks: {}, errors: {}, skipped: {}, pageErrors: [], screenshots: [],
      visualReview: fixturesOnly ? 'NOT_RUN' : 'PENDING', functionalPassed: false, passed: false })) };
  let browser, context;
  try {
    await generate(evidence, report.samples);
    report.fixturesPassed = true;
    if (!fixturesOnly) {
      process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
      const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
      browser = await chromium.launch({ headless: true });
      context = await browser.newContext({ viewport: { width: 1600, height: 1080 } });
      context.setDefaultTimeout(30000);
      // Restrict the test setting to this isolated Chromium context; no server model config is changed.
      await context.addInitScript(origin => {
        if (location.origin === origin && location.pathname === '/DocSystem/web/agent/index.html') {
          localStorage.setItem('docsys_settings', JSON.stringify({ autoLearn: false }));
        }
      }, new URL(base).origin);
      const api = createApi(context);
      const { username, password } = JSON.parse(await fs.readFile(path.join(dev, 'credentials.json'), 'utf8'));
      await api('/User/login.do', { method: 'POST', form: { userName: username, pwd: Buffer.from(password).toString('base64'), rememberMe: 0 } });
      const selectedModel = models => [...(models.userModels || []), ...(models.systemModels || [])].find(model => model.selector === selector);
      const before = selectedModel(await api('/agent/models/list'));
      assert.ok(before, 'Requested existing model is unavailable: ' + selector);
      report.model = before.modelName;
      for (const [index, item] of cases.entries()) {
        const sample = report.samples[index];
        await runSample(context, api, item, sample, selector);
        await save(reportPath, report);
        console.log(JSON.stringify({ scenario: item.id, folder: sample.folder, functionalPassed: sample.functionalPassed, errors: sample.errors }));
      }
      const after = selectedModel(await api('/agent/models/list'));
      report.modelConfigurationUnchanged = JSON.stringify(before) === JSON.stringify(after);
      report.functionalPassed = report.modelConfigurationUnchanged && report.samples.every(sample => sample.functionalPassed);
    }
  } catch (error) { report.error = error.message; }
  finally {
    await context?.close();
    await browser?.close();
    report.finishedAt = new Date().toISOString();
    await save(reportPath, report);
    console.log(JSON.stringify({ report: reportPath, fixturesPassed: report.fixturesPassed, functionalPassed: report.functionalPassed, visualReview: report.visualReview, error: report.error }));
  }
  return (fixturesOnly ? report.fixturesPassed : report.functionalPassed) ? 0 : 1;
}
