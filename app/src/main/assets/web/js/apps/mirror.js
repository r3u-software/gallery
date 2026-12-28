// Screen: a live picture of the phone screen, with screenshot, recording, full screen and a quality choice.
// Sharing is started and stopped on the phone itself.

import { getJSON, sendJSON } from '../api.js';
import { el, toast } from '../ui.js';
import { shell } from '../shell.js';
import { control } from './mirror-control.js';

const $ = (id) => document.getElementById(id);

const S = { timer: 0, orientTimer: 0, active: false, streaming: false, quality: null, rec: null };

const QUALITIES = [
  { value: 'low', label: 'Low' },
  { value: 'balanced', label: 'Balanced' },
  { value: 'high', label: 'High' },
];

// ---------------------------------------------------------------- helpers

const stamp = () => {
  const d = new Date();
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
};

function saveBlob(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
}

const hasFrame = () => { const i = $('mirrorImg'); return S.active && i.naturalWidth > 0; };
const redraw = () => { if (shell.active === app) shell.refreshRibbon(); };

// ---------------------------------------------------------------- stream state

function showOff() {
  stopRecording();
  const img = $('mirrorImg');
  img.removeAttribute('src');
  $('mirrorStage').hidden = true;
  $('mirrorOff').hidden = false;
  S.streaming = false;
}

function startStream() {
  $('mirrorImg').src = `/api/mirror/stream?${Date.now()}`;
  S.streaming = true;
}

function setActive(on) {
  const changed = on !== S.active;
  S.active = on;
  if (on) {
    if (!S.streaming) startStream();
    $('mirrorStage').hidden = false;
    $('mirrorOff').hidden = true;
  } else if (S.streaming || changed) {
    showOff();
  }
  if (changed) redraw();
}

function setQuality(q) {
  const next = QUALITIES.some((o) => o.value === q) ? q : null;
  if (next === S.quality) return;
  S.quality = next;
  redraw();
}

async function poll() {
  try {
    const s = await getJSON('/api/mirror/status');
    setQuality(s.quality);
    setActive(!!s.active);
    control.sync(!!s.control);
  } catch {
    setActive(false);
    control.sync(false);
  }
}

function reconnect() {
  S.active = false;
  showOff();
  poll();
}

// ---------------------------------------------------------------- layout (rotation, full screen)

/** Follows the phone's rotation: the picture's natural size changes when the phone turns. */
function syncOrientation() {
  const img = $('mirrorImg');
  if (!img.naturalWidth) return;
  $('mirrorStage').dataset.orient = img.naturalWidth > img.naturalHeight ? 'landscape' : 'portrait';
}

let hintTimer = 0;
function onFullscreenChange() {
  const hint = $('mirrorHint');
  clearTimeout(hintTimer);
  if (document.fullscreenElement === $('mirrorStage')) {
    hint.hidden = true;
    void hint.offsetWidth; // restart the fade animation
    hint.hidden = false;
    hintTimer = setTimeout(() => { hint.hidden = true; }, 3600);
  } else {
    hint.hidden = true;
  }
}

function goFullscreen() {
  $('mirrorStage').requestFullscreen?.().catch(() => toast('Full screen is not available here', { kind: 'error' }));
}

// ---------------------------------------------------------------- screenshot

function screenshot() {
  const img = $('mirrorImg');
  if (!hasFrame()) return;
  const c = document.createElement('canvas');
  c.width = img.naturalWidth;
  c.height = img.naturalHeight;
  try {
    c.getContext('2d').drawImage(img, 0, 0);
    c.toBlob((blob) => {
      if (!blob) { toast('Could not save the screenshot', { kind: 'error' }); return; }
      const name = `ATD-Link-screen-${stamp()}.png`;
      saveBlob(blob, name);
      toast(`Saved ${name}`);
    }, 'image/png');
  } catch {
    toast('Could not save the screenshot', { kind: 'error' });
  }
}

// ---------------------------------------------------------------- recording

const REC_FPS = 10;

function recMime() {
  if (typeof MediaRecorder === 'undefined' || !HTMLCanvasElement.prototype.captureStream) return '';
  return ['video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm'].find((m) => MediaRecorder.isTypeSupported(m)) || '';
}

const fmtTime = (sec) => `${String(Math.floor(sec / 60)).padStart(2, '0')}:${String(sec % 60).padStart(2, '0')}`;

