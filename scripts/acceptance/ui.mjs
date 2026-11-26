import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [instance, runtime] = process.argv.slice(2);
if (!instance || !runtime || !path.basename(instance).startsWith('docsys-acceptance-8102-')) {
  throw new Error('Pass the isolated acceptance instance and dedicated browser runtime');
}
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem') throw new Error('Unexpected instance');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const models = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const page = await context.newPage();
const errors = [];
page.on('pageerror', error => errors.push(error.message));
const report = { modelKind: 'SCRIPTED_FAKE_OPENAI', checks: [], pageErrors: errors };
async function check(name, condition) {
  report.checks.push({ name, passed: Boolean(condition) });
  if (!condition) throw new Error(name);
}
async function api(route, body, method = 'POST') {
  const response = await context.request.fetch(info.base_url + route, { method, form: body });
  return response.json();
}
async function plan(value) {
  await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify(value));
}
try {
  const login = await api('/User/login.do', { userName: users.admin.name,
    pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
  await check('Dedicated test account login', login.status === 'ok');
  await page.goto(info.base_url + '/web/agent/index.html');
  await page.locator('#appContainer.active').waitFor();
  await page.locator('#modelSelect option[value="' + models.admin + '"]').waitFor({ state: 'attached' });
  await page.selectOption('#modelSelect', models.admin);
  await Promise.all([page.waitForResponse(response => response.url().endsWith('/agent/sessions') && response.request().method() === 'POST'), page.click('#newSessionBtn')]);
  await plan({ name: 'ui-write', steps: [
    { name: 'write_file', arguments: { vid: 1, path: '', name: 'ui-confirm.txt', content: 'UI content 20261110' } },
    { name: 'get_doc', arguments: { vid: 1, path: '', name: 'ui-confirm.txt' } }
  ] });
  await page.fill('#messageInput', '新建 ui-confirm.txt，完成后核对');
  await page.click('#sendBtn');
  await page.locator('#confirmModal.show').waitFor({ timeout: 15000 });
  await check('Write confirmation shows body', (await page.locator('#confirmModal').innerText()).includes('UI content 20261110'));
  await page.reload();
  await page.locator('#appContainer.active').waitFor();
  await page.locator('#confirmModal.show').waitFor({ timeout: 15000 });
  await check('Reload restores confirmation preview', (await page.locator('#confirmModal').innerText()).includes('UI content 20261110'));
  await check('Reload retains the active request', (await page.locator('#messagesList').innerText()).includes('新建 ui-confirm.txt'));
  await page.click('#confirmApproveBtn');
  await page.locator('#stopBtn').waitFor({ state: 'hidden', timeout: 20000 });
  await check('Completed response visible after reload', (await page.locator('#messagesList').innerText()).includes('FAKE_MODEL_ACCEPTANCE_DONE'));
  await page.screenshot({ path: path.join(instance, 'evidence/ui-write.png'), fullPage: true });
  const document = await api('/Doc/getDoc.do', { reposId: 1, path: '', name: 'ui-confirm.txt', docType: 1 });
  await check('UI write persisted exactly', document.data?.docText === 'UI content 20261110');
  await page.click('#skillsBtn');
  await page.locator('#workflowList details').first().waitFor();
  const workflows = await (await context.request.get(info.base_url + '/agent/api/workflows')).json();
  const workflowText = await page.locator('#workflowList').innerText();
  await check('Private workflows and their current states visible', workflows.length > 0 && workflows.every(workflow =>
    workflowText.includes(workflow.name) && workflowText.includes({ DRAFT:'待审阅', DISABLED:'已停用', ENABLED:'可使用' }[workflow.state])));
  await page.locator('#skillsDialog [data-close]').first().click();
  await page.click('#settingsBtn');
  await page.locator('#memoryList textarea').first().waitFor();
  await check('Own memory editor visible', (await page.locator('#memoryList').innerText()).includes('report-style'));
  await page.locator('#settingsDialog [data-close]').first().click();
  await Promise.all([page.waitForResponse(response => response.url().endsWith('/agent/sessions') && response.request().method() === 'POST'), page.click('#newSessionBtn')]);
  await fs.unlink(path.join(instance, 'private/release-model')).catch(() => {});
  await plan({ name:'ui-cancel', block:true, steps:[] });
  await page.fill('#messageInput', '等待模型时停止此任务');
  await page.click('#sendBtn');
  await page.locator('#stopBtn').waitFor({ state:'visible' });
  await page.waitForTimeout(250);
  await page.click('#stopBtn');
  await page.locator('#stopBtn').waitFor({ state:'hidden', timeout:15000 });
  await check('Stop button waits for server cancellation', (await page.locator('#messagesList').innerText()).includes('任务已停止'));
  await fs.writeFile(path.join(instance, 'private/release-model'), 'released');
  await page.waitForTimeout(700);
  await page.screenshot({ path:path.join(instance,'evidence/ui-stop.png'), fullPage:true });
  await check('No page JavaScript errors', errors.length === 0);
  report.passed = true;
} catch (error) {
  report.passed = false;
  report.failure = error.message;
  await page.screenshot({ path: path.join(instance, 'evidence/ui-failure.png'), fullPage: true }).catch(() => {});
} finally {
  await fs.writeFile(path.join(instance, 'evidence/ui-report.json'), JSON.stringify(report, null, 2));
  await browser.close();
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = 1;
