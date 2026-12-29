// Mock of /api/media for the Media app. Dev tool only; nothing here is committed as media.
//   music: tones generated in memory as WAV (a few seconds each), with HTTP Range support
//   videos: thumbnails are generated SVG. The video bytes come from a clip you PUT to /api/media/_mock/video
//           (for example one recorded in the browser), because there is no encoder in this repo.
//   MEDIA_PERM=music|videos|both|none  -> pretend the phone permission is missing for that list
const PERM = process.env.MEDIA_PERM || '';

const SR = 8000;
function wav(freq, seconds, freq2 = 0) {
  const n = SR * seconds;
  const buf = Buffer.alloc(44 + n * 2);
  buf.write('RIFF', 0); buf.writeUInt32LE(36 + n * 2, 4); buf.write('WAVEfmt ', 8);
  buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(1, 22);
  buf.writeUInt32LE(SR, 24); buf.writeUInt32LE(SR * 2, 28); buf.writeUInt16LE(2, 32); buf.writeUInt16LE(16, 34);
  buf.write('data', 36); buf.writeUInt32LE(n * 2, 40);
  for (let i = 0; i < n; i++) {
    const env = Math.min(1, i / 400, (n - i) / 400);
    const f = freq2 && i > n / 2 ? freq2 : freq;
    buf.writeInt16LE(Math.round(Math.sin((2 * Math.PI * f * i) / SR) * 9000 * env), 44 + i * 2);
  }
  return buf;
}

const TRACKS = [
  ['Morning Light', 'Luna Park', 'Daybreak', 262, 330, 24], ['Slow River', 'Luna Park', 'Daybreak', 294, 349, 20],
  ['Paper Planes', 'The Weekenders', 'Short Trips', 330, 392, 18], ['Late Bus Home', 'The Weekenders', 'Short Trips', 220, 262, 22],
  ['Neon Rain', 'Kite & Key', '', 349, 440, 16], ['Voice memo 12', '', '', 440, 0, 6],
  ['A very long track title that should be cut off with an ellipsis instead of breaking the layout', 'An artist with a rather long name too', 'Album', 392, 494, 15],
];
const music = TRACKS.map(([title, artist, album, f1, f2, s], i) => ({
  id: i + 1, name: `${title.slice(0, 20).replace(/\W+/g, '_')}.${['mp3', 'm4a', 'flac', 'ogg', 'wav', 'm4a', 'mp3'][i]}`,
  title, artist, album, durationMs: s * 1000, size: SR * 2 * s + 44, added: Date.now() - i * 86400000, data: wav(f1, s, f2),
}));

const COLORS = [['#3d5afe', '#8a5cf6'], ['#0f7f8c', '#1d6f42'], ['#b4233f', '#a35f00'], ['#566678', '#2a3340']];
const VIDEOS = [['Beach day', 83], ['Birthday dinner', 214], ['Screen recording', 37], ['Road trip timelapse', 3725], ['Cat', 9], ['Concert (wide)', 612]];
const videos = VIDEOS.map(([title, s], i) => ({
  id: 101 + i, name: `${title.replace(/\W+/g, '_')}.${['mp4', 'mp4', 'webm', 'mkv', '3gp', 'mp4'][i]}`, title, artist: '', album: '',
  durationMs: s * 1000, size: s * 1.2e6, added: Date.now() - i * 3600000,
}));

let clip = null; // Buffer of a video, PUT by the developer
let clipType = 'video/webm';

function thumbSvg(v) {
  const [a, b] = COLORS[v.id % COLORS.length];
  const wide = v.title.includes('wide');
  const [w, h] = wide ? [640, 270] : [480, 270];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs><rect width="100%" height="100%" fill="url(#g)"/><text x="50%" y="52%" text-anchor="middle" fill="#fff" font-family="sans-serif" font-size="30" opacity=".85">${v.title}</text></svg>`;
}

function serveBuffer(req, res, buf, type) {
  const total = buf.length;
  const m = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
  const head = { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' };
  if (m && (m[1] || m[2])) {
    let start = m[1] ? Number(m[1]) : total - Number(m[2]);
    let end = m[1] && m[2] ? Number(m[2]) : total - 1;
    start = Math.max(0, start); end = Math.min(end, total - 1);
    if (start >= total || end < start) { res.writeHead(416, { 'Content-Range': `bytes */${total}` }); res.end(); return; }
    res.writeHead(206, { ...head, 'Content-Range': `bytes ${start}-${end}/${total}`, 'Content-Length': end - start + 1 });
    res.end(buf.subarray(start, end + 1));
    return;
  }
  res.writeHead(200, { ...head, 'Content-Length': total });
  res.end(buf);
}

const pub = ({ data, ...rest }) => rest;
const has = (list) => !(PERM === 'both' || PERM === list);

export async function handleMedia(req, url, json, res) {
  const p = url.pathname;
  if (p === '/api/media/_mock/video' && req.method === 'PUT') {
    const chunks = [];
    await new Promise((r) => { req.on('data', (d) => chunks.push(d)); req.on('end', r); });
    clip = Buffer.concat(chunks);
    clipType = req.headers['content-type'] || 'video/webm';
    json(200, { ok: true, bytes: clip.length });
    return true;
  }
  if (!p.startsWith('/api/media')) return false;
  if (req.method !== 'GET') { json(405, { error: 'method_not_allowed' }); return true; }
  if (p === '/api/media/status') { json(200, { music: has('music'), videos: has('videos') }); return true; }
  const m = /^\/api\/media\/(music|videos)(?:\/(\d+)\/(stream|thumb))?$/.exec(p);
  if (!m) { json(404, { error: 'not_found' }); return true; }
  const list = m[1];
  if (!has(list)) { json(403, { error: 'no_permission', message: 'Allow music and video access for ATD Link on the phone (open the app, then Features).' }); return true; }
  if (!m[2]) { json(200, { items: (list === 'music' ? music : videos).map(pub) }); return true; }
  const id = Number(m[2]);
  if (list === 'music') {
    const t = music.find((x) => x.id === id);
    if (!t || m[3] !== 'stream') { json(404, { error: 'not_found' }); return true; }
    serveBuffer(req, res, t.data, 'audio/wav');
    return true;
  }
  const v = videos.find((x) => x.id === id);
  if (!v) { json(404, { error: 'not_found' }); return true; }
  if (m[3] === 'thumb') {
    const body = Buffer.from(thumbSvg(v));
    res.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Content-Length': body.length, 'Cache-Control': 'private, max-age=60' });
    res.end(body);
    return true;
  }
  if (!clip) { json(404, { error: 'not_found' }); return true; }
  serveBuffer(req, res, clip, clipType);
  return true;
}
