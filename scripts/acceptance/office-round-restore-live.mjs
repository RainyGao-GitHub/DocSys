import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { createServer } from 'node:http';
import { createHash, randomUUID } from 'node:crypto';
import { python } from '../office/word-handoff-live.mjs';

const base = process.env.DOCSYS_BASE;
assert.match(base, /^http:\/\/127\.0\.0\.1:810[13]\/DocSystem$/);
const runtime = path.join(process.env.DOCSYS_HOME, 'browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(path.join(runtime, 'node_modules/playwright-core/index.mjs'));
const output = path.resolve(process.argv[2]);
await fs.mkdir(output, { recursive: true });
const resume = process.argv[4];
const evidence = resume ? path.resolve(resume) : await fs.mkdtemp(path.join(output, 'contract-2-'));
console.log(evidence);
const fixture = new URL('./office_round_restore_checks.py', import.meta.url).pathname;
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
let edit, flow;
// Drive the exact production office_edit path with deterministic tool calls.
const modelServer = createServer(async (req, res) => {
  let raw = '';
  for await (const piece of req) raw += piece;
  const request = JSON.parse(raw);
  const alreadyCalled = request.messages.some(m => m.role === 'tool' || String(m.content).startsWith('[TOOL_RESULT'));
  const review = request.messages.some(m => String(m.content).startsWith('You are the read-only DocSys task completion reviewer.'));
  let call;
  if (!review && request.stream) {
    if (flow) {
      call = flow.calls[flow.next++];
      if (flow.next === 3 && flow.afterEdit) {
        try { await flow.afterEdit(); } catch (error) { flow.error = error; }
      }
    } else if (!alreadyCalled && edit) call = { name:'office_edit', args:edit };
  }
  const message = call ? { tool_calls: [{ index: 0, id: call.name, type: 'function',
    function: { name: call.name, arguments: JSON.stringify(call.args) } }] }
    : { content: review ? '{"complete":false,"missing":["后续操作未完成"]}' : '已处理发运材料，请核对。' };
  const finish = call ? 'tool_calls' : 'stop';
  if (request.stream) {
    res.setHeader('Content-Type', 'text/event-stream');
    res.end('data: ' + JSON.stringify({ choices: [{ index: 0, delta: message, finish_reason: null }] }) + '\n\ndata: '
      + JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: finish }] }) + '\n\ndata: [DONE]\n\n');
  } else res.end(JSON.stringify({ choices: [{ message: { role: 'assistant', ...message }, finish_reason: finish }] }));
});
await new Promise(resolve => modelServer.listen(0, '127.0.0.1', resolve));
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
async function api(route, args, method, form = false) {
  const reply = await context.request.fetch(base + route, { method: method || (args ? 'POST' : 'GET'),
    ...(args ? form ? { form: args } : { data: args } : {}), timeout: 90000 });
  return reply.json();
}
async function ok(...args) {
  const body = await api(...args);
  assert.ok(body.success || body.status === 'ok', JSON.stringify(body).slice(0, 500));
  return body.data;
}
async function waitFor(fn, timeout = 60000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    const value = await fn();
    if (value) return value;
    await pause(350);
  }
  throw Error('Timed out waiting for product state');
}
async function open(target, browserContext = context) {
  const page = await browserContext.newPage();
  await page.goto(base + '/web/office.html?reposId=' + target.vid + '&name=' + encodeURIComponent(Buffer.from(target.name).toString('base64')));
  return page;
}
async function editor(page, format) {
  const frame = await waitFor(async () => {
    const p = page.frames().find(f => f.url().includes('/docsys-ai/index.html'));
    return p && await p.evaluate(() => window.docsysAI?.ready).catch(() => false) ? p : null;
  });
  return (action, extras = {}) => frame.evaluate(req => window.docsysAI.command(req), {
    action, editorInstance: 'restore-acceptance', imageKeys: {}, documentType: { docx:'word', xlsx:'cell', pptx:'slide' }[format], ...extras
  });
}
async function openEditorScenario(model, credentials, withPeer) {
  const label = withPeer ? 'peer-during-round' : 'owner-before-round';
  const folder = resume && withPeer ? await fs.mkdtemp(path.join(evidence, label + '-')) : path.join(evidence, label);
  const continuing = resume && !withPeer;
  await fs.mkdir(folder, { recursive:true });
  const load = async name => JSON.parse(await fs.readFile(path.join(folder, name + '.json'), 'utf8'));
  const save = (name, data) => fs.writeFile(path.join(folder, name + '.json'), JSON.stringify(data, null, 2));
  const source = path.join(folder, 'original.docx');
  const py = (mode, ...args) => python('import runpy,sys; runpy.run_path(sys.argv.pop(1),run_name="__main__")', fixture, mode, source, ...args);
  if (!continuing) py('generate');
  const name = 'Dispatch-' + path.basename(evidence) + '-' + path.basename(folder) + '.docx';
  const repoName = 'R1-r3 ' + path.basename(evidence) + ' ' + path.basename(folder);
  const store = await fs.mkdir(path.join(folder, 'repo'), { recursive: true });
  if (!continuing) await ok('/Repos/addRepos.do', { name:repoName, type:1, path:store + '/', verCtrl:withPeer ? 0 : 2,
    verCtrl1:0, isRemote:0, isRemote1:0 }, 'POST', true);
  const repo = (await ok('/Repos/getReposList.do', {}, 'POST', true)).find(r => r.name === repoName);
  const target = { vid:repo.id, path:'', name };
  const form = { reposId:repo.id, path:'', name };
  const history = () => ok('/Doc/getDocHistory.do', form, 'POST', true);
  const state = () => ok('/agent/office/document-state', target, 'POST', true);
  const waitClosed = () => waitFor(async () => {
    const info = await state();
    return !info.repositoryStale && info.editing.editors === 0;
  });
  const snapshot = async label => {
    const { snapshotBase64, ...receipt } = await ok('/agent/office/snapshot', target, 'POST', true);
    const file = path.join(folder, label + '.docx');
    await fs.writeFile(file, Buffer.from(snapshotBase64, 'base64'));
    await save(label + '-receipt', receipt);
    return file;
  };
  const check = (label, file, mode) => save(label, JSON.parse(py(mode, file)));
  if (!continuing) {
    const bytes = await fs.readFile(source);
    const upload = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { ...form, reposId:String(repo.id),
      type:'1', size:String(bytes.length), uploadFile:{ name, mimeType:'application/octet-stream', buffer:bytes } } });
    assert.equal((await upload.json()).status, 'ok');
    await save('upload-history', await waitFor(async () => {
      const list = await history();
      return list?.length && list;
    }));
  }
  const owner = await open(target);
  await editor(owner, 'docx');
  const ownerText = 'Operations note: reserve bay three for the late truck.';
  const peerText = 'Review: dock capacity confirmed by finance.';
  const aiText = 'Dispatch report: 28 orders';
  const word = page => page.frames().find(f => f.url().includes('/documenteditor/main/index.html'));
  const saveEditor = async page => {
    const frame = word(page);
    await frame.evaluate(() => window.editor.asc_Save(true));
    await frame.waitForFunction(() => window.editor.P8 && !window.editor.isDocumentModified());
  };
  const typeParagraph = async (page, text) => {
    await word(page).locator('#area_id').focus();
    await page.keyboard.press('Control+End');
    await page.keyboard.press('End');
    await page.keyboard.press('Enter');
    await page.keyboard.insertText(text);
    const read = await editor(page, 'docx');
    await waitFor(async () => (await read('read')).elements.some(p => p.text === text), 10000);
    await saveEditor(page);
  };
  let peerContext, peerId, peerName, peer, chatPage, sessionId, run, chat, pending;
  const navigations = [];
  const recordNavigation = frame => {
    if (frame === owner.mainFrame() || frame === word(owner)) navigations.push(frame.url());
  };
  try {
    if (continuing) {
      ({ sessionId } = await load('request'));
      run = await load('run');
    } else {
      await typeParagraph(owner, ownerText);
      pending = await waitFor(async () => {
        const info = await state();
        return info.repositoryStale && info.editing.editors === 1 && info;
      });
      await save('owner-open-state', pending);
      await check('owner-before-check', await snapshot('owner-before'), 'owner');
      await owner.screenshot({ path:path.join(folder, 'owner-before.png') });
      if (withPeer) {
        peerName = 'finance-' + randomUUID().slice(0, 8);
        const password = randomUUID();
        await ok('/Manage/addUser.do', { name:peerName, realName:peerName, pwd:createHash('md5').update(password).digest('hex'), type:0 }, 'POST', true);
        peerContext = await browser.newContext({ viewport:{ width:1440, height:1000 } });
        const login = await peerContext.request.post(base + '/User/login.do', { form:{ userName:peerName,
          pwd:Buffer.from(password).toString('base64'), rememberMe:0 } });
        const body = await login.json();
        assert.equal(body.status, 'ok', body.msgInfo);
        peerId = body.data.id;
        const rights = { userId:peerId, reposId:repo.id, isAdmin:0, access:1,
          editEn:1, addEn:0, deleteEn:0, downloadEn:1, heritable:1 };
        await ok('/Repos/configReposAuth.do', rights, 'POST', true);
        await ok('/Repos/configDocAuth.do', { ...rights, docId:0, pid:0, path:'', name:'', level:0, type:2 }, 'POST', true);
        const link = await peerContext.request.post(base + '/Bussiness/getDocOfficeLink.do', {
          form:{ ...form, preview:'office', urlStyle:'REST' }
        });
        const linkBody = await link.json();
        await save('peer-access', { status:linkBody.status, errorCode:linkBody.errorCode,
          editEn:linkBody.data?.editEn, userName:linkBody.data?.userName });
        assert.equal(linkBody.data?.editEn, 1, linkBody.msgInfo);
        assert.equal(linkBody.data.userName, peerName);
      }
      flow = { calls:[{ name:'office_read', args:target }, { name:'office_edit', args:{ ...target, ops:[
        { op:'set_paragraph_text', paragraph:0, expectedText:'Dispatch report: 24 orders', text:aiText }
      ] } }], next:0, afterEdit: withPeer && (async () => {
        peer = await open(target, peerContext);
        const command = await editor(peer, 'docx');
        await waitFor(async () => (await command('read')).elements.some(p => p.text === aiText));
        await peer.bringToFront();
        await word(peer).locator('#area_id').focus();
        await peer.keyboard.press('Control+Home');
        await peer.keyboard.press('ArrowDown');
        await peer.keyboard.press('End');
        await peer.keyboard.type(' confirmed by finance.', { delay: 35 });
        const peerRead = await command('read');
        await save('peer-editor-read', peerRead.elements.map(p => p.text));
        await peer.screenshot({ path:path.join(folder, 'peer-input.png') });
        assert.ok(peerRead.elements.some(p => p.text === peerText), 'Peer editor did not apply the full review text');
        await saveEditor(peer);
        await peer.screenshot({ path:path.join(folder, 'peer-during.png') });
        await check('peer-during-check', await snapshot('peer-during'), 'peer-during');
      }) };
      const prompt = '请把发运报告里的已发运数量从 24 改成 28，保留其他内容。';
      const panel = async () => {
        if (!(await owner.locator('#officeAgentChat').isVisible())) await owner.locator('#officeAgentToggle').click();
        const chat = owner.frameLocator('#officeAgentChat');
        await chat.locator('#appContainer.active').waitFor();
        return chat;
      };
      chat = await panel();
      owner.on('framenavigated', recordNavigation);
      await chat.locator('#modelSelect').selectOption(model.selector);
      await chat.locator('#messageInput').fill(prompt);
      const stream = owner.waitForResponse(r => r.url() === base + '/agent/stream' && r.request().method() === 'POST');
      await chat.locator('#sendBtn').click();
      const response = await stream;
      ({ sessionId } = response.request().postDataJSON());
      await save('request', { prompt, sessionId, target });
      const trace = response.text().then(text => fs.writeFile(path.join(folder, 'stream.txt'),
        text.replace(/"confirmToken":"[^"]+"/g, '"confirmToken":"[REDACTED]"'))).catch(error => save('stream-unavailable', error.message));
      run = await waitFor(async () => {
        const current = await ok('/agent/sessions/' + sessionId + '/run');
        if (current?.status === 'waiting_confirmation') {
          const button = owner.frameLocator('#officeAgentChat').locator('#confirmApproveBtn');
          if (await button.isVisible()) await button.click();
        }
        if (current?.finishedAt) return current;
      }, 150000);
      await trace;
      await save('run', run);
      await save('round-navigations', navigations);
      assert.deepEqual(navigations, [], 'Owner editor navigated during the AI round');
      assert.equal(run.steps.find(s => s.name === 'office_edit')?.data?.results?.[0]?.status, 'applied');
      assert.ok(!run.completionWarning, run.completionWarning);
      if (flow.error) throw flow.error;
    }
    const after = await snapshot(continuing ? 'continuation-after' : 'after');
    await check('after-check', after, withPeer ? 'peer-during' : 'owner-ai');
    const savedHistory = await history();
    await save(continuing ? 'continuation-after-history' : 'after-history', savedHistory);
    if (!continuing) {
      assert.deepEqual(savedHistory, await load('upload-history'), 'Round recording wrote a repository version');
      const result = chat.locator('details.tool-card.success').filter({ has: chat.locator('.tool-card-name', { hasText: 'office_edit' }) });
      const processing = chat.locator('details.process-container').filter({ has: result });
      await processing.locator('.process-summary').waitFor();
      if (await processing.getAttribute('open') === null) await processing.locator('.process-summary').click();
      await result.locator('summary').click();
      await result.locator('.tool-card-result').waitFor();
      await owner.screenshot({ path:path.join(folder, 'chat-result.png') });
      await pause(3000); // Include an editor-current poll after the round has finished.
      assert.ok(await owner.locator('#officeAgentChat').isVisible());
      assert.ok(await result.locator('.tool-card-result').isVisible());
      await save('round-navigations', navigations);
      assert.deepEqual(navigations, [], 'Owner editor navigated before undo');
      owner.off('framenavigated', recordNavigation);
    }
    const undoUrl = '/agent/sessions/' + sessionId + '/office/undo/' + run.id;
    const beforeUndo = withPeer ? await waitFor(async () => {
      const info = await state();
      return info.editing.editors === 2 && info;
    }) : await state();
    await save('before-undo-state', beforeUndo);
    assert.equal(beforeUndo.repositoryStale, true);
    if (!continuing) assert.equal(beforeUndo.documentKey, pending.documentKey);
    chatPage = await context.newPage();
    await chatPage.goto(base + '/web/agent/index.html?chatSessionId=' + encodeURIComponent(sessionId));
    const restoredChat = chatPage;
    await restoredChat.locator('#appContainer.active').waitFor();
    const session = restoredChat.locator('.session-item[data-id="' + sessionId + '"]');
    await session.waitFor({ state:'attached' });
    if (!(await session.getAttribute('class')).includes('active')) {
      await restoredChat.locator('#sessionToggleBtn').click();
      await session.click();
    }
    const undoButton = restoredChat.getByRole('button', { name:'撤销 AI 本轮修改', exact:true }).last();
    const submit = async (force = false) => {
      const url = base + undoUrl + (force ? '?force=true' : '');
      const result = chatPage.waitForResponse(r => r.url() === url && r.request().method() === 'POST');
      const confirm = withPeer && new Promise(resolve => chatPage.once('dialog', async dialog => {
        await save('conflict-dialog', dialog.message());
        if (force) await dialog.accept(); else await dialog.dismiss();
        resolve(dialog.message());
      }));
      await undoButton.click();
      if (confirm) assert.ok((await confirm).includes(peerName));
      return (await result).json();
    };
    if (withPeer) {
      const conflict = await submit();
      await save('undo-conflict', conflict);
      assert.equal(conflict.errorCode, 'CONFLICT');
      assert.ok(conflict.data.conflicts[0].laterEdits.every(e => e.user === peerName && e.time > 0));
      assert.ok(conflict.data.conflicts[0].laterEdits.length > 0);
      const afterConflict = await snapshot('after-conflict');
      await check('after-conflict-check', afterConflict, 'peer-during');
      await save('conflict-unchanged-parts', JSON.parse(python(
        'import runpy,sys; runpy.run_path(sys.argv.pop(1),run_name="__main__")', fixture, 'same-live-docx', after, afterConflict)));
      assert.deepEqual(await history(), savedHistory);
    }
    const reloaded = owner.waitForEvent('framenavigated', { predicate: f => f === owner.mainFrame(), timeout:45000 });
    const undone = await submit(withPeer);
    await save('undo-success', undone);
    assert.equal(undone.success, true, JSON.stringify(undone));
    await reloaded;
    await save('restored-history', await history());
    await check('restored-check', await snapshot('restored'), 'owner');
    const joined = await waitFor(async () => {
      const info = await state();
      return info.documentKey !== beforeUndo.documentKey && info.editing.editors === (withPeer ? 2 : 1) && info;
    });
    await save('restored-shared-state', joined);
    for (const [page, actor] of withPeer ? [[owner, 'owner'], [peer, 'finance']] : [[owner, 'owner']]) {
      const { elements } = await (await editor(page, 'docx'))('read');
      assert.equal(elements[0].text, 'Dispatch report: 24 orders');
      assert.ok(elements.some(p => p.text === ownerText));
      assert.ok(elements.every(p => p.text !== peerText));
      await page.screenshot({ path:path.join(folder, 'restored-' + actor + '.png') });
    }
    if (withPeer) await peer.close();
    await chatPage.screenshot({ path:path.join(folder, 'restore-chat.png') });
    await owner.close();
    await waitClosed();
    const reopened = await open(target);
    const read = await editor(reopened, 'docx');
    assert.ok((await read('read')).elements.some(p => p.text === ownerText));
    await saveEditor(reopened);
    await reopened.screenshot({ path:path.join(folder, 'restored-reopened.png') });
    await reopened.close();
    await waitClosed();
    await check('restored-reopened-check', await snapshot('restored-reopened'), 'owner');
    console.log(label + ' passed');
  } catch (error) {
    await save(continuing ? 'continuation-failure' : 'failure', { message:error.message, stack:error.stack });
    if (!owner.isClosed()) await owner.screenshot({ path:path.join(folder, continuing ? 'continuation-failure.png' : 'failure.png') }).catch(() => {});
    throw error;
  } finally {
    flow = undefined;
    if (chatPage) await chatPage.close();
    await owner.close();
    if (peerContext) await peerContext.close();
    if (peerId) await ok('/Manage/delUser.do', { userId:peerId }, 'POST', true);
  }
}
let model;
try {
  const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
  await ok('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: 0 }, 'POST', true);
  model = await ok('/agent/models/custom', { name: 'Contract 2 live ' + path.basename(evidence), modelName: 'acceptance',
    endpoint: 'http://127.0.0.1:' + modelServer.address().port + '/v1', supportsVision: 'false' });
  const formats = process.argv.slice(3);
  if (formats[0] === 'open-editor') {
    if (!resume || !await fs.stat(path.join(evidence, 'owner-before-round/restored-reopened-check.json')).catch(() => false)) {
      await openEditorScenario(model, credentials, false);
    }
    await openEditorScenario(model, credentials, true);
  } else {
  const repos = await ok('/Repos/getReposList.do', {}, 'POST', true);
  for (const format of formats.length ? formats : ['docx', 'xlsx', 'pptx']) {
    const folder = path.join(evidence, format);
    await fs.mkdir(folder);
    const save = (label, obj) => fs.writeFile(path.join(folder, label + '.json'), JSON.stringify(obj, null, 2));
    const source = path.join(folder, 'before.' + format);
    python('import runpy,sys; runpy.run_path(sys.argv.pop(1),run_name="__main__")', fixture, 'generate', source);
    const name = 'R1-' + path.basename(evidence) + '.' + format;
    const prompt = { docx: '请把发运报告里的已发运数量从 24 改成 28，再将复核说明居中。',
      xlsx: '请把发运台账里的已发运数量从 24 改成 28，再加粗复核备注。',
      pptx: '请把周会简报的发运数量从 24 改成 28，再把复核说明字号设为 28 磅。' }[format];
    const verCtrl = format === 'docx' ? 2 : 0;
    let repo = repos.find(r => r.type === 1 && r.verCtrl === verCtrl);
    if (!repo) {
      const name = 'Contract 2 ' + path.basename(evidence);
      const store = await fs.mkdir(path.join(folder, 'repo'), { recursive: true });
      await ok('/Repos/addRepos.do', { name, type:1, path:store + '/', verCtrl, verCtrl1:0, isRemote:0, isRemote1:0 }, 'POST', true);
      repo = (await ok('/Repos/getReposList.do', {}, 'POST', true)).find(r => r.name === name);
    }
    const target = { vid: repo.id, path: '', name };
    const historyForm = { reposId: target.vid, path: '', name };
    const snapshot = async label => {
      const data = await ok('/agent/office/snapshot', target, 'POST', true);
      const file = path.join(folder, label + '.' + format);
      await fs.writeFile(file, Buffer.from(data.snapshotBase64, 'base64'));
      delete data.snapshotBase64;
      await save(label + '-receipt', data);
      return file;
    };
    const check = (label, file, expected) => save(label, JSON.parse(python(
      'import runpy,sys; runpy.run_path(sys.argv.pop(1),run_name="__main__")', fixture, expected, source, file)));
    const bytes = await fs.readFile(source);
    const upload = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { ...historyForm, reposId: String(target.vid),
      type: '1', size: String(bytes.length), uploadFile: { name, mimeType: 'application/octet-stream', buffer: bytes } } });
    assert.equal((await upload.json()).status, 'ok');
    const history = () => ok('/Doc/getDocHistory.do', historyForm, 'POST', true);
    await save('before-history', await history());
    await pause(3000); // The upload's asynchronous history commit holds the file lock.
    let page = await open(target);
    const readArgs = format === 'xlsx' ? { sheet:'Dispatch', range:'A1:C3' } : {};
    let command = await editor(page, format).catch(async error => {
      await page.screenshot({ path:path.join(folder, 'open-failure.png') });
      throw error;
    });
    const state = await command('read', readArgs);
    await page.close();
    let ops;
    if (format === 'docx') {
      const [a, b, c] = state.elements;
      ops = [{ op:'set_paragraph_text', paragraph:a.index, expectedText:a.text, text:'Dispatch report: 28 orders' },
        { op:'set_paragraph_format', paragraph:b.index, expectedText:b.text, alignment:'center' },
        { op:'set_paragraph_text', paragraph:c.index, expectedText:'outdated', text:'Must stay original' }];
    } else if (format === 'xlsx') {
      const cell = address => state.cells.find(c => c.address === address).expected;
      ops = [{ op:'set_cell_value', sheetId:state.sheet.id, cell:'B2', expected:cell('B2'), value:28 },
        { op:'set_cell_format', sheetId:state.sheet.id, cell:'C2', expected:cell('C2'), bold:true },
        { op:'set_cell_value', sheetId:state.sheet.id, cell:'A3', expected:'outdated', value:'Must stay original' }];
    } else {
      const [a, b, c] = state.slides[0].shapes;
      ops = [{ op:'set_shape_text', slide:0, shapeId:a.id, expected:a.expected, text:'Dispatch report: 28 orders' },
        { op:'set_shape_text_format', slide:0, shapeId:b.id, expected:b.expected, size:28 },
        { op:'set_shape_text', slide:0, shapeId:c.id, expected:'outdated', text:'Must stay original' }];
    }
    edit = { ...target, ops };
    const { sessionId } = await ok('/agent/sessions', { title: prompt });
    const runUrl = '/agent/sessions/' + sessionId + '/run';
    const stream = context.request.post(base + '/agent/stream', { data: { modelId:model.selector, sessionId, command:prompt, autoLearn:false }, timeout: 120000 });
    stream.catch(() => {});
    const approved = new Set();
    const run = await waitFor(async () => {
      const state = await ok(runUrl);
      if (!state) return;
      if (state.status === 'waiting_confirmation' && !approved.has(state.confirmation.confirmToken)) {
        assert.equal(state.steps.at(-1).arguments.name, name);
        approved.add(state.confirmation.confirmToken);
        await ok('/agent/confirm', { confirmToken:state.confirmation.confirmToken, action:'approve' });
      }
      if (state.finishedAt) return state;
    }, 110000);
    const trace = (await (await stream).text()).replace(/"confirmToken":"[^"]+"/g, '"confirmToken":"[REDACTED]"');
    await fs.writeFile(path.join(folder, 'stream.txt'), trace);
    await save('run', run);
    assert.deepEqual(run.steps.find(s => s.name === 'office_edit')?.data?.results?.map(r => r.status), ['applied', 'applied', 'failed']);
    await save('after-history', await history());
    await check('saved-check', await snapshot('saved'), 'edited');
    page = await open(target);
    command = await editor(page, format);
    await command('read', readArgs);
    await check('reopened-check', await snapshot('reopened'), 'edited');
    await page.screenshot({ path:path.join(folder, 'reopened.png') });
    const undoUrl = '/agent/sessions/' + sessionId + '/office/undo/' + run.id;
    let undone;
    if (format === 'xlsx') {
      await page.close();
      // Use a second authenticated editor context for a later collaborative save.
      const { live } = await import('../office/word-handoff-live.mjs');
      const peer = await live(folder, format);
      try {
        Object.assign(peer.target, historyForm);
        await peer.login();
        const participant = await peer.open(true);
        const read = await participant.read('Dispatch', 'A3:C3');
        const cell = read.cells.find(c => c.address === 'C3');
        assert.equal((await participant.command({ action:'exec', ops:[{ op:'set_cell_value', sheetId:read.sheet.id,
          cell:'C3', expected:cell.expected, value:'Confirmed by finance' }] })).applied, 1);
        await peer.snapshot('peer-saved', participant);
        await participant.page.close();
        await peer.waitClosed();
      } finally { await peer.close(); }
      const beforeConflict = await snapshot('before-conflict');
      const chat = await context.newPage();
      await chat.goto(base + '/web/agent/index.html');
      await chat.locator('#appContainer.active').waitFor();
      const item = chat.locator('.session-item[data-id="' + sessionId + '"]');
      await item.waitFor({ state:'attached' });
      if (!(await item.getAttribute('class')).includes('active')) {
        await chat.click('#sessionToggleBtn');
        await item.click();
      }
      const button = chat.getByRole('button', { name:'撤销 AI 本轮修改', exact:true }).last();
      const submit = async (accept) => {
        const dialog = chat.waitForEvent('dialog');
        const conflictResponse = chat.waitForResponse(r => r.url() === base + undoUrl && r.request().method() === 'POST');
        const forceResponse = accept && chat.waitForResponse(r => r.url() === base + undoUrl + '?force=true' && r.request().method() === 'POST');
        const click = button.click();
        const question = await dialog;
        await save('conflict-dialog', question.message());
        if (accept) await question.accept(); else await question.dismiss();
        await click;
        assert.match(question.message(), /财务复核/);
        return (await (accept ? forceResponse : conflictResponse)).json();
      };
      const conflict = await submit(false);
      await save('undo-conflict', conflict);
      assert.equal(conflict.errorCode, 'CONFLICT');
      assert.ok(conflict.data.conflicts[0].laterEdits.some(e => e.user === '财务复核' && e.time > 0));
      assert.deepEqual(await fs.readFile(await snapshot('after-conflict')), await fs.readFile(beforeConflict));
      await check('peer-check', beforeConflict, 'peer');
      undone = await submit(true);
      await chat.getByRole('button', { name:'已撤销 AI 本轮修改', exact:true }).last().waitFor();
      await chat.screenshot({ path:path.join(folder, 'restore-chat.png') });
      await chat.close();
    } else if (format !== 'docx') await page.close();
    const reloaded = format === 'docx' && page.waitForEvent('framenavigated', { predicate: f => f === page.mainFrame(), timeout:45000 });
    if (reloaded) reloaded.catch(() => {});
    if (!undone) undone = await api(undoUrl, undefined, 'POST');
    await save('undo-success', undone);
    assert.equal(undone.success, true, JSON.stringify(undone));
    assert.equal(undone.data.files[0].target.name, name);
    await save('restored-history', await history());
    await check('restored-check', await snapshot('restored'), 'original');
    if (reloaded) {
      await reloaded;
      const current = await (await editor(page, format))('read');
      assert.equal(current.elements[0].text, 'Dispatch report: 24 orders');
    } else page = await open(target);
    await editor(page, format);
    const editorFrame = page.frames().find(f => f.url().includes('editor/main/index.html'));
    await editorFrame.evaluate(() => (window.editor || window.Asc.editor).asc_Save(true));
    await page.screenshot({ path:path.join(folder, 'restored-reopened.png') });
    await page.close();
    await waitFor(async () => (await ok('/agent/office/document-state', target, 'POST', true)).editing.editors === 0);
    await check('restored-reopened-check', await snapshot('restored-reopened'), 'original');
    console.log(format + ' passed');
  }
  }
} finally {
  if (model) await ok('/agent/models/custom/' + model.id, undefined, 'DELETE');
  await browser.close();
  modelServer.close();
}
