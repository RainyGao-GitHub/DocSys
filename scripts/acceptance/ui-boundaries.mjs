import fs from 'node:fs/promises';
import path from 'node:path';
import { randomBytes } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';

// Run serially after the coordinator has released the global fake-model plan:
// node scripts/acceptance/ui-boundaries.mjs INSTANCE DEDICATED_PLAYWRIGHT_RUNTIME
// Like ui.mjs, execution changes private/model-plan.json. Do not run alongside it.
// Exit codes: 0 = all passed, 1 = failed, 2 = incomplete (screenshot fixture skipped).
const [instanceArg, runtimeArg] = process.argv.slice(2);
if (!instanceArg || !runtimeArg || !path.basename(instanceArg).startsWith('docsys-acceptance-8102-')) {
  throw new Error('Pass the isolated acceptance instance and dedicated browser runtime');
}
const instance = await fs.realpath(instanceArg);
const runtime = await fs.realpath(runtimeArg);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (!path.basename(instance).startsWith('docsys-acceptance-8102-')
    || info.base_url !== 'http://127.0.0.1:8102/DocSystem'
    || await fs.realpath(info.instance) !== instance || info.model_kind !== 'SCRIPTED_FAKE_OPENAI') {
  throw new Error('Only the isolated 8102 acceptance instance is allowed');
}
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const models = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json'), 'utf8'));
if (!users.admin?.name || !users.admin.password || !users.user?.name || !users.user.password
    || users.admin.name === users.user.name || !models.admin) {
  throw new Error('Generated isolated accounts and model selector are required');
}
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const suffix = Date.now().toString(36) + '-' + randomBytes(3).toString('hex');
const evidence = path.join(instance, 'evidence');
const origin = new URL(info.base_url).origin;
const report = { suffix, modelKind: 'SCRIPTED_FAKE_OPENAI', checks: [], scenarios: [],
  pageErrorCount: 0, blockedRequestCount: 0,
  navigation: 'DOM click only when the confirmation overlay covers chat navigation; approvals use normal clicks' };
let stage = 'startup-' + suffix;
const ownedSessions = [];
const activeStatuses = ['running', 'waiting_confirmation', 'cancelling'];
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, serviceWorkers: 'block' });
const otherContext = await browser.newContext({ serviceWorkers: 'block' });

for (const ctx of [context, otherContext]) {
  ctx.setDefaultTimeout(15000);
  ctx.setDefaultNavigationTimeout(20000);
  await ctx.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.origin === origin || url.protocol === 'data:' || url.protocol === 'blob:') {
      await route.continue();
    } else {
      report.blockedRequestCount++;
      await route.abort('blockedbyclient');
    }
  });
  // Never collect console output, request headers, storageState, or raw error messages.
  ctx.on('page', page => page.on('pageerror', () => report.pageErrorCount++));
}

function check(name, condition, fatal = true) {
  stage = name + '-' + suffix;
  report.checks.push({ name: stage, status: condition ? 'passed' : 'failed' });
  if (!condition && fatal) throw new Error('Acceptance assertion failed');
}

async function api(ctx, route, options = {}) {
  if (!route.startsWith('/') || route.startsWith('//')) throw new Error('Application-relative API route required');
  return ctx.request.fetch(info.base_url + route, { timeout: 15000, maxRedirects: 0, ...options });
}

async function agent(route, options = {}) {
  const response = await api(context, '/agent' + route, options);
  const body = await response.json();
  if (!response.ok() || body.success !== true) throw new Error('Agent API failed');
  return body.data;
}

async function until(name, probe, timeout = 20000) {
  stage = name + '-' + suffix;
  const deadline = Date.now() + timeout;
  do {
    const value = await probe();
    if (value) return value;
    await delay(150);
  } while (Date.now() < deadline);
  check(name, false);
}

