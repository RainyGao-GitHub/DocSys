import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json')));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) throw new Error('Isolated 8102 instance required');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json')));
const models = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json')));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const report = { modelKind: 'SCRIPTED_FAKE_OPENAI', checks: [], passed: false };
const suffix = Date.now().toString(36), original = 'product-' + suffix + '.txt', renamed = 'renamed-' + suffix + '.txt', folder = 'folder-' + suffix;
function check(name, value) { report.checks.push({ name, passed: Boolean(value) }); if (!value) throw new Error(name); }
async function run(steps, title) {
  await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: title, steps }));
  const page = await context.newPage();
  await page.goto(info.base_url + '/web/agent/index.html');
  await page.locator('#appContainer.active').waitFor();
  await page.locator('#modelSelect option[value="' + models.admin + '"]').waitFor({ state: 'attached' });
  await page.selectOption('#modelSelect', models.admin);
  const [created] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
  const chat = (await created.json()).data.sessionId;
  await page.fill('#messageInput', title);
  await page.click('#sendBtn');
  let finished;
  for (let i = 0; i < 200; i++) {
    const response = await context.request.get(info.base_url + '/agent/sessions/' + chat + '/run');
    const snapshot = (await response.json()).data;
    if (snapshot && !['running', 'waiting_confirmation', 'cancelling'].includes(snapshot.status)) { finished = snapshot; break; }
    if (await page.locator('#confirmModal.show').isVisible()) await page.click('#confirmApproveBtn');
    await page.waitForTimeout(150);
  }
  check(title + ' completed', finished?.status === 'completed');
  await page.locator('#stopBtn').waitFor({ state: 'hidden' });
  return { page, chat };
}
async function resolve(name, location = '') {
  return (await context.request.post(info.base_url + '/agent/products/resolve', { data: { vid: 1, path: location, name } })).json();
}
try {
  const login = await context.request.post(info.base_url + '/User/login.do', { form: { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' } });
  check('Test login', (await login.json()).status === 'ok');
  const created = await run([{ name: 'write_file', arguments: { vid: 1, path: '', name: original, content: 'PRODUCT_' + suffix } }], 'Create link test');
  check('Original product resolves', (await resolve(original)).success);
  await created.page.close();
  const moved = await run([
    { name: 'write_file', arguments: { vid: 1, path: '', name: original, content: 'PRODUCT_UPDATED_' + suffix } },
    { name: 'rename_doc', arguments: { vid: 1, path: '', name: original, dstName: renamed } },
    { name: 'create_folder', arguments: { vid: 1, path: '', name: folder } },
    { name: 'move_doc', arguments: { vid: 1, srcPath: '', srcName: renamed, dstPath: folder + '/' } }
  ], 'Update rename and move link test');
  check('Same-run product points to final coordinates', await moved.page.locator('.ds-product[data-name="' + renamed + '"][data-path="' + folder + '/"]').count() === 1);
  const [popup] = await Promise.all([moved.page.waitForEvent('popup'), moved.page.locator('.ds-product[data-name="' + renamed + '"]').click()]);
  await popup.waitForURL('**/web/project.html?**');
  await popup.getByText(renamed, { exact: true }).first().waitFor();
  check('Product click opens real repository document', popup.url().includes('/web/project.html'));
  await popup.close();
  await moved.page.reload();
  await moved.page.locator('.ds-product[data-name="' + renamed + '"]').waitFor();
  check('History product survives reload', await moved.page.locator('.ds-product[data-name="' + renamed + '"]').count() === 1);
  const old = await resolve(original);
  check('Old coordinates explicitly invalid after move', old.success === false && old.errorCode === 'DOC_NOT_FOUND');
  check('Moved coordinates resolve', (await resolve(renamed, folder + '/')).success);
  await moved.page.screenshot({ path: path.join(instance, 'evidence/product-moved-ui.png'), fullPage: true });
  await moved.page.close();
  const deleted = await run([{ name: 'delete_doc', arguments: { vid: 1, path: folder + '/', name: renamed } }], 'Delete link test');
  const missing = await resolve(renamed, folder + '/');
  check('Deleted product explicitly invalid', missing.success === false && missing.errorCode === 'DOC_NOT_FOUND');
  await deleted.page.close();
  report.passed = true;
} catch (error) { report.failure = error.message; }
finally {
  await browser.close();
  await fs.writeFile(path.join(instance, 'evidence/products-ui.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = 1;

