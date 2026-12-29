// Ask AI: search the phone's photos by what is in them and the text written on them.
// The analysis runs on the phone (on-device models); this page only sends a few words to the phone and shows the
// photos it returns. It is search, not a chat: nothing is generated and nothing is answered in sentences.

import { getJSON, ApiError } from '../api.js';
import { dayKey } from '../layout.js';
import { Grid } from '../grid.js';
import { Viewer } from '../viewer.js';
import { el, svgIcon, plural, fmtCount, toast } from '../ui.js';
import { shell } from '../shell.js';

const $ = (id) => document.getElementById(id);

const SUGGESTIONS = ['Find my receipts', 'Photos of food', 'Screenshots with text'];

const S = {
  status: null,
  items: [],
  total: 0,
  terms: [],
  date: null,
  query: '',
  searched: '',
  loading: false,
  error: '',
  disabled: false,
  recent: [],
  seq: 0,
  timer: 0,
};

let grid;
let viewer;

const viewerHooks = {
  getItems: () => S.items,
  onClose: (idx) => { if (S.items[idx]) grid.focusIndex(idx); },
};

// ---------------------------------------------------------------- status banner

async function loadStatus() {
  try {
    S.status = await getJSON('/api/ai/status');
    S.disabled = false;
  } catch (err) {
    if (err instanceof ApiError && err.status === 403) S.disabled = true;
    else if (!(err instanceof ApiError)) return; // network trouble is reported globally
  }
  if (shell.active === app) renderBanner();
}

function renderBanner() {
  const box = $('aiBanner');
  box.replaceChildren();
  const s = S.status;
  if (S.disabled) {
    box.hidden = false;
    box.append(el('strong', null, 'Ask AI is off'), el('span', null, ' On the phone, open ATD Link, then Features, and switch on Ask AI photo search.'));
    return;
  }
  if (!s) { box.hidden = true; return; }
  const pending = s.indexed < s.total;
  const parts = [];
  if (pending) {
    const state = s.running ? 'working now' : s.waiting === 'charger' ? 'waiting for the phone to charge' : 'paused';
    const head = el('div', 'ai-line');
    head.append(
      el('strong', null, `Learning your photos: ${fmtCount(s.indexed)} of ${fmtCount(s.total)}`),
      el('span', 'muted', ` (${state}). Search works on what is analysed so far.`),
    );
    const bar = el('div', 'progress');
    const fill = el('div', 'bar');
    fill.style.width = `${s.total ? Math.round((100 * s.indexed) / s.total) : 0}%`;
    bar.setAttribute('role', 'progressbar');
    bar.setAttribute('aria-valuemin', '0');
    bar.setAttribute('aria-valuemax', String(s.total));
    bar.setAttribute('aria-valuenow', String(s.indexed));
    bar.append(fill);
    parts.push(head, bar);
  }
  if (s.skippedAlbums?.length) {
    parts.push(el('div', 'ai-line muted', `Not analysed: ${s.skippedAlbums.join(', ')}. You can change this in the phone app under Features.`));
  }
  box.hidden = parts.length === 0;
  box.append(...parts);
}

// ---------------------------------------------------------------- searching

async function run(q) {
  q = q.trim();
  if (!q) return;
  $('aiQuery').value = q;
  S.query = q;
  const seq = ++S.seq;
  S.loading = true;
  S.error = '';
  renderResults();
  try {
    const data = await getJSON(`/api/ai/search?${new URLSearchParams({ q })}`);
    if (seq !== S.seq) return;
    for (const it of data.items) it.day = dayKey(it.dateTaken);
    S.items = data.items;
    S.total = data.total;
    S.terms = data.terms || [];
    S.date = data.date || null;
    S.searched = q;
    S.recent = [q, ...S.recent.filter((r) => r !== q)].slice(0, 8);
  } catch (err) {
    if (seq !== S.seq) return;
    S.items = [];
    S.total = 0;
    S.searched = q;
    if (err instanceof ApiError && err.status === 403) {
      S.disabled = true;
      S.error = 'Ask AI is switched off on the phone.';
    } else if (err instanceof ApiError && [401, 423].includes(err.status)) {
      S.error = '';
    } else {
      S.error = "Couldn't search. Check that the app is still running on your phone.";
      if (!(err instanceof ApiError)) toast(S.error, { kind: 'error' });
    }
  } finally {
    if (seq === S.seq) {
      S.loading = false;
      renderResults();
      renderBanner();
      shell.refreshPane();
      shell.setInfo(app.statusInfo());
    }
  }
}

function explain() {
  const bits = [];
  if (S.terms.length) bits.push(`words: ${S.terms.join(', ')}`);
  if (S.date) bits.push(`date: ${S.date}`);
  return bits.length
    ? `Matched on ${bits.join(' · ')}. Photos that match more of your words come first.`
    : '';
}

