// Run serially on an acceptance-owned instance after integration. Does not deploy.
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import readline from 'node:readline';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const [instance, runtime] = process.argv.slice(2);
assert.ok(instance && runtime, 'Usage: node scripts/acceptance/docx-capabilities-real.mjs INSTANCE BROWSER_RUNTIME');
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
const base = info.base_url, url = new URL(base);
assert.equal(url.hostname, '127.0.0.1'); assert.notEqual(url.port, '8100');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-' + url.port + '-'));
const pluginSource = await fs.readFile(new URL('../office/docsys-ai/plugin.js', import.meta.url));
assert.deepEqual(await fs.readFile(path.join(instance, 'runtime/tomcat/webapps/DocSystem/web/static/office-editor/sdkjs-plugins/docsys-ai/plugin.js')), pluginSource, 'Stale acceptance plugin');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { request } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const context = await request.newContext();
const evidence = path.join(instance, 'evidence/docx-capabilities-' + Date.now());
await fs.mkdir(evidence, { recursive: true });
const workerPath=path.join(evidence,'office-worker.mjs');
const workerSource=(await fs.readFile(new URL('../browser/office-worker.mjs',import.meta.url),'utf8')).replace("from 'playwright-core'", 'from '+JSON.stringify(pathToFileURL(path.join(runtime,'node_modules/playwright-core/index.mjs')).href));
await fs.writeFile(workerPath,workerSource);
const target = { reposId: 1, path: '', name: 'docx-capabilities-' + Date.now() + '.docx' };
const report = { scope: 'REAL_WORKER_PINNED_DOCX_SDK_NO_MODEL', target, checks: {}, receipts: [], passed: false,
    pluginSHA256: createHash('sha256').update(pluginSource).digest('hex') };