function startRecording() {
  const img = $('mirrorImg');
  const mime = recMime();
  if (S.rec || !mime || !hasFrame()) return;
  // The canvas keeps the size it started with; if the phone rotates, frames are letterboxed into it.
  const canvas = document.createElement('canvas');
  canvas.width = img.naturalWidth;
  canvas.height = img.naturalHeight;
  const ctx = canvas.getContext('2d');
  const draw = () => {
    const w = img.naturalWidth, h = img.naturalHeight;
    if (!w) return;
    const k = Math.min(canvas.width / w, canvas.height / h);
    ctx.fillStyle = '#000';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, (canvas.width - w * k) / 2, (canvas.height - h * k) / 2, w * k, h * k);
  };
  draw();
  const stream = canvas.captureStream(REC_FPS);
  const rec = new MediaRecorder(stream, { mimeType: mime });
  const chunks = [];
  rec.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
  const r = { rec, stream, chunks, started: Date.now(), drawTimer: setInterval(draw, 1000 / REC_FPS), clock: 0 };
  rec.onstop = () => {
    if (chunks.length) {
      const name = `ATD-Link-screen-${stamp()}.webm`;
      saveBlob(new Blob(chunks, { type: 'video/webm' }), name);
      toast(`Saved ${name}`);
    }
  };
  rec.start(1000);
  const tick = () => { $('mirrorRecTime').textContent = fmtTime(Math.floor((Date.now() - r.started) / 1000)); };
  tick();
  r.clock = setInterval(tick, 500);
  $('mirrorRec').hidden = false;
  S.rec = r;
  redraw();
}

/** Stops and saves the recording (if any) and releases everything it held. */
function stopRecording() {
  const r = S.rec;
  if (!r) return;
  S.rec = null;
  clearInterval(r.drawTimer);
  clearInterval(r.clock);
  $('mirrorRec').hidden = true;
  try { if (r.rec.state !== 'inactive') r.rec.stop(); } catch { /* already stopped */ }
  r.stream.getTracks().forEach((t) => t.stop());
  redraw();
}

// ---------------------------------------------------------------- quality

async function changeQuality(level) {
  const before = S.quality;
  S.quality = level;
  try {
    const r = await sendJSON('/api/mirror/quality', { level });
    if (!r.ok) throw new Error('rejected');
    stopRecording();
    startStream(); // reconnect so the new setting takes effect
  } catch {
    S.quality = before;
    toast('Could not change the quality', { kind: 'error' });
  }
  redraw();
}

// ---------------------------------------------------------------- app

export const app = {
  id: 'mirror',
  label: 'Screen',
  icon: 'screen',
  feature: 'mirror',
  paneTitle: 'Screen',
  searchPlaceholder: 'Search',

  mount() {
    const img = $('mirrorImg');
    control.attach(img, () => { if (shell.active === app) shell.refreshRibbon(); });
    // The stream ends when the phone stops sharing or the connection drops: show the "not running" card.
    img.addEventListener('error', () => {
      S.active = false;
      showOff();
      redraw();
    });
    img.addEventListener('load', syncOrientation);
    document.addEventListener('fullscreenchange', onFullscreenChange);
  },

  async show() {
    await poll();
    S.timer = setInterval(poll, 2000);
    S.orientTimer = setInterval(syncOrientation, 150);
  },

  hide() {
    clearInterval(S.timer);
    control.off();
    clearInterval(S.orientTimer);
    S.active = false;
    showOff();
  },

  refresh: reconnect,

  renderPane(c) {
    c.append(el('div', 'pane-note', 'View only. You start and stop sharing on the phone, and Android shows it is sharing.'));
  },

  commands() {
    const canRec = !!recMime();
    const groups = [
      {
        label: 'View',
        items: [
          { type: 'btn', label: 'Full screen', icon: 'zoomin', disabled: !S.active, run: goFullscreen },
          ...(S.quality ? [{ type: 'select', label: 'Quality', value: S.quality, options: QUALITIES, run: changeQuality }] : []),
        ],
      },
      {
        label: 'Capture',
        items: [
          { type: 'btn', label: 'Screenshot', icon: 'camera', disabled: !S.active, title: 'Save the current picture as a PNG', run: screenshot },
          S.rec
            ? { type: 'btn', label: 'Stop recording', icon: 'rec', selected: true, danger: true, run: stopRecording }
            : {
              type: 'btn', label: 'Record', icon: 'rec', disabled: !S.active || !canRec,
              title: canRec ? 'Record the screen as a WebM video' : 'This browser cannot record video',
              run: startRecording,
            },
        ],
      },
      {
        label: 'Control',
        items: [{ type: 'btn', label: 'Control', icon: 'screen', disabled: !S.active, selected: control.isOn(), title: 'Tap, swipe and type on the phone from this computer', run: () => control.toggle() }],
      },
      { label: 'Data', items: [{ type: 'btn', label: 'Reconnect', icon: 'refresh', run: reconnect }] },
    ];
    return groups;
  },

  statusInfo() {
    if (S.rec) return 'Recording the phone screen';
    return S.active ? 'Sharing the phone screen' : 'Screen mirror is off on the phone';
  },
};
