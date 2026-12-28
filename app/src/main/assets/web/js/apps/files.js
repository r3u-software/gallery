// Files: browse the phone's folders (upload, download, new folder, rename, move, delete to Trash),
// plus the files shared through the app ("Sent from computer") and the clipboard.

import { getJSON, sendJSON, ApiError } from '../api.js';
import { toast, plural, el, svgIcon, timeAgo, formatBytes, emptyState, copyText, fmtCount } from '../ui.js';
import { shell } from '../shell.js';

const $ = (id) => document.getElementById(id);

const PLACES = [
  { path: '', label: 'Internal storage', icon: 'phone' },
  { path: 'Download', label: 'Download', icon: 'download' },
  { path: 'DCIM', label: 'DCIM', icon: 'image' },
  { path: 'Pictures', label: 'Pictures', icon: 'image' },
  { path: 'Documents', label: 'Documents', icon: 'file' },
  { path: 'Movies', label: 'Movies', icon: 'screen' },
];
const IMAGE = /^image\/(jpeg|png|gif|webp|bmp|avif)$/;
const TEXT_PREVIEW_BYTES = 4096;
const MAX_IMAGE_PREVIEW = 25 * 1024 * 1024;
const MAX_ZIP_FILES = 60;

const S = {
  mode: 'browse', // browse | trash | shared | clip
  path: '',
  entries: [],
  truncated: false,
  trash: [],
  files: [],
  clip: null,
  view: [], // what is on screen, in order
  sel: new Set(), // names in a folder, ids in the trash
  anchor: -1,
  cursor: -1,
  query: '',
  sort: { key: 'name', dir: 1 },
  access: null, // null = not known yet
  loadError: '',
  rootNames: null,
  status: null,
  busy: false,
  uploading: false,
  loadToken: 0,
  previewToken: 0,
  sig: '',
  timer: 0,
  statusTimer: 0,
  mounted: false,
};

// ---------------------------------------------------------------- small helpers

const hasBrowse = () => shell.features.browse === true;
const hasShared = () => shell.features.files !== false;
const inFm = () => S.mode === 'browse' || S.mode === 'trash';
const join = (dir, name) => (dir ? `${dir}/${name}` : name);
const parentOf = (p) => (p.includes('/') ? p.slice(0, p.lastIndexOf('/')) : '');
const query = (params) => new URLSearchParams(params).toString();
const quiet = (err) => err instanceof ApiError && (err.status === 401 || err.status === 423);
const message = (err, fallback) => (err instanceof ApiError && err.body?.message) || fallback;
const keyOf = (it) => (S.mode === 'trash' ? it.id : it.name);
const typing = (t) => !!t && (/^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName) || t.isContentEditable);
const dialogOpen = () => !!document.querySelector('dialog[open]');
const itemsOf = () => (S.mode === 'trash' ? S.trash : S.entries);
const selectedItems = () => itemsOf().filter((it) => S.sel.has(keyOf(it)));
const pathOf = (it) => join(S.path, it.name);
const dlUrl = (path, inline) => `/api/browse/download?${query(inline ? { path, inline: '1' } : { path })}`;

function iconFor(it) {
  if (it.dir) return { name: 'folder', cls: 'dir' };
  if (IMAGE.test(it.mime || '')) return { name: 'image', cls: 'img' };
  if ((it.mime || '').startsWith('video/')) return { name: 'screen', cls: '' };
  return { name: 'file', cls: '' };
}

function typeLabel(it) {
  if (it.dir) return 'Folder';
  const ext = it.name.includes('.') ? it.name.split('.').pop() : '';
  return ext && ext.length <= 6 ? `${ext.toUpperCase()} file` : 'File';
}

