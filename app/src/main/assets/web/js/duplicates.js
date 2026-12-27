// "Likely duplicates": groups of photos that share the same file size, date taken (to the second) and
// dimensions. These are LIKELY copies, not proven ones, so the page says so and nothing is trashed here:
// "Review these" hands the non-keepers to the swipe review, which uses the normal confirm + phone flow.

import { getJSON, thumbUrl } from './api.js';
import { el, plural, formatBytes, toast } from './ui.js';

export class Duplicates {
  /** @param {{ onReview(items: object[]): void }} hooks */
  constructor(hooks) {
    this.hooks = hooks;
    this.isOpen = false;
    this.groups = [];
    this.keep = new Map(); // group index -> id to keep
    this.root = null;
  }

  async open() {
    if (this.isOpen) return;
    this.isOpen = true;
    this.build();
    this.setBody(el('p', 'dup-note', 'Looking for likely duplicates…'));
    try {
      const data = await getJSON('/api/duplicates');
      this.groups = data.groups || [];
      this.truncated = !!data.truncated;
      this.totalGroups = data.totalGroups || this.groups.length;
      this.groups.forEach((g, i) => this.keep.set(i, g.keepId));
      this.render();
    } catch {
      this.setBody(el('p', 'dup-note', "Couldn't reach your phone. Try again."));
    }
  }

  close() {
    if (!this.isOpen) return;
    this.isOpen = false;
    document.removeEventListener('keydown', this.onKey, true);
    this.root?.remove();
    this.root = null;
    document.body.classList.remove('no-scroll');
  }

  build() {
    this.root = el('div', 'dup');
    this.root.setAttribute('role', 'dialog');
    this.root.setAttribute('aria-modal', 'true');
    this.root.setAttribute('aria-label', 'Likely duplicates');
    const top = el('div', 'dup-top');
    this.titleEl = el('div', 'dup-title', 'Likely duplicates');
    this.reviewBtn = el('button', 'btn', 'Review these');
    this.reviewBtn.type = 'button';
    this.reviewBtn.disabled = true;
    this.reviewBtn.addEventListener('click', () => this.review());
    const x = el('button', 'icon-btn', '\u2715');
    x.type = 'button';
    x.setAttribute('aria-label', 'Close likely duplicates');
    x.addEventListener('click', () => this.close());
    top.append(this.titleEl, this.reviewBtn, x);
    this.body = el('div', 'dup-body');
    this.root.append(top, this.body);
    document.body.append(this.root);
    document.body.classList.add('no-scroll');
    this.onKey = (e) => {
      if (e.key === 'Escape' && !document.getElementById('confirm').open) { e.preventDefault(); e.stopPropagation(); this.close(); }
    };
    document.addEventListener('keydown', this.onKey, true);
    x.focus();
  }

  setBody(...nodes) {
    this.body.replaceChildren(...nodes);
  }

  nonKeepers() {
    const out = [];
    this.groups.forEach((g, i) => {
      for (const p of g.items) if (p.id !== this.keep.get(i)) out.push(p);
    });
    return out;
  }

  updateSummary() {
    const n = this.nonKeepers().length;
    this.reviewBtn.disabled = n === 0;
    this.reviewBtn.textContent = n ? `Review these (${n.toLocaleString()})` : 'Review these';
  }

  render() {
    if (!this.groups.length) {
      this.titleEl.textContent = 'Likely duplicates';
      this.reviewBtn.disabled = true;
      this.setBody(el('p', 'dup-note', 'No likely duplicates found. Photos only count when their size, date taken and dimensions all match.'));
      return;
    }
    this.titleEl.textContent = `Likely duplicates: ${plural(this.totalGroups, 'group', 'groups')}`;
    const nodes = [el('p', 'dup-note',
      'These photos match on size, date taken and dimensions. That is a strong hint, not proof, so look before you trash. ' +
      'The photo marked Keep stays; tap another photo in a group to keep that one instead. Nothing is moved until you confirm in the review.')];
    if (this.truncated) nodes.push(el('p', 'dup-note', `Showing the first ${this.groups.length.toLocaleString()} groups; some groups were shortened. Review these, then run this again for more.`));
    this.groups.forEach((g, i) => nodes.push(this.renderGroup(g, i)));
    this.setBody(...nodes);
    this.updateSummary();
  }

  renderGroup(g, gi) {
    const box = el('section', 'dup-group');
    box.append(el('h3', 'dup-gh', `${plural(g.items.length, 'photo', 'photos')} that look the same`));
    const row = el('div', 'dup-row');
    for (const p of g.items) {
      const keeping = this.keep.get(gi) === p.id;
      const b = el('button', `dup-item${keeping ? ' keep' : ''}`);
      b.type = 'button';
      b.setAttribute('aria-pressed', String(keeping));
      b.setAttribute('aria-label', `${p.name}${keeping ? ', keeping this one' : ', tap to keep this one'}`);
      const img = el('img');
      img.src = thumbUrl(p.id);
      img.alt = '';
      img.loading = 'lazy';
      img.draggable = false;
      const tag = el('span', 'dup-tag', keeping ? 'Keep' : 'Extra copy');
      const meta = el('span', 'dup-meta');
      meta.append(
        el('span', 'dup-name', p.name),
        el('span', 'dup-sub', `${formatBytes(p.size)} · ${p.width}\u00d7${p.height}`),
        el('span', 'dup-sub', new Date(p.dateTaken).toLocaleString()),
      );
      b.append(img, tag, meta);
      b.addEventListener('click', () => {
        this.keep.set(gi, p.id);
        box.replaceWith(this.renderGroup(g, gi));
        this.updateSummary();
      });
      row.append(b);
    }
    box.append(row);
    return box;
  }

  review() {
    const items = this.nonKeepers();
    if (!items.length) { toast('Nothing to review.'); return; }
    this.close();
    this.hooks.onReview(items);
  }
}
