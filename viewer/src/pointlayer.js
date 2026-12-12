// Draws a drive's map points onto one canvas instead of one picture per point, so a 10-hour drive
// pans and zooms smoothly. Each point keeps the symbol the exports use (the same PNG), and each
// Map Layer can still be switched on and off from the layer list.
'use strict';

const PointLayer = L.Renderer.extend({
  options: { padding: 0.5 },

  /**
   * @param groups [{ points: [{ lat, lon, icon, scale, title, data }] }] in drawing order, bottom first
   * @param opts.images { "<icon file name>": HTMLImageElement }
   * @param opts.sizeAt (zoom) => symbol size in pixels for scale 1
   * @param opts.onClick (point.data) => void
   */
  initialize(groups, opts) {
    L.Renderer.prototype.initialize.call(this, {});
    this._groups = groups.map((g) => ({ visible: true, points: g.points }));
    this._opts = opts;
    this._hits = null;
  },

  /** Shows or hides one group without the layer list (for groups that start hidden). */
  setVisible(i, visible) { this._groups[i].visible = visible; if (this._map) this._redraw(); },

  /** A layer for the layer list that shows or hides one group. */
  toggleFor(i) {
    const self = this;
    return new (L.Layer.extend({
      onAdd() { self._groups[i].visible = true; self._redraw(); },
      onRemove() { self._groups[i].visible = false; self._redraw(); },
    }))();
  },

  getEvents() {
    const events = L.Renderer.prototype.getEvents.call(this);
    events.mousemove = this._onMouseMove;
    events.click = this._onClick;
    events.mouseout = this._onMouseOut;
    return events;
  },

  onAdd(map) {
    for (const g of this._groups) for (const p of g.points) if (!p.at0) p.at0 = map.project([p.lat, p.lon], 0);
    L.Renderer.prototype.onAdd.call(this);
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

  _redraw() { if (this._map && this._ctx) this._draw(); },

  // Paints every visible point inside the drawn area and remembers where each landed, for clicks.
  _draw() {
    const ctx = this._ctx, b = this._bounds, map = this._map, m = this._ratio;
    ctx.setTransform(m, 0, 0, m, -b.min.x * m, -b.min.y * m);
    ctx.clearRect(b.min.x, b.min.y, b.max.x - b.min.x, b.max.y - b.min.y);
    const zoom = map.getZoom(), k = Math.pow(2, zoom), origin = map.getPixelOrigin();
    const base = this._opts.sizeAt(zoom), images = this._opts.images;
    const cell = 32, hits = new Map();
    let order = 0;
    for (const g of this._groups) {
      if (!g.visible) continue;
      for (const p of g.points) {
        const x = p.at0.x * k - origin.x, y = p.at0.y * k - origin.y;
        const s = Math.round(base * p.scale), h = s / 2;
        if (x + h < b.min.x || x - h > b.max.x || y + h < b.min.y || y - h > b.max.y) continue;
        const img = images[p.icon];
        if (img && img.complete) ctx.drawImage(img, x - h, y - h, s, s);
        const key = Math.floor(x / cell) + ',' + Math.floor(y / cell);
        let list = hits.get(key);
        if (!list) hits.set(key, (list = []));
        list.push({ x, y, r: Math.max(h, 5), p, order: order++ });
      }
    }
    this._hits = { cell, map: hits };
  },

  // The topmost point under the mouse, or null.
  _hitAt(layerPoint) {
    if (!this._hits) return null;
    const { cell, map } = this._hits;
    const cx = Math.floor(layerPoint.x / cell), cy = Math.floor(layerPoint.y / cell);
    let best = null;
    for (let dx = -1; dx <= 1; dx++) {
      for (let dy = -1; dy <= 1; dy++) {
        const list = map.get(cx + dx + ',' + (cy + dy));
        if (!list) continue;
        // Later points were drawn on top, so the last one hit wins.
        for (const h of list) {
          const ex = h.x - layerPoint.x, ey = h.y - layerPoint.y;
          if (ex * ex + ey * ey <= h.r * h.r && (!best || h.order > best.order)) best = h;
        }
      }
    }
    return best && best.p;
  },

  _onMouseMove(e) {
    const p = this._hitAt(e.layerPoint), box = this._map.getContainer();
    if (p === this._hover) return;
    this._hover = p;
    box.style.cursor = p ? 'pointer' : '';
    box.title = p ? p.title : '';
  },

  _onMouseOut() { this._hover = null; const box = this._map.getContainer(); box.style.cursor = ''; box.title = ''; },

  _onClick(e) {
    const p = this._hitAt(e.layerPoint);
    if (p && this._opts.onClick) this._opts.onClick(p.data);
  },

  onRemove() {
    this._onMouseOut();
    L.Renderer.prototype.onRemove.call(this);
  },
});