const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLbtAAAAABJRU5ErkJggg==';
const imageHash = createHash('sha256').update(Buffer.from(png, 'base64')).digest('hex');
function python(script, input) {
    const reply = spawnSync('python3', ['-c', script], { input, maxBuffer: 10 * 1024 * 1024 });
    assert.equal(reply.status, 0, String(reply.stderr)); return reply.stdout;
}
const fixtureScript = [
    'import io,sys,zipfile,base64',
    'png=base64.b64decode(sys.stdin.read());out=io.BytesIO()',
    'w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"',
    'def p(s): return "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>"+s+"</w:t></w:r></w:p>"',
    'drawing=\'<w:p><w:r><w:drawing><wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><wp:extent cx="1440000" cy="720000"/><wp:docPr id="1" name="Fixture picture"/><a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:nvPicPr><pic:cNvPr id="1" name="Fixture picture"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rImage"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1440000" cy="720000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>\'',
    'def table(rows,image=False):',
    ' s=\'<w:tbl><w:tblPr><w:tblW w:w="8000" w:type="dxa"/><w:tblBorders><w:top w:val="single" w:sz="8" w:color="123456"/></w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="4000"/><w:gridCol w:w="4000"/></w:tblGrid>\'',
    ' for r,row in enumerate(rows):',
    '  s+="<w:tr>"',
    '  for c,text in enumerate(row): s+=\'<w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr>\'+p(text)+(drawing if image and r==0 and c==0 else "")+"</w:tc>"',
    '  s+="</w:tr>"',
    ' return s+"</w:tbl>"',
    'body=p("Preserved introduction")+table([["Picture header","B"],["C","D"]],True)+p("Middle anchor")+table([["One","Two"],["Three","Four"],["Five","Six"]])+p("Preserved conclusion")',
    'xml=\'<w:document xmlns:w="\'+w+\'" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><w:body>\'+body+\'<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="720" w:footer="720" w:gutter="0"/></w:sectPr></w:body></w:document>\'',
    'with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED) as z:',
    ' z.writestr("[Content_Types].xml",\'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>\')',
    ' z.writestr("_rels/.rels",\'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="doc" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>\')',
    ' z.writestr("word/document.xml",xml)',
    ' z.writestr("word/_rels/document.xml.rels",\'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rImage" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/fixture.png"/></Relationships>\')',
    ' z.writestr("word/media/fixture.png",png)',
    'sys.stdout.buffer.write(out.getvalue())'
].join('\n');
const inspectScript = [
    'import io,sys,zipfile,json,hashlib,xml.etree.ElementTree as E',
    'z=zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read()));root=E.fromstring(z.read("word/document.xml"))',
    'ns={"w":"http://schemas.openxmlformats.org/wordprocessingml/2006/main","a":"http://schemas.openxmlformats.org/drawingml/2006/main","wp":"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"}',
    'body=root.find("w:body",ns);sect=body.find("w:sectPr",ns)',
    'attrs=lambda x:{k.split("}")[-1]:v for k,v in x.attrib.items()}',
    'tables=[[["".join(c.itertext()) for c in r.findall("w:tc",ns)] for r in t.findall("w:tr",ns)] for t in body.findall("w:tbl",ns)]',
    'print(json.dumps({"tables":tables,"text":"".join(root.itertext()),"size":attrs(sect.find("w:pgSz",ns)),"margins":attrs(sect.find("w:pgMar",ns)),"imageHashes":sorted(hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist() if n.startswith("word/media/") and not n.endswith("/")),"imageCount":len(root.findall(".//a:blip",ns)),"extents":[attrs(x) for x in root.findall(".//wp:extent",ns)]}))'
].join('\n');
const fixture = python(fixtureScript, png);
const fixtureState = JSON.parse(python(inspectScript, fixture));
assert.equal(fixtureState.imageCount, 1); assert.ok(fixtureState.imageHashes.includes(imageHash));
let worker, workerExit, sequence = 0;
const pending = new Map();
async function api(route, form) {
    const response = await context.post(base + route, { form }); const body = await response.json();
    assert.ok(response.ok() && body.status === 'ok', route + ': ' + body.errorCode); return body.data;
}
function call(action, params = {}) {
    return new Promise((resolve, reject) => {
        const id = ++sequence, timeout = setTimeout(() => { pending.delete(id); reject(Error(action + ' timed out')); }, 70000);
        pending.set(id, reply => { clearTimeout(timeout); resolve(reply); });
        worker.stdin.write(JSON.stringify({ id, action, params }) + '\n');
    });
}
async function open() {
    worker = spawn(path.join(runtime, 'bin/node'), [workerPath], {
        env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }
    });
    workerExit = once(worker, 'exit');
    worker.stderr.on('data', bytes => fs.appendFile(path.join(evidence, 'worker.log'), bytes).catch(() => {}));
    readline.createInterface({ input: worker.stdout }).on('line', line => {
        const reply = JSON.parse(line), callback = pending.get(reply.id); pending.delete(reply.id); callback?.(reply);
    });
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', target);
    assert.equal((await call('open', { baseUrl: base, ...target, ticket: ticket.ticket })).success, true);
}
async function read() { const reply = await call('read'); assert.equal(reply.success, true, 'read: ' + reply.code); return reply.data; }
async function edit(ops) {
    const reply = await call('exec', { ops }); report.receipts.push({ ops, reply });
    assert.equal(reply.success, true, 'exec: ' + reply.code); assert.equal(reply.data.complete, true, JSON.stringify(reply.data.results));
}
async function conflict(ops, code) {
    const reply = await call('exec', { ops }); report.receipts.push({ ops, reply });
    assert.equal(reply.data?.results[0].code, code, JSON.stringify(reply)); assert.equal(reply.data.applied, 0);
}
async function close() {
    assert.equal((await call('flush')).success, true, 'Collaboration save acknowledgement failed');
    assert.equal((await call('close')).success, true); assert.equal((await workerExit)[0], 0); worker = null;
}
const tables = state => state.elements.filter(e => e.type === 'table');
const content = state => state.elements.map(e => e.type === 'table' ? { rows: e.rows, style: e.style, look: e.look } : { text: e.text, images: e.images });
const layout = state => Object.fromEntries(['width', 'height', 'left', 'top', 'right', 'bottom'].map(k => [k, Math.round(state.pageLayout[k])]));
async function persisted(check, label) {
    let last;
    for (let attempt = 0; attempt < 50; attempt++) {
        const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST' });
        const response = await context.get(new URL(link.fileLink, base + '/').href);
        assert.ok(response.ok()); const bytes = await response.body(); last = JSON.parse(python(inspectScript, bytes));
        if (check(last)) {
            await fs.writeFile(path.join(evidence, label + '.docx'), bytes); report[label] = last; return last;
        }
        await new Promise(resolve => setTimeout(resolve, 400));
    }
    throw Error('Persisted DOCX mismatch ' + label + ': ' + JSON.stringify(last));
}
try {
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const uploaded = await context.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name,
        type: '1', size: String(fixture.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: fixture } } });
    assert.equal((await uploaded.json()).status, 'ok');
    await open(); const initial = await read(); assert.equal(tables(initial).length, 2); report.initial = initial;
    const pictureTable = tables(initial)[0]; assert.match(pictureTable.expected, /^sha256:[a-f0-9]{64}$/);
    await edit([{ op: 'delete_table', table: pictureTable.index, expected: pictureTable.expected }]);
    assert.equal(tables(await read()).length, 1);
    report.checks.pictureTableDeletion = true;
    let table = tables(await read()).at(-1);
    await edit([{ op: 'insert_table_row', table: table.index, expected: table.expected, row: 1, position: 'before' }]);
    table = tables(await read()).at(-1); assert.equal(table.rows.length, 4); assert.ok(table.rows[1].every(cell => cell === ''));
    await edit([{ op: 'delete_table_row', table: table.index, expected: table.expected, row: 2 }]);
    assert.equal(tables(await read()).at(-1).rows.length, 3);
    report.checks.rowOperations = true;
    table = tables(await read()).at(-1); const stale = table.expected;
    await edit([{ op: 'set_table_format', table: table.index, expected: table.formatExpected, headerRow: !table.look.headerRow }]);
    for (const op of ['delete_table', 'insert_table_row', 'delete_table_row'])
        await conflict([{ op, table: table.index, expected: stale, row: 0, position: 'after' }], 'CONFLICT');
    report.checks.sameTextFormatConflict = true;
    let state = await read();
    await edit([{ op: 'set_page_layout', expected: state.pageLayout.expected, width: 16838, height: 11906,
        left: 1000, top: 1100, right: 1200, bottom: 1300 }]);
    assert.deepEqual(layout(await read()), { width: 16838, height: 11906, left: 1000, top: 1100, right: 1200, bottom: 1300 });
    await conflict([{ op: 'set_page_layout', expected: state.pageLayout.expected, left: 900 }], 'CONFLICT');
    report.checks.pageLayoutConflict = true;
    const final = await read(); await close();
    await persisted(d => d.tables.length === 1 && d.tables[0].length === 3 && d.imageCount === 0
        && +d.size.w === 16838 && +d.size.h === 11906 && +d.margins.left === 1000 && +d.margins.bottom === 1300, 'final');
    await open(); assert.deepEqual(content(await read()), content(final)); assert.deepEqual(layout(await read()), layout(final));
    await close(); report.checks.editedRowsAndLandscapePersistedAfterReopen = true; report.passed = true;
} catch (error) { report.error = error.stack; throw error; }
finally {
    if (worker) worker.stdin.end();
    await context.dispose(); await fs.writeFile(path.join(evidence, 'report.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify({ passed: report.passed, checks: report.checks, evidence }));
}
