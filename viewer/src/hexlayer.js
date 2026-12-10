// Paints Hex Summaries on one canvas: each hex filled with its Color Band, Low Confidence hexes
// marked. Clicking or hovering finds the hex under the mouse with H3 itself, so thousands of hexes
// stay quick.
//
// Zoomed out, a Road Hex is under a pixel across. So every hex is drawn at least MIN_RADIUS pixels
// across from its center, outlines are left off until hexes are big enough to see them, and the
// worst hexes are drawn last so a dead spot is never hidden under its neighbors.
'use strict';

const HEX_MIN_RADIUS = 5;      // px, center to corner
const HEX_OUTLINE_RADIUS = 9;  // px: smaller hexes get no outline

const HexLayer = L.Renderer.extend({
  options: { padding: 0.5 },

  /**
   * @param hexes [{ h: hex id, fill: '#hex', hatched: bool, dashed: bool (dashed outline),
   *   outlined: bool (solid dark outline at every zoom), title: text,
   *   alpha: optional fill opacity, z: drawing order, higher on top (worse coverage) }]
   * @param opts.res H3 resolution of the hexes (10 Road Hex, 11 Town Hex)
   * @param opts.onClick (hex) => void
   * @param opts.side 'left' or 'right' for the carrier slider: the layer shows only on that side of
   *   [setSplit]'s line, and only answers clicks there
   */
  initialize(hexes, opts) {
    L.Renderer.prototype.initialize.call(this, {});
    this._opts = opts;
    this._byId = new Map();
    this._hexes = [...hexes].sort((a, b) => (a.z || 0) - (b.z || 0)).map((x) => {
      const ring = h3.cellToBoundary(x.h);   // [[lat, lng]…]
      const item = { ...x, ring };
      this._byId.set(x.h, item);
      return item;
    });
  },

  /** Bounds of every hex, for fitting the map. */
  getBounds() {
    const b = L.latLngBounds([]);
    for (const x of this._hexes) for (const p of x.ring) b.extend(p);
    return b;
  },

  /** The hex at a map position, or null. */
  hexAt(latlng) {
    const exact = this._byId.get(h3.latLngToCell(latlng.lat, latlng.lng, this._opts.res));
    if (exact || !this._map) return exact || null;
    // Zoomed out, hexes are drawn larger than they are: take the top one drawn under the mouse.
    const map = this._map, k = Math.pow(2, map.getZoom()), p = map.project(latlng, 0).multiplyBy(k);
    for (let i = this._hexes.length - 1; i >= 0; i--) {
      const x = this._hexes[i];
      if (x.r0 * k >= HEX_MIN_RADIUS) continue;
      if (Math.hypot(x.c0.x * k - p.x, x.c0.y * k - p.y) <= HEX_MIN_RADIUS) return x;
    }
    return null;
  },

  /** The slider line, in map container pixels from the left. */
  setSplit(x) { this._split = x; this._applyClip(); },

  _mySide(containerX) {
    const side = this._opts.side;
    if (!side || this._split == null) return true;
    return side === 'left' ? containerX < this._split : containerX >= this._split;
  },

  // Clipped with CSS, in the canvas's own pixels, so it stays right while the map pans.
  _applyClip() {
    if (!this._opts.side || !this._container || !this._map || this._split == null) return;
    const r = this._container.getBoundingClientRect(), box = this._map.getContainer().getBoundingClientRect();
    const scale = r.width / (this._container.offsetWidth || r.width || 1);
    const x = Math.max(0, (box.left + this._split - r.left) / scale);
    const w = this._container.offsetWidth;
    this._container.style.clipPath = this._opts.side === 'left' ? `inset(0 ${Math.max(0, w - x)}px 0 0)` : `inset(0 0 0 ${Math.min(w, x)}px)`;
  },

  getEvents() {
    const events = L.Renderer.prototype.getEvents.call(this);
    events.mousemove = this._onMouseMove;
    events.click = this._onClick;
    events.mouseout = this._onMouseOut;
    if (this._opts.side) { events.move = this._applyClip; events.resize = this._applyClip; }
    return events;
  },

  onAdd(map) {
    for (const x of this._hexes) {
      if (x.at0) continue;
      x.at0 = x.ring.map(([lat, lng]) => map.project([lat, lng], 0));
      x.c0 = L.point(x.at0.reduce((s, p) => s + p.x, 0) / x.at0.length, x.at0.reduce((s, p) => s + p.y, 0) / x.at0.length);
      x.r0 = Math.max(...x.at0.map((p) => p.distanceTo(x.c0)));
      x.box = [Math.min(...x.at0.map((p) => p.x)), Math.min(...x.at0.map((p) => p.y)), Math.max(...x.at0.map((p) => p.x)), Math.max(...x.at0.map((p) => p.y))];
    }
    L.Renderer.prototype.onAdd.call(this);
  },

  onRemove() {
    this._onMouseOut();
    L.Renderer.prototype.onRemove.call(this);
  },

  _initContainer() {
    const c = (this._container = document.createElement('canvas'));
    c.style.pointerEvents = 'none';
    this._ctx = c.getContext('2d');
  },

  _destroyContainer() {
    L.DomUtil.remove(this._container);
    delete this._ctx;
    delete this._container;
  },

  _update() {
    if (this._map._animatingZoom && this._bounds) return;
    L.Renderer.prototype._update.call(this);
    const b = this._bounds, size = b.getSize(), c = this._container, m = window.devicePixelRatio > 1 ? 2 : 1;
    L.DomUtil.setPosition(c, b.min);
    c.width = m * size.x;
    c.height = m * size.y;
    c.style.width = size.x + 'px';
    c.style.height = size.y + 'px';
    this._ratio = m;
    this._draw();
    this._applyClip();
  },

  setSelected(hex) { this._selected = hex; if (this._ctx) this._draw(); },

  _hatch() {
    if (!this._pattern) {
      const p = document.createElement('canvas');
      p.width = p.height = 8;
      const g = p.getContext('2d');
      g.strokeStyle = 'rgba(255,255,255,0.85)';
      g.lineWidth = 2;
      g.beginPath(); g.moveTo(0, 8); g.lineTo(8, 0); g.moveTo(-2, 2); g.lineTo(2, -2); g.moveTo(6, 10); g.lineTo(10, 6); g.stroke();
      this._pattern = this._ctx.createPattern(p, 'repeat');
    }
    return this._pattern;
  },

  _draw() {
    const ctx = this._ctx, b = this._bounds, map = this._map, m = this._ratio;
    ctx.setTransform(m, 0, 0, m, -b.min.x * m, -b.min.y * m);
    ctx.clearRect(b.min.x, b.min.y, b.max.x - b.min.x, b.max.y - b.min.y);
    const k = Math.pow(2, map.getZoom()), o = map.getPixelOrigin();
    // Every hex is the same size on screen at a given zoom, so one scale fits all.
    const r = this._hexes.length ? this._hexes[0].r0 * k : 0;
    const grow = r > 0 && r < HEX_MIN_RADIUS ? HEX_MIN_RADIUS / r : 1;
    const outline = r >= HEX_OUTLINE_RADIUS;
    const pad = HEX_MIN_RADIUS;
    const path = (x) => {
      const cx = x.c0.x * k - o.x, cy = x.c0.y * k - o.y;
      ctx.beginPath();
      x.at0.forEach((p, i) => {
        const px = cx + (p.x * k - o.x - cx) * grow, py = cy + (p.y * k - o.y - cy) * grow;
        if (i) ctx.lineTo(px, py); else ctx.moveTo(px, py);
      });
      ctx.closePath();
    };
    for (const x of this._hexes) {
      if (x.box[2] * k - o.x < b.min.x - pad || x.box[0] * k - o.x > b.max.x + pad || x.box[3] * k - o.y < b.min.y - pad || x.box[1] * k - o.y > b.max.y + pad) continue;
      path(x);
      const alpha = x.alpha == null ? 0.72 : x.alpha;
      // Grown hexes overlap: see-through fills would muddy each other, so they are near solid.
      ctx.globalAlpha = grow > 1 && alpha >= 0.5 ? 0.95 : alpha;
      ctx.fillStyle = x.fill;
      ctx.fill();
      ctx.globalAlpha = 1;
      if (x.hatched) { ctx.fillStyle = this._hatch(); ctx.fill(); }
      if (x.outlined) { ctx.strokeStyle = '#0B1F44'; ctx.lineWidth = outline ? 2 : 1.2; ctx.stroke(); }
      else if (outline) { ctx.strokeStyle = 'rgba(0,0,0,0.35)'; ctx.lineWidth = 0.7; ctx.stroke(); }
      if (x.dashed && outline) {
        ctx.setLineDash([4, 3]); ctx.strokeStyle = 'rgba(0,0,0,0.8)'; ctx.lineWidth = 1.4; ctx.stroke();
        ctx.setLineDash([]);
      }
    }
    const sel = this._selected && this._byId.get(this._selected);
    if (sel) { path(sel); ctx.strokeStyle = '#111'; ctx.lineWidth = 3; ctx.stroke(); ctx.strokeStyle = '#fff'; ctx.lineWidth = 1.2; ctx.stroke(); }
  },

  _onMouseMove(e) {
    if (!this._mySide(e.containerPoint.x)) { this._hover = undefined; return; }
    const x = this.hexAt(e.latlng), box = this._map.getContainer();
    if (x === this._hover) return;
    this._hover = x;
    box.style.cursor = x ? 'pointer' : '';
    box.title = x ? x.title : '';
  },

  _onMouseOut() { this._hover = null; if (!this._map) return; const box = this._map.getContainer(); box.style.cursor = ''; box.title = ''; },

  _onClick(e) {
    if (!this._mySide(e.containerPoint.x)) return;
    const x = this.hexAt(e.latlng);
    if (x && this._opts.onClick) this._opts.onClick(x.h);
  },
});
