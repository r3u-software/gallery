// Phone: battery, storage, device info, Find my phone, and "Open on the phone".

import { getJSON, sendJSON, ApiError } from '../api.js';
import { toast, el, svgIcon, formatBytes } from '../ui.js';
import { shell } from '../shell.js';
import { askOpen } from '../openphone.js';

const $ = (id) => document.getElementById(id);

const S = { status: null, ringing: false, timer: 0, clock: 0, wall: '', wallAt: 0, features: {} };
const NS = 'http://www.w3.org/2000/svg';
const CONN = { wifi: 'Wi-Fi', hotspot: 'Hotspot', ethernet: 'Ethernet', mobile: 'Mobile data', none: 'Offline' };

async function load() {
  const [s, f] = await Promise.all([
    getJSON('/api/status').catch((e) => { if (!(e instanceof ApiError)) throw e; return null; }),
    getJSON('/api/find').catch(() => null),
  ]);
  if (s) {
    S.status = s;
    render(s);
    shell.setDevice(s.name, s.batteryPercent, s.charging);
    loadWallpaper();
  }
  if (f) setRinging(f.ringing);
}

// The wallpaper is a small JPEG; any failure (404, 204, 403, network) shows the generated gradient instead.
async function loadWallpaper() {
  if (Date.now() - S.wallAt < 60000) return;
  S.wallAt = Date.now();
  const img = $('phWall');
  let ok = false;
  try {
    const r = await fetch('/api/wallpaper', { credentials: 'same-origin' });
    if (r.status === 200 && (r.headers.get('Content-Type') || '').startsWith('image/')) {
      const url = URL.createObjectURL(await r.blob());
      if (S.wall) URL.revokeObjectURL(S.wall);
      S.wall = url;
      img.src = url;
      ok = true;
    }
  } catch { /* fall back */ }
  img.hidden = !ok;
  $('phHint').hidden = ok;
  $('phScreen').classList.toggle('nowall', !ok);
}

function ring(id, label, frac, low) {
  const w = el('div', `ring${low ? ' low' : ''}`);
  w.id = id;
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('viewBox', '0 0 100 100');
  svg.setAttribute('aria-hidden', 'true');
  for (const cls of ['ring-bg', 'ring-fg']) {
    const c = document.createElementNS(NS, 'circle');
    c.setAttribute('class', cls);
    c.setAttribute('cx', '50'); c.setAttribute('cy', '50'); c.setAttribute('r', '42');
    c.setAttribute('pathLength', '100');
    svg.append(c);
  }
  const mid = el('div', 'ring-mid');
  mid.append(el('strong', 'ring-val'), el('span', 'eyebrow', label));
  w.append(svg, mid);
  w.setRingValue = (f, text, isLow) => {
    const clamped = Math.min(1, Math.max(0, f));
    const fg = svg.querySelector('.ring-fg');
    fg.style.strokeDasharray = `${(clamped * 100).toFixed(1)} 100`;
    mid.querySelector('.ring-val').textContent = text;
    w.classList.toggle('low', !!isLow);
    w.setAttribute('role', 'img');
    w.setAttribute('aria-label', `${label} ${Math.round(clamped * 100)} percent`);
  };
  w.setRingValue(0, '', low);
  return w;
}

function uptime(sec) {
  if (!(sec >= 0)) return '';
  const d = Math.floor(sec / 86400), h = Math.floor((sec % 86400) / 3600), m = Math.floor((sec % 3600) / 60);
  if (d) return `${d}d ${h}h`;
  if (h) return `${h}h ${m}m`;
  if (m) return `${m}m`;
  return `${Math.floor(sec)}s`;
}

function tile(k, v) {
  const t = el('div', 'ph-tile');
  t.append(el('span', 'eyebrow', k), el('strong', null, v));
  return t;
}

function sysIcons(s) {
  const box = $('phSys');
  box.replaceChildren();
  const conn = s.connection || '';
  if (conn === 'wifi' || conn === 'hotspot') {
    const w = document.createElementNS(NS, 'svg');
    w.setAttribute('viewBox', '0 0 24 24'); w.setAttribute('class', 'ph-ico');
    const p = document.createElementNS(NS, 'path');
    p.setAttribute('d', 'M2 8.8a15 15 0 0 1 20 0M5.5 12.5a10 10 0 0 1 13 0M9 16.2a5 5 0 0 1 6 0');
    p.setAttribute('fill', 'none'); p.setAttribute('stroke', 'currentColor'); p.setAttribute('stroke-width', '2.2'); p.setAttribute('stroke-linecap', 'round');
    const dot = document.createElementNS(NS, 'circle');
    dot.setAttribute('cx', '12'); dot.setAttribute('cy', '20'); dot.setAttribute('r', '1.6'); dot.setAttribute('fill', 'currentColor');
    w.append(p, dot);
    box.append(w);
  } else if (conn === 'mobile') {
    const bars = el('span', 'ph-bars');
    for (let i = 1; i <= 4; i++) bars.append(el('i'));
    box.append(bars);
  }
  const bat = el('span', `ph-bat${s.batteryPercent < 20 ? ' low' : ''}${s.charging ? ' chg' : ''}`);
  const fill = el('i');
  fill.style.width = `${Math.min(100, Math.max(0, s.batteryPercent))}%`;
  bat.append(fill);
  box.append(bat, el('span', 'ph-pct', `${s.batteryPercent}%`));
}

