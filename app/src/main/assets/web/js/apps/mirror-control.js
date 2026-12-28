// Computer control for the Screen tab: clicks, drags, scrolling and typing on the picture are sent to the phone.
// Off by default on every visit. The phone only obeys while Computer control is switched on in the app, the
// accessibility service is running and the screen mirror is active; the server enforces that, not this file.

import { sendJSON } from '../api.js';
import { el, toast } from '../ui.js';

const TAP_MAX_PX = 10; // moved less than this = a tap
const LONG_PRESS_MS = 500;
const SWIPE_MIN_MS = 80;
const SWIPE_MAX_MS = 1500;
const WHEEL_GAP_MS = 300;
const TYPE_FLUSH_MS = 90;
const KEYS = { Escape: 'back', Backspace: 'backspace', Enter: 'enter' };

const S = {
  on: false,
  available: false,
  img: null,
  bar: null,
  onChange: () => {},
  down: null,
  lastWheel: 0,
  typed: '',
  typeTimer: 0,
  lastHint: 0,
};

const clamp01 = (v) => Math.min(1, Math.max(0, v));
const round = (v) => Math.round(v * 10000) / 10000;

function point(e) {
  const r = S.img.getBoundingClientRect();
  return { x: clamp01((e.clientX - r.left) / r.width), y: clamp01((e.clientY - r.top) / r.height), r };
}

function hint(msg) {
  const now = Date.now();
  if (now - S.lastHint < 3000) return;
  S.lastHint = now;
  toast(msg);
}

async function send(body) {
  try {
    await sendJSON('/api/mirror/input', body);
  } catch (err) {
    const status = err.status;
    if (status === 422 && body.type === 'text') hint('Tap a text box on the phone first, then type.');
    else if (status === 422 && body.type === 'key' && body.key === 'enter') hint('Nothing to press Enter in. Tap a text box first.');
    else if (status === 403 || status === 409 || status === 404) {
      if (S.on) {
        toast('Computer control stopped. Check the phone.', { kind: 'error' });
        setOn(false);
      }
    }
    // 400, 413, 429 and network errors: drop this one input.
  }
}

// ---------------------------------------------------------------- pointer

function onDown(e) {
  if (!S.on || e.button !== 0) return;
  e.preventDefault();
  S.img.setPointerCapture?.(e.pointerId);
  S.down = { ...point(e), t: performance.now(), cx: e.clientX, cy: e.clientY };
}

function onUp(e) {
  const d = S.down;
  S.down = null;
  if (!S.on || !d) return;
  e.preventDefault();
  const end = point(e);
  const ms = performance.now() - d.t;
  const moved = Math.hypot(e.clientX - d.cx, e.clientY - d.cy);
  if (moved < TAP_MAX_PX) {
    send({ type: ms >= LONG_PRESS_MS ? 'longpress' : 'tap', x: round(d.x), y: round(d.y) });
  } else {
    send({
      type: 'swipe',
      x1: round(d.x), y1: round(d.y), x2: round(end.x), y2: round(end.y),
      ms: Math.round(Math.min(SWIPE_MAX_MS, Math.max(SWIPE_MIN_MS, ms))),
    });
  }
}

function onCancel() {
  S.down = null;
}

function onWheel(e) {
  if (!S.on) return;
  e.preventDefault();
  if (!e.deltaX && !e.deltaY) return;
  const now = performance.now();
  if (now - S.lastWheel < WHEEL_GAP_MS) return;
  S.lastWheel = now;
  const p = point(e);
  // Scrolling down moves the finger up. Longer wheel turns make longer swipes.
  const dy = Math.sign(e.deltaY) * Math.min(0.4, Math.max(0.15, Math.abs(e.deltaY) / (p.r.height * 2)));
  const dx = Math.sign(e.deltaX) * Math.min(0.4, Math.max(0.15, Math.abs(e.deltaX) / (p.r.width * 2)));
  const horizontal = Math.abs(e.deltaX) > Math.abs(e.deltaY);
  const x1 = horizontal ? 0.5 + dx / 2 : 0.5;
  const y1 = horizontal ? 0.5 : 0.5 + dy / 2;
  send({
    type: 'swipe',
    x1: round(clamp01(x1)), y1: round(clamp01(y1)),
    x2: round(clamp01(horizontal ? x1 - dx : 0.5)), y2: round(clamp01(horizontal ? 0.5 : y1 - dy)),
    ms: 220,
  });
}

