// Phase 1 mock endpoints, mounted by mock-server.mjs. Dev tool only.
// PASSCODE=letmein  -> require the passcode (tests the lock screen)
// OFF=messages,find -> switch features off (tests disabled tabs)
// IDLE_MS=8000      -> idle lock after 8 seconds without page activity (0 / unset = off). The mock "phone" answers
//                      unlock requests through POST /api/mock/phone/approve and /api/mock/phone/deny (dev only).

import crypto from 'node:crypto';
import { handleBrowse } from './mock-browse.mjs';
import { handleMedia } from './mock-media.mjs';

const UNLOCK = 'gallery_unlock';
const PASSCODE = process.env.PASSCODE || '';
const FEATURES = { photos: true, notifications: true, messages: true, contacts: true, files: true, status: true, find: true, backup: true, mirror: true, control: process.env.CONTROL === '0' ? false : true };
FEATURES.autoDisconnect = false; // phone-side idle logout (off by default)
FEATURES.browse = true; // phone file manager (mock-browse.mjs)
FEATURES.media = true; // Media app (mock-media.mjs)
for (const f of (process.env.OFF || '').split(',').filter(Boolean)) FEATURES[f] = false;
const fails = { n: 0, until: 0 };

let notifs = [
  { key: 'n1', app: 'com.chat', appName: 'Messenger', title: 'Ana', text: 'Lunch at 12? I found a new place near the office.', time: Date.now() - 120000, canReply: true },
  { key: 'n2', app: 'com.news', appName: 'News', title: 'Storm warning', text: 'Heavy rain expected tonight across the region.', time: Date.now() - 3600000, canReply: false },
  { key: 'n3', app: 'com.bank', appName: 'Bank', title: 'Payment received', text: 'You received 1,250.00 from R3U Technologies.', time: Date.now() - 7200000, canReply: false },
];
const threads = [
  { id: 1, address: '+639171234567', name: 'Ana Reyes', date: Date.now() - 90000, unread: 1 },
  { id: 2, address: '+639189876543', name: 'Mama', date: Date.now() - 86400000, unread: 0 },
  { id: 3, address: 'GCASH', name: 'GCASH', date: Date.now() - 172800000, unread: 0 },
];
const sms = {
  1: [
    { id: 1, body: 'Are you free later?', date: Date.now() - 200000, outgoing: false },
    { id: 2, body: 'Yes, after 3pm', date: Date.now() - 150000, outgoing: true },
    { id: 3, body: 'See you at the office', date: Date.now() - 90000, outgoing: false },
  ],
  2: [{ id: 4, body: 'Dinner at home tonight?', date: Date.now() - 86500000, outgoing: false }],
  3: [{ id: 5, body: 'You have received PHP 500.00', date: Date.now() - 172800000, outgoing: false }],
};
let phoneFiles = [{ id: 1, name: 'notes.txt', size: 1234, modified: Date.now() - 600000, mime: 'text/plain', data: Buffer.from('hello from the phone') }];
let fileId = 2;
const clip = { text: 'https://example.com/shared-from-phone', time: Date.now() };
let ringing = false;
const contacts = [
  { id: 1, name: 'Ana Reyes', numbers: ['+63 917 555 0142', '+63 2 8555 0190'], emails: ['ana.reyes@example.com'] },
  { id: 2, name: 'Bea Santos', numbers: ['+63 918 555 0121'], emails: [] },
  { id: 3, name: 'Carlo Dizon', numbers: ['+63 920 555 0177'], emails: ['carlo@example.com'] },
  { id: 4, name: 'Mama', numbers: ['+63 917 555 0100'], emails: [] },
  { id: 5, name: 'Rico Lim', numbers: ['+63 922 555 0166'], emails: ['rico.lim@example.com'] },
  { id: 6, name: 'Tita Joy', numbers: ['+63 915 555 0133'], emails: [] },
  { id: 7, name: 'Dennis Cruz', numbers: ['+63 917 555 0201'], emails: [] },
  { id: 8, name: 'Elena Park', numbers: ['+63 918 555 0202'], emails: ['elena@example.com'] },
  { id: 9, name: 'Francis Tan', numbers: ['+63 919 555 0203'], emails: [] },
  { id: 10, name: 'Grace Uy', numbers: ['+63 920 555 0204'], emails: [] },
  { id: 11, name: 'Henry Ong', numbers: ['+63 921 555 0205'], emails: ['henry@example.com'] },
  { id: 12, name: 'Isabel Go', numbers: [], emails: ['isabel@example.com'] },
  { id: 13, name: 'Jun Ramos', numbers: ['+63 923 555 0207'], emails: [] },
  { id: 14, name: 'Kim Villanueva', numbers: ['+63 924 555 0208'], emails: [] },
];