function tickClock() {
  const now = new Date();
  const hm = now.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }).replace(/\s?[AP]M$/i, '');
  $('phClock').textContent = hm;
  $('phTimeSm').textContent = hm;
  $('phDate').textContent = now.toLocaleDateString([], { weekday: 'long', month: 'long', day: 'numeric' });
}

function render(s) {
  $('deviceName').textContent = s.name;
  $('deviceModel').textContent = `${s.model} · Android ${s.androidVersion}`;
  const grid = $('statusGrid');
  if (!grid.firstChild) {
    // Built once so the rings animate from their old value instead of restarting every refresh.
    const battery = el('div', 'meter-card ring-card');
    battery.id = 'card-battery';
    battery.append(ring('ringBattery', 'Battery'), el('span', 'muted', ''));
    const storage = el('div', 'meter-card ring-card');
    storage.id = 'card-storage';
    storage.append(ring('ringStorage', 'Storage'), el('span', 'muted', ''));
    grid.append(battery, storage);
  }
  const bat = $('ringBattery');
  bat.setRingValue(s.batteryPercent / 100, `${s.batteryPercent}%`, s.batteryPercent < 20);
  $('card-battery').lastChild.textContent = s.charging ? 'Charging' : 'On battery';
  const used = s.storageTotalBytes - s.storageFreeBytes;
  const frac = s.storageTotalBytes ? used / s.storageTotalBytes : 0;
  $('ringStorage').setRingValue(frac, `${Math.round(frac * 100)}%`, frac > 0.92);
  $('card-storage').lastChild.textContent = `${formatBytes(s.storageFreeBytes)} free of ${formatBytes(s.storageTotalBytes)}`;

  const tiles = $('phTiles');
  tiles.replaceChildren(
    tile('Connection', CONN[s.connection] || 'Connected'),
    tile('Server running', s.uptimeSeconds != null ? uptime(s.uptimeSeconds) || '—' : '—'),
    tile('Android', s.androidVersion),
    tile('Model', s.model),
  );
  sysIcons(s);
  tickClock();
}

function setRinging(on) {
  S.ringing = on;
  const b = $('findBtn');
  b.textContent = on ? 'Stop ringing' : 'Ring phone';
  b.classList.toggle('danger', on);
  if (shell.active === app) shell.refreshRibbon();
}

async function toggleRing() {
  try {
    const r = await sendJSON(S.ringing ? '/api/find/stop' : '/api/find/ring', {});
    setRinging(!!r.ringing);
  } catch (err) {
    if (err instanceof ApiError && ![401, 423].includes(err.status)) toast(err.status === 403 ? 'Find my phone is off in the phone app' : "Couldn't ring the phone", { kind: 'error' });
  }
}

const jump = (id) => { $(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' }); shell.togglePane(false); };

export const app = {
  id: 'phone',
  label: 'Phone',
  icon: 'phone',
  feature: 'status',
  bottom: true,
  paneTitle: 'Phone',
  searchPlaceholder: 'Search',

  mount() {
    $('findBtn').addEventListener('click', toggleRing);
    for (const b of document.querySelectorAll('[data-open]')) b.addEventListener('click', () => askOpen(b.dataset.open));
  },

  async show() {
    S.wallAt = 0;
    await load();
    S.timer = setInterval(load, 10000);
    S.clock = setInterval(tickClock, 15000);
  },

  hide() { clearInterval(S.timer); clearInterval(S.clock); },

  refresh() { S.wallAt = 0; return load(); },

  renderPane(c) {
    const item = (label, icon, target) => {
      const b = el('button', 'pitem');
      b.type = 'button';
      const t = el('span', 'athumb soft');
      t.append(svgIcon(icon));
      b.append(t, el('span', 'pname', label));
      b.addEventListener('click', () => jump(target));
      return b;
    };
    c.append(item('Summary', 'phone', 'view-phone'), item('Battery', 'refresh', 'card-battery'), item('Storage', 'folder', 'card-storage'), item('Find my phone', 'volume', 'findCard'), item('Open on phone', 'link', 'openCard'));
    c.append(el('div', 'psec', 'Connection'));
    c.append(el('div', 'pane-note', 'Connected over your Wi-Fi. This page talks directly to the phone.'));
  },

  commands() {
    return [
      {
        label: 'Phone',
        items: [{ type: 'btn', label: S.ringing ? 'Stop ringing' : 'Ring phone', icon: 'volume', danger: S.ringing, run: toggleRing }],
      },
      {
        label: 'Open on phone',
        items: [
          { type: 'btn', label: 'Open link', icon: 'link', run: () => askOpen('link') },
          { type: 'btn', label: 'Dial number', icon: 'call', run: () => askOpen('dial') },
          { type: 'btn', label: 'Show on map', icon: 'map', run: () => askOpen('map') },
        ],
      },
      { label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: () => { S.wallAt = 0; return load(); } }] },
    ];
  },

  statusInfo() {
    return S.status ? `${S.status.model}, Android ${S.status.androidVersion}` : '';
  },
};
