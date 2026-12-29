// Month scrubber for the Photos grid: a slim column of months on the right edge. Click one, or drag along the column,
// to jump straight there. The photos are already grouped by day; this only makes moving through a big gallery faster.

const monthFmt = new Intl.DateTimeFormat(undefined, { month: 'short' });
const fullFmt = new Intl.DateTimeFormat(undefined, { month: 'long', year: 'numeric' });
const ROW_H = 20; // px per tick, used to decide how many fit

export class Timeline {
  /** @param {import('./grid.js').Grid} grid @param {HTMLElement} scroller @param {HTMLElement} before element to insert in front of */
  constructor(grid, scroller, before) {
    this.grid = grid;
    this.scroller = scroller;
    this.marks = [];
    this.shown = [];
    this.raf = 0;

    this.root = document.createElement('div');
    this.root.className = 'tl';
    this.root.hidden = true;
    this.col = document.createElement('div');
    this.col.className = 'tl-col';
    this.col.setAttribute('role', 'navigation');
    this.col.setAttribute('aria-label', 'Jump to month');
    this.bubble = document.createElement('div');
    this.bubble.className = 'tl-bub';
    this.bubble.hidden = true;
    this.root.append(this.col, this.bubble);
    before.before(this.root);

    grid.onLayout = () => this.update();
    scroller.addEventListener('scroll', () => this.schedule(), { passive: true });
    window.addEventListener('resize', () => this.update());

    this.col.addEventListener('click', (e) => {
      const b = e.target.closest('button');
      if (b) this.jump(Number(b.dataset.i));
    });
    this.col.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return;
      this.dragging = true;
      this.col.setPointerCapture(e.pointerId);
      this.drag(e);
    });
    this.col.addEventListener('pointermove', (e) => { if (this.dragging) this.drag(e); });
    const end = () => { this.dragging = false; this.bubble.hidden = true; };
    this.col.addEventListener('pointerup', end);
    this.col.addEventListener('pointercancel', end);
  }

  /** First header of each month, in layout order. */
  markers() {
    const { blocks } = this.grid.layout;
    const items = this.grid.items;
    const out = [];
    let last = -1;
    for (const blk of blocks) {
      if (blk.kind !== 'h') continue;
      const d = new Date(items[blk.from].dateTaken);
      const key = d.getFullYear() * 12 + d.getMonth();
      if (key === last) continue;
      last = key;
      out.push({ key, y: blk.y, short: monthFmt.format(d), full: fullFmt.format(d), year: d.getFullYear() });
    }
    return out;
  }

  update() {
    this.marks = this.markers();
    const viewH = this.scroller.clientHeight || window.innerHeight;
    const fit = Math.max(4, Math.floor((viewH - 150) / ROW_H));
    const step = Math.max(1, Math.ceil(this.marks.length / fit));
    this.shown = this.marks.map((m, i) => ({ m, i })).filter(({ i }) => i % step === 0);
    this.root.hidden = this.marks.length < 3;
    this.col.replaceChildren();
    let prevYear = null;
    for (const { m, i } of this.shown) {
      const b = document.createElement('button');
      b.type = 'button';
      b.dataset.i = String(i);
      b.setAttribute('aria-label', `Jump to ${m.full}`);
      b.title = m.full;
      b.textContent = m.short;
      if (m.year !== prevYear) {
        const y = document.createElement('small');
        y.textContent = `’${String(m.year).slice(2)}`;
        b.append(y);
        prevYear = m.year;
      }
      this.col.append(b);
    }
    this.mark();
  }

  schedule() {
    if (this.raf) return;
    this.raf = requestAnimationFrame(() => { this.raf = 0; this.mark(); });
  }

  /** Highlights the month at the top of the screen. */
  mark() {
    if (!this.marks.length) return;
    const y = this.scroller.scrollTop - this.grid.rootOffset() + 90;
    let cur = 0;
    for (let i = 0; i < this.marks.length; i++) if (this.marks[i].y <= y) cur = i;
    // On a thinned scrubber, light the nearest shown tick at or before the current month.
    let at = this.shown[0]?.i;
    for (const { i } of this.shown) if (i <= cur) at = i;
    for (const b of this.col.children) b.classList.toggle('on', Number(b.dataset.i) === at);
  }

  jump(i) {
    const m = this.marks[i];
    if (!m) return;
    this.grid.scrollToY(m.y);
  }

  drag(e) {
    const r = this.col.getBoundingClientRect();
    if (!this.shown.length || r.height <= 0) return;
    const f = Math.min(0.999, Math.max(0, (e.clientY - r.top) / r.height));
    const { m, i } = this.shown[Math.floor(f * this.shown.length)];
    this.bubble.textContent = m.full;
    this.bubble.style.top = `${r.top - this.root.getBoundingClientRect().top + (e.clientY - r.top) - 14}px`;
    this.bubble.hidden = false;
    this.jump(i);
  }
}
