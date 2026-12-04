// Paints Hex Summaries on one canvas: each hex filled with its Color Band, Low Confidence hexes
// hatched. Clicking or hovering finds the hex under the mouse with H3 itself, so thousands of hexes
// stay quick.
'use strict';

const HexLayer = L.Renderer.extend({
  options: { padding: 0.5 },

  /**
   * @param hexes [{ h: hex id, fill: '#hex', hatched: bool, dashed: bool (dashed outline), title: text, alpha: optional fill opacity }]
   * @param opts.res H3 resolution of the hexes (10 Road Hex, 11 Town Hex)
   * @param opts.onClick (hex) => void
   */
  initialize(hexes, opts) {
    L.Renderer.prototype.initialize.call(this, {});
    this._opts = opts;
    this._byId = new Map();
    this._hexes = hexes.map((x) => {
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
    return this._byId.get(h3.latLngToCell(latlng.lat, latlng.lng, this._opts.res)) || null;
  },

  getEvents() {
    const events = L.Renderer.prototype.getEvents.call(this);
    events.mousemove = this._onMouseMove;
    events.click = this._onClick;
    events.mouseout = this._onMouseOut;
    return events;
  },

  onAdd(map) {
    for (const x of this._hexes) {
      if (x.at0) continue;
      x.at0 = x.ring.map(([lat, lng]) => map.project([lat, lng], 0));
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
    const outline = map.getZoom() >= 13;
    const path = (x) => {
      ctx.beginPath();
      x.at0.forEach((p, i) => { const px = p.x * k - o.x, py = p.y * k - o.y; if (i) ctx.lineTo(px, py); else ctx.moveTo(px, py); });
      ctx.closePath();
    };
    for (const x of this._hexes) {
      if (x.box[2] * k - o.x < b.min.x || x.box[0] * k - o.x > b.max.x || x.box[3] * k - o.y < b.min.y || x.box[1] * k - o.y > b.max.y) continue;
      path(x);
      ctx.globalAlpha = x.alpha == null ? 0.72 : x.alpha;
      ctx.fillStyle = x.fill;
      ctx.fill();
      ctx.globalAlpha = 1;
      if (x.hatched) { ctx.fillStyle = this._hatch(); ctx.fill(); }
      if (outline) { ctx.strokeStyle = 'rgba(0,0,0,0.35)'; ctx.lineWidth = 0.7; ctx.stroke(); }
      if (x.dashed) {
        ctx.setLineDash([4, 3]); ctx.strokeStyle = 'rgba(0,0,0,0.8)'; ctx.lineWidth = 1.4; ctx.stroke();
        ctx.setLineDash([]);
      }
    }
    const sel = this._selected && this._byId.get(this._selected);
    if (sel) { path(sel); ctx.strokeStyle = '#111'; ctx.lineWidth = 3; ctx.stroke(); ctx.strokeStyle = '#fff'; ctx.lineWidth = 1.2; ctx.stroke(); }
  },

  _onMouseMove(e) {
    const x = this.hexAt(e.latlng), box = this._map.getContainer();
    if (x === this._hover) return;
    this._hover = x;
    box.style.cursor = x ? 'pointer' : '';
    box.title = x ? x.title : '';
  },

  _onMouseOut() { this._hover = null; if (!this._map) return; const box = this._map.getContainer(); box.style.cursor = ''; box.title = ''; },

  _onClick(e) {
    const x = this.hexAt(e.latlng);
    if (x && this._opts.onClick) this._opts.onClick(x.h);
  },
});