const backup = { url: '', secret: '', photos: true, videos: true, wifiOnly: true };
const backupSettings = () => ({ configured: !!(backup.url && backup.secret), urlHint: backup.url ? '…' + backup.url.slice(-14) : '', photos: backup.photos, videos: backup.videos, wifiOnly: backup.wifiOnly, builtIn: !!process.env.BACKUP_BUILTIN });

// ---- idle lock: same rules as the phone's IdleLock (per-browser session, 423 idle_locked, unlock requests that expire)
const IDLE_MS = Number(process.env.IDLE_MS || 0);
const REQUEST_TTL_MS = Number(process.env.IDLE_REQUEST_TTL_MS || 120000);
const idleSessions = new Map(); // id -> { last, locked, pending }
const idleRequests = new Map(); // id -> { sid, at, status }
export const BID_COOKIE = 'mock_bid';
export function mintBid(locked = false) {
  const id = crypto.randomBytes(8).toString('hex');
  idleSessions.set(id, { last: Date.now(), locked, pending: null, lastAsk: 0 });
  return id;
}
export const idleEnabled = () => IDLE_MS > 0;
const evalLocked = (s) => { if (!s.locked && Date.now() - s.last >= IDLE_MS) s.locked = true; return s.locked; };
const reqStatus = (r) => { if (r.status === 'pending' && Date.now() - r.at >= REQUEST_TTL_MS) r.status = 'expired'; return r.status; };
const WALLPAPER_SVG = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 360 760"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#1d2b64"/><stop offset="0.55" stop-color="#7b4397"/><stop offset="1" stop-color="#f8a06b"/></linearGradient></defs><rect width="360" height="760" fill="url(#g)"/><circle cx="250" cy="520" r="90" fill="#ffd8a8" opacity="0.85"/><path d="M0 600 Q90 520 180 600 T360 580 V760 H0Z" fill="#1a1233" opacity="0.8"/></svg>';

const readBody = (req) => new Promise((res) => { let b = ''; req.on('data', (d) => (b += d)); req.on('end', () => res(b)); });
const field = (raw, k) => { try { return JSON.parse(raw)[k]; } catch { return undefined; } };

const featureOf = (p) =>
  p.startsWith('/api/notifications') ? 'notifications'
    : p.startsWith('/api/sms') ? 'messages'
      : p === '/api/contacts' ? 'contacts'
      : p.startsWith('/api/files') || p.startsWith('/api/clipboard') ? 'files'
        : p === '/api/status' || p === '/api/wallpaper' ? 'status'
          : p.startsWith('/api/find') || p === '/api/open' ? 'find'
            : p.startsWith('/api/backup') ? 'backup'
            : p === '/api/mirror/input' ? 'control'
            : p.startsWith('/api/mirror') ? 'mirror'
            : p.startsWith('/api/browse') ? 'browse'
            : p.startsWith('/api/media') ? 'media'
            : p.startsWith('/api/photos') || p === '/api/albums' || p === '/api/download' || p.startsWith('/api/trash') ? 'photos'
              : null;


