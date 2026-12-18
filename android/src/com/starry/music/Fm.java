package com.starry.music;

import java.io.*;
import java.util.*;
import org.json.*;

/**
 * 文件管理（双栏，像 MT 管理器）：播放器（FTP）和这台设备两边，复制 / 移动 / 删除 / 改名 / 新建文件夹。
 * 路径写成 "ca:/Music/xx" 或 "dev:/storage/emulated/0/xx"。复制、移动、删除在后台跑，一次一个任务，fm/job 看进度。
 */
public class Fm {
    final Core core;
    Fm(Core c) { core = c; }

    /* ---------- 路径 ---------- */
    static boolean isCa(String p) { return p.startsWith("ca:"); }
    static String raw(String p) { String r = p.substring(p.indexOf(':') + 1); return Core.cleanPath(r); }
    static String join(String d, String n) { return (d.equals("/") ? "" : d) + "/" + n; }
    static String base(String p) { return p.substring(p.lastIndexOf('/') + 1); }
    static String parent(String p) { int i = p.lastIndexOf('/'); return i <= 0 ? "/" : p.substring(0, i); }
    static String devRoot() { return android.os.Environment.getExternalStorageDirectory().getAbsolutePath(); }

    boolean devOk() { return android.os.Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager(); }

    /** 自己开一条 FTP 连接（不占 withFtp 的那把锁，长时间复制时别的功能照常用） */
    Ftp open() throws IOException {
        String host = core.ip; if (host == null) throw new IOException("还没找到播放器");
        int port; try { port = Integer.parseInt(core.cfg("ftpPort", "")); } catch (Exception e) { port = 1212; } if (port <= 0) port = 1212;
        String u = core.cfg("ftpUser", ""), p = core.cfg("ftpPass", "");
        return Ftp.open(host, port, u.isEmpty() ? "admin" : u, p.isEmpty() ? "admin" : p);
    }

    static class It { String name; boolean dir; long size; long mtime; }
    List<It> ls(Ftp c, String p) throws IOException {
        List<It> o = new ArrayList<It>();
        if (isCa(p)) { for (Ftp.Entry e : c.list(raw(p))) { It x = new It(); x.name = e.name; x.dir = e.dir; x.size = e.size; o.add(x); } }
        else {
            File[] fs = new File(raw(p)).listFiles();
            if (fs == null) { if (!devOk()) throw new IOException("还没给「所有文件」权限，点上面的「授权」"); throw new IOException("打不开这个文件夹"); }
            for (File f : fs) { It x = new It(); x.name = f.getName(); x.dir = f.isDirectory(); x.size = x.dir ? 0 : f.length(); x.mtime = f.lastModified(); o.add(x); }
        }
        return o;
    }

