package com.starry.music;

import java.io.*;
import java.net.URLEncoder;
import java.util.*;
import org.json.*;

/**
 * 音质升级：把播放器上有损的歌（mp3 / aac / ogg / wma …）列出来，去网易云、QQ 音乐、酷我、酷狗查有没有无损 / Hi-Res 版。
 * 只查「有没有」，不下载、不解密：有的话给你链接，你在那个 App 里自己下；下好后走导入，碰到同一首的有损版就替换掉（见 Inbox）。
 * 结果存在 upgrade.json（按路径），查过的不用再查。
 */
public class Upgrade {
    final Core core; final Meta meta; final Lib lib;
    Upgrade(Core c, Meta m, Lib l) { core = c; meta = m; lib = l; }

    static final java.util.regex.Pattern LOSSY = java.util.regex.Pattern.compile("(?i)\\.(mp3|aac|m4a|ogg|opus|wma)$");
    static final String[] SRC = { "netease", "qq", "kuwo", "kugou" };
    static final String[] SRC_NAME = { "网易云", "QQ 音乐", "酷我", "酷狗" };

    File file() { return new File(core.dir, "upgrade.json"); }
    JSONObject db;
    synchronized JSONObject db() { if (db == null) { try { db = new JSONObject(Core.read(file())); } catch (Exception e) { db = new JSONObject(); } } return db; }
    synchronized void save() { try { Core.write(file(), db().toString()); } catch (Exception ignored) {} }
    synchronized JSONObject res() throws JSONException { JSONObject r = db().optJSONObject("res"); if (r == null) { r = new JSONObject(); db.put("res", r); } return r; }

    static int kbps(JSONObject x) { double d = x.optDouble("dur", 0); long s = x.optLong("size"); return d > 1 && s > 0 ? (int) Math.round(s * 8 / d / 1000) : 0; }
    /** 这首歌值不值得升级：有损的都算；hires=true 时 16bit 的无损也算（可以换 Hi-Res） */
    static String level(JSONObject x) {
        String p = x.optString("_path");
        if (LOSSY.matcher(p).find()) return "lossy";
        if (x.optInt("bits") >= 24 || x.optInt("sr") > 48000) return "hires";
        return "cd";
    }

    JSONObject list(boolean hires) throws Exception {
        List<JSONObject> S = lib.songs(false); JSONArray o = new JSONArray(); JSONObject R = res();
        int lossy = 0, cd = 0, hr = 0, found = 0, checked = 0;
        Map<String, Integer> fmts = new TreeMap<String, Integer>();
        for (JSONObject x : S) {
            String lv = level(x), p = x.optString("_path"), f = Lib.fmt(p);
            fmts.put(f, fmts.containsKey(f) ? fmts.get(f) + 1 : 1);
            if (lv.equals("lossy")) lossy++; else if (lv.equals("cd")) cd++; else hr++;
            if (!(lv.equals("lossy") || hires && lv.equals("cd"))) continue;
            JSONObject r = R.optJSONObject(p); if (r != null) { checked++; if (r.optBoolean(lv.equals("lossy") ? "lossless" : "hires")) found++; }
            // 标签里没有歌名 / 歌手（或者是 <unknown>）就从文件名猜「歌手 - 歌名」
            String[] g = Meta.fileGuess(p.replaceAll("\\.[^./]+$", "")); String tt = x.optString("title").trim(), aa = x.optString("artist").trim();
            String fn = Lib.nameOf(p), stem = fn.replaceAll("\\.[^.]+$", ""); if (tt.isEmpty() || tt.equalsIgnoreCase(fn) || tt.equalsIgnoreCase(stem)) tt = g[0];   // 没有标签时播放器把文件名当歌名 if (aa.isEmpty() || aa.matches("(?i)<?unknown>?|未知(歌手)?")) aa = g[1];
            o.put(new JSONObject().put("path", p).put("ftp", lib.ftp(p)).put("title", tt).put("artist", aa).put("album", x.optString("album"))
                .put("fmt", f).put("kbps", kbps(x)).put("bits", x.optInt("bits")).put("sr", x.optInt("sr")).put("dur", x.optDouble("dur", 0)).put("level", lv).put("res", r == null ? JSONObject.NULL : r));
        }
        JSONObject fm = new JSONObject(); for (Map.Entry<String, Integer> e : fmts.entrySet()) fm.put(e.getKey(), e.getValue());
        return new JSONObject().put("items", o).put("lossy", lossy).put("cd", cd).put("hires", hr).put("checked", checked).put("found", found).put("fmts", fm).put("job", jobView());
    }

