/*
 * VoiceRead web reader: the page itself.
 *
 * Stories and voices are kept in this browser (IndexedDB). The PC companion that serves this page
 * makes the speech; every request to it carries the pairing code. Story text is only ever put on
 * the page as plain text, never as HTML.
 */
(function () {
  'use strict';

  var C = window.VRCore;
  var app = document.getElementById('app');
  var audio = document.getElementById('player');
  var storyFile = document.getElementById('story-file');
  var clipFile = document.getElementById('clip-file');

  var SPEEDS = [0.75, 0.9, 1, 1.1, 1.25, 1.5, 1.75, 2];
  var MAX_STORY_BYTES = 60 * 1024 * 1024;
  var MAX_EPUB_BYTES = 1024 * 1024 * 1024; // only an EPUB's text is unpacked, so its pictures cost nothing
  var MAX_CLIP_SECONDS = 30;
  var MIN_CLIP_SECONDS = 3;

  // ------------------------------------------------------------------ small helpers

  /** h('button', { class: 'primary', onclick: fn }, 'Label'): children that are strings become text. */
  function h(tag, props) {
    var el = document.createElement(tag);
    if (props) {
      Object.keys(props).forEach(function (key) {
        var value = props[key];
        if (value === null || value === undefined || value === false) return;
        if (key === 'class') el.className = value;
        else if (key.indexOf('on') === 0) el.addEventListener(key.slice(2), value);
        else if (key === 'value') el.value = value;
        else if (key === 'checked' || key === 'disabled' || key === 'hidden' || key === 'open') el[key] = !!value;
        else el.setAttribute(key, value === true ? '' : String(value));
      });
    }
    for (var i = 2; i < arguments.length; i++) add(el, arguments[i]);
    return el;
  }
  function add(el, kid) {
    if (kid === null || kid === undefined || kid === false) return;
    if (Array.isArray(kid)) { kid.forEach(function (k) { add(el, k); }); return; }
    el.appendChild(typeof kid === 'string' || typeof kid === 'number' ? document.createTextNode(String(kid)) : kid);
  }
  function show(el) {
    while (app.firstChild) app.removeChild(app.firstChild);
    app.appendChild(el);
  }

  var settings = {
    get: function (key, fallback) {
      try { var v = localStorage.getItem('vr.' + key); return v === null ? fallback : JSON.parse(v); } catch (e) { return fallback; }
    },
    set: function (key, value) { try { localStorage.setItem('vr.' + key, JSON.stringify(value)); } catch (e) { /* private window */ } },
    remove: function (key) { try { localStorage.removeItem('vr.' + key); } catch (e) { /* nothing to do */ } }
  };

  function newId(prefix) {
    return prefix + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
  }
  function megabytes(bytes) { return (bytes / (1024 * 1024)).toFixed(1) + ' MB'; }
  function plural(n, word, many) { return n + ' ' + (n === 1 ? word : (many || word + 's')); }

  // ------------------------------------------------------------------ what is kept in this browser

  var dbPromise = null;
  function openDb() {
    if (!dbPromise) {
      dbPromise = new Promise(function (resolve, reject) {
        var req;
        try { req = indexedDB.open('voiceread-web', 1); } catch (e) { reject(e); return; }
        req.onupgradeneeded = function () {
          var d = req.result;
          if (!d.objectStoreNames.contains('books')) d.createObjectStore('books', { keyPath: 'id' });
          if (!d.objectStoreNames.contains('voices')) d.createObjectStore('voices', { keyPath: 'id' });
        };
        req.onsuccess = function () { resolve(req.result); };
        req.onerror = function () { reject(req.error || new Error('storage unavailable')); };
      });
    }
    return dbPromise;
  }
  function dbRun(storeName, mode, work) {
    return openDb().then(function (d) {
      return new Promise(function (resolve, reject) {
        var tx = d.transaction(storeName, mode);
        var result;
        var req = work(tx.objectStore(storeName));
        if (req) req.onsuccess = function () { result = req.result; };
        tx.oncomplete = function () { resolve(result); };
        tx.onerror = tx.onabort = function () { reject(tx.error || new Error('storage error')); };
      });
    });
  }
  var db = {
    all: function (name) { return dbRun(name, 'readonly', function (s) { return s.getAll(); }); },
    put: function (name, value) { return dbRun(name, 'readwrite', function (s) { return s.put(value); }); },
    remove: function (name, id) { return dbRun(name, 'readwrite', function (s) { return s.delete(id); }); }
  };

  // ------------------------------------------------------------------ talking to the companion

  function ApiError(message, status, detail) {
    this.name = 'ApiError';
    this.message = message;
    this.status = status;
    this.detail = detail || '';
  }
  ApiError.prototype = Object.create(Error.prototype);

  function friendly(status, detail) {
    if (status === 401) return 'The pairing code was not accepted. Check it against the code in the companion window on the PC.';
    if (status === 403) return 'The companion only answers devices on its own network.';
    if (/voice-design model/i.test(detail)) return 'This companion was started without the voice-design model, so it cannot make a voice from a description.';
    return 'The companion answered with an error (' + status + ')' + (detail ? ': ' + detail : '.');
  }

  function api(path, options) {
    options = options || {};
    var headers = {};
    var code = settings.get('code', '');
    if (code && !options.noCode && state.needCode !== false) headers.Authorization = 'Bearer ' + code;
    var body;
    if (options.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(options.json); }
    return fetch(path, {
      method: options.method || 'GET', headers: headers, body: body, signal: options.signal,
      cache: 'no-store', credentials: 'omit', redirect: 'error'
    }).then(function (res) {
      if (res.ok) return options.binary ? res.arrayBuffer() : res.json();
      return res.json().catch(function () { return null; }).then(function (j) {
        var detail = (j && j.error && j.error.message) || '';
        throw new ApiError(friendly(res.status, detail), res.status, detail);
      });
    }, function (e) {
      if (e && e.name === 'AbortError') throw e;
      throw new ApiError("Can't reach the VoiceRead companion. Check that its window is still open on the PC.", 0);
    });
  }

  function base64(buffer) {
    var bytes = new Uint8Array(buffer);
    var out = '';
    for (var i = 0; i < bytes.length; i += 0x8000) out += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(out);
  }

  // ------------------------------------------------------------------ state

  var state = {
    books: [],
    voices: [],
    server: { checked: false, ok: false, design: false, model: '', problem: '' },
    needCode: null, // does this PC ask for a pairing code? null until it has been asked
    // reader
    book: null,
    chapter: 0,
    pieces: [],
    index: 0,
    play: 'idle', // idle | loading | playing | paused
    say: '',
    sayProblem: false,
    // voices view
    draft: null,
    voiceBusy: '',
    voiceProblem: '',
    description: ''
  };

  function currentVoice() {
    var id = settings.get('voice', '');
    return state.voices.find(function (v) { return v.id === id; }) || state.voices[0] || null;
  }
  function fixes() { return settings.get('fixes', []); }
  var pronounce = C.pronouncer(fixes());
  function setFixes(list) { settings.set('fixes', list); pronounce = C.pronouncer(list); audioCache.clear(); }

  /** Finds out whether this PC asks for a pairing code at all (it can be switched off on the PC). */
  function learnNeedCode() {
    return api('/v1/models', { noCode: true }).then(function () {
      state.needCode = false;
    }, function (e) {
      if (e.status === 401) state.needCode = true; // anything else (the PC is off, say) leaves it unknown
    });
  }

  function checkServer() {
    return api('/v1/models').then(function (j) {
      var ids = ((j && j.data) || []).map(function (m) { return m.id; });
      state.server = { checked: true, ok: true, design: ids.indexOf('voice-design') >= 0, model: ids[0] || '', problem: '' };
    }, function (e) {
      state.server = { checked: true, ok: false, design: false, model: '', problem: e.message, status: e.status };
    });
  }

  // ------------------------------------------------------------------ voices on the companion

  var registered = new Set(); // names this companion already knows (it forgets them when restarted)

  function serverName(voice) {
    return 'web_' + C.hash(voice.id + '|' + voice.wav.byteLength + '|' + (voice.refText || ''));
  }
  function registerVoice(voice, signal) {
    var name = serverName(voice);
    if (registered.has(name)) return Promise.resolve(name);
    var body = { name: name, wav_b64: base64(voice.wav) };
    if (voice.refText) body.ref_text = voice.refText;
    return api('/v1/audio/voices', { method: 'POST', json: body, signal: signal }).then(function () {
      registered.add(name);
      return name;
    });
  }

  /** One spoken piece as a WAV file (ArrayBuffer). */
  function synthesize(text, voice, signal) {
    var spoken = pronounce(text);
    function ask(name) {
      return api('/v1/audio/speech', {
        method: 'POST', signal: signal, binary: true,
        json: {
          input: spoken, voice: name, response_format: 'wav',
          max_new_tokens: C.estimateMaxTokens(spoken),
          // the same setting the phone app uses: a little firmer when cloning with the clip's words
          repetition_penalty: voice.refText ? 1.5 : 1.25
        }
      });
    }
    return registerVoice(voice, signal).then(ask).catch(function (e) {
      // the companion was restarted and no longer knows the voice: hand it over again, once
      if (e instanceof ApiError && /unknown voice/i.test(e.detail)) {
        registered.delete(serverName(voice));
        return registerVoice(voice, signal).then(ask);
      }
      throw e;
    });
  }

  // ------------------------------------------------------------------ the player

  var audioCache = new Map();        // key -> Promise<ArrayBuffer>; audio already made in this visit
  var CACHE_LIMIT = 150;
  var chain = Promise.resolve();     // the companion makes one piece at a time, so requests queue here
  var epoch = { controller: new AbortController() };
  var token = 0;                     // changes whenever playback is stopped or moved
  var cancelPlayback = null;

  function audioKey(voice, text) { return voice.id + '|' + C.hash(pronounce(text)) + '|' + text.length; }

  function audioFor(i) {
    var voice = currentVoice();
    var piece = state.pieces[i];
    if (!voice || !piece) return Promise.reject(new Error('Nothing to read.'));
    var key = audioKey(voice, piece.text);
    var hit = audioCache.get(key);
    if (hit) { audioCache.delete(key); audioCache.set(key, hit); return hit; }
    var signal = epoch.controller.signal;
    var made = chain.then(function () {
      if (signal.aborted) { var gone = new Error('stopped'); gone.name = 'AbortError'; throw gone; }
      return synthesize(piece.text, voice, signal);
    });
    chain = made.catch(function () { /* the next request still runs */ });
    made.catch(function () { if (audioCache.get(key) === made) audioCache.delete(key); });
    audioCache.set(key, made);
    while (audioCache.size > CACHE_LIMIT) audioCache.delete(audioCache.keys().next().value);
    return made;
  }

  function playBuffer(buffer) {
    return new Promise(function (resolve, reject) {
      var url = URL.createObjectURL(new Blob([buffer], { type: 'audio/wav' }));
      function finish(fn, arg) {
        audio.removeEventListener('ended', onEnded);
        audio.removeEventListener('error', onError);
        cancelPlayback = null;
        URL.revokeObjectURL(url);
        fn(arg);
      }
      function onEnded() { finish(resolve, true); }
      function onError() { finish(reject, new Error("This browser couldn't play the audio.")); }
      cancelPlayback = function () { audio.pause(); finish(resolve, false); };
      audio.addEventListener('ended', onEnded);
      audio.addEventListener('error', onError);
      var speed = settings.get('speed', 1);
      audio.src = url;
      audio.defaultPlaybackRate = speed;
      audio.playbackRate = speed;
      var started = audio.play();
      if (started && started.catch) {
        started.catch(function (e) {
          if (e && e.name === 'NotAllowedError') finish(reject, new Error('The browser is holding sound back. Press Play again.'));
        });
      }
    });
  }

  /** Stops whatever is playing. With abort, requests still waiting at the companion are dropped too. */
  function halt(abort) {
    token++;
    if (cancelPlayback) cancelPlayback();
    if (abort) {
      epoch.controller.abort();
      epoch = { controller: new AbortController() };
    }
    state.play = 'idle';
  }

  function tell(text, problem) {
    state.say = text || '';
    state.sayProblem = !!problem;
    paintTransport();
  }

  function playFrom(i) {
    if (!state.book) return;
    if (!currentVoice()) { tell('Make or choose a voice first: open Voices.', true); return; }
    halt(false);
    var my = token;
    var k = Math.max(0, Math.min(i, state.pieces.length - 1));

    function step() {
      if (my !== token) return;
      if (k >= state.pieces.length) { chapterDone(my); return; }
      state.index = k;
      state.play = 'loading';
      markNow(true);
      rememberPlace();
      tell('Making this sentence on the PC…');
      audioFor(k).then(function (buffer) {
        if (my !== token) return;
        // while this one plays, the next two are made
        audioFor(k + 1).then(function () { if (my === token) audioFor(k + 2).catch(noop); }, noop);
        state.play = 'playing';
        tell('');
        markNow(true);
        return playBuffer(buffer).then(function (finished) {
          if (my !== token || !finished) return;
          k++;
          step();
        });
      }).catch(function (e) {
        if (my !== token || (e && e.name === 'AbortError')) return;
        state.play = 'idle';
        markNow(false);
        tell(e.message || 'Something went wrong.', true);
        if (e instanceof ApiError && e.status === 401) { settings.remove('code'); go('#/connect'); }
      });
    }
    step();
  }
  function noop() {}

  function chapterDone(my) {
    if (my !== token) return;
    if (state.chapter + 1 < state.book.chapters.length) {
      openChapter(state.chapter + 1, 0);
      playFrom(0);
    } else {
      state.play = 'idle';
      tell('The end of the story.');
      markNow(false);
    }
  }

  function togglePlay() {
    if (state.play === 'playing') {
      audio.pause();
      state.play = 'paused';
      paintTransport();
    } else if (state.play === 'paused') {
      state.play = 'playing';
      paintTransport();
      var resumed = audio.play();
      if (resumed && resumed.catch) resumed.catch(function () { playFrom(state.index); });
    } else if (state.play === 'loading') {
      // stop waiting; the sentence being made is kept for when Play is pressed again
      halt(false);
      tell('');
      markNow(false);
    } else {
      playFrom(state.index);
    }
  }

  function jump(i) {
    var active = state.play === 'playing' || state.play === 'loading';
    // stepping past either end of a chapter goes to the chapter beside it
    if (i >= state.pieces.length && state.chapter + 1 < state.book.chapters.length) { turn(state.chapter + 1); return; }
    if (i < 0 && state.chapter > 0) { turn(state.chapter - 1); return; }
    var target = Math.max(0, Math.min(i, state.pieces.length - 1));
    halt(true);
    state.index = target;
    rememberPlace();
    if (active) playFrom(target); else { markNow(false); tell(''); }
  }

  // ------------------------------------------------------------------ reading place

  var placeTimer = null;
  function rememberPlace() {
    var book = state.book;
    if (!book) return;
    book.place = { chapter: state.chapter, piece: state.index };
    book.openedAt = Date.now();
    clearTimeout(placeTimer);
    placeTimer = setTimeout(function () { db.put('books', stored(book)).catch(noop); }, 800);
  }

  // ------------------------------------------------------------------ routing

  function go(hash) {
    if (location.hash === hash) route(); else location.hash = hash;
  }
  function route() {
    var hash = location.hash || '#/';
    var read = /^#\/read\/([\w-]+)$/.exec(hash);
    var codeWanted = state.needCode !== false;
    if (codeWanted && !settings.get('code', '')) { leaveReader(); showConnect(state.server.problem || ''); return; }
    if (hash === '#/connect') {
      if (!codeWanted) { go('#/'); return; }
      leaveReader(); showConnect(state.server.problem || ''); return;
    }
    if (read) {
      var book = state.books.find(function (b) { return b.id === read[1]; });
      if (book) { showReader(book); return; }
      go('#/');
      return;
    }
    leaveReader();
    if (hash === '#/voices') showVoices();
    else if (hash === '#/settings') showSettings();
    else showLibrary();
  }
  function leaveReader() {
    if (state.book) {
      halt(true);
      clearTimeout(placeTimer);
      db.put('books', stored(state.book)).catch(noop);
      state.book = null;
      document.title = 'VoiceRead';
    }
  }

  function masthead(current) {
    function tab(label, hash, key) {
      return h('button', { type: 'button', 'aria-current': current === key ? 'page' : null, onclick: function () { go(hash); } }, label);
    }
    return h('header', { class: 'masthead' },
      h('h1', null, 'VoiceRead'),
      h('nav', { 'aria-label': 'Sections' }, tab('Library', '#/', 'library'), tab('Voices', '#/voices', 'voices'), tab('Settings', '#/settings', 'settings')));
  }

  // ------------------------------------------------------------------ connect

  function showConnect(problem) {
    var input = h('input', { type: 'text', id: 'code', autocomplete: 'off', autocapitalize: 'characters', spellcheck: 'false', value: '' });
    var message = h('p', { class: 'error', role: 'alert' }, problem || '');
    var button = h('button', { class: 'primary', type: 'submit' }, 'Connect');
    var form = h('form', {
      onsubmit: function (e) {
        e.preventDefault();
        var code = input.value.trim().toUpperCase();
        if (!code) { message.textContent = 'Type the pairing code first.'; return; }
        settings.set('code', code);
        button.disabled = true;
        button.textContent = 'Connecting…';
        checkServer().then(function () {
          if (state.server.ok) { go('#/'); return; }
          if (state.server.status === 401) settings.remove('code');
          button.disabled = false;
          button.textContent = 'Connect';
          message.textContent = state.server.problem;
        });
      }
    },
      h('div', { class: 'field' }, h('label', { for: 'code' }, 'Pairing code'), input),
      button, message);
    show(h('main', { class: 'connect' },
      h('h1', null, 'VoiceRead'),
      h('p', null, 'This PC reads your stories aloud. To connect this browser, type the pairing code shown in the VoiceRead companion window on the PC.'),
      form,
      h('p', { class: 'hint' }, 'The same code is in the file pairing-code.txt next to the companion. It is kept in this browser so you only type it once.')));
    input.focus();
  }

  // ------------------------------------------------------------------ library

  /**
   * Keeps a new story. A newer download of an AO3 work that is already here (the same work number)
   * replaces the old copy and keeps the reader's place: that is how a work in progress is updated.
   * The returned story has `note` set to a sentence saying what happened.
   */
  function addStory(book) {
    var workId = book.details && book.details.workId;
    var old = workId ? state.books.find(function (b) { return b.details && b.details.workId === workId; }) : null;
    if (old) {
      var before = old.chapters.length;
      old.title = book.title;
      old.author = book.author;
      old.summary = book.summary;
      old.chapters = book.chapters;
      old.details = book.details;
      var place = old.place || { chapter: 0, piece: 0 };
      if (place.chapter >= old.chapters.length) place = { chapter: old.chapters.length - 1, piece: 0 };
      old.place = place;
      var gained = old.chapters.length - before;
      old.note = 'Updated “' + old.title + '”: ' + (gained > 0 ? plural(gained, 'new chapter') : gained < 0 ? plural(-gained, 'chapter') + ' fewer' : 'no new chapters') +
        '. Your place is kept.';
      return db.put('books', stored(old)).then(function () { return old; });
    }
    book.id = newId('b_');
    book.addedAt = Date.now();
    book.openedAt = 0;
    book.place = { chapter: 0, piece: 0 };
    book.note = 'Added “' + book.title + '” (' + plural(book.chapters.length, 'chapter') + ').';
    return db.put('books', stored(book)).then(function () {
      state.books.push(book);
      return book;
    });
  }
  /** A story as it is saved: without the passing note. */
  function stored(book) {
    var copy = {};
    Object.keys(book).forEach(function (key) { if (key !== 'note') copy[key] = book[key]; });
    return copy;
  }

  /** An inert document: nothing in it runs or loads, and only its text is read. */
  function inert(text, type) { return new DOMParser().parseFromString(text, type); }

  function readStoryFile(file) {
    var name = file.name.replace(/\.[A-Za-z0-9]+$/, '');
    return file.slice(0, 4).arrayBuffer().then(function (start) {
      var b = new Uint8Array(start);
      var zipped = b.length === 4 && b[0] === 0x50 && b[1] === 0x4b && b[2] === 0x03 && b[3] === 0x04;
      if (zipped || /\.epub$/i.test(file.name)) {
        if (file.size > MAX_EPUB_BYTES) throw new Error('That file is ' + megabytes(file.size) + '. The limit for an EPUB is ' + megabytes(MAX_EPUB_BYTES) + '.');
        return C.bookFromEpub(C.fileSource(file), inert, name);
      }
      if (file.size > MAX_STORY_BYTES) throw new Error('That file is ' + megabytes(file.size) + '. The limit is ' + megabytes(MAX_STORY_BYTES) + '.');
      return file.text().then(function (text) {
        var isText = /\.txt$/i.test(file.name) || (file.type === 'text/plain' && !/<html|<body|<!doctype/i.test(text.slice(0, 4000)));
        if (isText) return C.bookFromText(text, name);
        return C.bookFromDocument(inert(text, 'text/html'), name);
      });
    });
  }

  function importFile(file, report) {
    report('Reading ' + file.name + '…', false);
    return readStoryFile(file).then(addStory).then(function (book) {
      showLibrary(book.note);
    }, function (e) {
      report(e.message || 'That file could not be read.', true);
    });
  }

  function pasteDialog() {
    var title = h('input', { type: 'text', id: 'paste-title' });
    var text = h('textarea', { id: 'paste-text', rows: '12' });
    var problem = h('p', { class: 'error', role: 'alert' });
    var dialog = h('dialog', null,
      h('form', {
        method: 'dialog',
        onsubmit: function (e) {
          e.preventDefault();
          try {
            var book = C.bookFromText(text.value, title.value);
            addStory(book).then(function (saved) { dialog.close(); dialog.remove(); showLibrary(saved.note); },
              function () { problem.textContent = 'This browser would not save the story.'; });
          } catch (err) { problem.textContent = err.message; }
        }
      },
        h('h2', null, 'Paste text'),
        h('div', { class: 'field' }, h('label', { for: 'paste-title' }, 'Title'), title,
          h('p', { class: 'hint' }, 'Leave it empty to use the first line.')),
        h('div', { class: 'field' }, h('label', { for: 'paste-text' }, 'Text'), text,
          h('p', { class: 'hint' }, 'Lines such as “Chapter 3” start a new chapter.')),
        problem,
        h('div', { class: 'row' },
          h('button', { type: 'button', onclick: function () { dialog.close(); dialog.remove(); } }, 'Cancel'),
          h('button', { class: 'primary', type: 'submit' }, 'Add story'))));
    document.body.appendChild(dialog);
    dialog.showModal();
    title.focus();
  }

  function confirmDialog(question, yesLabel, onYes) {
    var dialog = h('dialog', null,
      h('p', null, question),
      h('div', { class: 'row' },
        h('button', { type: 'button', onclick: function () { dialog.close(); dialog.remove(); } }, 'Cancel'),
        h('button', { class: 'primary', type: 'button', onclick: function () { dialog.close(); dialog.remove(); onYes(); } }, yesLabel)));
    document.body.appendChild(dialog);
    dialog.showModal();
  }

  function detailsBlock(details) {
    function row(label, value) {
      if (!value || (Array.isArray(value) && !value.length)) return null;
      return [h('dt', null, label), h('dd', null, Array.isArray(value) ? value.join(', ') : value)];
    }
    var dates = [details.published && 'Published ' + details.published, details.updated && 'Updated ' + details.updated].filter(Boolean).join(', ');
    var series = details.series.map(function (s) {
      // the link is built from the series number alone, so it can only lead to the archive
      return [h('dt', null, 'Series'), h('dd', null, 'Part ' + s.part + ' of ',
        h('a', { href: C.seriesUrl(s.seriesId), target: '_blank', rel: 'noopener noreferrer' }, s.name))];
    });
    return h('details', { class: 'story-extra' },
      h('summary', null, 'Tags and details'),
      h('dl', null,
        row('Dates', dates), row('Rating', details.rating), row('Archive warnings', details.warnings), row('Category', details.categories),
        row('Fandom', details.fandoms), row('Relationships', details.relationships), row('Characters', details.characters),
        row('Additional tags', details.tags), row('Language', details.language), series));
  }

  function showLibrary(note) {
    var status = h('p', { class: 'hint', role: 'status' }, note || '');
    function report(text, problem) {
      status.textContent = text;
      status.className = problem ? 'error' : 'hint';
    }
    var books = state.books.slice().sort(function (a, b) { return (b.openedAt || b.addedAt) - (a.openedAt || a.addedAt); });

    var actions = h('div', { class: 'row' },
      h('button', {
        class: 'primary', type: 'button',
        onclick: function () {
          storyFile.value = '';
          storyFile.onchange = function () { if (storyFile.files[0]) importFile(storyFile.files[0], report); };
          storyFile.click();
        }
      }, 'Choose a file'),
      h('button', { type: 'button', onclick: pasteDialog }, 'Paste text'));

    var list;
    if (!books.length) {
      list = h('div', { class: 'empty' },
        h('p', { class: 'lead' }, 'Add a story and this PC will read it to you.'),
        h('p', null, 'Choose an EPUB, a page saved from AO3 or anywhere else, or a text file, or paste text in. You can also drop a file onto this page.'),
        h('p', { class: 'hint' }, 'On AO3, open the work, choose Download, then HTML, and pick that file here.'));
    } else {
      list = h('ul', { class: 'shelf' }, books.map(function (book) {
        var d = book.details;
        var chapterNow = Math.min((book.place && book.place.chapter) || 0, book.chapters.length - 1);
        var facts = [d && d.fandoms.slice(0, 2).join(', '), d && C.statusLine(d), d && d.words ? d.words.toLocaleString('en-US') + ' words' : '']
          .filter(Boolean);
        var bar = h('span');
        bar.style.width = Math.round(((chapterNow + 1) / book.chapters.length) * 100) + '%';
        return h('li', null,
          h('button', { class: 'story-open', type: 'button', onclick: function () { go('#/read/' + book.id); } },
            h('span', { class: 'story-title' }, book.title),
            h('span', { class: 'story-by' }, 'by ' + book.author),
            facts.length ? h('span', { class: 'story-facts' }, facts.join('. ') + '.') : null,
            h('span', { class: 'story-place' }, 'Chapter ' + (chapterNow + 1) + ' of ' + book.chapters.length)),
          h('div', { class: 'progress', 'aria-hidden': 'true' }, bar),
          h('div', { class: 'story-tools' },
            d ? detailsBlock(d) : h('span'),
          h('button', {
            class: 'quiet', type: 'button',
            onclick: function () {
              confirmDialog('Remove “' + book.title + '” from this browser?', 'Remove', function () {
                db.remove('books', book.id).then(function () {
                  state.books = state.books.filter(function (b) { return b.id !== book.id; });
                  showLibrary('Removed “' + book.title + '”.');
                });
              });
            }
          }, 'Remove')));
      }));
    }

    var needVoice = !state.voices.length
      ? h('p', null, 'There is no voice yet. ', h('button', { class: 'plain', type: 'button', onclick: function () { go('#/voices'); } }, 'Make a voice'), ' before you press Play.')
      : null;
    var offline = state.server.checked && !state.server.ok ? h('p', { class: 'error' }, state.server.problem) : null;

    show(h('div', { class: 'page' }, masthead('library'), offline, needVoice, actions, status, h('h2', null, 'Your stories'), list));
  }

  // ------------------------------------------------------------------ reader

  var sheet = null;
  var transportBox = null;

  function showReader(book) {
    if (state.book && state.book.id === book.id && sheet && sheet.isConnected) return;
    leaveReader();
    state.book = book;
    document.title = book.title + ' – VoiceRead';
    var place = book.place || { chapter: 0, piece: 0 };
    var chapterSelect = h('select', {
      'aria-label': 'Chapter',
      onchange: function () { halt(true); openChapter(parseInt(chapterSelect.value, 10), 0); tell(''); }
    }, book.chapters.map(function (c, i) { return h('option', { value: String(i) }, c.title || 'Chapter ' + (i + 1)); }));

    sheet = h('main', {
      class: 'sheet',
      onclick: function (e) {
        var piece = e.target.closest ? e.target.closest('.piece') : null;
        if (!piece || (window.getSelection && String(window.getSelection()))) return;
        halt(true);
        playFrom(parseInt(piece.getAttribute('data-i'), 10));
      }
    });
    transportBox = h('div', { class: 'transport' });

    show(h('div', null,
      h('div', { class: 'reader-top' }, h('div', { class: 'inner' },
        h('button', { class: 'plain', type: 'button', onclick: function () { go('#/'); } }, 'Library'),
        h('span', { class: 'name' }, book.title),
        chapterSelect)),
      sheet, transportBox));
    state.chapterSelect = chapterSelect;
    buildTransport();
    openChapter(Math.min(place.chapter || 0, book.chapters.length - 1), place.piece || 0);
    tell('');
    mediaSession();
  }

  function openChapter(index, piece) {
    var book = state.book;
    state.chapter = index;
    var chapter = book.chapters[index];
    state.pieces = C.chapterPieces(chapter);
    state.index = Math.max(0, Math.min(piece || 0, state.pieces.length - 1));
    if (state.chapterSelect) state.chapterSelect.value = String(index);

    while (sheet.firstChild) sheet.removeChild(sheet.firstChild);
    var paragraph = null;
    var paragraphOf = -2;
    state.pieces.forEach(function (p, i) {
      var span = h('span', { class: 'piece', 'data-i': String(i) }, p.text);
      if (p.para === -1) { sheet.appendChild(h('h2', null, span)); return; }
      if (p.para !== paragraphOf) {
        paragraph = h('p');
        sheet.appendChild(paragraph);
        paragraphOf = p.para;
      } else {
        paragraph.appendChild(document.createTextNode(' '));
      }
      paragraph.appendChild(span);
    });
    sheet.appendChild(h('div', { class: 'chapter-turn' },
      index > 0 ? h('button', { type: 'button', onclick: function () { turn(index - 1); } }, 'Previous chapter') : h('span'),
      index + 1 < book.chapters.length ? h('button', { type: 'button', onclick: function () { turn(index + 1); } }, 'Next chapter') : h('span')));
    window.scrollTo(0, 0);
    markNow(piece > 0);
    rememberPlace();
  }
  function turn(index) {
    var active = state.play === 'playing' || state.play === 'loading';
    halt(true);
    openChapter(index, 0);
    if (active) playFrom(0); else tell('');
  }

  function markNow(scroll) {
    if (!sheet) return;
    var old = sheet.querySelector('.piece.now');
    if (old) { old.classList.remove('now', 'waiting'); old.removeAttribute('aria-current'); }
    var el = sheet.querySelector('.piece[data-i="' + state.index + '"]');
    if (!el) return;
    el.classList.add('now');
    el.classList.toggle('waiting', state.play === 'loading');
    el.setAttribute('aria-current', 'true');
    if (scroll) {
      var box = el.getBoundingClientRect();
      var calm = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      if (box.top < 90 || box.bottom > window.innerHeight - 170) el.scrollIntoView({ block: 'center', behavior: calm ? 'auto' : 'smooth' });
    }
    paintTransport();
  }

  var playButton = null;
  var sayLine = null;

  /** The bar at the bottom. Built once when a story opens; paintTransport() then updates what changes. */
  function buildTransport() {
    var voice = currentVoice();
    var voiceSelect = h('select', {
      id: 'voice-pick',
      onchange: function () {
        settings.set('voice', voiceSelect.value);
        var active = state.play === 'playing' || state.play === 'loading';
        halt(true);
        if (active) playFrom(state.index); else tell('');
      }
    }, state.voices.map(function (v) { return h('option', { value: v.id, selected: voice && v.id === voice.id ? true : null }, v.name); }));
    var speed = settings.get('speed', 1);
    var speedSelect = h('select', {
      id: 'speed-pick',
      onchange: function () {
        var value = parseFloat(speedSelect.value);
        settings.set('speed', value);
        audio.defaultPlaybackRate = value;
        audio.playbackRate = value;
      }
    }, SPEEDS.map(function (s) { return h('option', { value: String(s), selected: s === speed ? true : null }, s + '×'); }));
    playButton = h('button', { class: 'primary play', id: 'play-toggle', type: 'button', onclick: togglePlay }, 'Play');
    sayLine = h('span', { class: 'say', role: 'status' });
    while (transportBox.firstChild) transportBox.removeChild(transportBox.firstChild);
    transportBox.appendChild(h('div', { class: 'inner' },
      h('button', { class: 'step', id: 'piece-back', type: 'button', 'aria-label': 'Previous sentence', onclick: function () { jump(state.index - 1); } }, '‹'),
      playButton,
      h('button', { class: 'step', id: 'piece-on', type: 'button', 'aria-label': 'Next sentence', onclick: function () { jump(state.index + 1); } }, '›'),
      h('span', { class: 'pick' }, h('label', { for: 'speed-pick' }, 'Speed'), speedSelect),
      state.voices.length ? h('span', { class: 'pick wide' }, h('label', { for: 'voice-pick' }, 'Voice'), voiceSelect) : null,
      sayLine));
    paintTransport();
  }

  function paintTransport() {
    if (!playButton || !state.book) return;
    var going = state.play === 'playing' || state.play === 'loading';
    playButton.textContent = going ? 'Pause' : 'Play';
    sayLine.textContent = state.say;
    sayLine.className = 'say' + (state.sayProblem ? ' problem' : '') + (state.play === 'loading' ? ' busy' : '');
  }

  function mediaSession() {
    if (!('mediaSession' in navigator) || !state.book) return;
    try {
      navigator.mediaSession.metadata = new window.MediaMetadata({ title: state.book.title, artist: state.book.author, album: 'VoiceRead' });
      navigator.mediaSession.setActionHandler('play', function () { if (state.play !== 'playing') togglePlay(); });
      navigator.mediaSession.setActionHandler('pause', function () { if (state.play === 'playing' || state.play === 'loading') togglePlay(); });
      navigator.mediaSession.setActionHandler('previoustrack', function () { jump(state.index - 1); });
      navigator.mediaSession.setActionHandler('nexttrack', function () { jump(state.index + 1); });
    } catch (e) { /* not every browser has every action */ }
  }

  document.addEventListener('keydown', function (e) {
    if (!state.book || e.altKey || e.ctrlKey || e.metaKey) return;
    var tag = (e.target && e.target.tagName) || '';
    if (/^(INPUT|TEXTAREA|SELECT|BUTTON)$/.test(tag) || document.querySelector('dialog[open]')) return;
    if (e.key === ' ') { e.preventDefault(); togglePlay(); }
    else if (e.key === 'ArrowRight') jump(state.index + 1);
    else if (e.key === 'ArrowLeft') jump(state.index - 1);
  });

  // ------------------------------------------------------------------ voices

  var draftUrl = null;
  function setDraft(draft) {
    if (draftUrl) { URL.revokeObjectURL(draftUrl); draftUrl = null; }
    state.draft = draft;
    if (draft) draftUrl = URL.createObjectURL(new Blob([draft.wav], { type: 'audio/wav' }));
  }

  function saveVoice(voice) {
    return db.put('voices', voice).then(function () {
      state.voices.push(voice);
      settings.set('voice', voice.id);
    });
  }

  /** Any audio file the browser can open, as a 24 kHz mono clip with the silence cut off both ends. */
  function clipFromBytes(bytes) {
    var Ctx = window.AudioContext || window.webkitAudioContext;
    var Offline = window.OfflineAudioContext || window.webkitOfflineAudioContext;
    if (!Ctx || !Offline) return Promise.reject(new Error('This browser cannot open audio files.'));
    var ctx = new Ctx();
    return new Promise(function (resolve, reject) {
      ctx.decodeAudioData(bytes.slice(0), resolve, function () { reject(new Error('This browser could not open that file as audio. Try a WAV or MP3.')); });
    }).then(function (decoded) {
      if (ctx.close) ctx.close();
      var seconds = Math.min(decoded.duration, 120);
      var offline = new Offline(1, Math.max(1, Math.ceil(seconds * 24000)), 24000);
      var source = offline.createBufferSource();
      source.buffer = decoded;
      source.connect(offline.destination);
      source.start();
      return offline.startRendering();
    }).then(function (rendered) {
      var samples = C.trimClip(rendered.getChannelData(0), 24000, MAX_CLIP_SECONDS);
      if (samples.length < MIN_CLIP_SECONDS * 24000) throw new Error('There are fewer than ' + MIN_CLIP_SECONDS + ' seconds of sound in that clip. Use 5 to 30 seconds of clear speech.');
      return { wav: C.encodeWav(samples, 24000), seconds: samples.length / 24000 };
    });
  }

  var recorder = null;
  function canRecord() {
    return !!(window.isSecureContext && navigator.mediaDevices && navigator.mediaDevices.getUserMedia && window.MediaRecorder);
  }

  function showVoices() {
    var using = currentVoice();
    var canDesign = state.server.ok && state.server.design;

    function refresh() { if ((location.hash || '#/') === '#/voices') showVoices(); }
    function busy(text) { state.voiceBusy = text; state.voiceProblem = ''; refresh(); }
    function fail(e) { state.voiceBusy = ''; state.voiceProblem = (e && e.message) || 'That did not work.'; refresh(); }

    function describe() {
      var wanted = state.description.trim();
      if (!wanted) { state.voiceProblem = 'Describe the voice first, or pick one of the ready-made descriptions.'; refresh(); return; }
      var preset = C.VOICE_PRESETS.find(function (p) { return p.description === wanted; });
      busy('Making the voice on the PC. This can take a minute…');
      api('/v1/audio/speech', {
        method: 'POST', binary: true,
        json: { model: 'voice-design', input: C.REFERENCE_TEXT, instructions: wanted, response_format: 'wav', max_new_tokens: 630 }
      }).then(function (wav) {
        var info = C.wavInfo(wav);
        if (!info) throw new Error('The companion sent something that is not audio.');
        state.voiceBusy = '';
        setDraft({ kind: 'described', wav: wav, seconds: info.seconds, refText: C.REFERENCE_TEXT, name: preset ? preset.label : 'Described voice', askWords: false });
        refresh();
      }).catch(fail);
    }

    function useClip(bytes, kind) {
      busy('Preparing the clip…');
      clipFromBytes(bytes).then(function (clip) {
        state.voiceBusy = '';
        setDraft({ kind: kind, wav: clip.wav, seconds: clip.seconds, refText: '', name: kind === 'recorded' ? 'My voice' : 'Voice from a clip', askWords: true });
        refresh();
      }).catch(fail);
    }

    function record() {
      if (recorder) { recorder.stop(); return; }
      navigator.mediaDevices.getUserMedia({ audio: true }).then(function (stream) {
        var chunks = [];
        recorder = new window.MediaRecorder(stream);
        recorder.ondataavailable = function (e) { if (e.data && e.data.size) chunks.push(e.data); };
        recorder.onstop = function () {
          stream.getTracks().forEach(function (t) { t.stop(); });
          recorder = null;
          new Blob(chunks).arrayBuffer().then(function (bytes) { useClip(bytes, 'recorded'); });
        };
        recorder.start();
        setTimeout(function () { if (recorder) recorder.stop(); }, (MAX_CLIP_SECONDS + 2) * 1000);
        busy('Recording. Read anything aloud for 10 to 30 seconds, then press Stop recording.');
      }).catch(function () { fail(new Error('The browser did not allow the microphone.')); });
    }

    var list = state.voices.length
      ? h('ul', { class: 'list' }, state.voices.map(function (voice) {
        var isUsing = using && using.id === voice.id;
        var playBtn = h('button', {
          type: 'button',
          onclick: function () {
            var url = URL.createObjectURL(new Blob([voice.wav], { type: 'audio/wav' }));
            var sample = new Audio(url);
            sample.onended = sample.onerror = function () { URL.revokeObjectURL(url); };
            sample.play();
          }
        }, 'Hear it');
        return h('li', null,
          h('span', { class: 'grow' },
            h('span', { class: 'what' }, voice.name),
            h('span', { class: 'more' }, (voice.kind === 'described' ? 'Made from a description' : voice.kind === 'recorded' ? 'Recorded here' : 'From a clip') +
              ', ' + Math.round(voice.seconds) + ' seconds')),
          isUsing ? h('span', { class: 'using' }, 'Reading with this voice')
            : h('button', { type: 'button', onclick: function () { settings.set('voice', voice.id); refresh(); } }, 'Read with this voice'),
          playBtn,
          h('button', {
            class: 'quiet', type: 'button',
            onclick: function () {
              confirmDialog('Delete the voice “' + voice.name + '”?', 'Delete', function () {
                db.remove('voices', voice.id).then(function () {
                  state.voices = state.voices.filter(function (v) { return v.id !== voice.id; });
                  refresh();
                });
              });
            }
          }, 'Delete'));
      }))
      : h('p', null, 'No voices yet. Make one below: it takes about a minute.');

    var draftBox = null;
    if (state.draft) {
      var draft = state.draft;
      var nameInput = h('input', { type: 'text', id: 'voice-name', value: draft.name });
      var words = h('textarea', { id: 'voice-words', rows: '3' });
      draftBox = h('div', { class: 'draft' },
        h('h3', null, 'Listen, then save'),
        h('audio', { controls: true, src: draftUrl }),
        h('div', { class: 'field' }, h('label', { for: 'voice-name' }, 'Name'), nameInput),
        draft.askWords ? h('div', { class: 'field' }, h('label', { for: 'voice-words' }, 'What is said in the clip (optional)'), words,
          h('p', { class: 'hint' }, 'Typing the exact words makes the copy closer. Leave it empty if you are not sure.')) : null,
        h('div', { class: 'row' },
          h('button', {
            class: 'primary', type: 'button',
            onclick: function () {
              var voice = {
                id: newId('v_'), name: nameInput.value.trim() || draft.name, kind: draft.kind, wav: draft.wav, seconds: draft.seconds,
                refText: draft.askWords ? C.squash(words.value) : draft.refText, createdAt: Date.now()
              };
              saveVoice(voice).then(function () { setDraft(null); refresh(); }, fail);
            }
          }, 'Save voice'),
          draft.kind === 'described' ? h('button', { type: 'button', onclick: function () { setDraft(null); describe(); } }, 'Try another take') : null,
          h('button', { type: 'button', onclick: function () { setDraft(null); refresh(); } }, 'Discard')));
    }

    var descriptionBox = h('textarea', {
      id: 'voice-description', rows: '3', placeholder: 'A gruff old sea captain with a Scottish accent, slow and dry',
      oninput: function () { state.description = descriptionBox.value; }
    });
    descriptionBox.value = state.description;

    show(h('div', { class: 'page' }, masthead('voices'),
      h('h2', null, 'Your voices'), list,
      state.voiceBusy ? h('p', { class: 'busy', role: 'status' }, state.voiceBusy) : null,
      state.voiceProblem ? h('p', { class: 'error', role: 'alert' }, state.voiceProblem) : null,
      draftBox,

      h('h2', null, 'Make a voice from a description'),
      canDesign ? null : h('p', { class: 'hint' }, state.server.ok
        ? 'This companion was started without the voice-design model, so descriptions are switched off.'
        : 'The companion is not answering, so this is switched off for now.'),
      h('div', { class: 'chips' }, C.VOICE_PRESETS.map(function (preset) {
        return h('button', {
          type: 'button', 'aria-pressed': state.description === preset.description ? 'true' : 'false',
          onclick: function () { state.description = preset.description; refresh(); }
        }, preset.label);
      })),
      h('div', { class: 'field' }, h('label', { for: 'voice-description' }, 'Description'), descriptionBox,
        h('p', { class: 'hint' }, 'Each try gives a slightly different voice. Once saved, a voice stays as it is.')),
      h('button', { class: 'primary', type: 'button', disabled: !canDesign || !!state.voiceBusy, onclick: describe }, 'Make this voice'),

      h('h2', null, 'Use a recording'),
      h('p', null, 'Five to thirty seconds of one person speaking clearly. Only copy a voice you have permission to use.'),
      h('div', { class: 'row' },
        h('button', {
          type: 'button', disabled: !!state.voiceBusy && !recorder,
          onclick: function () {
            clipFile.value = '';
            clipFile.onchange = function () {
              var file = clipFile.files[0];
              if (!file) return;
              if (file.size > 80 * 1024 * 1024) { fail(new Error('That file is larger than 80 MB.')); return; }
              file.arrayBuffer().then(function (bytes) { useClip(bytes, 'clip'); }, fail);
            };
            clipFile.click();
          }
        }, 'Choose a clip'),
        canRecord() ? h('button', { type: 'button', onclick: record }, recorder ? 'Stop recording' : 'Record now') : null),
      canRecord() ? null : h('p', { class: 'hint' }, 'Recording in the page only works when it is opened on the PC itself, at http://localhost. From another device, record with any app and choose the file here.')));
  }

  // ------------------------------------------------------------------ settings

  function showSettings() {
    var list = fixes();
    var word = h('input', { type: 'text', id: 'fix-word' });
    var sayAs = h('input', { type: 'text', id: 'fix-say', placeholder: 'her-MY-oh-nee' });
    var fixForm = h('form', {
      onsubmit: function (e) {
        e.preventDefault();
        var w = C.squash(word.value).slice(0, 80);
        var s = C.squash(sayAs.value).slice(0, 80);
        if (!w || !s) return;
        var same = function (a, b) { return C.isAllCaps(a) || C.isAllCaps(b) ? a === b : a.toLowerCase() === b.toLowerCase(); };
        setFixes([{ word: w, sayAs: s }].concat(list.filter(function (f) { return !same(f.word, w); })).slice(0, 300));
        showSettings();
      }
    },
      h('div', { class: 'field' }, h('label', { for: 'fix-word' }, 'Word or name, as the story writes it'), word),
      h('div', { class: 'field' }, h('label', { for: 'fix-say' }, 'Say it like'), sayAs),
      h('button', { class: 'primary', type: 'submit' }, 'Add fix'),
      h('p', { class: 'hint' }, 'Whole words only. A word typed in capitals, such as US, only matches in capitals.'));

    var fixList = list.length ? h('ul', { class: 'list' }, list.map(function (fix) {
      return h('li', null,
        h('span', { class: 'grow' }, h('span', { class: 'what' }, fix.word), h('span', { class: 'more' }, 'said as ' + fix.sayAs)),
        h('button', {
          class: 'plain danger', type: 'button',
          onclick: function () { setFixes(list.filter(function (f) { return f !== fix; })); showSettings(); }
        }, 'Remove'));
    })) : null;

    var server = state.server.ok
      ? 'Connected. The PC has ' + state.server.model + ' loaded' + (state.server.design ? ' and can make voices from descriptions.' : '.')
      : (state.server.problem || 'Not checked yet.');

    show(h('div', { class: 'page' }, masthead('settings'),
      h('h2', null, 'This PC'),
      h('p', null, server),
      state.needCode === false
        ? h('p', { class: 'hint', id: 'no-code-note' }, 'This PC asks for no pairing code: it is switched off there, so any device on this network can use it.')
        : h('button', {
          type: 'button',
          onclick: function () { settings.remove('code'); state.server.problem = ''; go('#/connect'); }
        }, 'Forget the pairing code'),

      h('h2', null, 'Pronunciation fixes'),
      h('p', null, 'Tell the voice how to say a name or word. The page keeps the story’s own spelling.'),
      fixList, fixForm,

      h('h2', null, 'Where things are kept'),
      h('p', null, 'Stories, voices and your place in each story are kept in this browser on this device. Another browser or device starts with an empty library. Clearing this site’s data in the browser removes them.'),
      h('p', null, plural(state.books.length, 'story', 'stories') + ' and ' + plural(state.voices.length, 'voice') + ' here now.')));
  }

  // ------------------------------------------------------------------ dropping a file on the page

  window.addEventListener('dragover', function (e) {
    if (state.book || !e.dataTransfer || Array.prototype.indexOf.call(e.dataTransfer.types || [], 'Files') < 0) return;
    e.preventDefault();
    document.body.classList.add('drop-ready');
  });
  window.addEventListener('dragleave', function () { document.body.classList.remove('drop-ready'); });
  window.addEventListener('drop', function (e) {
    document.body.classList.remove('drop-ready');
    if (state.book || !e.dataTransfer || !e.dataTransfer.files || !e.dataTransfer.files[0]) return;
    e.preventDefault();
    var file = e.dataTransfer.files[0];
    go('#/');
    importFile(file, function (text, problem) { if (problem) showLibrary(text); });
  });

  window.addEventListener('pagehide', function () {
    if (state.book) { clearTimeout(placeTimer); db.put('books', stored(state.book)).catch(noop); }
  });

  // ------------------------------------------------------------------ start

  window.addEventListener('hashchange', route);

  Promise.all([db.all('books'), db.all('voices')]).then(function (loaded) {
    state.books = loaded[0] || [];
    state.voices = loaded[1] || [];
  }, function () {
    state.server.problem = 'This browser will not let the page keep stories (a private window does that). Stories added now are lost when the page closes.';
  }).then(function () {
    // with a code already kept, show the library at once; otherwise first see whether this PC wants one
    var painted = !!settings.get('code', '');
    if (painted) route();
    return learnNeedCode().then(checkServer).then(function () {
      if (!state.server.ok && state.server.status === 401) { settings.remove('code'); go('#/connect'); return; }
      if (!painted || !state.book) route();
    });
  });

  // for the automated check of this page (companion/web-tests): read-only peeks at what it is doing
  window.__voiceread = {
    state: function () { return { play: state.play, index: state.index, chapter: state.chapter, pieces: state.pieces.length, say: state.say, books: state.books.length, voices: state.voices.length }; }
  };
})();
