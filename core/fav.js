// 群星音乐 · 收藏（电脑版）：和安卓版 Fav.java 同一套。收藏单存在播放器上（/.starry/favorites.json），各台设备共用；
// 本地留一份副本（music_favorites.json），连不上播放器也能点，连上后合并（同一首按最后一次操作算）。「导入到播放器」= 写成歌单「我的收藏」。
const fs = require('fs');
const path = require('path');
const REMOTE_DIR = '/.starry', REMOTE = REMOTE_DIR + '/favorites.json', PL = '我的收藏';

module.exports = function extend(MusicCore, T2S) {
  const P = MusicCore.prototype, baseApi = P.api, baseView = P.view;
  const kana = t => (String(t || '').match(/[぀-ヿ]/g) || []).length;
  const S = s => (kana(s) > 2 ? String(s || '') : T2S(String(s || '')));
  const norm = t => String(t || '').toLowerCase().replace(/[\s'’"“”·・.,，。!！?？()（）\[\]【】\-_~&/]+/g, '');
  const pth = u => { const m = /^[a-z]+:\/\/[^/]+(\/.*)$/i.exec(String(u || '')); return m ? m[1] : String(u || ''); };

  P.favFile = function () { return path.join(this.dataDir, 'music_favorites.json'); };
  P.favLoad = function () {
    if (this.fav) return this.fav;
    let f = {}; try { f = JSON.parse(fs.readFileSync(this.favFile(), 'utf8')); } catch (e) {}
    return (this.fav = { v: 1, items: f.items || {}, del: f.del || {} });
  };
  P.favSave = function () { try { fs.writeFileSync(this.favFile(), JSON.stringify(this.favLoad())); } catch (e) {} };
  P.favKey = function (s) { const q = this.lyrQuery(s); return norm(S(q.title)) + '|' + norm(S(this.canonArtist(q.artist || '', 1))); };
  P.favHas = function (s) { return !!(s && this.favLoad().items[this.favKey(s)]); };
  const merge = (a, b) => {
    const ia = a.items || {}, ib = b.items || {}, da = a.del || {}, db = b.del || {}, items = {}, del = {};
    for (const k of new Set([...Object.keys(ia), ...Object.keys(ib), ...Object.keys(da), ...Object.keys(db)])) {
      const x = ia[k], y = ib[k], it = !x ? y : !y ? x : ((x.at || 0) >= (y.at || 0) ? x : y), add = it ? it.at || 0 : 0, rm = Math.max(da[k] || 0, db[k] || 0);
      if (it && add > rm) items[k] = it; else if (rm) del[k] = rm;
    }
    return { v: 1, items, del };
  };
  P.favSync = async function () {
    if (!this.ip) { this.favErr = '还没找到播放器'; return; }
    try {
      await this.withFtp(async c => {
        let before = '', remote = {}; try { before = await c.getText(REMOTE); remote = JSON.parse(before); } catch (e) {}
        this.fav = merge(this.favLoad(), remote); this.favSave();
        const out = JSON.stringify(this.fav);
        if (out !== before) { await c.mkdirs(REMOTE_DIR); await c.putBuffer(REMOTE, Buffer.from(out, 'utf8')); }
      });
      this.favDirty = false; this.favAt = Date.now(); this.favErr = '';
    } catch (e) { this.favErr = '播放器连不上，先存在这台设备上，连上后自动同步'; }
  };
  P.favToggle = function (s, want) {
    const F = this.favLoad(), k = this.favKey(s), on = want != null ? !!want : !F.items[k], now = Date.now();
    if (on) { const q = this.lyrQuery(s); F.items[k] = { t: S(q.title), a: S(q.artist || ''), al: s.album || '', title: s.title, artist: s.artist || '', url: s.url, dur: s.dur || 0, at: now }; delete F.del[k]; }
    else { delete F.items[k]; F.del[k] = now; }
    this.favDirty = true; this.favSave(); this.favSync().catch(() => {});
    return { on, n: Object.keys(F.items).length };
  };
  P.favList = async function () {
    const byUrl = new Map(), byKey = new Map();
    try { for (const x of (await this.dmsAll()).songs) { byUrl.set(pth(x.url), x); const k = this.favKey(x); if (!byKey.has(k)) byKey.set(k, x); } } catch (e) {}
    const items = Object.entries(this.favLoad().items).map(([k, x]) => ({ k, t: x.t, a: x.a, al: x.al, at: x.at, item: byUrl.get(pth(x.url)) || byKey.get(k) || null })).sort((a, b) => b.at - a.at);
    return { items, n: items.length, syncAt: this.favAt || 0, err: this.favErr || '', pl: PL };
  };
  P.favExport = async function () {
    let pidx = null; try { pidx = await this.pathIndex(); } catch (e) {}
    const L = (await this.favList()).items, paths = []; let miss = 0;
    for (const x of L) { const p = x.item && pidx && pidx.byUrl.get(x.item.url); if (!p) { miss++; continue; } paths.push(this.fixSd(p)); }
    const r = await this.plSave(PL, paths); return Object.assign(r, { added: paths.length, miss, name: PL });
  };
  if (baseView) P.view = function () { const o = baseView.apply(this, arguments); try { o.fav = this.favHas(this.cur); } catch (e) {} return o; };
  P.api = async function (u, body) {
    const p = u.pathname.replace(/^\/api\/music\/?/, ''); body = body || {};
    if (!this._favTick) { this._favTick = setInterval(() => { if (this.favDirty || Date.now() - (this.favAt || 0) > 5 * 60e3) this.favSync().catch(() => {}); }, 60e3); }
    if (p === 'fav') return this.favList();
    if (p === 'fav/toggle') { const s = body.item || this.cur; if (!s) throw new Error('现在没有在放的歌'); return this.favToggle(s, 'on' in body ? body.on : null); }
    if (p === 'fav/sync') { await this.favSync(); return this.favList(); }
    if (p === 'fav/export') return this.favExport();
    if (p === 'fav/urls') return { urls: (await this.favList()).items.filter(x => x.item).map(x => x.item.url) };
    return baseApi.call(this, u, body);
  };
};
