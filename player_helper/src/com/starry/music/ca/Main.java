package com.starry.music.ca;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** 打开一次就行：启动后台助手，并在这里显示一下现在的空间（方便确认装好了） */
public class Main extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { Intent s = new Intent(this, Svc.class); if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s); } catch (Exception ignored) {}
        Svc.start(this);
        TextView t = new TextView(this); int p = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24, getResources().getDisplayMetrics());
        t.setPadding(p, p, p, p); t.setTextSize(17); t.setLineSpacing(0, 1.3f);
        StringBuilder sb = new StringBuilder("群星音乐·播放器助手已经在后台运行。\n\n现在手机上的群星音乐 → 整理 → 播放器存储，就能看到还剩多少空间。这个页面可以关掉；播放器重启后助手会自己启动。\n\n");
        try {
            JSONArray v = new JSONObject(Svc.json(this)).getJSONArray("volumes");
            for (int i = 0; i < v.length(); i++) { JSONObject x = v.getJSONObject(i); sb.append(x.optBoolean("removable") ? "存储卡" : "内置存储").append("：还剩 ").append(gb(x.optLong("free"))).append(" / 共 ").append(gb(x.optLong("total"))).append('\n'); }
        } catch (Exception e) { sb.append("读不到空间：").append(e.getMessage()); }
        t.setText(sb); setContentView(t);
    }
    static String gb(long n) { return String.format(java.util.Locale.ROOT, "%.1f GB", n / 1e9); }
}
