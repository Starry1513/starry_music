package com.starry.music;

import java.io.*;
import java.util.*;
import org.json.*;

/**
 * 曲库整理：重复歌曲、按歌手 / 专辑自动整理（可撤销）。
 * 歌曲信息来自播放器的「文件夹」索引（core.pidx：路径 → 歌名 / 歌手 / 专辑 / 大小 / 时长），文件操作走 FTP。
 * 移动、删除之后会同步改歌单里的路径，并就地更新本地索引，不用等播放器重新扫描。
 */
public class Lib {
    final Core core; final Meta meta;
    Lib(Core c, Meta m) { core = c; meta = m; }

    static final String[] MEMORY = { "/Music/Downloads/Fabulous", "/Music/yujiang" };   // 记忆文件夹（朋友的歌单、网易云歌单），默认不动
    static final String[] KEEP_DIRS = { "/Music", "/Music/待分类", "/Music/歌手", "/Music/纯音乐", "/Music/Downloads", "/Music/yujiang", "/Music/Downloads/Fabulous" };

    String ftp(String p) { String pre = core.pre(); return p.startsWith(pre + "/") ? p.substring(pre.length()) : p; }
    static String dirOf(String p) { int i = p.lastIndexOf('/'); return i <= 0 ? "/" : p.substring(0, i); }
    static String nameOf(String p) { return p.substring(p.lastIndexOf('/') + 1); }
    static String safe(String s) { s = String.valueOf(s).replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim(); while (s.endsWith(".")) s = s.substring(0, s.length() - 1).trim(); if (s.length() > 80) s = s.substring(0, 80).trim(); return s; }

    /** 播放器内置存储 /Music 下的所有歌（存储卡上的 FTP 碰不到，不算） */
    List<JSONObject> songs(boolean refresh) throws Exception {
        core.pathIndex(refresh);
        List<JSONObject> o = new ArrayList<JSONObject>(); String pre = core.pre() + "/Music/";
        if (core.pidx != null) for (JSONObject x : core.pidx.values()) { String p = x.optString("_path"); if (p.startsWith(pre) && Meta.AUDIO.matcher(p).find()) o.add(x); }
        return o;
    }
    String title(JSONObject x) { String t = x.optString("title").trim(); return t.isEmpty() ? Meta.stripNo(nameOf(x.optString("_path"))) : t; }
    String artist1(JSONObject x) { String a = meta.canonArtist(x.optString("artist"), 1).trim(); return a.matches("(?i)unknown|未知|未知歌手|群星|various artists?|va") ? "" : a; }   // 群星 = 合辑，不算一个歌手
    static String fmt(String p) { int i = p.lastIndexOf('.'); return i < 0 ? "" : p.substring(i + 1).toLowerCase(Locale.ROOT); }
    static boolean lossless(String f) { return f.matches("flac|ape|wav|aiff?|dsf|dff|alac"); }

