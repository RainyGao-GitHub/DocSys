import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const [instance, runtime, onlyFormat] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) {
  throw new Error('Only the isolated acceptance instance is allowed');
}
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const models = JSON.parse(await fs.readFile(path.join(instance, 'private/test-models.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { modelKind: 'SCRIPTED_FAKE_OPENAI', samples: [], passed: false };
const suffix = Date.now().toString(36);
async function api(route, body) {
  return (await context.request.post(info.base_url + route, { form: body })).json();
}
async function read(name) {
  const result = await api('/Doc/getDoc.do', { reposId: 1, path: '', name, docType: 1 });
  if (result.status !== 'ok') throw new Error('Cannot read test Office file');
  return result.data.docText || '';
}
async function runAgent(steps, command, scenario) {
  await fs.writeFile(path.join(instance, 'private/model-plan.json'), JSON.stringify({ name: scenario, steps }));
  const page = await context.newPage();
  try {
    await page.goto(info.base_url + '/web/agent/index.html');
    await page.locator('#appContainer.active').waitFor();
    await page.locator('#modelSelect option[value="' + models.admin + '"]').waitFor({ state: 'attached' });
    await page.selectOption('#modelSelect', models.admin);
    await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent/sessions') && r.request().method() === 'POST'), page.click('#newSessionBtn')]);
    await page.fill('#messageInput', command);
    await page.click('#sendBtn');
    await page.locator('#confirmModal.show').waitFor({ timeout: 15000 });
    await page.click('#confirmApproveBtn');
    await page.locator('#stopBtn').waitFor({ state: 'hidden', timeout: 20000 });
    await page.screenshot({ path: path.join(instance, 'evidence/' + scenario + '.png'), fullPage: true });
  } finally { await page.close(); }
}
async function openEditor(name, editor, sample) {
  const page = await context.newPage();
  page.on('pageerror', error => sample.pageErrors.push(error.message));
  await page.goto(info.base_url + '/web/project.html?vid=1');
  await page.getByText(name, { exact: true }).first().dblclick();
  const frame = page.frameLocator('iframe[src*="officeForArt.html"]').frameLocator('iframe');
  await frame.locator(editor === 'spreadsheeteditor' ? '#ws-canvas' : '#id_viewer').waitFor();
  await page.waitForTimeout(2500);
  return { page, frame };
}
try {
  const login = await api('/User/login.do', { userName: users.admin.name,
    pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
  if (login.status !== 'ok') throw new Error('Test login failed');
  for (const [ext, editor, spec] of [
    ['docx', 'documenteditor', { paragraphs: ['Title', { table: [['Item', 'Count'], ['Apples', '7']] }] }],
    ['xlsx', 'spreadsheeteditor', { sheet: 'Data', rows: [['Item', 'Count'], ['Apples', '7']] }],
    ['pptx', 'presentationeditor', { slides: [{ title: 'Title', bullets: ['Preserved body'] }] }]
  ]) {
    if (onlyFormat && ext !== onlyFormat) continue;
    const sample = { format: ext, name: 'roundtrip-' + suffix + '.' + ext, pageErrors: [], checks: [] };
    report.samples.push(sample);
    const marker = 'WEB_' + ext.toUpperCase() + '_' + suffix;
    const finalMarker = 'AGENT_' + ext.toUpperCase() + '_' + suffix;
    let page;
    try {
      await runAgent([{ name: 'write_office', arguments: { vid: 1, path: '', name: sample.name, spec: JSON.stringify(spec) } }],
        '创建 ' + sample.name, 'office-create-' + ext);
      if (!(await read(sample.name)).includes('Title') && ext !== 'xlsx') throw new Error('Office creation failed');
      sample.checks.push('Created through Agent confirmation and real business endpoint');
      let opened = await openEditor(sample.name, editor, sample);
      page = opened.page;
      const frame = opened.frame;
      if (ext === 'docx') {
        await frame.locator('#id_viewer_overlay').click({ position: { x: 150, y: 110 } });
        await page.keyboard.press('ControlOrMeta+Home');
        await page.keyboard.type(marker + ' ');
      } else if (ext === 'xlsx') {
        await frame.locator('#ce-cell-name').fill('B2');
        await frame.locator('#ce-cell-name').press('Enter');
        await frame.locator('#ws-canvas-graphic-overlay').click({ position: { x: 120, y: 46 } });
        await page.keyboard.type(marker);
        await page.keyboard.press('Enter');
      } else {
        await frame.locator('#id_viewer_overlay').dblclick({ position: { x: 40, y: 80 } });
        await page.keyboard.press('ControlOrMeta+a');
        await page.keyboard.type(marker);
      }
      await page.keyboard.press('ControlOrMeta+s');
      await page.waitForTimeout(1500);
      await page.screenshot({ path: path.join(instance, 'evidence/office-edited-' + ext + '.png'), fullPage: true });
      await page.locator('.aui-close').last().click();
      let persisted = '';
      for (let attempt = 0; attempt < 45; attempt++) {
        persisted = await read(sample.name);
        if (persisted.includes(marker)) break;
        await page.waitForTimeout(1000);
      }
      if (!persisted.includes(marker)) throw new Error('Web editor changes were not written back');
      sample.checks.push('UI edit saved and exact marker read through business endpoint');
      await page.close();
      const ops = ext === 'docx' ? [{ op: 'replace_text', paragraph: 0, find: marker, replace: finalMarker }]
        : ext === 'xlsx' ? [{ op: 'set_cell_text', sheet: 0, row: 1, col: 1, value: finalMarker }]
          : [{ op: 'set_shape_text', slide: 0, shape: 0, text: finalMarker }];
      await runAgent([
        { name: 'get_doc', arguments: { vid: 1, path: '', name: sample.name, view: 'structure' } },
        { name: 'edit_office', arguments: { vid: 1, path: '', name: sample.name, ops: JSON.stringify(ops) } },
        { name: 'get_doc', arguments: { vid: 1, path: '', name: sample.name, view: 'structure' } }
      ], '读取并修改网页保存后的 ' + sample.name + '，再核对结果', 'office-agent-' + ext);
      const finalText = await read(sample.name);
      if (!finalText.includes(finalMarker)) throw new Error('Agent edit did not persist after web editor save');
      if (!finalText.includes(ext === 'pptx' ? 'Preserved body' : 'Apples')) throw new Error('Unchanged content was lost');
      sample.checks.push('Agent approval, edit and exact readback passed; unrelated text preserved');
      sample.finalText = finalText;
      opened = await openEditor(sample.name, editor, sample);
      page = opened.page;
      await page.screenshot({ path: path.join(instance, 'evidence/office-reopened-' + ext + '.png'), fullPage: true });
      sample.checks.push('Reopened in Office editor; screenshot requires visual inspection');
      sample.passed = true;
    } catch (error) {
      sample.passed = false; sample.failure = error.message;
      if (page && !page.isClosed()) await page.screenshot({ path: path.join(instance, 'evidence/office-failure-' + ext + '.png') }).catch(() => {});
    } finally { if (page && !page.isClosed()) await page.close(); }
    console.log(JSON.stringify(sample));
  }
  report.passed = report.samples.every(sample => sample.passed);
} finally {
  await fs.writeFile(path.join(instance, 'evidence/office-roundtrip.json'), JSON.stringify(report, null, 2));
  await browser.close();
}
if (!report.passed) process.exitCode = 1;
