import {spawn} from 'node:child_process';
import {mkdtemp, rm} from 'node:fs/promises';
import {existsSync} from 'node:fs';
import {tmpdir, homedir} from 'node:os';
import {join} from 'node:path';
import {pathToFileURL} from 'node:url';

// Small CDP client: the renderer needs no npm packages or browser extension.
class DevTools {
  constructor(socket) {
    this.socket = socket;
    this.sequence = 0;
    this.pending = new Map();
    socket.addEventListener('message', ({data}) => {
      const message = JSON.parse(data);
      if (!message.id) return;
      const request = this.pending.get(message.id);
      if (!request) return;
      clearTimeout(request.timeout);
      this.pending.delete(message.id);
      if (message.error) request.reject(new Error(JSON.stringify(message.error)));
      else request.resolve(message.result);
    });
    socket.addEventListener('close', () => {
      for (const request of this.pending.values()) {
        clearTimeout(request.timeout);
        request.reject(new Error('Chromium closed its DevTools connection'));
      }
      this.pending.clear();
    });
  }

  send(method, params = {}, sessionId) {
    const id = ++this.sequence;
    return new Promise((resolve, reject) => {
      const timeout = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`DevTools timeout: ${method}`));
      }, 30_000);
      this.pending.set(id, {resolve, reject, timeout});
      this.socket.send(JSON.stringify({id, method, params, ...(sessionId ? {sessionId} : {})}));
    });
  }
}

function chromePath() {
  const candidates = [
    process.env.PROMO_CHROME,
    join(homedir(), 'Library/Caches/ms-playwright/chromium_headless_shell-1234/chrome-headless-shell-mac-arm64/chrome-headless-shell'),
    '/Applications/Google Chrome Dev.app/Contents/MacOS/Google Chrome Dev',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/usr/bin/chromium', '/usr/bin/chromium-browser', '/usr/bin/google-chrome',
  ];
  const path = candidates.find(candidate => candidate && existsSync(candidate));
  if (!path) throw new Error('Chromium not found. Set PROMO_CHROME to a Chrome/Chromium executable.');
  return path;
}

export async function launchBrowser() {
  const profile = await mkdtemp(join(tmpdir(), 'dsh-promo-chrome-'));
  const child = spawn(chromePath(), [
    '--headless', '--no-sandbox', '--disable-gpu', '--hide-scrollbars',
    '--no-first-run', '--no-default-browser-check', '--disable-extensions',
    '--disable-background-networking', '--disable-component-update', '--disable-sync',
    '--disable-renderer-backgrounding', '--disable-background-timer-throttling',
    '--allow-file-access-from-files', '--force-device-scale-factor=1',
    '--remote-debugging-address=127.0.0.1', '--remote-debugging-port=0',
    `--user-data-dir=${profile}`, 'about:blank',
  ], {stdio: ['ignore', 'ignore', 'pipe']});
  let stderr = '';
  let endpoint;
  try {
    endpoint = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`Chromium did not start: ${stderr.slice(-1800)}`)), 20_000);
      child.on('error', error => { clearTimeout(timer); reject(error); });
      child.on('exit', code => { clearTimeout(timer); reject(new Error(`Chromium exited (${code}): ${stderr.slice(-1800)}`)); });
      child.stderr.on('data', data => {
        stderr = (stderr + data.toString()).slice(-10_000);
        const match = stderr.match(/DevTools listening on (ws:\/\/[^\s]+)/);
        if (match) { clearTimeout(timer); resolve(match[1]); }
      });
    });
    const socket = new WebSocket(endpoint);
    await new Promise((resolve, reject) => {
      socket.addEventListener('open', resolve, {once: true});
      socket.addEventListener('error', reject, {once: true});
    });
    const client = new DevTools(socket);
    return {
      client,
      async close() {
        socket.close();
        child.kill('SIGTERM');
        await new Promise(resolve => child.exitCode !== null ? resolve() : child.once('exit', resolve));
        await rm(profile, {recursive: true, force: true});
      },
    };
  } catch (error) {
    child.kill('SIGTERM');
    await rm(profile, {recursive: true, force: true});
    throw error;
  }
}

export async function createPage(browser, htmlPath, width = 1440, height = 1080, parameters = {}) {
  const client = browser.client;
  const {targetId} = await client.send('Target.createTarget', {url: 'about:blank'});
  const {sessionId} = await client.send('Target.attachToTarget', {targetId, flatten: true});
  const send = (method, params) => client.send(method, params, sessionId);
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Emulation.setDeviceMetricsOverride', {width, height, deviceScaleFactor: 1, mobile: false});
  const errors = [];
  const url = pathToFileURL(htmlPath);
  url.searchParams.set('render', '1');
  for (const [key, value] of Object.entries(parameters)) url.searchParams.set(key, String(value));
  if (parameters.playback === '1') url.searchParams.delete('render');
  await send('Page.navigate', {url: url.href});
  const evaluate = async expression => {
    const result = await send('Runtime.evaluate', {expression, awaitPromise: true, returnByValue: true});
    if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
    return result.result.value;
  };
  const deadline = Date.now() + 15_000;
  while (!await evaluate('typeof window.renderAt === "function" && document.readyState === "complete"')) {
    if (Date.now() > deadline) throw new Error('HTML timeline did not load');
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  await evaluate('document.fonts.ready.then(() => true)');
  const fontsLoaded = await evaluate('document.fonts.check(\'16px "Promo Roboto"\') && document.fonts.check(\'16px "Promo Noto SC"\')');
  if (!fontsLoaded) throw new Error('Native UI fonts failed to load');
  await evaluate('Promise.all(Array.from(document.images, image => image.complete ? Promise.resolve() : new Promise((resolve,reject) => { image.onload=resolve; image.onerror=reject; }))).then(() => true)');
  return {
    evaluate, errors,
    async frame(frame, format = 'jpeg', quality = 96) {
      await evaluate(`window.renderAt(${frame}/60)`);
      const {data} = await send('Page.captureScreenshot', {
        format, ...(format === 'jpeg' ? {quality} : {}),
        captureBeyondViewport: false, fromSurface: true,
        ...(format === 'png' ? {optimizeForSpeed: true} : {}),
      });
      return Buffer.from(data, 'base64');
    },
    async close() { await client.send('Target.closeTarget', {targetId}); },
  };
}