async function openAgent(page) {
  stage = 'open-agent-' + suffix;
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url() === info.base_url + '/agent/sessions' && r.request().method() === 'GET'),
    page.goto(info.base_url + '/web/agent/index.html')
  ]);
  const sessions = await response.json();
  check('Session list loaded', sessions.success === true && Array.isArray(sessions.data));
  await page.locator('#appContainer.active').waitFor();
  if (sessions.data.length) {
    await page.locator('#sessionList .session-item.active').waitFor({ state: 'attached' });
  }
  await page.waitForFunction(selector => Array.from(document.querySelectorAll('#modelSelect option'))
    .some(option => option.value === selector), models.admin);
  await page.selectOption('#modelSelect', models.admin);
}

async function navigate(page, locator) {
  // Exercise the existing DOM event handler without modifying app state or the overlay.
  if (await page.locator('#confirmModal.show').isVisible()) await locator.dispatchEvent('click');
  else await locator.click();
}

async function newSession(page) {
  stage = 'create-chat-' + suffix;
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url() === info.base_url + '/agent/sessions' && r.request().method() === 'POST'),
    navigate(page, page.locator('#newSessionBtn'))
  ]);
  const result = await response.json();
  check('New chat created', result.success === true && /^[a-zA-Z0-9_-]+$/.test(result.data?.sessionId || ''));
  const id = result.data.sessionId;
  ownedSessions.push(id);
  await page.locator('#sessionList .session-item.active[data-id="' + id + '"]').waitFor({ state: 'attached' });
  await page.waitForFunction(() => !state.isSessionChanging);
  const permission = await agent('/permission?sessionId=' + encodeURIComponent(id));
  check('New chat uses manual approval', permission.mode === 'manual' && permission.rules.length === 0);
  return id;
}

async function switchSession(page, id) {
  stage = 'switch-chat-' + suffix;
  await navigate(page, page.locator('#sessionToggleBtn'));
  const item = page.locator('#sessionList .session-item[data-id="' + id + '"]');
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url() === info.base_url + '/agent/sessions/' + id + '/messages'),
    navigate(page, item)
  ]);
  check('Chat history loaded', (await response.json()).success === true);
  await page.locator('#sessionList .session-item.active[data-id="' + id + '"]').waitFor({ state: 'attached' });
}

async function getDoc(name) {
  const response = await api(context, '/Doc/getDoc.do', { method: 'POST',
    form: { reposId: 1, path: '', name, docType: 1 } });
  if (response.status() !== 200) throw new Error('Business document read failed');
  return response.json();
}

async function startWrite(page, chat) {
  const before = await getDoc(chat.name);
  check(chat.label + ' document does not already exist', before.status === 'fail' && before.errorCode === 'DOC_NOT_FOUND');
  const steps = [{ name: 'write_file', arguments: { vid: 1, path: '', name: chat.name, content: chat.content } }];
  if (chat.label === 'B') steps.push({ name: 'get_doc', arguments: { vid: 1, path: '', name: chat.name } });
  await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: 'ui-boundaries-' + chat.label + '-' + suffix, steps }));
  stage = 'submit-' + chat.label + '-' + suffix;
  await page.fill('#messageInput', chat.command);
  await page.click('#sendBtn');
  await page.locator('#confirmModal.show').waitFor();
  const run = await until(chat.label + ' waits for write approval', async () => {
    const value = await agent('/sessions/' + chat.id + '/run');
    return value?.status === 'waiting_confirmation' && value.confirmation ? value : null;
  });
  check(chat.label + ' pending operation is the requested write', run.query === chat.command
    && run.confirmation.operation === 'write_file'
    && run.steps.some(step => step.name === 'write_file' && step.arguments?.name === chat.name));
  chat.runId = run.id;
  chat.confirmToken = run.confirmation.confirmToken;
  const pending = await agent('/confirm/pending?sessionId=' + chat.id);
  check(chat.label + ' has exactly its own pending approval', pending.items.length === 1
    && pending.items[0].confirmToken === chat.confirmToken);
}