// ---- mock screen mirror: tiny embedded JPEGs (two portrait, one landscape) served as motion JPEG at ~5 fps.
// The "phone" rotates every 8 seconds so rotation handling can be tested. MIRROR=1 turns it on.
let mirrorQuality = 'balanced';
const MIRROR_FRAMES = [
  '/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAA0JCgsKCA0LCgsODg0PEyAVExISEyccHhcgLikxMC4pLSwzOko+MzZGNywtQFdBRkxOUlNSMj5aYVpQYEpRUk//2wBDAQ4ODhMREyYVFSZPNS01T09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT0//wAARCAGGALQDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDzCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiu1or0v7P8A734f8E5vrHkcVRXa0Uf2f/e/D/gh9Y8jiqK7Wij+z/734f8ABD6x5HFUV2tFH9n/AN78P+CH1jyOKortaKP7P/vfh/wQ+seRxVFdrRR/Z/8Ae/D/AIIfWPI4qiu1oo/s/wDvfh/wQ+seRxVFdrRR/Z/978P+CH1jyOKortaKP7P/AL34f8EPrHkcVRXa0Uf2f/e/D/gh9Y8jiqK7Wij+z/734f8ABD6x5HFUV2tFH9n/AN78P+CH1jyCiiivRMAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACrekosmr2SSKrI06BlYZBG4cGqlKjtG6vGxV1OVZTgg+opNXVikbLSQDTZJ4xbT3cTAM6QAIEbvtKgEgjGcfxCpo4o/sYm/0S3mlMBcywhlXPm8AbTjIVW7CsKGaWB98Erxv03IxB/Sh5pZN++V23sGbLE7iM4J9TyfzrN0+lyrmpPKEtL/AMu3hQR3SxoGhQsikScZx7Dn2q7d29u17MG+zGOK8bPlxbBFGoYlWwoznAx16GueaWR9++R23tvfLE7m55PqeT+ZpTcTnzMzSfvTmT5j859T69T+dJ030C5qXkccVtPdQrA2+WB0ZYxt5WTcACOm5TxjsKivla51C3tkSFA8cJ+SJU5aNSScAdyTWeZZDEIjI5jHRNxx37fifzNHmybw/mPvAChtxyABjH5cVSg0K5e1hIDJFcWnleVICv7tSACp6cgc7Sufc1nUu9tgTcdgOQueAfX9BSVUVZWE9QoooqgCiiigAooooAKKKKACiiigAooooAKKKKACiiikMKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAopKKCrC0UlFAWFopKKAsLRSUUBYWikooCwtFJRQFhaKSigLC0UlFAWFopKKAsLRSUUBYWikooCwtFJRQFgooooGFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUigooooAKKKKACiiigAqW3tri6kMdtBLM4GSsaFiB64FdJ4c8JvfJHe6gWjtyQVixhpV9c9h09yPTg13VpaW1lAILSFIox2UYycYyfU8dTXJWxcYO0dWWoXPPbbwZrE27zEht8Yx5kmd3025/Wpv+EG1T/n4s/++2/+Jr0KiuR42qVyI8ovNA1ayTzLixlCYJLJhwoHUkrnH41m17TWHrPhew1QNIirbXJOfNRevOTleAc569enPat6eOvpNCdPseZUVa1HT7nTLx7W7Ta68gjow7EHuKq13ppq6M7BRRRQAUUUUAFFFFABRRRQAUUUUDsFFFFAWCiiigLBXTeDdDTUbhry7jV7WE4Ck/ffg4I7gA/y681zSI0kixxqzuxAVVGSSewFevaZZR6dp0FnEcrEuCf7x6k/icmuTF1XCFluyoq7LVFFFeSahRRRQAUUUUAZuu6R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',
].map((b) => Buffer.from(b, 'base64'));

function serveMirrorStream(req, res) {
  res.writeHead(200, { 'Content-Type': 'multipart/x-mixed-replace; boundary=frame', 'Cache-Control': 'no-store' });
  let n = 0;
  const t = setInterval(() => {
    const landscape = Math.floor(Date.now() / 8000) % 2 === 1;
    const jpg = MIRROR_FRAMES[landscape ? 2 : n++ % 2];
    res.write(`--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.length}\r\n\r\n`);
    res.write(jpg);
    res.write('\r\n');
  }, 200);
  req.on('close', () => clearInterval(t));
}

