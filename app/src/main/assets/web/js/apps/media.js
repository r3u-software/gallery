// Media: music and videos that play straight from the phone (HTTP Range streaming, nothing is copied).
// Music plays through one audio element and a player bar that lives outside the views, so it keeps going while
// you use other tabs. Videos open in a larger overlay, like the photo viewer.

import { getJSON, ApiError } from '../api.js';
import { el, svgIcon, emptyState, toast, plural } from '../ui.js';
import { shell } from '../shell.js';

const $ = (id) => document.getElementById(id);

const S = {
  sub: 'music',
  music: [], videos: [],
  loaded: { music: false, videos: false },
  problem: { music: null, videos: null }, // null | 'no_permission' | 'error'
  query: '',
};

const streamUrl = (kind, id) => `/api/media/${kind}/${id}/stream`;
const thumbUrl = (id) => `/api/media/videos/${id}/thumb`;

export function fmtTime(sec) {
  if (!Number.isFinite(sec) || sec < 0) return '0:00';
  const s = Math.floor(sec);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = String(s % 60).padStart(2, '0');
  return h ? `${h}:${String(m).padStart(2, '0')}:${r}` : `${m}:${r}`;
}

const matches = (item, q) => !q || [item.title, item.artist, item.album, item.name].some((t) => (t || '').toLowerCase().includes(q));
const visible = (kind) => S[kind].filter((i) => matches(i, S.query.toLowerCase()));

// ---------------------------------------------------------------- loading

async function load(kind) {
  try {
    const data = await getJSON(`/api/media/${kind}`);
    S[kind] = data.items;
    S.problem[kind] = null;
  } catch (err) {
    S.problem[kind] = err instanceof ApiError && err.body?.error === 'no_permission' ? 'no_permission' : 'error';
    if (!(err instanceof ApiError)) throw err;
  }
  S.loaded[kind] = true;
  if (shell.active === app) {
    shell.refreshPane();
    render();
    shell.refreshRibbon();
    shell.setInfo(app.statusInfo());
  }
}

// ---------------------------------------------------------------- music player

const audio = new Audio();
audio.preload = 'metadata';
const P = { queue: [], index: -1, seeking: false };

const current = () => P.queue[P.index] || null;

function setPlayIcon() {
  const b = $('mpPlay');
  const playing = !audio.paused && !audio.ended;
  b.replaceChildren(svgIcon(playing ? 'pause' : 'play'));
  b.setAttribute('aria-label', playing ? 'Pause' : 'Play');
  document.body.classList.toggle('is-playing', playing);
  if ('mediaSession' in navigator) navigator.mediaSession.playbackState = playing ? 'playing' : 'paused';
  if (shell.active === app) shell.refreshRibbon();
}

function markRows() {
  const id = current()?.id;
  for (const r of document.querySelectorAll('#mediaBody .mrow')) {
    const on = String(id) === r.dataset.id;
    r.classList.toggle('on', on);
    r.setAttribute('aria-current', on ? 'true' : 'false');
  }
}

function showBar() {
  const t = current();
  $('mplayer').hidden = !t;
  document.body.classList.toggle('has-player', !!t);
  if (!t) return;
  $('mpTitle').textContent = t.title;
  $('mpArtist').textContent = [t.artist, t.album].filter(Boolean).join(' · ');
  $('mpNext').disabled = P.queue.length < 2;
  $('mpDur').textContent = fmtTime(t.durationMs / 1000);
  if ('mediaSession' in navigator && window.MediaMetadata) {
    navigator.mediaSession.metadata = new MediaMetadata({ title: t.title, artist: t.artist, album: t.album });
  }
  markRows();
}

export function playQueue(list, index) {
  P.queue = list.slice();
  P.index = index;
  startCurrent();
}

function startCurrent() {
  const t = current();
  if (!t) return;
  closeVideo();
  audio.src = streamUrl('music', t.id);
  $('mpSeek').value = '0';
  $('mpCur').textContent = '0:00';
  showBar();
  const p = audio.play();
  if (p) p.catch((err) => { if (err.name !== 'AbortError') toast("Couldn't play this file in your browser", { kind: 'error' }); });
}

