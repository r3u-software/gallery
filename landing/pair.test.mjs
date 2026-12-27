import test from 'node:test';
import assert from 'node:assert/strict';
import { isScriptUrl, phoneLink, cleanPin } from './pair-lib.js';

const key = 'a'.repeat(64);

test('only a deployed web app address is accepted', () => {
  assert.ok(isScriptUrl('https://script.google.com/macros/s/AKfycbz_abc-123/exec'));
  assert.ok(!isScriptUrl('http://script.google.com/macros/s/AKfycbz/exec'));
  assert.ok(!isScriptUrl('https://evil.example/macros/s/AKfycbz/exec'));
  assert.ok(!isScriptUrl('https://script.google.com/macros/s/AKfycbz/dev'));
  assert.ok(!isScriptUrl(''));
});

test('the phone link needs a private address, a port and a real key', () => {
  assert.equal(phoneLink('192.168.43.1', 8080, key), `http://192.168.43.1:8080/pair#k=${key}`);
  assert.equal(phoneLink('172.20.243.5', '8081', key), `http://172.20.243.5:8081/pair#k=${key}`);
  assert.equal(phoneLink('8.8.8.8', 8080, key), null);
  assert.equal(phoneLink('evil.example', 8080, key), null);
  assert.equal(phoneLink('192.168.1.5', 0, key), null);
  assert.equal(phoneLink('192.168.1.5', 70000, key), null);
  assert.equal(phoneLink('192.168.1.5', 8080, 'short'), null);
  assert.equal(phoneLink('192.168.1.5', 8080, 'x'.repeat(64)), null);
});

test('the PIN is six digits and spaces are ignored', () => {
  assert.equal(cleanPin('123 456'), '123456');
  assert.equal(cleanPin('12345'), null);
  assert.equal(cleanPin('12345a'), null);
});