const dateText = (ms) => (ms ? new Date(ms).toLocaleString(undefined, { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' }) : '');
const shortDate = (ms) => (ms ? new Date(ms).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : '');
const placeLabel = (path) => (path ? path : 'Internal storage');

// ---------------------------------------------------------------- loading

async function loadFolder(path = S.path) {
  const token = ++S.loadToken;
  try {
    const res = await getJSON(`/api/browse/list?${query({ path })}`);
    if (token !== S.loadToken) return;
    S.access = true;
    S.loadError = '';
    S.path = res.path;
    S.truncated = !!res.truncated;
    if (!res.path) S.rootNames = new Set(res.entries.filter((e) => e.dir).map((e) => e.name));
    const sig = JSON.stringify([res.path, res.entries]);
    const same = sig === S.sig;
    S.sig = sig;
    S.entries = res.entries;
    const names = new Set(res.entries.map((e) => e.name));
    for (const k of [...S.sel]) if (!names.has(k)) S.sel.delete(k);
    if (same && S.view.length) return;
  } catch (err) {
    if (token !== S.loadToken || quiet(err)) return;
    S.entries = [];
    S.sig = '';
    if (err instanceof ApiError && err.status === 403 && err.body?.error === 'no_access') {
      S.access = false;
    } else if (err instanceof ApiError && err.status === 404 && path) {
      toast('That folder no longer exists', { kind: 'error' });
      S.sel.clear();
      return loadFolder(parentOf(path));
    } else if (err instanceof ApiError) {
      S.loadError = message(err, "Couldn't open that folder.");
    } else {
      return; // network trouble is reported by the shell
    }
  }
  if (S.mode === 'browse') renderFm();
  shell.refreshPane();
}

async function loadTrash() {
  const token = ++S.loadToken;
  try {
    const res = await getJSON('/api/browse/trash');
    if (token !== S.loadToken) return;
    S.access = true;
    S.loadError = '';
    S.trash = res.items;
    const ids = new Set(res.items.map((t) => t.id));
    for (const k of [...S.sel]) if (!ids.has(k)) S.sel.delete(k);
  } catch (err) {
    if (token !== S.loadToken || quiet(err)) return;
    if (err instanceof ApiError && err.status === 403 && err.body?.error === 'no_access') S.access = false;
    else if (err instanceof ApiError) S.loadError = message(err, "Couldn't open the trash.");
    else return;
  }
  if (S.mode === 'trash') renderFm();
  shell.refreshPane();
}

async function loadShared() {
  if (!hasShared()) return;
  try {
    const [list, clip] = await Promise.all([getJSON('/api/files'), getJSON('/api/clipboard')]);
    S.files = list.items;
    S.clip = clip;
    renderFiles();
    renderClip();
    if (shell.active === app) {
      shell.refreshPane();
      shell.setInfo(app.statusInfo());
    }
  } catch (err) {
    if (!(err instanceof ApiError)) return;
  }
}

/** Counts for the list pane, without disturbing what is on screen. */
async function loadCounts() {
  if (hasBrowse() && S.mode !== 'trash' && S.access !== false) {
    try { S.trash = (await getJSON('/api/browse/trash')).items; } catch { /* the pane just shows no count */ }
  }
}

async function loadStatus() {
  if (shell.features.status === false) return;
  try {
    S.status = await getJSON('/api/status');
    renderFoot();
  } catch { /* the storage bar stays hidden */ }
}

async function reload() {
  if (S.mode === 'browse') await loadFolder();
  else if (S.mode === 'trash') await loadTrash();
  else await loadShared();
  loadCounts().then(() => shell.refreshPane());
  if (inFm()) loadStatus();
}

// ---------------------------------------------------------------- navigation

function setMode(mode) {
  S.mode = mode;
  S.sel.clear();
  S.anchor = -1;
  S.cursor = -1;
  S.query = '';
  S.sig = '';
  S.loadError = '';
  $('search').value = '';
  $('search').placeholder = inFm() ? (mode === 'trash' ? 'Search the trash' : 'Search this folder') : 'Search file names';
  $('filesBox').hidden = mode !== 'shared';
  $('clipBox').hidden = mode !== 'clip';
  $('fm').hidden = !inFm();
  $('filesHead').hidden = inFm();
  $('filesTitle').textContent = mode === 'clip' ? 'Clipboard' : 'Sent from computer';
  if (inFm()) renderFm();
  else shell.setInfo(app.statusInfo());
  shell.refreshPane();
  shell.refreshRibbon();
}

async function openPlace(path) {
  setMode('browse');
  await loadFolder(path);
  $('fmList').focus({ preventScroll: true });
}

async function openFolder(path) {
  S.sel.clear();
  S.anchor = -1;
  S.cursor = -1;
  S.query = '';
  S.sig = '';
  $('search').value = '';
  await loadFolder(path);
  $('contentArea').scrollTop = 0;
}

// ---------------------------------------------------------------- drawing the file manager

function visible() {
  const q = S.query.toLowerCase();
  let list = itemsOf();
  if (q) list = list.filter((it) => it.name.toLowerCase().includes(q));
  const { key, dir } = S.sort;
  const cmp = (a, b) => {
    if (S.mode === 'trash') {
      if (key === 'size') return (a.size - b.size) * dir;
      if (key === 'modified') return (a.deleted - b.deleted) * dir;
      return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' }) * dir;
    }
    if (a.dir !== b.dir) return a.dir ? -1 : 1; // folders always first
    if (key === 'size') return (a.size - b.size) * dir || a.name.localeCompare(b.name);
    if (key === 'modified') return (a.modified - b.modified) * dir || a.name.localeCompare(b.name);
    return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' }) * dir;
  };
  return [...list].sort(cmp);
}

function renderFm() {
  if (!inFm()) return;
  renderCrumbs();
  renderHead();
  renderRows();
  renderTools();
  renderPreview();
  renderFoot();
  syncChrome();
}

function syncChrome() {
  if (shell.active !== app) return;
  shell.refreshRibbon();
  shell.setInfo(app.statusInfo());
}

function renderCrumbs() {
  const nav = $('fmCrumbs');
  nav.replaceChildren();
  const trail = S.mode === 'trash'
    ? [{ label: 'Trash', path: null }]
    : [{ label: 'Internal storage', path: '' }, ...(S.path ? S.path.split('/') : []).map((p, i, all) => ({ label: p, path: all.slice(0, i + 1).join('/') }))];
  trail.forEach((c, i) => {
    if (i) { const sep = el('span', 'crumb-sep'); sep.append(svgIcon('chevr')); nav.append(sep); }
    const b = el('button', 'crumb', c.label);
    b.type = 'button';
    b.title = c.label;
    if (i === trail.length - 1) b.setAttribute('aria-current', 'page');
    else b.addEventListener('click', () => openFolder(c.path));
    nav.append(b);
  });
  const up = $('fmUp');
  up.hidden = S.mode === 'trash';
  up.disabled = !S.path;
}

function renderHead() {
  const head = $('fmHead');
  head.replaceChildren();
  const cols = S.mode === 'trash'
    ? [['name', 'Name'], ['size', 'Size'], ['modified', 'Deleted']]
    : [['name', 'Name'], ['size', 'Size'], ['modified', 'Modified']];
  for (const [key, label] of cols) {
    const b = el('button', `${key === 'size' ? 'num' : ''}${S.sort.key === key ? ' sorted' : ''}`.trim());
    b.type = 'button';
    b.append(document.createTextNode(label));
    if (S.sort.key === key) {
      const arrow = svgIcon('up');
      if (S.sort.dir < 0) arrow.style.transform = 'rotate(180deg)';
      b.append(arrow);
    }
    b.setAttribute('aria-label', `Sort by ${label.toLowerCase()}`);
    b.addEventListener('click', () => {
      S.sort = { key, dir: S.sort.key === key ? -S.sort.dir : 1 };
      renderHead();
      renderRows();
    });
    head.append(b);
  }
}

function accessHelp() {
  const box = emptyState(
    'Allow access to all files',
    'Android only lets ATD Link see the phone’s folders after you allow “All files access”. On the phone, open ATD Link, tap Features, and press Open settings under Browse phone files.',
  );
  const again = el('button', 'btn', 'Check again');
  again.type = 'button';
  again.addEventListener('click', reload);
  box.append(again);
  return box;
}

function renderRows() {
  const box = $('fmRows');
  box.replaceChildren();
  S.view = [];
  $('fmHead').hidden = false;
  if (S.access === false) {
    $('fmHead').hidden = true;
    box.append(accessHelp());
    return;
  }
  if (S.loadError) {
    $('fmHead').hidden = true;
    box.append(emptyState('Something went wrong', S.loadError));
    return;
  }
  S.view = visible();
  if (!S.view.length) {
    $('fmHead').hidden = true;
    if (S.query) box.append(emptyState('No matches', 'No name in this place matches your search.'));
    else if (S.mode === 'trash') box.append(emptyState('Trash is empty', 'Things you delete from the phone wait here until you delete them for good or restore them.'));
    else box.append(emptyState('This folder is empty', 'Drop files here, or press Upload, to put some on the phone.'));
    return;
  }
  S.view.forEach((it, i) => {
    const key = keyOf(it);
    const row = el('div', `fm-row${S.sel.has(key) ? ' sel' : ''}${i === S.cursor ? ' cur' : ''}`);
    row.setAttribute('role', 'option');
    row.setAttribute('aria-selected', String(S.sel.has(key)));
    row.dataset.i = String(i);
    row.style.setProperty('--i', String(i));
    const name = el('div', 'fm-name');
    const ic = iconFor(it);
    const badge = el('span', `fm-ico ${ic.cls}`.trim());
    badge.append(svgIcon(ic.name));
    const label = el('span', null, it.name);
    label.title = S.mode === 'trash' ? `${it.name}\nFrom ${placeLabel(it.from)}` : it.name;
    name.append(badge, label);
    const size = el('div', 'fm-cell num', it.dir && S.mode !== 'trash' ? '—' : it.dir ? 'Folder' : formatBytes(it.size));
    const when = S.mode === 'trash' ? it.deleted : it.modified;
    const last = el('div', 'fm-cell', S.mode === 'trash' ? `${timeAgo(when)} · ${placeLabel(it.from)}` : shortDate(when));
    last.title = dateText(when);
    row.append(name, size, last);
    box.append(row);
  });
  if (S.truncated) box.append(el('div', 'fm-pick-empty', 'Only the first 5,000 items are shown. Use search or open a sub-folder.'));
}

function updateSelectionUI() {
  const rows = $('fmRows').children;
  for (const row of rows) {
    if (!row.classList.contains('fm-row')) continue;
    const i = Number(row.dataset.i);
    const on = S.view[i] && S.sel.has(keyOf(S.view[i]));
    row.classList.toggle('sel', !!on);
    row.classList.toggle('cur', i === S.cursor);
    row.setAttribute('aria-selected', String(!!on));
  }
  renderTools();
  renderPreview();
  syncChrome();
}

// ---------------------------------------------------------------- toolbar

function toolItems() {
  const sel = selectedItems();
  const n = sel.length;
  if (S.mode === 'trash') {
    return [
      { label: 'Restore', icon: 'undo', disabled: n === 0, title: 'Put the selected items back where they were', run: doRestore },
      { label: 'Delete forever', icon: 'trash', danger: true, disabled: n === 0, title: 'Delete the selected items for good', run: doPurge },
      { label: 'Empty trash', icon: 'x', danger: true, disabled: S.trash.length === 0, title: 'Delete everything in the trash for good', run: doEmpty },
    ];
  }
  const onlyFiles = n > 0 && sel.every((it) => !it.dir);
  return [
    { label: 'Upload', icon: 'upload', title: 'Put files from this computer into this folder', run: () => $('fmFileInput').click() },
    { label: 'Download', icon: 'download', disabled: !onlyFiles, title: n && !onlyFiles ? 'Folders can’t be downloaded yet. Select files.' : 'Download the selected files', run: doDownload },
    { label: 'New folder', icon: 'folderplus', title: 'Create a folder here', run: doNewFolder },
    { label: 'Rename', icon: 'edit', disabled: n !== 1, title: 'Rename (F2)', run: doRename },
    { label: 'Move', icon: 'move', disabled: n === 0, title: 'Move the selected items to another folder', run: doMove },
    { label: 'Delete', icon: 'trash', danger: true, disabled: n === 0, title: 'Move the selected items to Trash (Delete)', run: doDelete },
  ];
}

function renderTools() {
  const box = $('fmTools');
  box.replaceChildren();
  for (const t of toolItems()) {
    const b = el('button', `btn ghost fm-tool${t.danger ? ' danger-text' : ''}`);
    b.type = 'button';
    b.disabled = !!t.disabled || S.access === false;
    b.title = t.title || t.label;
    b.setAttribute('aria-label', t.label);
    b.append(svgIcon(t.icon), el('span', null, t.label));
    b.addEventListener('click', () => t.run());
    box.append(b);
  }
}

// ---------------------------------------------------------------- preview

function previewMeta(rows) {
  const dl = el('dl');
  for (const [k, v] of rows) { if (v) dl.append(el('dt', null, k), el('dd', null, v)); }
  return dl;
}

function renderPreview() {
  const box = $('fmPrev');
  const token = ++S.previewToken;
  box.replaceChildren();
  if (S.access === false) { box.hidden = true; return; }
  box.hidden = false;
  const sel = selectedItems();
  if (!sel.length) {
    const media = el('div', 'fm-prev-media dir');
    media.append(svgIcon(S.mode === 'trash' ? 'trash' : 'folder'));
    const folders = S.view.filter((i) => i.dir).length;
    const filesN = S.view.length - folders;
    box.append(
      media,
      el('h3', null, S.mode === 'trash' ? 'Trash' : S.path ? S.path.split('/').pop() : 'Internal storage'),
      el('p', 'fm-prev-note', `${plural(folders, 'folder', 'folders')}, ${plural(filesN, 'file', 'files')}. Select something to see details.`),
    );
    return;
  }
  if (sel.length > 1) {
    const media = el('div', 'fm-prev-media');
    media.append(svgIcon('checksq'));
    const total = sel.filter((i) => !i.dir).reduce((s, i) => s + i.size, 0);
    box.append(media, el('h3', null, `${fmtCount(sel.length)} items selected`), el('p', 'fm-prev-note', `${formatBytes(total)} in files.`));
    return;
  }
  const it = sel[0];
  const media = el('div', `fm-prev-media${it.dir ? ' dir' : ''}`);
  const ic = iconFor(it);
  media.append(svgIcon(ic.name));
  box.append(media, el('h3', null, it.name));
  box.append(previewMeta(S.mode === 'trash'
    ? [['Type', typeLabel(it)], ['Size', it.dir ? '' : formatBytes(it.size)], ['Deleted', dateText(it.deleted)], ['From', placeLabel(it.from)]]
    : [['Type', typeLabel(it)], ['Size', it.dir ? '' : formatBytes(it.size)], ['Modified', dateText(it.modified)], ['Where', placeLabel(S.path)]]));
  if (it.dir || S.mode === 'trash') return;

  const url = dlUrl(pathOf(it), true);
  const mime = it.mime || '';
  if (IMAGE.test(mime) && it.size <= MAX_IMAGE_PREVIEW) {
    const img = el('img');
    img.alt = it.name;
    img.decoding = 'async';
    img.addEventListener('load', () => { if (token === S.previewToken) media.replaceChildren(img); });
    img.src = url;
  } else if (mime.startsWith('video/')) {
    const v = el('video');
    v.controls = true;
    v.preload = 'metadata';
    v.src = url;
    media.replaceChildren(v);
  } else if (mime.startsWith('audio/')) {
    const a = el('audio');
    a.controls = true;
    a.preload = 'none';
    a.src = url;
    media.replaceChildren(a);
  } else if (mime === 'text/plain' && it.size > 0) {
    fetch(url, { credentials: 'same-origin', headers: { Range: `bytes=0-${TEXT_PREVIEW_BYTES - 1}` } })
      .then((r) => (r.ok ? r.text() : null))
      .then((text) => {
        if (token !== S.previewToken || text == null || text.includes('\u0000')) return;
        const pre = el('pre', 'fm-prev-text', text + (it.size > TEXT_PREVIEW_BYTES ? '\n…' : ''));
        media.replaceWith(pre);
      })
      .catch(() => { /* no preview */ });
  }
}

function renderFoot() {
  const bar = $('fmStorage');
  const text = $('fmStorageText');
  const st = S.status;
  if (!st || !st.storageTotalBytes) { bar.hidden = true; text.textContent = ''; return; }
  const used = Math.min(1, Math.max(0, 1 - st.storageFreeBytes / st.storageTotalBytes));
  bar.hidden = false;
  bar.style.setProperty('--used', used.toFixed(3));
  bar.classList.toggle('full', used > 0.92);
  bar.setAttribute('aria-label', `${Math.round(used * 100)}% of the phone's storage is used`);
  text.textContent = `${formatBytes(st.storageFreeBytes)} free of ${formatBytes(st.storageTotalBytes)}`;
}

// ---------------------------------------------------------------- selection and keyboard

function select(i, { ctrl = false, shift = false } = {}) {
  const it = S.view[i];
  if (!it) return;
  const k = keyOf(it);
  if (shift && S.anchor >= 0) {
    if (!ctrl) S.sel.clear();
    const [a, b] = [Math.min(S.anchor, i), Math.max(S.anchor, i)];
    for (let j = a; j <= b; j++) S.sel.add(keyOf(S.view[j]));
  } else if (ctrl) {
    if (S.sel.has(k)) S.sel.delete(k); else S.sel.add(k);
    S.anchor = i;
  } else {
    S.sel = new Set([k]);
    S.anchor = i;
  }
  S.cursor = i;
  updateSelectionUI();
  $('fmRows').children[i]?.scrollIntoView({ block: 'nearest' });
}

function openItem(it) {
  if (S.mode === 'trash') return;
  if (it.dir) openFolder(pathOf(it));
  else downloadPaths([pathOf(it)]);
}

function onRowClick(e) {
  const row = e.target.closest('.fm-row');
  if (!row) return;
  select(Number(row.dataset.i), { ctrl: e.ctrlKey || e.metaKey, shift: e.shiftKey });
}

function onRowDouble(e) {
  const row = e.target.closest('.fm-row');
  if (!row) return;
  const it = S.view[Number(row.dataset.i)];
  if (it) openItem(it);
}

function onKey(e) {
  if (!inFm() || dialogOpen() || typing(e.target)) return;
  const onList = e.target === $('fmList');
  const key = e.key;
  const n = S.view.length;
  const move = (to) => { if (n) select(Math.max(0, Math.min(n - 1, to)), { shift: e.shiftKey }); };
  const cur = S.cursor >= 0 ? S.cursor : -1;
  if ((e.ctrlKey || e.metaKey) && key.toLowerCase() === 'a') {
    e.preventDefault();
    S.sel = new Set(S.view.map(keyOf));
    S.cursor = Math.max(0, S.cursor);
    updateSelectionUI();
  } else if (key === 'ArrowDown') { e.preventDefault(); move(cur + 1); }
  else if (key === 'ArrowUp') { e.preventDefault(); move(cur < 0 ? 0 : cur - 1); }
  else if (key === 'Home') { e.preventDefault(); move(0); }
  else if (key === 'End') { e.preventDefault(); move(n - 1); }
  else if (key === 'Enter' && onList) {
    const it = S.view[cur];
    if (it) { e.preventDefault(); openItem(it); }
  } else if (key === 'F2' && S.mode === 'browse') { e.preventDefault(); doRename(); }
  else if (key === 'Delete') { e.preventDefault(); if (S.mode === 'trash') doPurge(); else doDelete(); }
  else if ((key === 'Backspace' || (e.altKey && key === 'ArrowLeft')) && S.mode === 'browse' && S.path) { e.preventDefault(); openFolder(parentOf(S.path)); }
  else if (key === 'Escape' && S.sel.size) { S.sel.clear(); updateSelectionUI(); }
}

// ---------------------------------------------------------------- dialogs

/**
 * A small promise-based modal. `build(body)` fills the body and returns { focus, submit }: `submit()` returns the
 * value to resolve with, or undefined to keep the dialog open. Resolves null when cancelled.
 */
function ask({ title, okLabel, danger = false, wide = false, build }) {
  return new Promise((resolve) => {
    const dlg = document.createElement('dialog');
    dlg.className = `modal fm-dialog${wide ? ' wide' : ''}`;
    dlg.setAttribute('aria-labelledby', 'fmDlgTitle');
    const form = el('form');
    const h = el('h2', null, title);
    h.id = 'fmDlgTitle';
    const body = el('div', 'fm-dlg-body');
    const ctx = build(body);
    const actions = el('div', 'modal-actions');
    const cancel = el('button', 'btn ghost', 'Cancel');
    cancel.type = 'button';
    const ok = el('button', `btn${danger ? ' danger' : ''}`, okLabel);
    ok.type = 'submit';
    actions.append(cancel, ok);
    form.append(h, body, actions);
    dlg.append(form);
    document.body.append(dlg);
    let result = null;
    cancel.addEventListener('click', () => dlg.close());
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      const v = ctx.submit();
      if (v === undefined) return;
      result = v;
      dlg.close();
    });
    dlg.addEventListener('close', () => { dlg.remove(); resolve(result); $('fmList').focus({ preventScroll: true }); });
    dlg.showModal();
    (ctx.focus || (danger ? cancel : ok)).focus();
    ctx.ready?.();
  });
}

function askName({ title, okLabel, value = '', label }) {
  return ask({
    title,
    okLabel,
    build(body) {
      const input = el('input');
      input.type = 'text';
      input.value = value;
      input.maxLength = 200;
      input.autocomplete = 'off';
      input.spellcheck = false;
      input.setAttribute('aria-label', label);
      const err = el('div', 'fm-dlg-error');
      err.setAttribute('role', 'alert');
      body.append(input, err);
      input.addEventListener('input', () => { err.textContent = ''; });
      return {
        focus: input,
        ready() {
          const dot = value.lastIndexOf('.');
          input.setSelectionRange(0, dot > 0 ? dot : value.length);
        },
        submit() {
          const v = input.value.trim();
          if (!v) { err.textContent = 'Type a name.'; return undefined; }
          if (/[/\\]/.test(v) || v === '.' || v === '..') { err.textContent = 'A name can’t contain / or \\.'; return undefined; }
          return v;
        },
      };
    },
  });
}

function nameList(items) {
  const ul = el('ul', 'fm-names');
  for (const it of items.slice(0, 8)) {
    const li = el('li');
    li.append(svgIcon(iconFor(it).name), el('span', null, it.name));
    ul.append(li);
  }
  if (items.length > 8) ul.append(el('li', 'muted', `and ${fmtCount(items.length - 8)} more`));
  return ul;
}

function askConfirm({ title, okLabel, danger, text, items }) {
  return ask({
    title,
    okLabel,
    danger,
    build(body) {
      body.append(el('p', 'muted', text));
      if (items?.length) body.append(nameList(items));
      return { submit: () => true };
    },
  });
}

/** A folder picker for Move. Resolves with the chosen folder path, or null. */
function askFolder({ title, start, exclude }) {
  return ask({
    title,
    okLabel: 'Move here',
    wide: true,
    build(body) {
      let cur = start;
      const where = el('div', 'fm-pick-path');
      const list = el('div', 'fm-pick-list');
      const err = el('div', 'fm-dlg-error');
      err.setAttribute('role', 'alert');
      body.append(where, list, err);
      const go = async (path) => {
        err.textContent = '';
        try {
          const res = await getJSON(`/api/browse/list?${query({ path })}`);
          cur = res.path;
          where.textContent = `Moving to: ${placeLabel(cur)}`;
          list.replaceChildren();
          const addRow = (label, icon, to) => {
            const b = el('button', 'fm-pick');
            b.type = 'button';
            b.append(svgIcon(icon), el('span', null, label));
            b.addEventListener('click', () => go(to));
            list.append(b);
          };
          if (cur) addRow('Up one folder', 'up', parentOf(cur));
          const folders = res.entries.filter((e) => e.dir && !exclude.has(join(cur, e.name)));
          for (const f of folders) addRow(f.name, 'folder', join(cur, f.name));
          if (!folders.length) list.append(el('div', 'fm-pick-empty', 'No folders in here.'));
        } catch (e) {
          err.textContent = message(e, "Couldn't open that folder.");
        }
      };
      go(start);
      return {
        submit() {
          if (cur === S.path) { err.textContent = 'These items are already in this folder.'; return undefined; }
          return cur;
        },
      };
    },
  });
}

// ---------------------------------------------------------------- actions

async function act(action, body) {
  try {
    return await sendJSON(`/api/browse/${action}`, body);
  } catch (err) {
    if (!quiet(err)) toast(message(err, 'That didn’t work. Try again.'), { kind: 'error' });
    return null;
  }
}

async function guarded(fn) {
  if (S.busy) return;
  S.busy = true;
  try { await fn(); } finally { S.busy = false; }
}

function downloadPaths(paths) {
  if (!paths.length) return;
  if (paths.length > MAX_ZIP_FILES) { toast(`Pick ${MAX_ZIP_FILES} files or fewer for one download.`, { kind: 'error' }); return; }
  const a = document.createElement('a');
  a.href = `/api/browse/download?${paths.map((p) => `path=${encodeURIComponent(p)}`).join('&')}`;
  a.download = '';
  document.body.append(a);
  a.click();
  a.remove();
  toast(paths.length === 1 ? 'Downloading…' : `Downloading ${paths.length} files as a zip…`);
}

function doDownload() {
  const sel = selectedItems();
  if (!sel.length) return;
  if (sel.some((it) => it.dir)) { toast('Folders can’t be downloaded yet. Select files instead.', { kind: 'error' }); return; }
  downloadPaths(sel.map(pathOf));
}

const doNewFolder = () => guarded(async () => {
  const name = await askName({ title: 'New folder', okLabel: 'Create', label: 'Folder name', value: '' });
  if (!name) return;
  const res = await act('mkdir', { path: S.path, name });
  if (!res) return;
  S.sel = new Set([name]);
  toast(`Created “${name}”`);
  await loadFolder();
  select(S.view.findIndex((it) => it.name === name));
});

const doRename = () => guarded(async () => {
  const sel = selectedItems();
  if (S.mode !== 'browse' || sel.length !== 1) return;
  const it = sel[0];
  const name = await askName({ title: `Rename ${it.dir ? 'folder' : 'file'}`, okLabel: 'Rename', label: 'New name', value: it.name });
  if (!name || name === it.name) return;
  const res = await act('rename', { path: pathOf(it), name });
  if (!res) return;
  S.sel = new Set([name]);
  toast(`Renamed to “${name}”`);
  await loadFolder();
  select(S.view.findIndex((x) => x.name === name));
});

const doMove = () => guarded(async () => {
  const sel = selectedItems();
  if (S.mode !== 'browse' || !sel.length) return;
  const exclude = new Set(sel.filter((i) => i.dir).map(pathOf));
  const to = await askFolder({ title: `Move ${sel.length === 1 ? `“${sel[0].name}”` : plural(sel.length, 'item', 'items')}`, start: S.path, exclude });
  if (to == null) return;
  const res = await act('move', { paths: sel.map(pathOf), to });
  if (!res) return;
  S.sel.clear();
  toast(`Moved ${plural(sel.length, 'item', 'items')} to ${placeLabel(to)}`);
  await reload();
});

const doDelete = () => guarded(async () => {
  const sel = selectedItems();
  if (S.mode !== 'browse' || !sel.length) return;
  const ok = await askConfirm({
    title: `Delete ${plural(sel.length, 'item', 'items')}?`,
    okLabel: 'Move to Trash',
    danger: true,
    text: 'They go to the Trash on the phone, so you can restore them from the Trash place until you delete them for good.',
    items: sel,
  });
  if (!ok) return;
  const res = await act('delete', { paths: sel.map(pathOf) });
  if (!res) return;
  S.sel.clear();
  S.cursor = -1;
  toast(`Moved ${plural(res.count, 'item', 'items')} to Trash`);
  await reload();
});

const doRestore = () => guarded(async () => {
  const sel = selectedItems();
  if (S.mode !== 'trash' || !sel.length) return;
  const res = await act('restore', { ids: sel.map((i) => i.id) });
  if (!res) return;
  S.sel.clear();
  toast(`Restored ${plural(sel.length, 'item', 'items')}`);
  await reload();
});

async function purgeIds(ids) {
  let count = 0;
  for (let i = 0; i < ids.length; i += 400) {
    const res = await act('purge', { ids: ids.slice(i, i + 400) });
    if (!res) break;
    count += res.count;
  }
  return count;
}

const doPurge = () => guarded(async () => {
  const sel = selectedItems();
  if (S.mode !== 'trash' || !sel.length) return;
  const ok = await askConfirm({
    title: `Delete ${plural(sel.length, 'item', 'items')} forever?`,
    okLabel: 'Delete forever',
    danger: true,
    text: 'This can’t be undone. The items are removed from the phone for good.',
    items: sel,
  });
  if (!ok) return;
  const n = await purgeIds(sel.map((i) => i.id));
  S.sel.clear();
  if (n) toast(`Deleted ${plural(n, 'item', 'items')} forever`);
  await reload();
});

const doEmpty = () => guarded(async () => {
  if (S.mode !== 'trash' || !S.trash.length) return;
  const ok = await askConfirm({
    title: 'Empty the trash?',
    okLabel: 'Empty trash',
    danger: true,
    text: `This deletes all ${plural(S.trash.length, 'item', 'items')} for good and can’t be undone.`,
    items: S.trash,
  });
  if (!ok) return;
  const n = await purgeIds(S.trash.map((i) => i.id));
  S.sel.clear();
  if (n) toast('Trash emptied');
  await reload();
});

// ---------------------------------------------------------------- uploads

function uploadHere(fileList) {
  if (!fileList.length || S.mode !== 'browse' || S.access === false) return;
  if (S.uploading) { toast('Wait for the current upload to finish.', { kind: 'error' }); return; }
  const dest = S.path;
  const wrap = $('fmProgress');
  const bar = $('fmProgressBar');
  const form = new FormData();
  for (const f of fileList) form.append('file', f, f.name);
  S.uploading = true;
  wrap.hidden = false;
  $('fmProgressText').textContent = `Uploading ${plural(fileList.length, 'file', 'files')} to ${placeLabel(dest)}…`;
  bar.style.setProperty('--p', '0');
  const done = () => { S.uploading = false; wrap.hidden = true; };
  const xhr = new XMLHttpRequest();
  xhr.open('POST', `/api/browse/upload?${query({ path: dest })}`);
  xhr.upload.onprogress = (e) => { if (e.lengthComputable) bar.style.setProperty('--p', String(e.loaded / e.total)); };
  xhr.onload = () => {
    done();
    if (xhr.status === 200) {
      let renamed = 0;
      try { renamed = JSON.parse(xhr.responseText).items.filter((it, i) => it.name !== fileList[i]?.name).length; } catch { /* fine */ }
      toast(`Uploaded ${plural(fileList.length, 'file', 'files')}${renamed ? ` (${renamed} renamed so nothing was replaced)` : ''}`);
      if (S.mode === 'browse' && S.path === dest) loadFolder();
      loadStatus();
    } else {
      let msg = "Couldn't upload the files.";
      try { msg = JSON.parse(xhr.responseText).message || msg; } catch { /* keep the default */ }
      if (xhr.status === 423) msg = 'Enter the passcode first.';
      toast(msg, { kind: 'error' });
    }
  };
  xhr.onerror = () => { done(); toast('Couldn’t reach the phone.', { kind: 'error' }); };
  xhr.send(form);
}

/** Files only: dropped folders can't be read in one request, so say so instead of sending empty files. */
function filesFromDrop(dt) {
  const out = [];
  let skippedFolders = 0;
  const items = dt.items ? [...dt.items] : [];
  if (items.length && items[0].webkitGetAsEntry) {
    for (const item of items) {
      if (item.kind !== 'file') continue;
      const entry = item.webkitGetAsEntry();
      if (entry?.isDirectory) { skippedFolders++; continue; }
      const f = item.getAsFile();
      if (f) out.push(f);
    }
  } else {
    out.push(...dt.files);
  }
  if (skippedFolders) toast('Folders can’t be uploaded yet. Drop files instead.', { kind: 'error' });
  return out;
}

function wireDrop() {
  const list = $('fmList');
  let depth = 0;
  const hasFiles = (e) => [...(e.dataTransfer?.types || [])].includes('Files');
  const allowed = () => S.mode === 'browse' && S.access !== false;
  const area = $('fm');
  area.addEventListener('dragenter', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth++;
    if (allowed()) { $('fmDropWhere').textContent = `into ${placeLabel(S.path)}`; list.classList.add('over'); }
  });
  area.addEventListener('dragover', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = allowed() ? 'copy' : 'none';
  });
  area.addEventListener('dragleave', (e) => {
    if (!hasFiles(e)) return;
    depth = Math.max(0, depth - 1);
    if (!depth) list.classList.remove('over');
  });
  area.addEventListener('drop', (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth = 0;
    list.classList.remove('over');
    if (allowed()) uploadHere(filesFromDrop(e.dataTransfer));
  });
}

