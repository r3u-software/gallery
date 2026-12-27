// Runs Code.gs against in-memory stand-ins for the Apps Script services. Run: node --test pairing/apps-script
import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const source = readFileSync(fileURLToPath(new URL('./Code.gs', import.meta.url)), 'utf8');
const SECRET = 'test-secret-long-enough';

function makeTab(name) {
  const rows = [];
  return {
    name,
    rows,
    getDataRange: () => ({ getValues: () => rows.map((r) => r.slice()) }),
    getRange: (row, col, nr = 1, nc = 1) => ({
      setValues: (values) => { for (let i = 0; i < nr; i++) { rows[row - 1 + i] = rows[row - 1 + i] || []; for (let j = 0; j < nc; j++) rows[row - 1 + i][col - 1 + j] = values[i][j]; } },
      setValue: (v) => { rows[row - 1] = rows[row - 1] || []; rows[row - 1][col - 1] = v; },
    }),
    setFrozenRows: () => {},
    appendRow: (values) => { rows.push(values.slice()); },
  };
}

function world() {
  const tabs = {};
  const store = new Map();
  const cache = new Map();
  const state = { script: { PAIRING_SECRET: SECRET } };
  const ctx = {
    console,
    Date,
    Math,
    JSON,
    Number,
    String,
    parseInt,
    Object,
    Utilities: {
      getUuid: () => randomUUID(),
      computeDigest: (_alg, text) => [...createHash('sha256').update(text, 'utf8').digest()].map((b) => (b > 127 ? b - 256 : b)),
      DigestAlgorithm: { SHA_256: 'sha256' },
      Charset: { UTF_8: 'utf8' },
    },
    SpreadsheetApp: {
      getActiveSpreadsheet: () => ({
        getSheetByName: (n) => tabs[n] || null,
        insertSheet: (n) => (tabs[n] = makeTab(n)),
      }),
    },
    LockService: { getScriptLock: () => ({ waitLock: () => {}, releaseLock: () => {} }) },
    CacheService: { getScriptCache: () => ({ get: (k) => cache.get(k) ?? null, put: (k, v) => cache.set(k, v), remove: (k) => cache.delete(k) }) },
    PropertiesService: { getScriptProperties: () => ({ getProperty: (k) => state.script[k] ?? null, setProperty: (k, v) => { state.script[k] = v; } }) },
    ContentService: { createTextOutput: (t) => ({ text: t, setMimeType() { return this; } }), MimeType: { JSON: 'json' } },
  };
  vm.createContext(ctx);
  vm.runInContext(source, ctx);
  const post = (body) => JSON.parse(ctx.doPost({ postData: { contents: JSON.stringify({ secret: SECRET, ...body }) } }).text);
  // What the GitHub Pages page sends: no shared secret.
  const web = (body) => JSON.parse(ctx.doPost({ postData: { contents: JSON.stringify(body) } }).text);
  return { ctx, tabs, cache, state, store, post, web };
}

const deviceId = 'device-0123456789abcdef';
const base = { deviceId, name: 'My phone', address: '192.168.1.20', port: 8080 };

test('wrong secret and bad json are refused', () => {
  const w = world();
  const bad = JSON.parse(w.ctx.doPost({ postData: { contents: JSON.stringify({ secret: 'nope-nope-nope-nope', action: 'ping' }) } }).text);
  assert.equal(bad.error, 'unauthorized');
  assert.equal(JSON.parse(w.ctx.doPost({ postData: { contents: 'not json' } }).text).error, 'bad_request');
  w.state.script.PAIRING_SECRET = 'short';
  assert.equal(JSON.parse(w.ctx.doPost({ postData: { contents: JSON.stringify({ secret: 'short', action: 'ping' }) } }).text).error, 'set_secret');
});

test('register creates a phone, returns its key once, then requires it', () => {
  const w = world();
  const first = w.post({ action: 'register', ...base });
  assert.ok(first.ok && first.deviceKey.length === 64);
  assert.equal(w.post({ action: 'register', ...base }).error, 'bad_device_key');
  assert.ok(w.post({ action: 'register', ...base, address: '192.168.1.99', deviceKey: first.deviceKey }).ok);
  const row = w.tabs.Phones.rows[1];
  assert.equal(row[2], '192.168.1.99');
  assert.notEqual(row[5], first.deviceKey); // only the hash is stored
  assert.equal(row[5], createHash('sha256').update(first.deviceKey).digest('hex'));
});

test('register rejects bad ids and addresses', () => {
  const w = world();
  assert.equal(w.post({ action: 'register', ...base, deviceId: 'x' }).error, 'bad_device');
  assert.equal(w.post({ action: 'register', ...base, address: 'evil.example' }).error, 'bad_address');
  assert.equal(w.post({ action: 'register', ...base, port: 70000 }).error, 'bad_address');
});

