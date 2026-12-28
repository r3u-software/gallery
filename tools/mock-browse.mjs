// Mock of the phone file manager (/api/browse/...) for the dashboard dev server. Dev tool only.
// A small in-memory folder tree that follows the same rules as app/.../server/Browse.kt:
// relative paths only, no "..", Android/data and Android/obb are off limits, nothing is overwritten,
// delete goes to a trash and only the trash can delete for good.
//
//   NOACCESS=1 node tools/mock-server.mjs   -> pretend "All files access" was not granted yet

import zlib from 'node:zlib';

const NOACCESS = process.env.NOACCESS === '1';
const TRASH_NAME = '.ATD Link Trash';
const MAX_ITEMS = 500;

// ---------------------------------------------------------------- tiny PNG / ZIP writers (no dependencies)

const CRC = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; }
  return t;
})();
const crc32 = (buf) => { let c = 0xffffffff; for (const b of buf) c = CRC[(c ^ b) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };

function png(hue, w = 240, h = 160) {
  const chunk = (type, data) => {
    const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type), data]);
    const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(body));
    return Buffer.concat([len, body, crc]);
  };
  const hsl = (hh, s, l) => {
    const a = s * Math.min(l, 1 - l);
    const f = (n) => { const k = (n + hh / 30) % 12; return Math.round(255 * (l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1)))); };
    return [f(0), f(8), f(4)];
  };
  const raw = Buffer.alloc((w * 3 + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (w * 3 + 1)] = 0;
    for (let x = 0; x < w; x++) {
      const [r, g, b] = hsl((hue + (x / w) * 50) % 360, 0.7, 0.35 + 0.35 * (1 - y / h));
      const o = y * (w * 3 + 1) + 1 + x * 3;
      raw[o] = r; raw[o + 1] = g; raw[o + 2] = b;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

function zipStore(entries) {
  const locals = []; const central = []; let offset = 0;
  for (const { name, data } of entries) {
    const nm = Buffer.from(name, 'utf8'); const crc = crc32(data);
    const lh = Buffer.alloc(30);
    lh.writeUInt32LE(0x04034b50, 0); lh.writeUInt16LE(20, 4); lh.writeUInt16LE(0x0800, 6); lh.writeUInt32LE(crc, 14);
    lh.writeUInt32LE(data.length, 18); lh.writeUInt32LE(data.length, 22); lh.writeUInt16LE(nm.length, 26);
    locals.push(lh, nm, data);
    const ch = Buffer.alloc(46);
    ch.writeUInt32LE(0x02014b50, 0); ch.writeUInt16LE(20, 4); ch.writeUInt16LE(20, 6); ch.writeUInt16LE(0x0800, 8); ch.writeUInt32LE(crc, 16);
    ch.writeUInt32LE(data.length, 20); ch.writeUInt32LE(data.length, 24); ch.writeUInt16LE(nm.length, 28); ch.writeUInt32LE(offset, 42);
    central.push(ch, nm);
    offset += 30 + nm.length + data.length;
  }
  const cd = Buffer.concat(central);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, cd, end]);
}

// ---------------------------------------------------------------- the fake phone storage

const ago = (min) => Date.now() - min * 60_000;
const dir = (modified = ago(5000)) => ({ dir: true, modified, kids: new Map() });
const file = (data, modified = ago(60)) => ({ dir: false, modified, data: Buffer.isBuffer(data) ? data : Buffer.from(data) });

