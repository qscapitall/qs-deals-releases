/* QS Deals Skip Trace fixes v3 (DOM-only, loaded after app.js):
   auto-Continue, Skip this person, name cleaner, stuck watchdog, louder alarm + sound choices. */
(function () {
  try {
    var ALARMS = {classic: 'Classic alarm', soft: 'Soft chime', bell: 'Bell', urgent: 'Urgent', digital: 'Digital beep'};
    var kind = function () { try { return localStorage.getItem('qs_skAlarm') || 'classic'; } catch (e) { return 'classic'; } };
    var muted = false, AC = null;
    var chime = function (k) {
      if (muted && !k) return;
      try {
        AC = AC || new (window.AudioContext || window.webkitAudioContext)();
        if (AC.state === 'suspended') AC.resume();
        var P = {classic: [[659.25, 987.77, 659.25, 987.77], 'sine', 0.34, 0.24], soft: [[523.25, 783.99], 'sine', 0.18, 0.28],
          bell: [[880, 880, 880], 'triangle', 0.32, 0.35], urgent: [[987.77, 659.25, 987.77, 659.25, 987.77, 659.25], 'sine', 0.36, 0.18],
          digital: [[1244.5, 1244.5, 1244.5], 'square', 0.14, 0.2]}[k || kind()] || [[659.25, 987.77, 659.25, 987.77], 'sine', 0.34, 0.24];
        P[0].forEach(function (f, i) { var o = AC.createOscillator(), g = AC.createGain(), at = AC.currentTime + i * P[3];
          o.type = P[1]; o.frequency.setValueAtTime(f, at);
          g.gain.setValueAtTime(0.0001, at); g.gain.exponentialRampToValueAtTime(P[2], at + 0.03);
          g.gain.exponentialRampToValueAtTime(0.0001, at + 0.5); o.connect(g).connect(AC.destination); o.start(at); o.stop(at + 0.55); });
        if (navigator.vibrate) navigator.vibrate(60);
      } catch (e) {}
    };
    var JOB_KEY = 'qsda.v1.skipjob';
    var loadJob = function () { try { return JSON.parse(localStorage.getItem(JOB_KEY) || 'null'); } catch (e) { return null; } };
    var saveJob = function (j) { try { localStorage.setItem(JOB_KEY, JSON.stringify(j)); } catch (e) {} };
    var SUF = {JR: 1, SR: 1, II: 1, III: 1, IV: 1, MD: 1, ESQ: 1, ETAL: 1, TRUSTEE: 1, ESTATE: 1};
    var fixName = function (f, l) {
      var ft = String(f || '').toUpperCase().replace(/\./g, '').split(/\s+/).filter(Boolean);
      var lt = String(l || '').toUpperCase().replace(/\./g, '').split(/\s+/).filter(function (x) { return x && !SUF[x]; });
      if (ft.length > 1 && ft[0].length === 1) ft = ft.slice(1);
      if (lt.length > 1) lt = lt.filter(function (x) { return x.length > 1; });
      return {first: ft[0] || '', last: lt.length ? lt[lt.length - 1] : ''};
    };
    (function applySkipTarget() {
      var tgt = sessionStorage.getItem('qs_skipfix_target'); if (!tgt) return;
      var j = loadJob(); if (!j || !j.rows) return;
      var parts = tgt.split('|'), last = parts[0], first = parts[1] || '', done = false;
      j.rows.forEach(function (r) { if (done || r.s !== 'q' || !r.in) return;
        var who = ((r.in.owner || '') + ' ' + (r.in.first || '') + ' ' + (r.in.last || '')).toUpperCase();
        if (last && who.indexOf(last) >= 0 && (!first || who.indexOf(first) >= 0)) { r.s = 'none'; done = true; } });
      if (done) { j.i = j.rows.filter(function (r) { return r.s !== 'q'; }).length; j.paused = true; j.running = false; saveJob(j);
        sessionStorage.removeItem('qs_skipfix_target'); sessionStorage.setItem('qs_skipfix_resume', '1');
        if (!sessionStorage.getItem('qs_skipfix_skiploaded')) { sessionStorage.setItem('qs_skipfix_skiploaded', '1');
          setTimeout(function () { location.reload(); }, 300); } }
      else sessionStorage.removeItem('qs_skipfix_target');
    })();
    (function cleanStored() {
      var j = loadJob(); if (!j || !j.rows) return;
      var changed = false;
      j.rows.forEach(function (r) { if (r.s === 'skip') { r.s = 'none'; changed = true; } });
      j.rows.forEach(function (r) {
        if (r.s !== 'q' || !r.in) return;
        if (r.in.first && r.in.last) { var n = fixName(r.in.first, r.in.last);
          if (n.first !== String(r.in.first).toUpperCase() || n.last !== String(r.in.last).toUpperCase()) { r.in.first = n.first; r.in.last = n.last; changed = true; } }
        if (r.in.owner) { var t = String(r.in.owner).replace(/,/g, ' ').split(/\s+/).filter(function (x) { return x.length > 1 && !SUF[x.toUpperCase()]; });
          if (t.length >= 2 && t.join(' ') !== r.in.owner) { r.in.owner = t.join(' '); changed = true; } }
      });
      if (changed && !sessionStorage.getItem('qs_skipfix_cleaned2')) {
        saveJob(j); sessionStorage.setItem('qs_skipfix_cleaned2', '1'); sessionStorage.setItem('qs_skipfix_resume', '1');
        setTimeout(function () { location.reload(); }, 400);
      }
    })();
    var curName = function () {
      var e = document.querySelector('#s-skip .skcur');
      var t = e ? e.textContent.replace(/Looking up/i, '').trim() : '';
      if (t && !/^(Paused|Finished|Stopped)/i.test(t)) { try { sessionStorage.setItem('qs_skipfix_lastcur', t); } catch (err) {} return t; }
      try { return sessionStorage.getItem('qs_skipfix_lastcur') || ''; } catch (err) { return ''; }
    };
    var toast2 = function (m) { var t = document.querySelector('#toast'); if (t) { t.textContent = m; t.classList.add('on'); setTimeout(function () { t.classList.remove('on'); }, 2200); } };
    var skipping = false;
    var markSkip = function (last, first) {
      var j = loadJob(); if (!j || !j.rows) return false;
      var done = false;
      j.rows.forEach(function (r) { if (done || r.s !== 'q' || !r.in) return;
        var who = ((r.in.owner || '') + ' ' + (r.in.first || '') + ' ' + (r.in.last || '')).toUpperCase();
        if (last && who.indexOf(last) >= 0 && (!first || who.indexOf(first) >= 0)) { r.s = 'none'; done = true; } });
      if (!done) { var q = j.rows.find(function (r) { return r.s === 'q'; }); if (q) { q.s = 'none'; done = true; } }
      if (done) { j.i = j.rows.filter(function (r) { return r.s !== 'q'; }).length; j.paused = true; j.running = false; saveJob(j); }
      return done;
    };
    var skipCurrent = function () {
      if (skipping) return; skipping = true;
      var btn = document.querySelector('#sk-skipone-btn'); if (btn) { btn.textContent = 'Skipping…'; btn.disabled = true; }
      var name = curName(), parts = name.toUpperCase().split(/\s+/).filter(function (x) { return x.length > 1; });
      var last = parts.length ? parts[parts.length - 1] : '', first = parts[0] || '';
      sessionStorage.setItem('qs_skipfix_target', last + '|' + first);
      sessionStorage.removeItem('qs_skipfix_skiploaded');
      toast2('Marking not found. Moving on…');
      markSkip(last, first);
      var pause = document.querySelector('#s-skip .skrun [data-skpause]');
      if (pause) pause.click();
      [400, 900, 1400, 1900].forEach(function (ms) { setTimeout(function () { markSkip(last, first); }, ms); });
      setTimeout(function () { markSkip(last, first); sessionStorage.setItem('qs_skipfix_resume', '1'); location.reload(); }, pause ? 2200 : 600);
    };
    var userPaused = false;
    document.addEventListener('click', function (e) {
      if (!e.isTrusted) return;
      if (e.target.closest && e.target.closest('[data-skpause]')) userPaused = true;
      if (e.target.closest && e.target.closest('[data-skcont]')) userPaused = false;
    }, true);
    var lastKey = '', clicks = 0, nextAt = 0, waits = [3000, 5000, 10000, 20000, 30000];
    var stuckKey = '', stuckSince = 0;
    var alarmT = null, alarmOn = false;
    var setAlarm = function (on) {
      if (on === alarmOn) return; alarmOn = on;
      clearInterval(alarmT); alarmT = null;
      var old = document.querySelector('#sk-stopalarm'); if (old) old.remove();
      if (!on) return;
      chime(); alarmT = setInterval(function () { chime(); }, 12000);
      var d = document.createElement('div'); d.id = 'sk-stopalarm';
      d.style.cssText = 'position:fixed;left:50%;bottom:22px;transform:translateX(-50%);z-index:210;display:flex;align-items:center;gap:10px;background:#1760F0;color:#fff;padding:12px 16px;border-radius:999px;box-shadow:0 12px 32px rgba(23,96,240,.4);font-size:14px;max-width:92vw';
      d.innerHTML = '<span><b>Skip trace stopped</b> — press Continue</span><button id="sk-stopmute" style="background:rgba(255,255,255,.18);color:#fff;border:0;border-radius:999px;padding:5px 11px;cursor:pointer;font-size:13px">Mute</button>';
      document.body.appendChild(d);
      d.querySelector('#sk-stopmute').onclick = function (e) { muted = !muted; e.target.textContent = muted ? 'Unmute' : 'Mute'; if (!muted) chime(); };
    };
    setInterval(function () {
      try {
        var pause = document.querySelector('#s-skip .skrun [data-skpause]');
        var cont = document.querySelector('#s-skip .skrun [data-skcont]') || document.querySelector('#s-skip [data-skcont]');
        var anchor = pause || cont;
        if (anchor && !document.querySelector('#sk-skipone-btn')) {
          var b = document.createElement('button'); b.className = 'btn sm'; b.id = 'sk-skipone-btn'; b.textContent = 'Skip this person';
          b.onclick = skipCurrent; anchor.after(b);
        }
        var apply = document.querySelector('#sk-apply');
        if (apply && !document.querySelector('#sk-alarm-sound')) {
          var wrap = document.createElement('div'); wrap.className = 'qbrow'; wrap.style.marginTop = '10px';
          wrap.innerHTML = '<label class="qbf" style="flex:1"><span>Stop alarm sound</span><select id="sk-alarm-sound">' +
            Object.keys(ALARMS).map(function (k) { return '<option value="' + k + '"' + (kind() === k ? ' selected' : '') + '>' + ALARMS[k] + '</option>'; }).join('') +
            '</select></label><button class="btn sm" id="sk-alarm-test">Play</button>';
          apply.parentElement.before(wrap);
          wrap.querySelector('#sk-alarm-sound').onchange = function (e) { try { localStorage.setItem('qs_skAlarm', e.target.value); } catch (err) {} chime(e.target.value); };
          wrap.querySelector('#sk-alarm-test').onclick = function () { chime(wrap.querySelector('#sk-alarm-sound').value); };
        }
        /* time watchdog: same person, count not moving for 2 minutes while Running = stuck, skip them */
        var ring0 = document.querySelector('#s-skip .skring2');
        var sKey = curName() + '|' + (ring0 ? ring0.textContent : '');
        if (sKey !== stuckKey) { stuckKey = sKey; stuckSince = Date.now(); }
        else if (pause && curName() && !skipping && Date.now() - stuckSince > 120000) {
          toast2('Stuck on this person 2 minutes. Marking not found and moving on'); stuckSince = Date.now(); skipCurrent(); return;
        }
        setAlarm(!!cont && !userPaused);
        if (!cont || userPaused || skipping) return;
        var resume = sessionStorage.getItem('qs_skipfix_resume');
        var ring = document.querySelector('#s-skip .skring2');
        var key = curName() + '|' + (ring ? ring.textContent : '');
        if (key !== lastKey) { lastKey = key; clicks = 0; nextAt = Date.now() + (resume ? 1500 : 3000); }
        if (Date.now() < nextAt) return;
        sessionStorage.removeItem('qs_skipfix_resume');
        clicks++;
        if (clicks >= 3) { toast2('Stuck on this person 3 times. Marking not found and moving on'); clicks = 0; lastKey = ''; skipCurrent(); return; }
        toast2('Skip trace stopped. Continuing by itself…');
        nextAt = Date.now() + waits[Math.min(clicks, waits.length - 1)];
        cont.click();
      } catch (e) {}
    }, 1000);
  } catch (e) {}
})();
