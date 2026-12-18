package com.starry.music;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 收藏：点一下就收藏。收藏单存在播放器上（/.starry/favorites.json），手机、平板、电脑上的群星音乐连的是同一台播放器，所以看到的是同一份；
 * 每台设备也留一份本地副本，连不上播放器时照样能点，连上后合并（同一首按最后一次操作算：后收藏的留下，后取消的去掉）。
 * 「导入到播放器」= 写成播放器上的歌单「我的收藏」（/Playlists/我的收藏.m3u），机器上也能直接点。
 */
public class Fav {
    static final String REMOTE_DIR = "/.starry", REMOTE = REMOTE_DIR + "/favorites.json", PL = "我的收藏";
    final Core core; final File file; JSONObject S;
    volatile long syncAt; volatile String err = ""; volatile boolean dirty;

    Fav(Core c) {
        core = c; file = new File(c.dir, "favorites.json");
        try { S = new JSONObject(Core.read(file)); } catch (Exception e) { S = new JSONObject(); }
        try { if (!S.has("items")) S.put("items", new JSONObject()); if (!S.has("del")) S.put("del", new JSONObject()); S.put("v", 1); } catch (Exception ignored) {}
    }
    /** 同一首歌的键：歌名（去序号、括号说明、繁简）| 第一个歌手。换 IP、换文件夹、换格式都对得上 */
    String key(JSONObject s) {
        String t; try { t = core.lyrQuery(s).optString("title"); } catch (Exception e) { t = s.optString("title"); }
        String a = ""; try { a = core.meta.canonArtist(core.lyrQuery(s).optString("artist"), 1); } catch (Exception ignored) {}
        return Core.norm(core.meta.S(t)) + "|" + Core.norm(core.meta.S(a));
    }
    synchronized boolean has(JSONObject s) { return s != null && S.optJSONObject("items").has(key(s)); }
    synchronized void save() { Core.write(file, S.toString()); }

    synchronized JSONObject toggle(JSONObject s, Boolean want) throws Exception {
        String k = key(s); JSONObject items = S.getJSONObject("items"), del = S.getJSONObject("del"); long now = System.currentTimeMillis();
        boolean on = want != null ? want : !items.has(k);
        if (on) { JSONObject q = core.lyrQuery(s);
            items.put(k, new JSONObject().put("t", core.meta.S(q.optString("title"))).put("a", core.meta.S(q.optString("artist"))).put("al", s.optString("album"))
                .put("title", s.optString("title")).put("artist", s.optString("artist")).put("url", s.optString("url")).put("dur", s.optDouble("dur", 0)).put("at", now));
            del.remove(k); }
        else { items.remove(k); del.put(k, now); }
        dirty = true; save();
        core.bg.execute(new Runnable() { public void run() { try { sync(); } catch (Exception ignored) {} } });
        return new JSONObject().put("on", on).put("n", items.length());
    }

    /** 和播放器上那份合并：每首按最后一次操作（收藏时间 vs 取消时间）算 */
    static JSONObject merge(JSONObject a, JSONObject b) throws Exception {
        JSONObject ia = a.optJSONObject("items"), ib = b.optJSONObject("items"), da = a.optJSONObject("del"), db = b.optJSONObject("del");
        if (ia == null) ia = new JSONObject(); if (ib == null) ib = new JSONObject(); if (da == null) da = new JSONObject(); if (db == null) db = new JSONObject();
        Set<String> keys = new HashSet<String>(); for (JSONObject o : new JSONObject[]{ia, ib, da, db}) keys.addAll(Core.keys(o));
        JSONObject items = new JSONObject(), del = new JSONObject();
        for (String k : keys) {
            JSONObject x = ia.optJSONObject(k), y = ib.optJSONObject(k); JSONObject it = x == null ? y : y == null ? x : (x.optLong("at") >= y.optLong("at") ? x : y);
            long add = it == null ? 0 : it.optLong("at"), rm = Math.max(da.optLong(k), db.optLong(k));
            if (it != null && add > rm) items.put(k, it); else if (rm > 0) del.put(k, rm);
        }
        return new JSONObject().put("v", 1).put("items", items).put("del", del);
    }
    void sync() throws Exception {
        if (core.ip == null) { err = "还没找到播放器"; return; }
        try {
            core.withFtp(new Core.FtpWork<Void>() { public Void run(Ftp c) throws Exception {
                JSONObject remote; String before = "";
                try { byte[] b = c.getBytes(REMOTE); before = new String(b, Util.UTF8); remote = new JSONObject(before); } catch (Exception e) { remote = new JSONObject(); }
                JSONObject m; synchronized (Fav.this) { m = merge(S, remote); S = m; save(); }
                String out = m.toString();
                if (!out.equals(before)) { c.mkdirs(REMOTE_DIR); c.putBytes(REMOTE, out.getBytes(Util.UTF8)); }
                return null; } });
            dirty = false; syncAt = System.currentTimeMillis(); err = "";
        } catch (Exception e) { err = "播放器连不上，先存在这台设备上，连上后自动同步"; }
    }
    void tick() { if (core.online && (dirty || System.currentTimeMillis() - syncAt > 5 * 60000L)) try { sync(); } catch (Exception ignored) {} }

