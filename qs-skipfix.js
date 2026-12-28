/* QS Deals Skip Trace fixes (loaded after app.js): auto-Continue, Skip this person,
   name cleaner, stuck-person watchdog, louder alarm with sound choices. */
(function () {
  try {
    var ALARMS = {classic: 'Classic alarm', soft: 'Soft chime', bell: 'Bell', urgent: 'Urgent', digital: 'Digital beep'};
    var alarmKind = function () { try { return localStorage.getItem('qs_skAlarm') || 'classic'; } catch (e) { return 'classic'; } };
    var AC = null;
    window.skStopChime = function (kind) {
      if (typeof SK !== 'undefined' && SK.mute && !kind) return;
      try {
        AC = AC || new (window.AudioContext || window.webkitAudioContext)();
        if (AC.state === 'suspended') AC.resume();
        var P = {classic: [[659.25, 987.77, 659.25, 987.77], 'sine', 0.34, 0.24], soft: [[523.25, 783.99], 'sine', 0.18, 0.28],
          bell: [[880, 880, 880], 'triangle', 0.32, 0.35], urgent: [[987.77, 659.25, 987.77, 659.25, 987.77, 659.25], 'sine', 0.36, 0.18],
          digital: [[1244.5, 1244.5, 1244.5], 'square', 0.14, 0.2]}[kind || alarmKind()] || [[659.25, 987.77, 659.25, 987.77], 'sine', 0.34, 0.24];
        P[0].forEach(function (f, i) { var o = AC.createOscillator(), g = AC.createGain(), at = AC.currentTime + i * P[3];
          o.type = P[1]; o.frequency.setValueAtTime(f, at);
          g.gain.setValueAtTime(0.0001, at); g.gain.exponentialRampToValueAtTime(P[2], at + 0.03);
          g.gain.exponentialRampToValueAtTime(0.0001, at + 0.5); o.connect(g).connect(AC.destination); o.start(at); o.stop(at + 0.55); });
        if (navigator.vibrate) navigator.vibrate(60);
      } catch (e) {}
    };
    /* louder alarm, repeats every 12s, until Continue */
    var stopT = null;
    window.skStopAlarm = function (on) {
      clearInterval(stopT); stopT = null; var old = document.querySelector('#sk-stopalarm'); if (old) old.remove();
      if (!on || typeof SK === 'undefined' || !SK.job) return;
      var j = SK.job; skStopChime(); stopT = setInterval(function () { skStopChime(); }, 12000);
      try { skNotify('Skip trace stopped', 'Paused at ' + j.i + ' of ' + j.rows.length + '. Press Continue in QS Deals.'); } catch (e) {}
      var d = document.createElement('div'); d.id = 'sk-stopalarm';
      d.style.cssText = 'position:fixed;left:50%;bottom:22px;transform:translateX(-50%);z-index:210;display:flex;align-items:center;gap:10px;background:#1760F0;color:#fff;padding:12px 16px;border-radius:999px;box-shadow:0 12px 32px rgba(23,96,240,.4);font-size:14px;cursor:pointer;max-width:92vw';
      d.innerHTML = '<span><b>Skip trace stopped</b> · ' + j.i + ' of ' + j.rows.length + ' — press Continue</span>' +
        '<button id="sk-stopmute" style="background:rgba(255,255,255,.18);color:#fff;border:0;border-radius:999px;padding:5px 11px;cursor:pointer;font-size:13px">' + (SK.mute ? 'Unmute' : 'Mute') + '</button>';
      document.body.appendChild(d);
      d.onclick = function (e) { if (e.target.id === 'sk-stopmute') return; SK.tab = 'run'; go('skip'); };
      document.querySelector('#sk-stopmute').onclick = function (e) { e.stopPropagation(); SK.mute = !SK.mute; e.target.textContent = SK.mute ? 'Unmute' : 'Mute'; if (!SK.mute) skStopChime(); };
    };
    /* name cleaner: "Daniella / P Bryant" -> Daniella Bryant; drop Jr/Sr/II and stray initials */
    var SUF = {JR: 1, SR: 1, II: 1, III: 1, IV: 1, MD: 1, ESQ: 1, ETAL: 1, TRUSTEE: 1, ESTATE: 1};
    var cleanName = function (p) {
      var fix = function (f, l) {
        var ft = String(f || '').toUpperCase().replace(/\./g, '').split(/\s+/).filter(Boolean);
        var lt = String(l || '').toUpperCase().replace(/\./g, '').split(/\s+/).filter(function (x) { return x && !SUF[x]; });
        if (ft.length > 1 && ft[0].length === 1) ft = ft.slice(1);
        if (lt.length > 1) lt = lt.filter(function (x) { return x.length > 1; });
        return {first: ft[0] || '', last: lt.length ? lt[lt.length - 1] : ''};
      };
      if (p && p.first && p.last) { var n = fix(p.first, p.last); p = Object.assign({}, p, n); }
      else if (p && p.owner) { var t = String(p.owner).replace(/,/g, ' ').split(/\s+/).filter(function (x) { return x.length > 1 && !SUF[x.toUpperCase()]; });
        if (t.length >= 2) p = Object.assign({}, p, {owner: t.join(' ')}); }
      return p;
    };
    var forceSkip = '';
    if (typeof skipCore === 'function') {
      var origCore = skipCore;
      window.skipCore = function (p) {
        p = cleanName(p);
        var who = ((p && (p.owner || ((p.first || '') + ' ' + (p.last || '')))) || '').toUpperCase();
        if (forceSkip && who.indexOf(forceSkip) >= 0) { forceSkip = ''; SKIP.skipOne = true; return Promise.resolve({s: 'check'}); }
        return origCore(p);
      };
    }
    /* watchdog: auto-Continue, Skip this person button, alarm picker, stuck auto-skip */
    var lastKey = '', clicks = 0, nextAt = 0, waits = [15000, 30000, 60000, 120000, 300000];
    setInterval(function () {
      try {
        if (typeof SK === 'undefined' || typeof SKIP === 'undefined') return;
        /* Skip this person button next to Pause */
        var pause = document.querySelector('#s-skip .skrun [data-skpause]');
        var contBtn = document.querySelector('#s-skip .skrun [data-skcont]');
        var anchor = pause || contBtn;
        if (anchor && !document.querySelector('#sk-skipone-btn')) {
          var b = document.createElement('button'); b.className = 'btn sm'; b.id = 'sk-skipone-btn'; b.textContent = 'Skip this person';
          b.onclick = function () {
            var parts = String(SK.cur || '').toUpperCase().split(/\s+/).filter(function (x) { return x.length > 1; });
            if (parts.length) forceSkip = parts[parts.length - 1];
            SKIP.skipOne = true; try { toast('Skipping this person…'); } catch (e) {}
            var c = document.querySelector('#s-skip .skrun [data-skcont]'); if (c) c.click();
          };
          anchor.after(b);
        }
        /* alarm sound picker in Timers card */
        var apply = document.querySelector('#sk-apply');
        if (apply && !document.querySelector('#sk-alarm-sound')) {
          var wrap = document.createElement('div'); wrap.className = 'qbrow'; wrap.style.marginTop = '10px';
          wrap.innerHTML = '<label class="qbf" style="flex:1"><span>Stop alarm sound</span><select id="sk-alarm-sound">' +
            Object.keys(ALARMS).map(function (k) { return '<option value="' + k + '"' + (alarmKind() === k ? ' selected' : '') + '>' + ALARMS[k] + '</option>'; }).join('') +
            '</select></label><button class="btn sm" id="sk-alarm-test">Play</button>';
          apply.parentElement.before(wrap);
          wrap.querySelector('#sk-alarm-sound').onchange = function (e) { try { localStorage.setItem('qs_skAlarm', e.target.value); } catch (err) {} skStopChime(e.target.value); };
          wrap.querySelector('#sk-alarm-test').onclick = function () { skStopChime(wrap.querySelector('#sk-alarm-sound').value); };
        }
        /* auto-Continue: stopped, not paused by the user, Continue showing */
        var cont = document.querySelector('#s-skip .skrun [data-skcont]');
        if (!cont || SK.run || SKIP.stop || !SK.job) { if (SK.run) { /* progress resets below */ } return; }
        var key = (SK.cur || '') + '|' + SK.job.i;
        if (key !== lastKey) { lastKey = key; clicks = 0; nextAt = Date.now() + 3000; }
        if (Date.now() < nextAt) return;
        clicks++;
        if (clicks >= 5 && SK.cur) { /* stuck on same person 5 stops: skip them */
          var parts = String(SK.cur).toUpperCase().split(/\s+/).filter(function (x) { return x.length > 1; });
          forceSkip = parts.length ? parts[parts.length - 1] : '';
          try { toast('Stuck on this person 5 times. Skipping them and moving on'); } catch (e) {}
          clicks = 0; lastKey = '';
        } else {
          try { toast('Skip trace stopped. Continuing by itself…'); } catch (e) {}
        }
        nextAt = Date.now() + waits[Math.min(clicks, waits.length - 1)];
        cont.click();
      } catch (e) {}
    }, 1000);
  } catch (e) {}
})();