function step(delta) {
  if (!P.queue.length) return;
  const next = P.index + delta;
  if (next < 0 || next >= P.queue.length) return;
  P.index = next;
  startCurrent();
}

function togglePlay() {
  if (!current()) return;
  if (audio.paused) audio.play().catch(() => {});
  else audio.pause();
}

function stopPlayer() {
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  P.queue = [];
  P.index = -1;
  showBar();
  markRows();
  setPlayIcon();
}

function updateTime() {
  const dur = Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : (current()?.durationMs || 0) / 1000;
  $('mpDur').textContent = fmtTime(dur);
  if (P.seeking) return;
  $('mpCur').textContent = fmtTime(audio.currentTime);
  $('mpSeek').value = dur ? String(Math.round((audio.currentTime / dur) * 1000)) : '0';
}

function updateVolume() {
  const v = Number($('mpVol').value) / 100;
  audio.volume = v;
  audio.muted = false;
  $('mpMute').replaceChildren(svgIcon(v === 0 ? 'mute' : 'volume'));
  try { localStorage.setItem('atd.media.volume', String(v)); } catch { /* private mode */ }
}

function initPlayer() {
  try {
    const v = parseFloat(localStorage.getItem('atd.media.volume'));
    if (v >= 0 && v <= 1) $('mpVol').value = String(Math.round(v * 100));
  } catch { /* ignore */ }
  updateVolume();
  setPlayIcon();

  audio.addEventListener('timeupdate', updateTime);
  audio.addEventListener('durationchange', updateTime);
  audio.addEventListener('play', setPlayIcon);
  audio.addEventListener('pause', setPlayIcon);
  audio.addEventListener('ended', () => {
    if (P.index < P.queue.length - 1) step(1);
    else setPlayIcon();
  });
  audio.addEventListener('error', () => {
    if (audio.getAttribute('src')) toast("Couldn't play this file in your browser", { kind: 'error' });
    setPlayIcon();
  });

  $('mpPlay').addEventListener('click', togglePlay);
  $('mpNext').addEventListener('click', () => step(1));
  $('mpPrev').addEventListener('click', () => {
    if (audio.currentTime > 3 || P.index === 0) audio.currentTime = 0; // like most players: restart first
    else step(-1);
  });
  $('mpClose').addEventListener('click', stopPlayer);
  $('mpVol').addEventListener('input', updateVolume);
  $('mpMute').addEventListener('click', () => {
    audio.muted = !audio.muted;
    $('mpMute').replaceChildren(svgIcon(audio.muted || audio.volume === 0 ? 'mute' : 'volume'));
  });
  const seek = $('mpSeek');
  seek.addEventListener('input', () => {
    P.seeking = true;
    const dur = audio.duration || (current()?.durationMs || 0) / 1000;
    $('mpCur').textContent = fmtTime((Number(seek.value) / 1000) * dur);
  });
  seek.addEventListener('change', () => {
    const dur = audio.duration || (current()?.durationMs || 0) / 1000;
    if (dur) audio.currentTime = (Number(seek.value) / 1000) * dur;
    P.seeking = false;
  });

  if ('mediaSession' in navigator) {
    const ms = navigator.mediaSession;
    ms.setActionHandler('play', () => audio.play().catch(() => {}));
    ms.setActionHandler('pause', () => audio.pause());
    ms.setActionHandler('previoustrack', () => step(-1));
    ms.setActionHandler('nexttrack', () => step(1));
  }
}

// ---------------------------------------------------------------- video overlay

const V = { list: [], index: -1, opener: null };

function openVideo(list, index) {
  V.list = list.slice();
  V.index = index;
  V.opener = document.activeElement;
  audio.pause(); // one thing at a time
  $('mviewer').hidden = false;
  document.body.classList.add('no-scroll');
  loadVideo();
  $('mvClose').focus();
}