const rootDir = dir();
function put(path, node) {
  const parts = path.split('/');
  let cur = rootDir;
  for (const p of parts.slice(0, -1)) { if (!cur.kids.has(p)) cur.kids.set(p, dir()); cur = cur.kids.get(p); }
  cur.kids.set(parts.at(-1), node);
}
const lorem = 'Meeting notes\n=============\n\n- Ship the file manager\n- Test drag and drop from the computer\n- Check that Delete only moves things to Trash\n\nUnicode works too: Fête été, 日本語, Привет, 🎉\n';
put('Download/Quarterly report.pdf', file(Buffer.alloc(214_000, 7), ago(90)));
put('Download/notes.txt', file(lorem, ago(30)));
put('Download/setup-guide.txt', file('Step 1: open ATD Link.\nStep 2: scan the code.\n', ago(2600)));
put('Download/Receipts/March.pdf', file(Buffer.alloc(88_000, 3), ago(9000)));
put('Download/Receipts/April.pdf', file(Buffer.alloc(91_000, 3), ago(5000)));
for (let i = 0; i < 6; i++) put(`DCIM/Camera/IMG_${String(2041 + i).padStart(4, '0')}.png`, file(png(i * 55), ago(120 + i * 700)));
put('DCIM/Camera/VID_0007.mp4', file(Buffer.alloc(4_800_000, 1), ago(300)));
for (let i = 0; i < 3; i++) put(`Pictures/Screenshots/Screenshot_${i + 1}.png`, file(png(200 + i * 30, 160, 280), ago(40 + i * 500)));
put('Pictures/Wallpaper.png', file(png(280, 320, 180), ago(8000)));
put('Documents/Budget 2026.csv', file('month,income,spend\njan,1200,900\nfeb,1250,870\n', ago(4000)));
put('Documents/Résumé — Ana Reyes.txt', file('Ana Reyes\nDesigner\n', ago(12000)));
put('Movies/trip.mp4', file(Buffer.alloc(9_500_000, 2), ago(20000)));
put('Music/track-01.mp3', file(Buffer.alloc(3_100_000, 4), ago(30000)));
put('Android/media/com.chat/readme.txt', file('app media', ago(9000)));
put('Android/data/com.secret.app/private.db', file('secret', ago(100)));
put('Android/obb/com.game/main.obb', file('obb', ago(100)));

const trash = new Map(); // id -> { name, from, deleted, node }
let nextId = 1;

class Err extends Error { constructor(status, code, message) { super(message); this.status = status; this.code = code; } }
const bad = (m) => new Err(400, 'bad_request', m);
const forbidden = (m) => new Err(403, 'forbidden', m);
const missing = (m = 'That item no longer exists.') => new Err(404, 'not_found', m);
const conflict = (m) => new Err(409, 'conflict', m);

