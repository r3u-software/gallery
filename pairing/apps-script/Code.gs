/**
 * R3U | Phone Link: pairing service.
 *
 * Bound to a Google Sheet (open the Sheet, Extensions > Apps Script) so the Sheet and the script live together
 * in one Drive folder. The Sheet keeps two tabs, "Phones" and "Browsers", created on first use.
 *
 * The phone calls doPost (JSON, with the shared secret). The laptop page lives on the project's GitHub Pages site
 * (landing/pair.html) and calls doPost too, with the actions pair / lookup / unpair. Those need no shared secret:
 * the PIN or the browser key is the credential. This script is only the back end; it serves no page.
 *
 * Keys and PINs are stored hashed. A browser key is 256 random bits, so its hash is a plain SHA-256 that the
 * phone can compute too. A PIN is short, so it is salted, expires after PIN_MINUTES, and guesses are limited.
 *
 * SECRET lives in Project Settings > Script properties (PAIRING_SECRET). Never put it in this file.
 * See pairing/apps-script/README.md for setup.
 */

var PIN_MINUTES = 5;
var MAX_PIN_FAILURES = 5;
var FAILURE_WINDOW_SECONDS = 600;

var COLUMNS = {
  Phones: ['deviceId', 'name', 'address', 'port', 'lastSeen', 'deviceKeyHash', 'pinHash', 'pinExpires'],
  Browsers: ['keyHash', 'deviceId', 'label', 'pairedAt', 'lastUsed', 'status'],
};

// ---------------------------------------------------------------- entry points

function doGet() {
  return ContentService.createTextOutput('R3U | Phone Link pairing service. Open the pairing page on your GitHub Pages site.');
}

function doPost(e) {
  try {
    var req = JSON.parse(e.postData.contents);
    var fromBrowser = browserAction(req);
    if (fromBrowser) return reply(fromBrowser);
    var secret = props().getProperty('PAIRING_SECRET') || '';
    if (secret.length < 12) return reply({ ok: false, error: 'set_secret' });
    if (!sameText(String(req.secret || ''), secret)) return reply({ ok: false, error: 'unauthorized' });
    return reply(locked(function () { return dispatch(req); }));
  } catch (err) {
    return reply({ ok: false, error: 'bad_request' });
  }
}

/** Actions the laptop page may call without the shared secret. Returns null for any other action. */
function browserAction(req) {
  switch (req.action) {
    case 'pair': return pairBrowser(req.pin, req.label);
    case 'lookup': return lookupPhone(req.browserKey);
    case 'unpair': return unpairSelf(req.browserKey);
    default: return null;
  }
}

function dispatch(req) {
  switch (req.action) {
    case 'ping': return { ok: true };
    case 'register': return register(req);
    case 'newPin': return newPin(req);
    case 'listBrowsers': return listBrowsers(req);
    case 'unpairBrowser': return unpairBrowser(req);
    default: return { ok: false, error: 'unknown_action' };
  }
}

// ---------------------------------------------------------------- phone actions

/** First call creates the phone and returns its device key once. Later calls must present that key. */
function register(req) {
  var deviceId = cleanId(req.deviceId);
  if (!deviceId) return { ok: false, error: 'bad_device' };
  var address = cleanAddress(req.address);
  var port = parseInt(req.port, 10);
  if (!address || !(port > 0 && port < 65536)) return { ok: false, error: 'bad_address' };
  var name = cleanText(req.name, 60) || 'Phone';

  var found = findRow('Phones', 'deviceId', deviceId);
  var now = new Date().toISOString();
  if (!found) {
    var deviceKey = newKey();
    appendRow('Phones', { deviceId: deviceId, name: name, address: address, port: port, lastSeen: now, deviceKeyHash: hashKey(deviceKey), pinHash: '', pinExpires: '' });
    return { ok: true, deviceKey: deviceKey };
  }
  if (!sameText(hashKey(String(req.deviceKey || '')), String(found.row.deviceKeyHash))) return { ok: false, error: 'bad_device_key' };
  updateRow('Phones', found.index, { name: name, address: address, port: port, lastSeen: now });
  return { ok: true };
}

