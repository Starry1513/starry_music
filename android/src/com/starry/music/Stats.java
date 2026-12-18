package com.starry.music;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 听歌统计（手机 / 平板自己记）：和电脑版 extras.js 同一个格式（stats.json：days[日期] = {ms, plays, h[24], songs{键:[ms, 次数]}}，songs{键:{t,a,plays,ms}}）。
 * 电脑上的群星连得上时由电脑记（它一直盯着播放器），手机就不重复记；连不上（比如地铁上）才记在手机上。看统计时两边合起来。
 */
public class Stats {
    final Core core; final File file; JSONObject S;
    String sUri; boolean sPlaying, counted, dirty; long sLast, sCur, savedAt; double sRel; JSONObject sSong;
    volatile long hubOkAt, hubCheckAt; volatile boolean hubOk;

    Stats(Core c) {
        core = c; file = new File(c.dir, "stats.json");
        try { S = new JSONObject(Core.read(file)); } catch (Exception e) { S = new JSONObject(); }
        try { if (!S.has("days")) S.put("days", new JSONObject()); if (!S.has("songs")) S.put("songs", new JSONObject()); S.put("v", 3); } catch (Exception ignored) {}
    }
    static String dayKey(long t) { Calendar c = Calendar.getInstance(); c.setTimeInMillis(t - 4 * 3600000L); return String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)); }
    String key(JSONObject s) { try { String t = core.lyrQuery(s).optString("title"); String k = Core.norm(core.meta.S(t)); return k.isEmpty() ? Core.norm(s.optString("title")) : k; } catch (Exception e) { return Core.norm(s.optString("title")); } }
    static String path(String u) { int i = u == null ? -1 : u.indexOf("://"); if (i < 0) return u == null ? "" : u; int j = u.indexOf('/', i + 3); return j < 0 ? u : u.substring(j); }

    /** 电脑上的群星连得上吗（5 分钟看一次）。没填群星地址 = 连不上 */
    boolean hubAlive() {
        long now = System.currentTimeMillis();
        if (now - hubCheckAt > 5 * 60000L) { hubCheckAt = now;
            core.bg.execute(new Runnable() { public void run() { try { hubOk = core.hub("GET", "/api/music/stats/heat?range=7", null) != null; } catch (Exception e) { hubOk = false; } } }); }
        return hubOk;
    }

    /** 每次问完播放器状态调一次（和电脑版 statTick 一样） */
    synchronized void tick() {
        long now = System.currentTimeMillis(); String u = core.uri;
        boolean playing = core.online && "PLAYING".equals(core.state) && u != null && !u.isEmpty();
        boolean same = sUri != null && path(sUri).equals(path(u));
        if (playing && sPlaying && same && sLast > 0 && !hubAlive()) {
            long d = Math.min(now - sLast, 25000);
            JSONObject s = sSong; if (s == null && core.cur != null && path(core.cur.optString("url")).equals(path(u))) s = sSong = core.cur;
            if (s != null) try {
                String k = key(s), day = dayKey(now); JSONObject q = core.lyrQuery(s);
                JSONObject songs = S.getJSONObject("songs"), so = songs.optJSONObject(k);
                if (so == null) songs.put(k, so = new JSONObject().put("t", core.meta.S(q.optString("title"))).put("a", "").put("plays", 0).put("ms", 0).put("first", now));
                if (!q.optString("artist").isEmpty() && so.optString("a").isEmpty()) so.put("a", core.meta.S(q.optString("artist")));
                so.put("last", now).put("ms", so.optLong("ms") + d); if (s.optDouble("dur", 0) > 0) so.put("dur", s.optDouble("dur"));
                JSONObject days = S.getJSONObject("days"), D = days.optJSONObject(day);
                if (D == null) days.put(day, D = new JSONObject().put("ms", 0).put("plays", 0).put("songs", new JSONObject()));
                D.put("ms", D.optLong("ms") + d);
                JSONArray h = D.optJSONArray("h"); if (h == null) { h = new JSONArray(); for (int i = 0; i < 24; i++) h.put(0); D.put("h", h); }
                int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY); h.put(hr, h.optLong(hr) + d);
                JSONArray ds = D.getJSONObject("songs").optJSONArray(k); if (ds == null) { ds = new JSONArray().put(0).put(0); D.getJSONObject("songs").put(k, ds); }
                ds.put(0, ds.optLong(0) + d);
                sCur += d; long need = (long) Math.min(30000, s.optDouble("dur", 60) * 500);
                if (!counted && sCur >= need) { counted = true; so.put("plays", so.optInt("plays") + 1); D.put("plays", D.optInt("plays") + 1); ds.put(1, ds.optInt(1) + 1); }
                dirty = true;
            } catch (Exception ignored) {}
        }
        if (!same || (sUri != null && core.rel < 3 && sRel > 10)) { sCur = 0; counted = false; sSong = null; }
        sUri = u; sPlaying = playing; sLast = now; sRel = core.rel;
        if (dirty && now - savedAt > 30000) save();
    }
    synchronized void save() {
        if (!dirty) return; dirty = false; savedAt = System.currentTimeMillis();
        try { JSONObject days = S.getJSONObject("days"); List<String> ks = new ArrayList<String>(); Iterator<String> it = days.keys(); while (it.hasNext()) ks.add(it.next()); Collections.sort(ks); while (ks.size() > 400) days.remove(ks.remove(0)); } catch (Exception ignored) {}
        Core.write(file, S.toString());
    }

    /** 出勤方块 + 排行榜 + 一天里什么时候听；有电脑上的群星就把它的数据和手机自己记的合起来 */
    JSONObject heat(String range) throws Exception {
        save();
        JSONObject hub = null; try { hub = core.hub("GET", "/api/music/stats/heat?range=" + Core.enc(range) + "&full=1", null); hubOk = hub != null; hubOkAt = System.currentTimeMillis(); } catch (Exception e) { hubOk = false; }
        hubCheckAt = System.currentTimeMillis();
        int n = "all".equals(range) ? 100000 : Math.max(1, Core.parseInt(range)); String cut = n >= 100000 ? "" : dayKey(System.currentTimeMillis() - (n - 1) * 86400000L);
        Map<String, long[]> dayMap = new HashMap<String, long[]>(), sg = new HashMap<String, long[]>(), ar = new HashMap<String, long[]>(); Map<String, Set<String>> arSongs = new HashMap<String, Set<String>>(); Map<String, String[]> names = new HashMap<String, String[]>();
        long[] hours = new long[24]; long ms = 0, plays = 0;
        JSONObject songs = S.getJSONObject("songs"), days = S.getJSONObject("days");
        Iterator<String> it = days.keys();
        while (it.hasNext()) { String k = it.next(); JSONObject x = days.getJSONObject(k); long[] dm = dayMap.get(k); if (dm == null) dayMap.put(k, dm = new long[2]); dm[0] += x.optLong("ms"); dm[1] += x.optInt("plays");
            if (k.compareTo(cut) < 0) continue; ms += x.optLong("ms"); plays += x.optInt("plays");
            JSONArray h = x.optJSONArray("h"); if (h != null) for (int i = 0; i < 24 && i < h.length(); i++) hours[i] += h.optLong(i);
            JSONObject ss = x.optJSONObject("songs"); if (ss == null) continue; Iterator<String> si = ss.keys();
            while (si.hasNext()) { String sk = si.next(); JSONArray v = ss.getJSONArray(sk); JSONObject so = songs.optJSONObject(sk); String t = so == null ? sk : so.optString("t"), a = so == null ? "" : so.optString("a");
                add(sg, sk, v.optLong(0), v.optLong(1)); if (!names.containsKey(sk)) names.put(sk, new String[]{t, a});
                String an = a.isEmpty() ? "未知歌手" : a; add(ar, an, v.optLong(0), v.optLong(1)); Set<String> st = arSongs.get(an); if (st == null) arSongs.put(an, st = new HashSet<String>()); st.add(sk); } }
        int act = 0;
        if (hub != null) {   // 电脑记的：按天、按歌、按歌手加进来
            JSONArray hd = hub.optJSONArray("days"); if (hd != null) for (int i = 0; i < hd.length(); i++) { JSONObject x = hd.getJSONObject(i); long[] dm = dayMap.get(x.optString("day")); if (dm == null) dayMap.put(x.optString("day"), dm = new long[2]); dm[0] += x.optLong("ms"); dm[1] += x.optInt("plays"); }
            JSONObject su = hub.optJSONObject("sum"); if (su != null) { ms += su.optLong("ms"); plays += su.optLong("plays"); }
            JSONArray hh = hub.optJSONArray("hours"); if (hh != null) for (int i = 0; i < 24 && i < hh.length(); i++) hours[i] += hh.optLong(i);
            JSONArray hs = hub.optJSONArray("songs"); if (hs != null) for (int i = 0; i < hs.length(); i++) { JSONObject x = hs.getJSONObject(i); String sk = x.optString("k", Core.norm(x.optString("t"))); add(sg, sk, x.optLong("ms"), x.optLong("plays")); if (!names.containsKey(sk)) names.put(sk, new String[]{x.optString("t"), x.optString("a")}); }
            JSONArray ha = hub.optJSONArray("artists"); if (ha != null) for (int i = 0; i < ha.length(); i++) { JSONObject x = ha.getJSONObject(i); add(ar, x.optString("a"), x.optLong("ms"), x.optLong("plays")); Set<String> st = arSongs.get(x.optString("a")); if (st == null) arSongs.put(x.optString("a"), st = new HashSet<String>()); for (int k = 0; k < x.optInt("songs"); k++) st.add("hub" + k); }
        }
        JSONArray dout = new JSONArray(); long now = System.currentTimeMillis();
        for (int i = 370; i >= 0; i--) { String k = dayKey(now - i * 86400000L); long[] dm = dayMap.get(k); dout.put(new JSONObject().put("day", k).put("ms", dm == null ? 0 : dm[0]).put("plays", dm == null ? 0 : dm[1])); if (dm != null && dm[0] > 60000 && k.compareTo(cut) >= 0) act++; }
        JSONArray hout = new JSONArray(); for (long v : hours) hout.put(v);
        return new JSONObject().put("range", range).put("days", dout).put("hours", hout).put("hub", hub != null)
            .put("sum", new JSONObject().put("ms", ms).put("plays", plays).put("activeDays", act).put("songs", sg.size()))
            .put("songs", top(sg, 50, names, null)).put("artists", top(ar, 30, null, arSongs));
    }
    static void add(Map<String, long[]> m, String k, long ms, long plays) { long[] a = m.get(k); if (a == null) m.put(k, a = new long[2]); a[0] += ms; a[1] += plays; }
    static JSONArray top(Map<String, long[]> m, int n, Map<String, String[]> names, Map<String, Set<String>> cnt) throws Exception {
        List<Map.Entry<String, long[]>> L = new ArrayList<Map.Entry<String, long[]>>(m.entrySet());
        Collections.sort(L, new Comparator<Map.Entry<String, long[]>>() { public int compare(Map.Entry<String, long[]> a, Map.Entry<String, long[]> b) { return Long.compare(b.getValue()[0], a.getValue()[0]); } });
        JSONArray o = new JSONArray();
        for (int i = 0; i < Math.min(n, L.size()); i++) { Map.Entry<String, long[]> e = L.get(i); JSONObject x = new JSONObject().put("ms", e.getValue()[0]).put("plays", e.getValue()[1]);
            if (names != null) { String[] nm = names.get(e.getKey()); x.put("k", e.getKey()).put("t", nm == null ? e.getKey() : nm[0]).put("a", nm == null ? "" : nm[1]); }
            else { x.put("a", e.getKey()); Set<String> st = cnt == null ? null : cnt.get(e.getKey()); x.put("songs", st == null ? 0 : st.size()); }
            o.put(x); }
        return o;
    }
}
