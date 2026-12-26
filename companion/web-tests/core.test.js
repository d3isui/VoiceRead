'use strict';
// Run with: (cd companion/web-tests && npm ci) && node --test companion/web-tests/core.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const { JSDOM } = require('jsdom');
const core = require('../web/core.js');
const { wip, oneShot, zip, epub3, epub2, epubBare, encryption, CONTAINER, xhtml } = require('./fixtures.js');

// the browser does this with DOMParser: an inert document in which nothing runs
const parse = (html) => new JSDOM(html).window.document;

test('an AO3 work in progress becomes its chapters, with notes and tags left out', () => {
  const book = core.bookFromDocument(parse(wip), 'fallback');
  assert.equal(book.title, 'The Long Road');
  assert.equal(book.author, 'someone');
  assert.equal(book.summary, 'Mara leaves town. It goes about as well as expected.');
  assert.deepEqual(book.chapters.map((c) => c.title), ['Chapter 1: Leaving', 'Chapter 2', 'Chapter 3: Rain & More Rain']);
  assert.deepEqual(book.chapters[0].paragraphs, ['Mara shut the gate behind her. She did not look back.', '“At four,” said Tobias.']);
  // a heading the author wrote inside chapter 2 stays inside chapter 2
  assert.deepEqual(book.chapters[1].paragraphs, ['The river was higher than she remembered.', 'Later that night', 'She slept badly.']);
  const all = JSON.stringify(book.chapters);
  for (const unwanted of ['A note before', 'An end note', 'Thanks to my beta', 'Slow Burn', 'Preface', 'Afterword', 'drop by the Archive', "That's all", 'Posted originally']) {
    assert.ok(!all.includes(unwanted), `found "${unwanted}" in the story text`);
  }
});

test('scripts and attributes in an imported page are neither kept nor run', () => {
  const doc = parse(wip);
  const book = core.bookFromDocument(doc, 'fallback');
  assert.deepEqual(book.chapters[2].paragraphs, ['It rained for two days.', 'Still raining.']);
  assert.ok(!JSON.stringify(book).includes('document.title'));
  assert.ok(!JSON.stringify(book).includes('onclick'));
  assert.equal(doc.title, 'The Long Road - someone - Example Fandom');
});

test('a one-chapter AO3 work is one chapter, whatever headings the author used', () => {
  const book = core.bookFromDocument(parse(oneShot), 'fallback');
  assert.equal(book.chapters.length, 1);
  assert.equal(book.chapters[0].title, 'The Long Road');
  assert.deepEqual(book.chapters[0].paragraphs, ['Only one chapter here.', "An author's own heading", 'Still the same chapter.']);
});

test('AO3 details are read the same way the phone app reads them', () => {
  const d = core.bookFromDocument(parse(wip), 'x').details;
  assert.equal(d.workId, '4815162342'); // not 999, the "Inspired by" work further down
  assert.equal(d.rating, 'Teen And Up Audiences');
  assert.deepEqual(d.warnings, ['No Archive Warnings Apply']);
  assert.deepEqual(d.categories, ['F/M', 'Gen']);
  assert.deepEqual(d.fandoms, ['Example Fandom', 'Other Fandom & Friends (TV)']);
  assert.deepEqual(d.relationships, ['Mara Vale/Tobias Reed']);
  assert.deepEqual(d.characters, ['Mara Vale', 'Tobias Reed', 'Original Characters']);
  assert.deepEqual(d.tags, ['Slow Burn', 'Road Trips', 'Hurt/Comfort']);
  assert.equal(d.language, 'English');
  assert.deepEqual(d.series, [{ seriesId: '31415', name: 'Roads & Rivers', part: 2 }, { seriesId: '27182', name: 'Fics I wrote on trains', part: 14 }]);
  assert.equal(d.published, '2025-03-01');
  assert.equal(d.updated, '2026-11-20');
  assert.equal(d.words, 53221);
  assert.equal(d.chaptersPosted, 3);
  assert.equal(d.chaptersPlanned, 0);
  assert.equal(core.statusLine(d), 'In progress, 3/?');
  assert.equal(core.statusLine(core.bookFromDocument(parse(oneShot), 'x').details), 'Complete, 1/1');
  assert.equal(core.statusLine(null), '');
  assert.equal(core.seriesUrl('31415'), 'https://archiveofourown.org/series/31415');
  assert.equal(core.seriesUrl('1/2?x=evil.example#3'), 'https://archiveofourown.org/series/123');
});

