// The laptop pairing page. It talks to the owner's Apps Script (the pairing back end) and never to the phone
// until the "Open my phone" link is clicked.
import { CONFIG } from './config.js';
import { isScriptUrl, phoneLink, cleanPin } from './pair-lib.js';

const STORE = 'r3u.pairing.browserKey';
let memoryKey = '';
const $ = (id) => document.getElementById(id);

function load() { try { return localStorage.getItem(STORE) || memoryKey; } catch { return memoryKey; } }
function save(key) { memoryKey = key; try { localStorage.setItem(STORE, key); return true; } catch { return false; } }
function forget() { memoryKey = ''; try { localStorage.removeItem(STORE); } catch { /* ignore */ } }

function show(name) {
  for (const id of ['pairView', 'findView', 'openView', 'errView']) $(id).hidden = id !== name;
}
function pill(text, ok) { $('pill').textContent = text; $('pill').className = 'pill' + (ok ? ' ok' : ''); }
function fail(title, text) { $('errTitle').textContent = title; $('errText').textContent = text; show('errView'); }

const CALL_TIMEOUT_MS = 20000;

/** Posts one action to the pairing script. text/plain keeps it a simple request, so no preflight is needed. */
async function call(body) {
  if (!isScriptUrl(CONFIG.pairingUrl)) return { ok: false, error: 'not_configured' };
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), CALL_TIMEOUT_MS);
  try {
    const res = await fetch(CONFIG.pairingUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'text/plain;charset=utf-8' },
      body: JSON.stringify(body),
      credentials: 'omit',
      cache: 'no-store',
      signal: ctl.signal,
    });
    return await res.json();
  } catch {
    return { ok: false, error: ctl.signal.aborted ? 'timeout' : 'network' };
  } finally {
    clearTimeout(timer);
  }
}

/** True when a request to the address gets an answer at all (the body is opaque, which is fine). */
async function reachable(url) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), 8000);
  try {
    await fetch(url, { mode: 'no-cors', cache: 'no-store', credentials: 'omit', signal: ctl.signal });
    return true;
  } catch {
    return false;
  } finally {
    clearTimeout(timer);
  }
}

/** Says which of the two Google addresses the pairing service needs this computer cannot reach. */
async function explainNetwork(timedOut) {
  const [a, b] = await Promise.all([
    reachable('https://script.google.com/robots.txt'),
    reachable('https://script.googleusercontent.com/robots.txt'),
  ]);
  const mark = (ok) => (ok ? 'reachable' : 'NOT reachable');
  return (timedOut ? 'The pairing service did not answer within 20 seconds. ' : 'Could not reach the pairing service. ') +
    `script.google.com: ${mark(a)}. script.googleusercontent.com: ${mark(b)}. ` +
    (a && b
      ? 'Both answer, so an extension, VPN or security tool may be holding the request. Try another browser, then try again.'
      : 'This network or a security tool is blocking Google’s script service. Try another network, such as your phone’s hotspot.');
}

async function find() {
  const key = load();
  if (!key) { pill('Not paired', false); show('pairView'); return; }
  show('findView');
  const res = await call({ action: 'lookup', browserKey: key });
  if (res.ok) {
    const link = phoneLink(res.address, res.port, key);
    if (!link) { fail('Unexpected phone address', 'The pairing service returned an address that is not on a home network.'); return; }
    pill('Paired', true);
    $('phoneName').textContent = res.name;
    $('phoneSeen').textContent = 'Last seen ' + new Date(res.lastSeen).toLocaleString();
    $('openLink').href = link;
    $('note').textContent = 'Phone and laptop must be on the same Wi-Fi or hotspot, with the app running.';
    show('openView');
  } else if (res.error === 'not_paired') {
    forget(); pill('Not paired', false); show('pairView');
  } else if (res.error === 'not_configured') {
    fail('Pairing is not set up', 'This site was published without the pairing service address.');
  } else {
    fail('Could not look up your phone', 'Check your internet connection and try again.');
  }
}

$('pairBtn').onclick = async () => {
  $('pairErr').textContent = '';
  const pin = cleanPin($('pin').value);
  if (!pin) { $('pairErr').textContent = 'Enter the 6 digits shown on your phone.'; return; }
  $('pairBtn').disabled = true;
  const res = await call({ action: 'pair', pin, label: $('label').value });
  $('pairBtn').disabled = false;
  if (res.ok) {
    const stored = save(res.browserKey);
    await find();
    if (!stored) $('note').textContent = 'This browser blocked saving, so you will need to pair again next time.';
  } else if (res.error === 'too_many_attempts') {
    $('pairErr').textContent = 'Too many wrong tries. Wait ten minutes, then try again.';
  } else if (res.error === 'wrong_pin') {
    $('pairErr').textContent = 'That PIN is wrong or has expired. Tap Activate pairing again on the phone.';
  } else if (res.error === 'not_configured') {
    $('pairErr').textContent = 'Pairing is not set up on this site yet.';
  } else if (res.error === 'network' || res.error === 'timeout') {
    $('pairErr').textContent = 'Checking the connection…';
    $('pairErr').textContent = await explainNetwork(res.error === 'timeout');
  } else {
    $('pairErr').textContent = `The pairing service answered with an error (${String(res.error || 'unknown').slice(0, 40)}). Wait a few seconds and try again.`;
  }
};

$('pin').addEventListener('keydown', (e) => { if (e.key === 'Enter') $('pairBtn').click(); });

$('unpairBtn').onclick = async () => {
  const key = load();
  forget();
  await call({ action: 'unpair', browserKey: key });
  pill('Not paired', false);
  show('pairView');
};
$('retryBtn').onclick = find;

find();
