// 群星音乐 · 曲库整理（电脑版）：重复歌曲、按歌手 / 专辑自动整理（可撤销）。和安卓版 Lib.java 同一套逻辑、同样的接口（/api/music/lib/*）。
// 歌曲信息来自播放器的「文件夹」索引（music_pathindex.json：路径 → 歌名 / 歌手 / 专辑 / 大小 / 时长），文件操作走 FTP。
// 移动、删除之后会同步改歌单里的路径，并就地更新本地索引，不用等播放器重新扫描。
const fs = require('fs');
const path = require('path');

const MEMORY = ['/Music/Downloads/Fabulous', '/Music/yujiang'];   // 记忆文件夹（朋友的歌单、网易云歌单），默认不动
const KEEP_DIRS = ['/Music', '/Music/待分类', '/Music/歌手', '/Music/纯音乐', '/Music/Downloads', '/Music/yujiang', '/Music/Downloads/Fabulous'];
const AUDIO = /\.(flac|mp3|m4a|ogg|wav|aac|ape|dsf|dff|wma|aiff?)$/i;
const dirOf = p => { const i = p.lastIndexOf('/'); return i <= 0 ? '/' : p.slice(0, i); };
const nameOf = p => p.slice(p.lastIndexOf('/') + 1);
const safe = s => { s = String(s).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_').trim(); while (s.endsWith('.')) s = s.slice(0, -1).trim(); if (s.length > 80) s = s.slice(0, 80).trim(); return s; };
const fmt = p => { const i = p.lastIndexOf('.'); return i < 0 ? '' : p.slice(i + 1).toLowerCase(); };
const lossless = f => /^(flac|ape|wav|aiff?|dsf|dff|alac)$/.test(f);
const stripNo = t => String(t).replace(AUDIO, '').replace(/^\s*\d{1,3}\s*[.\-_、 ]\s*/, '');

module.exports = function extend(MusicCore, T2S) {
  const P = MusicCore.prototype, baseApi = P.api;
  const kana = t => (String(t || '').match(/[぀-ヿ]/g) || []).length;
  const S = s => (kana(s) > 2 ? String(s || '') : T2S(String(s || '')));
  const norm = t => S(t).toLowerCase().replace(/[\s'’"“”·・.,，。!！?？()（）\[\]【】\-_~&/:：]+/g, '');
  const core = t => norm(String(t || '').replace(/[（(\[【][^）)\]】]*[）)\]】]/g, ''));

  P.libFtp = function (p) { const pre = this.pre(); return p.startsWith(pre + '/') ? p.slice(pre.length) : p; };
  /** 播放器内置存储 /Music 下的所有歌（存储卡上的 FTP 碰不到，不算） */
  P.libSongs = async function (refresh) {
    await this.pathIndex(!!refresh);
    const j = JSON.parse(fs.readFileSync(path.join(this.dataDir, 'music_pathindex.json'), 'utf8')), pre = this.pre() + '/Music/';
    return j.entries.filter(e => e[0].startsWith(pre) && AUDIO.test(e[0]))
      .map(e => ({ _path: e[0], url: e[1], size: +e[2] || 0, title: e[3] || '', artist: e[4] || '', album: e[5] || '', dur: +e[6] || 0, sr: +e[8] || 0, bits: +e[9] || 0 }));
  };
  P.libTitle = x => { const t = String(x.title || '').trim(); return t || stripNo(nameOf(x._path)); };
  P.libArtist1 = function (x) { const a = this.canonArtist(x.artist, 1).trim(); return /^(unknown|未知|未知歌手|群星|various artists?|va)$/i.test(a) ? '' : a; };   // 群星 = 合辑，不算一个歌手
  /** 留哪份：无损 > 高位深/采样率 > 已经整理好的位置 > 文件名里没有 (1) > 路径短 */
  const score = x => { const p = x._path, f = fmt(p); let s = 0; if (lossless(f)) s += 1000; if (f === 'flac') s += 50; s += (x.bits || 0) * 4 + (x.sr || 0) / 1000;
    if (p.includes('/Music/歌手/')) s += 30; if (p.includes('/Music/待分类/')) s -= 20; if (/[（(]\d+[)）]\.[^.]+$/.test(nameOf(p))) s -= 15; return s - p.length / 100; };

  /* ======================= 重复歌曲 ======================= */
  P.libDups = async function (refresh) {
    const L0 = await this.libSongs(refresh), n = L0.length, par = L0.map((_, i) => i);
    const find = i => { while (par[i] !== i) { par[i] = par[par[i]]; i = par[i]; } return i; }, union = (a, b) => { a = find(a); b = find(b); if (a !== b) par[b] = a; };
    const bySize = new Map(), byName = new Map();
    L0.forEach((x, i) => {
      if (x.size > 0) { const k = x.size + '|' + Math.round(x.dur); if (bySize.has(k)) union(i, bySize.get(k)); else bySize.set(k, i); }
      const tk = core(this.libTitle(x)), ak = norm(this.libArtist1(x));
      if (tk && x.dur > 0) { const k = tk + '|' + ak; if (!byName.has(k)) byName.set(k, []); byName.get(k).push(i); }
    });
    for (const L of byName.values()) for (let a = 0; a < L.length; a++) for (let b = a + 1; b < L.length; b++) if (Math.abs(L0[L[a]].dur - L0[L[b]].dur) <= 2.5) union(L[a], L[b]);
    const G = new Map(); L0.forEach((x, i) => { const r = find(i); if (!G.has(r)) G.set(r, []); G.get(r).push(x); });
    const out = []; let exactN = 0, free = 0;
    for (const L of G.values()) {
      if (L.length < 2) continue;
      L.sort((a, b) => score(b) - score(a)); const keep = L[0]; let allSame = true;
      const items = L.map(x => { const same = x !== keep && x.size > 0 && x.size === keep.size && Math.round(x.dur) === Math.round(keep.dur);
        if (x !== keep && !same) allSame = false; if (same) { exactN++; free += x.size; }
        return { path: x._path, ftp: this.libFtp(x._path), title: this.libTitle(x), artist: x.artist, album: x.album, size: x.size, dur: x.dur, fmt: fmt(x._path), sr: x.sr, bits: x.bits, keep: x === keep, same, del: same }; });
      out.push({ title: this.libTitle(keep), artist: keep.artist, exact: allSame, items });
    }
    out.sort((a, b) => (b.exact ? 1 : 0) - (a.exact ? 1 : 0));   // 完全一样的排前面
    return { groups: out, songs: n, exactN, free, indexTs: this.pidx && this.pidx.ts };
  };

  /* ======================= 自动整理 ======================= */
  const inMemory = f => MEMORY.some(m => f.startsWith(m + '/'));
  P.libPlan = async function (artistMin, albumMin, memory) {
    const all = await this.libSongs(false), pl = this.playlisty || new Set(); let skipMem = 0, skipInst = 0, skipNoArtist = 0;
    const Sg = all.filter(x => { const f = this.libFtp(x._path); if (!memory && inMemory(f)) { skipMem++; return false; } if (f.startsWith('/Music/纯音乐/')) { skipInst++; return false; } if (!this.libArtist1(x)) { skipNoArtist++; return false; } return true; });
    const byA = new Map(), nameA = new Map();
    for (const x of Sg) { const a = this.libArtist1(x), k = norm(a); if (!byA.has(k)) { byA.set(k, []); nameA.set(k, a); } byA.get(k).push(x); }
    const taken = new Set(all.map(x => this.libFtp(x._path).toLowerCase()));
    const groups = []; let moveN = 0, stayFew = 0, already = 0, clash = 0;
    for (const k of [...byA.keys()].sort((a, b) => byA.get(b).length - byA.get(a).length)) {
      const L = byA.get(k), an = safe(nameA.get(k));
      if (L.length < artistMin) { stayFew += L.length; continue; }
      const alN = new Map(), alName = new Map();
      for (const x of L) { const al = String(x.album || '').trim(); if (!al || pl.has(al.toLowerCase())) continue; const ak = norm(al); alN.set(ak, (alN.get(ak) || 0) + 1); if (!alName.has(ak)) alName.set(ak, S(al)); }
      const mv = []; let stay = 0;
      for (const x of L) {
        const from = this.libFtp(x._path), al = String(x.album || '').trim(), ak = norm(al);
        const to = '/Music/歌手/' + an + ((alN.get(ak) || 0) >= albumMin ? '/' + safe(alName.get(ak)) : '') + '/' + nameOf(from);
        if (to.toLowerCase() === from.toLowerCase()) { already++; stay++; continue; }
        if (taken.has(to.toLowerCase())) { clash++; mv.push({ from, to, clash: true, title: this.libTitle(x) }); continue; }
        taken.add(to.toLowerCase()); mv.push({ from, to, title: this.libTitle(x), album: al }); moveN++;
      }
      if (mv.length) groups.push({ artist: an, n: L.length, stay, moves: mv });
    }
    return { groups, moveN, stayFew, already, clash, skipMem, skipInst, skipNoArtist, songs: all.length, artistMin, albumMin };
  };

  /* ======================= 后台任务（移动 / 删除 / 撤销） ======================= */
  const lastFile = self => path.join(self.dataDir, 'music_organize_last.json');
  P.libJobView = function () {
    const j = this.libJob; if (!j) return null;
    return { kind: j.kind, state: j.state, cur: j.cur, total: j.total, done: j.done, failed: j.failed, err: j.err, errs: j.errs.slice(0, 10), ms: (j.t1 || Date.now()) - j.t0, canUndo: fs.existsSync(lastFile(this)) };
  };
  P.libBegin = function (kind, total) {
    if (this.libJob && this.libJob.state === 'run') throw new Error('上一个整理任务还没做完');
    return (this.libJob = { kind, state: 'run', cur: '', err: '', total, done: 0, failed: 0, errs: [], t0: Date.now(), t1: 0, stop: false });
  };
  P.libRun = function (j, work) {
    (async () => { try { await work(); j.state = j.stop ? 'stop' : j.failed > 0 ? 'part' : 'done'; } catch (e) { j.state = 'err'; j.err = e.message; } j.t1 = Date.now(); j.cur = ''; })();
    return { job: this.libJobView() };
  };
  /** 一批移动：from/to 都是 FTP 路径。返回成功的 */
  P.libMoves = async function (j, moves) {
    const moved = [];
    await this.withFtp(async c => {
      const have = new Map(), made = new Set();
      for (const [a, b] of moves) {
        if (j.stop) break; j.cur = nameOf(a);
        try {
          const d = dirOf(b); if (!made.has(d)) { await c.mkdirs(d); made.add(d); }
          if (!have.has(d)) have.set(d, new Set((await c.list(d)).map(e => String(e.name).toLowerCase())));
          if (have.get(d).has(nameOf(b).toLowerCase())) throw new Error('那里已经有同名的文件，没动');
          await c.rename(a, b); have.get(d).add(nameOf(b).toLowerCase()); moved.push([a, b]);
        } catch (e) { j.failed++; j.errs.push(nameOf(a) + '：' + e.message); }
        j.done++;
      }
      // 搬空了的文件夹顺手删掉（只删真的空的；A&K 的 RMD 会连里面的东西一起删，所以每个都先确认是空的）
      const dirs = new Set(); for (const [a] of moved) for (let d = dirOf(a); d.startsWith('/Music/'); d = dirOf(d)) dirs.add(d);
      for (const d of [...dirs].sort().reverse()) { if (KEEP_DIRS.includes(d)) continue; try { if (!(await c.list(d)).length) await c.rmd(d); } catch (e) {} }
    });
    return moved;
  };
  /** 歌单里的路径跟着换（播放器路径 = 内置存储前缀 + FTP 路径；null = 去掉这首） */
  P.libRemap = async function (map) {
    if (!map.size) return 0; const pre = this.pre(), M = new Map(); for (const [a, b] of map) M.set((pre + a).toLowerCase(), b == null ? null : pre + b);
    let changed = 0;
    try { for (const it of (await this.plList()).items) { try {
      const ps = ((await this.plGet(it.name)).entries || []).map(e => e.path), np = [], seen = new Set(); let ch = false;
      for (let p of ps) { const lk = String(p).toLowerCase(); let re = false; if (M.has(lk)) { ch = re = true; p = M.get(lk); if (p == null) continue; }
        if (re && seen.has(p.toLowerCase())) continue; seen.add(p.toLowerCase()); np.push(p); }
      if (ch) { await this.plSave(it.name, np); changed++; }
    } catch (e) {} } } catch (e) {}
    return changed;
  };
  /** 本地索引就地改，不用等播放器重新扫描（null = 删掉） */
  P.libPatchIndex = function (map) {
    try {
      const f = path.join(this.dataDir, 'music_pathindex.json'), j = JSON.parse(fs.readFileSync(f, 'utf8')), pre = this.pre(), M = new Map();
      for (const [a, b] of map) M.set((pre + a).toLowerCase(), b == null ? null : pre + b);
      const gone = new Set();
      j.entries = j.entries.filter(e => { const k = e[0].toLowerCase(); if (!M.has(k)) return true; if (M.get(k) == null) { gone.add(e[1]); return false; } e[0] = M.get(k); return true; });
      fs.writeFileSync(f, JSON.stringify(j)); this.pidx = this.mkPidx(j);
      if (gone.size && this.dms) this.dms.songs = this.dms.songs.filter(x => !gone.has(x.url));
    } catch (e) {}
  };
  P.libApply = function (mv) {
    const moves = [].concat(mv || []).map(m => { const a = this.cleanPath(m.from), b = this.cleanPath(m.to); if (!a.startsWith('/Music/') || !b.startsWith('/Music/')) throw new Error('只整理 /Music 里面的'); return [a, b]; });
    const j = this.libBegin('organize', moves.length);
    return this.libRun(j, async () => {
      const moved = await this.libMoves(j, moves);
      if (moved.length) fs.writeFileSync(lastFile(this), JSON.stringify({ at: Date.now(), moves: moved }));
      j.cur = '改歌单里的路径'; const map = new Map(moved); await this.libRemap(map); this.libPatchIndex(map); this.libRescan();
    });
  };
  P.libUndo = function () {
    const f = lastFile(this); if (!fs.existsSync(f)) throw new Error('没有可以撤销的整理');
    const moves = JSON.parse(fs.readFileSync(f, 'utf8')).moves.slice().reverse().map(m => [m[1], m[0]]);
    const j = this.libBegin('undo', moves.length);
    return this.libRun(j, async () => {
      const moved = await this.libMoves(j, moves); j.cur = '改歌单里的路径'; const map = new Map(moved); await this.libRemap(map); this.libPatchIndex(map); this.libRescan();
      if (!j.failed) fs.renameSync(f, path.join(this.dataDir, 'music_organize_undone_' + Date.now() + '.json'));
    });
  };
  P.libDupDel = function (items) {
    const del = [].concat(items || []).map(x => { const p = this.cleanPath(x.path), k = x.keep ? this.cleanPath(x.keep) : ''; if (!p.startsWith('/Music/')) throw new Error('只删 /Music 里面的'); if (p === k) throw new Error('不能把要留的那份也删了'); return [p, k]; });
    const j = this.libBegin('dupdel', del.length);
    return this.libRun(j, async () => {
      const map = new Map(), gone = new Map();
      await this.withFtp(async c => { for (const [p, k] of del) { if (j.stop) break; j.cur = nameOf(p);
        try { await c.dele(p); map.set(p, k || null); gone.set(p, null); } catch (e) { j.failed++; j.errs.push(nameOf(p) + '：' + e.message); } j.done++; } });
      j.cur = '改歌单里的路径'; await this.libRemap(map); this.libPatchIndex(gone); this.libRescan();
    });
  };

  /* 让播放器更新曲库并等它更新完：FTP 轻碰一下 → 盯着曲库更新编号（GetSystemUpdateID）和歌曲总数，一变并稳定下来 → 重新读曲库。最多 15 分钟 */
  P.libRescan = function () {
    if (this.rs && this.rs.state === 'run') return this.rs;
    const j = this.rs = { state: 'run', t0: Date.now(), msg: '轻碰一下播放器…', pct: 2, step: 1 };
    const sysId = async () => { try { const x = await this.soap(this.sUrl(), 'urn:schemas-upnp-org:service:ContentDirectory:1', 'GetSystemUpdateID', {}, 8000); return (/<Id>\s*([^<]*?)\s*<\/Id>/.exec(x) || [])[1] || ''; } catch (e) { return ''; } };
    const total = async () => { try { return (await this.browse('1', 0, 1)).total; } catch (e) { return -1; } };
    (async () => {
      try {
        const id0 = await sysId(), n0 = await total(); Object.assign(j, { id0, n0 });
        try { await this.withFtp(c => c.list('/')); } catch (e) {}
        Object.assign(j, { pct: 5, step: 2, msg: '等播放器开始更新曲库…' }); const tw = Date.now();
        const end = Date.now() + 15 * 60e3; let lastId = id0, lastN = n0, stable = 0, moved = false;
        while (Date.now() < end) {
          await new Promise(r => setTimeout(r, 8000));
          const id = await sysId(), n = await total(); if (!id && n < 0) continue;
          if (id !== id0 || n !== n0) moved = true;
          if (!moved) j.pct = 5 + Math.min(30, Math.floor((Date.now() - tw) / 10000)); else { j.step = 3; j.pct = Math.max(j.pct, 40 + stable * 12); }
          if (moved) { stable = id === lastId && n === lastN ? stable + 1 : 0; j.msg = '播放器正在更新曲库…（现在 ' + n + ' 首）'; if (stable >= 2) break; }
          lastId = id; lastN = n; j.id = id; j.n = n;
        }
        if (!moved) Object.assign(j, { state: 'timeout', msg: '15 分钟里播放器的曲库没有变化（可能本来就是最新的，或者播放器息屏了）' });
        else { Object.assign(j, { step: 4, pct: 70, msg: '重新读歌曲列表…' }); this.dmsProg = [0, 0]; const tk = setInterval(() => { if (j.step === 4 && this.dmsProg && this.dmsProg[1]) j.pct = 70 + Math.floor(15 * Math.min(1, this.dmsProg[0] / this.dmsProg[1])); else if (j.step === 5) j.pct = Math.min(99, j.pct + 1); }, 700);
          try { await this.dmsAll(true); } catch (e) {} Object.assign(j, { step: 5, pct: 85, msg: '重新读文件夹…' }); try { await this.pathIndex(true); } catch (e) {} clearInterval(tk); j.pct = 100; const n = await total(); Object.assign(j, { n, state: 'done', msg: '播放器曲库已更新：' + n + ' 首（之前 ' + n0 + ' 首）' }); }
      } catch (e) { Object.assign(j, { state: 'err', msg: e.message }); }
      j.t1 = Date.now();
    })();
    return j;
  };

  P.api = async function (u, body) {
    const p = u.pathname.replace(/^\/api\/music\/?/, ''); body = body || {};
    if (p.startsWith('lib/') && p !== 'lib/del') {
      const a = p.slice(4);
      if (a === 'dups') return this.libDups(!!body.refresh);
      if (a === 'plan') { if (body.refresh) await this.pathIndex(true); return this.libPlan(body.artistMin || 3, body.albumMin || 3, !!body.memory); }
      if (a === 'apply') return this.libApply(body.moves);
      if (a === 'undo') return this.libUndo();
      if (a === 'dupdel') return this.libDupDel(body.items);
      if (a === 'job') return { job: this.libJobView(), canUndo: fs.existsSync(lastFile(this)) };
      if (a === 'rescan') { if (body.start) this.libRescan(); return { rescan: this.rs || { state: 'idle' } }; }
      if (a === 'stop') { if (this.libJob) this.libJob.stop = true; return {}; }
      throw new Error('不认识 lib/' + a);
    }
    return baseApi.call(this, u, body);
  };
};
