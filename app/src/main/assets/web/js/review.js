// Swipe review: look at photos one at a time. Swipe (or drag) left = keep, right = mark for trash.
// Nothing is deleted until Finish is confirmed, and that goes through the normal trash flow
// (browser confirm, then Android's own dialog on the phone). Kept photos are remembered in this
// browser so the next review of the same album skips them.

import { fullUrl, thumbUrl } from './api.js';
import { confirmDialog, plural, toast } from './ui.js';

const KEPT_KEY = 'r3u.review.kept';
const KEPT_MAX = 50000;
const THRESHOLD = 110;

function loadKept() {
  try {
    return new Set(JSON.parse(localStorage.getItem(KEPT_KEY) || '[]'));
  } catch {
    return new Set();
  }
}

function saveKept(set) {
  try {
    localStorage.setItem(KEPT_KEY, JSON.stringify([...set].slice(-KEPT_MAX)));
  } catch { /* storage full or blocked: the review still works, it just won't remember */ }
}

export class Review {
  /**
   * @param {{ getItems(): object[], trash(ids:number[]): Promise<boolean>, onClose(): void }} hooks
   *   trash() runs the normal confirm + phone flow and resolves true only when the photos were moved.
   */
  constructor(hooks) {
    this.hooks = hooks;
    const $ = (id) => document.getElementById(id);
    this.root = $('review');
    this.stage = $('rvStage');
    this.card = $('rvCard');
    this.img = $('rvImg');
    this.nameEl = $('rvName');
    this.posEl = $('rvPos');
    this.statsEl = $('rvStats');
    this.finishBtn = $('rvFinish');
    this.undoBtn = $('rvUndo');
    this.noBtn = $('rvNo');
    this.yesBtn = $('rvYes');
    this.doneBox = $('rvDone');
    this.doneText = $('rvDoneText');
    this.badgeNo = this.card.querySelector('.rv-no');
    this.badgeYes = this.card.querySelector('.rv-yes');

    this.isOpen = false;
    this.queue = [];
    this.pos = 0;
    this.trashIds = [];
    this.keptNow = 0;
    this.history = [];
    this.kept = loadKept();
    this.drag = null;
    this.busy = false;
    this.token = 0;

    this.bind();
  }

  bind() {
    document.getElementById('rvClose').addEventListener('click', () => this.requestClose());
    this.finishBtn.addEventListener('click', () => this.finish());
    this.undoBtn.addEventListener('click', () => this.undo());
    this.noBtn.addEventListener('click', () => this.decide('trash'));
    this.yesBtn.addEventListener('click', () => this.decide('keep'));
    document.getElementById('rvDoneClose').addEventListener('click', () => this.close());

    this.stage.addEventListener('pointerdown', (e) => this.onDown(e));
    this.stage.addEventListener('pointermove', (e) => this.onMove(e));
    this.stage.addEventListener('pointerup', (e) => this.onUp(e));
    this.stage.addEventListener('pointercancel', (e) => this.onUp(e, true));
    document.addEventListener('keydown', (e) => this.onKey(e));
  }

  // ------------------------------------------------------------ open / close

  /** @param {object[]} [items] review exactly these photos (e.g. likely duplicates), even ones kept earlier. */
  open(items) {
    const fresh = items ? [...items] : this.hooks.getItems().filter((p) => !this.kept.has(p.id));
    if (!fresh.length) {
      toast('Nothing left to review here. Every photo in this view was already kept.');
      return;
    }
    this.queue = fresh;
    this.pos = 0;
    this.trashIds = [];
    this.keptNow = 0;
    this.history = [];
    this.isOpen = true;
    this.root.hidden = false;
    document.body.classList.add('no-scroll');
    this.showCard();
    this.finishBtn.focus();
  }

  close() {
    if (!this.isOpen) return;
    this.isOpen = false;
    this.token++;
    this.root.hidden = true;
    this.img.removeAttribute('src');
    document.body.classList.remove('no-scroll');
    this.hooks.onClose();
  }

  async requestClose() {
    if (this.busy) return;
    if (this.trashIds.length) {
      const leave = await confirmDialog({
        title: 'Leave the review?',
        text: `${plural(this.trashIds.length, 'photo is', 'photos are')} marked for trash but nothing was moved yet. Leaving drops those marks; the photos stay on your phone.`,
        okLabel: 'Leave',
      });
      if (!leave) return;
    }
    this.close();
  }

  // ------------------------------------------------------------ the card

  get current() { return this.queue[this.pos]; }

  showCard() {
    const item = this.current;
    const finished = !item;
    this.card.hidden = finished;
    this.doneBox.hidden = !finished;
    this.noBtn.disabled = this.yesBtn.disabled = finished;
    this.undoBtn.disabled = !this.history.length;
    this.updateStats();
    if (finished) {
      this.doneText.textContent = this.trashIds.length
        ? `${plural(this.trashIds.length, 'photo is', 'photos are')} marked for trash. Tap Finish to move them.`
        : 'You reviewed everything in this view.';
      return;
    }
    const token = ++this.token;
    this.nameEl.textContent = item.name;
    this.posEl.textContent = `${(this.pos + 1).toLocaleString()} of ${this.queue.length.toLocaleString()}`;
    this.resetCard();
    this.img.alt = item.name;
    this.img.classList.add('placeholder');
    this.img.src = thumbUrl(item.id);
    const full = new Image();
    full.decoding = 'async';
    full.onload = () => {
      if (token !== this.token) return;
      this.img.src = full.src;
      this.img.classList.remove('placeholder');
    };
    full.src = fullUrl(item.id);
    const next = this.queue[this.pos + 1];
    if (next) new Image().src = thumbUrl(next.id);
  }