test('an ordinary saved page splits at its headings and has no AO3 details', () => {
  const book = core.bookFromDocument(parse('<html><head><title>Notes</title><meta name="author" content="A. Writer"></head><body><nav>Menu Home</nav><h1>One</h1><p>First part.</p><div>More<br>of it.</div><h2>Two</h2><ul><li>Second part.</li><li>And a list.</li></ul></body></html>'), 'file');
  assert.equal(book.title, 'Notes');
  assert.equal(book.author, 'A. Writer');
  assert.equal(book.details, null);
  assert.deepEqual(book.chapters, [
    { title: 'One', paragraphs: ['First part.', 'More of it.'] },
    { title: 'Two', paragraphs: ['Second part.', 'And a list.'] }
  ]);
  const plain = core.bookFromDocument(parse('<html><body><p>Just a paragraph.</p><p>And another.</p></body></html>'), 'my file');
  assert.equal(plain.title, 'my file');
  assert.equal(plain.chapters.length, 1);
  assert.throws(() => core.bookFromDocument(parse('<html><body><script>1</script></body></html>'), 'x'), /No readable text/);
});

test('pasted text: blank lines make paragraphs and chapter lines make chapters', () => {
  const book = core.bookFromText('My Story\n\nChapter 1: Leaving\n\nMara shut the gate\nbehind her.\n\nShe did not look back.\n\nChapter Two\n\nIt rained.\n\nEpilogue\n\nThe end.', '');
  assert.equal(book.title, 'My Story');
  assert.deepEqual(book.chapters.map((c) => c.title), ['Chapter 1: Leaving', 'Chapter Two', 'Epilogue']);
  assert.deepEqual(book.chapters[0].paragraphs, ['Mara shut the gate behind her.', 'She did not look back.']);
  // no blank lines at all: every line is a paragraph
  const lines = core.bookFromText('First line.\r\nSecond line.\r\nThird line.', 'Given title');
  assert.equal(lines.title, 'Given title');
  assert.deepEqual(lines.chapters, [{ title: 'Given title', paragraphs: ['First line.', 'Second line.', 'Third line.'] }]);
  // an ordinary sentence that happens to start with "Part" or "Chapter" is not a heading when it is long
  const prose = core.bookFromText('Intro.\n\nPart of the problem was that nobody had told her where the road went, or why it mattered so much to them.', 't');
  assert.equal(prose.chapters.length, 1);
  assert.throws(() => core.bookFromText('   \n  ', 't'), /no text/);
});

test('sentences: abbreviations, initials, numbers, quotes and ellipses', () => {
  assert.deepEqual(core.sentences('Mr. Darcy arrived at 3.5 miles an hour. "Really?" said J. R. Smith. It was fine.'),
    ['Mr. Darcy arrived at 3.5 miles an hour.', '"Really?" said J. R. Smith.', 'It was fine.']);
  assert.deepEqual(core.sentences('He stopped. She did not! Why? Nobody knew…'), ['He stopped.', 'She did not!', 'Why?', 'Nobody knew…']);
  assert.deepEqual(core.sentences('Mr. Darcy bowed. Dr. Lee did not.'), ['Mr. Darcy bowed.', 'Dr. Lee did not.']);
  assert.deepEqual(core.sentences('It cost 3.50 dollars. I paid.'), ['It cost 3.50 dollars.', 'I paid.']);
  assert.deepEqual(core.sentences('“Wait.” She turned. “What?”'), ['“Wait.”', 'She turned.', '“What?”']);
  assert.deepEqual(core.sentences('Well... maybe not. Fine.'), ['Well... maybe not.', 'Fine.']);
});

test('pieces for speech: short paragraphs stay whole, long ones break at sentences then clauses, never mid-word', () => {
  assert.deepEqual(core.splitForSpeech('  Short   paragraph. Two sentences.  '), ['Short paragraph. Two sentences.']);
  const long = 'The ferry was late again, and nobody on the island was surprised by it any more. ' +
    'Anna checked her watch for the third time and then, because there was nothing else to do, she checked it a fourth. ' +
    'No. Yes. ' +
    'Marcus folded his newspaper into smaller and smaller squares until it could not be folded again, which took him the better part of ten minutes.';
  const pieces = core.splitForSpeech(long);
  assert.ok(pieces.length >= 3);
  assert.ok(pieces.every((p) => p.length <= core.MAX_SEGMENT), 'a piece is longer than the limit');
  assert.equal(pieces.join(' '), core.squash(long)); // nothing lost, nothing reordered
  const veryLong = Array.from({ length: 80 }, (_, i) => 'word' + i).join(' ') + '.';
  const cut = core.splitForSpeech(veryLong);
  assert.ok(cut.length > 1 && cut.every((p) => p.length <= core.MAX_SEGMENT));
  assert.equal(cut.join(' '), veryLong);
  assert.deepEqual(core.splitForSpeech('   '), []);
  assert.equal(core.estimateMaxTokens('Hello.'), 120);
  assert.equal(core.estimateMaxTokens('x'.repeat(180)), 420);
});

