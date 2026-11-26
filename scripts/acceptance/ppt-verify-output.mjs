import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import readline from 'node:readline';
import assert from 'node:assert/strict';

const [base, runtime, credentialsFile, vid, directory, name, output] = process.argv.slice(2);
assert.ok(['http://127.0.0.1:8100/DocSystem', 'http://127.0.0.1:8102/DocSystem'].includes(base));
const credentials = JSON.parse(await fs.readFile(credentialsFile, 'utf8'));
const { request } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')).href);
const client = await request.newContext();
async function api(route, form) {
  const response = await client.post(base + route, { form, timeout: 60000 });
  const body = await response.json();
  assert.ok(response.ok() && (body.status === 'ok' || body.success === true), route + ': ' + body.errorCode);
  return body.data;
}
await api('/User/login.do', { userName: credentials.username,
  pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
const target = { reposId: Number(vid), path: directory, name };
const ticket = await api('/Bussiness/getAIOfficeTicket.do', target);
const child = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
  env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }
});
const exited = once(child, 'exit');
child.stderr.resume();
const waiting = new Map(); let next = 0;
const lines = readline.createInterface({ input: child.stdout });
lines.on('line', line => { const result = JSON.parse(line); waiting.get(result.id)?.(result); waiting.delete(result.id); });
function call(action, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++next;
    const timer = setTimeout(() => { waiting.delete(id); reject(Error(action + ' timed out')); }, 65000);
    waiting.set(id, result => { clearTimeout(timer); result.success ? resolve(result.data) : reject(Error(action + ': ' + result.code)); });
    child.stdin.write(JSON.stringify({ id, action, params }) + '\n');
  });
}
await fs.mkdir(output, { recursive: true });
try {
  await call('open', { baseUrl: base, ...target, ticket: ticket.ticket });
  await call('flush');
  const document = await call('read');
  await fs.writeFile(path.join(output, 'live.json'), JSON.stringify(document, null, 2));
  const snapshot = await api('/agent/office/snapshot', { vid: Number(vid), path: directory, name });
  await fs.writeFile(path.join(output, 'snapshot.pptx'), Buffer.from(snapshot.snapshotBase64, 'base64'));
  delete snapshot.snapshotBase64;
  await fs.writeFile(path.join(output, 'snapshot.json'), JSON.stringify(snapshot, null, 2));
  for (let page = 1; page <= document.slideCount; page++) {
    const shot = await call('screenshot', { page });
    assert.equal(shot.page, page); assert.equal(shot.pageCount, document.slideCount);
    await fs.writeFile(path.join(output, 'page-' + String(page).padStart(2, '0') + '.png'), Buffer.from(shot.png, 'base64'));
  }
  console.log(JSON.stringify({ pages: document.slideCount, snapshotSha256: snapshot.sha256, output }));
} finally {
  if (child.exitCode === null) {
    await call('close').catch(() => {});
    await Promise.race([exited, new Promise(resolve => setTimeout(resolve, 8000))]);
    if (child.exitCode === null) child.kill('SIGTERM');
  }
  lines.close();
  await client.dispose();
}