// ---------------------------------------------------------------- Sent from computer (files shared through the app)

const shown = () => {
  const q = S.query.toLowerCase();
  return q ? S.files.filter((f) => f.name.toLowerCase().includes(q)) : S.files;
};

function renderFiles() {
  const box = $('fileList');
  box.replaceChildren();
  const items = shown();
  if (!items.length) {
    box.append(emptyState(S.query ? 'No matches' : 'No files yet', S.query ? 'No file name matches your search.' : 'Files you send, or share from the phone, show up here.'));
    return;
  }
  for (const f of items) {
    const row = el('div', 'file');
    const info = el('div', 'file-info');
    info.append(el('strong', null, f.name), el('span', 'muted', `${formatBytes(f.size)} · ${timeAgo(f.modified)}`));
    const dl = el('a', 'btn', 'Download');
    dl.href = `/api/files/${f.id}/download`;
    dl.setAttribute('download', f.name);
    const del = el('button', 'btn ghost', 'Delete');
    del.type = 'button';
    del.addEventListener('click', async () => {
      if (del.dataset.armed !== '1') {
        del.dataset.armed = '1';
        del.textContent = 'Confirm delete';
        setTimeout(() => { del.dataset.armed = ''; del.textContent = 'Delete'; }, 3000);
        return;
      }
      try { await sendJSON(`/api/files/${f.id}`, {}, 'DELETE'); } catch { /* gone already */ }
      loadShared();
    });
    row.append(info, dl, del);
    box.append(row);
  }
}

