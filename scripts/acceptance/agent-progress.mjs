import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { randomUUID, createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { checkSummary } from './agent-progress-checks.mjs';

// Real page, configured model, sequential business records, independently checked output.
const [output, selector = 'user:2'] = process.argv.slice(2);
assert.ok(output, 'Provide an evidence directory');
const evidence = path.resolve(output);
await fs.mkdir(evidence, { recursive: true });
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const base = 'http://127.0.0.1:8100/DocSystem';
const folder = '验收交接-' + randomUUID().slice(0, 8);
const names = Array.from({ length: 32 }, () => '交接记录-' + randomUUID().slice(0, 8) + '.txt');
const records = names.map((name, i) => ({ name, code: 'QH-' + (i + 1).toString().padStart(2, '0'),
  owner: ['林夏', '李乔', '周宁', '陈悦'][i % 4], quantity: (i * 17) % 89 + 11,
  next: names[i + 1] || null }));
const report = { scope: 'REAL_UI_REAL_MODEL', folder, selector, passed: false, checks: {} };
let page, session, run;
const pause = ms => new Promise(r => setTimeout(r, ms));
async function api(route, data, form = false) {
  const response = await context.request.fetch(base + route, { method: data === undefined ? 'GET' : 'POST',
    ...(data === undefined ? {} : form ? { form: data } : { data }), timeout: 60000 });
  const json = await response.json();
  assert.ok(response.ok() && (json.success || json.status === 'ok'), 'API failed: ' + route);
  return json.data;
}
const hash = value => createHash('sha256').update(JSON.stringify(value)).digest('hex');
const save = (name, value) => fs.writeFile(path.join(evidence, name), JSON.stringify(value, null, 2));
try {
  const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json')));
  await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' }, true);
  const modelHash = hash(await api('/agent/models/list'));
  const config = await api('/agent/config/admin-permission');
  assert.equal(config.maxTurns, 0, 'Deployed default must be unlimited');
  await save('expected.json', records);
  await api('/Doc/addDoc.do', { reposId: 1, path: '', name: folder, type: 2, commitMsg: 'Create acceptance fixture' }, true);
  await pause(2000);
  const sources = [];
  for (const record of records) {
    const content = '青禾设备交接记录\n批次：' + record.code + '\n责任人：' + record.owner + '\n验收数量：' + record.quantity
      + '\n后续交接单：' + (record.next || '交接链结束') + '\n';
    sources.push(content);
    const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: folder + '/',
      name: record.name, type: '1', size: String(Buffer.byteLength(content)), uploadFile: { name: record.name, mimeType: 'text/plain', buffer: Buffer.from(content) } } });
    assert.equal((await response.json()).status, 'ok');
  }
  page = await context.newPage();
  await page.goto(base + '/web/agent/index.html?' + new URLSearchParams({ ctxVid: '1', ctxPath: folder + '/', ctxName: names[0], ctxKind: 'file' }));
  await page.locator('#appContainer.active').waitFor();
  await page.locator('#modelSelect option[value="' + selector + '"]').waitFor({ state: 'attached' });
  await page.selectOption('#modelSelect', selector);
  await page.click('#settingsBtn');
  await page.locator('#adminMaxTurns').waitFor({ state: 'visible' });
  assert.equal(await page.inputValue('#adminMaxTurns'), '0');
  await page.screenshot({ path: path.join(evidence, 'settings.png') });
  await page.selectOption('#autoLearn', 'false'); await page.click('#saveSettingsBtn');
  const [created] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
  session = (await created.json()).data.sessionId; report.sessionId = session;
  await api('/agent/permission/mode', { sessionId: session, mode: 'manual' }, true);
  await page.route(base + '/agent/stream', route => route.request().postDataJSON()?.sessionId === session ? route.continue() : route.abort());
  const prompt = '我是青禾项目的验收负责人。请从当前这份交接记录开始，沿每份记录注明的后续交接单逐份核对，直到交接链结束。只统计这条交接链上的记录，在同一文件夹生成“交接汇总.md”，按交接顺序列出每个批次、责任人、验收数量，最后给出总批次数和总数量。请保留所有原始交接单。';
  report.prompt = prompt;
  await page.fill('#messageInput', prompt); await page.click('#sendBtn');
  const start = Date.now(); let count = -1; const approvals = new Set();
  while (Date.now() - start < 900000) {
    run = await api('/agent/sessions/' + session + '/run');
    if (run) {
      if ((run.steps || []).length !== count) {
        count = (run.steps || []).length; await save('run.json', run);
        console.log(JSON.stringify({ steps: count, status: run.status, tool: run.steps?.at(-1)?.name }));
      }
      if (run.status === 'waiting_confirmation' && !approvals.has(run.confirmation.confirmToken)) {
        const step = run.steps.at(-1);
        const allowed = step.name === 'write_file' && step.arguments?.vid === 1 && step.arguments?.path === folder + '/' && step.arguments?.name === '交接汇总.md';
        await page.locator('#confirmModal.show').waitFor();
        await page.screenshot({ path: path.join(evidence, 'approval-' + approvals.size + '.png') });
        await page.click(allowed ? '#confirmApproveBtn' : '#confirmRejectBtn');
        approvals.add(run.confirmation.confirmToken); assert.ok(allowed, 'Unexpected write');
      }
      if (['completed', 'partial', 'failed', 'cancelled', 'rejected', 'interrupted'].includes(run.status)) break;
    }
    await pause(600);
  }
  await save('run.json', run);
  await page.screenshot({ path: path.join(evidence, 'chat.png'), fullPage: true });
  report.checks.completed = run?.status === 'completed';
  report.turns = Number(/turns=(\d+)/.exec(run?.meta?.toolLoop || '')?.[1]);
  report.checks.beyondOldLimit = report.turns > 26;
  const doc = await api('/Doc/getDoc.do', { reposId: 1, path: folder + '/', name: '交接汇总.md', docType: 1 }, true);
  const content = await fs.readFile(path.join(doc.localRootPath, doc.path, doc.name), 'utf8');
  await fs.writeFile(path.join(evidence, '交接汇总.md'), content);
  Object.assign(report.checks, checkSummary(content, records));
  report.total = records.reduce((n, r) => n + r.quantity, 0);
  report.checks.originals = true;
  for (let i = 0; i < records.length; i++) {
    const original = await api('/Doc/getDoc.do', { reposId: 1, path: folder + '/', name: names[i], docType: 1 }, true);
    report.checks.originals &&= await fs.readFile(path.join(original.localRootPath, original.path, original.name), 'utf8') === sources[i];
  }
  report.checks.modelUnchanged = hash(await api('/agent/models/list')) === modelHash;
  await page.reload(); await page.locator('#appContainer.active').waitFor();
  const restoredChat = page.locator('.session-item[data-id="' + session + '"]');
  await restoredChat.waitFor({ state: 'attached' });
  if (!(await restoredChat.getAttribute('class')).includes('active')) {
    await page.click('#sessionToggleBtn'); await restoredChat.click();
  }
  await page.locator('.ds-product[data-name="交接汇总.md"]').waitFor();
  report.checks.historyRestored = true;
  await page.screenshot({ path: path.join(evidence, 'reopened-chat.png'), fullPage: true });
  report.passed = Object.values(report.checks).every(Boolean);
} catch (error) { report.failure = error.message; }
finally {
  if (run && ['running', 'waiting_confirmation'].includes(run.status)) await api('/agent/sessions/' + session + '/run/cancel', { runId: run.id }).catch(() => {});
  await save('report.json', report); await browser.close();
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = 1;