function loadVideo() {
  const v = V.list[V.index];
  const video = $('mvVideo');
  $('mvName').textContent = v.title;
  $('mvPos').textContent = `${V.index + 1} of ${V.list.length} · ${fmtTime(v.durationMs / 1000)}`;
  $('mvPrev').disabled = V.index <= 0;
  $('mvNext').disabled = V.index >= V.list.length - 1;
  $('mvError').hidden = true;
  video.src = streamUrl('videos', v.id);
  video.play().catch(() => { /* autoplay blocked or format error: the controls are there */ });
}

function stepVideo(delta) {
  const next = V.index + delta;
  if (next < 0 || next >= V.list.length) return;
  V.index = next;
  loadVideo();
}

function closeVideo() {
  const viewer = $('mviewer');
  if (viewer.hidden) return;
  const video = $('mvVideo');
  video.pause();
  video.removeAttribute('src');
  video.load();
  viewer.hidden = true;
  document.body.classList.remove('no-scroll');
  V.opener?.focus?.();
  V.opener = null;
}

function initViewer() {
  $('mvClose').addEventListener('click', closeVideo);
  $('mvPrev').addEventListener('click', () => stepVideo(-1));
  $('mvNext').addEventListener('click', () => stepVideo(1));
  $('mvVideo').addEventListener('error', () => {
    const e = $('mvError');
    e.textContent = "This browser can't play this video format. MP4 (H.264) and WebM play in most browsers; MKV and 3GP often don't.";
    e.hidden = false;
  });
  $('mvVideo').addEventListener('ended', () => { if (V.index < V.list.length - 1) stepVideo(1); });
  document.addEventListener('keydown', (e) => {
    if ($('mviewer').hidden) return;
    if (e.key === 'Escape') { e.preventDefault(); closeVideo(); return; }
    if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') && e.target !== $('mvVideo')) {
      e.preventDefault();
      stepVideo(e.key === 'ArrowLeft' ? -1 : 1);
    }
    // keep a focus loop inside the overlay
    if (e.key === 'Tab') {
      const f = [...$('mviewer').querySelectorAll('button:not([disabled]), video')];
      if (!f.length) return;
      const first = f[0], last = f[f.length - 1];
      if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
    }
  });
}

// ---------------------------------------------------------------- rendering

function problemBox(kind) {
  if (S.problem[kind] === 'no_permission') {
    return emptyState(
      kind === 'music' ? 'Music access is off' : 'Video access is off',
      'On the phone, open ATD Link, then Features, and tap Grant permission next to Media.',
    );
  }
  return emptyState("Couldn't load the list", 'Check that the phone is awake and on the same Wi-Fi, then press Refresh.');
}

function renderMusic(box) {
  const list = visible('music');
  if (!list.length) {
    box.append(S.query ? emptyState('No match', 'No track matches your search.') : emptyState('No music found', 'Music files (mp3, m4a, wav, flac, ogg) on the phone appear here.'));
    return;
  }
  const wrap = el('div', 'mlist');
  wrap.setAttribute('role', 'list');
  list.forEach((t, i) => {
    const row = el('button', 'mrow');
    row.type = 'button';
    row.dataset.id = String(t.id);
    row.setAttribute('role', 'listitem');
    row.title = `Play ${t.title}`;
    const icon = el('span', 'mi');
    icon.append(svgIcon('music'));
    const title = el('span', 'mt', t.title);
    const sub = el('span', 'ma', [t.artist, t.album].filter(Boolean).join(' · '));
    const dur = el('span', 'md', fmtTime(t.durationMs / 1000));
    row.append(icon, title, sub, dur);
    row.addEventListener('click', () => playQueue(list, i));
    wrap.append(row);
  });
  box.append(wrap);
  markRows();
}