function renderClip() {
  const p = $('clipFromPhone');
  const copy = $('clipCopy');
  const text = S.clip?.text;
  if (text) {
    p.textContent = text;
    copy.hidden = false;
    copy.onclick = () => copyText(text);
  } else {
    p.textContent = 'Nothing shared yet. Share text to ATD Link on the phone.';
    copy.hidden = true;
  }
}

function uploadShared(fileList) {
  const bar = $('uploadBar');
  const wrap = $('uploadProgress');
  const form = new FormData();
  for (const f of fileList) form.append('file', f, f.name);
  wrap.hidden = false;
  bar.style.setProperty('--p', '0');
  const xhr = new XMLHttpRequest();
  xhr.open('POST', '/api/files/upload');
  xhr.upload.onprogress = (e) => { if (e.lengthComputable) bar.style.setProperty('--p', String(e.loaded / e.total)); };
  xhr.onload = () => {
    wrap.hidden = true;
    if (xhr.status === 200) { toast(`Sent ${plural(fileList.length, 'file', 'files')} to the phone`); loadShared(); }
    else toast(xhr.status === 423 ? 'Enter the passcode first' : "Couldn't send the files", { kind: 'error' });
  };
  xhr.onerror = () => { wrap.hidden = true; toast("Couldn't reach the phone", { kind: 'error' }); };
  xhr.send(form);
}