    /* ======================= 重复歌曲 ======================= */
    JSONObject dups(boolean refresh) throws Exception {
        final List<JSONObject> S = songs(refresh); int n = S.size();
        int[] par = new int[n]; for (int i = 0; i < n; i++) par[i] = i;
        Map<String, Integer> bySize = new HashMap<String, Integer>(); Map<String, List<Integer>> byName = new HashMap<String, List<Integer>>();
        for (int i = 0; i < n; i++) {
            JSONObject x = S.get(i); long sz = x.optLong("size"); double d = x.optDouble("dur", 0);
            if (sz > 0) { String k = sz + "|" + Math.round(d); Integer j = bySize.get(k); if (j != null) union(par, i, j); else bySize.put(k, i); }
            String tk = meta.core(title(x)), ak = meta.norm(artist1(x));
            if (tk.length() >= 1 && d > 0) { String k = tk + "|" + ak; List<Integer> L = byName.get(k); if (L == null) byName.put(k, L = new ArrayList<Integer>()); L.add(i); }
        }
        for (List<Integer> L : byName.values()) for (int a = 0; a < L.size(); a++) for (int b = a + 1; b < L.size(); b++)
            if (Math.abs(S.get(L.get(a)).optDouble("dur") - S.get(L.get(b)).optDouble("dur")) <= 2.5) union(par, L.get(a), L.get(b));
        Map<Integer, List<JSONObject>> G = new LinkedHashMap<Integer, List<JSONObject>>();
        for (int i = 0; i < n; i++) { int r = find(par, i); List<JSONObject> L = G.get(r); if (L == null) G.put(r, L = new ArrayList<JSONObject>()); L.add(S.get(i)); }
        JSONArray out = new JSONArray(); int exactN = 0; long free = 0;
        for (List<JSONObject> L : G.values()) {
            if (L.size() < 2) continue;
            Collections.sort(L, new Comparator<JSONObject>() { public int compare(JSONObject a, JSONObject b) { return Double.compare(score(b), score(a)); } });
            JSONObject keep = L.get(0); JSONArray items = new JSONArray(); boolean allSame = true;
            for (JSONObject x : L) {
                boolean same = x != keep && x.optLong("size") > 0 && x.optLong("size") == keep.optLong("size") && Math.round(x.optDouble("dur")) == Math.round(keep.optDouble("dur"));
                if (x != keep && !same) allSame = false; if (same) { exactN++; free += x.optLong("size"); }
                String p = x.optString("_path");
                items.put(new JSONObject().put("path", p).put("ftp", ftp(p)).put("title", title(x)).put("artist", x.optString("artist")).put("album", x.optString("album"))
                    .put("size", x.optLong("size")).put("dur", x.optDouble("dur", 0)).put("fmt", fmt(p)).put("sr", x.optInt("sr")).put("bits", x.optInt("bits"))
                    .put("keep", x == keep).put("same", same).put("del", same));
            }
            out.put(new JSONObject().put("title", title(keep)).put("artist", keep.optString("artist")).put("exact", allSame).put("items", items));
        }
        // 完全一样的排前面
        List<JSONObject> gl = new ArrayList<JSONObject>(); for (int i = 0; i < out.length(); i++) gl.add(out.getJSONObject(i));
        Collections.sort(gl, new Comparator<JSONObject>() { public int compare(JSONObject a, JSONObject b) { return Boolean.compare(b.optBoolean("exact"), a.optBoolean("exact")); } });
        JSONArray o2 = new JSONArray(); for (JSONObject g : gl) o2.put(g);
        return new JSONObject().put("groups", o2).put("songs", n).put("exactN", exactN).put("free", free).put("indexTs", core.pidxTs);
    }
    /** 留哪份：无损 > 高位深/采样率 > 已经整理好的位置 > 文件名里没有 (1) > 路径短 */
    double score(JSONObject x) {
        String p = x.optString("_path"), f = fmt(p); double s = 0;
        if (lossless(f)) s += 1000; if (f.equals("flac")) s += 50;
        s += x.optInt("bits") * 4 + x.optInt("sr") / 1000.0;
        if (p.contains("/Music/歌手/")) s += 30; if (p.contains("/Music/待分类/")) s -= 20;
        if (nameOf(p).matches(".*[（(]\\d+[)）]\\.[^.]+$")) s -= 15;
        s -= p.length() / 100.0; return s;
    }
    static int find(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }
    static void union(int[] p, int a, int b) { a = find(p, a); b = find(p, b); if (a != b) p[b] = a; }

