import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json')));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) throw new Error('Only isolated 8102 acceptance instances are allowed');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json')));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
const other = await browser.newContext();
const report = { modelKind: 'SCRIPTED_FAKE_OPENAI', imageRecognitionTested: false, scenarios: [], passed: false };
const models = [], chats = [];
const suffix = Date.now().toString(36);
async function agent(route, body, method = 'POST', ctx = context) {
  const response = await ctx.request.fetch(info.base_url + '/agent' + route, { method, data: body });
  const result = await response.json();
  if (response.status() !== 200 || !result.success) throw new Error('Agent fixture request failed: ' + route);
  return result.data;
}
async function fresh(page, model) {
  await page.goto(info.base_url + '/web/agent/index.html');
  await page.locator('#appContainer.active').waitFor();
  await page.locator('#modelSelect option[value="' + model + '"]').waitFor({ state: 'attached' });
  await page.selectOption('#modelSelect', model);
  const [created] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
  const id = (await created.json()).data.sessionId; chats.push(id);
  await page.waitForFunction(() => !state.isSessionChanging);
  return id;
}
async function upload(page, png) {
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), page.click('#uploadFileBtn')]);
  const uploaded = page.waitForResponse(r => r.url().endsWith('/agent/attachment') && r.request().method() === 'POST');
  await chooser.setFiles({ name: 'visual-fixture.png', mimeType: 'image/png', buffer: png });
  const result = await (await uploaded).json();
  if (!result.success) throw new Error('UI upload failed');
  return result.data;
}
async function calls(scenario) {
  const contents = await fs.readFile(path.join(instance, 'evidence/model-calls.jsonl'), 'utf8');
  return contents.trim().split('\n').map(line => JSON.parse(line)).filter(call => call.scenario === scenario);
}
try {
  for (const [ctx, user] of [[context, users.admin], [other, users.user]]) {
    const response = await ctx.request.post(info.base_url + '/User/login.do', { form: { userName: user.name, pwd: Buffer.from(user.password).toString('base64'), rememberMe: '0' } });
    if ((await response.json()).status !== 'ok') throw new Error('Generated test account login failed');
  }
  const fixture = await context.newPage();
  await fixture.setContent('<div style="font:48px sans-serif;background:#cef;padding:45px;width:500px">Visual test ' + suffix + '<br>■ ▲ ●</div>');
  const png = await fixture.locator('div').screenshot();
  await fixture.close();
  const hash = createHash('sha256').update(png).digest('hex');
  report.image = { bytes: png.length, sha256: hash };
  let ownerChat, ownerAttachment;
  for (const [provider, supportsVision] of [['openai', true], ['ollama', true], ['openai-text', false]]) {
    const scenario = 'vision-' + provider + '-' + suffix;
    const sample = { provider, supportsVision, pageErrors: [] }; report.scenarios.push(sample);
    const model = await agent('/models/custom', { name: scenario, modelName: 'acceptance-fake',
      endpoint: 'http://127.0.0.1:' + info.fake_port + (provider === 'ollama' ? '' : '/v1'), supportsVision: String(supportsVision) });
    models.push(model.id);
    const page = await context.newPage(); page.on('pageerror', e => sample.pageErrors.push(e.message));
    try {
      const chat = await fresh(page, model.selector);
      const attachment = await upload(page, png);
      if (provider === 'openai') { ownerChat = chat; ownerAttachment = attachment; }
      await page.locator('#attachChips .ac-name').filter({ hasText: 'visual-fixture.png' }).waitFor();
      await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: scenario, steps: [] }));
      await page.fill('#messageInput', '描述本轮图片内容，并明确是否收到图片');
      const stream = page.waitForResponse(r => r.url().endsWith('/agent/stream') && r.request().method() === 'POST');
      await page.click('#sendBtn');
      const response = await stream; await response.finished();
      const events = (await response.text()).split('\n').filter(line => line.startsWith('data:')).map(line => JSON.parse(line.slice(5).trim()));
      await page.locator('#stopBtn').waitFor({ state: 'hidden', timeout: 20000 });
      const actual = await calls(scenario);
      const taskCalls = actual.filter(call => !call.completionReview);
      const imageParts = taskCalls.flatMap(call => call.images);
      if (supportsVision && (imageParts.length !== 1 || imageParts[0].sha256 !== hash || imageParts[0].role !== 'user')) throw new Error('Validated image bytes did not reach the selected model');
      if (!supportsVision && (imageParts.length !== 0 || !taskCalls.some(call => call.noVisionNotice))) throw new Error('Nonvisual model did not receive accurate text-only notice');
      if (!supportsVision && !events.some(event => event.type === 'notice' && (event.message || '').includes('当前接入未启用图片输入'))) throw new Error('No-vision notice missing from UI stream');
      const history = await agent('/sessions/' + chat + '/messages', undefined, 'GET');
      if (JSON.stringify(history).includes('data:image/') || JSON.stringify(history).includes(png.toString('base64'))) throw new Error('Image bytes persisted in chat history');
      sample.taskImageCount = imageParts.length;
      sample.reviewImageCount = actual.filter(call => call.completionReview).flatMap(call => call.images).length;
      const reviewImages = actual.filter(call => call.completionReview).flatMap(call => call.images);
      if (supportsVision && (reviewImages.length !== 1 || reviewImages[0].sha256 !== hash)) throw new Error('Completion review lost the selected image');
      if (!supportsVision && reviewImages.length !== 0) throw new Error('Completion review sent an unsupported image');
      sample.nonvisualNotice = !supportsVision ? true : undefined;
      sample.historyContainsNoImageBytes = true;
      if (provider === 'ollama') {
        const removed = page.waitForResponse(r => r.url().endsWith('/agent/attachment/delete'));
        await page.locator('#attachChips .ac-x').click();
        if (!(await (await removed).json()).success) throw new Error('Attachment removal failed');
        const followup = scenario + '-text-followup';
        await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: followup, steps: [] }));
        await page.fill('#messageInput', '现在只进行文字对话');
        const response = page.waitForResponse(r => r.url().endsWith('/agent/stream') && r.request().method() === 'POST');
        await page.click('#sendBtn'); await (await response).finished();
        await page.locator('#stopBtn').waitFor({ state: 'hidden' });
        if ((await calls(followup)).some(call => call.images.length > 0)) throw new Error('Old image resent after removal');
        sample.followupDoesNotResendImage = true;
      }
      sample.passed = sample.pageErrors.length === 0;
      await page.locator('#messagesList').filter({ hasText: 'FAKE_MODEL_ACCEPTANCE_DONE' }).waitFor();
      await page.waitForTimeout(700);
      await page.screenshot({ path: path.join(instance, 'evidence/vision-' + provider + '.png'), fullPage: true });
    } catch (error) { sample.passed = false; sample.failure = error.message; }
    finally { await page.close(); }
  }
  const ownerRead = await agent('/attachments?sessionId=' + ownerChat, undefined, 'GET');
  const denied = await other.request.get(info.base_url + '/agent/attachments?sessionId=' + ownerChat);
  const deniedBody = await denied.json();
  report.ownership = { ownerCanList: ownerRead.some(a => a.id === ownerAttachment.id),
    otherDenied: deniedBody.success === false && deniedBody.errorCode === 'NO_PERMISSION' };
  const page = await context.newPage();
  const defaultModels = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json')));
  const uploadChat = await fresh(page, defaultModels.admin);
  let release, held = false;
  const gate = new Promise(resolve => { release = resolve; });
  await page.route(info.base_url + '/agent/attachment', async route => {
    const response = await route.fetch(); held = true; await gate; await route.fulfill({ response });
  }, { times: 1 });
  const uploadInProgress = upload(page, png);
  for (let i = 0; !held && i < 100; i++) await page.waitForTimeout(50);
  if (!held) throw new Error('Delayed upload did not reach server');
  const [changed] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
  const otherChat = (await changed.json()).data.sessionId; chats.push(otherChat);
  await page.waitForFunction(() => !state.isSessionChanging);
  release(); const uploadResult = await uploadInProgress;
  await page.waitForTimeout(300);
  const shown = await page.locator('#attachChips').innerText();
  const storedAtSource = await agent('/attachments?sessionId=' + uploadChat, undefined, 'GET');
  report.uploadSwitch = { newChatHasNoForeignAttachment: !shown.includes('visual-fixture.png'),
    originalChatRetainsUpload: storedAtSource.some(item => item.id === uploadResult.id) };
  await page.close();
  report.passed = report.scenarios.every(s => s.passed) && report.ownership.ownerCanList && report.ownership.otherDenied;
  report.passed = report.passed && report.uploadSwitch.newChatHasNoForeignAttachment && report.uploadSwitch.originalChatRetainsUpload;
} catch (error) { report.failure = error.message; }
finally {
  for (const id of models) await agent('/models/custom/' + id, undefined, 'DELETE').catch(() => {});
  await browser.close();
  await fs.writeFile(path.join(instance, 'evidence/vision-ui.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify(report));
if (!report.passed) process.exitCode = 1;