    public JSONObject api(String a, JSONObject b) throws Exception {
        if (a.equals("ls")) {
            final String p = b.optString("p", "ca:/");
            Ftp c = isCa(p) ? open() : null;
            try {
                List<It> L = ls(c, p);
                Collections.sort(L, new Comparator<It>() { public int compare(It x, It y) { if (x.dir != y.dir) return x.dir ? -1 : 1; return x.name.compareToIgnoreCase(y.name); } });
                JSONArray arr = new JSONArray();
                for (It x : L) { if (!b.optBoolean("hidden") && x.name.startsWith(".")) continue; arr.put(new JSONObject().put("name", x.name).put("dir", x.dir).put("size", x.size).put("mtime", x.mtime)); }
                return new JSONObject().put("p", (isCa(p) ? "ca:" : "dev:") + raw(p)).put("items", arr);
            } finally { if (c != null) c.close(); }
        }
        if (a.equals("info")) return new JSONObject().put("devOk", devOk()).put("devRoot", devRoot()).put("job", jobView());
        if (a.equals("mkdir")) {
            String p = b.getString("p"), n = clean(b.getString("name")), t = join(raw(p), n);
            if (isCa(p)) { Ftp c = open(); try { c.mkd(t); } finally { c.close(); } }
            else if (!new File(t).mkdirs()) throw new IOException("建不了（权限或者重名）");
            return new JSONObject();
        }
        if (a.equals("rename")) {
            String p = b.getString("p"), n = clean(b.getString("name")), r = raw(p), t = join(parent(r), n);
            if (isCa(p)) { Ftp c = open(); try { c.rename(r, t); } finally { c.close(); } }
            else { if (new File(t).exists()) throw new IOException("已经有同名的了"); if (!new File(r).renameTo(new File(t))) throw new IOException("改不了名"); }
            return new JSONObject();
        }
        if (a.equals("op")) return start(b);
        if (a.equals("play")) {   // 播放器上的这几首：在曲库索引里找到播放地址，排成队列从第 index 首开始放
            core.pathIndex(false); JSONArray ps = b.getJSONArray("paths"), items = new JSONArray(); int miss = 0, idx = 0, want = b.optInt("index", 0);
            // 先现场翻这个文件夹（刚传上去的也在），翻不到再查索引
            Map<String, JSONObject> live = new HashMap<String, JSONObject>(); String lastDir = null;
            for (int i = 0; i < ps.length(); i++) { String d = parent(raw(ps.getString(i))); if (d.equals(lastDir)) continue; lastDir = d;
                try { JSONArray L = core.liveDir(core.pre() + d); if (L != null) for (int k = 0; k < L.length(); k++) { JSONObject x = L.getJSONObject(k); String t = x.optString("title").toLowerCase(java.util.Locale.ROOT); live.put(d + "/" + t, x); live.put(d + "/" + t.replaceAll("\\.[^.]+$", ""), x); if (x.optLong("size") > 0) live.put(d + "|" + x.optLong("size"), x); } } catch (Exception ignored) {} }
            for (int i = 0; i < ps.length(); i++) { String p = raw(ps.getString(i)), pl = p.toLowerCase(java.util.Locale.ROOT);
                JSONObject x = live.get(pl); if (x == null) x = live.get(pl.replaceAll("\\.[^./]+$", ""));
                JSONArray sz = b.optJSONArray("sizes"); if (x == null && sz != null && sz.optLong(i) > 0) x = live.get(parent(p) + "|" + sz.optLong(i));   // 播放器拿歌名当标题时，按文件大小对
                if (x == null && core.pidx != null) x = core.pidx.get((core.pre() + p).toLowerCase(java.util.Locale.ROOT));
                if (x == null || x.optString("url").isEmpty()) { miss++; continue; } if (i == want) idx = items.length(); items.put(new JSONObject(x.toString()).put("kind", "song")); }
            if (items.length() == 0) throw new IOException("播放器的曲库里还没有这" + (ps.length() > 1 ? "些" : "首") + "（刚传上去的要等播放器自己更新曲库）");
            return core.play(items, idx).put("miss", miss);
        }
        if (a.equals("job")) return new JSONObject().put("job", jobView());
        if (a.equals("cancel")) { Job j = job; if (j != null) j.cancel = true; return new JSONObject(); }
        throw new IOException("不认识 fm/" + a);
    }
    static String clean(String n) throws IOException { n = String.valueOf(n).trim().replaceAll("[\\\\/:*?\"<>|]", "_"); if (n.isEmpty() || n.equals(".") || n.equals("..")) throw new IOException("名字不能空"); return n; }

    /* ---------- 后台任务 ---------- */
    static class Job {
        String op, dst, cur = "", state = "run", err = ""; int files, doneFiles, skipped, failed; long bytes, doneBytes, t0 = System.currentTimeMillis(), t1;
        volatile boolean cancel; List<String> errs = new ArrayList<String>();
    }
    volatile Job job;
    JSONObject jobView() throws JSONException {
        Job j = job; if (j == null) return null;
        JSONArray e = new JSONArray(); for (int i = 0; i < Math.min(8, j.errs.size()); i++) e.put(j.errs.get(i));
        return new JSONObject().put("op", j.op).put("state", j.state).put("cur", j.cur).put("files", j.files).put("doneFiles", j.doneFiles).put("skipped", j.skipped).put("failed", j.failed)
            .put("bytes", j.bytes).put("doneBytes", j.doneBytes).put("err", j.err).put("errs", e).put("ms", (j.t1 > 0 ? j.t1 : System.currentTimeMillis()) - j.t0).put("dst", j.dst);
    }

    /** 一条要做的事：src 文件 → dst 文件（目录用 mk 先建） */
    static class Step { String src, dst; boolean dir; long size; }

    JSONObject start(JSONObject b) throws Exception {
        Job old = job; if (old != null && old.state.equals("run")) throw new IOException("上一个任务还没做完");
        final String op = b.getString("op"), dst = b.optString("dst", ""), conflict = b.optString("conflict", "rename");
        JSONArray src = b.getJSONArray("src"); final List<String> S = new ArrayList<String>(); for (int i = 0; i < src.length(); i++) S.add(src.getString(i));
        if (S.isEmpty()) throw new IOException("没选东西");
        if (!op.equals("delete")) {
            for (String s : S) {
                if (isCa(s) == isCa(dst) && (raw(dst) + "/").startsWith(raw(s) + "/")) throw new IOException("不能放进它自己里面：" + base(raw(s)));
                if (isCa(s) == isCa(dst) && parent(raw(s)).equals(raw(dst))) throw new IOException("已经在这个文件夹里了");
            }
        }
        final Job j = new Job(); j.op = op; j.dst = dst; job = j;
        core.bg.execute(new Runnable() { public void run() {
            Ftp c = null;
            try {
                boolean needCa = isCa(dst); for (String s : S) needCa |= isCa(s);
                if (needCa) c = open();
                if (op.equals("delete")) del(c, j, S);
                else xfer(c, j, S, dst, op.equals("move"), conflict);
                j.state = j.cancel ? "cancel" : (j.failed > 0 ? "part" : "done");
            } catch (Exception e) { j.state = "err"; j.err = String.valueOf(e.getMessage()); }
            finally { if (c != null) c.close(); j.t1 = System.currentTimeMillis(); j.cur = ""; }
        } });
        return new JSONObject().put("job", jobView());
    }

