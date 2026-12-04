/* QS Deals website: call recordings kept in this browser (IndexedDB), same calls as the Windows app's QSDesk.rec* */
(() => {
  if (window.QSDesk) return;
  const db = () => new Promise((res, rej) => { const r = indexedDB.open('qs-rec', 1); r.onupgradeneeded = () => r.result.createObjectStore('r'); r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });
  const tx = async (mode, fn) => { const d = await db(); return new Promise((res, rej) => { const t = d.transaction('r', mode), s = t.objectStore('r'); const q = fn(s); t.oncomplete = () => res(q && q.result); t.onerror = () => rej(t.error); }); };
  window.QSRec = {
    recSave: (id, buf) => tx('readwrite', s => s.put({b: buf, t: Date.now(), size: buf.length}, id)),
    recRead: async id => { const v = await tx('readonly', s => s.get(id)); return v ? v.b : null; },
    recList: async () => { const d = await db(); return new Promise(res => { const out = [], t = d.transaction('r'); t.objectStore('r').openCursor().onsuccess = e => { const c = e.target.result; if (!c) return res(out); out.push({id: c.key, t: c.value.t, size: c.value.size}); c.continue(); }; }); },
    recDel: id => tx('readwrite', s => s.delete(id)),
    recExport: (id, name, buf) => { const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([buf], {type: 'audio/webm'})); a.download = String(name || 'QS Deals call').replace(/[\\/:*?"<>|]/g, '') + '.webm'; document.body.appendChild(a); a.click(); setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 2000); return true; }
  };
  window.QSR = () => window.QSDesk || window.QSRec;
})();