test('full pairing: pin, pair, lookup, list, unpair', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin, expiresInSec } = w.post({ action: 'newPin', deviceId, deviceKey });
  assert.match(pin, /^\d{6}$/);
  assert.equal(expiresInSec, 300);
  assert.notEqual(w.tabs.Phones.rows[1][6], pin); // the PIN is stored hashed

  const paired = w.ctx.pairBrowser(pin, 'Work laptop');
  assert.ok(paired.ok);
  assert.equal(paired.phoneName, 'My phone');
  assert.match(paired.browserKey, /^[0-9a-f]{64}$/);
  assert.equal(w.tabs.Phones.rows[1][6], ''); // the PIN is single use
  assert.equal(w.tabs.Browsers.rows[1][0], createHash('sha256').update(paired.browserKey).digest('hex'));

  const found = w.ctx.lookupPhone(paired.browserKey);
  assert.deepEqual({ ok: found.ok, address: found.address, port: found.port, name: found.name }, { ok: true, address: '192.168.1.20', port: 8080, name: 'My phone' });

  const listed = w.post({ action: 'listBrowsers', deviceId, deviceKey });
  assert.equal(listed.browsers.length, 1);
  assert.equal(listed.browsers[0].label, 'Work laptop');
  assert.equal(listed.browsers[0].keyHash, createHash('sha256').update(paired.browserKey).digest('hex'));

  assert.ok(w.post({ action: 'unpairBrowser', deviceId, deviceKey, keyHash: listed.browsers[0].keyHash }).ok);
  assert.equal(w.post({ action: 'listBrowsers', deviceId, deviceKey }).browsers.length, 0);
  assert.equal(w.ctx.lookupPhone(paired.browserKey).error, 'not_paired');
});

test('a browser can unpair itself', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey });
  const { browserKey } = w.ctx.pairBrowser(pin, '');
  assert.ok(w.ctx.unpairSelf(browserKey).ok);
  assert.equal(w.ctx.lookupPhone(browserKey).error, 'not_paired');
});

test('wrong and expired PINs fail, and guesses are limited', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey });
  const wrong = pin === '111111' ? '222222' : '111111';
  for (let i = 0; i < 5; i++) assert.equal(w.ctx.pairBrowser(wrong, '').error, 'wrong_pin');
  assert.equal(w.ctx.pairBrowser(pin, '').error, 'too_many_attempts'); // even the right PIN waits

  const w2 = world();
  const reg = w2.post({ action: 'register', ...base });
  const issued = w2.post({ action: 'newPin', deviceId, deviceKey: reg.deviceKey });
  w2.tabs.Phones.rows[1][7] = Date.now() - 1000; // force expiry
  assert.equal(w2.ctx.pairBrowser(issued.pin, '').error, 'wrong_pin');
});

test('phone actions need the device key', () => {
  const w = world();
  w.post({ action: 'register', ...base });
  assert.equal(w.post({ action: 'newPin', deviceId, deviceKey: 'wrong' }).error, 'bad_device_key');
  assert.equal(w.post({ action: 'listBrowsers', deviceId, deviceKey: '' }).error, 'bad_device_key');
  assert.equal(w.post({ action: 'unpairBrowser', deviceId, deviceKey: 'x', keyHash: 'abc' }).error, 'bad_device_key');
});

test('one phone cannot unpair another phone\'s browser', () => {
  const w = world();
  const a = w.post({ action: 'register', ...base });
  const otherId = 'other-device-0123456789';
  const b = w.post({ action: 'register', ...base, deviceId: otherId });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey: a.deviceKey });
  const { browserKey } = w.ctx.pairBrowser(pin, '');
  const hash = createHash('sha256').update(browserKey).digest('hex');
  assert.equal(w.post({ action: 'unpairBrowser', deviceId: otherId, deviceKey: b.deviceKey, keyHash: hash }).error, 'not_found');
  assert.ok(w.ctx.lookupPhone(browserKey).ok);
});

test('labels are cleaned', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey });
  w.ctx.pairBrowser(pin, '<b>Laptop</b>\n');
  assert.equal(w.tabs.Browsers.rows[1][2], 'bLaptop/b');
});

test('the web page can pair, look up and unpair through doPost without the shared secret', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey });
  const paired = w.web({ action: 'pair', pin, label: 'Laptop' });
  assert.ok(paired.ok && /^[0-9a-f]{64}$/.test(paired.browserKey));
  const found = w.web({ action: 'lookup', browserKey: paired.browserKey });
  assert.deepEqual({ ok: found.ok, address: found.address, port: found.port }, { ok: true, address: '192.168.1.20', port: 8080 });
  assert.ok(w.web({ action: 'unpair', browserKey: paired.browserKey }).ok);
  assert.equal(w.web({ action: 'lookup', browserKey: paired.browserKey }).error, 'not_paired');
});

test('phone actions still need the shared secret, even with a valid device key', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  assert.equal(w.web({ action: 'newPin', deviceId, deviceKey }).error, 'unauthorized');
  assert.equal(w.web({ action: 'listBrowsers', deviceId, deviceKey }).error, 'unauthorized');
  assert.equal(w.web({ action: 'register', ...base }).error, 'unauthorized');
});

test('web pairing guesses are limited and the lock also blocks the right PIN', () => {
  const w = world();
  const { deviceKey } = w.post({ action: 'register', ...base });
  const { pin } = w.post({ action: 'newPin', deviceId, deviceKey });
  const wrong = pin === '111111' ? '222222' : '111111';
  for (let i = 0; i < 5; i++) assert.equal(w.web({ action: 'pair', pin: wrong }).error, 'wrong_pin');
  assert.equal(w.web({ action: 'pair', pin }).error, 'too_many_attempts');
});

test('doGet serves no page', () => {
  const w = world();
  assert.match(w.ctx.doGet().text, /pairing service/);
});
