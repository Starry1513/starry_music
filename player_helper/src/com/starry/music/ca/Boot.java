package com.starry.music.ca;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 播放器开机后自己把助手拉起来，不用每次手动打开 */
public class Boot extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try { Intent s = new Intent(c, Svc.class); if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s); else c.startService(s); } catch (Exception ignored) {}
    }
}
