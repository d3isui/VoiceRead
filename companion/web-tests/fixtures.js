'use strict';
// Sample pages written out by hand from Archive of Our Own's open-source download template
// (otwarchive, app/views/downloads, English wording from config/locales/views/en.yml).
// They are the same samples the phone app's tests use; they are not copied from a real work.

const head = `<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd">
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">
<head>
  <meta charset="utf-8" />
  <title>The Long Road - someone - Example Fandom</title>
  <style type="text/css">
    .meta dl.tags { border: 1px solid; padding: 1em; }
    .toc-heading { display: none; }
  </style>
</head>
<body>
`;

function preface(stats, series = '') {
  return `
<div id="preface">
  <h2 class="toc-heading">Preface</h2>

  <p class="message">
    <b>The Long Road</b><br />
    Posted originally on the <a href="https://archiveofourown.org/">Archive of Our Own</a> at <a href="https://archiveofourown.org/works/4815162342">https://archiveofourown.org/works/4815162342</a>.
  </p>

  <div class="meta">
    <dl class="tags">
          <dt>Rating:</dt>
          <dd><a href="https://archiveofourown.org/tags/Teen%20And%20Up%20Audiences">Teen And Up Audiences</a></dd>
          <dt>Archive Warning:</dt>
          <dd><a href="https://archiveofourown.org/tags/No%20Archive%20Warnings%20Apply">No Archive Warnings Apply</a></dd>
          <dt>Categories:</dt>
          <dd><a href="https://archiveofourown.org/tags/F*s*M">F/M</a>, <a href="https://archiveofourown.org/tags/Gen">Gen</a></dd>
          <dt>Fandoms:</dt>
          <dd><a href="https://archiveofourown.org/tags/Example%20Fandom">Example Fandom</a>, <a href="https://archiveofourown.org/tags/Other">Other Fandom &amp; Friends (TV)</a></dd>
          <dt>Relationship:</dt>
          <dd><a href="https://archiveofourown.org/tags/x">Mara Vale/Tobias Reed</a></dd>
          <dt>Characters:</dt>
          <dd><a href="https://archiveofourown.org/tags/a">Mara Vale</a>, <a href="https://archiveofourown.org/tags/b">Tobias Reed</a>, <a href="https://archiveofourown.org/tags/c">Original Characters</a></dd>
          <dt>Additional Tags:</dt>
          <dd><a href="https://archiveofourown.org/tags/d">Slow Burn</a>, <a href="https://archiveofourown.org/tags/e">Road Trips</a>, <a href="https://archiveofourown.org/tags/f">Hurt/Comfort</a></dd>
        <dt>Language:</dt>
        <dd>English</dd>
${series}
        <dt>Collections:</dt>
        <dd><a href="https://archiveofourown.org/collections/example">Example Exchange 2025</a></dd>
      <dt>Stats:</dt>
      <dd>
        ${stats}
      </dd>
    </dl>
    <h1>The Long Road</h1>
    <div class="byline">by <a rel="author" href="https://archiveofourown.org/users/someone/pseuds/someone">someone</a></div>
      <p>Summary</p>
      <blockquote class="userstuff"><p>Mara leaves town. It goes about as well as expected.</p></blockquote>

      <p>Notes</p>
        <blockquote class="userstuff"><p>Thanks to my beta!</p></blockquote>
      <ul>
          <li>
            Inspired by <a href="https://archiveofourown.org/works/999">Another Work Entirely</a> by <a href="https://archiveofourown.org/users/else">else</a>
          </li>
      </ul>

  </div>
</div>
`;
}

const seriesTwo = `        <dt>Series:</dt>
        <dd>Part 2 of <a href="https://archiveofourown.org/series/31415">Roads &amp; Rivers</a>, Part 14 of <a href="https://archiveofourown.org/series/27182">Fics I wrote on trains</a></dd>`;

function chapter(n, title, text, endNote = false) {
  return `
<div class="meta group">
  <h2 class="heading">
      ${title ? `Chapter ${n}: ${title}` : `Chapter ${n}`}
  </h2>

    <p>Chapter Notes</p>
      <blockquote class="userstuff"><p>A note before chapter ${n}.</p></blockquote>
</div>

<!--chapter content-->
<div class="userstuff">
  ${text}
</div>
<!--/chapter content-->
${endNote ? `
  <div class="meta" id="endnotes${n}">
    <p>Chapter End Notes</p>
    <blockquote class="userstuff"><p>An end note for chapter ${n}.</p></blockquote>
  </div>
` : ''}`;
}