  updateStats() {
    this.statsEl.textContent = `${this.trashIds.length.toLocaleString()} to trash · ${this.keptNow.toLocaleString()} kept`;
    this.finishBtn.textContent = this.trashIds.length ? `Finish (${this.trashIds.length.toLocaleString()})` : 'Finish';
  }

  resetCard() {
    this.card.style.transition = '';
    this.card.style.transform = '';
    this.card.style.opacity = '';
    this.badgeNo.style.opacity = '0';
    this.badgeYes.style.opacity = '0';
  }

  /** Marks the current photo ('trash' or 'keep'), flies the card off, then shows the next one. */
  decide(action) {
    const item = this.current;
    if (!item || this.busy) return;
    this.busy = true;
    const dir = action === 'trash' ? 1 : -1;
    this.card.style.transition = 'transform 0.22s ease-out, opacity 0.22s ease-out';
    this.card.style.transform = `translateX(${dir * (this.stage.clientWidth || 600)}px) rotate(${dir * 14}deg)`;
    this.card.style.opacity = '0';
    setTimeout(() => {
      if (action === 'trash') {
        this.trashIds.push(item.id);
      } else {
        this.kept.add(item.id);
        this.keptNow++;
        saveKept(this.kept);
      }
      this.history.push({ id: item.id, action });
      this.pos++;
      this.busy = false;
      this.showCard();
    }, 200);
  }

  undo() {
    if (this.busy || !this.history.length) return;
    const last = this.history.pop();
    if (last.action === 'trash') {
      this.trashIds = this.trashIds.filter((id) => id !== last.id);
    } else {
      this.kept.delete(last.id);
      this.keptNow = Math.max(0, this.keptNow - 1);
      saveKept(this.kept);
    }
    this.pos = Math.max(0, this.pos - 1);
    this.showCard();
  }

  async finish() {
    if (this.busy) return;
    if (!this.trashIds.length) { this.close(); return; }
    this.busy = true;
    let moved = false;
    try {
      moved = await this.hooks.trash([...this.trashIds]);
    } finally {
      this.busy = false;
    }
    if (!moved) return;
    const gone = new Set(this.trashIds);
    const upNext = this.queue[this.pos];
    this.queue = this.queue.filter((p) => !gone.has(p.id));
    this.pos = upNext ? this.queue.indexOf(upNext) : this.queue.length;
    this.trashIds = [];
    this.history = [];
    this.showCard();
    if (!this.current) this.close();
  }

  // ------------------------------------------------------------ gestures

  onDown(e) {
    if (this.busy || !this.current || e.target.closest('button')) return;
    this.stage.setPointerCapture(e.pointerId);
    this.drag = { id: e.pointerId, x: e.clientX, y: e.clientY, dx: 0 };
    this.card.style.transition = 'none';
  }

  onMove(e) {
    if (!this.drag || e.pointerId !== this.drag.id) return;
    const dx = e.clientX - this.drag.x;
    this.drag.dx = dx;
    const dy = (e.clientY - this.drag.y) * 0.25;
    this.card.style.transform = `translate(${dx}px, ${dy}px) rotate(${dx / 30}deg)`;
    const strength = Math.min(1, Math.abs(dx) / THRESHOLD);
    this.badgeNo.style.opacity = dx > 0 ? String(strength) : '0';
    this.badgeYes.style.opacity = dx < 0 ? String(strength) : '0';
  }

  onUp(e, cancelled = false) {
    if (!this.drag || e.pointerId !== this.drag.id) return;
    const dx = this.drag.dx;
    this.drag = null;
    if (!cancelled && Math.abs(dx) >= THRESHOLD) {
      this.decide(dx > 0 ? 'trash' : 'keep');
      return;
    }
    this.resetCard();
    this.card.style.transition = 'transform 0.18s ease-out';
  }

  // ------------------------------------------------------------ keyboard

  onKey(e) {
    if (!this.isOpen || document.getElementById('confirm').open || document.getElementById('waiting').open) return;
    switch (e.key) {
      case 'ArrowLeft': e.preventDefault(); this.decide('keep'); return;
      case 'ArrowRight': e.preventDefault(); this.decide('trash'); return;
      case 'Backspace': case 'z': case 'Z': e.preventDefault(); this.undo(); return;
      case 'Escape': e.preventDefault(); e.stopPropagation(); this.requestClose(); return;
      case 'Tab': this.trapFocus(e); return;
      default:
    }
  }

  trapFocus(e) {
    const focusable = [...this.root.querySelectorAll('button:not([disabled])')];
    if (!focusable.length) return;
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
    else if (!this.root.contains(document.activeElement)) { e.preventDefault(); first.focus(); }
  }
}