test('a chapter becomes pieces that know their paragraph, title first', () => {
  const pieces = core.chapterPieces({ title: 'Chapter 1', paragraphs: ['One. Two.', 'Three.'] });
  assert.deepEqual(pieces, [{ text: 'Chapter 1', para: -1 }, { text: 'One. Two.', para: 0 }, { text: 'Three.', para: 1 }]);
});

test('pronunciation fixes follow the phone app\'s rules', () => {
  const say = core.pronouncer([
    { word: 'Ron', sayAs: 'Rawn' }, { word: 'hermione', sayAs: 'her-MY-oh-nee' }, { word: 'US', sayAs: 'U S' },
    { word: 'Tír', sayAs: 'Teer' }, { word: 'Tír na nÓg', sayAs: 'Teer nuh Nohg' }, { word: 'C++', sayAs: 'C plus plus' },
    { word: 'cat', sayAs: 'dog' }, { word: 'dog', sayAs: 'cat' }, { word: '', sayAs: 'x' }, { word: 'fee', sayAs: '$1 $& \\' }
  ]);
  assert.equal(say('Ron laughed. Ronald took the iron from Ron\'s owl.'), 'Rawn laughed. Ronald took the iron from Rawn\'s owl.');
  assert.equal(say('Hermione and HERMIONE'), 'her-MY-oh-nee and her-MY-oh-nee');
  assert.equal(say('The US told us.'), 'The U S told us.');
  assert.equal(say('To Tír na nÓg, past Tír.'), 'To Teer nuh Nohg, past Teer.');
  assert.equal(say('I like C++, really.'), 'I like C plus plus, really.');
  assert.equal(say('cat chases dog'), 'dog chases cat'); // fixes do not chain
  assert.equal(say('pay the fee now'), 'pay the $1 $& \\ now'); // the replacement is taken literally
  assert.equal(core.pronouncer([])('Same text.'), 'Same text.');
});

test('WAV encoding, reading and trimming a voice clip', () => {
  const rate = 24000;
  const tone = Float32Array.from({ length: rate * 2 }, (_, i) => 0.5 * Math.sin(2 * Math.PI * 220 * i / rate));
  const wav = core.encodeWav(tone, rate);
  assert.equal(wav.byteLength, 44 + tone.length * 2);
  assert.deepEqual(core.wavInfo(wav), { sampleRate: 24000, channels: 1, seconds: 2 });
  assert.equal(core.wavInfo(new ArrayBuffer(10)), null);
  assert.equal(core.wavInfo(new TextEncoder().encode('{"error":"not audio"}'.padEnd(80)).buffer), null);
  const odd = core.encodeWav(Float32Array.from([NaN, 5, -5, 0.25]), rate);
  const view = new DataView(odd);
  assert.deepEqual([view.getInt16(44, true), view.getInt16(46, true), view.getInt16(48, true)], [0, 32767, -32767]);

  // one second of silence, two of speech, one of silence: the silence goes, a little margin stays
  const clip = new Float32Array(rate * 4);
  clip.set(tone, rate);
  const trimmed = core.trimClip(clip, rate, 30);
  assert.ok(Math.abs(trimmed.length / rate - 2.3) < 0.05, `kept ${trimmed.length / rate} s`);
  assert.equal(core.trimClip(clip, rate, 1).length, rate); // capped at the maximum length
  assert.equal(core.trimClip(new Float32Array(rate), rate, 30).length, 0); // nothing but silence
});

test('presets are usable descriptions', () => {
  assert.ok(core.VOICE_PRESETS.length >= 4);
  assert.ok(core.VOICE_PRESETS.every((p) => p.label && p.description.length >= 40 && p.description.length <= 400));
  assert.ok(core.REFERENCE_TEXT.length > 150 && core.REFERENCE_TEXT.length < 320);
  assert.equal(core.hash('abc'), core.hash('abc'));
  assert.notEqual(core.hash('abc'), core.hash('abd'));
  assert.match(core.hash(''), /^[0-9a-f]{8}$/);
});

// ---------------------------------------------------------------- EPUB

// the browser's DOMParser, in both of its modes
const parseAs = (text, type) => new (new JSDOM('').window.DOMParser)().parseFromString(text, type);
const fromEpub = (buffer, name) => core.bookFromEpub(core.bytesSource(new Uint8Array(buffer)), parseAs, name || 'fallback');

