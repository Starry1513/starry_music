package com.starry.music;

/** rar 解压（原生库 libstarryrar.so = RARLAB 官方 unrar 源码，只解压）。只解音频文件。 */
public class Rar {
    static boolean ok; static String loadErr = "";
    static { try { System.loadLibrary("starryrar"); ok = true; } catch (Throwable e) { loadErr = String.valueOf(e.getMessage()); } }
    /** 返回 0 = 成功；22 = 要密码；24 = 密码不对；其他是 unrar 的错误码。count[0] = 解出几个文件 */
    static native int extract(String archive, String destDir, String password, int[] count);
    /** 在设备上自测用：CLASSPATH=base.apk app_process -Djava.library.path=… / com.starry.music.Rar 压缩包 输出目录 [密码] */
    public static void main(String[] a) { int[] n = new int[1]; int r = extract(a[0], a[1], a.length > 2 ? a[2] : null, n); System.out.println("loaded=" + ok + " code=" + r + " files=" + n[0] + " " + (r == 0 ? "" : why(r))); }
    static final int MISSING_PW = 22, BAD_PW = 24;
    static String why(int c) {
        switch (c) { case 12: return "数据损坏（CRC 不对）"; case 13: return "不是完整的 rar 文件"; case 14: return "不认识的格式"; case 15: return "打不开压缩包";
            case 16: return "写不了文件（存储空间满了？）"; case 22: return "要解压密码"; case 24: return "解压密码不对"; case 25: return "字典太大，手机内存不够"; default: return "错误码 " + c; }
    }
}
