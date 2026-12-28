package dev.ocean.vpn;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.system.Os;
import android.util.Log;
import java.io.*;
import java.text.*;
import java.util.*;
import java.util.concurrent.*;

public final class Tunnel extends VpnService {
  static volatile Tunnel current;
  static volatile String phase = "Disconnected", country = "", endpoint = "", exit = "";
  static volatile long started, rx, tx, down, up;
  static volatile boolean connected;
  volatile boolean running;
  volatile java.lang.Process proc;
  volatile LocalServerSocket server;
  volatile LocalSocket sock;
  volatile ParcelFileDescriptor device;
  volatile Relay relay;
  volatile boolean switchNow;
  SharedPreferences p;
  NotificationManager notices;

  static void start(Context c, String ip) {
    c.startForegroundService(new Intent(c, Tunnel.class).setAction("connect").putExtra("ip", ip));
  }

  static void stop(Context c) {
    if (current != null) c.startService(new Intent(c, Tunnel.class).setAction("stop"));
  }

  public void onCreate() {
    super.onCreate();
    p = Relay.prefs(this);
    notices = getSystemService(NotificationManager.class);
    notices.createNotificationChannel(
        new NotificationChannel("tunnel", "VPN status", NotificationManager.IMPORTANCE_LOW));
  }

  Notification notification() {
    PendingIntent show =
        PendingIntent.getActivity(
            this, 1, new Intent(this, Home.class), PendingIntent.FLAG_IMMUTABLE);
    PendingIntent stop =
        PendingIntent.getService(
            this,
            2,
            new Intent(this, Tunnel.class).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, "tunnel")
        .setSmallIcon(R.drawable.shield)
        .setContentTitle("OCEAN VPN · " + country)
        .setContentText(phase + (connected ? " · " + endpoint : ""))
        .setOnlyAlertOnce(true)
        .setContentIntent(show)
        .setOngoing(true)
        .addAction(new Notification.Action.Builder(null, "Disconnect", stop).build())
        .build();
  }

  void state(String value) {
    if (!running) return;
    phase = value;
    Log.i("OceanVPN", value);
    notices.notify(9, notification());
    Quick.refresh(this);
  }

  public int onStartCommand(Intent i, int flags, int startId) {
    if (i != null && "stop".equals(i.getAction())) {
      shutdown();
      return START_NOT_STICKY;
    }
    if (running) return START_STICKY;
    if (!p.getBoolean("consent", false) || VpnService.prepare(this) != null) {
      stopSelf();
      return START_NOT_STICKY;
    }
    running = true;
    current = this;
    country = Relay.country(p);
    phase = "Finding servers";
    endpoint = exit = "";
    started = rx = tx = up = down = 0;
    startForeground(9, notification());
    Quick.refresh(this);
    String ip = i == null ? null : i.getStringExtra("ip");
    new Thread(() -> runLoop(ip), "Relay").start();
    return START_STICKY;
  }

  void history(String event) {
    try {
      org.json.JSONArray old = new org.json.JSONArray(p.getString("history", "[]")),
          list = new org.json.JSONArray();
      list.put(
          new SimpleDateFormat("MMM d · HH:mm", Locale.US).format(new Date())
              + "   "
              + country
              + "   "
              + event
              + "\n"
              + endpoint);
      for (int j = 0; j < Math.min(39, old.length()); j++) list.put(old.getString(j));
      p.edit().putString("history", list.toString()).apply();
    } catch (Exception ignored) {
    }
  }

  void interruptEngine() {
    try {
      if (proc != null) proc.destroy();
    } catch (Exception ignored) {
    }
    try {
      if (sock != null) sock.close();
    } catch (Exception ignored) {
    }
    try {
      if (server != null) server.close();
    } catch (Exception ignored) {
    }
  }

  void switchServer() {
    if (!connected) return;
    switchNow = true;
    interruptEngine();
  }

