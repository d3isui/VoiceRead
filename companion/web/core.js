/*
 * VoiceRead web reader: the parts that need no browser window.
 *
 * Turning a saved page or pasted text into chapters, splitting chapters into the pieces that are
 * spoken one at a time, pronunciation fixes, and WAV encoding. Kept apart from app.js so these
 * rules can be tested on their own (see companion/web-tests).
 *
 * Book text is only ever read as text here. Nothing from an imported page is run or shown as HTML.
 */
(function (root, factory) {
  'use strict';
  var api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.VRCore = api;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  // ---------------------------------------------------------------- text helpers

  function squash(text) {
    return String(text == null ? '' : text).replace(/\s+/g, ' ').trim();
  }

  function hash(text) {
    // FNV-1a, 32 bit, as 8 hex digits: names for voices and keys for audio that is already made
    var h = 0x811c9dc5;
    for (var i = 0; i < text.length; i++) {
      h ^= text.charCodeAt(i);
      h = Math.imul(h, 0x01000193) >>> 0;
    }
    return ('0000000' + h.toString(16)).slice(-8);
  }

  // ---------------------------------------------------------------- sentence splitting
  // The same rules as the phone app (SentenceSplitter.latinSentences / splitLatin).

  var ABBREVIATIONS = new Set(('mr mrs ms dr st jr sr prof rev hon gen col capt lt sgt cpl maj cmdr gov sen rep pres supt ' +
    'messrs mme mlle vs etc no vol fig ch pp ed eds est approx inc ltd co corp dept ave blvd rd mt ft e.g i.e a.m p.m cf viz').split(' '));
  var CLOSERS = new Set(['"', "'", '\u201d', '\u2019', ')', ']', '\u00bb']);
  var MAX_SEGMENT = 180;
  var MIN_SEGMENT = 24;

  function isEnder(ch) { return ch === '.' || ch === '!' || ch === '?' || ch === '\u2026'; }
  function isSpace(ch) { return /\s/.test(ch); }
  function isWordChar(ch) { return /[\p{L}\p{N}]/u.test(ch); }
  function isLower(ch) { return ch !== ch.toUpperCase() && ch === ch.toLowerCase(); }

  /** A full stop ends a sentence only after white space, and not after "Mr.", an initial or inside "3.5". */
  function sentences(text) {
    var out = [];
    var n = text.length;
    var start = 0;
    var i = 0;
    while (i < n) {
      var ch = text[i];
      if (isEnder(ch)) {
        var j = i + 1;
        while (j < n && isEnder(text[j])) j++;
        while (j < n && CLOSERS.has(text[j])) j++;
        var atEnd = j >= n;
        if (atEnd || isSpace(text[j])) {
          var k = j;
          while (k < n && isSpace(text[k])) k++;
          var boundary = true;
          if (ch === '.' && j === i + 1) {
            var w = i;
            while (w > start && (isWordChar(text[w - 1]) || text[w - 1] === '.')) w--;
            var word = text.slice(w, i).toLowerCase();
            if (ABBREVIATIONS.has(word)) boundary = false;
            if (word.length === 1 && /\p{L}/u.test(word) && word !== 'i' && word !== 'a') boundary = false;
          }
          // an ellipsis followed by a lower-case word carries the sentence on
          if (boundary && k < n && isLower(text[k])) boundary = false;
          if (boundary) {
            var sentence = text.slice(start, j).trim();
            if (sentence) out.push(sentence);
            start = k;
            i = k;
            continue;
          }
        }
        i = j;
        continue;
      }
      i++;
    }
    var tail = text.slice(Math.min(start, n)).trim();
    if (tail) out.push(tail);
    return out;
  }

  var CLAUSE_BREAK = /(?<=[,;:\u2014\u2013])\s+|\s+(?=[\u2014\u2013(])/;

  /** One paragraph as the pieces that are spoken one at a time: whole sentences, none longer than maxChars. */
  function splitForSpeech(paragraph, maxChars) {
    maxChars = maxChars || MAX_SEGMENT;
    var cleaned = squash(paragraph);
    if (!cleaned) return [];
    if (cleaned.length <= maxChars) return [cleaned];

    var pieces = [];
    sentences(cleaned).forEach(function (sentence) {
      if (sentence.length <= maxChars) { pieces.push(sentence); return; }
      var clauseBuf = '';
      sentence.split(CLAUSE_BREAK).map(function (c) { return c.trim(); }).filter(Boolean).forEach(function (clause) {
        if (clause.length > maxChars) {
          if (clauseBuf) { pieces.push(clauseBuf); clauseBuf = ''; }
          var wordBuf = '';
          clause.split(' ').forEach(function (word) {
            if (wordBuf && wordBuf.length + 1 + word.length > maxChars) { pieces.push(wordBuf); wordBuf = ''; }
            wordBuf = wordBuf ? wordBuf + ' ' + word : word;
          });
          if (wordBuf) pieces.push(wordBuf);
        } else if (!clauseBuf) {
          clauseBuf = clause;
        } else if (clauseBuf.length + 1 + clause.length <= maxChars) {
          clauseBuf += ' ' + clause;
        } else {
          pieces.push(clauseBuf);
          clauseBuf = clause;
        }
      });
      if (clauseBuf) pieces.push(clauseBuf);
    });

    // very short pieces ("Yes." "No!") join a neighbour so the audio is not choppy
    var result = [];
    pieces.forEach(function (piece) {
      var last = result.length ? result[result.length - 1] : null;
      if (last !== null && (piece.length < MIN_SEGMENT || last.length < MIN_SEGMENT) && last.length + 1 + piece.length <= maxChars) {
        result[result.length - 1] = last + ' ' + piece;
      } else {
        result.push(piece);
      }
    });
    return result;
  }

  /** The cap on generated audio for one piece, as the phone app works it out (12 tokens a second). */
  function estimateMaxTokens(text) {
    var estSec = text.length / 12.0;
    var maxSec = Math.min(35, Math.max(10, estSec * 2.5 + 3));
    return Math.floor(maxSec * 12);
  }

  /**
   * A chapter as a flat list of spoken pieces. Each knows its paragraph, so the page can lay the
   * text out in paragraphs and still highlight piece by piece. The chapter title is spoken first.
   */
  function chapterPieces(chapter) {
    var out = [];
    if (chapter.title) out.push({ text: chapter.title, para: -1 });
    chapter.paragraphs.forEach(function (p, index) {
      splitForSpeech(p).forEach(function (piece) { out.push({ text: piece, para: index }); });
    });
    return out;
  }

  // ---------------------------------------------------------------- reading a saved page
  // `doc` is a parsed, inert document (DOMParser in the browser). Only text is taken from it.

  var SKIP = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE', 'HEAD', 'TITLE', 'IFRAME', 'OBJECT', 'SVG', 'MATH', 'NAV', 'FORM', 'BUTTON', 'SELECT', 'TEXTAREA']);
  var BLOCK = new Set(['P', 'DIV', 'BLOCKQUOTE', 'LI', 'UL', 'OL', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'SECTION', 'ARTICLE', 'TABLE',
    'TR', 'TD', 'TH', 'PRE', 'DL', 'DT', 'DD', 'FIGURE', 'FIGCAPTION', 'CENTER', 'HEADER', 'FOOTER', 'ASIDE', 'MAIN', 'HR', 'DETAILS', 'SUMMARY', 'ADDRESS']);

  /**
   * Walks an element and reports text in reading order. onText(paragraph) is called for each block
   * of text; onHeading(text, level) for h1 and h2 when the caller asks for headings; onMark(id)
   * when an element whose id is in `marks` is reached.
   */
  function walk(node, onText, onHeading, marks, onMark) {
    var buffer = '';
    function flush() {
      var text = squash(buffer);
      buffer = '';
      if (text) onText(text);
    }
    function visit(el) {
      for (var child = el.firstChild; child; child = child.nextSibling) {
        if (child.nodeType === 3) { buffer += child.nodeValue; continue; }
        if (child.nodeType !== 1) continue;
        var tag = child.tagName.toUpperCase();
        if (SKIP.has(tag)) continue;
        if (marks) {
          var mark = child.getAttribute('id') || (tag === 'A' ? child.getAttribute('name') : '');
          if (mark && marks.has(mark)) { flush(); onMark(mark); }
        }
        if (tag === 'BR') { buffer += ' '; continue; }
        if (onHeading && (tag === 'H1' || tag === 'H2')) {
          flush();
          var heading = squash(child.textContent);
          if (heading) onHeading(heading, tag === 'H1' ? 1 : 2);
          continue;
        }
        if (BLOCK.has(tag)) { flush(); visit(child); flush(); } else { visit(child); }
      }
    }
    visit(node);
    flush();
  }

  function paragraphsOf(el) {
    var out = [];
    walk(el, function (p) { out.push(p); }, null);
    return out;
  }

  function childElements(el) {
    var out = [];
    for (var c = el.firstChild; c; c = c.nextSibling) if (c.nodeType === 1) out.push(c);
    return out;
  }
  function hasClass(el, name) {
    return (' ' + (el.getAttribute('class') || '') + ' ').indexOf(' ' + name + ' ') >= 0;
  }
  function firstChildTag(el, tag) {
    return childElements(el).find(function (c) { return c.tagName.toUpperCase() === tag; }) || null;
  }

  /**
   * Chapters of an Archive of Our Own download, following the archive's own download template:
   * each chapter of a multi-chapter work opens with a "meta group" block holding its heading, the
   * story text sits in a "userstuff" block, and notes sit in "meta" blocks, which are left out.
   * A one-chapter work has one hidden heading and one text block.
   */
  function ao3Chapters(box, workTitle) {
    var chapters = [];
    var current = null;
    childElements(box).forEach(function (el) {
      var tag = el.tagName.toUpperCase();
      if (hasClass(el, 'meta')) {
        var heading = firstChildTag(el, 'H2');
        if (heading) {
          current = { title: squash(heading.textContent) || 'Chapter ' + (chapters.length + 1), paragraphs: [] };
          chapters.push(current);
        }
        return; // chapter notes and end notes are not story text
      }
      if (tag === 'H2' && hasClass(el, 'toc-heading')) return;
      if (!current) { current = { title: workTitle, paragraphs: [] }; chapters.push(current); }
      paragraphsOf(el).forEach(function (p) { current.paragraphs.push(p); });
    });
    // text placed straight inside the chapters block, outside any element
    if (!chapters.length) {
      var loose = paragraphsOf(box);
      if (loose.length) chapters.push({ title: workTitle, paragraphs: loose });
    }
    return chapters.filter(function (c) { return c.paragraphs.length > 0; });
  }

  function listItems(dd) {
    var links = Array.prototype.slice.call(dd.getElementsByTagName('a')).map(function (a) { return squash(a.textContent); }).filter(Boolean);
    var all = links.length ? links : squash(dd.textContent).split(', ').map(function (s) { return s.trim(); }).filter(Boolean);
    var seen = new Set();
    return all.filter(function (x) { if (seen.has(x)) return false; seen.add(x); return true; }).slice(0, 60).map(function (x) { return x.slice(0, 120); });
  }
  function digits(text) {
    var d = String(text).replace(/\D/g, '').slice(0, 9);
    return d ? parseInt(d, 10) : 0;
  }

  /** The tags and numbers AO3 writes at the top of a download, or null when the page has none. */
  function ao3Details(doc) {
    var preface = doc.getElementById('preface');
    if (!preface || !doc.getElementById('chapters')) return null;
    var dl = Array.prototype.slice.call(preface.getElementsByTagName('dl')).find(function (d) { return hasClass(d, 'tags'); });
    if (!dl) return null;
    var d = {
      workId: '', rating: '', warnings: [], categories: [], fandoms: [], relationships: [], characters: [], tags: [],
      language: '', series: [], published: '', updated: '', words: 0, chaptersPosted: 0, chaptersPlanned: 0
    };
    // only the "Posted originally ... at" line counts: later links can point at other works
    var message = Array.prototype.slice.call(preface.getElementsByTagName('p')).find(function (p) { return hasClass(p, 'message'); });
    if (message) {
      Array.prototype.slice.call(message.getElementsByTagName('a')).some(function (a) {
        var m = /^https?:\/\/(?:www\.)?(?:archiveofourown\.org|archiveofourown\.com|ao3\.org)\/works\/(\d{1,12})\b/i.exec(a.getAttribute('href') || '');
        if (m) d.workId = m[1];
        return !!m;
      });
    }
    var seen = false;
    var kids = childElements(dl);
    for (var i = 0; i + 1 < kids.length; i++) {
      if (kids[i].tagName.toUpperCase() !== 'DT' || kids[i + 1].tagName.toUpperCase() !== 'DD') continue;
      var label = squash(kids[i].textContent).toLowerCase().replace(/:$/, '').trim();
      var dd = kids[i + 1];
      if (label.indexOf('rating') === 0) d.rating = listItems(dd).join(', ');
      else if (label.indexOf('archive warning') === 0) d.warnings = listItems(dd);
      else if (label.indexOf('categor') === 0) d.categories = listItems(dd);
      else if (label.indexOf('fandom') === 0) d.fandoms = listItems(dd);
      else if (label.indexOf('relationship') === 0) d.relationships = listItems(dd);
      else if (label.indexOf('character') === 0) d.characters = listItems(dd);
      else if (label.indexOf('additional tag') === 0) d.tags = listItems(dd);
      else if (label.indexOf('language') === 0) d.language = squash(dd.textContent).slice(0, 120);
      else if (label.indexOf('series') === 0) {
        // "Part 2 of <a href=".../series/123">Name</a>": the part number is the text just before each link
        var before = '';
        for (var node = dd.firstChild; node; node = node.nextSibling) {
          if (node.nodeType === 3) { before += node.nodeValue; continue; }
          if (node.nodeType === 1 && node.tagName.toUpperCase() === 'A') {
            var part = /Part\s+([\d,.]+)\s+of\s*$/i.exec(before);
            var id = /\/series\/(\d{1,12})/.exec(node.getAttribute('href') || '');
            var name = squash(node.textContent).slice(0, 120);
            if (part && id && name && digits(part[1]) > 0) d.series.push({ seriesId: id[1], name: name, part: digits(part[1]) });
            before = '';
          }
        }
      } else if (label.indexOf('stats') === 0) {
        var text = squash(dd.textContent);
        var m1 = /Published:\s*(\d{4}-\d{2}-\d{2})/i.exec(text);
        var m2 = /(?:Updated|Completed):\s*(\d{4}-\d{2}-\d{2})/i.exec(text);
        var m3 = /Words:\s*(\d[\d,.\u00a0 ]*)/i.exec(text);
        var m4 = /Chapters:\s*(\d[\d,.]*)\s*\/\s*(\d[\d,.]*|\?)/i.exec(text);
        d.published = m1 ? m1[1] : '';
        d.updated = m2 ? m2[1] : '';
        d.words = m3 ? digits(m3[1]) : 0;
        d.chaptersPosted = m4 ? digits(m4[1]) : 0;
        d.chaptersPlanned = m4 && m4[2] !== '?' ? digits(m4[2]) : 0;
      } else continue;
      seen = true;
    }
    return seen ? d : null;
  }

  /** "Complete, 12/12" or "In progress, 12/?"; empty when the file gave no chapter count. */
  function statusLine(details) {
    if (!details || !details.chaptersPosted) return '';
    var complete = details.chaptersPlanned > 0 && details.chaptersPosted >= details.chaptersPlanned;
    return (complete ? 'Complete' : 'In progress') + ', ' + details.chaptersPosted + '/' + (details.chaptersPlanned > 0 ? details.chaptersPlanned : '?');
  }

  /** The series page on AO3, built from the number alone so it can only point at the archive. */
  function seriesUrl(seriesId) {
    return 'https://archiveofourown.org/series/' + String(seriesId).replace(/\D/g, '');
  }

  /**
   * A saved web page as a book: { title, author, summary, chapters: [{ title, paragraphs }], details }.
   * Throws an Error with a message for the reader when the page holds no text.
   */
  function bookFromDocument(doc, fallbackTitle) {
    var box = doc.getElementById('chapters');
    var preface = doc.getElementById('preface');
    var pageTitle = squash(doc.title || '');
    var title, author = '', summary = '', chapters;

    if (box) {
      var h1 = preface ? preface.getElementsByTagName('h1')[0] : null;
      title = (h1 && squash(h1.textContent)) || pageTitle.split(' - ')[0].trim() || fallbackTitle || 'Untitled';
      if (preface) {
        var authors = Array.prototype.slice.call(preface.getElementsByTagName('a'))
          .filter(function (a) { return (a.getAttribute('rel') || '').toLowerCase() === 'author'; })
          .map(function (a) { return squash(a.textContent); }).filter(Boolean);
        var byline = Array.prototype.slice.call(preface.getElementsByTagName('div')).find(function (x) { return hasClass(x, 'byline'); });
        author = authors.length ? Array.from(new Set(authors)).join(', ') : (byline ? squash(byline.textContent).replace(/^by\s+/i, '') : '');
        var ps = Array.prototype.slice.call(preface.getElementsByTagName('p'));
        var label = ps.find(function (p) { return squash(p.textContent) === 'Summary'; });
        var next = label ? label.nextElementSibling : null;
        if (next && next.tagName.toUpperCase() === 'BLOCKQUOTE') summary = squash(next.textContent).slice(0, 300);
      }
      chapters = ao3Chapters(box, title);
    } else {
      // an ordinary page: split at its h1 and h2 headings; without any, it is one chapter
      var body = doc.body || doc.documentElement;
      var firstH1 = doc.getElementsByTagName('h1')[0];
      title = pageTitle || (firstH1 && squash(firstH1.textContent)) || fallbackTitle || 'Untitled';
      var meta = Array.prototype.slice.call(doc.getElementsByTagName('meta')).find(function (m) { return (m.getAttribute('name') || '').toLowerCase() === 'author'; });
      author = meta ? squash(meta.getAttribute('content')) : '';
      chapters = [];
      var current = { title: title, paragraphs: [] };
      walk(body, function (p) { current.paragraphs.push(p); }, function (heading) {
        if (current.paragraphs.length) chapters.push(current);
        current = { title: heading, paragraphs: [] };
      });
      if (current.paragraphs.length) chapters.push(current);
    }
    if (!chapters.length) throw new Error('No readable text was found in that file.');
    return { title: title, author: author || 'Unknown author', summary: summary, chapters: chapters, details: box ? ao3Details(doc) : null };
  }

  // ---------------------------------------------------------------- EPUB
  // An EPUB is a ZIP archive of XHTML pages with a table of contents. Only the pages' text is read:
  // pictures, styles and fonts are never unpacked.

  var EPUB_LIMITS = { entries: 20000, page: 16 * 1024 * 1024, text: 80 * 1024 * 1024, directory: 8 * 1024 * 1024 };

  function u16(b, at) { return b[at] | (b[at + 1] << 8); }
  function u32(b, at) { return (b[at] | (b[at + 1] << 8) | (b[at + 2] << 16) | (b[at + 3] << 24)) >>> 0; }

  /** Something bytes can be read from in pieces: { size, read(start, end) -> Promise<Uint8Array> }. */
  function bytesSource(data) {
    var bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
    return { size: bytes.length, read: function (start, end) { return Promise.resolve(bytes.subarray(start, end)); } };
  }
  function fileSource(file) {
    return { size: file.size, read: function (start, end) { return file.slice(start, end).arrayBuffer().then(function (b) { return new Uint8Array(b); }); } };
  }

  /** The list of files in a ZIP archive, read from the directory at its end. */
  function zipDirectory(source) {
    var notZip = new Error('That file is not an EPUB this page can open.');
    if (source.size < 22) return Promise.reject(notZip);
    var tailStart = Math.max(0, source.size - 65557);
    return source.read(tailStart, source.size).then(function (tail) {
      var at = -1;
      for (var i = tail.length - 22; i >= 0; i--) {
        if (tail[i] === 0x50 && tail[i + 1] === 0x4b && tail[i + 2] === 0x05 && tail[i + 3] === 0x06) { at = i; break; }
      }
      if (at < 0) throw notZip;
      var count = u16(tail, at + 10), size = u32(tail, at + 12), offset = u32(tail, at + 16);
      if (count === 0xffff || offset === 0xffffffff) throw new Error('That EPUB is too large for this page.');
      if (count > EPUB_LIMITS.entries || size > EPUB_LIMITS.directory || offset + size > source.size) throw notZip;
      return source.read(offset, offset + size).then(function (dir) {
        var decoder = new TextDecoder('utf-8');
        var entries = new Map();
        var p = 0;
        for (var n = 0; n < count; n++) {
          if (p + 46 > dir.length || u32(dir, p) !== 0x02014b50) throw notZip;
          var nameLength = u16(dir, p + 28), extraLength = u16(dir, p + 30), commentLength = u16(dir, p + 32);
          var name = decoder.decode(dir.subarray(p + 46, p + 46 + nameLength));
          entries.set(name, { name: name, flags: u16(dir, p + 8), method: u16(dir, p + 10), packed: u32(dir, p + 20), size: u32(dir, p + 24), offset: u32(dir, p + 42) });
          p += 46 + nameLength + extraLength + commentLength;
        }
        return entries;
      });
    });
  }

  /** Unpacks "deflate" data, refusing to produce more than `limit` bytes. */
  function inflateRaw(packed, limit) {
    if (typeof DecompressionStream === 'undefined') {
      return Promise.reject(new Error('This browser is too old to open EPUB files. Use a current browser, or an HTML or text file.'));
    }
    var reader = new Blob([packed]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
    var chunks = [], total = 0;
    function pump() {
      return reader.read().then(function (step) {
        if (step.done) return;
        total += step.value.length;
        if (total > limit) { reader.cancel().catch(function () {}); throw new Error('That EPUB has a page too large to read.'); }
        chunks.push(step.value);
        return pump();
      });
    }
    return pump().then(function () {
      var out = new Uint8Array(total), at = 0;
      chunks.forEach(function (c) { out.set(c, at); at += c.length; });
      return out;
    });
  }

  function zipRead(source, entry, limit) {
    var damaged = new Error('That EPUB is damaged and could not be read.');
    if (entry.flags & 1) return Promise.reject(new Error('That EPUB is locked with a password.'));
    if (entry.size > limit || entry.packed > limit) return Promise.reject(new Error('That EPUB has a page too large to read.'));
    if (entry.offset + 30 > source.size) return Promise.reject(damaged);
    return source.read(entry.offset, entry.offset + 30).then(function (head) {
      if (u32(head, 0) !== 0x04034b50) throw damaged;
      var start = entry.offset + 30 + u16(head, 26) + u16(head, 28);
      if (start + entry.packed > source.size) throw damaged;
      return source.read(start, start + entry.packed);
    }).then(function (packed) {
      if (entry.method === 0) return packed;
      if (entry.method === 8) return inflateRaw(packed, limit).catch(function (e) { throw /too large|too old/.test(e.message) ? e : damaged; });
      throw new Error('That EPUB is packed in a way this page cannot read.');
    });
  }

  function decodeText(bytes) {
    if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) return new TextDecoder('utf-16le').decode(bytes);
    if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) return new TextDecoder('utf-16be').decode(bytes);
    return new TextDecoder('utf-8').decode(bytes);
  }

  /** "OEBPS/text/../toc.ncx" -> "OEBPS/toc.ncx"; a link is taken relative to the folder of the file it is in. */
  function zipPath(fromFile, link) {
    var clean = String(link || '').split('#')[0].split('?')[0];
    try { clean = decodeURIComponent(clean); } catch (e) { /* keep as written */ }
    var parts = fromFile.split('/').slice(0, -1);
    if (clean.charAt(0) === '/') { parts = []; }
    clean.split('/').forEach(function (part) {
      if (part === '..') parts.pop(); else if (part && part !== '.') parts.push(part);
    });
    return parts.join('/');
  }
  function fragmentOf(link) {
    var at = String(link || '').indexOf('#');
    if (at < 0) return '';
    var frag = link.slice(at + 1);
    try { return decodeURIComponent(frag); } catch (e) { return frag; }
  }
  function byLocalName(node, name) {
    return Array.prototype.slice.call(node.getElementsByTagNameNS('*', name));
  }
  function parsedOk(doc) {
    return doc && doc.documentElement && doc.getElementsByTagName('parsererror').length === 0 &&
      (doc.getElementsByTagNameNS ? doc.getElementsByTagNameNS('*', 'parsererror').length === 0 : true);
  }
  /** An XHTML page as an inert document: strict parsing first, the forgiving HTML parser when that fails. */
  function parsePage(text, parse) {
    var doc = null;
    try { doc = parse(text, 'application/xhtml+xml'); } catch (e) { doc = null; }
    if (parsedOk(doc) && byLocalName(doc, 'body').length) return doc;
    // the HTML parser does not know XML's short form for an empty element: <title/> would swallow the page
    var widened = text.replace(/<(title|script|style|textarea|a|span|div|p|i|b|em|strong|h[1-6]|section|td|li)(\s[^<>]*?)?\/>/gi, '<$1$2></$1>');
    return parse(widened, 'text/html');
  }

  /**
   * An EPUB file as a book. `source` comes from fileSource or bytesSource; `parse(text, type)` returns
   * an inert document (DOMParser in the browser). The table of contents decides where chapters begin;
   * pages it does not mention continue the chapter before them. Without one, every page that opens
   * with a heading is a chapter.
   */
  function bookFromEpub(source, parse, fallbackTitle) {
    var notEpub = new Error('That file is not an EPUB this page can open.');
    return zipDirectory(source).then(function (entries) {
      var budget = EPUB_LIMITS.text;
      function readText(path) {
        var entry = entries.get(path);
        if (!entry) return Promise.resolve(null);
        return zipRead(source, entry, EPUB_LIMITS.page).then(function (bytes) {
          budget -= bytes.length;
          if (budget < 0) throw new Error('That EPUB is too large for this page.');
          return decodeText(bytes);
        });
      }
      function readXml(path) {
        return readText(path).then(function (text) {
          if (text === null) return null;
          var doc = parse(text.replace(/^\uFEFF/, ''), 'application/xml');
          return parsedOk(doc) ? doc : null;
        });
      }

      var opfPath = '', opf = null, locked = new Set();
      return readXml('META-INF/container.xml').then(function (container) {
        var root = container ? byLocalName(container, 'rootfile').find(function (r) { return r.getAttribute('full-path'); }) : null;
        if (!root) throw notEpub;
        opfPath = root.getAttribute('full-path');
        return readXml(opfPath);
      }).then(function (doc) {
        if (!doc) throw notEpub;
        opf = doc;
        // copy protection: a list of files that are stored scrambled (fonts are often scrambled in free books too)
        return entries.has('META-INF/encryption.xml') ? readXml('META-INF/encryption.xml') : null;
      }).then(function (encryption) {
        if (encryption) byLocalName(encryption, 'CipherReference').forEach(function (c) { locked.add(zipPath('', c.getAttribute('URI'))); });

        var meta = byLocalName(opf, 'metadata')[0] || opf.documentElement;
        function first(name) {
          var el = byLocalName(meta, name).find(function (x) { return squash(x.textContent); });
          return el ? squash(el.textContent) : '';
        }
        var title = first('title') || squash(fallbackTitle) || 'Untitled';
        var authors = byLocalName(meta, 'creator').map(function (x) { return squash(x.textContent); }).filter(Boolean);
        // descriptions are often a little HTML; keep the words only
        var summary = squash(first('description').replace(/<[^>]{0,200}>/g, ' ')).slice(0, 300);

        var manifest = new Map();
        byLocalName(opf, 'item').forEach(function (item) {
          var id = item.getAttribute('id'), href = item.getAttribute('href');
          if (id && href) manifest.set(id, { path: zipPath(opfPath, href), type: (item.getAttribute('media-type') || '').toLowerCase(), properties: ' ' + (item.getAttribute('properties') || '') + ' ' });
        });
        var spineEl = byLocalName(opf, 'spine')[0];
        var pages = byLocalName(opf, 'itemref')
          .filter(function (ref) { return (ref.getAttribute('linear') || 'yes').toLowerCase() !== 'no'; })
          .map(function (ref) { return manifest.get(ref.getAttribute('idref')); })
          .filter(function (item) { return item && entries.has(item.path) && !/^image\//.test(item.type); })
          .map(function (item) { return item.path; });
        if (!pages.length) throw new Error('No readable text was found in that EPUB.');
        if (pages.some(function (path) { return locked.has(path); })) {
          throw new Error('That EPUB is copy-protected, so its text cannot be read here.');
        }

        // the table of contents: the EPUB 3 "nav" page, else the EPUB 2 "ncx" file
        var navItem = Array.from(manifest.values()).find(function (item) { return item.properties.indexOf(' nav ') >= 0; });
        var ncxItem = (spineEl && manifest.get(spineEl.getAttribute('toc'))) ||
          Array.from(manifest.values()).find(function (item) { return item.type === 'application/x-dtbncx+xml'; });
        var marks = new Map(); // page path -> [{ id, label }] in reading order ('' = the top of the page)
        function note(fromFile, link, label) {
          label = squash(label);
          if (!link || !label) return;
          var path = zipPath(fromFile, link), id = fragmentOf(link);
          if (!marks.has(path)) marks.set(path, []);
          var list = marks.get(path);
          if (!list.some(function (m) { return m.id === id; })) list.push({ id: id, label: label.slice(0, 120) });
        }
        var contents = Promise.resolve();
        if (navItem) {
          contents = readText(navItem.path).then(function (text) {
            if (text === null) return;
            var doc = parsePage(text, parse);
            var navs = byLocalName(doc, 'nav');
            var toc = navs.find(function (n) { return /\btoc\b/.test(n.getAttribute('epub:type') || n.getAttribute('type') || n.getAttribute('role') || ''); }) || navs[0];
            if (toc) byLocalName(toc, 'a').forEach(function (a) { note(navItem.path, a.getAttribute('href'), a.textContent); });
          });
        }
        contents = contents.then(function () {
          if (marks.size || !ncxItem) return;
          return readXml(ncxItem.path).then(function (ncx) {
            if (!ncx) return;
            byLocalName(ncx, 'navPoint').forEach(function (point) {
              var label = byLocalName(point, 'text')[0], content = byLocalName(point, 'content')[0];
              if (label && content) note(ncxItem.path, content.getAttribute('src'), label.textContent);
            });
          });
        });

        return contents.then(function () {
          var hasContents = pages.some(function (path) { return marks.has(path); });
          var chapters = [];
          var current = null;
          function begin(chapterTitle) {
            if (current && current.paragraphs.length) chapters.push(current);
            current = { title: chapterTitle, paragraphs: [] };
          }
          function same(a, b) {
            var x = squash(a).toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim(), y = squash(b).toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
            return x === y || (x.length > 3 && y.indexOf(x) >= 0) || (y.length > 3 && x.indexOf(y) >= 0);
          }
          var chain = Promise.resolve();
          pages.forEach(function (path) {
            chain = chain.then(function () { return readText(path); }).then(function (text) {
              if (text === null) return;
              var doc = parsePage(text.replace(/^\uFEFF/, ''), parse);
              var body = byLocalName(doc, 'body')[0] || doc.body || doc.documentElement;
              var here = marks.get(path) || [];
              var labels = new Map(here.map(function (m) { return [m.id, m.label]; }));
              // Without a contents list every page is a chapter, named by the heading it opens with.
              var fresh = !hasContents;
              var pageName = squash(doc.title || '');
              function open(name) {
                fresh = false;
                begin(name || (pageName && !same(pageName, title) && pageName.length <= 120 ? pageName : 'Section ' + (chapters.length + (current && current.paragraphs.length ? 2 : 1))));
              }
              // the contents list points at the top of this page: a chapter starts here
              if (labels.has('')) begin(labels.get(''));
              else if (body.getAttribute && labels.has(body.getAttribute('id') || '\u0000')) begin(labels.get(body.getAttribute('id')));
              walk(body, function (paragraph) {
                if (fresh) open('');
                if (!current) begin(title);
                current.paragraphs.push(paragraph);
              }, function (heading) {
                if (fresh) { open(heading.slice(0, 120)); return; }
                // a heading that only repeats the chapter's name is not read twice
                if (current && !current.paragraphs.length && same(heading, current.title)) return;
                if (!current) begin(heading.slice(0, 120)); else current.paragraphs.push(heading);
              }, new Set(here.map(function (m) { return m.id; }).filter(Boolean)), function (id) {
                // the contents list points at this spot inside the page
                begin(labels.get(id));
              });
            });
          });
          return chain.then(function () {
            if (current && current.paragraphs.length) chapters.push(current);
            if (!chapters.length) throw new Error('No readable text was found in that EPUB.');
            return { title: title, author: authors.length ? Array.from(new Set(authors)).join(', ') : 'Unknown author', summary: summary, chapters: chapters, details: null };
          });
        });
      });
    });
  }

  // ---------------------------------------------------------------- plain text

  var TEXT_HEADING = /^\s*(?:(?:chapter|part|book|act|episode)\s+(?:\d{1,4}|[ivxlcdm]{1,8}|[a-z]+(?:[- ][a-z]+)?)\b.{0,80}|prologue|epilogue|interlude|afterword|foreword)\s*[:.\-\u2013\u2014]?.{0,80}$/i;

  /** Pasted or plain text as a book. Blank lines separate paragraphs; "Chapter 3" style lines start chapters. */
  function bookFromText(text, title) {
    var body = String(text || '').replace(/\r\n?/g, '\n').replace(/\u00a0/g, ' ').trim();
    if (!body) throw new Error('There is no text to import.');
    var lines = body.split('\n');
    var name = squash(title) || squash(lines[0]).slice(0, 60) || 'Pasted text';
    var hasBlankLines = /\n[ \t]*\n/.test(body);
    var chapters = [];
    var current = { title: name, paragraphs: [] };
    var block = [];
    function endBlock() {
      if (block.length) { current.paragraphs.push(squash(block.join(' '))); block = []; }
    }
    lines.forEach(function (raw) {
      var line = raw.trim();
      if (!line) { endBlock(); return; }
      if (line.length <= 90 && TEXT_HEADING.test(line)) {
        endBlock();
        if (current.paragraphs.length) chapters.push(current);
        current = { title: squash(line), paragraphs: [] };
        return;
      }
      block.push(line);
      if (!hasBlankLines) endBlock(); // no blank lines anywhere: every line is its own paragraph
    });
    endBlock();
    if (current.paragraphs.length) chapters.push(current);
    // a title line on its own above the first chapter heading is the title, not a chapter
    if (chapters.length > 1 && chapters[0].paragraphs.length === 1 && chapters[0].paragraphs[0] === name) chapters.shift();
    if (!chapters.length) throw new Error('There is no text to import.');
    return { title: name, author: 'Unknown author', summary: '', chapters: chapters, details: null };
  }

  // ---------------------------------------------------------------- pronunciation fixes
  // The same rules as the phone app (PronunciationRules).

  function isAllCaps(word) {
    var letters = (word.match(/\p{L}/gu) || []);
    return letters.length >= 2 && letters.every(function (c) { return c === c.toUpperCase() && c !== c.toLowerCase(); });
  }
  function escapeRegex(text) { return text.replace(/[.*+?^${}()|[\]\\\/-]/g, '\\$&'); }

  /** rules: [{ word, sayAs }]. Returns a function text -> text as the voice should say it. */
  function pronouncer(rules) {
    var exact = new Map();
    var anyCase = new Map();
    (rules || []).forEach(function (rule) {
      var word = squash(rule.word).slice(0, 80);
      var sayAs = squash(rule.sayAs).slice(0, 80);
      if (!word || !sayAs) return;
      if (isAllCaps(word)) { if (!exact.has(word)) exact.set(word, sayAs); }
      else if (!anyCase.has(word.toLowerCase())) anyCase.set(word.toLowerCase(), sayAs);
    });
    var words = Array.from(exact.keys()).concat(Array.from(anyCase.keys()));
    if (!words.length) return function (text) { return text; };
    words.sort(function (a, b) { return b.length - a.length || (a < b ? -1 : 1); });
    // whole words and phrases only: not directly after or before a letter or digit
    var pattern = new RegExp('(?<![\\p{L}\\p{N}])(?:' + words.map(escapeRegex).join('|') + ')(?![\\p{L}\\p{N}])', 'giu');
    return function (text) {
      return text.replace(pattern, function (found) {
        if (exact.has(found)) return exact.get(found);
        var lower = found.toLowerCase();
        return anyCase.has(lower) ? anyCase.get(lower) : found;
      });
    };
  }

  // ---------------------------------------------------------------- WAV

  /** Mono float samples as a 16-bit WAV file (ArrayBuffer). */
  function encodeWav(samples, sampleRate) {
    var buffer = new ArrayBuffer(44 + samples.length * 2);
    var view = new DataView(buffer);
    function tag(at, text) { for (var i = 0; i < 4; i++) view.setUint8(at + i, text.charCodeAt(i)); }
    tag(0, 'RIFF'); view.setUint32(4, 36 + samples.length * 2, true); tag(8, 'WAVE');
    tag(12, 'fmt '); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
    view.setUint32(24, sampleRate, true); view.setUint32(28, sampleRate * 2, true); view.setUint16(32, 2, true); view.setUint16(34, 16, true);
    tag(36, 'data'); view.setUint32(40, samples.length * 2, true);
    for (var i = 0; i < samples.length; i++) {
      var v = samples[i];
      if (!(v === v)) v = 0;
      v = Math.max(-1, Math.min(1, v));
      view.setInt16(44 + i * 2, Math.round(v * 32767), true);
    }
    return buffer;
  }

  /** { sampleRate, channels, seconds } read from a WAV header, or null when it is not a WAV file. */
  function wavInfo(buffer) {
    var bytes = new Uint8Array(buffer);
    if (bytes.length < 44) return null;
    var view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    function tag(at) { return String.fromCharCode(bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]); }
    if (tag(0) !== 'RIFF' || tag(8) !== 'WAVE') return null;
    var pos = 12, rate = 0, channels = 0, bits = 0;
    while (pos + 8 <= bytes.length) {
      var id = tag(pos);
      var size = view.getUint32(pos + 4, true);
      var body = pos + 8;
      if (id === 'fmt ' && body + 16 <= bytes.length) {
        channels = view.getUint16(body + 2, true); rate = view.getUint32(body + 4, true); bits = view.getUint16(body + 14, true);
      } else if (id === 'data') {
        var available = Math.min(size, bytes.length - body);
        if (!rate || !channels || !bits || available <= 0) return null;
        return { sampleRate: rate, channels: channels, seconds: available / (rate * channels * (bits / 8)) };
      }
      pos = body + size + (size & 1);
    }
    return null;
  }

  /** Cuts silence from both ends and keeps at most maxSeconds: what a voice clip should be. */
  function trimClip(samples, sampleRate, maxSeconds) {
    var threshold = 0.01;
    var first = 0;
    var last = samples.length - 1;
    while (first < samples.length && Math.abs(samples[first]) < threshold) first++;
    while (last > first && Math.abs(samples[last]) < threshold) last--;
    if (first >= samples.length) return new Float32Array(0);
    var pad = Math.floor(sampleRate * 0.15);
    first = Math.max(0, first - pad);
    last = Math.min(samples.length - 1, last + pad);
    var length = Math.min(last - first + 1, Math.floor(maxSeconds * sampleRate));
    return samples.slice(first, first + length);
  }

  // ---------------------------------------------------------------- described voices

  var VOICE_PRESETS = [
    { label: 'Woman, American', description: 'A woman in her thirties with a General American accent. Warm, clear, mid-pitched voice. Calm, steady audiobook narration with natural expression.' },
    { label: 'Man, American', description: 'A man in his forties with a General American accent. Deep, relaxed, friendly baritone. Calm, steady audiobook narration with natural expression.' },
    { label: 'Woman, British', description: 'A woman in her forties with a southern English British accent. Smooth, refined, gentle voice. Measured, expressive audiobook narration.' },
    { label: 'Man, British', description: 'A man in his fifties with a southern English British accent. Rich, warm baritone with crisp diction. Measured, expressive audiobook narration.' },
    { label: 'Young woman', description: 'A young woman in her early twenties with an American accent. Bright, lively, expressive voice with a light, quick delivery.' },
    { label: 'Young man', description: 'A young man in his early twenties with an American accent. Light, energetic tenor, casual and friendly.' },
    { label: 'Older woman', description: 'An elderly woman with a soft, slightly husky, grandmotherly voice, speaking slowly and warmly.' },
    { label: 'Older man', description: 'An elderly man with a low, gravelly, kindly voice and a slow, deliberate storytelling pace.' }
  ];

  // What a described voice says for its reference clip. Known words let the PC clone with a transcript.
  var REFERENCE_TEXT = 'The morning ferry was nearly empty, so I took a seat by the window and watched the harbour slide past. ' +
    "Where was I going, exactly? I still wasn't sure. But for the first time in weeks, I felt ready to find out.";

  return {
    squash: squash, hash: hash,
    sentences: sentences, splitForSpeech: splitForSpeech, estimateMaxTokens: estimateMaxTokens, chapterPieces: chapterPieces,
    bookFromDocument: bookFromDocument, bookFromText: bookFromText, bookFromEpub: bookFromEpub, fileSource: fileSource, bytesSource: bytesSource,
    ao3Details: ao3Details, statusLine: statusLine, seriesUrl: seriesUrl,
    pronouncer: pronouncer, isAllCaps: isAllCaps,
    encodeWav: encodeWav, wavInfo: wavInfo, trimClip: trimClip,
    VOICE_PRESETS: VOICE_PRESETS, REFERENCE_TEXT: REFERENCE_TEXT, MAX_SEGMENT: MAX_SEGMENT
  };
});
