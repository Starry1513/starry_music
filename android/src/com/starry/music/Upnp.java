package com.starry.music;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.Collections;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** UPnP：发现播放器、发 SOAP（排队，一次一个） */
public class Upnp {
    public static final String AV = "urn:schemas-upnp-org:service:AVTransport:1";
    public static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    public static final String CM = "urn:schemas-upnp-org:service:ConnectionManager:1";
    public static final String CD = "urn:schemas-upnp-org:service:ContentDirectory:1";

    public static class Dev { public String type, name, model, ip; public Map<String, String> svcs = new HashMap<String, String>(); }

    static byte[] msearch(String st, String host) { return ("M-SEARCH * HTTP/1.1\r\nHOST: " + host + ":1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n").getBytes(); }
    static final String[] STS = {"urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:device:MediaServer:1", "ssdp:all"};
    /** 本机所有能用的 IPv4 网卡（Wi-Fi、手机自己开的热点 ap0/swlan0/wlan1、USB 共享……），不只是默认路由那一张 */
    static List<Object[]> ifaces() {
        List<Object[]> o = new ArrayList<Object[]>();
        try { for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            try { if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue; String n = ni.getName(); if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy") || n.startsWith("tun") || n.startsWith("ipsec")) continue;   // 蜂窝和 VPN 上不会有播放器
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) if (ia.getAddress() instanceof Inet4Address && ia.getAddress().isSiteLocalAddress()) o.add(new Object[]{ ni, ia });
            } catch (Exception ignored) {} } } catch (Exception ignored) {}
        return o;
    }
    /** 搜 3.5 秒，返回所有 MediaRenderer / MediaServer 设备。每张网卡都发组播；一个都没搜到时，再对热点 / 小局域网逐个地址单播问一遍（有的手机热点组播不通） */
    public static List<Dev> discover() {
        Set<String> locs = new LinkedHashSet<String>(); List<Object[]> nis = ifaces();
        List<MulticastSocket> socks = new ArrayList<MulticastSocket>();
        try {
            InetAddress grp = InetAddress.getByName("239.255.255.250");
            if (nis.isEmpty()) { MulticastSocket s = new MulticastSocket(); s.setTimeToLive(2); socks.add(s); }
            for (Object[] x : nis) { try { MulticastSocket s = new MulticastSocket(new InetSocketAddress(((InterfaceAddress) x[1]).getAddress(), 0)); s.setNetworkInterface((NetworkInterface) x[0]); s.setTimeToLive(2); socks.add(s); } catch (Exception ignored) {} }
            for (int rep = 0; rep < 2; rep++) {   // UDP 会丢包：发两轮
                for (MulticastSocket s : socks) for (String st : STS) { try { byte[] m = msearch(st, "239.255.255.250"); s.send(new DatagramPacket(m, m.length, grp, 1900)); } catch (Exception ignored) {} }
                if (rep == 0) try { Thread.sleep(250); } catch (InterruptedException e) { break; }
            }
            collect(socks, locs, 3500);
            if (locs.isEmpty()) {   // 单播扫一遍：只扫 /22 以内的小网段（热点一般是 /24）
                for (int i = 0; i < nis.size() && i < socks.size(); i++) {
                    InterfaceAddress ia = (InterfaceAddress) nis.get(i)[1]; int pl = ia.getNetworkPrefixLength(); if (pl < 22 || pl > 30) continue;
                    byte[] ad = ia.getAddress().getAddress(); int me = ((ad[0] & 255) << 24) | ((ad[1] & 255) << 16) | ((ad[2] & 255) << 8) | (ad[3] & 255), mask = -1 << (32 - pl), net = me & mask, n = ~mask;
                    byte[] m = msearch(STS[0], "239.255.255.250");
                    for (int h = 1; h < n; h++) { int ip = net | h; if (ip == me) continue; try { socks.get(i).send(new DatagramPacket(m, m.length, InetAddress.getByAddress(new byte[]{(byte) (ip >>> 24), (byte) (ip >>> 16), (byte) (ip >>> 8), (byte) ip}), 1900)); } catch (Exception ignored) {} }
                }
                collect(socks, locs, 2500);
            }
        } catch (IOException ignored) {
        } finally { for (MulticastSocket s : socks) s.close(); }
        List<Dev> devs = new ArrayList<Dev>();
        for (String loc : locs) {
            try {
                Util.Resp r = Util.http("GET", loc, null, null, 6000);
                String x = new String(r.body, Util.UTF8);
                String base = Util.tag(x, "URLBase"); if (base.isEmpty()) base = loc;
                Matcher dm = Pattern.compile("<device>([\\s\\S]*?)</device>").matcher(x);
                while (dm.find()) {
                    String d = dm.group(1), type = Util.tag(d, "deviceType");
                    if (!type.contains("MediaRenderer") && !type.contains("MediaServer")) continue;
                    Dev v = new Dev(); v.type = type.contains("Renderer") ? "r" : "s"; v.name = Util.tag(d, "friendlyName"); v.model = Util.tag(d, "modelName"); v.ip = new URL(loc).getHost();
                    Matcher sm = Pattern.compile("<service>([\\s\\S]*?)</service>").matcher(d);
                    while (sm.find()) {
                        String st = Util.tag(sm.group(1), "serviceType"), cu = Util.tag(sm.group(1), "controlURL");
                        String k = st.contains("AVTransport") ? "avt" : st.contains("RenderingControl") ? "rc" : st.contains("ConnectionManager") ? "cm" : st.contains("ContentDirectory") ? "cd" : null;
                        if (k != null && !cu.isEmpty() && !v.svcs.containsKey(k)) v.svcs.put(k, new URL(new URL(base), cu).toString());
                    }
                    devs.add(v);
                }
            } catch (Exception ignored) {}
        }
        return devs;
    }

    static void collect(List<MulticastSocket> socks, Set<String> locs, long ms) {
        long end = System.currentTimeMillis() + ms; byte[] buf = new byte[4096]; Pattern lp = Pattern.compile("(?im)^location:\\s*(.+)$");
        for (MulticastSocket s : socks) try { s.setSoTimeout(60); } catch (Exception ignored) {}
        while (System.currentTimeMillis() < end) for (MulticastSocket s : socks) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try { s.receive(p); } catch (Exception e) { continue; }
            Matcher mm = lp.matcher(new String(p.getData(), 0, p.getLength())); if (mm.find()) locs.add(mm.group(1).trim());
        }
    }

    private static final Object Q = new Object();   // 播放器的 HTTP 服务很脆：所有 SOAP 一个一个发

    public static String soap(String url, String st, String action, String[][] args, int timeoutMs) throws IOException {
        StringBuilder inner = new StringBuilder();
        for (String[] a : args) inner.append('<').append(a[0]).append('>').append(Util.esc(a[1])).append("</").append(a[0]).append('>');
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\"" + st + "\">" + inner + "</u:" + action + "></s:Body></s:Envelope>";
        Map<String, String> h = new HashMap<String, String>();
        h.put("Content-Type", "text/xml; charset=\"utf-8\""); h.put("SOAPACTION", "\"" + st + "#" + action + "\"");
        synchronized (Q) {
            Util.Resp r = Util.http("POST", url, h, body.getBytes(Util.UTF8), timeoutMs);
            String x = new String(r.body, Util.UTF8);
            if (r.code != 200) throw new IOException(action + " 失败 " + r.code + " " + Util.tag(x, "errorDescription"));
            return x;
        }
    }
}
