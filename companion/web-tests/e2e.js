'use strict';
/*
 * Drives the web reader in a real browser, the way a person would, against a running companion.
 *
 *   npm install puppeteer-core
 *   VR_URL=http://127.0.0.1:8765 VR_CODE=<pairing code> node companion/web-tests/e2e.js
 *
 * Optional: CHROME (path to Chrome or Chromium), VR_SHOTS (folder for screenshots),
 * VR_REAL=1 when the companion has a real speech model (slower, so it waits longer),
 * VR_NO_CODE=1 when the companion was started with its pairing code switched off,
 * VR_ONLY_CONNECT=1 to stop once the page has connected.
 */
const fs = require('fs');
const os = require('os');
const path = require('path');
const puppeteer = require('puppeteer-core');
const core = require('../web/core.js');
const { wip, epub3, zip } = require('./fixtures.js');

const URL_BASE = (process.env.VR_URL || 'http://127.0.0.1:8765').replace(/\/$/, '');
const CODE = process.env.VR_CODE || '';
const REAL = process.env.VR_REAL === '1';
const NO_CODE = process.env.VR_NO_CODE === '1';
const SHOTS = process.env.VR_SHOTS || '';
const SLOW = REAL ? 600000 : 20000; // making speech on a build machine's processor takes minutes

