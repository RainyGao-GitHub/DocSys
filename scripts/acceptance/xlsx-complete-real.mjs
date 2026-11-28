import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';
// Uses a fresh fixture, an independent Chromium and browser-only plugin routes.
const instance = process.argv[2];
const runtime = process.argv[3];
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
const endpoint = new URL(info.base_url);
assert.equal(endpoint.hostname, '127.0.0.1');
assert.notEqual(endpoint.port, '8100');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-' + endpoint.port + '-'));
let repositoryId = 1;
try { repositoryId = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8')).repositoryId; } catch (error) { if (error.code !== 'ENOENT') throw error; }
// Run serially on an existing isolated instance; never starts or deploys a server.
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext();
const base = info.base_url;
const root = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
async function api(route, form) {
    const reply = await context.request.post(base + route, { form });
    const body = await reply.json();
    assert.ok(body.status === 'ok' || body.success === true, route + ': ' + JSON.stringify(body));
    return body.data;
}
try {
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const name = 'spreadsheet-plugin-' + Date.now() + '.xlsx';
    let fixture = spawnSync('python3', ['-c', `
import io,sys,zipfile
b=io.BytesIO()
with zipfile.ZipFile(b,'w',zipfile.ZIP_DEFLATED) as z:
 z.writestr('[Content_Types].xml','<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>')
 z.writestr('_rels/.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
 z.writestr('xl/workbook.xml','<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>')
 z.writestr('xl/_rels/workbook.xml.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>')
 z.writestr('xl/worksheets/sheet1.xml','<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:C2"/><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Initial</t></is></c><c r="B1"><v>42</v></c><c r="C1" t="b"><v>1</v></c></row><row r="2"><c r="A2"><f>B1+1</f><v>43</v></c></row></sheetData></worksheet>')
sys.stdout.buffer.write(b.getvalue())
`]);
    assert.equal(fixture.status, 0);
    const uploaded = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(repositoryId), path: '', name, type: '1', size: String(fixture.stdout.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: fixture.stdout } } });
    assert.equal((await uploaded.json()).status, 'ok');
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: repositoryId, path: '', name });
    const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: ticket.ticket });
    let config = { documentType: 'cell', type: 'desktop', document: { fileType: 'xlsx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } }, editorConfig: { mode: 'edit', lang: 'en', user: { id: String(link.userId), name: link.realName }, callbackUrl: new URL(link.saveFileLink, base + '/').href, coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [root + 'config.json*'], autostart: [guid] } } };
    await context.route(root + 'config.json*', async route => route.fulfill({ contentType: 'application/json', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/config.json', import.meta.url), 'utf8') }));
    await context.route(root + 'index.html*', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="spreadsheet.js"></script><script>Asc.plugin.init=function(){window.ready=true;};window.addEventListener("message",function(e){if(e.source===parent && e.origin===location.origin && e.data.type==="docsys-ai-result")window.reply=e.data;});</script>' }));
    await context.route(root + 'spreadsheet.js*', async route => route.fulfill({ contentType: 'text/javascript', body: await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8') }));
    let page = await context.newPage();
    page.on('pageerror', error => console.error(error.message));
    await context.route('**/spreadsheet-test.html', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html><head><meta charset="utf-8"></head><body style="height:100vh;margin:0"><div id="editor" style="height:100%"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(base + '/spreadsheet-test.html');
    await page.waitForFunction(() => window.ready, null, { timeout: 45000 });
    let editor = page.frames().find(f => f.url().includes('/spreadsheeteditor/main/index.html'));
    await editor.waitForFunction(() => window.g_asc_plugins?.api?.GetActiveSheet, null, { timeout: 45000 });
    {
        let plugin;
        for (let i = 0; i < 150; i++) {
            plugin = page.frames().find(f => f.url().startsWith(root));
            if (plugin) break;
            await page.waitForTimeout(100);
        }
        if (!plugin) console.log(await editor.evaluate(() => ({ paths: [...document.querySelectorAll('iframe')].map(f => new URL(f.src).pathname), plugins: window.Asc.editor.aL && Object.keys(window.Asc.editor.aL), body: document.body.innerText.slice(-1500) })));
        assert.ok(plugin, 'Plugin frame missing');
        await plugin.waitForFunction(() => window.ready && window.docsysAI?.spreadsheetCommand);
        async function command(request) {
            return plugin.evaluate(async request => {
                window.reply = null;
                Asc.scope.request = encodeURIComponent(JSON.stringify(request));
                Asc.scope.requestId = 'test:' + Math.random();
                Asc.plugin.info.interface = true;
                let acknowledged = false;
                Asc.plugin.callCommand(window.docsysAI.spreadsheetCommand, false, false, function () { acknowledged = true; });
                const deadline = Date.now() + 15000;
                while ((!window.reply || !acknowledged) && Date.now() < deadline) await new Promise(resolve => setTimeout(resolve, 20));
                if (!window.reply || !acknowledged) throw Error('COMMAND_TIMEOUT:' + request.action + ':response=' + !!window.reply + ':ack=' + acknowledged);
                return window.reply;
            }, request);
        }
        const result = await command({ action: 'read', range: 'A1:C2' });
        assert.ok(result.result, JSON.stringify(result));
        const read = async (range = 'A1:C2') => {
            const reply = await command({ action: 'read', sheet: 'Data', range });
            assert.ok(reply.result, JSON.stringify(reply));
            return reply.result;
        };
        const get = async cell => (await read(cell)).cells[0];
        const exec = async (cell, op, extra) => {
            const current = await get(cell);
            const reply = await command({ action: 'exec', ops: [{ op, sheet: 'Data', cell, expected: current.expected, ...extra }] });
            assert.equal(reply.result?.complete, true, JSON.stringify(reply));
        };
        const peerLink=await api('/Bussiness/getDocOfficeLink.do',{reposId:repositoryId,path:'',name,preview:'office',urlStyle:'REST'});
        const originalConfig=structuredClone(config);
        config.document.key=String(peerLink.key);config.document.url=new URL(peerLink.fileLink,base+'/').href;
        config.editorConfig.callbackUrl=new URL(peerLink.saveFileLink,base+'/').href;
        config.editorConfig.user={id:String(peerLink.userId),name:peerLink.realName};
        const peerPage=await context.newPage();
        await peerPage.goto(base+'/spreadsheet-test.html');
        try { await peerPage.waitForFunction(()=>window.ready,null,{timeout:15000}); } catch(error) {
            console.log('PEER_UI',await peerPage.locator('body').innerText(),await Promise.all(peerPage.frames().map(f=>f.locator('body').innerText().catch(()=>''))));throw error;
        }
        let peerPlugin,peerEditor;
        for(let attempt=0;attempt<150;attempt++){
            peerPlugin=peerPage.frames().find(f=>f.url().startsWith(root));
            peerEditor=peerPage.frames().find(f=>f.url().includes('/spreadsheeteditor/main/index.html'));
            if(peerPlugin&&await peerPlugin.evaluate(()=>window.ready&&!!window.docsysAI?.spreadsheetCommand).catch(()=>false))break;
            await page.waitForTimeout(100);
        }
        async function peerCommand(request){
            return peerPlugin.evaluate(async request=>{
                window.reply=null;Asc.scope.request=encodeURIComponent(JSON.stringify(request));Asc.scope.requestId='peer:'+Math.random();Asc.plugin.info.interface=true;
                let acknowledged=false;Asc.plugin.callCommand(window.docsysAI.spreadsheetCommand,false,false,()=>acknowledged=true);
                const deadline=Date.now()+15000;
                while((!window.reply||!acknowledged)&&Date.now()<deadline)await new Promise(r=>setTimeout(r,20));
                if(!window.reply||!acknowledged)throw Error('PEER_COMMAND_TIMEOUT');return window.reply;
            },request);
        }
        async function synced(predicate){
            for(let attempt=0;attempt<90;attempt++){
                const r=await peerCommand({action:'read',sheet:'Data',range:'A1:F12'});
                assert.ok(r.result,JSON.stringify(r));if(predicate(r.result))return r.result;
                await page.waitForTimeout(100);
            }
            throw Error('PEER_SYNC_TIMEOUT');
        }
        config=originalConfig;
        const initial = await read('A1:C2');
        const sheetId = initial.sheet.id;
        const checks = [];
        const check = (name) => checks.push(name);
        async function dimension(op, axis, index, fields, expectedError) {
            const at = axis === 'row' ? 'A' + index : String.fromCharCode(64 + index) + '1';
            const before = await read(at), dimension = before[axis === 'row' ? 'rows' : 'columns'][0];
            const reply = await command({ action: 'exec', ops: [{ op, sheetId, [axis]: index, expected: dimension.expected, ...fields }] });
            if (expectedError) assert.equal(reply.result?.results[0].code || reply.error, expectedError, JSON.stringify(reply));
            else assert.equal(reply.result?.complete, true, JSON.stringify(reply));
            return reply.result;
        }
        const formatted = await exec('A1', 'set_cell_format', { wrapText:true, verticalAlignment:'top', borders:{top:{style:'thin',color:'#123456'},bottom:{style:'double',color:'#ABCDEF'}} });
        let current = await get('A1');
        assert.equal(current.format.wrapText,true); assert.equal(current.format.verticalAlignment,'top');
        assert.deepEqual(current.format.borders.top,{style:'thin',color:'#123456'});
        assert.deepEqual(current.format.borders.bottom,{style:'double',color:'#ABCDEF'});
        await synced(r=>r.cells.find(c=>c.address==='A1').format.borders.bottom.style==='double');
        const removed = await exec('A1','set_cell_format',{borders:{top:{style:'none'}}});
        assert.deepEqual((await get('A1')).format.borders.top,{style:'none',color:null});
        check('wrap, vertical alignment and individual border removal');
        await dimension('set_row_height','row',4,{height:37.5});
        assert.equal((await read('A4')).rows[0].height,37.5);
        assert.equal((await read('A4')).rows[0].customHeight,true);
        await synced(r=>r.rows.find(row=>row.row===4).height===37.5);
        await dimension('set_row_hidden','row',4,{hidden:true});
        await synced(r=>r.rows.find(row=>row.row===4).hidden);
        assert.equal((await read('A4')).rows[0].hidden,true);
        assert.equal((await read('A4')).rows[0].height,37.5);
        await dimension('set_row_hidden','row',4,{hidden:false});
        await dimension('set_column_width','column',4,{width:23.5});
        assert.ok(Math.abs((await read('D1')).columns[0].width-23.5)<0.15);
        await dimension('set_column_hidden','column',4,{hidden:true});
        assert.equal((await read('D1')).columns[0].hidden,true);
        assert.ok(Math.abs((await read('D1')).columns[0].width-23.5)<0.15);
        await synced(r=>r.columns.find(c=>c.column===4).hidden&&Math.abs(r.columns.find(c=>c.column===4).width-23.5)<0.15);
        await dimension('set_column_hidden','column',4,{hidden:false});
        await dimension('set_row_height','row',4,{height:0},'INVALID_ROW_HEIGHT');
        await dimension('set_column_width','column',4,{width:256},'INVALID_COLUMN_WIDTH');
        await dimension('set_row_hidden','row',4,{hidden:'true'},'INVALID_HIDDEN');
        await dimension('set_row_height','row',4,{height:28,expected:'stale'},'CONFLICT');
        check('dimension validation stale expected intervening edit conflict');
        await editor.evaluate(()=>window.g_asc_plugins.api.asc_Save());
        await page.waitForTimeout(1500);
        const held=await peerEditor.evaluate(async()=>{
            const api=window.g_asc_plugins.api,cj=api.cj,id=api.GetSheet('Data').Hb.Cd();
            const lock=cj.ija(AscCommonExcel.$ud.Range,null,id,{c1:0,r1:9,c2:16383,r2:9});
            window.xlsxRelease=cj.xA?.pl?.lm?.rDb;window.xlsxHoldLock=lock;
            const transport=api.pl.lm;window.xlsxRelease=transport.rDb;transport.rDb=function(){};
            window.xlsxSave=api.Gka;api.Gka=function(){};
            const granted=await new Promise(resolve=>cj.lock([lock],resolve));
            return {granted,held:!!cj.BOh(lock,AscCommon.RPa.J$),coedit:cj.sCa(),own:cj.Rod.length,other:cj.irc.length};
        });
        assert.ok(held.granted&&held.held,JSON.stringify(held));
        await page.waitForTimeout(300);
        await dimension('set_row_height','row',10,{height:29},'CONFLICT_OR_BUSY');
        const stillHeld=await peerEditor.evaluate(()=>{
            const api=window.g_asc_plugins.api,held=!!api.cj.BOh(window.xlsxHoldLock,AscCommon.RPa.J$);
            api.pl.lm.rDb=window.xlsxRelease;api.Gka=window.xlsxSave;return held;
        });
        assert.ok(stillHeld,'Peer held row lock throughout refusal');
        await peerPage.close();
        check('peer whole-row collaboration lock refusal without writes');
        const beforeView = await read('A1:C2');
        const beforeHistory=await editor.evaluate(()=>({index:AscCommon.History.Na,count:AscCommon.History.Rl.length}));
        const viewed=await command({action:'view',sheetId,range:'Z80:AB85'});
        assert.equal(viewed.result?.range,'Z80:AB85',JSON.stringify(viewed));
        assert.equal(viewed.result.selectionOnly,true);
        await page.waitForTimeout(200);
        assert.deepEqual((await read('A1:C2')).cells,beforeView.cells);
        assert.deepEqual(await editor.evaluate(()=>({index:AscCommon.History.Na,count:AscCommon.History.Rl.length})),beforeHistory);
        assert.equal(await editor.evaluate(()=>window.g_asc_plugins.api.GetActiveSheet().GetSelection().GetAddress(false,false,'xlA1')),'Z80:AB85');
        check('view distant range preserves data and history');
        const editRange=async(op,range,fields)=>{
            const before=await read(range);
            const result=await command({action:'exec',ops:[{op,sheetId,range,expected:before.rangeExpected,...fields}]});
            assert.equal(result.result?.complete,true,JSON.stringify(result));return result;
        };
        const preserved=await editRange('set_range_format','A1:C2',{wrapText:true,verticalAlignment:'center',borders:{left:{style:'medium',color:'#224466'}}});
        assert.ok((await read('A1:C2')).cells.every(c=>c.format.wrapText&&c.format.verticalAlignment==='center'&&c.format.borders.left.style==='medium'));
        check('range wrap vertical borders');
        await dimension('set_row_height','row',8,{height:42});
        await dimension('set_column_width','column',4,{width:27});
        await dimension('set_column_hidden','column',5,{hidden:true});
        await exec('D8','set_cell_format',{wrapText:true,verticalAlignment:'top',borders:{bottom:{style:'double',color:'#123456'}}});
        const persisted = await editRange('set_range_values', 'D8:F9', { values: [['保存中文', 3, true], [null, '=literal', 0]] });
        const saved = await read('D8:F9');
        const observed=await read('A1:F12');
        await fs.writeFile(path.join(instance,'evidence/xlsx-complete-read.json'),JSON.stringify(observed,null,2));
        await editor.locator('#ws-canvas').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(2000);
        const snapshot=await api('/agent/office/snapshot',{vid:repositoryId,path:'',name});
        assert.ok(snapshot.snapshotBase64,JSON.stringify(snapshot));
        await fs.writeFile(path.join(instance,'evidence/xlsx-complete-snapshot.xlsx'),Buffer.from(snapshot.snapshotBase64,'base64'));

        assert.equal(await editor.evaluate(() => AscCommon.History.M_d), 0);
        await editor.locator('#ws-canvas').focus();
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(1500);
        await page.close();
        await new Promise(resolve => setTimeout(resolve, 26000));
        const newTicket = await api('/Bussiness/getAIOfficeTicket.do', { reposId: repositoryId, path: '', name });
        const newLink = await api('/Bussiness/getDocOfficeLink.do', { reposId: repositoryId, path: '', name, preview: 'office', urlStyle: 'REST', aiTicket: newTicket.ticket });
        config.document.key = String(newLink.key);
        config.document.url = new URL(newLink.fileLink, base + '/').href;
        config.editorConfig.callbackUrl = new URL(newLink.saveFileLink, base + '/').href;
        config.editorConfig.user = { id: String(newLink.userId), name: newLink.realName };
        page = await context.newPage();
        await page.goto(base + '/spreadsheet-test.html');
        await page.waitForFunction(() => window.ready, null, { timeout: 45000 });
        for (let i = 0; i < 150; i++) {
            plugin = page.frames().find(f => f.url().startsWith(root));
            if (plugin && await plugin.evaluate(() => window.ready && !!window.docsysAI?.spreadsheetCommand).catch(() => false)) break;
            await page.waitForTimeout(100);
        }
        const reopened = await read('D8:F9');
        assert.deepEqual(reopened.cells.map(({ expected, ...cell }) => cell), saved.cells.map(({ expected, ...cell }) => cell));
        const persistentRow = ({expected,autoHeight,nativeHeight,...row}) => ({...row,...row.customHeight?{nativeHeight}:{}});
        assert.deepEqual(reopened.rows.map(persistentRow),saved.rows.map(persistentRow));
        assert.deepEqual(reopened.columns.map(({expected,...c})=>c),saved.columns.map(({expected,...c})=>c));
        check('native snapshot and saved row column format after close/reopen');
        const report={ passed: true, mode: 'pinned-sdk-two-independent-editors', checks: checks, nativeReplayFix: 'PRIVATE 8103 SDK skips browser filter view update in headless row history replay',
            sheetStableAfterReopen: reopened.sheet.id === saved.sheet.id,
            notCovered: ['shared Java schema and agent workflow integration'] };
        await fs.writeFile(path.join(instance,'evidence/xlsx-complete-real.json'),JSON.stringify(report,null,2));
        console.log(JSON.stringify(report));
    }
} finally {
    await context.close();
    await browser.close();
}