// ---------------------------------------------------------------- the app

function tick() {
  if (document.hidden || dialogOpen() || S.uploading || S.busy) return;
  if (S.mode === 'browse') loadFolder();
  else if (S.mode === 'trash') loadTrash();
  else loadShared();
}

export const app = {
  id: 'files',
  label: 'Files',
  icon: 'folder',
  // The tab works when either half is on: the phone's folders (browse) or the shared files (files).
  get feature() { return shell.features.files === false && shell.features.browse ? 'browse' : 'files'; },
  paneTitle: 'Files',
  searchPlaceholder: 'Search file names',

  mount() {
    S.mounted = true;
    S.mode = hasBrowse() ? 'browse' : 'shared';
    const drop = $('drop');
    const input = $('fileInput');
    input.addEventListener('change', () => { if (input.files.length) uploadShared([...input.files]); input.value = ''; });
    for (const ev of ['dragenter', 'dragover']) drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.add('over'); });
    for (const ev of ['dragleave', 'drop']) drop.addEventListener(ev, (e) => { e.preventDefault(); drop.classList.remove('over'); });
    drop.addEventListener('drop', (e) => { if (e.dataTransfer?.files?.length) uploadShared([...e.dataTransfer.files]); });
    $('clipSend').addEventListener('click', async () => {
      const text = $('clipToPhone').value;
      if (!text.trim()) return;
      try { await sendJSON('/api/clipboard', { text }); toast('Copied to the phone'); } catch (err) { if (err instanceof ApiError && ![401, 423].includes(err.status)) toast("Couldn't send", { kind: 'error' }); }
    });

    const rows = $('fmRows');
    rows.addEventListener('click', onRowClick);
    rows.addEventListener('dblclick', onRowDouble);
    $('fmList').addEventListener('click', (e) => {
      if (!e.target.closest('.fm-row') && !e.target.closest('button') && S.sel.size) { S.sel.clear(); updateSelectionUI(); }
    });
    $('fm').addEventListener('keydown', onKey);
    $('fmUp').append(svgIcon('up'));
    $('fmUp').addEventListener('click', () => { if (S.path) openFolder(parentOf(S.path)); });
    $('fmFileInput').addEventListener('change', (e) => { const f = [...e.target.files]; e.target.value = ''; uploadHere(f); });
    wireDrop();
  },

  async show() {
    if (!hasBrowse() && inFm()) S.mode = 'shared';
    if (!hasShared() && !inFm()) S.mode = 'browse';
    setMode(S.mode);
    await reload();
    S.timer = setInterval(tick, 8000);
    S.statusTimer = setInterval(() => { if (inFm()) loadStatus(); }, 30000);
  },

  hide() {
    clearInterval(S.timer);
    clearInterval(S.statusTimer);
  },

  refresh: reload,

  renderPane(c) {
    const item = (label, icon, count, active, run) => {
      const b = el('button', `pitem${active ? ' on' : ''}`);
      b.type = 'button';
      const t = el('span', 'athumb soft');
      t.append(svgIcon(icon));
      b.append(t, el('span', 'pname', label));
      if (count != null) b.append(el('span', 'pcount', fmtCount(count)));
      b.addEventListener('click', () => { run(); shell.togglePane(false, true); }); // quiet: on a wide screen the Places stay put
      return b;
    };
    if (hasBrowse()) {
      c.append(el('div', 'pane-sub', 'Places'));
      const known = S.rootNames;
      // The place that holds the current folder is the highlighted one.
      const here = S.mode === 'browse'
        ? PLACES.filter((p) => S.path === p.path || (p.path && S.path.startsWith(`${p.path}/`))).sort((a, b) => b.path.length - a.path.length)[0]
        : null;
      for (const p of PLACES) {
        if (p.path && known && !known.has(p.path)) continue;
        c.append(item(p.label, p.icon, null, here === p, () => openPlace(p.path)));
      }
    }
    if (hasShared()) {
      c.append(el('div', 'pane-sub', 'Shared with the app'));
      c.append(item('Sent from computer', 'send', S.files.length, S.mode === 'shared', () => { setMode('shared'); loadShared(); }));
      c.append(item('Clipboard', 'copy', null, S.mode === 'clip', () => { setMode('clip'); loadShared(); }));
    }
    if (hasBrowse()) {
      c.append(el('div', 'pane-sub', 'Recently deleted'));
      c.append(item('Trash', 'trash', S.trash.length, S.mode === 'trash', () => { setMode('trash'); loadTrash(); }));
    }
    c.append(el('div', 'pane-note', hasBrowse()
      ? 'Deleting moves things to Trash first. Drag files onto the page to upload into the open folder.'
      : 'Drag files onto the page to put them on the phone. To browse every folder, turn on Browse phone files in the ATD Link app (Features).'));
  },

  commands() {
    if (inFm()) {
      const items = toolItems().map((t) => ({ type: 'btn', label: t.label, icon: t.icon, danger: t.danger, disabled: !!t.disabled || S.access === false, title: t.title, run: t.run }));
      if (S.mode === 'trash') return [{ label: 'Trash', items }, { label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: reload }] }];
      return [
        { label: 'Send', items: items.slice(0, 2) },
        { label: 'Organize', items: items.slice(2) },
        { label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: reload }] },
      ];
    }
    return [
      {
        label: 'Send',
        items: [{ type: 'btn', label: 'Upload files', icon: 'upload', disabled: S.mode !== 'shared', run: () => $('fileInput').click() }],
      },
      { label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: reload }] },
    ];
  },

  search(q) {
    S.query = q;
    if (inFm()) { S.cursor = -1; renderRows(); renderPreview(); syncChrome(); }
    else renderFiles();
  },

  statusInfo() {
    if (S.mode === 'clip') return 'Clipboard';
    if (S.mode === 'shared') return plural(shown().length, 'file', 'files');
    if (S.access === false) return 'Needs All files access';
    const n = S.view.length;
    const sel = S.sel.size;
    return sel ? `${fmtCount(sel)} of ${plural(n, 'item', 'items')} selected` : plural(n, 'item', 'items');
  },
};