const afterword = `
<div id="afterword">
  <h2 class="toc-heading">Afterword</h2>

    <div class="meta">
        <div id="endnotes">
          <p>End Notes</p>
          <blockquote class="userstuff"><p>That's all.</p></blockquote>
        </div>
    </div>

  <p class="message">Please <a href="https://archiveofourown.org/works/4815162342/comments/new">drop by the Archive and comment</a> to let the creator know if you enjoyed their work!</p>
</div>
</body>
</html>
`;

const wip = head +
  preface('Published: 2025-03-01\n          Updated: 2026-11-20\n        Words: 53,221\n        Chapters: 3/?', seriesTwo) +
  '<div id="chapters" class="userstuff">' +
  chapter(1, 'Leaving', '<p>Mara shut the gate behind her.<br />She did not look back.</p><p>&ldquo;At four,&rdquo; said <em>Tobias</em>.</p>') +
  chapter(2, null, '<p>The river was higher than she remembered.</p><h2>Later that night</h2><p>She slept badly.</p>', true) +
  chapter(3, 'Rain &amp; More Rain', '<p>It rained for two days.</p><script>document.title = "ran a script"</script><p onclick="alert(1)">Still raining.</p>') +
  '</div>\n' + afterword;

const oneShot = head +
  preface('Published: 2024-07-04\n        Words: 1,204\n        Chapters: 1/1') +
  `<div id="chapters" class="userstuff">
    <h2 class="toc-heading">The Long Road</h2>
    <div class="userstuff">
      <p>Only one chapter here.</p><h2>An author's own heading</h2><p>Still the same chapter.</p>
    </div>
</div>
` + afterword;

// ---------------------------------------------------------------- EPUB samples
// A small ZIP writer, so the samples are built here from readable text instead of being stored as binary files.
const zlib = require('zlib');
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; }
  return t;
})();
function crc32(buf) { let c = 0xffffffff; for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; }

/**
 * files: [[name, text or Buffer, { store, descriptor, lieAboutSize }]]. `descriptor` writes the sizes after the
 * data, as streaming ZIP writers do; `lieAboutSize` records a smaller unpacked size than the truth.
 */
function zip(files) {
  const parts = [], directory = [];
  let offset = 0;
  for (const [name, content, options = {}] of files) {
    const data = Buffer.isBuffer(content) ? content : Buffer.from(content, 'utf8');
    const packed = options.store ? data : zlib.deflateRawSync(data);
    const nameBytes = Buffer.from(name, 'utf8');
    const flags = 0x0800 | (options.descriptor ? 8 : 0);
    const size = options.lieAboutSize || data.length;
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt16LE(flags, 6); local.writeUInt16LE(options.store ? 0 : 8, 8);
    local.writeUInt32LE(options.descriptor ? 0 : crc32(data), 14); local.writeUInt32LE(options.descriptor ? 0 : packed.length, 18); local.writeUInt32LE(options.descriptor ? 0 : size, 22);
    local.writeUInt16LE(nameBytes.length, 26);
    const record = [local, nameBytes, packed];
    if (options.descriptor) {
      const d = Buffer.alloc(16);
      d.writeUInt32LE(0x08074b50, 0); d.writeUInt32LE(crc32(data), 4); d.writeUInt32LE(packed.length, 8); d.writeUInt32LE(size, 12);
      record.push(d);
    }
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0); central.writeUInt16LE(20, 4); central.writeUInt16LE(20, 6); central.writeUInt16LE(flags, 8); central.writeUInt16LE(options.store ? 0 : 8, 10);
    central.writeUInt32LE(crc32(data), 16); central.writeUInt32LE(packed.length, 20); central.writeUInt32LE(size, 24);
    central.writeUInt16LE(nameBytes.length, 28); central.writeUInt32LE(offset, 42);
    directory.push(central, nameBytes);
    for (const r of record) { parts.push(r); offset += r.length; }
  }
  const dir = Buffer.concat(directory);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(files.length, 8); end.writeUInt16LE(files.length, 10); end.writeUInt32LE(dir.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...parts, dir, end]);
}

const CONTAINER = '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>' +
  '<rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>';
const xhtml = (title, body) => `<?xml version="1.0" encoding="utf-8"?>\n<!DOCTYPE html>\n<html xmlns="http://www.w3.org/1999/xhtml"><head><title>${title}</title></head>\n<body>${body}</body></html>`;

