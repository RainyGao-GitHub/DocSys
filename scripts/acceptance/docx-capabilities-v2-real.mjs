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
const { request, chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const context = await request.newContext();
const evidence = path.join(instance, 'evidence/docx-capabilities-' + Date.now());
await fs.mkdir(evidence, { recursive: true });
const workerPath=path.join(evidence,'office-worker.mjs');
const workerSource=(await fs.readFile(new URL('../browser/office-worker.mjs',import.meta.url),'utf8')).replace("from 'playwright-core'", 'from '+JSON.stringify(pathToFileURL(path.join(runtime,'node_modules/playwright-core/index.mjs')).href));
await fs.writeFile(workerPath,workerSource);
const target = { reposId: 1, path: '', name: 'docx-capabilities-v2-' + Date.now() + '.docx' };
const report = { scope: 'REAL_WORKER_PINNED_DOCX_SDK_NO_MODEL', target, checks: {}, receipts: [], passed: false,
    pluginSHA256: createHash('sha256').update(pluginSource).digest('hex') };
function imageBytes(rgb) {
    return python('import struct,zlib,base64,sys; rgb=bytes(map(int,sys.stdin.read().split(","))); c=lambda t,b:struct.pack("!I",len(b))+t+b+struct.pack("!I",zlib.crc32(t+b)); print(base64.b64encode(b"\\x89PNG\\r\\n\\x1a\\n"+c(b"IHDR",struct.pack("!2I5B",2,1,8,2,0,0,0))+c(b"IDAT",zlib.compress(b"\\x00"+rgb+rgb))+c(b"IEND",b"")).decode())',rgb).toString().trim();
}
const png = imageBytes('255,0,0'), replacement = imageBytes('0,0,255');
const replacementHash = createHash('sha256').update(Buffer.from(replacement,'base64')).digest('hex');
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
    'body=p("Preserved introduction")+drawing+table([["Picture header","B"],["C","D"]],True)+p("Middle anchor")+table([["One","Two"],["Three","Four"],["Five","Six"]])+p("Preserved conclusion")',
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
    'print(json.dumps({"tables":tables,"text":"".join(root.itertext()),"size":attrs(sect.find("w:pgSz",ns)),"margins":attrs(sect.find("w:pgMar",ns)),"imageHashes":sorted(hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist() if n.startswith("word/media/") and not n.endswith("/")),"grids":[[int(x.attrib["{"+ns["w"]+"}w"]) for x in t.findall("w:tblGrid/w:gridCol",ns)] for t in body.findall("w:tbl",ns)],"imageCount":len(root.findall(".//a:blip",ns)),"extents":[attrs(x) for x in root.findall(".//wp:extent",ns)]}))'
].join('\n');
const fixture = python(fixtureScript, png);
const fixtureState = JSON.parse(python(inspectScript, fixture));
assert.equal(fixtureState.imageCount, 2); assert.ok(fixtureState.imageHashes.includes(imageHash));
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
    const opened=await call('open', { baseUrl: base, ...target, ticket: ticket.ticket });
    assert.equal(opened.success, true, 'Open failed: '+opened.code);
}
async function read() { const reply = await call('read'); assert.equal(reply.success, true, 'read: ' + reply.code); return reply.data; }
async function edit(ops) {
    const reply = await call('exec', { ops }); report.receipts.push({ ops, reply });
    assert.equal(reply.success, true, 'exec: ' + reply.code); assert.equal(reply.data.complete, true, JSON.stringify(reply.data.results));
    assert.ok(reply.data.document?.elements && reply.data.document?.pageLayout, 'Exec must return latest complete document');
    const actual=await read();
    assert.deepEqual(reply.data.document.elements,actual.elements,'Returned document must retain reusable current expected');
    assert.deepEqual(reply.data.document.images,actual.images);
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
let browser, peerPage, peerPlugin;
async function openPeer() {
    browser = await chromium.launch({ headless: true });
    const ctx = await browser.newContext({ viewport: {width:1440,height:1000} });
    await ctx.addCookies((await context.storageState()).cookies);
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview:'office', urlStyle:'REST' });
    const root = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
    const config = { documentType:'word', type:'desktop', width:'100%', height:'100%',
        document:{ fileType:'docx', title:target.name, key:String(link.key), url:new URL(link.fileLink,base+'/').href, permissions:{edit:true}},
        editorConfig:{mode:'edit',lang:'en',callbackUrl:new URL(link.saveFileLink,base+'/').href,user:{id:String(link.userId),name:'DOCX peer'},coEditing:{mode:'fast',change:false},plugins:{pluginsData:[root+'config.json'],autostart:['asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}']}} };
    peerPage = await ctx.newPage();
    await peerPage.route(base+'/docx-peer.html',r=>r.fulfill({contentType:'text/html',body:'<html><body style="margin:0"><div id="editor" style="height:100vh"></div><script src="'+base+'/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c='+JSON.stringify(config)+';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script></body></html>'}));
    await peerPage.goto(base+'/docx-peer.html'); await peerPage.waitForFunction(()=>window.ready===true,undefined,{timeout:45000});
    for(let i=0;i<150;i++) { peerPlugin=peerPage.frames().find(f=>f.url().startsWith(root)); if(peerPlugin && await peerPlugin.evaluate(()=>window.docsysAI?.ready))break;await peerPage.waitForTimeout(100); }
}
async function peerRead() {
    return peerPlugin.evaluate(async()=>{
        const imageKeys={};const {images}=await window.docsysAI.command({action:'image_sources',documentType:'word'});
        for(const {source,url} of images) {const bytes=new Uint8Array(await (await fetch(url)).arrayBuffer());const hash=[...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))].map(b=>b.toString(16).padStart(2,'0')).join('');imageKeys[source]={hash,dataUrl:'data:image/png;base64,'+btoa(String.fromCharCode(...bytes))};}
        return window.docsysAI.command({action:'read',documentType:'word',imageKeys});
    });
}
async function peerSees(check) {
    for(let i=0;i<70;i++){
        try { const s=await peerRead();if(check(s))return s; }
        catch(error) { if(!String(error.message).includes('IMAGE_SOURCE_UNAVAILABLE'))throw error; }
        await peerPage.waitForTimeout(100);
    }throw Error('Peer did not observe edit');
}
async function lockContention() {
    const editor = peerPage.frames().find(f => f.url().includes('/documenteditor/main/index.html'));
    assert.equal((await call('flush')).success, true);
    const synchronized = tables(await read()).at(-1);
    await peerSees(s => tables(s).at(-1).id === synchronized.id);
    await editor.waitForFunction(() => {
        const api=window.g_asc_plugins.api, table=api.GetDocument().GetElement(4).Table;
        return api.P8 && !api.isDocumentModified() && (!api.pl.lm.pM[table.Ib()] || api.pl.lm.pM[table.Ib()].state===0);
    }, undefined, {timeout:15000});
    const lockId = await editor.evaluate(async () => {
        const api = window.g_asc_plugins.api, doc = api.GetDocument();
        const table = doc.GetElement(4).Table;
        const transport = api.pl.lm;
        window.docxLockTrace=[]; const send=transport.fZ;window.docxTestSend=send;transport.fZ=function(data){window.docxLockTrace.push({type:data.type,release:data.releaseLocks});return send.apply(this,arguments);};
        window.docxTestRelease = transport.rDb; transport.rDb = function () {window.docxLockTrace.push({type:'suppressed-release'});};
        window.docxTestSave = transport.unb; transport.unb = function () {window.docxLockTrace.push({type:'suppressed-save'});};
        window.docxTestClearLock = transport.Ifd; transport.Ifd = function(id){if(id!==table.Ib())return window.docxTestClearLock.apply(this,arguments);};
        const result = await new Promise(resolve => api.pl.m4b([table.Ib()], resolve));
        if (!result.lock) throw Error('Cannot hold table lock');
        table.cg.gJ(window.AscCommon.Gba, false); window.AscCommon.Gd.ilb(table);
        if (transport.pM[table.Ib()]?.state !== 2) throw Error('Table lock not held');
        return table.Ib();
    });
    try {
        const table=tables(await read()).at(-1);
        const reply=await call('exec',{ops:[{op:'delete_table_column',table:table.index,col:0,expected:table.expected}]});
        report.receipts.push({lockId,reply});
        assert.equal(reply.data?.results[0].code,'CONFLICT_OR_BUSY',JSON.stringify({lockId,results:reply.data?.results,code:reply.code}));
        assert.equal(reply.data?.sideEffect,'NONE_PRECONDITION_REJECTION');
        assert.deepEqual(tables(await read()).at(-1).rows,table.rows);
        const held=await editor.evaluate(id=>({same:window.editor===window.g_asc_plugins.api,state:window.g_asc_plugins.api.pl.lm.pM[id],trace:window.docxLockTrace}),lockId);
        report.lockHeld=held;assert.equal(held.state?.state,2,JSON.stringify(held));
        report.checks.nativeServerLockContentionRejectedWithoutMutation=true;
    } finally {
        await editor.evaluate(()=>{const t=window.editor.pl.lm;t.rDb=window.docxTestRelease;t.unb=window.docxTestSave;t.Ifd=window.docxTestClearLock;t.fZ=window.docxTestSend;});
    }
}
async function assessNativeStructures() {
    await openPeer();
    const editor=peerPage.frames().find(f=>f.url().includes('/documenteditor/main/index.html'));
    report.nativeStructureAssessment=await editor.evaluate(async()=>{
        const api=window.g_asc_plugins.api, doc=api.GetDocument(), table=doc.GetElement(4);
        api.Ea.Ua.Bf(window.AscDFH.Zkc);api.hUc();
        const merged=table.MergeCells([table.GetRow(0).GetCell(0),table.GetRow(0).GetCell(1)]);
        await new Promise(resolve=>api.fUc(resolve));
        const afterMerge={cells:table.GetRow(0).GetCellsCount(),span:table.GetRow(0).GetCell(0).Kb.pk()};
        const split=table.Split(table.GetRow(0).GetCell(0),2,1);
        await new Promise(resolve=>api.fUc(resolve));
        const afterSplit={cells:table.GetRow(0).GetCellsCount(),span:table.GetRow(0).GetCell(0).Kb.pk()};
        return {mergeReturnedCell:!!merged,afterMerge,splitReturnedTable:!!split,afterSplit,
            publicSectionEnumeration:typeof doc.GetSections==='function',publicInsertSection:typeof doc.InsertSection,
            publicAddSection:typeof doc.AddSection,publicUpdateAllFields:typeof doc.UpdateAllFields,publicAddTableOfContents:typeof doc.AddTableOfContents};
    });
    const state=await peerRead();
    report.nativeStructureAssessment.resultingRows=tables(state)[1].rows;
    report.nativeStructureAssessment.resultingGrid=tables(state)[1].grid;
    assert.equal(report.nativeStructureAssessment.mergeReturnedCell,true);
    assert.equal(report.nativeStructureAssessment.afterMerge.span,2);
    assert.equal(report.nativeStructureAssessment.splitReturnedTable,true);
    // Use the product worker for the merged-grid refusal with authorized existing image bytes.
    await open();const merged=tables(await read()).at(-1);
    await conflict([{op:'delete_table_column',table:merged.index,col:0,expected:merged.expected}],'MERGED_TABLE_UNSUPPORTED');
    await close();
    report.nativeStructureAssessment.mergedColumnWrite='MERGED_TABLE_UNSUPPORTED';
    report.nativeStructureAssessment.exposure='ASSESSED_ONLY_NO_MERGE_SPLIT_SECTION_OR_FIELD_WRITE_OP';
    await browser.close();browser=null;report.checks.nativeMergeSplitAndSectionFieldSurfaceAssessed=true;
}
try {
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const uploaded = await context.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name: target.name,
        type: '1', size: String(fixture.length), uploadFile: { name: target.name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: fixture } } });
    assert.equal((await uploaded.json()).status, 'ok');
    await openPeer(); await open(); const initial = await read(); report.initial=initial;
    assert.equal(initial.images.length,2); assert.ok(initial.images.every(i=>i.supported));
    assert.ok(initial.images.some(i=>i.location.table!==undefined));
    assert.ok(initial.images.some(i=>i.location.table===undefined));
    assert.ok(initial.images.every(i=>i.contentHash===imageHash && i.width===40 && i.height===20));
    report.checks.imagesReadWithIdentityLocationBytesAndDimensions=true;
    let image=initial.images.find(i=>i.location.table===undefined);
    await edit([{op:'delete_image',imageId:image.imageId,expected:image.expected}]);
    assert.equal((await read()).images.length,1);await peerSees(s=>s.images.length===1);
    report.checks.imageDeleteSync=true;
    image=(await read()).images.find(i=>i.location.table!==undefined);
    await edit([{op:'replace_image',imageId:image.imageId,expected:image.expected,dataUrl:'data:image/png;base64,'+replacement}]);
    let changed=(await read()).images.find(i=>i.imageId===image.imageId);
    assert.equal(changed.contentHash,replacementHash);assert.equal(changed.width,image.width);assert.equal(changed.drawingId,image.drawingId);
    await peerSees(s=>s.images.some(i=>i.contentHash===replacementHash));
    await conflict([{op:'delete_image',imageId:image.imageId,expected:image.expected}],'CONFLICT');
    await edit([{op:'replace_image',imageId:changed.imageId,expected:changed.expected,dataUrl:'data:image/png;base64,'+png,width:30,height:15}]);
    await peerSees(s=>s.images.some(i=>Math.abs(i.width-30)<0.01));
    report.checks.imageReplacePreservesIdentityAnchorSizeConflict=true;
    let table=tables(await read()).at(-1);const originalRows=table.rows;
    await edit([{op:'insert_table_column',table:table.index,col:0,position:'before',expected:table.expected}]);
    table=tables(await read()).at(-1);assert.deepEqual(table.rows,originalRows.map(r=>['',...r]));await peerSees(s=>tables(s).at(-1).rows[0].length===3);
    await edit([{op:'delete_table_column',table:table.index,col:1,expected:table.expected}]);
    table=tables(await read()).at(-1);assert.deepEqual(table.rows,originalRows.map(r=>['',r[1]]));
    await peerSees(s=>tables(s).at(-1).rows[0][0]==='');
    report.checks.columnInsertDeleteSync=true;
    table=tables(await read()).at(-1);
    await edit([{op:'set_table_column_widths',table:table.index,expected:table.expected,widths:[2500,5000]}]);
    table=tables(await read()).at(-1);report.widthState=table.grid;assert.ok(table.grid.columnWidths.every((w,i)=>Math.abs(w-[2500,5000][i])<1));
    await peerSees(s=>tables(s).at(-1).grid.columnWidths.every((w,i)=>Math.abs(w-[2500,5000][i])<1));
    await conflict([{op:'set_table_column_widths',table:table.index,expected:table.expected,widths:[5000]}],'INVALID_COLUMN_WIDTHS');
    report.checks.columnWidthsSyncValidation=true;
    await lockContention();
    await browser.close();browser=null;await close();
    await persisted(d=>d.imageCount===1 && d.imageHashes.includes(imageHash) && d.tables[1][0].length===2 && d.grids[1].join(',')==='2500,5000' && d.extents.some(e=>+e.cx===1080000 && +e.cy===540000),'final');
    await open();const final=await read();assert.equal(final.images.length,1);assert.equal(final.images[0].contentHash,imageHash);assert.deepEqual(tables(final)[1].rows,originalRows.map(r=>['',r[1]]));
    await fs.writeFile(path.join(evidence,'final-read.json'),JSON.stringify(final,null,2));
    let mixedState=await read(), mixedTables=tables(mixedState);
    await edit([{op:'insert_table_column',table:mixedTables[1].index,col:0,position:'after',expected:mixedTables[1].expected},
        {op:'delete_table',table:mixedTables[0].index,expected:mixedTables[0].expected}]);
    assert.equal(tables(await read()).length,1);
    report.checks.mixedColumnEditAndImageTableDelete=true;
    await close();
    report.checks.editedImagesColumnsWidthsSavedAndReopened=true;
    await assessNativeStructures();report.passed=true;
} catch (error) { report.error = error.stack; throw error; }
finally {
    if (worker) worker.stdin.end();
    if(browser)await browser.close();
    await context.dispose(); await fs.writeFile(path.join(evidence, 'report.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify({ passed: report.passed, checks: report.checks, evidence }));
}