    /* 删除：先把要删的全列出来（文件在前，文件夹从深到浅） */
    void del(Ftp c, Job j, List<String> S) throws Exception {
        List<String[]> files = new ArrayList<String[]>(), dirs = new ArrayList<String[]>();
        for (String s : S) walk(c, s, files, dirs);
        j.files = files.size(); for (String[] f : files) j.bytes += Long.parseLong(f[1]);
        for (String[] f : files) {
            if (j.cancel) return; j.cur = base(raw(f[0]));
            try { if (isCa(f[0])) c.dele(raw(f[0])); else if (!new File(raw(f[0])).delete()) throw new IOException("删不掉"); j.doneBytes += Long.parseLong(f[1]); }
            catch (Exception e) { j.failed++; j.errs.add(j.cur + "：" + e.getMessage()); }
            j.doneFiles++;
        }
        for (int i = dirs.size() - 1; i >= 0; i--) {
            if (j.cancel) return; String d = dirs.get(i)[0];
            try { if (isCa(d)) c.rmd(raw(d)); else new File(raw(d)).delete(); } catch (Exception e) { j.errs.add(base(raw(d)) + "/：" + e.getMessage()); }
        }
    }
    /** 把 s 展开：文件进 files（路径, 大小），文件夹进 dirs（先父后子） */
    void walk(Ftp c, String s, List<String[]> files, List<String[]> dirs) throws Exception {
        String r = raw(s); boolean isDir = false; long size = 0; boolean found = false;
        if (isCa(s)) { for (It x : ls(c, "ca:" + parent(r))) if (x.name.equals(base(r))) { isDir = x.dir; size = x.size; found = true; } if (!found) throw new IOException("找不到 " + base(r)); }
        else { File f = new File(r); if (!f.exists()) throw new IOException("找不到 " + base(r)); isDir = f.isDirectory(); size = f.length(); }
        walk(c, s, isDir, size, files, dirs);
    }
    void walk(Ftp c, String s, boolean isDir, long size, List<String[]> files, List<String[]> dirs) throws Exception {
        if (!isDir) { files.add(new String[]{ s, String.valueOf(size) }); return; }
        dirs.add(new String[]{ s, "0" });
        String pre = isCa(s) ? "ca:" : "dev:", r = raw(s);
        for (It x : ls(c, s)) walk(c, pre + join(r, x.name), x.dir, x.size, files, dirs);
    }

