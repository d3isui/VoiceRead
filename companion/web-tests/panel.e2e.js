'use strict';
/*
 * Drives the companion's control page in a real browser, against a companion that is already
 * running, and checks that what the page says and does is true of the servers behind it.
 *
 *   VR_PANEL=http://127.0.0.1:8764 VR_FOLDER=/path/to/companion/folder node panel.e2e.js
 *
 * Optional: CHROME, VR_SHOTS (folder for screenshots), VR_REAL=1 when the servers are the real
 * ones (each restart then loads a model, so fewer restarts are made and waits are longer),
 * VR_NO_ELEVATE=1 when nothing here can ask for an administrator password (the page must then
 * show the command to type).
 */
const fs = require('fs');
const path = require('path');
const http = require('http');
const puppeteer = require('puppeteer-core');

const PANEL = (process.env.VR_PANEL || 'http://127.0.0.1:8764').replace(/\/$/, '');
const FOLDER = process.env.VR_FOLDER || '';
const REAL = process.env.VR_REAL === '1';
const SHOTS = process.env.VR_SHOTS || '';
const SLOW = REAL ? 600000 : 30000;

function findChrome() {
  const candidates = [process.env.CHROME, '/usr/bin/google-chrome', '/usr/bin/google-chrome-stable', '/usr/bin/chromium', '/usr/bin/chromium-browser',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe', 'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].filter(Boolean);
  const found = candidates.find((p) => fs.existsSync(p));
  if (!found) throw new Error('No Chrome found. Set CHROME to its path.');
  return found;
}

let passed = 0;
function ok(what) { passed++; console.log('ok   ' + what); }
function fail(what) { console.error('FAIL ' + what); process.exit(1); }
function check(cond, what) { if (cond) ok(what); else fail(what); }

/** A plain request, as a program (not a browser) would make it. */
function request(url, options = {}) {
  return new Promise((resolve) => {
    const req = http.request(url, { method: options.method || 'GET', headers: options.headers || {}, timeout: 5000 }, (res) => {
      let body = '';
      res.on('data', (c) => { body += c; });
      res.on('end', () => resolve({ status: res.statusCode, body, headers: res.headers }));
    });
    req.on('error', () => resolve({ status: 0, body: '', headers: {} }));
    req.on('timeout', () => { req.destroy(); });
    if (options.body) req.write(options.body);
    req.end();
  });
}
const settingsFile = () => fs.readFileSync(path.join(FOLDER, 'settings.txt'), 'utf8');
const liveSetting = (name) => {
  const line = settingsFile().split(/\r?\n/).find((l) => l.trim().startsWith(name + '='));
  return line ? line.trim().slice(name.length + 1) : null;
};