  synchronized void shutdown() {
    if (!running) return;
    running = false;
    if (connected) history("Disconnected");
    connected = false;
    current = null;
    phase = "Disconnected";
    Quick.refresh(this);
    interruptEngine();
    closeTun();
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  public void onDestroy() {
    shutdown();
    super.onDestroy();
  }

  public void onRevoke() {
    shutdown();
    super.onRevoke();
  }

  void runLoop(String first) {
    Set<String> tried = new HashSet<>();
    int rounds = 0;
    while (running) {
      try {
        if (Relay.physical(this) == null) {
          state("Waiting for network");
          SystemClock.sleep(2500);
          continue;
        }
        Relay.refresh(this, false);
        if (!running) return;
        List<Relay> rows = Relay.ranked(p, country);
        if (rows.isEmpty()) throw new IOException("No relays");
        if (tried.isEmpty() && first == null && rows.stream().noneMatch(r -> r.ms > 0)) {
          state("Testing servers");
          Relay.measure(this, rows.subList(0, Math.min(6, rows.size())));
          rows = Relay.ranked(p, country);
        }
        if (!running) return;
        if (first != null) {
          String target = first;
          rows.sort(Comparator.comparingInt(r -> r.ip.equals(target) ? 0 : 1));
          first = null;
        }
        Relay next = null;
        for (Relay r : rows)
          if (!tried.contains(r.ip)) {
            next = r;
            break;
          }
        if (next == null) {
          tried.clear();
          Relay.refresh(this, true);
          SystemClock.sleep(2000);
          continue;
        }
        relay = next;
        tried.add(next.ip);
        endpoint = next.ip;
        switchNow = false;
        rx = tx = down = up = started = 0;
        exit = "";
        state("Connecting to " + next.country);
        try {
          engine(next);
        } catch (Exception e) {
          if (running) Log.i("OceanVPN", "Session ended " + e.getClass().getSimpleName());
        } finally {
          interruptEngine();
          if (proc != null && proc.isAlive()) proc.destroyForcibly();
          proc = null;
          sock = null;
          server = null;
        }
        if (!running) return;
        if (connected) {
          history(switchNow ? "Switched" : "Connection dropped");
          rounds = 0;
          tried.clear();
          tried.add(next.ip);
        } else if (!switchNow) {
          history("Unreachable");
          record("fail.");
          rounds++;
        }
        connected = false;
        if (!p.getBoolean("retry", true) && !switchNow && !isAlwaysOn()) {
          shutdown();
          return;
        }
        state("Switching servers");
        SystemClock.sleep(switchNow ? 350 : Math.min(8000, 600 + rounds * 400));
      } catch (Exception e) {
        state("Directory unavailable · retrying");
        SystemClock.sleep(7000);
      }
    }
  }

  void record(String key) {
    String k = key + endpoint;
    p.edit().putInt(k, Math.min(100, p.getInt(k, 0) + 1)).apply();
  }

  synchronized void closeTun() {
    try {
      if (device != null) device.close();
    } catch (Exception ignored) {
    }
    device = null;
  }

  String address;
  int mtu;
  List<String> dns = new ArrayList<>();

  synchronized void establishDevice() throws Exception {
    if (!running || address == null) throw new IOException("Missing address");
    Builder b =
        new Builder()
            .setSession("OCEAN VPN · " + country)
            .setMtu(Math.max(1280, Math.min(1500, mtu)))
            .addAddress(address, 32)
            .addRoute("0.0.0.0", 0)
            .setMetered(true);
    if (dns.isEmpty()) dns.add("1.1.1.1");
    for (String d : dns) b.addDnsServer(d);
    Set<String> selected = p.getStringSet("apps", Collections.emptySet());
    if (!selected.isEmpty()) {
      b.addAllowedApplication(getPackageName());
      for (String pkg : selected)
        try {
          b.addAllowedApplication(pkg);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
        }
    }
    b.setConfigureIntent(
        PendingIntent.getActivity(
            this, 1, new Intent(this, Home.class), PendingIntent.FLAG_IMMUTABLE));
    ParcelFileDescriptor next = b.establish();
    if (next == null) throw new IOException("Permission revoked");
    closeTun();
    device = next;
  }

  void send(String command) throws IOException {
    sock.getOutputStream().write((command + "\n").getBytes("UTF-8"));
  }

  void engine(Relay r) throws Exception {
    address = null;
    dns.clear();
    mtu = 1400;
    File path = new File(getCacheDir(), "mgmt-" + System.nanoTime());

    LocalSocket local = new LocalSocket();
    try {
      local.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
      server = new LocalServerSocket(local.getFileDescriptor());
      String dir = getApplicationInfo().nativeLibraryDir;
      ProcessBuilder pb =
          new ProcessBuilder(
              dir + "/libovpnexec.so",
              "--config",
              "stdin",
              "--management",
              path.getPath(),
              "unix",
              "--management-client",
              "--management-hold",
              "--management-query-passwords",
              "--management-signal",
              "--script-security",
              "0");
      pb.environment().put("LD_LIBRARY_PATH", dir);
      pb.directory(getFilesDir());
      pb.redirectErrorStream(true);
      if (!running) return;
      java.lang.Process child = proc = pb.start();
      try (OutputStream config = child.getOutputStream()) {
        config.write(r.config.getBytes("UTF-8"));
      }
      LocalServerSocket listener = server;
      new Thread(
              () -> {
                try (BufferedReader br =
                    new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                  String line;
                  while ((line = br.readLine()) != null) {
                    if (line.contains("Options error"))
                      Log.w("OceanVPN", "Engine configuration rejected");
                  }
                } catch (Exception ignored) {
                } finally {
                  try {
                    listener.close();
                  } catch (Exception ignored) {
                  }
                }
              })
          .start();
      new Handler(Looper.getMainLooper())
          .postDelayed(
              () -> {
                if (proc == child && !connected) interruptEngine();
              },
              30000);
      sock = server.accept();
      if (sock.getPeerCredentials().getUid() != android.os.Process.myUid())
        throw new IOException("Wrong peer");
      send("version 3");
      send("state on");
      send("bytecount 1");
      send("hold release");
      InputStream in = sock.getInputStream();
      StringBuilder tail = new StringBuilder();
      byte[] data = new byte[16384];
      int len;
      while (running && (len = in.read(data)) > 0) {
        FileDescriptor[] fds = sock.getAncillaryFileDescriptors();
        if (fds != null)
          for (FileDescriptor fd : fds) {
            try (ParcelFileDescriptor copy = ParcelFileDescriptor.dup(fd)) {
              if (!protect(copy.getFd())) throw new IOException("Socket protection failed");
            } finally {
              Os.close(fd);
            }
          }
        tail.append(new String(data, 0, len, "UTF-8"));
        int end;
        while ((end = tail.indexOf("\n")) >= 0) {
          String line = tail.substring(0, end).trim();
          tail.delete(0, end + 1);
          handle(line, child);
        }
        if (tail.length() > 65536) throw new IOException("Management protocol");
      }
    } finally {
      path.delete();
      try {
        local.close();
      } catch (Exception ignored) {
      }
    }
  }

  void handle(String line, java.lang.Process child) throws Exception {
    if (line.startsWith(">NEED-OK:")) {
      String key = line.split("'")[1];
      String arg = line.substring(line.indexOf(':', 10) + 1).trim();
      if ("IFCONFIG".equals(key)) {
        String[] args = arg.split(" ");
        address = args[0];
        mtu = Integer.parseInt(args[2]);
      }
      if ("DNSSERVER".equals(key) && arg.matches("[0-9.]+") && dns.size() < 3) dns.add(arg);
      if ("OPENTUN".equals(key)) {
        establishDevice();
        sock.setFileDescriptorsForSend(new FileDescriptor[] {device.getFileDescriptor()});
      }
      send(
          "needok '"
              + key
              + "' "
              + ("PERSIST_TUN_ACTION".equals(key) ? "OPEN_BEFORE_CLOSE" : "ok"));
      sock.setFileDescriptorsForSend(null);
    } else if (line.startsWith(">PASSWORD:Need 'Auth'")) {
      send("username 'Auth' vpn");
      send("password 'Auth' vpn");
    } else if (line.startsWith(">STATE:")) {
      String s = line.split(",")[1];
      Log.i("OceanVPN", "Engine " + s);
      if (s.equals("CONNECTED") && !connected) {
        new Thread(() -> verify(child)).start();
      }
      if (s.equals("RECONNECTING") || s.equals("EXITING")) throw new IOException("Disconnected");
    } else if (line.startsWith(">BYTECOUNT:")) {
      String[] nums = line.substring(11).split(",");
      long a = Long.parseLong(nums[0]), b = Long.parseLong(nums[1]);
      down = Math.max(0, a - rx);
      up = Math.max(0, b - tx);
      rx = a;
      tx = b;
    }
  }

  void verify(java.lang.Process child) {
    ConnectivityManager cm = getSystemService(ConnectivityManager.class);
    int errors = 0;
    while (running && proc == child && child.isAlive()) {
      try {
        if (!connected) state("Checking VPN exit");
        Network vpn = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(vpn);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
          throw new IOException();
        if (connected) {
          java.net.HttpURLConnection check =
              (java.net.HttpURLConnection)
                  vpn.openConnection(
                      new java.net.URL("https://connectivitycheck.gstatic.com/generate_204"),
                      java.net.Proxy.NO_PROXY);
          try {
            check.setConnectTimeout(7000);
            check.setReadTimeout(7000);
            check.setInstanceFollowRedirects(false);
            check.setUseCaches(false);
            if (check.getResponseCode() != 204) throw new IOException();
          } finally {
            check.disconnect();
          }
          errors = 0;
          SystemClock.sleep(45000);
          continue;
        }
        String code = Relay.fetch(vpn, "https://ipinfo.io/country", 100).trim();
        if (!running || proc != child || !child.isAlive()) return;
        if (!country.equals(code)) {
          Log.i("OceanVPN", "Country mismatch");
          child.destroy();
          return;
        }
        if (!connected) {
          exit = code;
          started = SystemClock.elapsedRealtime();
          connected = true;
          record("ok.");
          history("Connected");
          state("Connected");
        }
        errors = 0;
      } catch (Exception e) {
        if (++errors >= 3) {
          child.destroy();
          return;
        }
      }
      SystemClock.sleep(connected ? 45000 : 1100);
    }
  }
}
