// QBlast server for QS Deals. Runs on the Cloudflare Workers free plan with a D1 database.
// Keeps the Telnyx key secret, sends campaigns from a 1-minute schedule, receives replies and delivery reports.
const TX = 'https://api.telnyx.com/v2';
const STOP = /^\s*(stop|stopall|end|cancel|unsubscribe|quit|revoke|optout|opt out|remove me)\s*[.!]*\s*$/i;
const START = /^\s*(start|unstop|yes start)\s*$/i;
const BATCH = 40; // Telnyx calls per run; free plan allows 50 outgoing requests per run
const DEF = {alertUnder: 20, pauseUnder: 5, failPct: 8, qStart: 9, qEnd: 20, rate: 0.004, fee: 0.0035, campFee: 10, numFee: 1.1, sumHour: 21};
const FEED = 'https://raw.githubusercontent.com/qscapitall/qs-deals-releases/main/latest.json';
const now = () => Date.now();
const d10 = x => String(x || '').replace(/\D/g, '').replace(/^1(?=\d{10}$)/, '').slice(-10);
const e164 = d => '+1' + d10(d);
const ckey = x => /^g:/.test(String(x || '')) ? 'g:' + String(x).slice(2).split(',').map(d10).filter(v => v.length === 10).sort().join(',') : d10(x); // a group chat is 'g:' + the other people's numbers

export const SCHEMA = `
CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE IF NOT EXISTS camps(id INTEGER PRIMARY KEY, name TEXT, body TEXT, st TEXT, why TEXT, start INTEGER, nums TEXT, list TEXT, total INTEGER DEFAULT 0, sent INTEGER DEFAULT 0, deliv INTEGER DEFAULT 0, fail INTEGER DEFAULT 0, replies INTEGER DEFAULT 0, optouts INTEGER DEFAULT 0, est REAL DEFAULT 0, cost REAL DEFAULT 0, by TEXT, at INTEGER);
CREATE TABLE IF NOT EXISTS msgs(id INTEGER PRIMARY KEY, tid TEXT, camp INTEGER, dir TEXT, frm TEXT, too TEXT, body TEXT, st TEXT, err TEXT, seg INTEGER DEFAULT 1, est REAL DEFAULT 0, cost REAL, at INTEGER, sat INTEGER, tz TEXT, name TEXT, by TEXT);
CREATE UNIQUE INDEX IF NOT EXISTS msgs_tid ON msgs(tid);
CREATE INDEX IF NOT EXISTS msgs_q ON msgs(st, camp, id);
CREATE INDEX IF NOT EXISTS msgs_to ON msgs(too, at);
CREATE INDEX IF NOT EXISTS msgs_at ON msgs(at);
CREATE TABLE IF NOT EXISTS convs(ph TEXT PRIMARY KEY, name TEXT, num TEXT, last TEXT, lat INTEGER, unread INTEGER DEFAULT 0, label TEXT, camp INTEGER, addr TEXT, lead TEXT, replied INTEGER DEFAULT 0);
CREATE INDEX IF NOT EXISTS convs_lat ON convs(lat);
CREATE TABLE IF NOT EXISTS nums(ph TEXT PRIMARY KEY, nid TEXT, st TEXT, dlc TEXT, dflt INTEGER DEFAULT 0, day TEXT, sent INTEGER DEFAULT 0, fail INTEGER DEFAULT 0, why TEXT, city TEXT);
CREATE TABLE IF NOT EXISTS optouts(ph TEXT PRIMARY KEY, at INTEGER, why TEXT);
CREATE TABLE IF NOT EXISTS tpl(id INTEGER PRIMARY KEY, name TEXT, cat TEXT, body TEXT, at INTEGER);
CREATE TABLE IF NOT EXISTS ledger(id INTEGER PRIMARY KEY, at INTEGER, kind TEXT, amt REAL, note TEXT);
CREATE TABLE IF NOT EXISTS notes(id INTEGER PRIMARY KEY, at INTEGER, kind TEXT, title TEXT, body TEXT, link TEXT, uid TEXT);
CREATE TABLE IF NOT EXISTS devs(k TEXT PRIMARY KEY, uid TEXT, plat TEXT, prefs TEXT, at INTEGER, seen INTEGER);
`;

