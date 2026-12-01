/* QS Deals website: talk to the "QConnect for QS Deals" Chrome extension so Skip Trace works on the web, like QConnect on the PC */
(function () {
  const EID = 'dnkfgialhidmmgafdknjabpegcdofmll';
  const W = window.QCWEB = {ok: false, v: '', id: EID, st: null, cbs: [], tried: false};
  const send = m => new Promise(res => { try { if (!(window.chrome && chrome.runtime && chrome.runtime.sendMessage)) return res(null);
    chrome.runtime.sendMessage(EID, m, r => { const e = chrome.runtime.lastError; res(e ? null : r); }); } catch (e) { res(null); } });
  const pub = (r) => ({enabled: true, chrome: 'running', chromePath: 'web', ext: W.ok, extV: W.v, extOld: false, tux: (r && r.tux) || {installed: false, enabled: false},
    vpn: (r && r.vpn) || (W.st && W.st.vpn) || {}, shown: false, visible: false, err: '', setup: true, platform: 'web', web: true});
  async function status(force) { const r = await send({op: 'status', force: !!force}); if (!r) { W.ok = false; return pub(null); } W.ok = true; W.v = r.v || W.v; W.st = pub(r); return W.st; }
  W.call = async m => { m = m || {}; const a = m.a;
    if (a === 'op') { const r = await send({op: m.op, path: m.path, url: m.url}); if (r == null) { W.ok = false; return {s: 'down'}; } return r; }
    if (a === 'status') return status(false);
    if (a === 'vpn') return status(true);
    if (a === 'show') { await send({op: 'focus'}); return W.st || pub(null); }
    if (a === 'hide') { await send({op: 'hide'}); return W.st || pub(null); }
    if (a === 'log') return '';
    return W.st || status(false); };
  W.on = cb => { W.cbs = [cb]; };
  W.check = async force => { const was = W.ok, st = await status(force); W.tried = true; W.cbs.forEach(f => { try { f(st); } catch (e) {} });
    if (was !== W.ok) try { W.rerender && W.rerender(); } catch (e) {} return st; };
  W.check(true); setInterval(() => W.check(false), 15000);
})();
