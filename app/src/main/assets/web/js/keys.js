// Keyboard-first layer: "g then letter" navigation, grid movement, help overlay (?).
// Never acts while a form control has focus, and ignores ctrl/alt/meta combos.
// Per-widget keys (viewer arrows/zoom, review keys, Escape) stay in their own modules.

import { shell } from './shell.js';

const GO = { p: 'photos', n: 'notifications', m: 'messages', f: 'files', s: 'phone' };
const GO_TIMEOUT = 1500;

const SHORTCUTS = [
  ['Go to', [
    ['g p', 'Photos'], ['g n', 'Notifications'], ['g m', 'Messages'], ['g f', 'Files'], ['g s', 'Status'],
  ]],
  ['Photos grid', [
    ['← ↑ ↓ → or h j k l', 'Move between photos'],
    ['Enter', 'Open photo'], ['Space', 'Select photo'], ['Home / End', 'First / last photo'],
  ]],
  ['Photo viewer', [
    ['← / →', 'Previous / next photo'], ['+ / −', 'Zoom in / out'], ['0', 'Fit to screen'],
    ['d', 'Download photo'], ['Esc', 'Close viewer'],
  ]],
  ['Files', [
    ['↑ ↓', 'Move between items'], ['Ctrl A', 'Select all'], ['Enter', 'Open folder or download file'],
    ['F2', 'Rename'], ['Delete', 'Move to Trash'], ['Backspace', 'Up one folder'],
  ]],
  ['Anywhere', [['/', 'Search'], ['?', 'Show this help'], ['Esc', 'Close help']]],
];

const $ = (id) => document.getElementById(id);
let helpEl = null;
let returnTo = null;
let goUntil = 0;

function isTyping(t) {
  return !!t && (/^(INPUT|TEXTAREA|SELECT)$/.test(t.tagName) || t.isContentEditable);
}

function blocked() {
  // Another layer owns the keyboard: viewer, review, lock/expired screens, open dialogs.
  if (!$('viewer').hidden || !$('review').hidden) return true;
  if (!$('lock').hidden || !$('expired').hidden || !$('idleLock').hidden) return true;
  return !!document.querySelector('dialog[open]:not(#keysHelp)');
}

function buildHelp() {
  const d = document.createElement('dialog');
  d.id = 'keysHelp';
  d.className = 'modal keys-help';
  d.setAttribute('role', 'dialog');
  d.setAttribute('aria-modal', 'true');
  d.setAttribute('aria-labelledby', 'keysHelpTitle');
  const h = document.createElement('h2');
  h.id = 'keysHelpTitle';
  h.textContent = 'Keyboard shortcuts';
  d.append(h);
  for (const [title, rows] of SHORTCUTS) {
    const h3 = document.createElement('h3');
    h3.textContent = title;
    const dl = document.createElement('dl');
    for (const [k, label] of rows) {
      const dt = document.createElement('dt');
      for (const part of k.split(' ')) {
        if (['or', '/'].includes(part)) { dt.append(` ${part} `); continue; }
        const kbd = document.createElement('kbd');
        kbd.textContent = part;
        dt.append(kbd);
      }
      const dd = document.createElement('dd');
      dd.textContent = label;
      dl.append(dt, dd);
    }
    d.append(h3, dl);
  }
  const actions = document.createElement('div');
  actions.className = 'modal-actions';
  const close = document.createElement('button');
  close.type = 'button';
  close.className = 'btn';
  close.textContent = 'Close';
  close.addEventListener('click', closeHelp);
  actions.append(close);
  d.append(actions);
  // Native Esc fires "cancel"; route it through closeHelp so focus is restored the same way.
  d.addEventListener('cancel', (e) => { e.preventDefault(); closeHelp(); });
  d.addEventListener('keydown', (e) => {
    if (e.key !== 'Tab') return;
    const f = [...d.querySelectorAll('button, [href], [tabindex]:not([tabindex="-1"])')];
    if (!f.length) return;
    const first = f[0];
    const last = f[f.length - 1];
    if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
  });
  document.body.append(d);
  return d;
}

function openHelp() {
  helpEl ||= buildHelp();
  if (helpEl.open) return;
  returnTo = document.activeElement;
  helpEl.showModal();
  helpEl.querySelector('button')?.focus();
}

function closeHelp() {
  if (!helpEl?.open) return;
  helpEl.close();
  if (returnTo && document.contains(returnTo)) returnTo.focus();
  returnTo = null;
}

const MOVE = { ArrowLeft: 'ArrowLeft', ArrowRight: 'ArrowRight', ArrowUp: 'ArrowUp', ArrowDown: 'ArrowDown', h: 'ArrowLeft', l: 'ArrowRight', k: 'ArrowUp', j: 'ArrowDown' };

/** Put the focus ring on a photo when nothing in the grid has it yet. */
function enterGrid(key) {
  const grid = $('grid');
  if (!grid || grid.closest('.view')?.hidden) return false;
  const tile = grid.querySelector('.tile[tabindex="0"]') || grid.querySelector('.tile');
  if (!tile) return false;
  tile.focus();
  return true;
}

document.addEventListener('keydown', (e) => {
  // Help overlay open: it owns the keyboard.
  if (helpEl?.open) {
    if (e.key === 'Escape') { e.preventDefault(); e.stopImmediatePropagation(); closeHelp(); }
    else if (e.key !== 'Tab') e.stopImmediatePropagation();
    return;
  }
  if (e.ctrlKey || e.altKey || e.metaKey || e.defaultPrevented) return;
  if (isTyping(e.target)) return;

  const viewerOpen = !$('viewer').hidden;

  if (e.key === '?') {
    if (blocked() && !viewerOpen) return;
    e.preventDefault();
    openHelp();
    return;
  }

  if (viewerOpen) {
    if (e.key === 'd' || e.key === 'D') { e.preventDefault(); $('vDownload')?.click(); }
    return;
  }
  if (blocked()) return;

  if (goUntil > Date.now()) {
    goUntil = 0;
    const id = GO[e.key.toLowerCase()];
    if (id) { e.preventDefault(); shell.showApp(id); }
    return;
  }
  if (e.key === 'g' && !e.shiftKey) { goUntil = Date.now() + GO_TIMEOUT; return; }

  const move = MOVE[e.key];
  if (move && shell.active?.id === 'photos') {
    const inTile = e.target.closest?.('.tile');
    if (!inTile && (e.target === document.body || e.target.closest?.('#grid, .view'))) {
      if (enterGrid(move)) e.preventDefault();
    } else if (inTile && /^[hjkl]$/.test(e.key)) {
      e.preventDefault();
      inTile.dispatchEvent(new KeyboardEvent('keydown', { key: move, bubbles: true, cancelable: true, shiftKey: e.shiftKey }));
    }
  }
}, true); // capture: runs before the per-widget handlers so the help overlay can own the keyboard
