package com.starry.music.ca;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.StatFs;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 群星音乐·播放器助手：装在播放器（CA1000T）上，只做一件事——告诉手机上的群星音乐「存储还剩多少」。
 * 播放器的 File Drop（FTP）查不到剩余空间，所以在播放器本机用 StatFs 读，开一个只读的小接口：
 *   GET http://<播放器IP>:8791/space → {"ver":"1","volumes":[{"path","total","free","removable"}]}
 * 不读也不改任何文件，不联网（只回应家里局域网 / 热点里的请求）。
 */
public class Svc extends Service {
    public static final int PORT = 8791;
    static volatile ServerSocket ss;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                nm.createNotificationChannel(new NotificationChannel("h", "播放器助手", NotificationManager.IMPORTANCE_MIN));
                b = new Notification.Builder(this, "h");
            } else b = new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_notify_sdcard).setContentTitle("群星音乐·播放器助手").setContentText("让手机能看到播放器还剩多少空间");
            startForeground(1, b.build());
        } catch (Exception ignored) {}
        start(this);
        return START_STICKY;
    }

    static synchronized void start(final Context ctx) {
        if (ss != null && !ss.isClosed()) return;
        new Thread(new Runnable() { public void run() {
            try {
                ss = new ServerSocket(PORT);
                while (true) {
                    final Socket s = ss.accept();
                    new Thread(new Runnable() { public void run() { handle(ctx, s); } }).start();
                }
            } catch (Exception ignored) {}
        } }, "space-http").start();
    }

    static void handle(Context ctx, Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = in.readLine(); if (line == null) { s.close(); return; }
            while (true) { String h = in.readLine(); if (h == null || h.isEmpty()) break; }
            String body; int code = 200;
            if (line.startsWith("GET /space")) body = json(ctx);
            else if (line.startsWith("GET / ") || line.startsWith("GET /ping")) body = "{\"ok\":true,\"app\":\"starry-music-ca\",\"ver\":\"1\"}";
            else { code = 404; body = "{\"ok\":false}"; }
            byte[] b = body.getBytes("UTF-8");
            OutputStream o = s.getOutputStream();
            o.write(("HTTP/1.1 " + code + (code == 200 ? " OK" : " Not Found") + "\r\nContent-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            o.write(b); o.flush();
        } catch (Exception ignored) {
        } finally { try { s.close(); } catch (Exception ignored) {} }
    }

    /** 内置存储 + 存储卡：总容量、可用（和系统设置里显示的“可用”一样，用 getAvailableBytes） */
    static String json(Context ctx) {
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"ver\":\"1\",\"at\":").append(System.currentTimeMillis()).append(",\"volumes\":[");
        int n = 0;
        File in = Environment.getExternalStorageDirectory();
        n += vol(sb, n, in.getAbsolutePath(), false);
        try {
            File[] dirs = ctx.getExternalFilesDirs(null);
            if (dirs != null) for (File f : dirs) {
                if (f == null) continue;
                boolean rem; try { rem = Environment.isExternalStorageRemovable(f); } catch (Exception e) { rem = !f.getAbsolutePath().startsWith(in.getAbsolutePath()); }
                if (!rem) continue;
                String p = f.getAbsolutePath(); int k = p.indexOf("/Android/"); if (k > 0) p = p.substring(0, k);
                n += vol(sb, n, p, true);
            }
        } catch (Exception ignored) {}
        return sb.append("]}").toString();
    }
    static int vol(StringBuilder sb, int n, String path, boolean removable) {
        try {
            StatFs st = new StatFs(path);
            long total = st.getBlockCountLong() * st.getBlockSizeLong(), free = st.getAvailableBlocksLong() * st.getBlockSizeLong();
            if (total <= 0) return 0;
            sb.append(n > 0 ? "," : "").append("{\"path\":\"").append(path.replace("\\", "\\\\").replace("\"", "\\\"")).append("\",\"total\":").append(total).append(",\"free\":").append(free).append(",\"removable\":").append(removable).append('}');
            return 1;
        } catch (Exception e) { return 0; }
    }
}
