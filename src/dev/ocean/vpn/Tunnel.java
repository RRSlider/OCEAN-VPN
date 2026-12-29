package dev.ocean.vpn;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.system.Os;
import android.util.Log;
import java.io.*;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.*;
import java.util.*;
import java.util.concurrent.*;

public final class Tunnel extends VpnService {
  static volatile Tunnel current;
  static volatile Runnable onStatus;
  static final Handler main = new Handler(Looper.getMainLooper());

  void publishStatus() {
    Quick.refresh(this);
    main.post(
        () -> {
          Runnable callback = onStatus;
          if (callback != null) callback.run();
        });
  }

  static volatile String phase = "Disconnected", country = "", endpoint = "", exit = "";
  static volatile long started, rx, tx, down, up;
  static volatile boolean connected;
  volatile boolean running;
  volatile java.lang.Process proc;
  volatile LocalServerSocket server;
  volatile LocalSocket sock;
  volatile ParcelFileDescriptor device;
  volatile Relay relay;
  volatile String problem = "";
  long lastSample;
  int rate;
  static String transport = "";
  boolean usingFallback;
  // A short-lived hint for reconnects on the same underlying network only.
  static volatile Network fallbackNetwork;
  static volatile String fallbackCountry = "";
  static volatile long fallbackUntil;
  String fallbackReason = "";
  long lastSaved;

  void failed(String reason) {
    if (problem.isEmpty()) problem = reason;
  }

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