/* ---------- helpers ---------- */
const H = {'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'authorization, content-type', 'Access-Control-Allow-Methods': 'GET, POST, OPTIONS', 'Content-Type': 'application/json'};
const J = (o, s = 200) => new Response(JSON.stringify(o), {status: s, headers: H});
class Err extends Error { constructor(m, s = 400) { super(m); this.s = s; } }
async function tx(env, path, opt = {}) {
  const r = await fetch(TX + path, {method: opt.method || 'GET', headers: {Authorization: 'Bearer ' + env.TELNYX_KEY, 'Content-Type': 'application/json', Accept: 'application/json'}, body: opt.body ? JSON.stringify(opt.body) : undefined});
  let j = {}; try { j = await r.json(); } catch (e) {}
  if (!r.ok) { const e = (j.errors && j.errors[0]) || {}; throw new Err('Telnyx: ' + (e.detail || e.title || r.status), r.status === 401 ? 400 : 502); }
  return j;
}
const all = async (env, q, ...a) => (await env.DB.prepare(q).bind(...a).all()).results || [];
const one = (env, q, ...a) => env.DB.prepare(q).bind(...a).first();
const run = (env, q, ...a) => env.DB.prepare(q).bind(...a).run();
/* webhook path secret: the HOOK setting if there is one, otherwise made here once and kept in the database */
async function hookKey(env) { if (env.HOOK) return env.HOOK; let h = await kvGet(env, 'hook', ''); if (!h) { h = [...crypto.getRandomValues(new Uint8Array(18))].map(b => b.toString(16).padStart(2, '0')).join(''); await kvSet(env, 'hook', h); } return h; }
async function kvGet(env, k, d) { const r = await one(env, 'SELECT v FROM kv WHERE k=?', k); if (!r) return d; try { return JSON.parse(r.v); } catch (e) { return d; } }
const kvSet = (env, k, v) => run(env, 'INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v', k, JSON.stringify(v));
const note = (env, kind, title, body, link, uid) => run(env, 'INSERT INTO notes(at,kind,title,body,link,uid) VALUES(?,?,?,?,?,?)', now(), kind, String(title || '').slice(0, 140), String(body || '').slice(0, 600), link || '', uid || null);
const fmtPh = d => d && d.length === 10 ? `(${d.slice(0, 3)}) ${d.slice(3, 6)}-${d.slice(6)}` : d || '';
const cityOf = a => { const p = String(a || '').split(',').map(x => x.trim()).filter(Boolean); return p.length >= 3 ? p[1] + ', ' + p[2].replace(/\s*\d{5}.*$/, '') : p.length === 2 ? p[1] : ''; };
const sets = async env => ({...DEF, ...(await kvGet(env, 'settings', {}))});
export function segs(t) {
  t = String(t || ''); const gsm = /^[@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !"#¤%&'()*+,\-./0-9:;<=>?¡A-ZÄÖÑÜ§¿a-zäöñüà^{}\\[~\]|€]*$/.test(t);
  if (gsm) { const n = [...t].reduce((a, c) => a + ('^{}\\[~]|€'.includes(c) ? 2 : 1), 0); return {n: n <= 160 ? 1 : Math.ceil(n / 153), len: n, gsm: true}; }
  const n = [...t].length; return {n: n <= 70 ? 1 : Math.ceil(n / 67), len: n, gsm: false};
}
function localHour(tz, t = now()) { try { return +new Intl.DateTimeFormat('en-US', {timeZone: tz || 'America/New_York', hour: 'numeric', hourCycle: 'h23'}).format(t); } catch (e) { return 12; } }
const today = () => new Date().toISOString().slice(0, 10);

/* ---------- sign-in: Firebase ID token + team member check ---------- */
let JWKS = null, JWKS_AT = 0; const MEM = new Map();
const b64u = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)), c => c.charCodeAt(0));
async function who(req, env) {
  const tok = (req.headers.get('authorization') || '').replace(/^Bearer\s+/i, ''); if (!tok) throw new Err('Sign in to QS Deals first', 401);
  const [h, p, s] = tok.split('.'); if (!s) throw new Err('Bad sign-in', 401);
  const hd = JSON.parse(new TextDecoder().decode(b64u(h))), cl = JSON.parse(new TextDecoder().decode(b64u(p)));
  if (cl.aud !== env.PROJECT_ID || cl.iss !== 'https://securetoken.google.com/' + env.PROJECT_ID || cl.exp * 1000 < now() || !cl.sub) throw new Err('Sign in again', 401);
  if (!JWKS || now() - JWKS_AT > 3600e3) { JWKS = (await (await fetch('https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com')).json()).keys; JWKS_AT = now(); }
  const jwk = JWKS.find(k => k.kid === hd.kid); if (!jwk) throw new Err('Sign in again', 401);
  const key = await crypto.subtle.importKey('jwk', jwk, {name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256'}, false, ['verify']);
  if (!await crypto.subtle.verify('RSASSA-PKCS1-v1_5', key, b64u(s), new TextEncoder().encode(h + '.' + p))) throw new Err('Bad sign-in', 401);
  const c = MEM.get(cl.sub); if (c && now() - c.at < 600e3) return c;
  const r = await fetch(`https://firestore.googleapis.com/v1/projects/${env.PROJECT_ID}/databases/(default)/documents/teams/${env.TEAM_ID}/members/${cl.sub}`, {headers: {Authorization: 'Bearer ' + tok}});
  if (!r.ok) throw new Err('You are not on this team', 403);
  const f = (await r.json()).fields || {}, role = (f.role || {}).stringValue, status = (f.status || {}).stringValue;
  const tabs = ((f.tabs || {}).arrayValue || {}).values; const tl = tabs ? tabs.map(v => v.stringValue) : null;
  if (status !== 'active') throw new Err('Your team access is not active', 403);
  const m = {uid: cl.sub, name: (f.name || {}).stringValue || cl.email || '', role, admin: ['owner', 'admin'].includes(role), at: now()};
  m.use = m.admin || (tl ? tl.includes('qblast') : ['dispo', 'acq'].includes(role)); m.write = m.use && role !== 'viewer';
  if (!m.use && role !== 'viewer') throw new Err('Your role does not include QBlast', 403);
  MEM.set(cl.sub, m); return m;
}

/* ---------- webhook from Telnyx ---------- */
async function verifyHook(req, env, raw) {
  if (!env.TELNYX_PUB) return true;
  const sig = req.headers.get('telnyx-signature-ed25519'), ts = req.headers.get('telnyx-timestamp'); if (!sig || !ts) return false;
  if (Math.abs(now() / 1000 - +ts) > 300) return false;
  try { const k = await crypto.subtle.importKey('raw', b64u(env.TELNYX_PUB), {name: 'Ed25519'}, false, ['verify']);
    return await crypto.subtle.verify('Ed25519', k, b64u(sig), new TextEncoder().encode(ts + '|' + raw)); } catch (e) { return false; }
}
export async function hook(env, ev) {
  const d = ev.data || {}, t = d.event_type, p = d.payload || {};
  if (d.id && await one(env, 'SELECT 1 FROM kv WHERE k=?', 'ev:' + d.id)) return;
  if (d.id) await run(env, 'INSERT OR IGNORE INTO kv(k,v) VALUES(?,?)', 'ev:' + d.id, String(now()));
  if (t === 'message.received') {
    const from0 = d10(p.from && p.from.phone_number), to = d10(p.to && p.to[0] && p.to[0].phone_number), media = (p.media || []).map(m => m && m.url).filter(Boolean);
    const text = (String(p.text || '') + (media.length ? (p.text ? '\n' : '') + media.map(u => '[photo] ' + u).join('\n') : '')).slice(0, 2000);
    const mine = new Set((await all(env, 'SELECT ph FROM nums')).map(r => r.ph)); mine.add(to);
    const others = [...new Set([from0, ...[...(p.to || []), ...(p.cc || [])].map(x => d10(x && (x.phone_number || x)))])].filter(v => v.length === 10 && !mine.has(v));
    if (others.length > 1) { const g = 'g:' + others.sort().join(',');
      await run(env, 'INSERT OR IGNORE INTO msgs(tid,dir,frm,too,body,st,at,by) VALUES(?,?,?,?,?,?,?,?)', p.id || null, 'in', to, g, text, 'in', now(), from0);
      const gc = await one(env, 'SELECT 1 FROM convs WHERE ph=?', g);
      if (gc) await run(env, 'UPDATE convs SET last=?, lat=?, unread=unread+1, num=?, replied=1 WHERE ph=?', text, now(), to, g);
      else await run(env, 'INSERT INTO convs(ph,num,last,lat,unread,replied,label) VALUES(?,?,?,?,1,1,?)', g, to, text, now(), 'Group');
      await note(env, 'sms', 'Group text from ' + fmtPh(from0), text, 'qb:' + g); return; }
    const from = from0;
    await run(env, 'INSERT OR IGNORE INTO msgs(tid,dir,frm,too,body,st,at) VALUES(?,?,?,?,?,?,?)', p.id || null, 'in', to, from, text, 'in', now());
    const cv = await one(env, 'SELECT * FROM convs WHERE ph=?', from);
    const last = await one(env, "SELECT camp FROM msgs WHERE too=? AND dir='out' AND camp IS NOT NULL ORDER BY id DESC LIMIT 1", from);
    const camp = (last && last.camp) || (cv && cv.camp) || null;
    if (cv) await run(env, 'UPDATE convs SET last=?, lat=?, unread=unread+1, num=?, replied=1 WHERE ph=?', text, now(), to, from);
    else await run(env, 'INSERT INTO convs(ph,num,last,lat,unread,camp,replied) VALUES(?,?,?,?,1,?,1)', from, to, text, now(), camp);
    if (camp && !(cv && cv.replied)) await run(env, 'UPDATE camps SET replies=replies+1 WHERE id=?', camp);
    const cv2 = await one(env, 'SELECT c.name, c.addr, (SELECT name FROM camps WHERE id=c.camp) cname FROM convs c WHERE ph=?', from) || {}, who = cv2.name || fmtPh(from), city = cityOf(cv2.addr);
    await note(env, STOP.test(text) ? 'optout' : 'sms', (STOP.test(text) ? 'Opted out: ' : 'Text from ') + who + (city ? ' · ' + city : ''), text + '\n' + [String(cv2.addr || '').split(',')[0], fmtPh(from), cv2.cname].filter(Boolean).join(' · '), 'qb:' + from);
    if (STOP.test(text)) {
      await run(env, 'INSERT OR REPLACE INTO optouts(ph,at,why) VALUES(?,?,?)', from, now(), 'Replied ' + text.trim().toUpperCase());
      await run(env, "UPDATE convs SET label='Opted out' WHERE ph=?", from);
      await run(env, "UPDATE msgs SET st='x', err='Opted out' WHERE too=? AND st='q'", from);
      if (camp) await run(env, 'UPDATE camps SET optouts=optouts+1 WHERE id=?', camp);
    } else if (START.test(text)) { await run(env, 'DELETE FROM optouts WHERE ph=?', from); await run(env, "UPDATE convs SET label=NULL WHERE ph=? AND label='Opted out'", from); }
    return;
  }
  if (t === 'message.sent' || t === 'message.finalized') {
    const m = p.id && await one(env, 'SELECT * FROM msgs WHERE tid=?', p.id); if (!m) return;
    if (t === 'message.sent') { if (m.st === 'p' || m.st === 'q') await run(env, "UPDATE msgs SET st='sent' WHERE id=?", m.id); return; }
    const s = (p.to && p.to[0] && p.to[0].status) || '', ok = s === 'delivered', bad = /fail/.test(s);
    const e = (p.errors && p.errors[0]) || {}; const cb = p.cost_breakdown || {};
    let cost = cb.rate || cb.carrier_fee ? (+((cb.rate || {}).amount || 0) + +((cb.carrier_fee || {}).amount || 0)) : +((p.cost || {}).amount || 0);
    if (!isFinite(cost)) cost = 0;
    await run(env, 'UPDATE msgs SET st=?, err=?, cost=? WHERE id=?', ok ? 'dl' : bad ? 'f' : 'sent', bad ? String(e.code || '') + (e.title ? ' ' + e.title : '') : null, cost, m.id);
    if (m.camp) await run(env, 'UPDATE camps SET deliv=deliv+?, fail=fail+?, cost=cost+? WHERE id=?', ok ? 1 : 0, bad ? 1 : 0, cost, m.camp);
    if (bad) await run(env, 'UPDATE nums SET fail=fail+1 WHERE ph=? AND day=?', m.frm, today());
  }
}

/* ---------- sending ---------- */
async function sendOne(env, m) {
  const body = {from: e164(m.frm), to: e164(m.too), text: m.body}; if (m.media && m.media.length) body.media_urls = m.media;
  const j = await tx(env, '/messages', {method: 'POST', body});
  const dd = j.data || {}; return {tid: dd.id, seg: dd.parts || m.seg};
}
export async function tick(env, max = BATCH) {
  const S = await sets(env), bal = await kvGet(env, 'bal', null), out = {sent: 0, held: 0};
  const runC = await all(env, "SELECT id, nums FROM camps WHERE st='run' OR (st='sched' AND start<=?)", now());
  if (!runC.length) return out;
  if (bal && bal.v < S.pauseUnder) { await run(env, "UPDATE camps SET st='paused', why='Telnyx balance under $" + S.pauseUnder + "' WHERE st IN ('run','sched') AND start<=?", now()); return out; }
  await run(env, "UPDATE camps SET st='run' WHERE st='sched' AND start<=?", now());
  const ns = await all(env, 'SELECT * FROM nums'), on = new Map(ns.filter(n => n.st === 'on').map(n => [n.ph, n]));
  const ids = runC.map(c => c.id), cnum = new Map(runC.map(c => [c.id, JSON.parse(c.nums || '[]').filter(x => on.has(x))]));
  const rows = await all(env, `SELECT * FROM msgs WHERE st='q' AND camp IN (${ids.map(() => '?').join(',')}) ORDER BY id LIMIT 400`, ...ids);
  const opt = new Set(rows.length ? (await all(env, `SELECT ph FROM optouts WHERE ph IN (${rows.map(() => '?').join(',')})`, ...rows.map(r => r.too))).map(r => r.ph) : []);
  const pick = [];
  for (const r of rows) {
    if (pick.length >= max) break;
    if (opt.has(r.too)) { await run(env, "UPDATE msgs SET st='x', err='Opted out' WHERE id=?", r.id); continue; }
    const h = localHour(r.tz); if (h < S.qStart || h >= S.qEnd) { out.held++; continue; }
    if (!on.has(r.frm)) { const alt = cnum.get(r.camp) || []; if (!alt.length) { out.held++; continue; } r.frm = alt[+r.too.slice(-3) % alt.length]; await run(env, 'UPDATE msgs SET frm=? WHERE id=?', r.frm, r.id); }
    pick.push(r);
  }
  for (const r of pick) {
    const c = await run(env, "UPDATE msgs SET st='p', sat=? WHERE id=? AND st='q'", now(), r.id); if (!c.meta || !c.meta.changes) continue; // claim once: never sent twice
    try { const x = await sendOne(env, r); await run(env, "UPDATE msgs SET tid=?, seg=?, st=CASE WHEN st='p' THEN 'sent' ELSE st END WHERE id=?", x.tid, x.seg, r.id); out.sent++;
      await run(env, 'UPDATE camps SET sent=sent+1 WHERE id=?', r.camp);
      await run(env, 'UPDATE convs SET num=?, lat=?, last=? WHERE ph=?', r.frm, now(), r.body, r.too);
    } catch (e) { await run(env, "UPDATE msgs SET st='f', err=? WHERE id=?", String(e.message).slice(0, 200), r.id); await run(env, 'UPDATE camps SET sent=sent+1, fail=fail+1 WHERE id=?', r.camp); }
    await run(env, 'UPDATE nums SET sent=CASE WHEN day=? THEN sent+1 ELSE 1 END, fail=CASE WHEN day=? THEN fail ELSE 0 END, day=? WHERE ph=?', today(), today(), today(), r.frm);
  }
  for (const n of await all(env, "SELECT * FROM nums WHERE st='on' AND day=? AND sent>=50", today()))
    if (n.fail * 100 / n.sent > S.failPct) { await run(env, "UPDATE nums SET st='paused', why=? WHERE ph=?", `${Math.round(n.fail * 1000 / n.sent) / 10}% failed today`, n.ph); await note(env, 'num', 'Number paused: ' + fmtPh(n.ph), `${Math.round(n.fail * 1000 / n.sent) / 10}% of its texts failed today. Its homeowners moved to your other numbers.`, 'qbt:nums'); }
  for (const c of runC) { const q = await one(env, "SELECT count(*) n FROM msgs WHERE camp=? AND st IN ('q','p')", c.id); if (!q.n) { const r = await run(env, "UPDATE camps SET st='done' WHERE id=? AND st='run'", c.id); if (r.meta && r.meta.changes) { const x = await one(env, 'SELECT * FROM camps WHERE id=?', c.id); await note(env, 'camp', 'Campaign finished: ' + x.name, `${x.sent} sent · ${x.deliv} delivered · ${x.replies} replies · ${x.optouts} opt-outs`, 'qbc:' + c.id); } } }
  return out;
}
async function pollBal(env) {
  const j = await tx(env, '/balance'); const d = j.data || {}, v = +d.available_credit || +d.balance || 0;
  const old = await kvGet(env, 'bal', null); await kvSet(env, 'bal', {v, bal: +d.balance || 0, pend: +d.pending || 0, at: now()});
  if (old && v > old.v + 0.5) await run(env, 'INSERT INTO ledger(at,kind,amt,note) VALUES(?,?,?,?)', now(), 'top', Math.round((v - old.v) * 100) / 100, 'Top-up in Telnyx');
  const S = await sets(env); if (v < S.alertUnder && (!old || old.v >= S.alertUnder)) await note(env, 'bal', 'Low Telnyx balance: $' + v.toFixed(2), `Campaigns pause under $${S.pauseUnder}. Add money in QBlast › Wallet.`, 'qbt:wallet');
  return {v, bal: +d.balance || 0, pend: +d.pending || 0, cur: d.currency || 'USD'};
}

/* ---------- API ---------- */
const need = (c, w) => { if (!c) throw new Err(w, 403); };
async function api(env, me, path, b, url) {
  const W = () => need(me.write, 'Your role can only view QBlast'), A = () => need(me.admin, 'Only the Owner or an Admin can do that');
  switch (path) {
    case 'status': {
      let bal = await kvGet(env, 'bal', null); if (!bal || now() - bal.at > 60e3) { try { bal = await pollBal(env); } catch (e) { bal = bal || {err: e.message}; } }
      const unread = await one(env, 'SELECT count(*) n FROM convs WHERE unread>0'), S = await sets(env);
      const nums = await all(env, 'SELECT * FROM nums ORDER BY dflt DESC, ph'), prof = await kvGet(env, 'profile', null);
      const t = now() - 30 * 864e5, k = await one(env, "SELECT count(*) sent, sum(st='dl') dl, sum(st='f') f, sum(coalesce(cost,est)) spend FROM msgs WHERE dir='out' AND at>? AND st NOT IN ('q','x')", t);
      const rep = await one(env, "SELECT count(*) n FROM msgs WHERE dir='in' AND at>?", t), opt = await one(env, 'SELECT count(*) n FROM optouts WHERE at>?', t);
      const camps = await all(env, 'SELECT * FROM camps ORDER BY id DESC LIMIT 8');
      const days = await all(env, "SELECT date(at/1000,'unixepoch') d, sum(dir='out') o, sum(dir='in') i FROM msgs WHERE at>? GROUP BY d ORDER BY d", now() - 14 * 864e5);
      const cst = await one(env, "SELECT sum(cost) c, sum(seg) s, count(*) n FROM msgs WHERE dir='out' AND cost IS NOT NULL AND cost>0 AND at>?", now() - 30 * 864e5);
      const per = cst && cst.s >= 20 ? cst.c / cst.s : S.rate + S.fee, act = nums.filter(n => n.st !== 'cancel').length;
      const cost = {per, real: !!(cst && cst.s >= 20), n: cst ? cst.s || 0 : 0, rate: S.rate, fee: S.fee, monthly: act * S.numFee + (nums.some(n => n.dlc) || act ? S.campFee : 0), nums: act, numFee: S.numFee, campFee: S.campFee};
      return {bal, cost, unread: unread.n, settings: S, nums, profile: prof, kpi: {...k, replies: rep.n, optouts: opt.n}, camps, days, me: {name: me.name, admin: me.admin, write: me.write}};
    }
    case 'balance': return await pollBal(env);
    case 'settings': if (b && b.set) { A(); const S = await sets(env); for (const k of Object.keys(DEF)) if (b.set[k] != null && isFinite(+b.set[k])) S[k] = +b.set[k]; if (b.set.sumTz) S.sumTz = String(b.set.sumTz).slice(0, 40); await kvSet(env, 'settings', S); return S; } return await sets(env);
    case 'setup': { A(); // messaging profile pointing its webhooks here, then pull the account's numbers
      const hookUrl = new URL(url).origin + '/hook/' + await hookKey(env); let prof = await kvGet(env, 'profile', null);
      if (prof) { await tx(env, '/messaging_profiles/' + prof.id, {method: 'PATCH', body: {webhook_url: hookUrl}}); }
      else { const j = await tx(env, '/messaging_profiles', {method: 'POST', body: {name: 'QBlast (QS Deals)', webhook_url: hookUrl, whitelisted_destinations: ['US', 'CA']}}); prof = {id: j.data.id, name: j.data.name}; await kvSet(env, 'profile', prof); }
      const bal = await pollBal(env); const n = await syncNums(env, prof.id, b && b.attach); return {profile: prof, bal, nums: n};
    }
    case 'numbers': if (b && b.sync) { A(); const prof = await kvGet(env, 'profile', null); await syncNums(env, prof && prof.id, b.attach); }
      return {nums: await all(env, `SELECT n.*, (SELECT count(*) FROM msgs WHERE frm=n.ph AND dir='out' AND at>?1) sent30, (SELECT sum(st='dl') FROM msgs WHERE frm=n.ph AND dir='out' AND at>?1) dl30, (SELECT count(*) FROM msgs WHERE frm=n.ph AND dir='in' AND at>?1) rep30, (SELECT sum(coalesce(cost,est)) FROM msgs WHERE frm=n.ph AND at>?1) cost30 FROM nums n ORDER BY dflt DESC, ph`, now() - 30 * 864e5)};
    case 'numbers/search': { A(); const q = new URLSearchParams({'filter[country_code]': 'US', 'filter[features][]': 'sms', 'filter[limit]': '12'});
      if (b.area) q.set('filter[national_destination_code]', String(b.area).replace(/\D/g, '').slice(0, 3)); if (b.city) q.set('filter[locality]', b.city); if (b.state) q.set('filter[administrative_area]', b.state);
      const j = await tx(env, '/available_phone_numbers?' + q); return {list: (j.data || []).map(x => ({ph: d10(x.phone_number), city: ((x.region_information || []).find(r => r.region_type === 'location') || {}).region_name || '', monthly: +((x.cost_information || {}).monthly_cost || 0), upfront: +((x.cost_information || {}).upfront_cost || 0)}))}; }
    case 'numbers/buy': { A(); const prof = await kvGet(env, 'profile', null); if (!prof) throw new Err('Finish setup first');
      const j = await tx(env, '/number_orders', {method: 'POST', body: {phone_numbers: [{phone_number: e164(b.ph)}], messaging_profile_id: prof.id}});
      await run(env, 'INSERT OR IGNORE INTO nums(ph,st,city) VALUES(?,?,?)', d10(b.ph), 'pend', b.city || ''); await run(env, 'INSERT INTO ledger(at,kind,amt,note) VALUES(?,?,?,?)', now(), 'num', -(+b.monthly || 0), 'Bought ' + d10(b.ph));
      return {order: (j.data || {}).id, status: (j.data || {}).status}; }
    case 'numbers/set': { A(); const ph = d10(b.ph);
      if (b.st) await run(env, 'UPDATE nums SET st=?, why=NULL, fail=0 WHERE ph=?', b.st === 'on' ? 'on' : 'paused', ph);
      if (b.dflt) { await run(env, 'UPDATE nums SET dflt=0'); await run(env, 'UPDATE nums SET dflt=1 WHERE ph=?', ph); }
      if (b.dlc) { await tx(env, '/10dlc/phone_number_campaigns', {method: 'POST', body: {phoneNumber: e164(ph), campaignId: b.dlc}}); await run(env, 'UPDATE nums SET dlc=? WHERE ph=?', b.dlc, ph); }
      return {ok: true}; }
    case 'convs': { const q = (b.q || '').trim(), f = b.f || 'all', w = [], a = [];
      if (q) { w.push('(ph LIKE ? OR name LIKE ? OR last LIKE ? OR addr LIKE ?)'); const dg = q.replace(/\D/g, ''), l = dg.length >= 4 ? '%' + dg + '%' : '%' + q + '%'; a.push(l, '%' + q + '%', '%' + q + '%', '%' + q + '%'); }
      if (f === 'unread') w.push('unread>0'); else if (f === 'replied') w.push('replied=1'); else if (f !== 'all') { w.push('label=?'); a.push(f); }
      if (b.num) { w.push('num=?'); a.push(d10(b.num)); }
      return {list: await all(env, `SELECT c.*, (SELECT name FROM camps WHERE id=c.camp) cname FROM convs c ${w.length ? 'WHERE ' + w.join(' AND ') : ''} ORDER BY lat DESC LIMIT ?`, ...a, Math.min(+b.n || 80, 300))}; }
    case 'conv': { const ph = ckey(b.ph); if (b.read) await run(env, 'UPDATE convs SET unread=0 WHERE ph=?', ph);
      return {conv: await one(env, 'SELECT c.*, (SELECT name FROM camps WHERE id=c.camp) cname FROM convs c WHERE ph=?', ph), msgs: (await all(env, "SELECT id,dir,frm,too,body,st,err,at,by FROM msgs WHERE too=? AND dir='out' AND st!='q' UNION ALL SELECT id,dir,frm,too,body,st,err,at,by FROM msgs WHERE too=? AND dir='in' ORDER BY id DESC LIMIT 200", ph, ph)).reverse(), opted: !!await one(env, 'SELECT 1 FROM optouts WHERE ph=?', ph)}; }
    case 'media/up': { W(); const b64 = String(b.b64 || ''), type = String(b.type || 'application/octet-stream').slice(0, 80); if (!b64 || b64.length > 1.45e6) throw new Err('Files can be up to 1 MB');
      await run(env, 'CREATE TABLE IF NOT EXISTS media(id TEXT PRIMARY KEY, type TEXT, name TEXT, data TEXT, at INTEGER)');
      const id = [...crypto.getRandomValues(new Uint8Array(12))].map(x => x.toString(16).padStart(2, '0')).join('') + '.' + (String(b.name || '').split('.').pop().replace(/[^a-z0-9]/gi, '').slice(0, 5) || 'bin');
      await run(env, 'INSERT INTO media(id,type,name,data,at) VALUES(?,?,?,?,?)', id, type, String(b.name || '').slice(0, 120), b64, now());
      return {url: new URL(url).origin + '/m/' + id, type}; }
    case 'conv/del': { W(); const ph = ckey(b.ph); if (!ph) throw new Err('Pick a conversation'); await run(env, 'DELETE FROM msgs WHERE too=?', ph); await run(env, 'DELETE FROM convs WHERE ph=?', ph); return {ok: true}; }
    case 'label': W(); await run(env, 'UPDATE convs SET label=? WHERE ph=?', b.label || null, ckey(b.ph)); return {ok: true};
    case 'send': { W(); if (/^g:/.test(String(b.ph || ''))) { const g = ckey(b.ph), list = g.slice(2).split(',').filter(Boolean), text = String(b.text || '').trim(), media = (b.media || []).filter(u => /^https:\/\/[^/]+\/m\/[a-f0-9]+\.\w+$/.test(String(u))).slice(0, 5); if (list.length < 2 || (!text && !media.length)) throw new Err('Add a message');
        if (list.length > 8) throw new Err('Group texts can have up to 8 people');
        const cv = await one(env, 'SELECT * FROM convs WHERE ph=?', g), ns = await all(env, "SELECT ph FROM nums WHERE st='on' ORDER BY dflt DESC");
        const frm = d10(b.from) || (cv && ns.some(n => n.ph === cv.num) ? cv.num : ns[0] && ns[0].ph); if (!frm) throw new Err('No active number to send from');
        const j = await tx(env, '/messages/group_mms', {method: 'POST', body: Object.assign({from: e164(frm), to: list.map(e164), text}, media.length ? {media_urls: media} : {})}), d = j.data || {}, shown = [text, ...media.map(u => (/\.(jpe?g|png|gif|webp|heic)$/i.test(u) ? '[photo] ' : '[file] ') + u)].filter(Boolean).join('\n');
        await run(env, 'INSERT INTO msgs(tid,dir,frm,too,body,st,seg,est,at,sat,by) VALUES(?,?,?,?,?,?,?,?,?,?,?)', d.id || null, 'out', frm, g, shown, 'sent', 1, 0.08, now(), now(), me.name);
        if (cv) await run(env, 'UPDATE convs SET last=?, lat=?, num=?, unread=0 WHERE ph=?', shown, now(), frm, g);
        else await run(env, 'INSERT INTO convs(ph,name,num,last,lat,label) VALUES(?,?,?,?,?,?)', g, b.name || '', frm, shown, now(), 'Group');
        return {ok: true, from: frm, ph: g}; }
      const to = d10(b.ph), text = String(b.text || '').trim(), media = (b.media || []).filter(u => /^https:\/\/[^/]+\/m\/[a-f0-9]+\.\w+$/.test(String(u))).slice(0, 5); if (to.length !== 10 || (!text && !media.length)) throw new Err('Add a number and a message');
      if (await one(env, 'SELECT 1 FROM optouts WHERE ph=?', to)) throw new Err('This person opted out. You cannot text them.');
      const cv = await one(env, 'SELECT * FROM convs WHERE ph=?', to), ns = await all(env, "SELECT ph FROM nums WHERE st='on' ORDER BY dflt DESC");
      const frm = d10(b.from) || (cv && ns.some(n => n.ph === cv.num) ? cv.num : ns[0] && ns[0].ph); if (!frm) throw new Err('No active number to send from');
      const S = await sets(env), sg = segs(text), m = {frm, too: to, body: text, seg: sg.n, media}, shown = [text, ...media.map(u => (/\.(jpe?g|png|gif|webp|heic)$/i.test(u) ? '[photo] ' : '[file] ') + u)].filter(Boolean).join('\n');
      const x = await sendOne(env, m);
      await run(env, 'INSERT INTO msgs(tid,dir,frm,too,body,st,seg,est,at,sat,by,camp) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)', x.tid, 'out', frm, to, shown, 'sent', x.seg, media.length ? 0.02 : x.seg * (S.rate + S.fee), now(), now(), me.name, cv ? cv.camp : null);
      if (cv) await run(env, 'UPDATE convs SET last=?, lat=?, num=?, unread=0 WHERE ph=?', shown, now(), frm, to);
      else await run(env, 'INSERT INTO convs(ph,name,num,last,lat,addr,lead) VALUES(?,?,?,?,?,?,?)', to, b.name || '', frm, shown, now(), b.addr || '', b.lead || '');
      return {ok: true, from: frm}; }
    case 'camps': return {list: await all(env, 'SELECT * FROM camps ORDER BY id DESC LIMIT 100')};
    case 'camp/new': { A(); const nums = (b.nums || []).map(d10).filter(Boolean); if (!b.name || !nums.length) throw new Err('Name the campaign and pick at least one number');
      const S = await sets(env); const st = b.draft ? 'draft' : 'hold';
      const r = await run(env, 'INSERT INTO camps(name,body,st,start,nums,list,by,at) VALUES(?,?,?,?,?,?,?,?)', String(b.name).slice(0, 120), String(b.body || '').slice(0, 1600), st, +b.start || now(), JSON.stringify(nums), String(b.list || '').slice(0, 200), me.name, now());
      return {id: r.meta.last_row_id, settings: S}; }
    case 'camp/add': { A(); const c = await one(env, 'SELECT * FROM camps WHERE id=?', +b.id); if (!c || c.st !== 'hold') throw new Err('Campaign is not open for contacts');
      const S = await sets(env), nums = JSON.parse(c.nums), rows = (b.rows || []).slice(0, 500);
      const optd = new Set(rows.length ? (await all(env, `SELECT ph FROM optouts WHERE ph IN (${rows.map(() => '?').join(',')})`, ...rows.map(r => d10(r.ph)))).map(r => r.ph) : []);
      const cv = new Map(rows.length ? (await all(env, `SELECT ph,num FROM convs WHERE ph IN (${rows.map(() => '?').join(',')})`, ...rows.map(r => d10(r.ph)))).map(r => [r.ph, r.num]) : []);
      const st = [], seen = new Set(); let est = 0, n = 0;
      for (const r of rows) { const ph = d10(r.ph); if (ph.length !== 10 || optd.has(ph) || seen.has(ph)) continue; seen.add(ph);
        const frm = nums.includes(cv.get(ph)) ? cv.get(ph) : nums[+ph.slice(-3) % nums.length]; const sg = segs(r.text).n, e = sg * (S.rate + S.fee); est += e; n++;
        st.push(env.DB.prepare("INSERT INTO msgs(camp,dir,frm,too,body,st,seg,est,at,tz,name) VALUES(?,'out',?,?,?,'q',?,?,?,?,?)").bind(c.id, frm, ph, String(r.text).slice(0, 1600), sg, e, now(), r.tz || '', r.name || ''));
        st.push(env.DB.prepare('INSERT INTO convs(ph,name,num,camp,addr,lead,lat,last) VALUES(?,?,?,?,?,?,0,NULL) ON CONFLICT(ph) DO UPDATE SET camp=excluded.camp, name=coalesce(nullif(convs.name,\'\'),excluded.name), addr=coalesce(nullif(convs.addr,\'\'),excluded.addr), lead=coalesce(nullif(convs.lead,\'\'),excluded.lead)').bind(ph, r.name || '', frm, c.id, r.addr || '', r.lead || ''));
      }
      if (st.length) await env.DB.batch(st); await run(env, 'UPDATE camps SET total=total+?, est=est+? WHERE id=?', n, est, c.id);
      return {added: n, skipped: rows.length - n}; }
    case 'camp/go': { A(); const c = await one(env, 'SELECT * FROM camps WHERE id=?', +b.id); if (!c) throw new Err('Not found');
      const act = b.act; const to = {start: c.start > now() ? 'sched' : 'run', pause: 'paused', resume: 'run', cancel: 'cancel'}[act]; if (!to) throw new Err('Bad action');
      if (act === 'cancel') await run(env, "UPDATE msgs SET st='x', err='Campaign stopped' WHERE camp=? AND st='q'", c.id);
      await run(env, 'UPDATE camps SET st=?, why=NULL WHERE id=?', to, c.id); if (to === 'run') await tick(env, 20); return {st: to}; }
    case 'camp/msgs': return {list: await all(env, 'SELECT too,name,frm,st,err,at,cost,est FROM msgs WHERE camp=? ORDER BY id LIMIT ? OFFSET ?', +b.id, 200, +b.off || 0)};
    case 'tick': W(); return await tick(env);
    case 'tpl': if (b.save) { W(); const t = b.save; if (t.id) await run(env, 'UPDATE tpl SET name=?, cat=?, body=?, at=? WHERE id=?', t.name, t.cat || '', t.body, now(), +t.id); else await run(env, 'INSERT INTO tpl(name,cat,body,at) VALUES(?,?,?,?)', t.name, t.cat || '', t.body, now()); }
      if (b.del) { W(); await run(env, 'DELETE FROM tpl WHERE id=?', +b.del); } return {list: await all(env, 'SELECT * FROM tpl ORDER BY cat, name')};
    case 'optouts': if (b.add) { W(); for (const p of [].concat(b.add)) await run(env, 'INSERT OR REPLACE INTO optouts(ph,at,why) VALUES(?,?,?)', d10(p), now(), b.why || 'Added by ' + me.name); }
      if (b.del) { A(); await run(env, 'DELETE FROM optouts WHERE ph=?', d10(b.del)); }
      return {list: await all(env, 'SELECT * FROM optouts WHERE at>? ORDER BY at DESC LIMIT 5000', +b.since || 0)};
    case 'spend': { const t = now() - (+b.days || 30) * 864e5;
      return {byCamp: await all(env, "SELECT coalesce(c.name,'Single texts (inbox)') name, count(*) n, sum(m.est) est, sum(m.cost) cost, sum(m.cost IS NOT NULL) fin FROM msgs m LEFT JOIN camps c ON c.id=m.camp WHERE m.dir='out' AND m.at>? AND m.st NOT IN ('q','x') GROUP BY m.camp ORDER BY n DESC LIMIT 20", t),
        days: await all(env, "SELECT date(at/1000,'unixepoch') d, sum(coalesce(cost,est)) amt, count(*) n FROM msgs WHERE dir='out' AND at>? AND st NOT IN ('q','x') GROUP BY d ORDER BY d", t),
        ledger: await all(env, 'SELECT * FROM ledger ORDER BY at DESC LIMIT 30'), camps: await all(env, "SELECT id,name,at,cost,est,st FROM camps WHERE at>? AND st!='draft' ORDER BY at DESC LIMIT 20", t),
        pending: await one(env, "SELECT count(*) n, sum(est) est FROM msgs WHERE dir='out' AND st IN ('sent','p')"), queued: await one(env, "SELECT count(*) n, sum(est) est FROM msgs WHERE st='q'"), bal: await kvGet(env, 'bal', null), settings: await sets(env)}; }
    case 'stats': { const t = now() - (+b.days || 30) * 864e5;
      return {k: await one(env, "SELECT count(*) sent, sum(st='dl') dl, sum(st='f') f, sum(coalesce(cost,est)) spend FROM msgs WHERE dir='out' AND at>? AND st NOT IN ('q','x')", t),
        rep: await one(env, "SELECT count(DISTINCT frm) n FROM msgs WHERE dir='in' AND at>?", t),
        camps: await all(env, "SELECT c.*, (SELECT count(*) FROM convs v WHERE v.camp=c.id AND v.label='Interested') hot FROM camps c WHERE at>? AND st!='draft' ORDER BY at DESC LIMIT 20", t),
        errs: await all(env, "SELECT coalesce(err,'Unknown') err, count(*) n FROM msgs WHERE st='f' AND at>? GROUP BY err ORDER BY n DESC LIMIT 8", t),
        hours: await hours(env, t)}; }
    case '10dlc': { if (b.brand) { A(); const j = await tx(env, '/10dlc/brand', {method: 'POST', body: b.brand}); return {brand: j}; }
      if (b.camp) { A(); const j = await tx(env, '/10dlc/campaignBuilder', {method: 'POST', body: b.camp}); return {camp: j}; }
      let brands = [], camps = []; try { const j = await tx(env, '/10dlc/brand?recordsPerPage=50'); brands = j.records || j.data || []; } catch (e) { return {err: e.message}; }
      for (const br of brands.slice(0, 5)) { try { const j = await tx(env, '/10dlc/campaign?recordsPerPage=50&brandId=' + br.brandId); camps.push(...(j.records || j.data || [])); } catch (e) {} }
      return {brands, camps}; }
    case 'device': { const plat = String(b.plat || 'web').slice(0, 10), prefs = JSON.stringify(b.prefs || {}).slice(0, 2000);
      let k = b.k && (await one(env, 'SELECT k FROM devs WHERE k=? AND uid=?', b.k, me.uid)) ? b.k : null;
      if (k) await run(env, 'UPDATE devs SET prefs=?, plat=?, at=? WHERE k=?', prefs, plat, now(), k);
      else { k = crypto.randomUUID().replace(/-/g, ''); await run(env, 'INSERT INTO devs(k,uid,plat,prefs,at) VALUES(?,?,?,?,?)', k, me.uid, plat, prefs, now()); }
      const mx = await one(env, 'SELECT max(id) m FROM notes'); return {k, last: (mx && mx.m) || 0}; }
    case 'device/del': await run(env, 'DELETE FROM devs WHERE k=? AND uid=?', String(b.k || ''), me.uid); return {ok: true};
    case 'note': { W(); const kind = ['team', 'deal'].includes(b.kind) ? b.kind : 'team'; await note(env, kind, b.title, b.body, String(b.link || '').slice(0, 120), me.uid); return {ok: true}; }
    case 'notes': { const since = +b.since || 0, mx = await one(env, 'SELECT max(id) m FROM notes'); if (!since) return {notes: [], last: (mx && mx.m) || 0};
      const l = await all(env, 'SELECT id,at,kind,title,body,link FROM notes WHERE id>? AND (uid IS NULL OR uid!=?) ORDER BY id LIMIT 50', since, me.uid); return {notes: l, last: (mx && mx.m) || since}; }
    case 'topup': { A(); const amt = Math.round(+b.amount * 100) / 100; if (!(amt >= 5 && amt <= 2000)) throw new Err('Pick an amount between $5 and $2,000');
      const j = await tx(env, '/payment/stored_payment_transactions', {method: 'POST', body: {amount: amt.toFixed(2)}});
      await run(env, 'INSERT INTO ledger(at,kind,amt,note) VALUES(?,?,?,?)', now(), 'card', amt, 'Card top-up by ' + me.name + ' (processing)');
      await note(env, 'bal', 'Added $' + amt.toFixed(2) + ' to Telnyx', 'By ' + me.name + '. It shows in your balance in a few minutes.', 'qbt:wallet', me.uid);
      return {ok: true, tx: (j.data || {}).id, status: (j.data || {}).processor_status}; }
    default: throw new Err('Unknown request', 404);
  }
}
async function devPoll(env, url) {
  const k = url.searchParams.get('k') || '', since = +url.searchParams.get('since') || 0, d = await one(env, 'SELECT * FROM devs WHERE k=?', k);
  if (!d) throw new Err('Unknown device', 404);
  await run(env, 'UPDATE devs SET seen=? WHERE k=?', now(), k);
  const mx = await one(env, 'SELECT max(id) m FROM notes'), last = (mx && mx.m) || 0; if (!since) return {notes: [], last};
  let p = {}; try { p = JSON.parse(d.prefs || '{}'); } catch (e) {}
  const kinds = p.kinds || {}, rows = await all(env, 'SELECT id,at,kind,title,body,link FROM notes WHERE id>? AND (uid IS NULL OR uid!=?) ORDER BY id LIMIT 20', since, d.uid);
  let quiet = false; if (p.qs != null && p.qe != null && p.qs !== p.qe) { const h = localHour(p.tz || 'Africa/Cairo'); quiet = p.qs < p.qe ? h >= p.qs && h < p.qe : h >= p.qs || h < p.qe; }
  const out = rows.filter(r => kinds[r.kind] !== false && !(quiet && (p.quietAll || r.kind !== 'sms')));
  return {notes: out, last: rows.length ? rows[rows.length - 1].id : Math.max(since, last)};
}
async function updCheck(env) {
  const j = await (await fetch(FEED + '?t=' + now())).json(), old = await kvGet(env, 'ver', null); if (!j || !j.version) return;
  if (old && old !== j.version) await note(env, 'update', 'QS Deals ' + j.version + ' is ready', j.notes || 'Open the app to update.', 'upd');
  if (old !== j.version) await kvSet(env, 'ver', j.version);
}
async function summary(env) {
  const S = await sets(env), tz = S.sumTz || 'Africa/Cairo'; if (localHour(tz) !== S.sumHour) return;
  const day = new Intl.DateTimeFormat('en-CA', {timeZone: tz}).format(now()); if ((await kvGet(env, 'sumDay', '')) === day) return; await kvSet(env, 'sumDay', day);
  const t = now() - 864e5, k = await one(env, "SELECT count(*) n, sum(coalesce(cost,est)) c FROM msgs WHERE dir='out' AND at>? AND st NOT IN ('q','x')", t);
  const r = await one(env, "SELECT count(DISTINCT frm) n FROM msgs WHERE dir='in' AND at>?", t), hot = await one(env, "SELECT count(*) n FROM convs WHERE label='Interested' AND lat>?", t), b = await kvGet(env, 'bal', null);
  if (!k.n && !r.n) return;
  await note(env, 'sum', 'Today in QBlast', `${k.n} texts sent · ${r.n} replies · ${hot.n} interested · $${(k.c || 0).toFixed(2)} spent${b ? ' · balance $' + b.v.toFixed(2) : ''}`, 'qbt:dash');
}
async function hours(env, t) {
  const rows = await all(env, "SELECT o.tz, o.sat FROM msgs o JOIN convs v ON o.too=v.ph AND o.camp=v.camp WHERE v.replied=1 AND o.dir='out' AND o.sat>? LIMIT 3000", t), h = Array(24).fill(0);
  for (const r of rows) h[localHour(r.tz, r.sat)]++; return h;
}
async function syncNums(env, profId, attach) {
  const j = await tx(env, '/phone_numbers?page[size]=250'); const list = j.data || []; let n = 0;
  for (const x of list) { const ph = d10(x.phone_number); if (ph.length !== 10) continue;
    if (attach && profId && x.messaging_profile_id !== profId) { try { await tx(env, `/phone_numbers/${x.id}/messaging`, {method: 'PATCH', body: {messaging_profile_id: profId}}); x.messaging_profile_id = profId; } catch (e) {} }
    if (profId && x.messaging_profile_id !== profId) continue;
    const ex = await one(env, 'SELECT st FROM nums WHERE ph=?', ph);
    if (ex) await run(env, "UPDATE nums SET nid=?, st=CASE WHEN st='pend' THEN 'on' ELSE st END WHERE ph=?", x.id, ph); else await run(env, 'INSERT INTO nums(ph,nid,st) VALUES(?,?,?)', ph, x.id, 'on'); n++; }
  if (!await one(env, 'SELECT 1 FROM nums WHERE dflt=1')) await run(env, 'UPDATE nums SET dflt=1 WHERE ph=(SELECT ph FROM nums ORDER BY ph LIMIT 1)');
  return n;
}

export default {
  async fetch(req, env, ctx) {
    if (req.method === 'OPTIONS') return new Response(null, {headers: H});
    const url = new URL(req.url), path = url.pathname.replace(/^\/+|\/+$/g, '');
    try {
      if (path === '' || path === 'ping') return J({ok: true, app: 'qblast', v: 1});
      if (path.startsWith('hook/')) {
        if (path.slice(5) !== await hookKey(env)) return J({error: 'no'}, 404);
        const raw = await req.text(); if (!await verifyHook(req, env, raw)) return J({error: 'bad signature'}, 401);
        let ev = {}; try { ev = JSON.parse(raw); } catch (e) {} ctx.waitUntil(hook(env, ev)); return J({ok: true});
      }
      if (path === 'dev/poll') return J(await devPoll(env, url));
      if (path === 'tts') { const q = String(url.searchParams.get('q') || '').slice(0, 180).trim(); if (!q) return J({error: 'q'}, 400);
        const r = await fetch('https://translate.google.com/translate_tts?ie=UTF-8&tl=en-US&client=tw-ob&total=1&idx=0&textlen=' + q.length + '&q=' + encodeURIComponent(q), {headers: {'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124 Safari/537.36', 'Referer': 'https://translate.google.com/'}, cf: {cacheTtl: 86400, cacheEverything: true}});
        if (!r.ok) return J({error: 'tts ' + r.status}, 502);
        return new Response(r.body, {headers: {'Content-Type': 'audio/mpeg', 'Cache-Control': 'public, max-age=86400', 'Access-Control-Allow-Origin': '*'}}); }
      if (path.startsWith('m/')) { const r = await one(env, 'SELECT type, data FROM media WHERE id=?', path.slice(2).split('/')[0]); if (!r) return J({error: 'not found'}, 404);
        const bin = Uint8Array.from(atob(r.data), c => c.charCodeAt(0)); return new Response(bin, {headers: {'Content-Type': r.type || 'application/octet-stream', 'Cache-Control': 'public, max-age=31536000', 'Access-Control-Allow-Origin': '*'}}); }
      if (path.startsWith('api/')) { const me = await who(req, env); let b = {}; if (req.method === 'POST') { try { b = await req.json(); } catch (e) {} }
        return J(await api(env, me, path.slice(4), b, req.url)); }
      return J({error: 'not found'}, 404);
    } catch (e) { return J({error: e.message || String(e)}, e.s || 500); }
  },
  async scheduled(ev, env, ctx) {
    ctx.waitUntil((async () => { try { await tick(env); } catch (e) {}
      const m = new Date().getUTCMinutes(); if (m % 10 === 0) { try { await pollBal(env); } catch (e) {} }
      if (m === 3) { try { await updCheck(env); } catch (e) {} }
      try { await summary(env); } catch (e) {}
      if (m === 7) { try { await run(env, 'DELETE FROM notes WHERE at<?', now() - 14 * 864e5); } catch (e) {} }
      if (m === 7) { try { await run(env, 'DELETE FROM kv WHERE k LIKE ? AND CAST(v AS INTEGER) < ?', 'ev:%', now() - 3 * 864e5); } catch (e) {} } })());
  }
};
