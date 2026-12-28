// Screen: a live, view-only picture of the phone screen. Sharing is started and stopped on the phone itself.

import { getJSON } from '../api.js';
import { el } from '../ui.js';
import { shell } from '../shell.js';
import { control } from './mirror-control.js';

const $ = (id) => document.getElementById(id);

const S = { timer: 0, active: false, streaming: false };

function showOff() {
  const img = $('mirrorImg');
  img.removeAttribute('src');
  img.hidden = true;
  $('mirrorOff').hidden = false;
  S.streaming = false;
}

function setActive(on) {
  const changed = on !== S.active;
  S.active = on;
  if (on) {
    const img = $('mirrorImg');
    if (!S.streaming) {
      img.src = `/api/mirror/stream?${Date.now()}`;
      S.streaming = true;
    }
    img.hidden = false;
    $('mirrorOff').hidden = true;
  } else if (S.streaming || changed) {
    showOff();
  }
  if (changed && shell.active === app) shell.refreshRibbon();
}

async function poll() {
  try {
    const s = await getJSON('/api/mirror/status');
    setActive(!!s.active);
    control.sync(!!s.control);
  } catch {
    setActive(false);
    control.sync(false);
  }
}

function reconnect() {
  S.active = false;
  showOff();
  poll();
}

export const app = {
  id: 'mirror',
  label: 'Screen',
  icon: 'screen',
  feature: 'mirror',
  paneTitle: 'Screen',
  searchPlaceholder: 'Search',

  mount() {
    control.attach($('mirrorImg'), () => { if (shell.active === app) shell.refreshRibbon(); });
    // The stream ends when the phone stops sharing or the connection drops: show the "not running" card.
    $('mirrorImg').addEventListener('error', () => {
      S.active = false;
      showOff();
    });
  },

  async show() {
    await poll();
    S.timer = setInterval(poll, 2000);
  },

  hide() {
    clearInterval(S.timer);
    control.off();
    S.active = false;
    showOff();
  },

  refresh: reconnect,

  renderPane(c) {
    c.append(el('div', 'pane-note', 'View only. You start and stop sharing on the phone, and Android shows it is sharing.'));
  },

  commands() {
    return [
      {
        label: 'View',
        items: [{ type: 'btn', label: 'Full screen', icon: 'zoomin', disabled: !S.active, run: () => $('mirrorImg').requestFullscreen?.() }],
      },
      {
        label: 'Control',
        items: [{ type: 'btn', label: 'Control', icon: 'screen', disabled: !S.active, selected: control.isOn(), title: 'Tap, swipe and type on the phone from this computer', run: () => control.toggle() }],
      },
      { label: 'Data', items: [{ type: 'btn', label: 'Reconnect', icon: 'refresh', run: reconnect }] },
    ];
  },

  statusInfo() {
    return S.active ? 'Sharing the phone screen' : 'Screen mirror is off on the phone';
  },
};
