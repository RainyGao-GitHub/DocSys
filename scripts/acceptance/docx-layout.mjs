import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import readline from 'node:readline';

// Uses generated accounts and documents in an acceptance-owned instance only.
const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
const base = new URL(info.base_url);
assert.equal(base.hostname, '127.0.0.1');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-' + base.port + '-'));
assert.notEqual(base.port, '8100');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { request } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const context = await request.newContext();
const evidence = path.join(instance, 'evidence/docx-layout');
await fs.mkdir(evidence, { recursive: true });
const report = { scope: 'REAL_DOCX_WRITER_AND_EDITOR_NO_MODEL', checks: {}, screenshots: [] };
let worker, exited, sequence = 0;
const pending = new Map();
async function api(route, form) {
  const response = await context.post(info.base_url + route, { form });
  const body = await response.json();
  assert.ok(response.ok() && body.status === 'ok', route + ': ' + body.errorCode);
  return body.data;
}
async function create(name, spec) {
  // The normal write_office adapter retries a known short-lived add-entry lock.
  for (let attempt = 0; attempt < 6; attempt++) {
    const response = await context.post(info.base_url + '/Doc/agentWriteOffice.do', {
      form: { reposId: 1, path: '', name, spec: JSON.stringify(spec) }
    });
    const body = await response.json();
    if (response.ok() && body.status === 'ok') return;
    assert.equal(body.errorCode, 'DOC_LOCKED', 'create: ' + body.errorCode);
    assert.ok(body.debugLog?.includes('isDocForceLocked()'), 'Only the add-entry force lock is retryable');
    const existing = await api('/Doc/getDoc.do', { reposId: 1, path: '', name, docType: 1 });
    assert.equal(existing.size, 0, 'Do not replay a creation whose bytes may already exist');
    await new Promise(resolve => setTimeout(resolve, 500));
  }
  throw Error('Add-entry lock did not clear');
}
function call(action, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++sequence;
    const timeout = setTimeout(() => { pending.delete(id); reject(Error(action + ' timed out')); }, 70000);
    pending.set(id, result => { clearTimeout(timeout); resolve(result); });
    worker.stdin.write(JSON.stringify({ id, action, params }) + '\n');
  });
}
async function open(name) {
  worker = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
    env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }
  });
  exited = once(worker, 'exit');
  readline.createInterface({ input: worker.stdout }).on('line', line => {
    const reply = JSON.parse(line);
    const callback = pending.get(reply.id); pending.delete(reply.id); callback?.(reply);
  });
  const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: 1, path: '', name });
  const result = await call('open', { baseUrl: info.base_url, reposId: 1, path: '', name, ticket: ticket.ticket });
  assert.equal(result.success, true, 'open: ' + result.code);
}
async function read() {
  const result = await call('read');
  assert.equal(result.success, true, 'read: ' + result.code);
  return result.data;
}
async function shots(prefix) {
  let count = 1;
  for (let number = 1; number <= count; number++) {
    const result = await call('screenshot', { page: number });
    assert.equal(result.success, true, 'screenshot: ' + result.code);
    assert.equal(result.data.page, number);
    count = result.data.pageCount;
    assert.ok(count > 0 && count <= 15, 'Unexpected fixture page count');
    const file = prefix + '-page-' + number + '.png';
    await fs.writeFile(path.join(evidence, file), Buffer.from(result.data.png, 'base64'));
    report.screenshots.push(file);
  }
  const invalid = await call('screenshot', { page: count + 1 });
  assert.equal(invalid.success, false);
  assert.equal(invalid.code, 'PAGE_OUT_OF_RANGE');
  return count;
}
async function close() {
  const result = await call('close');
  assert.equal(result.success, true);
  assert.equal((await exited)[0], 0);
  worker = null;
}
function content(state) {
  return state.elements.map(item => item.type === 'table' ? { rows: item.rows } : { text: item.text, images: item.images });
}
try {
  await api('/User/login.do', { userName: users.admin.name,
    pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
  const rows = [['阶段', '工作内容与验收标准', '负责人']];
  for (let index = 1; index <= 24; index++) rows.push([
    String(index), '核对第 ' + index + ' 项需求，记录验证结果、发现的问题和处理意见。完成后由相关人员共同确认。', '项目组'
  ]);
  const spec = { pageNumbers: true, paragraphs: [
    { text: '文档管理系统实施方案', style: 'Title' },
    { text: '试点工作与验收安排', style: 'Subtitle' },
    { text: '一 项目目标', style: 'Heading1' },
    { runs: [{ text: '本期目标：', bold: true }, { text: '建立清晰的文档归档、检索和协作流程，让项目资料有据可查，交付结果可以复核。' }] },
    { text: '二 实施步骤', style: 'Heading1' },
    { text: '核对业务范围和资料清单，明确每项资料的负责人。', list: 'numbered' },
    { text: '按项目阶段整理目录，保留原始资料和版本记录。', list: 'numbered' },
    { text: '使用实际样本文档验证内容完整性与阅读体验。', list: 'numbered' },
    { text: '三 工作清单', style: 'Heading1' },
    { table: rows, columnWidths: [1, 7, 1.5] },
    { text: '四 验收与交付', style: 'Heading1' },
    { text: '验收应同时检查内容、格式与实际页面。文字和数据必须完整，标题层次应清楚，表格应可读，跨页后仍能辨认列含义。' },
    { text: '确认资料完整并记录验收结论。', list: 'bullet' },
    { text: '保存可编辑的 Word 文件及相应版本。', list: 'bullet' }
  ] };
  const stamp = Date.now();
  const name = 'layout-report-' + stamp + '.docx';
  await create(name, spec);
  report.created = name;
  await open(name);
  const initial = await read();
  assert.ok(initial.elements.some(item => item.type === 'table' && item.rows.length === 25));
  assert.ok(initial.styles.paragraph.length && initial.styles.table.length && initial.fonts.length);
  report.newPageCount = await shots('new');
  report.checks.createdAndRendered = true;
  report.availableStyles = initial.styles;
  await close();

  const plainName = 'layout-existing-' + stamp + '.docx';
  const plainSpec = { paragraphs: [
    '项目协调会议纪要', '会议时间：2026年11月11日', '一 会议结论',
    '本次会议确认了试点范围、任务分工和验收安排。各负责人按下表推进，并在完成后提交验证记录。',
    { table: [['事项', '负责人', '完成标准'], ['资料整理', '资料组', '目录和命名一致'], ['功能验证', '项目组', '结果可复核']] },
    '二 后续安排', '项目组汇总反馈，确认问题处理情况，并形成下一阶段的工作计划。'
  ] };
  await create(plainName, plainSpec);
  report.restyled = plainName;
  await open(plainName);
  const before = await read();
  await shots('existing-before');
  const ops = [];
  for (const item of before.elements.filter(item => item.type === 'paragraph')) {
    const heading = item.text.startsWith('一 ') || item.text.startsWith('二 ');
    ops.push({ op: 'set_paragraph_format', paragraph: item.index, expectedText: item.text,
      before: heading ? 240 : 0, after: 120, line: 1.35, keepNext: item.index === 0 || heading,
      keepLines: heading, ...(heading ? { heading: 1 } : {}) });
    if (item.index === 0 || heading) ops.push({ op: 'set_text_format', paragraph: item.index,
      expectedText: item.text, bold: true, size: item.index === 0 ? 24 : 16, color: '#000000' });
  }
  const table = before.elements.find(item => item.type === 'table');
  const tableStyle = before.styles.table.find(value => value === 'Grid Table 1 Light - Accent 1');
  assert.ok(tableStyle, 'Fixture editor lacks the expected built-in table style');
  ops.push({ op: 'set_table_format', table: table.index, expected: table.formatExpected,
    style: tableStyle, headerRow: true, bandedRows: true });
  const edited = await call('exec', { ops });
  assert.equal(edited.success, true, JSON.stringify(edited.data));
  const after = await read();
  assert.deepEqual(content(after), content(before));
  assert.equal(after.elements.find(item => item.type === 'table').style, tableStyle);
  report.existingPageCount = await shots('existing-after');
  report.checks.restylingPreservesContent = true;
  const conflict = await call('exec', { ops: [{ op: 'set_table_format', table: table.index,
    expected: 'stale', headerRow: false }] });
  assert.equal(conflict.data.results[0].code, 'CONFLICT');
  await close();
  await open(plainName);
  const persisted = await read();
  assert.deepEqual(content(persisted), content(before));
  assert.equal(persisted.elements.find(item => item.type === 'table').style, tableStyle);
  assert.ok(persisted.elements[0].runs.filter(run => run.text).every(run => run.format.size === 24 && run.format.bold));
  report.checks.reopenedFormatting = true;
  await close();
  report.passed = true;
} finally {
  if (worker) worker.stdin.end();
  await context.dispose();
  await fs.writeFile(path.join(evidence, 'report.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify({ passed: report.passed, checks: report.checks, evidence }));