function newPin(req) {
  var phone = authPhone(req);
  if (!phone) return { ok: false, error: 'bad_device_key' };
  var taken = {};
  readRows('Phones').forEach(function (r) { if (r.row.pinHash && Number(r.row.pinExpires) > Date.now()) taken[String(r.row.pinHash)] = true; });
  var pin, pinHash, tries = 0;
  do {
    pin = ('000000' + Math.floor(Math.random() * 1000000)).slice(-6);
    pinHash = hashPin(pin);
    tries++;
  } while (taken[pinHash] && tries < 20);
  if (taken[pinHash]) return { ok: false, error: 'try_again' };
  updateRow('Phones', phone.index, { pinHash: pinHash, pinExpires: Date.now() + PIN_MINUTES * 60000 });
  return { ok: true, pin: pin, expiresInSec: PIN_MINUTES * 60 };
}

function listBrowsers(req) {
  var phone = authPhone(req);
  if (!phone) return { ok: false, error: 'bad_device_key' };
  var out = [];
  readRows('Browsers').forEach(function (r) {
    if (String(r.row.deviceId) === String(phone.row.deviceId) && r.row.status === 'active') {
      out.push({ keyHash: String(r.row.keyHash), label: String(r.row.label), pairedAt: String(r.row.pairedAt), lastUsed: String(r.row.lastUsed) });
    }
  });
  return { ok: true, browsers: out };
}

function unpairBrowser(req) {
  var phone = authPhone(req);
  if (!phone) return { ok: false, error: 'bad_device_key' };
  var found = findRow('Browsers', 'keyHash', String(req.keyHash || '').toLowerCase());
  if (!found || String(found.row.deviceId) !== String(phone.row.deviceId)) return { ok: false, error: 'not_found' };
  updateRow('Browsers', found.index, { status: 'unpaired' });
  return { ok: true };
}

function authPhone(req) {
  var found = findRow('Phones', 'deviceId', cleanId(req.deviceId));
  if (!found) return null;
  if (!sameText(hashKey(String(req.deviceKey || '')), String(found.row.deviceKeyHash))) return null;
  return found;
}

// ---------------------------------------------------------------- browser actions (called from the GitHub Pages page)

/** Trades a PIN for a browser key. The key is returned once and only its hash is kept. */
function pairBrowser(pin, label) {
  return locked(function () {
    var cache = CacheService.getScriptCache();
    var failures = Number(cache.get('pinFailures') || 0);
    if (failures >= MAX_PIN_FAILURES) return { ok: false, error: 'too_many_attempts' };

    var pinHash = hashPin(String(pin || '').replace(/\s+/g, ''));
    var match = null;
    readRows('Phones').forEach(function (r) {
      if (!match && r.row.pinHash && sameText(String(r.row.pinHash), pinHash) && Number(r.row.pinExpires) > Date.now()) match = r;
    });
    if (!match) {
      cache.put('pinFailures', String(failures + 1), FAILURE_WINDOW_SECONDS);
      return { ok: false, error: 'wrong_pin' };
    }
    cache.remove('pinFailures');
    updateRow('Phones', match.index, { pinHash: '', pinExpires: '' });

    var key = newKey();
    var now = new Date().toISOString();
    appendRow('Browsers', { keyHash: hashKey(key), deviceId: match.row.deviceId, label: cleanText(label, 40) || 'Browser', pairedAt: now, lastUsed: now, status: 'active' });
    return { ok: true, browserKey: key, phoneName: String(match.row.name) };
  });
}