/** A modern (EPUB 3) book: a contents page, a title page it does not list, a picture, a chapter in two files. */
function epub3(extra = []) {
  return zip([
    ['mimetype', 'application/epub+zip', { store: true }],
    ['META-INF/container.xml', CONTAINER],
    ['OEBPS/content.opf', `<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>The Lighthouse Keeper</dc:title><dc:creator>A. Writer</dc:creator><dc:creator>B. Other</dc:creator>
    <dc:description>&lt;p&gt;A keeper, a storm, &lt;i&gt;and&lt;/i&gt; a visitor.&lt;/p&gt;</dc:description>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="cover" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
    <item id="titlepage" href="text/title.xhtml" media-type="application/xhtml+xml"/>
    <item id="c1" href="text/ch%201.xhtml" media-type="application/xhtml+xml"/>
    <item id="c1b" href="text/ch1_split.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
    <item id="notes" href="text/notes.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine><itemref idref="titlepage"/><itemref idref="c1"/><itemref idref="c1b"/><itemref idref="c2"/><itemref idref="notes" linear="no"/></spine>
</package>`],
    ['OEBPS/nav.xhtml', xhtml('Contents', `<nav xmlns:epub="http://www.idpf.org/2007/ops" epub:type="toc"><ol>
      <li><a href="text/ch%201.xhtml">Chapter One: The Lamp</a></li><li><a href="text/ch2.xhtml#start">Chapter Two: The Storm</a></li></ol></nav>
      <nav xmlns:epub="http://www.idpf.org/2007/ops" epub:type="landmarks"><ol><li><a href="text/title.xhtml">Start</a></li></ol></nav>`)],
    ['OEBPS/images/cover.jpg', Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]), { store: true }],
    ['OEBPS/text/title.xhtml', xhtml('The Lighthouse Keeper', '<h1>The Lighthouse Keeper</h1><p>by A. Writer</p>')],
    ['OEBPS/text/ch 1.xhtml', xhtml('Chapter One', '<h1>Chapter One</h1><h2>The Lamp</h2><p>The lamp had not been lit in <em>forty</em> years.</p>' +
      '<script>document.title = "ran a script"</script><p onclick="alert(1)">Nobody minded.</p>'), { descriptor: true }],
    ['OEBPS/text/ch1_split.xhtml', xhtml('Chapter One', '<p>Until the night the boats came back.</p><h2>A heading inside the chapter</h2><p>She climbed the stairs.</p>')],
    // not well-formed XML (&nbsp; with no DTD, and a short-form empty title): read with the forgiving parser
    ['OEBPS/text/ch2.xhtml', '<html xmlns="http://www.w3.org/1999/xhtml"><head><title/></head><body><p>Left over from the chapter before.</p>' +
      '<h1 id="start">Chapter Two: The Storm</h1><p>Wind&nbsp;first, then rain.</p></body></html>'],
    ['OEBPS/text/notes.xhtml', xhtml('Notes', '<p>A footnote that is not part of the reading order.</p>')],
    ...extra
  ]);
}

/** An older (EPUB 2) book: its contents are in an "ncx" file, and both chapters live in one page. */
function epub2() {
  return zip([
    ['mimetype', 'application/epub+zip', { store: true }],
    ['META-INF/container.xml', CONTAINER],
    ['OEBPS/content.opf', `<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Two Tales</dc:title></metadata>
  <manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="all" href="book.html" media-type="application/xhtml+xml"/></manifest>
  <spine toc="ncx"><itemref idref="all"/></spine></package>`],
    ['OEBPS/toc.ncx', `<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
      <navPoint id="a" playOrder="1"><navLabel><text>The First Tale</text></navLabel><content src="book.html#one"/></navPoint>
      <navPoint id="b" playOrder="2"><navLabel><text>The Second Tale</text></navLabel><content src="book.html#two"/></navPoint></navMap></ncx>`],
    ['OEBPS/book.html', xhtml('Two Tales', '<p>Printed in a hurry.</p><a id="one"></a><h2>The First Tale</h2><p>Once.</p><div id="two"><h2>The Second Tale</h2><p>Twice.</p></div>')]
  ]);
}

/** A book with no contents list at all: every page is a chapter. */
function epubBare() {
  return zip([
    ['META-INF/container.xml', CONTAINER.replace('OEBPS/content.opf', 'book.opf')],
    ['book.opf', `<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata/>
      <manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest>
      <spine><itemref idref="a"/><itemref idref="b"/></spine></package>`],
    ['a.xhtml', xhtml('Opening', '<h2>Morning</h2><p>Tea.</p><h2>Still morning</h2><p>More tea.</p>')],
    ['b.xhtml', xhtml('Evening', '<p>No heading here.</p>')]
  ]);
}

const encryption = (uri) => `<?xml version="1.0"?><encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
  <enc:EncryptedData><enc:CipherData><enc:CipherReference URI="${uri}"/></enc:CipherData></enc:EncryptedData></encryption>`;

module.exports = { wip, oneShot, zip, epub3, epub2, epubBare, encryption, CONTAINER, xhtml };