function segments(raw) {
  if (typeof raw !== 'string') throw bad('A path is required.');
  if (raw.length > 4096) throw bad('That path is too long.');
  if (raw === '') return [];
  if (raw.startsWith('/')) throw bad("Paths must be relative to the phone's storage.");
  if (/[\u0000-\u001f\u007f\\]/.test(raw)) throw bad('That path contains characters that are not allowed.');
  const segs = (raw.endsWith('/') ? raw.slice(0, -1) : raw).split('/');
  for (const s of segs) if (!s || s === '.' || s === '..' || s.length > 255) throw bad('That path is not valid.');
  return segs;
}
function allowedSegs(segs) {
  if (!segs.length) return true;
  if (segs[0].toLowerCase() === TRASH_NAME.toLowerCase()) return false;
  if (segs.length >= 2 && segs[0].toLowerCase() === 'android' && ['data', 'obb'].includes(segs[1].toLowerCase())) return false;
  return true;
}
function check(segs) {
  if (!allowedSegs(segs)) throw forbidden(segs[0].toLowerCase() === TRASH_NAME.toLowerCase() ? 'That folder is managed by ATD Link. Use the Trash place instead.' : "Android keeps app data private, so it can't be opened from here.");
}
function walk(segs) {
  let cur = rootDir;
  for (const s of segs) { if (!cur.dir) return null; cur = cur.kids.get(s); if (!cur) return null; }
  return cur;
}
const locate = (raw) => { const segs = segments(raw); check(segs); return { segs, node: walk(segs), path: segs.join('/') }; };
const needDir = (t) => { if (!t.node) throw missing(); if (!t.node.dir) throw bad('That is not a folder.'); };
function cleanName(raw) {
  if (typeof raw !== 'string') throw bad('A name is required.');
  const n = raw.trim();
  if (!n) throw bad('Type a name.');
  if (n === '.' || n === '..') throw bad('That name is not allowed.');
  if (/[/\\\u0000-\u001f\u007f]/.test(n)) throw bad("A name can't contain / \\ or control characters.");
  if (n.length > 200 || Buffer.byteLength(n) > 255) throw bad('That name is too long.');
  return n;
}
function uniqueIn(d, name) {
  if (!d.kids.has(name)) return name;
  const dot = name.lastIndexOf('.');
  const stem = dot > 0 ? name.slice(0, dot) : name; const ext = dot > 0 ? name.slice(dot) : '';
  for (let n = 1; n < 10_000; n++) if (!d.kids.has(`${stem} (${n})${ext}`)) return `${stem} (${n})${ext}`;
  throw conflict('No free name.');
}
function mimeOf(name) {
  return ({ jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', pdf: 'application/pdf', txt: 'text/plain', csv: 'text/plain', md: 'text/plain', json: 'text/plain', html: 'text/plain', zip: 'application/zip', mp4: 'video/mp4', mp3: 'audio/mpeg' })[name.split('.').pop().toLowerCase()] || 'application/octet-stream';
}
const sizeOf = (n) => (n.dir ? 0 : n.data.length);

// ---------------------------------------------------------------- operations

function list(raw) {
  const t = locate(raw); needDir(t);
  const entries = [];
  for (const [name, n] of t.node.kids) {
    if (!allowedSegs([...t.segs, name])) continue;
    entries.push({ name, dir: n.dir, size: sizeOf(n), modified: n.modified, mime: n.dir ? '' : mimeOf(name) });
  }
  entries.sort((a, b) => (a.dir === b.dir ? a.name.toLowerCase().localeCompare(b.name.toLowerCase()) : a.dir ? -1 : 1));
  return { path: t.path, truncated: false, entries };
}
function mkdir(parent, name) {
  const t = locate(parent); needDir(t);
  const n = cleanName(name);
  check([...t.segs, n]);
  if (t.node.kids.has(n)) throw conflict(`“${n}” already exists here.`);
  t.node.kids.set(n, dir(Date.now()));
  return [[...t.segs, n].join('/')];
}
function rename(path, name) {
  const t = locate(path);
  if (!t.segs.length) throw forbidden("The phone's storage itself can't be changed.");
  if (!t.node) throw missing();
  const n = cleanName(name);
  const parentSegs = t.segs.slice(0, -1);
  check([...parentSegs, n]);
  const parent = walk(parentSegs);
  if (n === t.segs.at(-1)) return [t.path];
  if (parent.kids.has(n)) throw conflict(`“${n}” already exists here.`);
  parent.kids.delete(t.segs.at(-1)); parent.kids.set(n, t.node);
  return [[...parentSegs, n].join('/')];
}
function listOf(v, key) {
  if (!Array.isArray(v) || !v.length || v.length > MAX_ITEMS) throw bad(`“${key}” needs between 1 and ${MAX_ITEMS} entries.`);
  if (v.some((x) => typeof x !== 'string')) throw bad(`“${key}” must only contain text.`);
  return v;
}
function move(paths, to) {
  const dest = locate(to); needDir(dest);
  const srcs = [...new Map(listOf(paths, 'paths').map(locate).map((s) => [s.path, s])).values()];
  const seen = new Set();
  for (const s of srcs) {
    if (!s.segs.length) throw forbidden("The phone's storage itself can't be changed.");
    if (!s.node) throw missing();
    const name = s.segs.at(-1);
    if (s.node.dir && (dest.path === s.path || dest.path.startsWith(`${s.path}/`))) throw bad("A folder can't be moved into itself.");
    if (seen.has(name.toLowerCase())) throw conflict(`Two of the items are both called “${name}”.`);
    seen.add(name.toLowerCase());
    if (dest.node.kids.has(name)) throw conflict(`“${name}” already exists in that folder.`);
  }
  return srcs.map((s) => {
    const name = s.segs.at(-1);
    walk(s.segs.slice(0, -1)).kids.delete(name);
    dest.node.kids.set(name, s.node);
    return [...dest.segs, name].join('/');
  });
}
function remove(paths) {
  const all = [...new Map(listOf(paths, 'paths').map(locate).map((s) => [s.path, s])).values()];
  for (const s of all) { if (!s.segs.length) throw forbidden("The phone's storage itself can't be changed."); if (!s.node) throw missing(); }
  const top = all.filter((s) => !all.some((o) => o !== s && o.segs.length < s.segs.length && o.segs.every((p, i) => s.segs[i] === p)));
  for (const s of top) {
    walk(s.segs.slice(0, -1)).kids.delete(s.segs.at(-1));
    trash.set(`${(nextId++).toString(16).padStart(8, '0')}`, { name: s.segs.at(-1), from: s.segs.slice(0, -1).join('/'), deleted: Date.now(), node: s.node });
  }
  return top.length;
}
function trashList() {
  return [...trash.entries()].map(([id, t]) => ({ id, name: t.name, dir: t.node.dir, size: sizeOf(t.node), deleted: t.deleted, from: t.from, mime: t.node.dir ? '' : mimeOf(t.name) })).sort((a, b) => b.deleted - a.deleted);
}
function trashItem(id) {
  if (typeof id !== 'string' || !/^[0-9a-f]{8,40}$/.test(id)) throw bad('That trash item is not valid.');
  const t = trash.get(id);
  if (!t) throw missing('That item is no longer in the trash.');
  return t;
}
function restore(ids) {
  return listOf(ids, 'ids').map((id) => {
    const t = trashItem(id);
    let cur = rootDir; const segs = allowedSegs(t.from ? t.from.split('/') : []) ? (t.from ? t.from.split('/') : []) : [];
    for (const s of segs) { if (!cur.kids.has(s)) cur.kids.set(s, dir()); cur = cur.kids.get(s); }
    const name = uniqueIn(cur, t.name);
    cur.kids.set(name, t.node); trash.delete(id);
    return [...segs, name].join('/');
  });
}
function purge(ids) {
  const items = listOf(ids, 'ids').map((id) => [id, trashItem(id)]);
  for (const [id] of items) trash.delete(id);
  return items.length;
}

// ---------------------------------------------------------------- HTTP

const readAll = (req) => new Promise((res) => { const c = []; req.on('data', (d) => c.push(d)); req.on('end', () => res(Buffer.concat(c))); });

function multipart(buf, contentType) {
  const m = /boundary=(?:"([^"]+)"|([^;]+))/i.exec(contentType || '');
  if (!m) return [];
  const sep = Buffer.from(`--${m[1] || m[2]}`);
  const parts = []; let at = buf.indexOf(sep);
  while (at >= 0) {
    const next = buf.indexOf(sep, at + sep.length);
    if (next < 0) break;
    const part = buf.subarray(at + sep.length + 2, next - 2);
    const split = part.indexOf('\r\n\r\n');
    if (split > 0) {
      const head = part.subarray(0, split).toString('utf8');
      const fn = /filename="([^"]*)"/.exec(head);
      if (fn) parts.push({ filename: fn[1], data: part.subarray(split + 4) });
    }
    at = next;
  }
  return parts;
}