function findChrome() {
  const candidates = [process.env.CHROME, '/usr/bin/google-chrome', '/usr/bin/google-chrome-stable', '/usr/bin/chromium', '/usr/bin/chromium-browser',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'].filter(Boolean);
  const found = candidates.find((p) => fs.existsSync(p));
  if (!found) throw new Error('Chrome was not found. Set CHROME to its path.');
  return found;
}

let passed = 0;
function ok(what) { passed++; console.log('ok   ' + what); }
function fail(what) { throw new Error(what); }
function check(cond, what) { if (cond) ok(what); else fail('FAILED: ' + what); }

async function main() {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'vr-e2e-'));
  const storyPath = path.join(tmp, 'The Long Road.html');
  fs.writeFileSync(storyPath, wip);
  // a clip with a second of silence at each end: 8 s of a voice-like tone in the middle
  const rate = 44100;
  const clip = new Float32Array(rate * 10);
  for (let i = rate; i < rate * 9; i++) clip[i] = 0.3 * Math.sin(2 * Math.PI * 140 * i / rate) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 3 * i / rate));
  const clipPath = path.join(tmp, 'my voice.wav');
  fs.writeFileSync(clipPath, Buffer.from(core.encodeWav(clip, rate)));

  const browser = await puppeteer.launch({
    executablePath: findChrome(), headless: 'new',
    args: ['--no-sandbox', '--autoplay-policy=no-user-gesture-required', '--mute-audio', '--disable-gpu',
      '--disable-component-update', '--disable-background-networking', '--no-first-run', '--no-default-browser-check']
  });
  const page = await browser.newPage();
  await page.setViewport({ width: 1180, height: 860 });
  page.setDefaultTimeout(SLOW);

  const problems = [];
  const speechBodies = [];
  const designBodies = [];
  let voiceUploads = 0;
  page.on('dialog', (d) => { problems.push('a dialog opened: ' + d.message()); d.dismiss(); });
  page.on('pageerror', (e) => problems.push('script error: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error' && /Content Security Policy|Refused to/i.test(m.text())) problems.push('blocked by the page policy: ' + m.text()); });
  page.on('request', (r) => {
    if (r.method() !== 'POST') return;
    if (r.url().endsWith('/v1/audio/speech')) {
      try {
        const body = JSON.parse(r.postData() || '{}');
        if (body.model === 'voice-design') designBodies.push(body); else speechBodies.push(body);
      } catch (e) { /* not ours */ }
    }
    if (r.url().endsWith('/v1/audio/voices')) voiceUploads++;
  });
  const state = () => page.evaluate(() => window.__voiceread.state());
  const text = (sel) => page.$eval(sel, (el) => el.textContent);
  const clickText = async (label, scope = 'button') => {
    const done = await page.evaluate((label, scope) => {
      const el = Array.from(document.querySelectorAll(scope)).find((b) => b.textContent.trim() === label && !b.disabled);
      if (el) el.click();
      return !!el;
    }, label, scope);
    if (!done) fail('no "' + label + '" to press');
  };
  const shot = async (name) => { if (SHOTS) { fs.mkdirSync(SHOTS, { recursive: true }); await page.screenshot({ path: path.join(SHOTS, name + '.png') }); } };

  // ---- the page loads without a code, and asks for one
  const response = await page.goto(URL_BASE + '/', { waitUntil: 'networkidle0' });
  check(response.status() === 200, 'the page loads without a pairing code');
  check(/default-src 'none'/.test(response.headers()['content-security-policy'] || ''), 'it comes with a strict content security policy');
  if (NO_CODE) {
    await page.waitForSelector('.masthead');
    check(!(await page.$('#code')) && (await text('.empty .lead')).includes('Add a story'),
      'with the pairing code switched off on the PC, the library opens without asking for one');
    await clickText('Settings');
    await page.waitForSelector('#no-code-note');
    check((await page.$$eval('button', (els) => els.filter((b) => /pairing code/i.test(b.textContent)).length)) === 0,
      'Settings says this PC asks for no code and offers nothing to forget');
    await clickText('Library');
    await page.waitForSelector('.empty .lead');
  } else {
    await page.waitForSelector('#code');
    ok('it asks for the pairing code first');
    await shot('1-connect');

    await page.type('#code', 'WRONGCODE1');
    await clickText('Connect');
    await page.waitForFunction(() => /not accepted/.test(document.querySelector('.error').textContent));
    ok('a wrong code is turned away with a plain message');
    await page.$eval('#code', (el) => { el.value = ''; });
    await page.type('#code', CODE);
    await clickText('Connect');
    await page.waitForSelector('.masthead');
    check((await text('.empty .lead')).includes('Add a story'), 'the right code opens an empty library that says what to do');
  }
  if (process.env.VR_ONLY_CONNECT === '1') {
    check(problems.length === 0, 'no script errors, no dialogs' + (problems.length ? ': ' + problems.join('; ') : ''));
    await browser.close();
    console.log('\n' + passed + ' checks passed');
    return;
  }

  // ---- make a voice from a description
  await clickText('Voices');
  await page.waitForSelector('#voice-description');
  await clickText('Man, British');
  check((await page.$eval('#voice-description', (el) => el.value)).includes('British accent'), 'a preset fills in its description');
  await clickText('Make this voice');
  await page.waitForSelector('.draft audio');
  ok('the PC made a voice from the description');
  check(designBodies.length === 1 && designBodies[0].instructions.includes('British accent') && designBodies[0].input === core.REFERENCE_TEXT,
    'the description and the passage to read went to the voice-design model');
  await clickText('Save voice');
  await page.waitForFunction(() => window.__voiceread.state().voices === 1);
  check((await text('.list .using')).includes('Reading with this voice'), 'the saved voice is the one used for reading');

  // ---- and one from a clip (any audio file is turned into a short clean clip in the browser)
  {
    const [chooser] = await Promise.all([page.waitForFileChooser(), clickText('Choose a clip')]);
    await chooser.accept([clipPath]);
    await page.waitForSelector('.draft #voice-words');
    const seconds = await page.$eval('.draft audio', (el) => new Promise((resolve) => {
      if (el.duration > 0 && isFinite(el.duration)) resolve(el.duration); else el.addEventListener('loadedmetadata', () => resolve(el.duration));
    }));
    check(Math.abs(seconds - 8.3) < 0.4, 'a 10 s clip with silence at both ends is trimmed to its ' + seconds.toFixed(1) + ' s of sound');
    await page.type('#voice-words', 'These are the words in the clip.');
    await page.$eval('#voice-name', (el) => { el.value = ''; });
    await page.type('#voice-name', 'Clip voice');
    await clickText('Save voice');
    await page.waitForFunction(() => window.__voiceread.state().voices === 2);
    ok('a voice from an uploaded clip is saved');
    // go back to the described voice for reading
    await clickText('Read with this voice');
    await shot('2-voices');
  }

  // ---- import an AO3 download
  await clickText('Library');
  {
    const [chooser] = await Promise.all([page.waitForFileChooser(), clickText('Choose a file')]);
    await chooser.accept([storyPath]);
  }
  await page.waitForSelector('.story-title');
  check((await text('.story-title')) === 'The Long Road', 'an AO3 download is imported under its title');
  check((await text('.story-facts')).includes('In progress, 3/?') && (await text('.story-facts')).includes('53,221 words'), 'its fandom, status and word count show on the shelf');
  check((await text('.story-extra')).includes('Slow Burn') && (await page.$eval('.story-extra a', (a) => a.href)) === 'https://archiveofourown.org/series/31415', 'tags are listed and the series link points at the archive');
  await shot('3-library');

  // ---- read it
  await page.click('.story-open');
  await page.waitForSelector('.sheet .piece');
  const sheetText = await text('.sheet');
  check(sheetText.includes('Mara shut the gate behind her.') && !sheetText.includes('A note before') && !sheetText.includes('Slow Burn'), 'the reader shows the story text without notes or tags');
  check((await page.title()) === 'The Long Road – VoiceRead' && !sheetText.includes('document.title'), 'a script inside the imported page did not run and is not shown');
  check((await page.$$eval('.sheet [onclick], .sheet script', (els) => els.length)) === 0, 'nothing from the imported page reached this page as HTML');

  await clickText('Play');
  await page.waitForFunction(() => window.__voiceread.state().play === 'playing');
  check((await page.$$('.piece.now')).length === 1, 'pressing Play starts the voice and highlights what is being read');
  await shot('4-reading');
  await page.waitForFunction(() => window.__voiceread.state().index >= 2 && window.__voiceread.state().play === 'playing');
  ok('the highlight follows the voice from sentence to sentence');
  check(speechBodies.length >= 2 && speechBodies[0].input === 'Chapter 1: Leaving' && speechBodies[0].response_format === 'wav' && speechBodies[0].repetition_penalty === 1.5,
    'the chapter title is read first, with the settings for a voice that has a transcript');

  await clickText('Pause');
  const paused = await state();
  await new Promise((r) => setTimeout(r, 1500));
  check((await state()).index === paused.index && (await state()).play === 'paused', 'Pause holds the place');
  // chapter 1 has three sentences and the voice is on the last: "next" goes on to chapter 2, still paused
  await page.click('#piece-on');
  const moved = await state();
  check(paused.index === 2 && moved.chapter === 1 && moved.index === 0 && moved.play === 'idle', 'the next-sentence button steps into the next chapter without starting the voice');
  await page.click('#piece-on');
  check((await state()).index === 1 && (await state()).play === 'idle', 'and on to the next sentence');
  await page.click('#piece-back');
  await page.click('#piece-back');
  check((await state()).chapter === 0, 'stepping back past the start returns to the chapter before');
  await page.select('#speed-pick', '1.5');
  await clickText('Play');
  await page.waitForFunction(() => window.__voiceread.state().play === 'playing');
  check((await page.$eval('#player', (a) => a.playbackRate)) === 1.5, 'the speed setting is applied to the voice');

  // ---- clicking a sentence starts from there; the next chapter follows on its own
  await page.select('.reader-top select', '2');
  await page.waitForFunction(() => window.__voiceread.state().chapter === 2);
  await page.click('.piece[data-i="1"]');
  await page.waitForFunction(() => window.__voiceread.state().play === 'playing' && window.__voiceread.state().index === 1);
  ok('clicking a sentence starts the voice there');
  await page.waitForFunction(() => window.__voiceread.state().say === 'The end of the story.');
  ok('at the last sentence of the last chapter it stops and says so');

  // ---- a pronunciation fix changes what the PC is asked to say, not what is shown
  await clickText('Library');
  await clickText('Settings');
  await page.type('#fix-word', 'Mara');
  await page.type('#fix-say', 'MAH-rah');
  await clickText('Add fix');
  await page.waitForFunction(() => /said as MAH-rah/.test(document.body.textContent));
  await clickText('Library');
  await page.click('.story-open');
  await page.waitForSelector('.sheet .piece');
  await page.select('.reader-top select', '0');
  const before = speechBodies.length;
  await page.click('.piece[data-i="1"]');
  await page.waitForFunction(() => window.__voiceread.state().play === 'playing' && window.__voiceread.state().index === 1);
  const asked = speechBodies.slice(before).map((b) => b.input).join(' | ');
  check(asked.includes('MAH-rah shut the gate') && (await text('.piece[data-i="1"]')).includes('Mara shut the gate'), 'a pronunciation fix reaches the voice while the page keeps the spelling');
  await clickText('Pause');

  // ---- the place and the library survive closing and reopening the page
  await new Promise((r) => setTimeout(r, 1200));
  const place = await state();
  await page.reload({ waitUntil: 'networkidle0' });
  await page.waitForSelector('.sheet .piece.now');
  const back = await state();
  check(back.books === 1 && back.voices === 2 && back.chapter === place.chapter && back.index === place.index, 'after reloading, the story, the voices and the place are all still there');

  // ---- a newer download of the same AO3 work updates the story and keeps the place
  {
    const longer = wip.replace('Chapters: 3/?', 'Chapters: 4/?').replace('</div>\n\n<div id="afterword">',
      '<div class="meta group"><h2 class="heading">Chapter 4: After</h2></div>\n<!--chapter content-->\n<div class="userstuff"><p>The road dried out.</p></div>\n<!--/chapter content-->\n</div>\n\n<div id="afterword">');
    if (longer === wip || !longer.includes('Chapter 4: After')) fail('the longer sample was not built');
    const longerPath = path.join(tmp, 'The Long Road (newer).html');
    fs.writeFileSync(longerPath, longer);
    await clickText('Library');
    const [chooser] = await Promise.all([page.waitForFileChooser(), clickText('Choose a file')]);
    await chooser.accept([longerPath]);
    await page.waitForFunction(() => /1 new chapter/.test(document.body.textContent));
    const after = await state();
    check(after.books === 1 && (await text('.story-facts')).includes('In progress, 4/?') && (await text('.story-place')).includes('of 4'),
      'choosing a newer download of the same work adds its new chapter to the story already here');
    await page.click('.story-open');
    await page.waitForSelector('.sheet .piece.now');
    check((await state()).chapter === place.chapter && (await state()).index === place.index, 'and the place in it is kept');
  }

  // ---- paste text
  await clickText('Library');
  await clickText('Paste text');
  await page.waitForSelector('#paste-text');
  await page.type('#paste-text', 'A Pasted Tale\n\nChapter 1\n\nIt began with a letter.\n\nChapter 2\n\nIt ended with one too.');
  await clickText('Add story');
  await page.waitForFunction(() => window.__voiceread.state().books === 2);
  check((await page.$$eval('.story-title', (els) => els.map((e) => e.textContent))).includes('A Pasted Tale'), 'pasted text becomes a story with its chapters');

  // ---- an EPUB: unpacked in the browser, chapters from its contents page
  {
    const epubPath = path.join(tmp, 'keeper.epub');
    fs.writeFileSync(epubPath, epub3([['OEBPS/images/plate.png', Buffer.alloc(2 * 1024 * 1024, 9), { store: true }]]));
    const [chooser] = await Promise.all([page.waitForFileChooser(), clickText('Choose a file')]);
    await chooser.accept([epubPath]);
    await page.waitForFunction(() => window.__voiceread.state().books === 3);
    await page.evaluate(() => { Array.from(document.querySelectorAll('.story-title')).find((e) => e.textContent === 'The Lighthouse Keeper').click(); });
    await page.waitForSelector('.sheet .piece');
    const chapterNames = await page.$$eval('.reader-top select option', (els) => els.map((e) => e.textContent));
    check(chapterNames.length === 3 && chapterNames[1].includes('Chapter One: The Lamp') && chapterNames[2].includes('Chapter Two: The Storm'),
      'an EPUB is imported with the chapters from its contents page');
    await page.select('.reader-top select', '1');
    await page.waitForFunction(() => window.__voiceread.state().chapter === 1);
    const epubText = await text('.sheet');
    check(epubText.includes('The lamp had not been lit in forty years.') && epubText.includes('Until the night the boats came back.') && !epubText.includes('document.title') &&
      (await page.title()) === 'The Lighthouse Keeper – VoiceRead', 'its text is shown, and a script inside the book did not run');
    await clickText('Library');
    // a file that is not a book is turned away in words
    const junkPath = path.join(tmp, 'holiday photos.zip');
    fs.writeFileSync(junkPath, zip([['beach.txt', 'not a book']]));
    const [again] = await Promise.all([page.waitForFileChooser(), clickText('Choose a file')]);
    await again.accept([junkPath]);
    await page.waitForFunction(() => /not an EPUB/.test(document.body.textContent));
    check((await state()).books === 3, 'a ZIP that is not a book is turned away with a plain message');
  }

  // ---- a small screen
  await page.setViewport({ width: 390, height: 780, isMobile: true, hasTouch: true });
  // switching to a phone-like screen reloads the page: wait for the library to be drawn again
  await page.waitForFunction(() => document.querySelectorAll('.story-title').length === 3);
  await shot('5-library-phone');
  await page.evaluate(() => { Array.from(document.querySelectorAll('.story-title')).find((e) => e.textContent === 'The Long Road').click(); });
  await page.waitForSelector('.sheet .piece.now');
  const wide = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
  check(!wide, 'on a phone-sized screen nothing runs off the side');
  await shot('6-reading-phone');

  // ---- the page policy really blocks injected script
  const injected = await page.evaluate(() => {
    const s = document.createElement('script');
    s.textContent = 'window.__injected = true';
    document.body.appendChild(s);
    return window.__injected === true;
  });
  check(!injected, 'an inline script added to the page is blocked by its policy');

  const unexpected = problems.filter((p) => !/window\.__injected|inline script/i.test(p));
  check(unexpected.length === 0, 'no script errors, no dialogs' + (unexpected.length ? ': ' + unexpected.join('; ') : ''));
  check(voiceUploads >= 1, 'voices were handed to the PC (' + voiceUploads + ' uploads, ' + speechBodies.length + ' speech requests)');

  await browser.close();
  console.log('\n' + passed + ' checks passed');
}

main().catch((e) => { console.error('\n' + (e && e.message ? e.message : e)); process.exit(1); });