    /** 收藏列表：每首对上曲库里现在的那个文件（能直接放） */
    JSONObject list() throws Exception {
        Map<String, JSONObject> byUrl = new HashMap<String, JSONObject>(), byKey = new HashMap<String, JSONObject>();
        try { for (JSONObject x : core.meta.dms(false).values()) { byUrl.put(Stats.path(x.optString("url")), x); String k = key(x); if (!byKey.containsKey(k)) byKey.put(k, x); } } catch (Exception ignored) {}
        List<JSONObject> L = new ArrayList<JSONObject>(); JSONObject items; synchronized (this) { items = new JSONObject(S.getJSONObject("items").toString()); }
        for (String k : Core.keys(items)) { JSONObject x = items.getJSONObject(k); JSONObject it = byUrl.get(Stats.path(x.optString("url"))); if (it == null) it = byKey.get(k);
            L.add(new JSONObject().put("k", k).put("t", x.optString("t")).put("a", x.optString("a")).put("al", x.optString("al")).put("at", x.optLong("at")).put("item", it == null ? JSONObject.NULL : it)); }
        Collections.sort(L, new Comparator<JSONObject>() { public int compare(JSONObject a, JSONObject b) { return Long.compare(b.optLong("at"), a.optLong("at")); } });
        JSONArray a = new JSONArray(); for (JSONObject x : L) a.put(x);
        return new JSONObject().put("items", a).put("n", L.size()).put("syncAt", syncAt).put("err", err).put("pl", PL);
    }
    /** 写成播放器上的歌单「我的收藏」（按收藏时间，最新的在前） */
    JSONObject export() throws Exception {
        try { core.pathIndex(false); } catch (Exception ignored) {}
        JSONArray L = list().getJSONArray("items"), paths = new JSONArray(); int miss = 0;
        for (int i = 0; i < L.length(); i++) { JSONObject it = L.getJSONObject(i).optJSONObject("item"); String p = it == null || core.pidxUrl == null ? null : core.pidxUrl.get(it.optString("url"));
            if (p == null) { miss++; continue; } paths.put(core.fixSd(p)); }
        JSONObject r = core.plSave(PL, paths); return r.put("added", paths.length()).put("miss", miss).put("name", PL);
    }

    JSONObject api(String p, Map<String, String> q, JSONObject b) throws Exception {
        if (p.equals("fav")) return list();
        if (p.equals("fav/toggle")) { JSONObject s = b.optJSONObject("item"); if (s == null) s = core.cur; if (s == null) throw new java.io.IOException("现在没有在放的歌"); return toggle(s, b.has("on") ? b.optBoolean("on") : null); }
        if (p.equals("fav/sync")) { sync(); return list(); }
        if (p.equals("fav/export")) return export();
        if (p.equals("fav/urls")) { JSONArray a = new JSONArray(); JSONArray L = list().getJSONArray("items"); for (int i = 0; i < L.length(); i++) { JSONObject it = L.getJSONObject(i).optJSONObject("item"); if (it != null) a.put(it.optString("url")); } return new JSONObject().put("urls", a); }
        throw new java.io.IOException("没有这个接口: " + p);
    }
}
