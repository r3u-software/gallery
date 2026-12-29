// Idle lock. After no mouse, key or touch activity for the phone's chosen time (5 minutes by default), this browser
// shows a full-screen "Locked" card. The PHONE enforces it: once the lock is on, its server answers every request with
// 423 until the phone approves an unlock request (after the phone's own fingerprint / face / screen lock).
// Removing the card in dev tools therefore gains nothing: every request still fails.

import { getJSON, sendJSON, onIdleLocked } from './api.js';

const $ = (id) => document.getElementById(id);

const HEARTBEAT_MS = 20_000; // how often a busy page tells the phone it is still in use
const POLL_MS = 1_500; // how often a waiting page asks whether the phone approved
const EVENTS = ['pointerdown', 'pointermove', 'mousedown', 'keydown', 'touchstart', 'wheel', 'scroll'];

const S = {
  idleMs: 0, // 0 = the phone has the idle lock off
  lastActive: Date.now(),
  lastBeat: 0,
  locked: false,
  timer: 0,
  poll: 0,
  requestId: null,
  onUnlocked: null,
  watching: () => false,
};

function setMessage(text, isError = false) {
  const el = $('idleLockMsg');
  el.textContent = text;
  el.classList.toggle('lock-error', isError);
}

/** The phone locked this browser (or this page's own timer ran out): cover everything. */
export function showIdleLock(message) {
  if (!S.locked) {
    S.locked = true;
    // Open dialogs and a full-screen mirror sit above any overlay, so close them first.
    document.querySelectorAll('dialog[open]').forEach((d) => { try { d.close(); } catch { /* already closed */ } });
    if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
  }
  $('idleLock').hidden = false;
  $('idleLockBtn').disabled = false;
  setMessage(message || 'Locked after being idle. Unlock it from your phone.', !!message);
  $('idleLockBtn').focus();
}

function hide() {
  S.locked = false;
  S.requestId = null;
  clearInterval(S.poll);
  $('idleLock').hidden = true;
  S.lastActive = Date.now();
  S.lastBeat = 0;
}

async function lockNow() {
  if (S.locked) return;
  try { await sendJSON('/api/lock/idle', {}); } catch { /* the server also locks on its own timer */ }
  showIdleLock();
}

async function beat() {
  S.lastBeat = Date.now();
  try {
    const r = await sendJSON('/api/lock/activity', {});
    if (r.locked) showIdleLock();
  } catch { /* 423 already shows the card via onIdleLocked */ }
}

function tick() {
  if (!S.idleMs || S.locked) return;
  const now = Date.now();
  const active = S.watching() && document.visibilityState === 'visible';
  if (active) S.lastActive = now; // watching the phone's screen counts as using it
  if (now - S.lastActive >= S.idleMs) { lockNow(); return; }
  // Well inside the phone's timeout, so a busy page never gets locked by the phone's own clock.
  const every = Math.min(HEARTBEAT_MS, Math.max(1000, S.idleMs / 3));
  if (S.lastActive > S.lastBeat && now - S.lastBeat >= every) beat();
}

function onUserActivity() {
  if (!S.locked) S.lastActive = Date.now();
}

async function checkStatus() {
  if (!S.requestId) return;
  try {
    const r = await getJSON(`/api/lock/status?id=${encodeURIComponent(S.requestId)}`);
    if (r.status === 'approved') {
      const done = S.onUnlocked;
      hide();
      if (done) await done();
    } else if (r.status === 'denied') {
      clearInterval(S.poll);
      S.requestId = null;
      $('idleLockBtn').disabled = false;
      setMessage('Not confirmed on the phone. Try again.', true);
    } else if (r.status === 'expired') {
      clearInterval(S.poll);
      S.requestId = null;
      $('idleLockBtn').disabled = false;
      setMessage('The request timed out. Try again.', true);
    }
  } catch (err) {
    if (err?.status === 404) {
      clearInterval(S.poll);
      S.requestId = null;
      $('idleLockBtn').disabled = false;
      setMessage('The request is gone. Try again.', true);
    }
    // A network error: keep waiting; the phone may just be asleep for a moment.
  }
}

async function requestUnlock() {
  $('idleLockBtn').disabled = true;
  setMessage('Asking your phone…');
  try {
    const r = await sendJSON('/api/lock/unlock', {});
    S.requestId = r.requestId;
    setMessage('Check your phone: confirm it’s you with your fingerprint, face or screen lock.');
    clearInterval(S.poll);
    S.poll = setInterval(checkStatus, POLL_MS);
  } catch (err) {
    $('idleLockBtn').disabled = false;
    if (err?.status === 429) setMessage('Wait a moment, then try again.', true);
    else if (err?.status === 409) { // the phone says this browser is not locked (or was unlocked meanwhile)
      const done = S.onUnlocked;
      hide();
      if (done) await done();
    } else setMessage("Couldn't reach your phone.", true);
  }
}

/**
 * @param {object} o
 * @param {() => Promise<void>} o.onUnlocked called after the phone approved: reload the session and carry on
 * @param {() => boolean} o.watching true while the user is watching the phone's screen in the Screen view
 */
export function initIdleLock({ onUnlocked, watching }) {
  S.onUnlocked = onUnlocked;
  S.watching = watching || (() => false);
  $('idleLockBtn').addEventListener('click', requestUnlock);
  EVENTS.forEach((ev) => document.addEventListener(ev, onUserActivity, { passive: true, capture: true }));
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible' || !S.idleMs || S.locked) return;
    // A background tab's timers are slowed down: ask the phone right away whether it locked us meanwhile.
    getJSON('/api/lock/status').then((r) => { if (r.locked) showIdleLock(); }).catch(() => {});
  });
  onIdleLocked(() => showIdleLock());
  S.timer = setInterval(tick, 1000);
}

/** From /api/session: how long the phone lets this browser sit idle (0 = never lock). */
export function setIdleTimeout(ms) {
  S.idleMs = ms > 0 ? ms : 0;
  S.lastActive = Date.now();
}
