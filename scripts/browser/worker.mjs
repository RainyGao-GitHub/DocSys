import readline from 'node:readline';
import { chromium } from 'playwright-core';

const LIMIT = 20000;
const TIMEOUT = 15000;
let browser;
let context;
let page;
let closing = false;

async function close() {
  if (closing) return;
  closing = true;
  const deadline = setTimeout(() => process.exit(1), 4000);
  try {
    if (context) await context.close();
    if (browser) await browser.close();
  } finally {
    clearTimeout(deadline);
    process.exit(0);
  }
}

function validate(message) {
  const fields = {
    open: ['url'], read: [], screenshot: [], close: [],
    click: ['role', 'name', 'label', 'selector'],
    fill: ['role', 'name', 'label', 'selector', 'value']
  };
  if (!Number.isSafeInteger(message.id) || !Object.hasOwn(fields, message.action)) {
    throw new Error('INVALID_ARGUMENTS');
  }
  if (!message.params || Array.isArray(message.params) || typeof message.params !== 'object') {
    throw new Error('INVALID_ARGUMENTS');
  }
  for (const key of Object.keys(message)) {
    if (!['id', 'action', 'params'].includes(key)) throw new Error('INVALID_ARGUMENTS');
  }
  for (const [key, value] of Object.entries(message.params)) {
    if (!fields[message.action].includes(key) || typeof value !== 'string' || value.length > 16000) {
      throw new Error('INVALID_ARGUMENTS');
    }
  }
  if (message.action === 'open') {
    const url = new URL(message.params.url);
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) {
      throw new Error('URL_NOT_ALLOWED');
    }
  }
  if (['click', 'fill'].includes(message.action)) {
    const p = message.params;
    if ([!!p.role, !!p.label, !!p.selector].filter(Boolean).length !== 1
        || (p.role && !p.name) || (!p.role && p.name !== undefined)
        || (message.action === 'fill' && p.value === undefined)) {
      throw new Error('INVALID_ARGUMENTS');
    }
    if (p.selector && p.selector.includes('>>')) throw new Error('INVALID_ARGUMENTS');
  }
}

function locator(p) {
  if (p.role) return page.getByRole(p.role, { name: p.name, exact: true });
  if (p.label) return page.getByLabel(p.label, { exact: true });
  return page.locator('css=' + p.selector);
}

async function execute(message) {
  validate(message);
  const p = message.params;
  if (message.action === 'close') return { closed: true };
  if (message.action === 'open') {
    if (!browser) {
      browser = await chromium.launch({ headless: true, chromiumSandbox: true, timeout: TIMEOUT });
      context = await browser.newContext({
        viewport: { width: 1280, height: 800 }, acceptDownloads: false, serviceWorkers: 'block'
      });
      context.setDefaultTimeout(TIMEOUT);
      context.setDefaultNavigationTimeout(TIMEOUT);
      await context.route('**/*', route => {
        const protocol = new URL(route.request().url()).protocol;
        return ['http:', 'https:'].includes(protocol) ? route.continue() : route.abort();
      });
      page = await context.newPage();
      context.on('page', popup => { if (popup !== page) popup.close().catch(() => {}); });
      page.on('dialog', dialog => dialog.dismiss().catch(() => {}));
    }
    const response = await page.goto(p.url, { waitUntil: 'domcontentloaded' });
    if (response && response.status() >= 400) throw new Error('HTTP_ERROR');
    return { url: page.url(), title: await page.title(), browserVersion: browser.version() };
  }
  if (!page || page.isClosed()) throw new Error('BROWSER_NOT_OPEN');
  if (message.action === 'read') {
    const text = await page.locator('body').innerText();
    const elements = await page.locator('body').ariaSnapshot();
    return {
      url: page.url(), title: await page.title(), text: text.slice(0, LIMIT),
      elements: elements.slice(0, LIMIT), truncated: text.length > LIMIT || elements.length > LIMIT,
      untrustedContent: true
    };
  }
  if (message.action === 'screenshot') {
    const png = await page.screenshot({ type: 'png', fullPage: false, timeout: TIMEOUT });
    if (png.length > 10 * 1024 * 1024) throw new Error('SCREENSHOT_TOO_LARGE');
    return { png: png.toString('base64'), url: page.url(), width: 1280, height: 800 };
  }
  const target = locator(p);
  const href = await target.getAttribute('href');
  if (href && !['http:', 'https:'].includes(new URL(href, page.url()).protocol)) {
    throw new Error('URL_NOT_ALLOWED');
  }
  if (message.action === 'click') await target.click();
  else await target.fill(p.value);
  return { action: message.action, url: page.url(), title: await page.title() };
}

function reply(value) {
  if (!closing) process.stdout.write(JSON.stringify(value) + '\n');
}

const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
let queue = Promise.resolve();
input.on('line', line => {
  queue = queue.then(async () => {
    let message;
    try {
      if (Buffer.byteLength(line, 'utf8') > 65536) throw new Error('INVALID_ARGUMENTS');
      message = JSON.parse(line);
      const data = await execute(message);
      reply({ id: message.id, success: true, data });
      if (message.action === 'close') await close();
    } catch (error) {
      const known = ['INVALID_ARGUMENTS', 'URL_NOT_ALLOWED', 'HTTP_ERROR', 'BROWSER_NOT_OPEN', 'SCREENSHOT_TOO_LARGE'];
      const code = known.includes(error.message) ? error.message
        : error.name === 'TimeoutError' ? 'ACTION_TIMEOUT' : 'BROWSER_ACTION_FAILED';
      // Do not echo URLs, form values, page text or raw Playwright errors to logs.
      reply({ id: message?.id ?? 0, success: false, code });
    }
  });
});
input.on('close', close);
process.on('SIGTERM', close);
process.on('SIGINT', close);