  synchronized void state(String value) {
    if (!running || current != this || value.equals(phase)) return;
    phase = value;
    Log.i("OceanVPN", value);
    notices.notify(9, notification());
    publishStatus();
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
    getSystemService(ConnectivityManager.class)
        .registerNetworkCallback(
            new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            monitor,
            main);
    String provider = Profiles.selected(p);
    activeProvider = provider;
    country = Profiles.country(p, provider);
    phase = Profiles.GATE.equals(provider) ? "Finding servers" : "Opening profile";
    endpoint = exit = "";
    started = rx = tx = up = down = 0;
    startForeground(9, notification());
    publishStatus();
    String ip = i == null ? null : i.getStringExtra("ip");
    new Thread(
            () -> {
              if (Profiles.GATE.equals(provider)) runLoop(ip);
              else profileLoop(provider);
            },
            "Relay")
        .start();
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
              + endpoint
              + " · "
              + transport);
      for (int j = 0; j < Math.min(39, old.length()); j++) list.put(old.getString(j));
      p.edit().putString("history", list.toString()).apply();
    } catch (Exception ignored) {
    }
  }

  volatile String activeProvider = Profiles.GATE;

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

  volatile Network underlay;
  volatile boolean handoff;

  static boolean changed(Object previous, Object next) {
    return previous != null && !previous.equals(next);
  }

  final Runnable reconsider =
      () -> {
        if (!running
            || !connected
            || switchNow
            || handoff
            || (!p.getBoolean("retry", true) && !isAlwaysOn())) return;
        Network now = Relay.physical(this);
        if (changed(underlay, now)) {
          handoff = true;
          state(now == null ? "Waiting for network" : "Network changed · reconnecting");
          interruptEngine();
        }
      };
  final ConnectivityManager.NetworkCallback monitor =
      new ConnectivityManager.NetworkCallback() {
        void update() {
          main.removeCallbacks(reconsider);
          main.postDelayed(reconsider, 900);
        }

        public void onLost(Network n) {
          update();
        }

        public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
          update();
        }
      };

  void switchServer() {
    if (!connected || switchNow) return;
    switchNow = true;
    state("Switching servers");
    interruptEngine();
  }

  synchronized void shutdown() {
    if (!running) return;
    running = false;
    getSystemService(ConnectivityManager.class).unregisterNetworkCallback(monitor);
    main.removeCallbacks(reconsider);
    if (connected) history("Disconnected");
    connected = false;
    current = null;
    phase = "Disconnected";
    publishStatus();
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

  void profileLoop(String primary) {
    String id = primary;
    int failures = 0;
    while (running) {
      if (Relay.physical(this) == null) {
        state("Waiting for network");
        SystemClock.sleep(2000);
        continue;
      }
      activeProvider = id;
      if (Profiles.GATE.equals(id)) {
        history("Fallback to VPN Gate");
        runLoop("");
        return;
      }
      Relay selected;
      try {
        selected = Profiles.read(p, id);
        if (!country.equals(selected.code)) throw new IOException();
      } catch (Exception e) {
        history("Profile unavailable");
        shutdown();
        return;
      }
      if (!running) return;
      handoff = false;
      underlay = Relay.physical(this);
      relay = selected;
      endpoint = Profiles.label(p, id);
      transport = relay.protocol();
      problem = "";
      switchNow = false;
      usingFallback = false;
      rx = tx = up = down = lastSample = started = 0;
      exit = "";
      state(transport + " · " + endpoint);
      try {
        if (relay.wg == null) engine(relay);
        else wireguard(relay);
      } catch (Exception | LinkageError e) {
        failed("Profile connection failed");
      } finally {
        interruptEngine();
        if (proc != null && proc.isAlive()) proc.destroyForcibly();
        proc = null;
        sock = null;
        server = null;
      }
      if (!running) return;
      if (connected) failures = 0;
      connected = false;
      if (handoff) {
        history("Network changed");
        continue;
      }
      history(problem.isEmpty() ? "Connection ended" : problem);
      String backup = p.getString("backup." + primary, "");
      if (id.equals(primary)
          && !backup.isEmpty()
          && (Profiles.GATE.equals(backup) || country.equals(Profiles.country(p, backup)))) {
        id = backup;
        state("Trying " + Profiles.label(p, id));
        continue;
      }
      if (!p.getBoolean("retry", true) && !isAlwaysOn()) {
        shutdown();
        return;
      }
      id = primary;
      state("Retrying profile");
      SystemClock.sleep(Math.min(30000, 2000 << Math.min(4, failures++)));
    }
  }

  void wireguard(Relay r) throws Exception {
    WireProfile w = r.wg;
    Network network = Relay.physical(this);
    if (network == null) throw new IOException();
    String config = w.config(network.getByName(w.host));
    address = w.address;
    mtu = w.mtu;
    dns.clear();
    dns.addAll(w.dns);
    File path = new File(getCacheDir(), "wg-" + UUID.randomUUID());
    try (LocalSocket local = new LocalSocket()) {
      local.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
      LocalServerSocket listener = server = new LocalServerSocket(local.getFileDescriptor());
      java.lang.Process child =
          proc =
              new ProcessBuilder(
                      getApplicationInfo().nativeLibraryDir + "/liboceanwg.so", path.getPath())
                  .redirectErrorStream(true)
                  .start();
      new Thread(
              () -> {
                try {
                  child.waitFor();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                } finally {
                  try {
                    listener.close();
                  } catch (IOException ignored) {
                  }
                }
              })
          .start();
      new Handler(Looper.getMainLooper())
          .postDelayed(
              () -> {
                if (proc == child && !connected) child.destroy();
              },
              45000);
      if (!running || switchNow) return;
      try (LocalSocket channel = sock = listener.accept()) {
        if (channel.getPeerCredentials().getUid() != android.os.Process.myUid())
          throw new IOException();
        try (OutputStream sink = child.getOutputStream()) {
          sink.write(config.getBytes("UTF-8"));
        }
        OutputStream out = channel.getOutputStream();
        synchronized (this) {
          if (!running || switchNow) return;
          establishDevice();
          channel.setFileDescriptorsForSend(new FileDescriptor[] {device.getFileDescriptor()});
          out.write(1);
          channel.setFileDescriptorsForSend(null);
        }
        DataInputStream in = new DataInputStream(channel.getInputStream());
        while (running && !switchNow) {
          int op = in.read();
          if (op == 'P') {
            FileDescriptor[] fds = channel.getAncillaryFileDescriptors();
            if (fds == null) throw new IOException();
            try {
              for (FileDescriptor fd : fds)
                try (ParcelFileDescriptor copy = ParcelFileDescriptor.dup(fd)) {
                  if (!protect(copy.getFd())) throw new IOException();
                }
            } finally {
              for (FileDescriptor fd : fds) Os.close(fd);
            }
            out.write('Y');
          } else if (op == 'R') {
            new Thread(
                    () -> verify(() -> proc == child && child.isAlive(), child::destroy),
                    "WireGuard exit")
                .start();
          } else if (op == 'S') {
            long received = in.readLong(), sent = in.readLong();
            down = Math.max(0, received - rx);
            up = Math.max(0, sent - tx);
            rx = received;
            tx = sent;
          } else return;
        }
      }
    } finally {
      path.delete();
    }
  }

  void runLoop(String first) {
    Set<String> tried = new HashSet<>();
    int rounds = 0;
    boolean preferUdp = p.getBoolean("udp", true);
    boolean fallback = false;
    if (first == null) first = p.getString("server", null);
    while (running) {
      try {
        Network physical = Relay.physical(this);
        if (physical == null) {
          state("Waiting for network");
          SystemClock.sleep(2500);
          continue;
        }
        if (Relay.all.isEmpty()) state("Finding servers");
        Relay.refresh(this, false);
        if (!running) return;
        List<Relay> rows = Relay.ranked(p, country);
        if (rows.isEmpty()) throw new IOException("No relays");
        if (tried.isEmpty() && rows.stream().noneMatch(r -> r.ms > 0)) {
          List<Relay> probes = new ArrayList<>();
          for (Relay r : rows) if (!r.udp && probes.size() < 6) probes.add(r);
          if (!probes.isEmpty()) {
            if (preferUdp && rows.stream().anyMatch(r -> r.udp)
                || first != null && !first.isEmpty()) {
              new Thread(() -> Relay.measure(getApplicationContext(), probes), "FallbackCheck")
                  .start();
            } else {
              state("Testing servers");
              Relay.measure(this, probes);
              rows = Relay.ranked(p, country);
            }
          }
        }
        if (!running) return;
        boolean reuseTcp =
            tried.isEmpty()
                && physical.equals(fallbackNetwork)
                && country.equals(fallbackCountry)
                && SystemClock.elapsedRealtime() < fallbackUntil;
        boolean udpFirst = preferUdp && !fallback && !reuseTcp;
        String recent = p.getString("recent." + country + (udpFirst ? ".UDP" : ".TCP"), "");
        rows.sort(
            Comparator.comparingInt(
                r ->
                    r.udp != udpFirst
                        ? 4
                        : r.ms < 0 ? 3 : r.key().equals(recent) ? 0 : r.ms > 0 ? 1 : 2));
        if (first != null) {
          String target = first;
          rows.sort(
              Comparator.comparingInt(
                  r -> (r.key().equals(target) || r.ip.equals(target)) ? 0 : 1));
          first = null;
        }
        Relay next = null;
        for (Relay r : rows)
          if (!tried.contains(r.key())) {
            next = r;
            break;
          }
        if (next == null) {
          tried.clear();
          Relay.refresh(this, true);
          SystemClock.sleep(2000);
          continue;
        }
        usingFallback = fallback && !next.udp;
        if (!usingFallback) fallbackReason = "";
        transport = next.protocol();
        problem = "";
        lastSaved = 0;
        rate = 0;
        lastSample = 0;
        handoff = false;
        underlay = physical;
        relay = next;
        tried.add(next.key());
        endpoint = next.ip;
        switchNow = false;
        rx = tx = down = up = started = 0;
        exit = "";
        state((usingFallback ? "TCP fallback · " : transport + " · ") + next.country);
        try {
          engine(next);
        } catch (Exception e) {
          if (running) failed("Session ended");
        } finally {
          interruptEngine();
          if (proc != null && proc.isAlive()) proc.destroyForcibly();
          proc = null;
          sock = null;
          server = null;
        }
        if (!running) return;
        if (handoff) {
          connected = false;
          history("Network changed");
          tried.clear();
          rounds = 0;
          fallback = false;
          continue;
        }
        if (!switchNow) {
          fallback = next.udp || (usingFallback && !connected);
          if (problem.isEmpty()) problem = "Connection dropped";
          if (next.udp) fallbackReason = problem;
          if (reuseTcp && !next.udp) fallbackUntil = 0;
          Log.i("OceanVPN", transport + " · " + problem);
          String lastKey = "recent." + country + "." + transport;
          if (next.key().equals(p.getString(lastKey, ""))) p.edit().remove(lastKey).apply();
          record("fail.");
        } else fallback = false;
        if (connected) {
          history(switchNow ? "Switched" : problem);
          rounds = 0;
          tried.clear();
          tried.add(next.key());
        } else if (!switchNow) {
          history(problem);
          rounds++;
        }
        connected = false;
        boolean tryTcp =
            fallback && rows.stream().anyMatch(r -> !r.udp && !tried.contains(r.key()));
        if (!p.getBoolean("retry", true) && !switchNow && !isAlwaysOn() && !(tryTcp && next.udp)) {
          shutdown();
          return;
        }
        state(
            tryTcp
                ? (next.udp ? "UDP failed · trying TCP" : "Trying another TCP server")
                : "Switching servers");
        int wait =
            (tryTcp && next.udp) || switchNow
                ? 300
                : Math.min(15000, 500 << Math.min(5, Math.max(0, rounds - 3)));
        SystemClock.sleep(wait + ThreadLocalRandom.current().nextInt(wait / 4 + 1));
      } catch (Exception e) {
        state("Directory unavailable · retrying");
        SystemClock.sleep(ThreadLocalRandom.current().nextInt(7000, 12001));
      }
    }
  }

  void record(String key) {
    String k = key + relay.key();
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
    if (dns.isEmpty()) {
      dns.add("1.1.1.1");
      dns.add("1.0.0.1");
      history("No relay DNS · using Cloudflare");
    } else Log.i("OceanVPN", "Relay DNS servers " + dns.size());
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
                if (proc == child && !connected) {
                  failed("Connection timed out");
                  child.destroy();
                }
              },
              r.udp ? 21500 : 30000);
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
      if ("DNSSERVER".equals(key) && arg.matches("[0-9.]+") && dns.size() < 3) {
        try {
          InetAddress ip = InetAddresses.parseNumericAddress(arg);
          if (ip instanceof Inet4Address
              && !ip.isAnyLocalAddress()
              && !ip.isLoopbackAddress()
              && !ip.isMulticastAddress()
              && !dns.contains(arg)) dns.add(arg);
        } catch (IllegalArgumentException ignored) {
        }
      }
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
      send("username 'Auth' " + Profiles.quote(relay.personal ? relay.user : "vpn"));
      send("password 'Auth' " + Profiles.quote(relay.personal ? relay.secret : "vpn"));
    } else if (line.startsWith(">STATE:")) {
      String s = line.split(",")[1];
      Log.i("OceanVPN", "Engine " + s);
      if (s.equals("CONNECTED") && !connected) {
        new Thread(() -> verify(() -> proc == child && child.isAlive(), child::destroy)).start();
      }
      if (s.equals("RECONNECTING") || s.equals("EXITING")) {
        failed(
            line.contains("AUTH_FAILED")
                ? "Authentication rejected"
                : line.contains("ping")
                    ? "Keepalive timeout"
                    : line.contains("tls") ? "TLS handshake failed" : "Engine disconnected");
        throw new IOException("Disconnected");
      }
    } else if (line.startsWith(">BYTECOUNT:")) {
      String[] nums = line.substring(11).split(",");
      long a = Long.parseLong(nums[0]), b = Long.parseLong(nums[1]);
      down = Math.max(0, a - rx);
      up = Math.max(0, b - tx);
      long now = SystemClock.elapsedRealtime(), elapsed = now - lastSample;
      if (!relay.personal
          && connected
          && lastSample != 0
          && elapsed >= 500
          && elapsed <= 5000
          && down >= 65536) {
        int sample = (int) Math.min(1000000L, down * 8 / elapsed);
        int old = rate == 0 ? relay.measured(p) : rate;
        rate = old == 0 ? sample : (old * 3 + sample) / 4;
        if (lastSaved == 0 || now - lastSaved >= 15000) {
          p.edit().putInt("kbps." + relay.key(), rate).apply();
          lastSaved = now;
        }
      }
      lastSample = now;
      rx = a;
      tx = b;
    }
  }

  void verify(java.util.function.BooleanSupplier alive, Runnable stop) {
    ConnectivityManager cm = getSystemService(ConnectivityManager.class);
    long nextExit = 0;
    int errors = 0;
    while (running && alive.getAsBoolean()) {
      try {
        if (!connected) state("Checking VPN exit");
        Network vpn = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(vpn);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
          throw new IOException();
        if (connected && SystemClock.elapsedRealtime() < nextExit) {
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
          SystemClock.sleep(Math.min(45000, Math.max(0, nextExit - SystemClock.elapsedRealtime())));
          continue;
        }
        String code = Relay.fetch(vpn, "https://ipinfo.io/country", 100).trim();
        if (!running || !alive.getAsBoolean()) return;
        if (!code.matches("[A-Z]{2}")) throw new IOException();
        if (connected) Log.i("OceanVPN", "Periodic exit checked");
        nextExit = SystemClock.elapsedRealtime() + (connected ? 300000 : 60000);
        if (!country.equals(code)) {
          failed("Country mismatch");
          stop.run();
          return;
        }
        synchronized (this) {
          if (!running || !alive.getAsBoolean()) return;
          if (!connected) {
            exit = code;
            started = SystemClock.elapsedRealtime();
            connected = true;
            if (!relay.personal) {
              record("ok.");
              p.edit().putString("recent." + country + "." + transport, relay.key()).apply();
              if (relay.udp) fallbackUntil = 0;
              else if (usingFallback) {
                fallbackNetwork = Relay.physical(this);
                fallbackCountry = country;
                fallbackUntil = SystemClock.elapsedRealtime() + 300000;
              }
            }
            history(usingFallback ? "UDP: " + fallbackReason + " → TCP connected" : "Connected");
            state("Connected · " + transport);
          }
        }
        errors = 0;
      } catch (Exception e) {
        if (!running || !alive.getAsBoolean()) return;
        if (++errors >= 3) {
          failed(connected ? "Connectivity check failed" : "Exit verification failed");
          stop.run();
          return;
        }
      }
      SystemClock.sleep(connected ? (errors > 0 ? 5000 : (relay.udp ? 30000 : 45000)) : 1100);
    }
  }
}