/** Returns true when the request was handled. */
export async function handlePhase1(req, url, send0, json0, res) {
  const cookies = (req.headers.cookie || '').split(';').map((c) => c.trim());
  const unlocked = !PASSCODE || cookies.includes(`${UNLOCK}=ok`);

  // Which browser is this? An unknown or missing id gets a new LOCKED session (clearing the cookie escapes nothing).
  let sid = null;
  let sess = null;
  let freshCookie = null;
  if (idleEnabled()) {
    sid = (cookies.find((c) => c.startsWith(`${BID_COOKIE}=`)) || '').slice(BID_COOKIE.length + 1);
    sess = idleSessions.get(sid);
    if (!sess) { sid = mintBid(true); sess = idleSessions.get(sid); freshCookie = `${BID_COOKIE}=${sid}; Path=/; HttpOnly; SameSite=Strict`; }
    evalLocked(sess);
  }
  const send = (code, body, headers = {}) => send0(code, body, freshCookie ? { ...headers, 'Set-Cookie': freshCookie } : headers);
  const json = (code, obj) => send(code, JSON.stringify(obj), { 'Content-Type': 'application/json' });

  if (url.pathname.startsWith('/api/mock/phone/')) { // stands in for the phone's biometric prompt
    const verb = url.pathname.split('/').pop();
    const pend = [...idleRequests.entries()].filter(([, r]) => reqStatus(r) === 'pending');
    if (!pend.length) { json(404, { error: 'nothing_pending' }); return true; }
    const [id, r] = pend[pend.length - 1];
    if (verb === 'approve') { r.status = 'approved'; const t = idleSessions.get(r.sid); if (t) { t.locked = false; t.last = Date.now(); t.pending = null; } }
    else { r.status = 'denied'; const t = idleSessions.get(r.sid); if (t) t.pending = null; }
    json(200, { ok: true, request: id, status: r.status });
    return true;
  }
  if (url.pathname.startsWith('/api/lock/')) {
    await readBody(req);
    if (!sess) { json(200, { ok: true, enabled: false }); return true; }
    const p = url.pathname;
    if (p === '/api/lock/activity') { if (!sess.locked) sess.last = Date.now(); json(200, { ok: true, locked: sess.locked }); return true; }
    if (p === '/api/lock/idle') { sess.locked = true; json(200, { ok: true, locked: true }); return true; }
    if (p === '/api/lock/unlock') {
      if (!sess.locked) { json(409, { error: 'not_locked' }); return true; }
      const cur = sess.pending && idleRequests.get(sess.pending);
      if (cur && reqStatus(cur) === 'pending') { json(200, { requestId: sess.pending, status: 'pending' }); return true; }
      if (Date.now() - sess.lastAsk < 2000) { json(429, { error: 'too_soon' }); return true; }
      const id = crypto.randomBytes(8).toString('hex');
      idleRequests.set(id, { sid, at: Date.now(), status: 'pending' });
      sess.pending = id; sess.lastAsk = Date.now();
      console.log('[mock] unlock request', id, '-> POST /api/mock/phone/approve (or /deny) to answer');
      json(200, { requestId: id, status: 'pending' });
      return true;
    }
    if (p === '/api/lock/status') {
      const id = url.searchParams.get('id');
      if (!id) { json(200, { locked: sess.locked }); return true; }
      const r = idleRequests.get(id);
      if (!r || r.sid !== sid) { json(404, { error: 'unknown_request', locked: sess.locked }); return true; }
      json(200, { status: reqStatus(r), locked: sess.locked });
      return true;
    }
    json(404, { error: 'not_found' });
    return true;
  }

  if (url.pathname === '/api/session') {
    if (sess && sess.locked) { json(200, { passcodeRequired: !!PASSCODE, unlocked: false, idleLocked: true, idleLockMs: 0, device: '', features: {} }); return true; }
    json(200, { passcodeRequired: !!PASSCODE, unlocked, idleLocked: false, idleLockMs: IDLE_MS, device: 'Mock phone', features: FEATURES });
    return true;
  }
  if (sess && sess.locked && url.pathname.startsWith('/api/')) { json(423, { error: 'idle_locked' }); return true; }
  if (url.pathname === '/api/login' && req.method === 'POST') {
    const raw = await readBody(req);
    if (Date.now() < fails.until) { json(429, { error: 'locked_out', retryAfterSec: Math.ceil((fails.until - Date.now()) / 1000) }); return true; }
    if (!PASSCODE || field(raw, 'passcode') === PASSCODE) {
      fails.n = 0;
      send(200, '{"ok":true}', { 'Content-Type': 'application/json', 'Set-Cookie': `${UNLOCK}=ok; Path=/; HttpOnly; SameSite=Strict` });
      return true;
    }
    fails.n++;
    if (fails.n >= 5) { fails.until = Date.now() + 30000; json(429, { error: 'locked_out', retryAfterSec: 30 }); return true; }
    json(403, { error: 'wrong_passcode', attemptsLeft: 5 - fails.n });
    return true;
  }
  if (url.pathname.startsWith('/api/') && !unlocked) { json(423, { error: 'locked' }); return true; }

  const feat = featureOf(url.pathname);
  if (feat && !FEATURES[feat]) { json(403, { error: 'feature_disabled', feature: feat }); return true; }

  const p = url.pathname;
  if (await handleBrowse(req, url, send, json)) return true;
  if (await handleMedia(req, url, json, res)) return true;
  if (p === '/api/mirror/status') { json(200, { active: process.env.MIRROR === '1', control: process.env.MIRROR === '1' && FEATURES.control && process.env.SERVICE !== '0', quality: mirrorQuality }); return true; }
  if (p === '/api/mirror/input' && req.method === 'POST') {
    const raw = await readBody(req);
    if (process.env.MIRROR !== '1' || process.env.SERVICE === '0') { json(409, { error: process.env.MIRROR !== '1' ? 'not_active' : 'service_not_connected' }); return true; }
    let b; try { b = JSON.parse(raw); } catch { json(400, { error: 'bad_input' }); return true; }
    const frac = (v) => typeof v === 'number' && v >= 0 && v <= 1;
    const ok = (b.type === 'tap' || b.type === 'longpress') ? frac(b.x) && frac(b.y)
      : b.type === 'swipe' ? frac(b.x1) && frac(b.y1) && frac(b.x2) && frac(b.y2)
        : b.type === 'key' ? ['back', 'home', 'recents', 'enter', 'backspace'].includes(b.key)
          : b.type === 'text' ? typeof b.text === 'string' && b.text.length > 0 && b.text.length <= 500 : false;
    if (!ok) { json(400, { error: 'bad_input' }); return true; }
    console.log('[mock] mirror input', raw);
    json(200, { ok: true });
    return true;
  }
  if (p === '/api/mirror/quality' && req.method === 'POST') {
    const level = field(await readBody(req), 'level');
    if (!['low', 'balanced', 'high'].includes(level)) { json(400, { error: 'bad_level' }); return true; }
    mirrorQuality = level;
    json(200, { ok: true });
    return true;
  }
  if (p === '/api/mirror/stream') {
    if (process.env.MIRROR !== '1') { json(409, { error: 'not_active' }); return true; }
    serveMirrorStream(req, res);
    return true;
  }
  if (p === '/api/status') {
    json(200, { name: 'Mock phone', model: 'Pixel 8', androidVersion: '14', batteryPercent: 53, charging: true, storageFreeBytes: 41e9, storageTotalBytes: 128e9, connection: process.env.CONN || 'wifi', uptimeSeconds: Math.floor(process.uptime()) + 3720 });
    return true;
  }
  if (p === '/api/wallpaper') {
    if (process.env.WALLPAPER === '0') { res.writeHead(204, { 'Cache-Control': 'no-store' }); res.end(); return true; }
    // Placeholder wallpaper: a generated SVG (no binary in the repo). The real phone sends a JPEG.
    res.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'private, max-age=60' });
    res.end(WALLPAPER_SVG);
    return true;
  }
  if (p === '/api/notifications' && req.method === 'GET') { json(200, { connected: true, items: notifs }); return true; }
  if (p === '/api/notifications/dismiss') { const k = field(await readBody(req), 'key'); notifs = notifs.filter((n) => n.key !== k); json(200, { ok: true }); return true; }
  if (p === '/api/notifications/reply') { await readBody(req); json(200, { ok: true }); return true; }
  if (p === '/api/sms/threads') {
    json(200, { permission: true, threads: threads.map((t) => ({ ...t, snippet: (sms[t.id].at(-1) || {}).body || '' })) });
    return true;
  }
  const sm = p.match(/^\/api\/sms\/threads\/(\d+)$/);
  if (sm) { json(200, { messages: sms[Number(sm[1])] || [] }); return true; }
  if (p === '/api/sms/send') {
    const raw = await readBody(req);
    const t = threads.find((x) => x.address === field(raw, 'to'));
    if (t) sms[t.id].push({ id: Date.now(), body: field(raw, 'body'), date: Date.now(), outgoing: true });
    json(200, { ok: true });
    return true;
  }
  if (p === '/api/files' && req.method === 'GET') { json(200, { items: phoneFiles.map(({ data, ...f }) => f) }); return true; }
  if (p === '/api/files/upload') {
    const chunks = [];
    await new Promise((r) => { req.on('data', (d) => chunks.push(d)); req.on('end', r); });
    const body = Buffer.concat(chunks).toString('latin1');
    const names = [...body.matchAll(/filename="([^"]+)"/g)].map((m) => m[1]);
    for (const n of names) phoneFiles.unshift({ id: fileId++, name: n, size: Math.floor(body.length / Math.max(1, names.length)), modified: Date.now(), mime: 'application/octet-stream', data: Buffer.from('mock') });
    json(200, { items: [] });
    return true;
  }
  const fm = p.match(/^\/api\/files\/(\d+)(\/download)?$/);
  if (fm) {
    const f = phoneFiles.find((x) => x.id === Number(fm[1]));
    if (!f) { send(404, 'nf'); return true; }
    if (req.method === 'DELETE') { phoneFiles = phoneFiles.filter((x) => x !== f); json(200, { ok: true }); return true; }
    send(200, f.data, { 'Content-Type': f.mime, 'Content-Disposition': `attachment; filename="${f.name}"` });
    return true;
  }
  if (p === '/api/clipboard' && req.method === 'GET') { json(200, clip); return true; }
  if (p === '/api/clipboard' && req.method === 'POST') { await readBody(req); json(200, { ok: true }); return true; }
  if (p === '/api/contacts') { json(200, { permission: true, items: contacts }); return true; }
  if (p === '/api/open') {
    const raw = await readBody(req);
    const kind = field(raw, 'kind');
    const value = String(field(raw, 'value') || '').trim();
    if (kind === 'link' && !/^https?:\/\/[^\s]+$/i.test(value)) { json(400, { error: 'Only http and https links can be opened.' }); return true; }
    if (kind === 'dial' && !/^[+0-9 ()-]{3,24}$/.test(value)) { json(400, { error: 'Enter a valid phone number.' }); return true; }
    json(200, { ok: true });
    return true;
  }
  if (p === '/api/backup' && req.method === 'GET') { json(200, backupSettings()); return true; }
  if (p === '/api/backup' && req.method === 'POST') {
    const raw = await readBody(req);
    const url = String(field(raw, 'url') || '').trim();
    const secret = String(field(raw, 'secret') || '');
    if (url && !/^https:\/\/script\.google\.com\/[A-Za-z0-9_\-./]+\/exec$/.test(url)) { json(400, { error: 'Use the address that ends in /exec from script.google.com.' }); return true; }
    if (secret && secret.length < 8) { json(400, { error: 'The secret must be at least 8 characters.' }); return true; }
    const photos = field(raw, 'photos') !== false, videos = field(raw, 'videos') !== false;
    if (!photos && !videos) { json(400, { error: 'Pick photos, videos or both.' }); return true; }
    if (url) backup.url = url;
    if (secret) backup.secret = secret;
    Object.assign(backup, { photos, videos, wifiOnly: field(raw, 'wifiOnly') !== false });
    if (!backup.url || !backup.secret) { json(400, { error: 'Enter the script address and the secret.' }); return true; }
    json(200, { ok: true, reachable: !process.env.BACKUP_UNREACHABLE });
    return true;
  }
  if (p === '/api/backup/clear' && req.method === 'POST') { await readBody(req); Object.assign(backup, { url: '', secret: '' }); json(200, { ok: true }); return true; }
  if (p === '/api/find' && req.method === 'GET') { json(200, { ringing }); return true; }
  if (p === '/api/find/ring') { await readBody(req); ringing = true; json(200, { ringing }); return true; }
  if (p === '/api/find/stop') { await readBody(req); ringing = false; json(200, { ringing }); return true; }
  return false;
}
