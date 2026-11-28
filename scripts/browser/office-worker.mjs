import { createHash, randomUUID } from 'node:crypto';
import readline from 'node:readline';
import { chromium } from 'playwright-core';

const editorInstance = randomUUID();
const GUID = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const TIMEOUT = 45000;
let browser, context, page, plugin, base, documentType;
let closing = false;
let readOnly = false;

function localBase(value) {
  const url = new URL(value);
  if (!['http:', 'https:'].includes(url.protocol) || !['127.0.0.1', '[::1]', 'localhost'].includes(url.hostname)
      || url.username || url.password || url.search || url.hash || !/^\/[A-Za-z0-9_/-]*$/.test(url.pathname)) {
    throw new Error('URL_NOT_ALLOWED');
  }
  return url.href.replace(/\/$/, '');
}

async function close() {
  if (closing) return;
  closing = true;
  const deadline = setTimeout(() => process.exit(1), 7000);
  try {
    if (!readOnly && page && !page.isClosed()) {
      const editor = page.frames().find(frame => /\/(documenteditor|spreadsheeteditor|presentationeditor)\/main\/index.html/.test(frame.url()));
      if (editor) {
        await editor.locator(documentType === 'cell' ? '#ws-canvas' : '#area_id').focus({ timeout: 1000 });
        await page.keyboard.press('ControlOrMeta+s');
        await page.waitForTimeout(300);
      }
    }
  } catch { /* Closing the last participant still triggers the normal save protocol. */ }
  try {
    if (context) await context.close();
    if (browser) await browser.close();
  } finally {
    clearTimeout(deadline);
    process.exit(0);
  }
}