/** Finds the phone a browser key is paired with. */
function lookupPhone(browserKey) {
  return locked(function () {
    var found = findRow('Browsers', 'keyHash', hashKey(String(browserKey || '')));
    if (!found || found.row.status !== 'active') return { ok: false, error: 'not_paired' };
    var phone = findRow('Phones', 'deviceId', String(found.row.deviceId));
    if (!phone) return { ok: false, error: 'phone_missing' };
    updateRow('Browsers', found.index, { lastUsed: new Date().toISOString() });
    return { ok: true, name: String(phone.row.name), address: String(phone.row.address), port: Number(phone.row.port), lastSeen: String(phone.row.lastSeen) };
  });
}

function unpairSelf(browserKey) {
  return locked(function () {
    var found = findRow('Browsers', 'keyHash', hashKey(String(browserKey || '')));
    if (!found) return { ok: true };
    updateRow('Browsers', found.index, { status: 'unpaired' });
    return { ok: true };
  });
}

// ---------------------------------------------------------------- sheet helpers

function sheet(name) {
  var book = SpreadsheetApp.getActiveSpreadsheet();
  var tab = book.getSheetByName(name);
  if (!tab) {
    tab = book.insertSheet(name);
    tab.getRange(1, 1, 1, COLUMNS[name].length).setValues([COLUMNS[name]]);
    tab.setFrozenRows(1);
  }
  return tab;
}

/** Every data row as { index: 1-based sheet row, row: { column: value } }. */
function readRows(name) {
  var values = sheet(name).getDataRange().getValues();
  var cols = COLUMNS[name];
  var out = [];
  for (var i = 1; i < values.length; i++) {
    var row = {};
    for (var c = 0; c < cols.length; c++) row[cols[c]] = values[i][c];
    out.push({ index: i + 1, row: row });
  }
  return out;
}

function findRow(name, column, value) {
  var rows = readRows(name);
  for (var i = 0; i < rows.length; i++) {
    if (String(rows[i].row[column]) === String(value) && String(value) !== '') return rows[i];
  }
  return null;
}

function appendRow(name, obj) {
  sheet(name).appendRow(COLUMNS[name].map(function (c) { return obj[c] === undefined ? '' : obj[c]; }));
}

function updateRow(name, index, changes) {
  var tab = sheet(name);
  var cols = COLUMNS[name];
  Object.keys(changes).forEach(function (key) {
    var c = cols.indexOf(key);
    if (c >= 0) tab.getRange(index, c + 1).setValue(changes[key]);
  });
}

// ---------------------------------------------------------------- small helpers

function locked(fn) {
  var lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try { return fn(); } finally { lock.releaseLock(); }
}

function props() { return PropertiesService.getScriptProperties(); }

function salt() {
  var value = props().getProperty('PIN_SALT');
  if (!value) {
    value = newKey();
    props().setProperty('PIN_SALT', value);
  }
  return value;
}

function newKey() { return (Utilities.getUuid() + Utilities.getUuid()).replace(/-/g, ''); }

function sha256Hex(text) {
  var bytes = Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, text, Utilities.Charset.UTF_8);
  return bytes.map(function (b) { return ('0' + (b & 0xff).toString(16)).slice(-2); }).join('');
}

/** Same function the phone uses: plain SHA-256 hex of the key. */
function hashKey(key) { return sha256Hex(key); }

function hashPin(pin) { return sha256Hex(salt() + ':' + pin); }

function cleanId(value) {
  var text = String(value || '');
  return /^[A-Za-z0-9-]{16,64}$/.test(text) ? text : '';
}

function cleanAddress(value) {
  var text = String(value || '');
  return /^(\d{1,3}\.){3}\d{1,3}$/.test(text) ? text : '';
}

function cleanText(value, max) {
  return String(value || '').replace(/[\u0000-\u001f<>]/g, '').trim().slice(0, max);
}

function sameText(a, b) {
  if (a.length !== b.length) return false;
  var diff = 0;
  for (var i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function reply(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