    /* ======================= 自动整理 ======================= */
    boolean inMemory(String ftpPath) { for (String m : MEMORY) if (ftpPath.startsWith(m + "/")) return true; return false; }
    JSONObject plan(int artistMin, int albumMin, boolean memory) throws Exception {
        List<JSONObject> all = songs(false); Set<String> pl = meta.playlisty();
        List<JSONObject> S = new ArrayList<JSONObject>(); int skipMem = 0, skipInst = 0, skipNoArtist = 0;
        for (JSONObject x : all) {
            String f = ftp(x.optString("_path"));
            if (!memory && inMemory(f)) { skipMem++; continue; }
            if (f.startsWith("/Music/纯音乐/")) { skipInst++; continue; }
            if (artist1(x).isEmpty()) { skipNoArtist++; continue; }
            S.add(x);
        }
        final Map<String, List<JSONObject>> byA = new LinkedHashMap<String, List<JSONObject>>(); Map<String, String> nameA = new HashMap<String, String>();
        for (JSONObject x : S) { String a = artist1(x), k = meta.norm(a); List<JSONObject> L = byA.get(k); if (L == null) { byA.put(k, L = new ArrayList<JSONObject>()); nameA.put(k, a); } L.add(x); }
        Set<String> taken = new HashSet<String>(); for (JSONObject x : all) taken.add(ftp(x.optString("_path")).toLowerCase(Locale.ROOT));
        JSONArray groups = new JSONArray(); int moveN = 0, stayFew = 0, already = 0, clash = 0;
        List<String> keys = new ArrayList<String>(byA.keySet());
        Collections.sort(keys, new Comparator<String>() { public int compare(String a, String b) { return byA.get(b).size() - byA.get(a).size(); } });
        for (String k : keys) {
            List<JSONObject> L = byA.get(k); String an = safe(nameA.get(k));
            if (L.size() < artistMin) { stayFew += L.size(); continue; }
            Map<String, Integer> alN = new HashMap<String, Integer>(); Map<String, String> alName = new HashMap<String, String>();
            for (JSONObject x : L) { String al = x.optString("album").trim(); if (al.isEmpty() || pl.contains(al.toLowerCase(Locale.ROOT))) continue; String ak = meta.norm(al); alN.put(ak, alN.containsKey(ak) ? alN.get(ak) + 1 : 1); if (!alName.containsKey(ak)) alName.put(ak, meta.S(al)); }
            JSONArray mv = new JSONArray(); int stay = 0;
            for (JSONObject x : L) {
                String from = ftp(x.optString("_path")), al = x.optString("album").trim(), ak = meta.norm(al);
                String dir = "/Music/歌手/" + an + (alN.containsKey(ak) && alN.get(ak) >= albumMin ? "/" + safe(alName.get(ak)) : "");
                String to = dir + "/" + nameOf(from);
                if (to.equalsIgnoreCase(from)) { already++; stay++; continue; }
                if (taken.contains(to.toLowerCase(Locale.ROOT))) { clash++; mv.put(new JSONObject().put("from", from).put("to", to).put("clash", true).put("title", title(x))); continue; }
                taken.add(to.toLowerCase(Locale.ROOT));
                mv.put(new JSONObject().put("from", from).put("to", to).put("title", title(x)).put("album", al)); moveN++;
            }
            if (mv.length() > 0) groups.put(new JSONObject().put("artist", an).put("n", L.size()).put("stay", stay).put("moves", mv));
        }
        return new JSONObject().put("groups", groups).put("moveN", moveN).put("stayFew", stayFew).put("already", already).put("clash", clash)
            .put("skipMem", skipMem).put("skipInst", skipInst).put("skipNoArtist", skipNoArtist).put("songs", all.size()).put("artistMin", artistMin).put("albumMin", albumMin);
    }

    /* ======================= 后台任务（移动 / 删除 / 撤销） ======================= */
    static class Job { String kind, state = "run", cur = "", err = ""; int total, done, failed; List<String> errs = new ArrayList<String>(); long t0 = System.currentTimeMillis(), t1; volatile boolean stop; }
    volatile Job job;
    JSONObject jobView() throws JSONException {
        Job j = job; if (j == null) return null; JSONArray e = new JSONArray(); for (int i = 0; i < Math.min(10, j.errs.size()); i++) e.put(j.errs.get(i));
        return new JSONObject().put("kind", j.kind).put("state", j.state).put("cur", j.cur).put("total", j.total).put("done", j.done).put("failed", j.failed).put("err", j.err).put("errs", e)
            .put("ms", (j.t1 > 0 ? j.t1 : System.currentTimeMillis()) - j.t0).put("canUndo", new File(core.dir, "organize_last.json").exists());
    }
    Job begin(String kind, int total) throws IOException { Job o = job; if (o != null && o.state.equals("run")) throw new IOException("上一个整理任务还没做完"); Job j = new Job(); j.kind = kind; j.total = total; job = j; return j; }