    /* ---------- 各平台的搜索（都是公开的网页搜索接口，不要登录；只看有没有无损，不取播放地址） ---------- */
    static String enc(String s) { try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }
    static String get(String url, String referer) throws IOException {
        Map<String, String> h = new HashMap<String, String>(); h.put("User-Agent", "Mozilla/5.0 (Linux; Android 14) starry-music"); if (referer != null) h.put("Referer", referer);
        return new String(Util.http("GET", url, h, null, 10000).body, Util.UTF8);
    }
    static String unesc(String s) { return String.valueOf(s).replace("\\u0026", "&").replace("\u0026", "&").replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").trim(); }
    /** 一个候选：歌名、歌手、专辑、时长、有没有无损 / Hi-Res、打开的链接 */
    static JSONObject cand(String t, String a, String al, double d, boolean ll, boolean hr, String link) throws JSONException {
        return new JSONObject().put("title", unesc(t)).put("artist", unesc(a)).put("album", unesc(al)).put("dur", d).put("lossless", ll || hr).put("hires", hr).put("link", link);
    }
    List<JSONObject> netease(String q) throws Exception {
        JSONObject j = new JSONObject(new String(Util.http("POST", "https://music.163.com/api/cloudsearch/pc?s=" + enc(q) + "&type=1&limit=10", Core.UA(), new byte[0], 10000).body, Util.UTF8));
        JSONArray a = j.optJSONObject("result") == null ? new JSONArray() : j.getJSONObject("result").optJSONArray("songs"); List<JSONObject> o = new ArrayList<JSONObject>(); if (a == null) return o;
        for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i); StringBuilder ar = new StringBuilder(); JSONArray A = s.optJSONArray("ar"); if (A != null) for (int k = 0; k < A.length(); k++) ar.append(k > 0 ? " / " : "").append(A.getJSONObject(k).optString("name"));
            String lv = s.optJSONObject("privilege") == null ? "" : s.getJSONObject("privilege").optString("maxBrLevel");
            boolean hr = !s.isNull("hr") && s.optJSONObject("hr") != null || lv.equals("hires") || lv.equals("jymaster"), ll = hr || !s.isNull("sq") && s.optJSONObject("sq") != null || lv.equals("lossless");
            o.add(cand(s.optString("name"), ar.toString(), s.optJSONObject("al") == null ? "" : s.getJSONObject("al").optString("name"), s.optLong("dt") / 1000.0, ll, hr, "https://music.163.com/#/song?id=" + s.optLong("id"))); }
        return o;
    }
    List<JSONObject> qq(String q) throws Exception {
        JSONObject j = new JSONObject(get("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w=" + enc(q) + "&n=10&format=json", "https://y.qq.com/"));
        JSONArray a = j.getJSONObject("data").getJSONObject("song").getJSONArray("list"); List<JSONObject> o = new ArrayList<JSONObject>();
        for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i); StringBuilder ar = new StringBuilder(); JSONArray A = s.optJSONArray("singer"); if (A != null) for (int k = 0; k < A.length(); k++) ar.append(k > 0 ? " / " : "").append(A.getJSONObject(k).optString("name"));
            boolean hr = s.optLong("sizehires") > 0, ll = hr || s.optLong("sizeflac") > 0 || s.optLong("sizeape") > 0;
            o.add(cand(s.optString("songname"), ar.toString().replace(";", " / "), s.optString("albumname"), s.optDouble("interval", 0), ll, hr, "https://y.qq.com/n/ryqq/songDetail/" + s.optString("songmid"))); }
        return o;
    }
    List<JSONObject> kuwo(String q) throws Exception {
        String b = get("http://search.kuwo.cn/r.s?all=" + enc(q) + "&ft=music&itemset=web_2013&client=kt&pn=0&rn=20&rformat=json&encoding=utf8", "http://www.kuwo.cn/");
        JSONObject j = new JSONObject(b);   // 酷我回的是单引号的“JSON”，org.json 能读
        JSONArray a = j.optJSONArray("abslist"); List<JSONObject> o = new ArrayList<JSONObject>(); if (a == null) return o;
        for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i); String mi = (s.optString("N_MINFO") + ";" + s.optString("MINFO")).toLowerCase(Locale.ROOT);
            int maxBr = 0; java.util.regex.Matcher m = java.util.regex.Pattern.compile("bitrate:(\\d+),format:(\\w+)").matcher(mi);
            boolean ll = false; while (m.find()) { int br = Integer.parseInt(m.group(1)); String f = m.group(2); if (f.matches("flac|ape|alac|wav")) { ll = true; maxBr = Math.max(maxBr, br); } }
            boolean hr = maxBr >= 4000 || mi.contains("level:hr");
            o.add(cand(s.optString("SONGNAME", s.optString("NAME")), s.optString("ARTIST"), s.optString("ALBUM"), s.optDouble("DURATION", 0), ll, hr, "https://www.kuwo.cn/play_detail/" + s.optString("MUSICRID").replace("MUSIC_", ""))); }
        return o;
    }
    List<JSONObject> kugou(String q) throws Exception {
        JSONObject j = new JSONObject(get("http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=" + enc(q) + "&page=1&pagesize=10", null));
        JSONArray a = j.getJSONObject("data").getJSONArray("info"); List<JSONObject> o = new ArrayList<JSONObject>();
        for (int i = 0; i < a.length(); i++) { JSONObject s = a.getJSONObject(i);
            boolean hr = s.optLong("res_filesize") > 0 || s.optLong("hr_filesize") > 0, ll = hr || s.optLong("sqfilesize") > 0;
            o.add(cand(s.optString("songname"), s.optString("singername").replace("、", " / "), s.optString("album_name"), s.optDouble("duration", 0), ll, hr, "https://www.kugou.com/song/#hash=" + s.optString("hash"))); }
        return o;
    }

    /** 在一个平台的候选里找「就是这首歌」的：歌名一样、歌手对得上、时长差不到 3 秒、不是 Live / 伴奏这类别的版本；有无损的优先 */
    JSONObject pick(List<JSONObject> cs, String t, String a, double d) {
        String ct = meta.core(t); JSONObject best = null; int bs = -1;
        for (JSONObject x : cs) {
            String xt = meta.core(x.optString("title"));
            boolean tOk = xt.equals(ct) || meta.norm(x.optString("title")).equals(meta.norm(t)); if (!tOk || ct.isEmpty()) continue;
            if (!a.isEmpty() && !meta.sameArtist(a, x.optString("artist"))) continue;
            double xd = x.optDouble("dur", 0); if (d > 0 && xd > 0 && Math.abs(xd - d) > 3) continue;
            if (Meta.VER.matcher(x.optString("title")).find() && !Meta.VER.matcher(t).find()) continue;
            int s = (x.optBoolean("hires") ? 3 : x.optBoolean("lossless") ? 2 : 0) + (d > 0 && xd > 0 ? 1 : 0);
            if (s > bs) { bs = s; best = x; }
        }
        return best;
    }
    JSONObject check(JSONObject song) throws Exception {
        String t = song.optString("title"), a = meta.canonArtist(song.optString("artist"), 1); double d = song.optDouble("dur", 0);
        String q = (t.replaceAll("[（(\\[【][^）)\\]】]*[）)\\]】]", "").trim() + " " + a).trim();
        JSONArray per = new JSONArray(); boolean ll = false, hr = false; int err = 0;
        for (int i = 0; i < SRC.length; i++) {
            JSONObject r = new JSONObject().put("src", SRC[i]).put("name", SRC_NAME[i]);
            try {
                List<JSONObject> cs = i == 0 ? netease(q) : i == 1 ? qq(q) : i == 2 ? kuwo(q) : kugou(q);
                JSONObject b = pick(cs, t, a, d);
                if (b == null) r.put("found", false);
                else { r.put("found", true).put("lossless", b.optBoolean("lossless")).put("hires", b.optBoolean("hires")).put("link", b.optString("link")).put("title", b.optString("title")).put("artist", b.optString("artist")).put("album", b.optString("album")); ll |= b.optBoolean("lossless"); hr |= b.optBoolean("hires"); }
            } catch (Exception e) { r.put("err", String.valueOf(e.getMessage())); err++; }
            per.put(r);
        }
        return new JSONObject().put("at", System.currentTimeMillis()).put("lossless", ll).put("hires", hr).put("src", per).put("errs", err);
    }

    /* ---------- 后台一首首查（每首四个平台，中间歇一下，别把人家接口打满） ---------- */
    static class Job { String state = "run", cur = ""; int total, done, found; volatile boolean stop; long t0 = System.currentTimeMillis(); }
    volatile Job job;
    JSONObject jobView() throws JSONException { Job j = job; if (j == null) return null; return new JSONObject().put("state", j.state).put("cur", j.cur).put("total", j.total).put("done", j.done).put("found", j.found).put("ms", System.currentTimeMillis() - j.t0); }
    JSONObject start(JSONArray items, boolean again) throws Exception {
        Job o = job; if (o != null && o.state.equals("run")) throw new IOException("正在查，等这一轮查完");
        final List<JSONObject> L = new ArrayList<JSONObject>(); JSONObject R = res();
        for (int i = 0; i < items.length(); i++) { JSONObject x = items.getJSONObject(i); if (again || !R.has(x.getString("path"))) L.add(x); }
        final Job j = new Job(); j.total = L.size(); job = j;
        core.bg.execute(new Runnable() { public void run() {
            for (JSONObject x : L) {
                if (j.stop) break; j.cur = x.optString("title");
                try { JSONObject r = check(x); synchronized (Upgrade.this) { res().put(x.getString("path"), r); } if (r.optBoolean("cd".equals(x.optString("level")) ? "hires" : "lossless")) j.found++; }
                catch (Exception ignored) {}
                j.done++; if (j.done % 5 == 0) save();
                try { Thread.sleep(400); } catch (InterruptedException ignored) {}
            }
            save(); j.state = j.stop ? "stop" : "done"; j.cur = "";
        } });
        return new JSONObject().put("job", jobView());
    }

    /* ---------- 导入时用：新来的无损歌是不是播放器上某首有损歌的「升级版」 ---------- */
    /** 返回播放器上旧文件的 FTP 路径，没有就 null。要求：歌名一样、歌手对得上、时长差 ≤ 3 秒，而且旧的是有损（或 16bit 而新的是 Hi-Res） */
    String findOld(String title, String artist, double dur, boolean newHires) {
        if (!core.prefs.getBoolean("upgradeReplace", true)) return null;
        try {
            String ct = meta.core(title); if (ct.isEmpty() || artist == null || artist.trim().isEmpty()) return null;
            for (JSONObject x : lib.songs(false)) {
                String lv = level(x); if (!(lv.equals("lossy") || newHires && lv.equals("cd"))) continue;
                if (!meta.core(lib.title(x)).equals(ct)) continue;
                if (!meta.sameArtist(artist, x.optString("artist"))) continue;
                double d = x.optDouble("dur", 0); if (dur > 0 && d > 0 && Math.abs(d - dur) > 3) continue;
                if (Meta.VER.matcher(lib.title(x)).find() != Meta.VER.matcher(title).find()) continue;
                return lib.ftp(x.optString("_path"));
            }
        } catch (Exception ignored) {}
        return null;
    }
    /** 新的已经传好了：删旧的、歌单换成新的、索引里去掉旧的、升级清单里记一笔 */
    void replaced(final String oldFtp, String newFtp) {
        try {
            core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception { c.dele(oldFtp); return null; } });
            Map<String, String> m = new HashMap<String, String>(); m.put(oldFtp, newFtp); lib.remapPlaylists(m);
            Map<String, String> g = new HashMap<String, String>(); g.put(oldFtp, null); lib.patchIndex(g);
            synchronized (this) { JSONArray h = db().optJSONArray("done"); if (h == null) { h = new JSONArray(); db.put("done", h); } h.put(new JSONObject().put("old", oldFtp).put("new", newFtp).put("at", System.currentTimeMillis())); res().remove(core.pre() + oldFtp); }
            save();
        } catch (Exception ignored) {}
    }

    public JSONObject api(String a, JSONObject b) throws Exception {
        if (a.equals("list")) return list(b.optBoolean("hires"));
        if (a.equals("check")) return start(b.getJSONArray("items"), b.optBoolean("again"));
        if (a.equals("job")) return new JSONObject().put("job", jobView());
        if (a.equals("stop")) { Job j = job; if (j != null) j.stop = true; return new JSONObject(); }
        if (a.equals("cfg")) { if (b.has("replace")) core.prefs.edit().putBoolean("upgradeReplace", b.getBoolean("replace")).apply(); return new JSONObject().put("replace", core.prefs.getBoolean("upgradeReplace", true)).put("done", db().optJSONArray("done") == null ? new JSONArray() : db().optJSONArray("done")); }
        throw new IOException("不认识 up/" + a);
    }
}
