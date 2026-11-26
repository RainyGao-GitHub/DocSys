import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json')));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) {
  throw new Error('Only isolated acceptance instances are allowed');
}
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json')));
const models = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json')));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const report = { modelKind: 'SCRIPTED_FAKE_OPENAI', scenarios: [], passed: false };
const suffix = Date.now().toString(36);
try {
  const login = await context.request.post(info.base_url + '/User/login.do', { form: {
    userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0'
  } });
  if ((await login.json()).status !== 'ok') throw new Error('Isolated login failed');
  for (const [status, label, steps] of [
    ['failed', '失败', [{ name: 'get_doc', arguments: { vid: 99999999, path: '', name: 'not-present.txt' } }]],
    ['partial', '部分完成', [
      { name: 'write_file', arguments: { vid: 1, path: '', name: 'outcome-' + suffix + '.txt', content: 'PERSISTED_' + suffix } },
      { name: 'get_doc', arguments: { vid: 99999999, path: '', name: 'not-present.txt' } }
    ]]
  ]) {
    const scenario = { expected: status, pageErrors: [] };
    report.scenarios.push(scenario);
    const page = await context.newPage();
    page.on('pageerror', error => scenario.pageErrors.push(error.message));
    try {
      await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: 'outcome-' + status, steps }));
      await page.goto(info.base_url + '/web/agent/index.html');
      await page.locator('#appContainer.active').waitFor();
      await page.locator('#modelSelect option[value="' + models.admin + '"]').waitFor({ state: 'attached' });
      await page.selectOption('#modelSelect', models.admin);
      const [created] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
      const chat = (await created.json()).data.sessionId;
      await page.fill('#messageInput', '验证任务结果 ' + status + ' ' + suffix);
      const done = page.waitForResponse(r => r.url().endsWith('/agent/stream') && r.request().method() === 'POST');
      await page.click('#sendBtn');
      if (status === 'partial') {
        await page.locator('#confirmModal.show').waitFor({ timeout: 15000 });
        await page.click('#confirmApproveBtn');
      }
      await (await done).finished();
      await page.locator('#stopBtn').waitFor({ state: 'hidden' });
      const run = (await (await context.request.get(info.base_url + '/agent/sessions/' + chat + '/run')).json()).data;
      if (run.status !== status) throw new Error('Persisted status mismatch: ' + run.status);
      if (!(await page.locator('.process-status').last().innerText()).includes(label)) throw new Error('Live process heading has wrong status');
      if ((await page.locator('.truncated-badge').last().innerText()).includes('预算到顶')) throw new Error('Failure mislabeled as budget limit');
      await page.reload();
      await page.locator('.process-status').last().filter({ hasText: label }).waitFor();
      if ((await page.locator('.truncated-badge').last().innerText()).includes('预算到顶')) throw new Error('Restored failure mislabeled as budget limit');
      if (status === 'partial') {
        const result = await context.request.post(info.base_url + '/Doc/getDoc.do', { form: { reposId: 1, path: '', name: 'outcome-' + suffix + '.txt', docType: 1 } });
        if ((await result.json()).data.docText !== 'PERSISTED_' + suffix) throw new Error('Successful partial write was lost');
      }
      await page.screenshot({ path: path.join(instance, 'evidence/outcome-' + status + '.png'), fullPage: true });
      scenario.status = run.status;
      scenario.steps = run.steps.map(step => ({ name: step.name, status: step.status }));
      scenario.passed = scenario.pageErrors.length === 0;
    } catch (error) { scenario.passed = false; scenario.failure = error.message; }
    finally { await page.close(); }
  }
  report.passed = report.scenarios.every(s => s.passed);
} finally {
  await browser.close();
  await fs.writeFile(path.join(instance, 'evidence/outcomes-ui.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = 1;