function renderResults() {
  const note = $('aiNote');
  const empty = $('aiEmpty');
  const g = $('aiGrid');
  empty.hidden = true;
  if (S.loading) {
    note.textContent = 'Searching your phone…';
    return;
  }
  if (!S.searched) {
    note.textContent = '';
    grid.setItems([]);
    g.hidden = true;
    return;
  }
  g.hidden = false;
  grid.setItems(S.items);
  if (S.items.length) {
    const shown = S.items.length < S.total ? `Showing the best ${fmtCount(S.items.length)} of ${plural(S.total, 'match', 'matches')}. ` : `${plural(S.total, 'photo', 'photos')}. `;
    note.textContent = `${shown}${explain()}`;
    return;
  }
  note.textContent = '';
  empty.hidden = false;
  empty.replaceChildren();
  const pending = S.status && S.status.indexed < S.status.total;
  if (S.error) {
    empty.append(el('h3', null, 'Search did not work'), el('p', 'muted', S.error));
  } else if (!S.terms.length && !S.date) {
    empty.append(el('h3', null, 'Try a few more words'), el('p', 'muted', 'Words like “photos”, “my” and “find” are ignored. Try “receipts”, “food”, “beach”, or add a month like “March” or a word like “yesterday”.'));
  } else {
    empty.append(
      el('h3', null, 'No photos matched'),
      el('p', 'muted', pending
        ? `The phone has analysed ${fmtCount(S.status.indexed)} of ${fmtCount(S.status.total)} photos so far, so try again later or use other words. ${explain()}`
        : `Try other words, a related word, or leave out the date. ${explain()}`),
    );
  }
}

function renderChips() {
  const box = $('aiChips');
  box.replaceChildren();
  for (const text of SUGGESTIONS) {
    const b = el('button', 'chip', text);
    b.type = 'button';
    b.addEventListener('click', () => run(text));
    box.append(b);
  }
}

// ---------------------------------------------------------------- the app

export const app = {
  id: 'ai',
  label: 'Ask AI',
  icon: 'sparkle',
  feature: 'ai',
  paneTitle: 'Ask AI',
  searchPlaceholder: 'Ask about your photos',

  mount() {
    grid = new Grid($('aiGrid'), {
      onActivate: ({ idx }) => { if (idx !== undefined) viewer.open(idx, viewerHooks); },
      onSelectRange: () => {},
    }, $('contentArea'));
    grid.flat = true; // ranked by relevance, so no date headers
    viewer = Viewer.shared();
    renderChips();
    $('aiForm').addEventListener('submit', (e) => {
      e.preventDefault();
      run($('aiQuery').value);
    });
    $('aiGrid').hidden = true;
  },

  show() {
    loadStatus();
    clearInterval(S.timer);
    S.timer = setInterval(loadStatus, 5000);
    grid.schedule();
    grid.relayout();
    setTimeout(() => $('aiQuery')?.focus({ preventScroll: true }), 0);
  },

  hide() {
    clearInterval(S.timer);
  },

  refresh() {
    loadStatus();
    if (S.searched) run(S.searched);
  },

  renderPane(c) {
    c.append(el('div', 'psec', 'Try asking'));
    for (const text of SUGGESTIONS) c.append(paneItem(text));
    if (S.recent.length) {
      c.append(el('div', 'psec', 'Recent'));
      for (const text of S.recent) c.append(paneItem(text));
    }
    c.append(el('div', 'psec', 'How it works'));
    c.append(el('div', 'pane-note', 'The phone looks at each photo once, with models built into the app, and remembers a few labels and any text it can read. Your words are matched against those, plus months, years, “today” and “yesterday”. Nothing leaves the phone.'));
    c.append(el('div', 'pane-note', 'This is search, not a chat. It will not answer questions or describe photos.'));
  },

  commands() {
    return [
      { label: 'Search', items: [{ type: 'btn', label: 'Search again', icon: 'search', disabled: !S.searched, run: () => run(S.searched) }] },
      { label: 'Data', items: [{ type: 'btn', label: 'Refresh', icon: 'refresh', run: () => app.refresh() }] },
    ];
  },

  search(q) {
    if (q.length >= 2) run(q);
  },

  statusInfo() {
    if (S.disabled) return 'Ask AI is off';
    const s = S.status;
    const prog = s ? ` · analysed ${fmtCount(s.indexed)} of ${fmtCount(s.total)}` : '';
    return S.searched ? `${plural(S.items.length, 'photo', 'photos')} found${prog}` : `Ask AI${prog}`;
  },
};

function paneItem(text) {
  const b = el('button', 'pitem');
  b.type = 'button';
  const t = el('span', 'athumb soft');
  t.append(svgIcon('search'));
  b.append(t, el('span', 'pname', text));
  b.addEventListener('click', () => run(text));
  return b;
}