    /* 复制 / 移动 */
    void xfer(Ftp c, Job j, List<String> S, String dst, boolean move, String conflict) throws Exception {
        String dr = raw(dst); boolean toCa = isCa(dst);
        // 同一边移动：直接改名，不用搬数据
        List<String> rest = new ArrayList<String>();
        if (move) {
            Set<String> have = names(c, dst);
            for (String s : S) {
                if (isCa(s) != toCa) { rest.add(s); continue; }
                String n = base(raw(s)), t = pick(have, n, conflict); j.files++;
                if (t == null) { j.skipped++; j.doneFiles++; continue; }
                j.cur = n;
                try {
                    if (toCa) { if (!t.equals(n) || !have.contains(n)) c.rename(raw(s), join(dr, t)); else { c.dele(join(dr, t)); c.rename(raw(s), join(dr, t)); } }
                    else { File to = new File(dr, t); if (to.exists() && conflict.equals("overwrite")) rmrf(to); if (!new File(raw(s)).renameTo(to)) throw new IOException("移动失败"); }
                    have.add(t);
                } catch (Exception e) { j.failed++; j.errs.add(n + "：" + e.getMessage()); }
                j.doneFiles++;
            }
            if (rest.isEmpty()) return;
            S = rest;
        }
        // 要搬数据的：先展开成一条条
        List<Step> steps = new ArrayList<Step>(); List<String> srcDirs = new ArrayList<String>();
        Set<String> have = names(c, dst);
        for (String s : S) {
            String n = base(raw(s)), t = pick(have, n, conflict);
            if (t == null) { j.skipped++; continue; }
            have.add(t);
            List<String[]> files = new ArrayList<String[]>(), dirs = new ArrayList<String[]>();
            walk(c, s, files, dirs);
            String sr = raw(s), tr = join(dr, t);
            for (String[] d : dirs) { Step st = new Step(); st.dir = true; st.dst = tr + raw(d[0]).substring(sr.length()); steps.add(st); }
            for (String[] f : files) { Step st = new Step(); st.src = f[0]; st.size = Long.parseLong(f[1]); st.dst = tr + raw(f[0]).substring(sr.length()); steps.add(st); j.files++; j.bytes += st.size; }
            if (move) srcDirs.add(s);
        }
        File tmp = new File(core.ctx.getCacheDir(), "fm.tmp");
        for (final Step st : steps) {
            if (j.cancel) return;
            if (st.dir) { if (toCa) c.mkd(st.dst); else new File(st.dst).mkdirs(); continue; }
            j.cur = base(st.dst);
            try {
                copyOne(c, j, st, toCa, tmp);
                if (move) { if (isCa(st.src)) c.dele(raw(st.src)); else new File(raw(st.src)).delete(); }
            } catch (Exception e) { j.failed++; j.errs.add(j.cur + "：" + e.getMessage()); }
            j.doneFiles++;
        }
        tmp.delete();
        // 移动：源文件夹里已经空了才删
        if (move && j.failed == 0 && !j.cancel) for (String s : srcDirs) {
            List<String[]> files = new ArrayList<String[]>(), dirs = new ArrayList<String[]>();
            try { walk(c, s, files, dirs); if (files.isEmpty()) for (int i = dirs.size() - 1; i >= 0; i--) { String d = dirs.get(i)[0]; if (isCa(d)) c.rmd(raw(d)); else new File(raw(d)).delete(); } } catch (Exception ignored) {}
        }
    }
    void copyOne(Ftp c, final Job j, Step st, boolean toCa, File tmp) throws Exception {
        final long base0 = j.doneBytes;
        Ftp.Progress pr = new Ftp.Progress() { public void bytes(int n) { j.doneBytes += n; } };
        boolean fromCa = isCa(st.src);
        if (fromCa && toCa) {                       // 播放器内部复制：先拉到手机缓存，再推回去
            OutputStream o = new FileOutputStream(tmp); try { c.retr(raw(st.src), o, null); } finally { o.close(); }
            InputStream in = new FileInputStream(tmp); try { c.stor(st.dst, in, tmp.length(), pr); } finally { in.close(); }
        } else if (fromCa) {
            File to = new File(st.dst); to.getParentFile().mkdirs();
            OutputStream o = new BufferedOutputStream(new FileOutputStream(to), 1 << 16); try { c.retr(raw(st.src), o, pr); } finally { o.close(); }
            scan(to);
        } else if (toCa) {
            File f = new File(raw(st.src)); InputStream in = new FileInputStream(f); try { c.stor(st.dst, in, f.length(), pr); } finally { in.close(); }
        } else {
            File to = new File(st.dst); to.getParentFile().mkdirs();
            InputStream in = new FileInputStream(raw(st.src)); OutputStream o = new FileOutputStream(to);
            try { byte[] buf = new byte[1 << 16]; int n; while ((n = in.read(buf)) > 0) { if (j.cancel) throw new IOException("取消了"); o.write(buf, 0, n); j.doneBytes += n; } } finally { in.close(); o.close(); }
            scan(to);
        }
        j.doneBytes = base0 + st.size;
    }
    void scan(File f) { try { android.media.MediaScannerConnection.scanFile(core.ctx, new String[]{ f.getAbsolutePath() }, null, null); } catch (Exception ignored) {} }
    static void rmrf(File f) { File[] k = f.listFiles(); if (k != null) for (File x : k) rmrf(x); f.delete(); }

    Set<String> names(Ftp c, String dir) throws Exception { Set<String> s = new HashSet<String>(); for (It x : ls(c, dir)) s.add(x.name); return s; }
    /** 重名时：skip 跳过（返回 null）、overwrite 用原名、rename 加 (1)(2)… */
    static String pick(Set<String> have, String n, String how) {
        if (!have.contains(n)) return n;
        if (how.equals("skip")) return null;
        if (how.equals("overwrite")) return n;
        int dot = n.lastIndexOf('.'); String a = dot > 0 ? n.substring(0, dot) : n, e = dot > 0 ? n.substring(dot) : "";
        for (int i = 1; ; i++) { String t = a + " (" + i + ")" + e; if (!have.contains(t)) return t; }
    }
}
