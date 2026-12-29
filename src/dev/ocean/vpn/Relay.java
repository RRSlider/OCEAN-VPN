package dev.ocean.vpn;

import android.content.*;
import android.net.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.net.ssl.HttpsURLConnection;

final class Relay {
  String ip, country, code, id, config;
  boolean personal, auth;
  String user = "", secret = "";
  WireProfile wg;
  int load, speed, reported, port;
  volatile int ms;
  boolean udp;

  String protocol() {
    if (wg != null) return "WireGuard";
    return udp ? "UDP" : "TCP";
  }

  String key() {
    return ip + ":" + port + "/" + protocol();
  }

  int measured(SharedPreferences p) {
    return p.getInt("kbps." + key(), 0);
  }

  String rate(SharedPreferences p) {
    int v = measured(p);
    return v == 0
        ? (speed > 0 ? speed + " Mbps reported" : "Speed unknown")
        : String.format(Locale.US, "%.1f Mbps observed", v / 1000.0);
  }

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("vpn", 0);
  }

  static String country(SharedPreferences p) {
    return p.getString("country", "JP");
  }

  static Network physical(Context c) {
    ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
    Network candidate = null;
    for (Network n : cm.getAllNetworks()) {
      NetworkCapabilities cap = cm.getNetworkCapabilities(n);
      if (cap != null
          && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
          && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
          && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
        if (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        if (candidate == null) candidate = n;
      }
    }
    return candidate;
  }

  static String fetch(Network n, String url, int limit) throws Exception {
    if (n == null) throw new IOException("No network");
    HttpsURLConnection c =
        (HttpsURLConnection) n.openConnection(new URL(url), java.net.Proxy.NO_PROXY);
    c.setInstanceFollowRedirects(false);
    c.setConnectTimeout(limit > 100 ? 5000 : 9000);
    c.setReadTimeout(limit > 100 ? 8000 : 14000);
    try {
      if (c.getResponseCode() != 200) throw new IOException();
      try (InputStream in = c.getInputStream()) {
        byte[] b = in.readNBytes(limit + 1);
        if (b.length > limit) throw new IOException();
        return new String(b, "UTF-8");
      }
    } finally {
      c.disconnect();
    }
  }

  static volatile List<Relay> all = Collections.emptyList();
  static volatile long loaded;

  static final Object directoryLock = new Object();

  static List<Relay> refresh(Context c, boolean force) throws Exception {
    if (!force && !all.isEmpty() && android.os.SystemClock.elapsedRealtime() - loaded < 600000)
      return all;
    long request = android.os.SystemClock.elapsedRealtime();
    synchronized (directoryLock) {
      if (!all.isEmpty() && loaded >= request) return all;
      Network n = physical(c);
      String raw = fetch(n, "https://www.vpngate.net/api/iphone/", 4000000);
      List<Relay> list = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      for (String line : raw.split("\n")) {
        try {
          Relay r = parse(line.trim());
          if (r != null && seen.add(r.key())) list.add(r);
        } catch (Exception ignored) {
        }
      }
      if (list.isEmpty()) throw new IOException("No supported profiles");
      all = Collections.unmodifiableList(list);
      loaded = android.os.SystemClock.elapsedRealtime();
      return all;
    }
  }

  static Relay parse(String line) throws Exception {
    String[] a = line.split(",", -1);
    if (a.length != 15
        || !a[6].matches("[A-Z]{2}")
        || !a[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
        || a[12].toLowerCase(Locale.ROOT).contains("academic use only")) return null;
    InetAddress addr = InetAddress.getByName(a[1]);
    if (addr.isLoopbackAddress()
        || addr.isAnyLocalAddress()
        || addr.isSiteLocalAddress()
        || addr.isLinkLocalAddress()
        || addr.isMulticastAddress()) return null;
    Relay r = new Relay();
    r.id = a[0];
    r.ip = a[1];
    r.country = a[5];
    r.code = a[6];
    r.load = Integer.parseInt(a[7]);
    r.speed = (int) Math.min(10000, Long.parseLong(a[4]) / 1000000);
    r.reported = a[3].matches("[0-9]+") ? Integer.parseInt(a[3]) : 400;
    String cfg = new String(Base64.getDecoder().decode(a[14]), "UTF-8").replace("\r", "");
    Matcher rem =
        Pattern.compile("(?m)^remote " + Pattern.quote(r.ip) + " ([0-9]{1,5}) *$").matcher(cfg);
    Matcher proto = Pattern.compile("(?m)^proto[ \\t]+(udp|tcp|tcp-client)[ \\t]*$").matcher(cfg);
    if (!proto.find()) return null;
    r.udp = proto.group(1).equals("udp");
    if (proto.find() || !rem.find() || !cfg.contains("auth SHA1") || !cfg.contains("AES-128-CBC"))
      return null;
    r.port = Integer.parseInt(rem.group(1));
    if (r.port < 1 || r.port > 65535) return null;
    StringBuilder text =
        new StringBuilder(
            "client\ndev tun\nproto "
                + (r.udp ? "udp4" : "tcp-client")
                + "\nnobind\nremote "
                + r.ip
                + " "
                + r.port
                + "\n"
                + "remote-cert-tls server\n"
                + "auth SHA1\n"
                + "data-ciphers AES-256-GCM:AES-128-GCM:AES-128-CBC\n"
                + "data-ciphers-fallback AES-128-CBC\n"
                + "redirect-gateway def1\n"
                + "connect-retry-max 1\n"
                + "connect-timeout 7\n"
                + "hand-window 15\n"
                + "pull-filter ignore ping\n"
                + (r.udp ? "ping 6\n" : "ping 12\n")
                + (r.udp ? "ping-exit 24\n" : "ping-exit 48\n")
                + "verb 3\n");
    for (String k : new String[] {"ca", "cert", "key"}) {
      Matcher m =
          Pattern.compile(
                  "<"
                      + k
                      + ">\\s*(-----BEGIN [A-Z ]+-----[A-Za-z0-9+/=\\s]+-----END [A-Z"
                      + " ]+-----)\\s*</"
                      + k
                      + ">")
              .matcher(cfg);
      if (!m.find()) return null;
      text.append("<" + k + ">\n" + m.group(1) + "\n</" + k + ">\n");
    }
    r.config = text.toString();
    return r;
  }

  void probe(Network n) {
    if (udp || n == null) return;
    try (Socket s = n.getSocketFactory().createSocket()) {
      long t = System.nanoTime();
      s.connect(new InetSocketAddress(ip, port), 1500);
      ms = Math.max(1, (int) ((System.nanoTime() - t) / 1000000));
    } catch (Exception e) {
      ms = -1;
    }
  }

  int score(SharedPreferences p) {
    int fails = p.getInt("fail." + key(), 0), ok = p.getInt("ok." + key(), 0);
    return (ms < 0 ? 9000 : ms == 0 ? 300 + reported : ms)
        + Math.min(300, load * 3)
        - Math.min(240, measured(p) > 0 ? measured(p) / 100 : speed / 3)
        + Math.min(500, fails * 120)
        - Math.min(120, ok * 35)
        - (p.getBoolean("fav." + ip, false) ? 250 : 0);
  }

  static List<Relay> ranked(SharedPreferences p, String country) {
    List<Relay> rows = new ArrayList<>();
    Map<Relay, Integer> scores = new HashMap<>();
    for (Relay r : all)
      if (r.code.equals(country)) {
        rows.add(r);
        scores.put(r, r.score(p));
      }
    rows.sort(Comparator.comparingInt(scores::get));
    return rows;
  }

  static void measure(Context c, List<Relay> rows) {
    Network n = physical(c);
    ExecutorService ex = Executors.newFixedThreadPool(6);
    for (Relay r : rows) ex.submit(() -> r.probe(n));
    ex.shutdown();
    try {
      if (!ex.awaitTermination(5, TimeUnit.SECONDS)) ex.shutdownNow();
    } catch (InterruptedException e) {
      ex.shutdownNow();
    }
  }
}
