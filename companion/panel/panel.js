/* VoiceRead Companion control page. Talks only to the companion program on this computer. */
(function () {
  'use strict';

  var app = document.getElementById('app');
  var state = null;        // the companion's last answer
  var unreachable = false; // the companion did not answer
  var busy = '';           // a request in flight: 'restart', 'startup', ...
  var note = '';           // the last thing to tell the person
  var noteIsError = false;
  var startupHelp = '';    // a command to type when the system could not ask for a password
  var logName = '';        // which log is open: '', 'companion', 'server', 'director'
  var logText = '';
  var editing = false;     // a text box has the cursor: do not redraw under it

  function h(tag, attrs) {
    var el = document.createElement(tag);
    if (attrs) {
      Object.keys(attrs).forEach(function (k) {
        var v = attrs[k];
        if (v === null || v === undefined || v === false) return;
        if (k === 'class') el.className = v;
        else if (k.slice(0, 2) === 'on') el.addEventListener(k.slice(2), v);
        else if (k === 'value') el.value = v;
        else if (k === 'checked' || k === 'disabled' || k === 'selected') el[k] = !!v;
        else el.setAttribute(k, v === true ? '' : String(v));
      });
    }
    for (var i = 2; i < arguments.length; i++) {
      var c = arguments[i];
      if (c === null || c === undefined || c === false) continue;
      if (Array.isArray(c)) c.forEach(function (x) { if (x) el.appendChild(typeof x === 'string' ? document.createTextNode(x) : x); });
      else el.appendChild(typeof c === 'string' ? document.createTextNode(c) : c);
    }
    return el;
  }

  function call(method, path, body) {
    var options = { method: method, headers: {}, cache: 'no-store' };
    if (method !== 'GET') {
      options.headers['X-VoiceRead-Panel'] = '1';
      options.headers['Content-Type'] = 'application/json';
      options.body = body ? JSON.stringify(body) : '{}';
    }
    return fetch(path, options).then(function (r) {
      var type = r.headers.get('content-type') || '';
      return (type.indexOf('json') >= 0 ? r.json() : r.text()).then(function (data) {
        if (!r.ok) throw new Error((data && data.error) || ('The companion answered ' + r.status));
        return data;
      });
    });
  }

  function megabytes(n) {
    return n >= 1073741824 ? (n / 1073741824).toFixed(2) + ' GB' : Math.round(n / 1048576) + ' MB';
  }

  function tell(text, isError) { note = text || ''; noteIsError = !!isError; }

  var drawn = ''; // what the page last showed, so it is only redrawn when something changed

  function refresh() {
    return call('GET', '/api/state').then(function (s) {
      state = s; unreachable = false;
    }, function () { unreachable = true; }).then(function () {
      // a list that is open, or a box being typed in, is left alone
      var active = document.activeElement;
      if (editing || (active && active.tagName === 'SELECT')) return;
      if (JSON.stringify([state, unreachable]) !== drawn) draw();
    });
  }

  function act(name, path, body, done) {
    if (busy) return;
    busy = name; tell(''); draw();
    call('POST', path, body).then(function (answer) {
      busy = '';
      if (done) done(answer); else if (answer && answer.phase) state = answer;
      draw();
    }, function (e) { busy = ''; tell(e.message, true); draw(); });
  }

  function change(name, value) {
    var body = {}; body[name] = value;
    act('settings', '/api/settings', body);
  }

  // ---------------------------------------------------------------- pieces of the page

  function toggle(label, on, disabled, onchange) {
    return h('button', { class: 'switch', type: 'button', role: 'switch', 'aria-checked': on ? 'true' : 'false', 'aria-label': label, disabled: disabled, onclick: function () { onchange(!on); } });
  }

  function setting(name, what, hint, control) {
    var locked = state.locked.indexOf(name) >= 0;
    return h('div', { class: 'setting' + (locked ? ' locked' : ''), 'data-setting': name },
      h('div', { class: 'what' }, what), h('div', { class: 'control' }, control(locked)), hint ? h('div', { class: 'hint' }, hint) : null);
  }

  function onOff(name, what, hint) {
    return setting(name, what, hint, function (locked) {
      return toggle(what, state.settings[name] !== '0', locked || !!busy, function (on) { change(name, on ? '1' : '0'); });
    });
  }

  function choice(name, what, hint, options) {
    return setting(name, what, hint, function (locked) {
      return h('select', { 'aria-label': what, disabled: locked || !!busy, onchange: function (e) { change(name, e.target.value); } },
        options.map(function (o) { return h('option', { value: o[0], selected: state.settings[name] === o[0] }, o[1]); }));
    });
  }

  function statusLine() {
    var words = { running: 'Running', starting: 'Starting…', downloading: 'Downloading…', stopping: 'Stopping…', stopped: 'Stopped', failed: 'Needs attention' };
    var phase = state.phase;
    var busyPhase = phase === 'starting' || phase === 'downloading' || phase === 'stopping';
    return h('div', { class: 'state ' + (phase === 'running' ? 'running' : phase === 'failed' ? 'failed' : '') + (busyPhase ? ' busy' : ''), id: 'status' },
      h('span', { class: 'dot', 'aria-hidden': 'true' }), words[phase] || phase);
  }

  function connectSection() {
    var s = state;
    if (s.phase !== 'running') {
      var body = [];
      if (s.phase === 'downloading') {
        body.push(h('p', null, 'The voice models are downloaded once and kept in the “models” folder. You can close this page; the download carries on.'));
        s.downloads.forEach(function (d) {
          var finished = d.total > 0 && d.done >= d.total;
          body.push(h('div', { class: 'download' },
            h('div', { class: 'name' }, h('span', null, d.file), h('span', null, finished ? 'done' : d.total > 0 ? megabytes(d.done) + ' of ' + megabytes(d.total) : d.done > 0 ? megabytes(d.done) : 'waiting')),
            h('progress', { max: d.total > 0 ? d.total : 1, value: d.total > 0 ? d.done : 0 })));
        });
      } else if (s.phase === 'failed') {
        body.push(h('p', { class: 'error', id: 'problem' }, s.message));
      } else if (s.phase === 'stopped') {
        body.push(h('p', null, 'The companion is stopped. Phones and browsers cannot use this PC until you press Start.'));
      } else {
        body.push(h('p', null, s.phase === 'stopping' ? 'Stopping the speech server.' : 'Loading the voice model. This takes up to a minute, longer the first time.'));
      }
      return h('section', { id: 'connect' }, h('h2', null, s.phase === 'downloading' ? 'Getting the voice models' : 'Not running yet'), body);
    }
    var address = (s.lanIp || 'this computer\'s address') + ':' + s.port;
    return h('section', { id: 'connect' },
      h('h2', null, 'To connect the phone app'),
      h('dl', { class: 'carry' },
        h('dt', null, 'Address'), h('dd', { id: 'address' }, address),
        h('dt', null, 'Pairing code'),
        s.pairing ? h('dd', { class: 'code', id: 'code' }, h('span', null, s.code)) : h('dd', { class: 'plain', id: 'code' }, 'Off: any device on this network can use this PC')),
      h('p', { class: 'quiet' }, 'In the app: Models → PC companion. Only devices on your home network are answered.'),
      h('div', { class: 'row-buttons' },
        s.hasWeb && s.settings.VOICEREAD_WEB !== '0' ? h('a', { href: 'http://localhost:' + s.port + '/', target: '_blank', rel: 'noopener' }, 'Open the web reader') : null,
        s.pairing ? h('button', { type: 'button', id: 'new-code', disabled: !!busy, onclick: function () {
          if (window.confirm('Make a new pairing code? Phones and browsers that have the old one will need the new one typed in.')) act('code', '/api/new-code');
        } }, 'Make a new code') : null));
  }

  function settingsSection() {
    var s = state.settings;
    var devices = [['', 'Automatic'], ['Vulkan0', 'Graphics card 1'], ['Vulkan1', 'Graphics card 2'], ['CPU', 'Processor only']];
    var quality = s.VOICEREAD_MODEL + '/' + s.VOICEREAD_QUANT;
    return h('section', { id: 'settings' },
      h('h2', null, 'Settings'),
      onOff('VOICEREAD_PAIRING', 'Ask for a pairing code', 'Off: every device on your network can use this PC, guests on the Wi-Fi included. Other web sites and devices outside your network are refused either way.'),
      onOff('VOICEREAD_WEB', 'Web reader', 'A page any browser on your network can open to read and listen.'),
      onOff('VOICEREAD_DESIGN', 'Describe a voice', 'Makes a voice from a description. Needs a 2 GB model.'),
      state.hasDirector ? onOff('VOICEREAD_DIRECTOR', 'Director', 'Works out who is speaking each line of a book for the phone app. Needs a 2.7 GB model.') : null,
      onOff('VOICEREAD_DISCOVERY', 'Let phones find this PC', 'Answers the app’s “Find PCs” search on your network.'),
      setting('VOICEREAD_NAME', 'Name phones see', 'Left empty, this computer’s own name is used.', function (locked) {
        return h('input', { type: 'text', maxlength: 40, value: s.VOICEREAD_NAME, 'aria-label': 'Name phones see', disabled: locked,
          onfocus: function () { editing = true; },
          onblur: function (e) { editing = false; if (e.target.value.trim() !== s.VOICEREAD_NAME) change('VOICEREAD_NAME', e.target.value.trim()); else draw(); },
          onkeydown: function (e) { if (e.key === 'Enter') e.target.blur(); } });
      }),
      setting('VOICEREAD_MODEL', 'Voice model', 'A change downloads the model it needs on the next start.', function (locked) {
        return h('select', { 'aria-label': 'Voice model', disabled: locked || state.locked.indexOf('VOICEREAD_QUANT') >= 0 || !!busy, onchange: function (e) {
          var parts = e.target.value.split('/');
          act('settings', '/api/settings', { VOICEREAD_MODEL: parts[0], VOICEREAD_QUANT: parts[1] });
        } }, [['1.7b/Q8_0', 'Large, full quality (2.4 GB)'], ['1.7b/Q4_K_M', 'Large, compressed'], ['0.6b/Q8_0', 'Small'], ['0.6b/Q4_K_M', 'Small, compressed']]
          .map(function (o) { return h('option', { value: o[0], selected: quality === o[0] }, o[1]); }));
      }),
      choice('VOICEREAD_DEVICE', 'Speech is made on', 'Automatic uses the graphics card if there is one.', devices),
      choice('VOICEREAD_DESIGN_DEVICE', 'Described voices are made on', 'The processor keeps the graphics card free for speech.',
        [['CPU', 'Processor only'], ['Vulkan0', 'Graphics card 1'], ['Vulkan1', 'Graphics card 2']]),
      state.hasDirector ? choice('VOICEREAD_DIRECTOR_DEVICE', 'The director runs on', 'On the graphics card it is far faster; it lets go of the card after five minutes idle.',
        [['', 'Automatic'], ['CPU', 'Processor only']]) : null,
      setting('VOICEREAD_PORT', 'Port', 'The number after the colon in the address. The director uses the next one on this computer only.', function (locked) {
        return h('input', { type: 'number', min: 1024, max: 65000, value: s.VOICEREAD_PORT, 'aria-label': 'Port', disabled: locked,
          onfocus: function () { editing = true; },
          onblur: function (e) { editing = false; if (e.target.value !== s.VOICEREAD_PORT) change('VOICEREAD_PORT', e.target.value); else draw(); },
          onkeydown: function (e) { if (e.key === 'Enter') e.target.blur(); } });
      }));
  }

  function startupSection() {
    var st = state.startup;
    var windows = state.os === 'windows';
    return h('section', { id: 'startup' },
      h('h2', null, 'Start when this PC boots'),
      h('div', { class: 'setting' },
        h('div', { class: 'what' }, 'Start the companion when the PC is switched on'),
        h('div', { class: 'control' }, toggle('Start when this PC boots', st.installed, !!busy, function (on) {
          startupHelp = '';
          busy = 'startup'; tell(windows ? 'Windows is asking for permission. Answer its prompt.' : 'Your system is asking for an administrator password. Answer its prompt.'); draw();
          call('POST', '/api/startup', { on: on }).then(function (answer) {
            busy = ''; state = answer.state;
            if (answer.ok) tell(on ? 'Done. The companion will start by itself the next time this PC boots.' : 'Done. The companion no longer starts by itself.');
            else { tell('That could not be done from this page. Run this in ' + (windows ? 'a terminal opened with “Run as administrator”' : 'a terminal') + ' instead:', true); startupHelp = on ? st.command : st.undo; }
            draw();
          }, function (e) { busy = ''; tell(e.message, true); draw(); });
        })),
        h('div', { class: 'hint' }, 'It starts before anyone signs in and runs with no window. ' +
          (windows ? 'Switching this on also lets the speech server through Windows Firewall on private networks. ' : '') +
          'It needs an administrator’s permission once.' + (st.elsewhere ? ' A companion in another folder is set to start at boot now; switching this on replaces it.' : ''))),
      startupHelp ? h('code', { class: 'cmd', id: 'startup-command' }, startupHelp) : null);
  }

  function runSection() {
    var phase = state.phase;
    var up = phase === 'running' || phase === 'starting' || phase === 'downloading';
    return h('section', { id: 'run' },
      h('h2', null, 'Run'),
      h('div', { class: 'row-buttons' },
        up ? h('button', { type: 'button', id: 'restart', disabled: !!busy, onclick: function () { act('restart', '/api/restart'); } }, 'Restart') : null,
        up ? h('button', { type: 'button', id: 'stop', disabled: !!busy, onclick: function () { act('stop', '/api/stop'); } }, 'Stop')
          : h('button', { type: 'button', class: 'primary', id: 'start', disabled: !!busy || phase === 'stopping', onclick: function () { act('start', '/api/start'); } }, 'Start'),
        h('button', { type: 'button', id: 'quit', disabled: !!busy, onclick: function () {
          if (window.confirm('Quit the companion? It stops answering phones and this page closes down with it.' + (state.startup.installed ? ' It will start again the next time the PC boots.' : ''))) {
            act('quit', '/api/quit', null, function () { unreachable = true; state = null; });
          }
        } }, 'Quit the companion')),
      h('p', { class: 'quiet' }, 'Folder: ' + state.folder));
  }

  function logSection() {
    function tab(name, label) {
      return h('button', { type: 'button', 'aria-pressed': logName === name ? 'true' : 'false', onclick: function () {
        logName = logName === name ? '' : name; logText = ''; draw(); loadLog();
      } }, label);
    }
    return h('section', { id: 'log' },
      h('h2', null, 'Logs'),
      h('div', { class: 'tabs' }, tab('companion', 'Companion'), tab('server', 'Speech server'), state.hasDirector ? tab('director', 'Director') : null),
      logName ? h('pre', { class: 'log', id: 'log-text', tabindex: '0' }, logText || 'Nothing here yet.') : null);
  }

  function loadLog() {
    if (!logName) return;
    var wanted = logName;
    call('GET', '/api/log?name=' + wanted).then(function (text) {
      if (wanted !== logName) return;
      var pre = document.getElementById('log-text');
      var atEnd = !pre || pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 8;
      logText = text;
      if (pre) { pre.textContent = text || 'Nothing here yet.'; if (atEnd) pre.scrollTop = pre.scrollHeight; }
    }, function () {});
  }

  /** Something that says which control has the keyboard, so it can have it back after a redraw. */
  function focusKey(el) {
    if (!el || el === document.body) return '';
    return el.id ? '#' + el.id : el.getAttribute('aria-label') ? '[aria-label="' + el.getAttribute('aria-label') + '"]' : '';
  }

  function draw() {
    var scroll = window.scrollY;
    var hadFocus = focusKey(document.activeElement);
    drawn = JSON.stringify([state, unreachable]);
    var kids = [];
    if (!state) {
      kids.push(h('div', { class: 'top' }, h('h1', null, 'VoiceRead Companion')));
      kids.push(h('section', null, h('h2', null, unreachable ? 'The companion is not running' : 'One moment…'),
        unreachable ? h('p', { id: 'gone' }, 'Start it again from the VoiceRead Companion shortcut, or by running voiceread-companion in its folder. This page will pick it up by itself.') : null));
    } else {
      kids.push(h('div', { class: 'top' }, h('h1', null, 'VoiceRead Companion'), statusLine()));
      if (unreachable) kids.push(h('p', { class: 'error' }, 'The companion has stopped answering. What is shown below is the last it said.'));
      if (state.pending) {
        kids.push(h('div', { class: 'pending', id: 'pending' }, h('span', null, 'Your changes are saved. They take effect when the companion restarts.'),
          h('button', { type: 'button', disabled: !!busy, onclick: function () { act('restart', '/api/restart'); } }, 'Restart now')));
      }
      if (note) kids.push(h('p', { class: noteIsError ? 'error' : 'quiet', id: 'note', role: 'status' }, note));
      kids.push(connectSection(), settingsSection(), startupSection(), runSection(), logSection());
    }
    app.replaceChildren.apply(app, kids);
    window.scrollTo(0, scroll);
    if (hadFocus) {
      var again = null;
      try { again = app.querySelector(hadFocus); } catch (e) { again = null; }
      if (again && !again.disabled) again.focus({ preventScroll: true });
    }
    var pre = document.getElementById('log-text');
    if (pre) pre.scrollTop = pre.scrollHeight;
  }

  draw();
  refresh();
  setInterval(function () { if (!busy) refresh(); if (logName && !document.hidden) loadLog(); }, 1000);
})();