(async () => {
  if (!FOLDER) fail('set VR_FOLDER to the companion folder');
  const browser = await puppeteer.launch({ executablePath: findChrome(), headless: 'new',
    args: ['--no-sandbox', '--disable-gpu', '--disable-component-update', '--disable-background-networking', '--no-first-run'] });
  const page = await browser.newPage();
  await page.setViewport({ width: 1000, height: 860 });
  page.setDefaultTimeout(SLOW);
  const problems = [];
  page.on('pageerror', (e) => problems.push('script error: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error' && !/Failed to load resource|ERR_CONNECTION_REFUSED|net::ERR/.test(m.text())) problems.push('console: ' + m.text()); });
  page.on('dialog', (d) => d.accept());

  const text = (sel) => page.$eval(sel, (el) => el.textContent.trim());
  const status = () => text('#status');
  const waitStatus = (word) => page.waitForFunction((w) => { const el = document.querySelector('#status'); return el && el.textContent.trim() === w; }, {}, word);
  const clickButton = (label) => page.evaluate((label) => {
    const b = Array.from(document.querySelectorAll('button')).find((x) => x.textContent.trim() === label && !x.disabled);
    if (!b) throw new Error('no button "' + label + '"');
    b.click();
  }, label);
  const flip = (label) => page.evaluate((label) => {
    const b = document.querySelector('button[role="switch"][aria-label="' + label + '"]');
    if (!b || b.disabled) throw new Error('no switch "' + label + '"');
    b.click();
  }, label);
  const isOn = (label) => page.$eval('button[role="switch"][aria-label="' + label + '"]', (b) => b.getAttribute('aria-checked') === 'true');
  const shot = async (name) => { if (SHOTS) { fs.mkdirSync(SHOTS, { recursive: true }); await page.screenshot({ path: path.join(SHOTS, name + '.png'), fullPage: true }); } };
  const state = async () => JSON.parse((await request(PANEL + '/api/state')).body);
  const speech = async (code) => (await request('http://127.0.0.1:' + (await state()).port + '/v1/models', code ? { headers: { Authorization: 'Bearer ' + code } } : {})).status;

  // ---- the page, and who may have it
  const response = await page.goto(PANEL + '/', { waitUntil: 'networkidle0' });
  check(response.status() === 200, 'the control page loads on this computer');
  const csp = response.headers()['content-security-policy'] || '';
  check(csp.includes("default-src 'none'") && csp.includes("script-src 'self'") && !csp.includes('unsafe'), 'it comes with a strict content security policy');
  check((await request(PANEL + '/api/state', { headers: { Origin: 'https://example.org' } })).status === 403 &&
    (await request(PANEL + '/api/state', { headers: { Host: 'example.org:' + new URL(PANEL).port } })).status === 403 &&
    (await request(PANEL + '/api/stop', { method: 'POST' })).status === 403 &&
    (await request(PANEL + '/api/stop', { method: 'POST', headers: { 'X-VoiceRead-Panel': '1', 'Sec-Fetch-Site': 'cross-site' } })).status === 403,
  'a page from another site, or one reaching this computer under another name, is refused');
  const first = await state();
  if (first.lanIp && first.lanIp !== '127.0.0.1') {
    check((await request('http://' + first.lanIp + ':' + new URL(PANEL).port + '/api/state')).status === 0, 'other devices cannot reach the control page at all');
  }

  // ---- downloads, if it is still fetching, then running
  if ((await status()) === 'Downloading…') {
    await page.waitForSelector('.download progress');
    const shown = await page.$$eval('.download', (els) => els.map((e) => e.textContent));
    check(shown.length > 0 && shown.some((t) => /MB of|GB of|done|waiting/.test(t)), 'while the models download, each file shows how far it is (' + shown.length + ' files)');
    await shot('panel-1-downloading');
  }
  await waitStatus('Running');
  const before = await state();
  const code = fs.readFileSync(path.join(FOLDER, 'pairing-code.txt'), 'utf8').trim();
  check((await text('#address')) === (before.lanIp || "this computer's address") + ':' + before.port && (await text('#code')) === code && code.length === 10,
    'running: it shows the address and the pairing code that is really in force');
  check((await speech(code)) === 200 && (await speech('')) === 401, 'and the speech server behind it wants exactly that code');
  await shot('panel-2-running');

  // ---- the pairing switch, through the page
  check(await isOn('Ask for a pairing code'), 'the pairing switch starts on');
  await flip('Ask for a pairing code');
  await page.waitForSelector('#pending');
  check(liveSetting('VOICEREAD_PAIRING') === '0' && (await speech('')) === 401, 'switching it off is written to settings.txt and changes nothing until a restart');
  await shot('panel-3-pending');
  await clickButton('Restart now');
  await page.waitForFunction(() => { const el = document.querySelector('#status'); return el && el.textContent.trim() !== 'Running'; });
  await waitStatus('Running');
  check((await text('#code')).startsWith('Off') && !(await page.$('#pending')) && (await speech('')) === 200, 'after the restart the page says the code is off, and the speech server asks for none');
  check((await request('http://127.0.0.1:' + before.port + '/v1/models', { headers: { Origin: 'https://example.org' } })).status === 403, 'with the code off, another site is still refused by the speech server');

  await flip('Ask for a pairing code');
  await page.waitForSelector('#pending');
  await clickButton('Restart now');
  await page.waitForFunction(() => { const el = document.querySelector('#status'); return el && el.textContent.trim() !== 'Running'; });
  await waitStatus('Running');
  check((await text('#code')) === code && (await speech('')) === 401 && (await speech(code)) === 200, 'switched back on, the same code is in force again');

  if (!REAL) {
    // ---- a new code
    await clickButton('Make a new code');
    await page.waitForFunction((old) => { const el = document.querySelector('#code'); const st = document.querySelector('#status'); return el && st && st.textContent.trim() === 'Running' && el.textContent.trim() !== old; }, {}, code);
    const fresh = await text('#code');
    check(fresh.length === 10 && fresh !== code && (await speech(code)) === 401 && (await speech(fresh)) === 200, 'a new code replaces the old one, which stops working');

    // ---- another port
    const newPort = String(before.port + 20);
    await page.$eval('input[aria-label="Port"]', (el) => { el.focus(); el.value = ''; });
    await page.type('input[aria-label="Port"]', newPort);
    await page.keyboard.press('Enter');
    await page.waitForSelector('#pending');
    await clickButton('Restart now');
    await page.waitForFunction((p) => { const a = document.querySelector('#address'); return a && a.textContent.trim().endsWith(':' + p); }, {}, newPort);
    check((await request('http://127.0.0.1:' + newPort + '/health')).status === 200 && (await request('http://127.0.0.1:' + before.port + '/health')).status === 0,
      'a new port is used after a restart, and the old one is let go');
  }

  // ---- stop and start
  await clickButton('Stop');
  await waitStatus('Stopped');
  const stoppedPort = (await state()).port;
  check((await request('http://127.0.0.1:' + stoppedPort + '/health')).status === 0 && !(await page.$('#code')), 'Stop really stops the speech server, and the page stops showing a code');
  await clickButton('Start');
  await waitStatus('Running');
  check((await request('http://127.0.0.1:' + stoppedPort + '/health')).status === 200, 'Start brings it back');

  // ---- logs
  await clickButton('Companion');
  await page.waitForFunction(() => { const el = document.querySelector('#log-text'); return el && /Control page, on this computer only/.test(el.textContent); });
  await clickButton('Speech server');
  await page.waitForFunction(() => { const el = document.querySelector('#log-text'); return el && el.textContent.length > 40 && !/Control page, on this computer only/.test(el.textContent); });
  ok('the logs of the companion and of the speech server can be read on the page');

  // ---- start at boot
  check(!(await isOn('Start when this PC boots')), 'start-at-boot begins switched off');
  if (process.env.VR_NO_ELEVATE === '1') {
    await flip('Start when this PC boots');
    await page.waitForSelector('#startup-command');
    const command = await text('#startup-command');
    check(command.includes('--install-startup') && command.includes('voiceread-companion') && !(await isOn('Start when this PC boots')),
      'where nothing can ask for an administrator password, the page shows the command to type instead: ' + command);
  }
  await shot('panel-4-end');

  // ---- keyboard: the page does not take the focus away while it refreshes
  await page.focus('#restart');
  await new Promise((r) => setTimeout(r, 2500));
  check(await page.evaluate(() => document.activeElement && document.activeElement.id === 'restart'), 'a control that has the keyboard keeps it while the page refreshes');

  check(problems.length === 0, 'no script errors' + (problems.length ? ': ' + problems.join('; ') : ''));

  // ---- quit
  if (process.env.VR_KEEP !== '1') {
    await clickButton('Quit the companion');
    await page.waitForSelector('#gone');
    // a speech server with its models loaded takes a moment to go; it is given fifteen seconds, not one and a half
    let down = false;
    for (let i = 0; i < 30 && !down; i++) {
      await new Promise((r) => setTimeout(r, 500));
      down = (await request(PANEL + '/api/state')).status === 0 && (await request('http://127.0.0.1:' + stoppedPort + '/health')).status === 0;
    }
    check(down, 'Quit ends the companion and the speech server with it, and the page says so');
  }
  await browser.close();
  console.log('\n' + passed + ' checks passed');
})().catch((e) => { console.error('FAIL ' + (e && e.stack || e)); process.exit(1); });