test('an EPUB becomes the chapters its contents page lists', async () => {
  const book = await fromEpub(epub3());
  assert.equal(book.title, 'The Lighthouse Keeper');
  assert.equal(book.author, 'A. Writer, B. Other');
  assert.equal(book.summary, 'A keeper, a storm, and a visitor.');
  assert.deepEqual(book.chapters.map((c) => c.title), ['The Lighthouse Keeper', 'Chapter One: The Lamp', 'Chapter Two: The Storm']);
  // the title page, which the contents page does not list, comes first under the book's name
  assert.deepEqual(book.chapters[0].paragraphs, ['by A. Writer']);
  // headings that repeat the chapter's name are not read twice; a file the contents page does not list
  // continues the chapter; text above a marker inside a page belongs to the chapter before
  assert.deepEqual(book.chapters[1].paragraphs, ['The lamp had not been lit in forty years.', 'Nobody minded.', 'Until the night the boats came back.',
    'A heading inside the chapter', 'She climbed the stairs.', 'Left over from the chapter before.']);
  assert.deepEqual(book.chapters[2].paragraphs, ['Wind first, then rain.']);
  const all = JSON.stringify(book);
  assert.ok(!all.includes('footnote'), 'a page outside the reading order was read');
  assert.ok(!all.includes('document.title') && !all.includes('alert'), 'script from the book reached the story');
  assert.equal(book.details, null);
});

test('an older EPUB with several chapters in one page is split where its contents point', async () => {
  const book = await fromEpub(epub2());
  assert.equal(book.title, 'Two Tales');
  assert.equal(book.author, 'Unknown author');
  assert.deepEqual(book.chapters, [
    { title: 'Two Tales', paragraphs: ['Printed in a hurry.'] },
    { title: 'The First Tale', paragraphs: ['Once.'] },
    { title: 'The Second Tale', paragraphs: ['Twice.'] }
  ]);
});

test('an EPUB with no contents list gets a chapter per page, named by its opening heading', async () => {
  const book = await fromEpub(epubBare(), 'My File');
  assert.equal(book.title, 'My File');
  assert.deepEqual(book.chapters, [
    { title: 'Morning', paragraphs: ['Tea.', 'Still morning', 'More tea.'] },
    { title: 'Evening', paragraphs: ['No heading here.'] }
  ]);
});

test('a copy-protected EPUB is refused with a plain reason; scrambled fonts alone are fine', async () => {
  await assert.rejects(fromEpub(epub3([['META-INF/encryption.xml', encryption('OEBPS/text/ch2.xhtml')]])), /copy-protected/);
  const book = await fromEpub(epub3([['META-INF/encryption.xml', encryption('OEBPS/fonts/body.otf')]]));
  assert.equal(book.chapters.length, 3);
});

test('files that are not EPUBs, or are damaged, are refused without being unpacked', async () => {
  await assert.rejects(fromEpub(Buffer.from('just some text, long enough to look at')), /not an EPUB/);
  await assert.rejects(fromEpub(zip([['hello.txt', 'a zip, but not a book']])), /not an EPUB/);
  await assert.rejects(fromEpub(zip([['META-INF/container.xml', CONTAINER]])), /not an EPUB/);
  const good = epub3();
  await assert.rejects(fromEpub(good.subarray(0, good.length - 40)), /not an EPUB/);
  // flip bytes in the middle of the packed pages: the file still lists its contents but cannot be unpacked
  const bad = Buffer.from(good);
  const at = bad.indexOf('OEBPS/text/ch1_split.xhtml') + 26;
  for (let i = 0; i < 24; i++) bad[at + i] ^= 0x5a;
  await assert.rejects(fromEpub(bad), /damaged/);
});

test('a page that unpacks to far more than it claims is stopped', async () => {
  const huge = Buffer.alloc(40 * 1024 * 1024, 0x61); // packs down to a few kilobytes
  const bomb = zip([
    ['META-INF/container.xml', CONTAINER],
    ['OEBPS/content.opf', '<package xmlns="http://www.idpf.org/2007/opf"><metadata/><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>'],
    ['OEBPS/a.xhtml', huge, { lieAboutSize: 1000 }]
  ]);
  assert.ok(bomb.length < 200000);
  await assert.rejects(fromEpub(bomb), /too large/);
  // and one that says how big it is, is not unpacked at all
  await assert.rejects(fromEpub(zip([['META-INF/container.xml', CONTAINER], ['OEBPS/content.opf', huge]])), /too large/);
});

test('an EPUB is read in pieces, without loading its pictures', async () => {
  const picture = Buffer.alloc(3 * 1024 * 1024, 7);
  const bytes = new Uint8Array(epub3([['OEBPS/images/big.png', picture, { store: true }]]));
  let read = 0;
  const source = { size: bytes.length, read: (a, b) => { read += b - a; return Promise.resolve(bytes.subarray(a, b)); } };
  const book = await core.bookFromEpub(source, parseAs, 'x');
  assert.equal(book.chapters.length, 3);
  assert.ok(read < 200000, 'read ' + read + ' bytes of a ' + bytes.length + ' byte file');
});