// ---------------------------------------------------------------- keyboard

const typing = (t) => t instanceof Element && !!t.closest('input, textarea, select, [contenteditable="true"], dialog');

function flushTyped() {
  clearTimeout(S.typeTimer);
  S.typeTimer = 0;
  const text = S.typed;
  S.typed = '';
  if (text) send({ type: 'text', text });
}

function queueText(text) {
  S.typed += text.slice(0, 400);
  if (S.typed.length >= 400) flushTyped();
  else if (!S.typeTimer) S.typeTimer = setTimeout(flushTyped, TYPE_FLUSH_MS);
}

function onKey(e) {
  if (!S.on || typing(e.target) || e.ctrlKey || e.metaKey || e.altKey || e.isComposing) return;
  const key = KEYS[e.key];
  if (key) {
    e.preventDefault();
    e.stopPropagation();
    flushTyped(); // keep the order: typed letters first, then the key
    send({ type: 'key', key });
  } else if (e.key.length === 1) {
    e.preventDefault();
    e.stopPropagation();
    queueText(e.key);
  }
}

function onPaste(e) {
  if (!S.on || typing(e.target)) return;
  const text = e.clipboardData?.getData('text');
  if (!text) return;
  e.preventDefault();
  flushTyped();
  send({ type: 'text', text: text.slice(0, 500) });
}

// ---------------------------------------------------------------- state

function buildBar() {
  const btn = (label, key) => {
    const b = el('button', 'btn ghost', label);
    b.type = 'button';
    b.addEventListener('click', () => send({ type: 'key', key }));
    return b;
  };
  const bar = el('div', 'mirror-control-bar');
  bar.hidden = true;
  bar.append(
    el('span', 'mirror-control-state', 'Control is on: click, drag, scroll and type on the picture'),
    btn('Back', 'back'), btn('Home', 'home'), btn('Recents', 'recents'),
  );
  S.img.insertAdjacentElement('afterend', bar);
  return bar;
}

function setOn(on) {
  if (on === S.on) return;
  S.on = on;
  S.down = null;
  if (!on) flushTyped();
  S.img.classList.toggle('controlling', on);
  if (S.bar) S.bar.hidden = !on;
  S.onChange();
}

export const control = {
  /** Wire the picture. Call once from the app's mount(). */
  attach(img, onChange) {
    if (S.img) return;
    S.img = img;
    S.onChange = onChange || (() => {});
    S.bar = buildBar();
    img.addEventListener('pointerdown', onDown);
    img.addEventListener('pointerup', onUp);
    img.addEventListener('pointercancel', onCancel);
    img.addEventListener('wheel', onWheel, { passive: false });
    img.addEventListener('contextmenu', (e) => { if (S.on) e.preventDefault(); });
    img.addEventListener('dragstart', (e) => e.preventDefault());
    document.addEventListener('keydown', onKey, true);
    document.addEventListener('paste', onPaste);
  },

  /** The phone's latest answer: can it be controlled right now? Control switches itself off when it cannot. */
  sync(available) {
    S.available = !!available;
    if (!S.available && S.on) {
      toast('Computer control is no longer available on the phone.', { kind: 'error' });
      setOn(false);
    }
  },

  isOn: () => S.on,
  isAvailable: () => S.available,

  toggle() {
    if (S.on) return setOn(false);
    if (!S.available) {
      toast('Turn on Computer control in the phone app (Features) and enable ATD Link under Accessibility in Android settings.');
      return undefined;
    }
    return setOn(true);
  },

  off() {
    setOn(false);
  },
};