    /** 一批移动：from/to 都是 FTP 路径。moved 记下成功的，用来改歌单、改索引、写撤销记录 */
    void doMoves(final Job j, final List<String[]> moves, final List<String[]> moved) throws Exception {
        core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception {
            Map<String, Set<String>> have = new HashMap<String, Set<String>>(); Set<String> made = new HashSet<String>();
            for (String[] m : moves) {
                if (j.stop) break; j.cur = nameOf(m[0]);
                try {
                    String d = dirOf(m[1]);
                    if (!made.contains(d)) { c.mkdirs(d); made.add(d); }
                    Set<String> h = have.get(d); if (h == null) { h = new HashSet<String>(); for (Ftp.Entry e : c.list(d)) h.add(e.name.toLowerCase(Locale.ROOT)); have.put(d, h); }
                    if (h.contains(nameOf(m[1]).toLowerCase(Locale.ROOT))) throw new IOException("那里已经有同名的文件，没动");
                    c.rename(m[0], m[1]); h.add(nameOf(m[1]).toLowerCase(Locale.ROOT)); moved.add(m);
                } catch (Exception e) { j.failed++; j.errs.add(nameOf(m[0]) + "：" + e.getMessage()); }
                j.done++;
            }
            // 搬空了的文件夹顺手删掉（只删真的空的；A&K 的 RMD 会连里面的东西一起删，所以每个都先确认是空的）
            Set<String> dirs = new TreeSet<String>(Collections.reverseOrder()); for (String[] m : moved) for (String d = dirOf(m[0]); d.startsWith("/Music/") ; d = dirOf(d)) dirs.add(d);
            for (String d : dirs) { if (Arrays.asList(KEEP_DIRS).contains(d)) continue; try { if (c.list(d).isEmpty()) c.rmd(d); } catch (Exception ignored) {} }
            return null;
        } });
    }
    /** 歌单里的路径跟着换（播放器路径 = 内置存储前缀 + FTP 路径） */
    int remapPlaylists(Map<String, String> map) {
        if (map.isEmpty()) return 0; int changed = 0; String pre = core.pre();
        Map<String, String> M = new HashMap<String, String>(); for (Map.Entry<String, String> e : map.entrySet()) M.put((pre + e.getKey()).toLowerCase(Locale.ROOT), e.getValue() == null ? null : pre + e.getValue());
        try {
            JSONArray pls = core.plList().getJSONArray("items");
            for (int i = 0; i < pls.length(); i++) {
                String n = pls.getJSONObject(i).getString("name");
                try {
                    JSONArray e = core.plGet(n).getJSONArray("entries"); JSONArray np = new JSONArray(); boolean ch = false; Set<String> seen = new HashSet<String>();
                    for (int k = 0; k < e.length(); k++) {
                        String p = e.getJSONObject(k).getString("path"), lk = p.toLowerCase(Locale.ROOT); boolean re = false;
                        if (M.containsKey(lk)) { ch = true; re = true; p = M.get(lk); if (p == null) continue; }
                        if (re && seen.contains(p.toLowerCase(Locale.ROOT))) continue;   // 删重复时两份都在歌单里：只留一条
                        seen.add(p.toLowerCase(Locale.ROOT)); np.put(p);
                    }
                    if (ch) { core.plSave(n, np); changed++; }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return changed;
    }
    /** 本地索引就地改，不用等播放器重新扫描（null = 删掉） */
    void patchIndex(Map<String, String> map) {
        try {
            File f = new File(core.dir, "pathindex.json"); JSONObject j = new JSONObject(Core.read(f)); JSONArray a = j.getJSONArray("entries"), b = new JSONArray(); String pre = core.pre();
            Map<String, String> M = new HashMap<String, String>(); for (Map.Entry<String, String> e : map.entrySet()) M.put((pre + e.getKey()).toLowerCase(Locale.ROOT), e.getValue() == null ? null : pre + e.getValue());
            for (int i = 0; i < a.length(); i++) { JSONObject x = a.getJSONObject(i); String k = x.optString("_path").toLowerCase(Locale.ROOT); if (M.containsKey(k)) { if (M.get(k) == null) continue; x.put("_path", M.get(k)); } b.put(x); }
            j.put("entries", b); Core.write(f, j.toString()); core.mkPidx(j);
        } catch (Exception ignored) {}
    }

    JSONObject apply(JSONArray mv) throws Exception {
        final List<String[]> moves = new ArrayList<String[]>();
        for (int i = 0; i < mv.length(); i++) { JSONObject m = mv.getJSONObject(i); String a = Core.cleanPath(m.getString("from")), b = Core.cleanPath(m.getString("to")); if (!a.startsWith("/Music/") || !b.startsWith("/Music/")) throw new IOException("只整理 /Music 里面的"); moves.add(new String[]{ a, b }); }
        final Job j = begin("organize", moves.size());
        core.bg.execute(new Runnable() { public void run() {
            List<String[]> moved = new ArrayList<String[]>();
            try {
                doMoves(j, moves, moved);
                JSONArray log = new JSONArray(); Map<String, String> map = new HashMap<String, String>();
                for (String[] m : moved) { log.put(new JSONArray().put(m[0]).put(m[1])); map.put(m[0], m[1]); }
                if (moved.size() > 0) Core.write(new File(core.dir, "organize_last.json"), new JSONObject().put("at", System.currentTimeMillis()).put("moves", log).toString());
                j.cur = "改歌单里的路径"; remapPlaylists(map); patchIndex(map); rescanStart();
                j.state = j.stop ? "stop" : j.failed > 0 ? "part" : "done";
            } catch (Exception e) { j.state = "err"; j.err = String.valueOf(e.getMessage()); }
            j.t1 = System.currentTimeMillis(); j.cur = "";
        } });
        return new JSONObject().put("job", jobView());
    }
    JSONObject undo() throws Exception {
        final File f = new File(core.dir, "organize_last.json"); if (!f.exists()) throw new IOException("没有可以撤销的整理");
        JSONArray a = new JSONObject(Core.read(f)).getJSONArray("moves"); final List<String[]> moves = new ArrayList<String[]>();
        for (int i = a.length() - 1; i >= 0; i--) moves.add(new String[]{ a.getJSONArray(i).getString(1), a.getJSONArray(i).getString(0) });
        final Job j = begin("undo", moves.size());
        core.bg.execute(new Runnable() { public void run() {
            List<String[]> moved = new ArrayList<String[]>();
            try {
                doMoves(j, moves, moved); Map<String, String> map = new HashMap<String, String>(); for (String[] m : moved) map.put(m[0], m[1]);
                j.cur = "改歌单里的路径"; remapPlaylists(map); patchIndex(map); rescanStart();
                if (j.failed == 0) f.renameTo(new File(core.dir, "organize_undone_" + System.currentTimeMillis() + ".json"));
                j.state = j.failed > 0 ? "part" : "done";
            } catch (Exception e) { j.state = "err"; j.err = String.valueOf(e.getMessage()); }
            j.t1 = System.currentTimeMillis(); j.cur = "";
        } });
        return new JSONObject().put("job", jobView());
    }
    JSONObject dupDelete(JSONArray items) throws Exception {
        final List<String[]> del = new ArrayList<String[]>();   // [要删的, 留下的]（都是 FTP 路径）
        for (int i = 0; i < items.length(); i++) { JSONObject x = items.getJSONObject(i); String p = Core.cleanPath(x.getString("path")), k = Core.cleanPath(x.optString("keep", "")); if (!p.startsWith("/Music/")) throw new IOException("只删 /Music 里面的"); if (p.equals(k)) throw new IOException("不能把要留的那份也删了"); del.add(new String[]{ p, k }); }
        final Job j = begin("dupdel", del.size());
        core.bg.execute(new Runnable() { public void run() {
            final Map<String, String> map = new HashMap<String, String>(); final Map<String, String> gone = new HashMap<String, String>();
            try {
                core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception {
                    for (String[] d : del) { if (j.stop) break; j.cur = nameOf(d[0]);
                        try { c.dele(d[0]); map.put(d[0], d[1].isEmpty() ? null : d[1]); gone.put(d[0], null); } catch (Exception e) { j.failed++; j.errs.add(nameOf(d[0]) + "：" + e.getMessage()); }
                        j.done++; }
                    return null; } });
                j.cur = "改歌单里的路径"; remapPlaylists(map); patchIndex(gone); rescanStart();
                j.state = j.stop ? "stop" : j.failed > 0 ? "part" : "done";
            } catch (Exception e) { j.state = "err"; j.err = String.valueOf(e.getMessage()); }
            j.t1 = System.currentTimeMillis(); j.cur = "";
        } });
        return new JSONObject().put("job", jobView());
    }

    /** 从播放器上删掉几首歌（搜索结果 / 曲库里点“删除”）：按 url 找到文件 → FTP 删 → 歌单里去掉这几首 → 本地索引同步改，不用等播放器重扫 */
    JSONObject del(JSONArray items) throws Exception {
        try { core.pathIndex(false); } catch (Exception ignored) {}
        String pre = core.pre(); JSONArray res = new JSONArray(); final List<String[]> todo = new ArrayList<String[]>();
        for (int i = 0; i < Math.min(200, items.length()); i++) {
            JSONObject x = items.getJSONObject(i); String u = x.optString("url"), p = core.pidxUrl == null ? null : core.pidxUrl.get(u);
            if (p == null) { try { core.pathIndex(true); } catch (Exception ignored) {} p = core.pidxUrl == null ? null : core.pidxUrl.get(u); }
            if (p == null) { res.put(new JSONObject().put("title", x.optString("title")).put("ok", 0).put("err", "找不到这首歌的文件位置")); continue; }
            if (!p.startsWith(pre + "/")) { res.put(new JSONObject().put("title", x.optString("title")).put("ok", 0).put("err", "在存储卡上，FTP 碰不到，只能在播放器上自己删")); continue; }
            todo.add(new String[]{ p.substring(pre.length()), u, x.optString("title") });
        }
        final Map<String, String> gone = new HashMap<String, String>(); final JSONArray r2 = res; final List<String> urls = new ArrayList<String>();
        if (!todo.isEmpty()) core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception {
            for (String[] d : todo) { try { c.dele(d[0]); gone.put(d[0], null); urls.add(d[1]); r2.put(new JSONObject().put("title", d[2]).put("path", d[0]).put("ok", 1)); } catch (Exception e) { r2.put(new JSONObject().put("title", d[2]).put("ok", 0).put("err", String.valueOf(e.getMessage()))); } }
            return null; } });
        int pl = remapPlaylists(gone); patchIndex(gone); if (!urls.isEmpty()) rescanStart();
        try { Map<String, JSONObject> D = core.meta.dmsByUrl; if (D != null) { Map<String, JSONObject> M = new HashMap<String, JSONObject>(D); for (String u : urls) M.remove(u); core.meta.dmsByUrl = M; } } catch (Exception ignored) {}
        return new JSONObject().put("items", res).put("deleted", urls.size()).put("playlists", pl);
    }

    /* ======================= 让播放器更新曲库，并等它更新完 =======================
     * 播放器没有“立刻扫描”的遥控接口；它发现文件变了会自己更新曲库（一般几分钟）。这里做三件事：
     * 1) 轻碰一下：FTP 连一下再断开（File Drop 会话结束常会让它开始更新）；2) 盯着曲库的「更新编号」(GetSystemUpdateID) 和歌曲总数，
     * 一变、并且稳定下来，就算更新完；3) 马上重新读曲库（歌曲索引 + 文件夹索引），搜索、重复歌曲、存储都用新的。最多等 15 分钟。 */
    volatile JSONObject rs = null;
    String sysId() { try { return core.soapRetry("cd", Upnp.CD, "GetSystemUpdateID", new String[0][], 8000).replaceAll("(?s).*<Id>\\s*([^<]*?)\\s*</Id>.*", "$1"); } catch (Exception e) { return ""; } }
    int songTotal() { try { return core.browse("1", 0, 1).optInt("total", -1); } catch (Exception e) { return -1; } }
    synchronized JSONObject rescanStart() throws JSONException {
        if (rs != null && "run".equals(rs.optString("state"))) return rs;
        final JSONObject j = new JSONObject().put("state", "run").put("t0", System.currentTimeMillis()).put("msg", "轻碰一下播放器…").put("pct", 2).put("step", 1); rs = j;
        new Thread(new Runnable() { public void run() {
            try {
                String id0 = sysId(); int n0 = songTotal();
                Core.put(j, "id0", id0); Core.put(j, "n0", n0);
                try { core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception { c.list("/"); return null; } }); } catch (Exception ignored) {}
                Core.put(j, "pct", 5); Core.put(j, "step", 2); Core.put(j, "msg", "等播放器开始更新曲库…"); final long tw = System.currentTimeMillis();
                long end = System.currentTimeMillis() + 15 * 60000L; String lastId = id0; int lastN = n0, stable = 0; boolean moved = false;
                while (System.currentTimeMillis() < end) {
                    Thread.sleep(8000);
                    String id = sysId(); int n = songTotal(); if (id.isEmpty() && n < 0) continue;
                    if (!id.equals(id0) || n != n0) moved = true;
                    if (!moved) Core.put(j, "pct", 5 + (int) Math.min(30, (System.currentTimeMillis() - tw) / 10000));   // 等它开始：最多走到 35%
                    else { Core.put(j, "step", 3); Core.put(j, "pct", Math.max(j.optInt("pct"), 40 + stable * 12)); }
                    if (moved) { if (id.equals(lastId) && n == lastN) stable++; else stable = 0; Core.put(j, "msg", "播放器正在更新曲库…（现在 " + n + " 首）"); if (stable >= 2) break; }
                    lastId = id; lastN = n; Core.put(j, "id", id); Core.put(j, "n", n);
                }
                if (!moved) { Core.put(j, "state", "timeout"); Core.put(j, "msg", "15 分钟里播放器的曲库没有变化（可能本来就是最新的，或者播放器息屏了）"); }
                else {
                    final int nn = Math.max(1, songTotal()); Core.put(j, "step", 4); Core.put(j, "msg", "重新读歌曲列表…"); Core.put(j, "pct", 70);
                    final boolean[] fin = {false};
                    Thread prog = new Thread(new Runnable() { public void run() { while (!fin[0]) { try { Thread.sleep(700); } catch (InterruptedException e) { return; }
                        int st = j.optInt("step"); if (st == 4) { int[] p = meta.dmsProg; if (p[1] > 0) Core.put(j, "pct", 70 + 15 * Math.min(p[0], p[1]) / p[1]); }
                        else if (st == 5) Core.put(j, "pct", 85 + 14 * Math.min(core.pidxCount, nn) / nn); } } }); prog.start();
                    try { meta.dms(true); } catch (Exception ignored) {}
                    Core.put(j, "step", 5); Core.put(j, "msg", "重新读文件夹…"); Core.put(j, "pct", 85); core.pidxCount = 0;
                    try { core.pathIndex(true); } catch (Exception ignored) {}
                    fin[0] = true; Core.put(j, "pct", 100);
                    int n = songTotal(); Core.put(j, "n", n); Core.put(j, "state", "done"); Core.put(j, "msg", "播放器曲库已更新：" + n + " 首（之前 " + j.optInt("n0") + " 首）");
                }
            } catch (Exception e) { Core.put(j, "state", "err"); Core.put(j, "msg", String.valueOf(e.getMessage())); }
            Core.put(j, "t1", System.currentTimeMillis());
        } }, "rescan").start();
        return j;
    }
    JSONObject rescanView() throws JSONException { JSONObject j = rs; if (j == null) return new JSONObject().put("state", "idle"); synchronized (j) { return new JSONObject(j.toString()); } }

    public JSONObject api(String a, JSONObject b) throws Exception {
        if (a.equals("dups")) return dups(b.optBoolean("refresh"));
        if (a.equals("plan")) { if (b.optBoolean("refresh")) core.pathIndex(true); return plan(b.optInt("artistMin", 3), b.optInt("albumMin", 3), b.optBoolean("memory")); }
        if (a.equals("apply")) return apply(b.getJSONArray("moves"));
        if (a.equals("undo")) return undo();
        if (a.equals("dupdel")) return dupDelete(b.getJSONArray("items"));
        if (a.equals("del")) return del(b.getJSONArray("items"));
        if (a.equals("rescan")) { if (b.optBoolean("start")) rescanStart(); return new JSONObject().put("rescan", rescanView()); }
        if (a.equals("job")) return new JSONObject().put("job", jobView()).put("canUndo", new File(core.dir, "organize_last.json").exists());
        if (a.equals("stop")) { Job j = job; if (j != null) j.stop = true; return new JSONObject(); }
        throw new IOException("不认识 lib/" + a);
    }
}