async function execute(message) {
  if (!Number.isSafeInteger(message.id) || !['open', 'read', 'exec', 'screenshot', 'flush', 'close'].includes(message.action)
      || !message.params || Array.isArray(message.params) || typeof message.params !== 'object'
      || Object.keys(message).some(key => !['id', 'action', 'params'].includes(key))) throw new Error('INVALID_ARGUMENTS');
  const p = message.params;
  if (message.action === 'close') return { closed: true, persistence: 'save-on-leave' };
  if (message.action === 'open') {
    if (browser) throw new Error('ALREADY_OPEN');
    if (Object.keys(p).some(key => !['baseUrl', 'reposId', 'path', 'name', 'ticket', 'viewLink'].includes(key))
        || !Number.isInteger(p.reposId) || (typeof p.ticket === 'string') === Boolean(p.viewLink) || typeof p.path !== 'string'
        || typeof p.name !== 'string' || !/\.(docx|xlsx|pptx)$/i.test(p.name) || /[\\/]/.test(p.name)) throw new Error('INVALID_ARGUMENTS');
    const fileType = p.name.slice(p.name.lastIndexOf('.') + 1).toLowerCase();
    documentType = { docx: 'word', xlsx: 'cell', pptx: 'slide' }[fileType];
    base = localBase(p.baseUrl);
    browser = await chromium.launch({ headless: true, chromiumSandbox: true, timeout: 15000 });
    context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, acceptDownloads: false, serviceWorkers: 'block' });
    context.setDefaultTimeout(TIMEOUT);
    await context.route('**/*', route => {
      const url = new URL(route.request().url());
      return url.origin === new URL(base).origin && url.pathname.startsWith(new URL(base).pathname + '/')
        ? route.continue() : route.abort();
    });
    readOnly = Boolean(p.viewLink);
    let link = p.viewLink;
    if (readOnly) {
      if (link.editEn !== 0) throw new Error('OPEN_PERMISSION_DENIED');
    } else {
      const response = await context.request.post(base + '/Bussiness/getDocOfficeLink.do', {
        headers: { 'X-Requested-With': 'XMLHttpRequest' },
        form: { reposId: p.reposId, path: p.path, name: p.name, preview: 'office', urlStyle: 'REST', aiTicket: p.ticket }
      });
      const body = await response.json();
      if (!response.ok() || body.status !== 'ok') throw new Error('OPEN_PERMISSION_DENIED');
      link = body.data;
      if (!String(link.userId).startsWith('ai:')) throw new Error('AI_IDENTITY_REQUIRED');
    }
    const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
    const documentUrl = new URL(link.fileLink, base + '/');
    const callback = readOnly ? null : new URL(link.saveFileLink, base + '/');
    if ([documentUrl, ...(callback ? [callback] : [])].some(url => url.origin !== new URL(base).origin
        || !url.pathname.startsWith(new URL(base).pathname + '/'))) throw new Error('URL_NOT_ALLOWED');
    const config = {
      documentType, type: 'desktop', width: '100%', height: '100%',
      document: { fileType, title: p.name, key: String(link.key), url: documentUrl.href, permissions: { edit: !readOnly, download: link.downloadEn === 1 } },
      editorConfig: { mode: readOnly ? 'view' : 'edit', lang: 'zh-CN', ...(callback ? { callbackUrl: callback.href } : {}),
        user: { id: String(link.userId), name: link.realName }, coEditing: { mode: 'fast', change: false },
        plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [GUID] },
        customization: { autosave: !readOnly, compactHeader: true } }
    };
    page = await context.newPage();
    context.on('page', popup => { if (popup !== page) popup.close().catch(() => {}); });
    page.on('dialog', dialog => dialog.dismiss().catch(() => {}));
    const editorUrl = base + '/agent-office-editor.html';
    await page.route(editorUrl, route => route.fulfill({ contentType: 'text/html', body:
      '<!doctype html><html><head><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div>'
      + '<script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config='
      + JSON.stringify(config).replaceAll('<', '\\u003c')
      + ';config.events={onDocumentReady:function(){window.officeReady=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(editorUrl);
    await page.waitForFunction(() => window.officeReady === true, undefined, { timeout: TIMEOUT });
    const deadline = Date.now() + TIMEOUT;
    while (Date.now() < deadline) {
      plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
      if (plugin && await plugin.evaluate(() => window.docsysAI?.ready).catch(() => false)) {
        return { opened: true, participant: link.realName, participantId: String(link.userId), persistence: 'live-session' };
      }
      await page.waitForTimeout(100);
    }
    throw new Error('PLUGIN_NOT_READY');
  }
  if (!plugin || !page || page.isClosed()) throw new Error('OFFICE_NOT_OPEN');
  if (message.action === 'flush') {
    if (Object.keys(p).length) throw new Error('INVALID_ARGUMENTS');
    const editor = page.frames().find(frame => /\/(documenteditor|spreadsheeteditor|presentationeditor)\/main\/index.html/.test(frame.url()));
    if (!editor) throw new Error('OFFICE_NOT_OPEN');
    return editor.evaluate(type => new Promise((resolve, reject) => {
      const api = type === 'cell' ? window.Asc.editor : window.editor, transport = api.pl.lm;
      // P8 means saves are enabled/idle, not that the repository file has been generated.
      // isDocumentModified reports true while P8 is false. asc_isDocumentCanSave is
      // a toolbar flag and is forced false in fast coediting, even with unsent edits.
      // RTf handles the server's unSaveLock after the final saveChanges chunk.
      const receive = transport.RTf;
      let acknowledged = 0, timer;
      transport.RTf = function (reply) {
        const result = receive.call(this, reply);
        acknowledged++;
        return result;
      };
      function finish(error) {
        clearInterval(timer); clearTimeout(deadline);
        transport.RTf = receive;
        if (error) reject(new Error(error));
        else resolve({ saveAcknowledged: true, persistence: 'collaboration',
          saveStatus: { localModified: false, saveInProgress: false, acknowledgements: acknowledged } });
      }
      const deadline = setTimeout(() => finish('SAVE_TIMEOUT'), 20000);
      function poll() {
        try {
          // Retry the native autosave entry after another participant releases the save lock.
          // true selects autosave semantics, avoiding force-save/participant shutdown.
          api.asc_Save(true);
          const connected = transport.Nfb() === window.AscCommon.y8b.K8a;
          const modified = type === 'cell' ? api.asc_isDocumentModified() : api.isDocumentModified();
          if (connected && api.P8 === true && !modified
              && !window.AscCommon.History.L1() && transport.aBa === null && transport.s_b === null) finish();
        } catch (_) { finish('SAVE_FAILED'); }
      }
      timer = setInterval(poll, 100);
      poll();
    }), documentType);
  }
  if (message.action === 'screenshot') {
    if (documentType === 'slide') {
      if (Object.keys(p).some(key => key !== 'page')
          || (p.page !== undefined && (!Number.isSafeInteger(p.page) || p.page < 1))) throw new Error('INVALID_ARGUMENTS');
      const editor = page.frames().find(frame => frame.url().includes('/presentationeditor/main/index.html'));
      if (!editor) throw new Error('OFFICE_NOT_OPEN');
      const requestedPage = p.page ?? 1;
      const pageCount = await editor.evaluate(() => window.editor.getCountPages());
      if (!Number.isInteger(pageCount) || pageCount < 1) throw new Error('PAGE_NOT_READY');
      if (requestedPage > pageCount) throw new Error('PAGE_OUT_OF_RANGE');
      await editor.evaluate(number => {
        window.editor.zoomFitToPage();
        window.editor.goToPage(number - 1);
      }, requestedPage);
      await editor.waitForFunction(number => {
        const api = window.editor, control = api.Ea;
        return api.getCurrentPage() === number - 1 && control.Ua.jc === number - 1
          && control.zpb === 2 && !control.$Wb;
      }, requestedPage, { timeout: 15000, polling: 100 });
      // fUc waits for pending SDK font loads and repaints the slide before resolving.
      await editor.evaluate(() => new Promise(resolve => window.editor.fUc(() =>
        requestAnimationFrame(() => requestAnimationFrame(resolve)))));
      // The SDK paints one visible thumbnail per timer tick, after the main slide is ready.
      await editor.waitForFunction(() => {
        const thumbnails = window.editor.Ea.VR;
        if (!thumbnails.PZe) return true;
        if (thumbnails.L$ < 0 || thumbnails.K$ < thumbnails.L$ || thumbnails.yzc) return false;
        for (let index = thumbnails.L$; index <= thumbnails.K$; index++) {
          const item = thumbnails.Io[index];
          if (!item || item.bkf || !item.uN || item.uN.image.width !== item.right - item.left
              || item.uN.image.height !== item.bottom - item.top) return false;
        }
        return true;
      }, undefined, { timeout: 15000, polling: 100 });
      const png = await page.screenshot({ type: 'png', fullPage: false, timeout: 15000 });
      if (png.length > 10 * 1024 * 1024) throw new Error('SCREENSHOT_TOO_LARGE');
      return { png: png.toString('base64'), width: 1440, height: 1000, page: requestedPage,
        pageCount, view: 'fit-page' };
    }
    if (documentType !== 'word') {
      if (Object.keys(p).some(key => !['sheet', 'sheetId', 'range'].includes(key))
          || Object.values(p).some(value => typeof value !== 'string' || !value)) throw new Error('INVALID_ARGUMENTS');
      let view = {};
      if (Object.keys(p).length) {
        view = await plugin.evaluate(request => window.docsysAI.command(request),
          { action: 'view', documentType, ...p });
        const editor = page.frames().find(frame => frame.url().includes('/spreadsheeteditor/main/index.html'));
        if (!editor) throw new Error('OFFICE_NOT_OPEN');
        await editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
      }
      const png = await page.screenshot({ type: 'png', fullPage: false, timeout: 15000 });
      if (png.length > 10 * 1024 * 1024) throw new Error('SCREENSHOT_TOO_LARGE');
      return { png: png.toString('base64'), width: 1440, height: 1000, view: 'viewport', ...view };
    }
    if (Object.keys(p).some(key => key !== 'page')
        || (p.page !== undefined && (!Number.isSafeInteger(p.page) || p.page < 1))) throw new Error('INVALID_ARGUMENTS');
    const editor = page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    if (!editor) throw new Error('OFFICE_NOT_OPEN');
    const requestedPage = p.page ?? 1;
    const pageCount = await editor.evaluate(() => window.editor.getCountPages());
    if (!Number.isInteger(pageCount) || pageCount < 1) throw new Error('PAGE_NOT_READY');
    if (requestedPage > pageCount) throw new Error('PAGE_OUT_OF_RANGE');
    await page.setViewportSize({ width: 1440, height: 1600 });
    await editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    await editor.evaluate(number => {
      window.editor.zoomFitToPage();
      window.editor.goToPage(number - 1);
    }, requestedPage);
    // The pinned SDK updates currentPage before its canvas scroll and layout settle.
    await editor.waitForFunction(number => {
      const control = window.editor.Ea;
      const bounds = control.Fd.Io[number - 1].Vw;
      if (bounds.top < 0 || bounds.bottom > control.Cz.ef.height + 1
          || bounds.left < 0 || bounds.right > control.Cz.ef.width + 1) {
        window.editor.goToPage(number - 1);
        return false;
      }
      return bounds.right > bounds.left && bounds.bottom > bounds.top
        && window.editor.getCurrentPage() === number - 1 && !control.$Wb;
    }, requestedPage, { timeout: 15000, polling: 100 });
    await editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    const png = await page.screenshot({ type: 'png', fullPage: false, timeout: 15000 });
    if (png.length > 10 * 1024 * 1024) throw new Error('SCREENSHOT_TOO_LARGE');
    return { png: png.toString('base64'), width: 1440, height: 1600, page: requestedPage,
      pageCount, view: 'fit-page' };
  }
  const allowed = message.action === 'read' ? (documentType === 'cell' ? ['sheet', 'sheetId', 'range', 'formatMode', 'find'] : documentType === 'slide' ? ['slide'] : ['find', 'bodyRange'])
    : ['ops', 'targets'];
  if (Object.keys(p).some(key => !allowed.includes(key))
      || (message.action === 'exec' && (!Array.isArray(p.ops) || p.ops.length < 1 || p.ops.length > 50))) throw new Error('INVALID_ARGUMENTS');
  if (message.action === 'read' && (documentType === 'slide'
      ? p.slide !== undefined && (!Number.isSafeInteger(p.slide) || p.slide < 0)
      : Object.entries(p).some(([field, value]) => field === 'find' ? !value || typeof value.text !== 'string' : typeof value !== 'string'))) throw new Error('INVALID_ARGUMENTS');
  if (p.targets !== undefined && (!Array.isArray(p.targets) || p.targets.length < 1 || p.targets.length > 8
      || p.targets.some(anchor => !anchor || typeof anchor !== 'object' || Array.isArray(anchor)))) throw new Error('INVALID_ARGUMENTS');
  const imageKeys = {};
  {
    const sources = await plugin.evaluate(documentType => window.docsysAI.command({ action: 'image_sources', documentType }), documentType);
    for (const op of p.ops || []) if (op.dataUrl) sources.images.push({ source: op.dataUrl, url: op.dataUrl });
    for (const item of sources.images) {
      if (imageKeys[item.source]) continue;
      let bytes, mime;
      if (/^data:image\/(png|jpeg);base64,/.test(item.url)) {
        mime = item.url.slice(5, item.url.indexOf(';'));
        bytes = Buffer.from(item.url.slice(item.url.indexOf(',') + 1), 'base64');
      } else {
        const url = new URL(item.url, base + '/');
        if (url.origin !== new URL(base).origin || !url.pathname.startsWith(new URL(base).pathname + '/')) throw new Error('IMAGE_SOURCE_UNAVAILABLE');
        const response = await context.request.get(url.href);
        if (!response.ok()) throw new Error('IMAGE_SOURCE_UNAVAILABLE');
        bytes = await response.body();
        mime = bytes[0] === 137 ? 'image/png' : 'image/jpeg';
      }
      imageKeys[item.source] = { hash: createHash('sha256').update(bytes).digest('hex'), dataUrl: 'data:' + mime + ';base64,' + bytes.toString('base64') };
    }
  }
  if (documentType === 'slide' && Object.keys(imageKeys).length) {
    const sizes = await plugin.evaluate(images => Promise.all(images.map(url => new Promise(resolve => {
      const img = new Image();
      img.onload = () => resolve([img.naturalWidth, img.naturalHeight]);
      img.onerror = () => resolve(null);
      img.src = url;
    }))), Object.values(imageKeys).map(image => image.dataUrl));
    Object.values(imageKeys).forEach((image, index) => { image.pixels = sizes[index]; });
  }
  return plugin.evaluate(request => Promise.race([
    window.docsysAI.command(request),
    new Promise((_, reject) => setTimeout(() => reject(new Error('COMMAND_TIMEOUT')), 25000))
  ]), { action: message.action, documentType, imageKeys, editorInstance, ...p });
}

const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
let queue = Promise.resolve();
input.on('line', line => {
  queue = queue.then(async () => {
    if (closing) return;
    let message;
    try {
      if (Buffer.byteLength(line, 'utf8') > 8 * 1024 * 1024) throw new Error('INVALID_ARGUMENTS');
      message = JSON.parse(line);
      const data = await execute(message);
      process.stdout.write(JSON.stringify({ id: message.id, success: true, data }) + '\n');
      if (message.action === 'close') await close();
    } catch (error) {
      const known = ['INVALID_ARGUMENTS', 'URL_NOT_ALLOWED', 'ALREADY_OPEN', 'OPEN_PERMISSION_DENIED', 'AI_IDENTITY_REQUIRED',
        'SHEET_NOT_FOUND', 'INVALID_RANGE', 'INVALID_SLIDE', 'SLIDE_NOT_FOUND', 'TARGET_NOT_ON_SLIDE', 'UNSUPPORTED_CONTENT', 'UNSUPPORTED_CELL',
        'INVALID_SCOPE', 'SCOPE_VIOLATION', 'SCOPE_TARGET_EXPIRED', 'SCOPE_UNSUPPORTED_TARGET',
        'IMAGE_SOURCE_UNAVAILABLE', 'UNSUPPORTED_CELL_FORMAT', 'PLUGIN_NOT_READY', 'EDITOR_NOT_READY', 'OFFICE_NOT_OPEN', 'SCREENSHOT_TOO_LARGE', 'PAGE_NOT_READY', 'PAGE_OUT_OF_RANGE', 'CONFLICT_OR_BUSY', 'COMMAND_TIMEOUT', 'COMMAND_NO_RESULT', 'SAVE_TIMEOUT', 'SAVE_FAILED'];
      const [reported, guidance] = String(error.message || '').split('Error: ').pop().split('\n');
      const code = known.includes(reported) ? reported : error.name === 'TimeoutError' ? 'ACTION_TIMEOUT' : 'OFFICE_ACTION_FAILED';
      process.stdout.write(JSON.stringify({ id: message?.id ?? 0, success: false, code,
        ...(code === 'EDITOR_NOT_READY' ? { message: guidance } : {}) }) + '\n');
    }
  });
});
input.on('close', close);
process.on('SIGTERM', close);
process.on('SIGINT', close);