function renderVideos(box) {
  const list = visible('videos');
  if (!list.length) {
    box.append(S.query ? emptyState('No match', 'No video matches your search.') : emptyState('No videos found', 'Videos (mp4, mkv, webm, 3gp) on the phone appear here.'));
    return;
  }
  const grid = el('div', 'vgrid');
  list.forEach((v, i) => {
    const card = el('button', 'vcard');
    card.type = 'button';
    card.title = v.title;
    const thumb = el('div', 'vthumb');
    const img = el('img');
    img.alt = '';
    img.loading = 'lazy';
    img.decoding = 'async';
    img.src = thumbUrl(v.id);
    img.addEventListener('error', () => img.remove());
    const play = el('span', 'vplay');
    play.append(svgIcon('play'));
    thumb.append(img, play, el('span', 'vdur', fmtTime(v.durationMs / 1000)));
    card.append(thumb, el('div', 'vname', v.title));
    card.addEventListener('click', () => openVideo(list, i));
    grid.append(card);
  });
  box.append(grid);
}

function render() {
  const kind = S.sub;
  $('mediaTitle').textContent = kind === 'music' ? 'Music' : 'Videos';
  $('mediaSub').textContent = S.problem[kind] || !S.loaded[kind] ? '' : plural(S[kind].length, kind === 'music' ? 'track' : 'video', kind === 'music' ? 'tracks' : 'videos');
  const box = $('mediaBody');
  box.replaceChildren();
  if (!S.loaded[kind]) { box.append(el('p', 'muted', 'Loading…')); return; }
  if (S.problem[kind]) { box.append(problemBox(kind)); return; }
  if (kind === 'music') renderMusic(box); else renderVideos(box);
}

function switchSub(kind) {
  S.sub = kind;
  S.query = '';
  $('search').value = '';
  if (!S.loaded[kind]) load(kind);
  render();
  shell.refreshPane();
  shell.refreshRibbon();
  shell.setInfo(app.statusInfo());
}

// ---------------------------------------------------------------- app

export const app = {
  id: 'media',
  label: 'Media',
  icon: 'music',
  feature: 'media',
  paneTitle: 'Media',
  searchPlaceholder: 'Search media',

  mount() {
    initPlayer();
    initViewer();
  },

  async show() {
    render();
    if (!S.loaded[S.sub]) await load(S.sub);
  },

  refresh() {
    S.loaded[S.sub] = false;
    return load(S.sub);
  },

  search(q) {
    S.query = q;
    render();
  },

  renderPane(c) {
    const item = (kind, label, icon) => {
      const b = el('button', `pitem${S.sub === kind ? ' on' : ''}`);
      b.type = 'button';
      const t = el('span', 'athumb soft');
      t.append(svgIcon(icon));
      b.append(t, el('span', 'pname', label));
      if (S.loaded[kind] && !S.problem[kind]) b.append(el('span', 'pcount', String(S[kind].length)));
      b.addEventListener('click', () => switchSub(kind));
      return b;
    };
    c.append(item('music', 'Music', 'music'), item('videos', 'Videos', 'film'));
    c.append(el('div', 'pane-note', 'Plays straight from the phone over your Wi-Fi. Nothing is copied.'));
  },

  commands() {
    const items = [
      { type: 'btn', label: 'Music', icon: 'music', selected: S.sub === 'music', run: () => switchSub('music') },
      { type: 'btn', label: 'Videos', icon: 'film', selected: S.sub === 'videos', run: () => switchSub('videos') },
    ];
    const groups = [{ label: 'Media', items }];
    if (current()) {
      groups.push({
        label: 'Player',
        items: [{ type: 'btn', label: audio.paused ? 'Play' : 'Pause', icon: audio.paused ? 'play' : 'pause', run: () => { togglePlay(); shell.refreshRibbon(); } }],
      });
    }
    groups.push({ label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: () => app.refresh() }] });
    return groups;
  },

  statusInfo() {
    if (!S.loaded[S.sub] || S.problem[S.sub]) return '';
    return S.sub === 'music' ? plural(S.music.length, 'track', 'tracks') : plural(S.videos.length, 'video', 'videos');
  },
};