async function assertChat(page, own, foreign) {
  stage = 'visible-chat-' + own.label + '-' + suffix;
  await page.waitForFunction(({ command, content }) =>
    document.getElementById('messagesList').innerText.includes(command)
    && document.getElementById('confirmModal').classList.contains('show')
    && document.getElementById('confirmMsg').innerText.includes(content), { command: own.command, content: own.content });
  const messages = await page.locator('#messagesList').innerText();
  const confirmation = await page.locator('#confirmModal').innerText();
  check(own.label + ' shows only its own request and confirmation', messages.includes(own.command)
    && !messages.includes(foreign.command) && !messages.includes(foreign.content)
    && confirmation.includes(own.name) && confirmation.includes(own.content)
    && !confirmation.includes(foreign.name) && !confirmation.includes(foreign.content));
  check(own.label + ' confirmation queue belongs to the selected chat', await page.evaluate(token =>
    currentConfirm?.token === token && pendingConfirms.every(item => item.token === token), own.confirmToken));
}

async function decide(page, chat, action) {
  stage = action + '-' + chat.label + '-' + suffix;
  const [response] = await Promise.all([
    page.waitForResponse(r => r.url() === info.base_url + '/agent/confirm' && r.request().method() === 'POST'),
    page.click(action === 'reject' ? '#confirmRejectBtn' : '#confirmApproveBtn')
  ]);
  const request = response.request().postDataJSON();
  const result = await response.json();
  check(action + ' targets only ' + chat.label, request.confirmToken === chat.confirmToken
    && request.action === action && result.success === true);
}

async function cancelOwnedRuns() {
  for (const id of ownedSessions) {
    const run = await agent('/sessions/' + id + '/run');
    if (!run || !activeStatuses.includes(run.status)) continue;
    await agent('/sessions/' + id + '/run/cancel', { method: 'POST', data: { runId: run.id } });
    await until('Own test run cleanup completed', async () => {
      const current = await agent('/sessions/' + id + '/run');
      return current && !activeStatuses.includes(current.status);
    });
  }
}

async function scenario(name, test) {
  const item = { name: name + '-' + suffix };
  report.scenarios.push(item);
  const firstCheck = report.checks.length;
  const page = await context.newPage();
  stage = item.name;
  try {
    await test(page);
    const checks = report.checks.slice(firstCheck);
    item.status = checks.some(check => check.status === 'failed') ? 'failed'
      : checks.some(check => check.status === 'skipped') ? 'skipped' : 'passed';
  } catch (error) {
    item.status = 'failed';
    item.failure = { stage, type: error.name === 'TimeoutError' ? 'TimeoutError' : 'Error' };
    if (!page.isClosed() && await page.locator('#appContainer.active').isVisible()) {
      await page.screenshot({ path: path.join(evidence, name + '-failure-' + suffix + '.png'), fullPage: true }).catch(() => {});
    }
  } finally {
    await page.close();
  }
}