/** Returns true when the request was handled. */
export async function handleBrowse(req, url, send, json) {
  const p = url.pathname;
  if (!p.startsWith('/api/browse')) return false;
  const fail = (e) => json(e.status || 500, { error: e.code || 'failed', message: e.message });
  const action = p.slice('/api/browse/'.length);
  try {
    if (p === '/api/browse/status') { json(200, { access: !NOACCESS }); return true; }
    if (NOACCESS) {
      if (req.method === 'POST') await readAll(req);
      json(403, { error: 'no_access', message: 'Allow “All files access” for ATD Link in the phone’s Android settings (open the app, then Features), then try again.' });
      return true;
    }
    const get = req.method === 'GET';
    if (action === 'list' && get) { json(200, list(url.searchParams.get('path') ?? '')); return true; }
    if (action === 'trash' && get) { json(200, { items: trashList() }); return true; }
    if (action === 'download' && get) {
      const paths = url.searchParams.getAll('path');
      if (!paths.length) throw bad('Say which file to download.');
      const found = paths.map((x) => { const t = locate(x); if (!t.segs.length) throw bad('That is a folder, not a file.'); if (!t.node) throw missing(); if (t.node.dir) throw bad('That is a folder, not a file.'); return { name: t.segs.at(-1), node: t.node }; });
      const inline = url.searchParams.get('inline') === '1';
      const base = { 'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'private, no-store' };
      if (found.length > 1) {
        send(200, zipStore(found.map((f) => ({ name: f.name, data: f.node.data }))), { ...base, 'Content-Type': 'application/zip', 'Content-Disposition': 'attachment; filename="phone-files.zip"' });
        return true;
      }
      const { name, node } = found[0];
      const headers = { ...base, 'Content-Type': mimeOf(name), 'Accept-Ranges': 'bytes' };
      if (!inline) headers['Content-Disposition'] = `attachment; filename*=UTF-8''${encodeURIComponent(name)}`;
      const rm = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
      if (rm && (rm[1] || rm[2])) {
        const size = node.data.length;
        let start = rm[1] ? Number(rm[1]) : Math.max(0, size - Number(rm[2]));
        let end = rm[1] && rm[2] ? Math.min(Number(rm[2]), size - 1) : size - 1;
        if (start >= size) { send(416, '', { ...headers, 'Content-Range': `bytes */${size}` }); return true; }
        send(206, node.data.subarray(start, end + 1), { ...headers, 'Content-Range': `bytes ${start}-${end}/${size}` });
        return true;
      }
      send(200, node.data, headers);
      return true;
    }
    if (action === 'upload' && req.method === 'POST') {
      const t = locate(url.searchParams.get('path') ?? ''); needDir(t);
      const parts = multipart(await readAll(req), req.headers['content-type']);
      if (!parts.length) throw bad('No file was received.');
      const items = parts.map((part) => {
        const base = cleanName(part.filename.split(/[\\/]/).pop().replace(/^\.+|\.+$/g, '') || 'file');
        const name = uniqueIn(t.node, base);
        t.node.kids.set(name, file(part.data, Date.now()));
        return { path: [...t.segs, name].join('/'), name, size: part.data.length };
      });
      json(200, { ok: true, items });
      return true;
    }
    if (req.method === 'POST' && ['mkdir', 'rename', 'move', 'delete', 'restore', 'purge'].includes(action)) {
      let body;
      try { body = JSON.parse((await readAll(req)).toString('utf8')); } catch { throw bad('That request is not valid JSON.'); }
      if (!body || typeof body !== 'object' || Array.isArray(body)) throw bad('That request is not valid JSON.');
      if (action === 'mkdir') json(200, { ok: true, paths: mkdir(body.path, body.name) });
      else if (action === 'rename') json(200, { ok: true, paths: rename(body.path, body.name) });
      else if (action === 'move') json(200, { ok: true, paths: move(body.paths, body.to) });
      else if (action === 'delete') json(200, { ok: true, count: remove(body.paths) });
      else if (action === 'restore') json(200, { ok: true, paths: restore(body.ids) });
      else json(200, { ok: true, count: purge(body.ids) });
      return true;
    }
    json(404, { error: 'not_found', message: 'Unknown request.' });
  } catch (e) {
    if (e instanceof Err) fail(e); else { console.error(e); json(500, { error: 'failed', message: 'Something went wrong.' }); }
  }
  return true;
}
