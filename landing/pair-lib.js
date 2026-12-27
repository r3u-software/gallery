// Pure helpers for pair.html, kept apart so they can be tested without a browser.
import { isPrivateIPv4 } from './validate.js';

const SCRIPT_URL = /^https:\/\/script\.google\.com\/macros\/s\/[A-Za-z0-9_-]+\/exec$/;
const KEY = /^[0-9a-f]{32,128}$/;

/** True for a deployed Apps Script web app address (https://script.google.com/macros/s/<id>/exec). */
export function isScriptUrl(text) {
  return SCRIPT_URL.test(String(text || ''));
}

/**
 * The address that opens the phone and hands it the browser key in the URL fragment (a fragment is never
 * sent over the network). The phone's address comes from the pairing service, so it is checked here: only a
 * private IPv4 address and a real port are accepted. Returns null for anything else.
 */
export function phoneLink(address, port, key) {
  const p = Number(port);
  if (!isPrivateIPv4(String(address || ''))) return null;
  if (!Number.isInteger(p) || p < 1 || p > 65535) return null;
  if (!KEY.test(String(key || ''))) return null;
  return `http://${address}:${p}/pair#k=${key}`;
}

/** Six digits, with spaces ignored. Returns the digits, or null. */
export function cleanPin(text) {
  const digits = String(text || '').replace(/\s+/g, '');
  return /^\d{6}$/.test(digits) ? digits : null;
}