try {
  for (const [ctx, user, label] of [[context, users.admin, 'owner'], [otherContext, users.user, 'second-user']]) {
    stage = 'login-' + label + '-' + suffix;
    const response = await api(ctx, '/User/login.do', { method: 'POST', form: { userName: user.name,
      pwd: Buffer.from(user.password).toString('base64'), rememberMe: '0' } });
    check('Generated ' + label + ' login', response.status() === 200 && (await response.json()).status === 'ok');
    const sessions = await (await api(ctx, '/agent/sessions')).json();
    check(label + ' sessions readable', sessions.success === true && Array.isArray(sessions.data));
    // Both generated accounts use the same fake server. Never replace a live run's plan.
    for (const session of sessions.data) {
      const result = await (await api(ctx, '/agent/sessions/' + encodeURIComponent(session.sessionId) + '/run')).json();
      check('No active ' + label + ' run before replacing model plan', result.success === true
        && (!result.data || !activeStatuses.includes(result.data.status)));
    }
  }

  await scenario('chat-boundaries', async page => {
    const a = { label: 'A', name: 'ui-boundary-A-' + suffix + '.txt', content: 'A_PRIVATE_BODY_' + suffix,
      command: 'A-' + suffix + ' create the A approval test document' };
    const b = { label: 'B', name: 'ui-boundary-B-' + suffix + '.txt', content: 'B_PRIVATE_BODY_' + suffix,
      command: 'B-' + suffix + ' create and verify the B approval test document' };
    try {
      await openAgent(page);
      a.id = await newSession(page);
      await startWrite(page, a);
      await assertChat(page, a, b);
      b.id = await newSession(page);
      check('Creating B hides A request and approval', (await page.locator('#messagesList').innerText()).trim() === ''
        && !await page.locator('#confirmModal.show').isVisible());
      await switchSession(page, a.id);
      await assertChat(page, a, b);
      await switchSession(page, b.id);
      check('Switching to empty B hides A request and approval', (await page.locator('#messagesList').innerText()).trim() === ''
        && !await page.locator('#confirmModal.show').isVisible());
      await startWrite(page, b);
      await assertChat(page, b, a);
      check('A and B have different pending approvals', a.confirmToken !== b.confirmToken);

      // Hold a real A response until B is selected; do not mock pending data or tokens.
      const pendingUrl = info.base_url + '/agent/confirm/pending?sessionId=' + a.id;
      let held = false, delivered = false, routeFailed = false, release;
      const gate = new Promise(resolve => { release = resolve; });
      const handler = async route => {
        try {
          const response = await route.fetch({ maxRedirects: 0, timeout: 15000 });
          held = true;
          await gate;
          await route.fulfill({ response });
          delivered = true;
        } catch { routeFailed = true; }
      };
      await page.route(pendingUrl, handler, { times: 1 });
      try {
        await switchSession(page, a.id);
        await assertChat(page, a, b);
        await until('A pending response held', () => {
          if (routeFailed) throw new Error('Real pending response could not be delayed');
          return held;
        });
        await switchSession(page, b.id);
        await assertChat(page, b, a);
        release();
        await until('A pending response delivered after switching to B', () => {
          if (routeFailed) throw new Error('Delayed response delivery failed');
          return delivered;
        });
        // Observe across the 1200 ms run-poll interval, including hidden queued confirmations.
        let isolated = true;
        for (let sample = 0; sample < 10; sample++) {
          isolated = await page.evaluate(({ token, foreignCommand, foreignContent }) =>
            currentConfirm?.token === token && pendingConfirms.every(item => item.token === token)
            && !document.getElementById('messagesList').innerText.includes(foreignCommand)
            && !document.getElementById('confirmModal').innerText.includes(foreignContent),
          { token: b.confirmToken, foreignCommand: a.command, foreignContent: a.content }) && isolated;
          await delay(150);
        }
        check('Late A pending response cannot enter B confirmation queue', isolated, false);
        await page.screenshot({ path: path.join(evidence, 'ui-boundaries-late-response-' + suffix + '.png'), fullPage: true });
      } finally {
        release();
        await page.unroute(pendingUrl, handler);
      }

      await switchSession(page, a.id);
      await assertChat(page, a, b);
      await decide(page, a, 'reject');
      const rejected = await until('A reaches a terminal state after rejection', async () => {
        const run = await agent('/sessions/' + a.id + '/run');
        return run && !activeStatuses.includes(run.status) ? run : null;
      });
      check('Only A was rejected', rejected.id === a.runId && rejected.status === 'rejected');
      const bWaiting = await agent('/sessions/' + b.id + '/run');
      const bPending = await agent('/confirm/pending?sessionId=' + b.id);
      check('Rejecting A leaves B approval untouched', bWaiting.id === b.runId
        && bWaiting.status === 'waiting_confirmation' && bWaiting.confirmation?.confirmToken === b.confirmToken
        && bPending.items.length === 1 && bPending.items[0].confirmToken === b.confirmToken);
      const aDoc = await getDoc(a.name);
      const bBeforeApproval = await getDoc(b.name);
      check('Rejected A has no real document', aDoc.status === 'fail' && aDoc.errorCode === 'DOC_NOT_FOUND');
      check('B has no real document before approval', bBeforeApproval.status === 'fail' && bBeforeApproval.errorCode === 'DOC_NOT_FOUND');
      await switchSession(page, b.id);
      await assertChat(page, b, a);
      await decide(page, b, 'approve');
      const completed = await until('B reaches a terminal state after approval', async () => {
        const run = await agent('/sessions/' + b.id + '/run');
        return run && !activeStatuses.includes(run.status) ? run : null;
      }, 30000);
      check('B completes its write and readback', completed.id === b.runId && completed.status === 'completed'
        && ['write_file', 'get_doc'].every(name => completed.steps.some(step => step.name === name && step.status === 'success')));
      const bDoc = await getDoc(b.name);
      check('Approved B persists exactly through real getDoc', bDoc.status === 'ok' && bDoc.data?.docText === b.content);
      const stillAbsent = await getDoc(a.name);
      check('Approving B does not create rejected A', stillAbsent.status === 'fail' && stillAbsent.errorCode === 'DOC_NOT_FOUND');
      await page.locator('#stopBtn').waitFor({ state: 'hidden' });
      await page.locator('#confirmModal.show').waitFor({ state: 'hidden' });
      check('Completed B shows no A request', !(await page.locator('#messagesList').innerText()).includes(a.command));
      await page.screenshot({ path: path.join(evidence, 'ui-boundaries-completed-' + suffix + '.png'), fullPage: true });
    } finally {
      await cancelOwnedRuns();
    }
  });

  await scenario('screenshot-boundaries', async page => {
    stage = 'read-browser-screenshot-fixture-' + suffix;
    let fixture;
    try {
      fixture = JSON.parse(await fs.readFile(path.join(evidence, 'browser-http-run.json'), 'utf8'));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
      report.checks.push({ name: 'Reloaded screenshot access-' + suffix, status: 'skipped', reason: 'browser-http-run.json fixture missing' });
      return;
    }
    const screenshot = fixture.steps?.find(step => step.name === 'browser_screenshot' && step.status === 'success' && step.data?.url);
    if (!screenshot) {
      report.checks.push({ name: 'Reloaded screenshot access-' + suffix, status: 'skipped', reason: 'fixture has no successful browser_screenshot URL' });
      return;
    }
    const url = new URL(screenshot.data.url, info.base_url);
    const match = url.pathname.match(/^\/DocSystem\/agent\/browser\/artifacts\/([A-Za-z0-9_-]+)\/([A-Za-z0-9_-]+)$/);
    check('Screenshot fixture is confined to this instance', url.origin === origin && !url.search && !url.hash
      && !url.username && !url.password && match && match[1] === fixture.sessionId);
    const history = await agent('/sessions/' + fixture.sessionId + '/messages');
    check('Screenshot link exists in persisted assistant history', history.some(message =>
      message.role === 'assistant' && message.content.includes(url.pathname)));
    await openAgent(page);
    await switchSession(page, fixture.sessionId);
    await page.locator('#messagesList a[href="' + url.pathname + '"]').first().waitFor();
    await page.reload();
    await page.locator('#appContainer.active').waitFor();
    await page.locator('#sessionList .session-item.active').waitFor({ state: 'attached' });
    // Startup selects the latest chat. Reselect the fixture through the UI after reloading.
    await switchSession(page, fixture.sessionId);
    const link = page.locator('#messagesList a[href="' + url.pathname + '"]').first();
    await link.waitFor();
    await page.screenshot({ path: path.join(evidence, 'ui-boundaries-screenshot-link-' + suffix + '.png'), fullPage: true });
    const [opened] = await Promise.all([
      context.waitForEvent('response', { predicate: response => response.url() === url.href && response.request().isNavigationRequest(), timeout: 15000 }),
      link.click()
    ]);
    check('Owner opens reloaded screenshot link with HTTP 200', opened.status() === 200
      && opened.headers()['content-type']?.startsWith('image/png'));
    const png = await opened.body();
    check('Screenshot response contains real PNG bytes', png.subarray(0, 8).equals(Buffer.from([137, 80, 78, 71, 13, 10, 26, 10])));
    const imagePage = opened.frame().page();
    await imagePage.waitForFunction(() => { const img = document.querySelector('img'); return img?.complete && img.naturalWidth > 0; });
    check('Browser displays the screenshot image', imagePage.url() === url.href);
    const denied = await api(otherContext, url.pathname.slice('/DocSystem'.length));
    check('Second generated user receives HTTP 403 for the same screenshot', denied.status() === 403);
    if (imagePage !== page) await imagePage.close();
  });

  await scenario('memory-boundaries', async page => {
    const key = 'ui-boundary-memory-' + suffix;
    const route = '/agent/api/memory/' + encodeURIComponent(key);
    const initial = 'Initial memory ' + suffix;
    const edited = 'Saved through UI ' + suffix + '\nExact API readback';
    stage = 'seed-independent-memory-' + suffix;
    const missing = await api(context, route);
    check('Unique memory key is initially absent', missing.status() === 404);
    const seed = await api(context, route, { method: 'PUT', data: { value: initial } });
    check('Independent memory fixture seeded through API', seed.status() === 200 && (await seed.json()).value === initial);
    await openAgent(page);
    await page.click('#settingsBtn');
    const row = page.locator('#memoryList > div').filter({ has: page.locator('label', { hasText: key }) });
    await row.locator('textarea').waitFor();
    check('Memory UI loaded seeded value', await row.locator('textarea').inputValue() === initial);
    await row.locator('textarea').fill(edited);
    stage = 'save-memory-through-ui-' + suffix;
    const [saved] = await Promise.all([
      page.waitForResponse(response => response.url() === info.base_url + route && response.request().method() === 'PUT'),
      row.getByRole('button', { name: '保存', exact: true }).click()
    ]);
    check('Memory UI save accepted', saved.status() === 200 && (await saved.json()).value === edited);
    const readback = await api(context, route);
    const memory = await readback.json();
    check('Memory UI save persisted exactly through API', readback.status() === 200 && memory.key === key && memory.value === edited);
    await page.locator('#settingsDialog [data-close]').first().click();
    await page.click('#settingsBtn');
    await until('Memory UI reload shows saved value', async () => await row.locator('textarea').inputValue() === edited);
    stage = 'delete-memory-through-ui-' + suffix;
    const [deleted] = await Promise.all([
      page.waitForResponse(response => response.url() === info.base_url + route && response.request().method() === 'DELETE'),
      row.getByRole('button', { name: '删除', exact: true }).click()
    ]);
    check('Memory UI delete accepted', deleted.status() === 200 && (await deleted.json()).deleted === true);
    await row.waitFor({ state: 'detached' });
    const absent = await api(context, route);
    const listResponse = await api(context, '/agent/api/memory');
    const items = await listResponse.json();
    check('Deleted memory is absent from API get and list', absent.status() === 404 && listResponse.status() === 200
      && Array.isArray(items) && !items.some(item => item.key === key));
    await page.locator('#settingsDialog [data-close]').first().click();
    const [reloaded] = await Promise.all([
      page.waitForResponse(response => response.url() === info.base_url + '/agent/api/memory' && response.request().method() === 'GET'),
      page.click('#settingsBtn')
    ]);
    await reloaded.finished();
    await row.waitFor({ state: 'detached' });
    check('Deleted memory stays absent when UI reopens', await row.count() === 0);
    await page.screenshot({ path: path.join(evidence, 'ui-boundaries-memory-' + suffix + '.png'), fullPage: true });
  });
  check('No page JavaScript errors', report.pageErrorCount === 0, false);
  check('No browser requests outside isolated origin', report.blockedRequestCount === 0, false);
} catch (error) {
  report.failure = { stage, type: error.name === 'TimeoutError' ? 'TimeoutError' : 'Error' };
} finally {
  await browser.close();
  const failed = Boolean(report.failure) || report.scenarios.some(item => item.status === 'failed')
    || report.checks.some(item => item.status === 'failed');
  const skipped = report.checks.some(item => item.status === 'skipped');
  report.status = failed ? 'failed' : skipped ? 'partial' : 'passed';
  report.passed = report.status === 'passed';
  await fs.writeFile(path.join(evidence, 'ui-boundaries-report-' + suffix + '.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = report.status === 'partial' ? 2 : 1;
