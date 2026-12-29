package dev.ocean.vpn;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public class Home extends Activity {
  static final int BG = 0xff07131e,
      CARD = 0xff112634,
      TEXT = 0xffedf8ff,
      MUTED = 0xffa3bdcb,
      AQUA = 0xff65efd2;
  SharedPreferences p;
  Handler h = new Handler(Looper.getMainLooper());
  LinearLayout root, body, nav;
  TextView title, stats, info, connect, sub, loc;
  int tab;
  String ip;
  boolean fetching;
  String note = "";

  int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  GradientDrawable bg(int color) {
    GradientDrawable d = new GradientDrawable();
    d.setCornerRadius(dp(16));
    d.setColor(color);
    return d;
  }

  LinearLayout column() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(1);
    return l;
  }

  TextView label(String text, int size, int color) {
    TextView t = new TextView(this);
    t.setText(text);
    t.setTextColor(color);
    t.setTextSize(size);
    t.setPadding(dp(10), dp(5), dp(10), dp(5));
    t.setGravity(Gravity.CENTER_VERTICAL);
    if (color != MUTED) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  TextView button(String text, Runnable on) {
    TextView b = label(text, 15, AQUA);
    b.setGravity(Gravity.CENTER);
    b.setBackground(bg(CARD));
    b.setMinHeight(dp(49));
    b.setOnClickListener(v -> on.run());
    b.setFocusable(true);
    b.setAccessibilityDelegate(
        new View.AccessibilityDelegate() {
          public void onInitializeAccessibilityNodeInfo(
              View v, android.view.accessibility.AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(v, i);
            i.setClassName(Button.class.getName());
          }
        });
    return b;
  }

  void add(View v) {
    LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(-1, -2);
    a.bottomMargin = dp(8);
    body.addView(v, a);
  }

  void pair(TextView a, TextView b) {
    LinearLayout row = new LinearLayout(this);
    row.addView(a, new LinearLayout.LayoutParams(0, -1, 1));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(54), -1);
    lp.leftMargin = dp(6);
    row.addView(b, lp);
    add(row);
  }

  void toast(String m) {
    Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
  }

  protected void onCreate(Bundle b) {
    super.onCreate(b);
    p = Relay.prefs(this);
    root = column();
    root.setBackgroundColor(BG);
    root.setOnApplyWindowInsetsListener(
        (v, i) -> {
          Insets z =
              i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
          v.setPadding(z.left, z.top, z.right, z.bottom);
          return i;
        });
    setContentView(root);
    if (b != null) tab = b.getInt("tab", 0);
    render();
  }

  String flagged(String code) {
    String country = name(code);
    if (!code.matches("[A-Z]{2}") || country.equals(code)) return country;
    int base = 0x1F1E6 - 'A';
    String flag =
        new StringBuilder()
            .appendCodePoint(base + code.charAt(0))
            .appendCodePoint(base + code.charAt(1))
            .toString();
    return new android.graphics.Paint().hasGlyph(flag) ? flag + "  " + country : country;
  }

  String name(String code) {
    return new Locale("", code).getDisplayCountry(Locale.ENGLISH);
  }

  protected void onSaveInstanceState(Bundle b) {
    super.onSaveInstanceState(b);
    b.putInt("tab", tab);
  }

  boolean wide() {
    return getResources().getConfiguration().orientation
        == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
  }

  void render() {
    root.removeAllViews();
    if (!wide()) root.addView(label("  O C E A N    /    VPN", 16, AQUA), -1, dp(54));
    ScrollView sc = new ScrollView(this);
    body = column();
    body.setPadding(dp(16), dp(6), dp(16), dp(12));
    sc.addView(body);
    root.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1));
    nav = new LinearLayout(this);
    nav.setPadding(dp(6), dp(5), dp(6), dp(6));
    root.addView(nav, -1, -2);
    String[] labels = {"Connect", "Servers", "History", "Settings"};
    for (int i = 0; i < 4; i++) {
      int j = i;
      TextView b =
          button(
              labels[i],
              () -> {
                tab = j;
                render();
              });
      b.setTextSize(13);
      b.setPadding(0, 0, 0, 0);
      b.setSelected(i == tab);
      if (i != tab) {
        b.setTextColor(MUTED);
        b.setBackgroundColor(BG);
      }
      nav.addView(b, new LinearLayout.LayoutParams(0, -1, 1));
    }
    if (tab == 0) dashboard();
    if (tab == 1) servers();
    if (tab == 2) history();
    if (tab == 3) settings();
  }

  void providers() {
    LinearLayout list = column();
    ScrollView scroll = new ScrollView(this);
    scroll.addView(list);
    list.setPadding(dp(16), dp(12), dp(16), dp(12));
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("VPN provider")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create();
    String active = Profiles.selected(p);
    list.addView(
        label(
            "VPN Gate works without an account. Personal profiles are optional and stay on this"
                + " phone.",
            14,
            MUTED));
    list.addView(
        button(
            (active.equals(Profiles.GATE) ? "✓  " : "") + "VPN Gate · Default",
            () -> select(dialog, Profiles.GATE)));
    for (String id : Profiles.ids(p)) {
      list.addView(
          button(
              (active.equals(id) ? "✓  " : "")
                  + flagged(Profiles.country(p, id))
                  + " · "
                  + Profiles.label(p, id),
              () -> {
                dialog.dismiss();
                manage(id);
              }));
    }
    list.addView(label("ADD A PERSONAL PROFILE", 12, MUTED));
    list.addView(
        button(
            "Import OpenVPN or WireGuard",
            () -> {
              dialog.dismiss();
              Intent pick =
                  new Intent(Intent.ACTION_OPEN_DOCUMENT)
                      .addCategory(Intent.CATEGORY_OPENABLE)
                      .setType("*/*")
                      .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
              try {
                startActivityForResult(pick, 78);
              } catch (ActivityNotFoundException e) {
                toast("No file picker available");
              }
            }));
    list.addView(
        label(
            "Use a trusted .ovpn or .conf file. No app or login is added automatically.",
            13,
            MUTED));
    dialog.show();
    dialog.getWindow().setBackgroundDrawable(bg(BG));
  }

  boolean idle() {
    if (Tunnel.current == null) return true;
    toast("Disconnect before changing provider");
    return false;
  }

  void select(AlertDialog dialog, String id) {
    if (!idle()) return;
    p.edit().putString("provider", id).apply();
    dialog.dismiss();
    tab = 0;
    render();
  }

  void manage(String id) {
    String fallback = p.getString("backup." + id, "");
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(Profiles.label(p, id))
            .setItems(
                new String[] {
                  "Use this profile",
                  "Fallback · " + (fallback.isEmpty() ? "Off" : Profiles.label(p, fallback)),
                  "Delete profile"
                },
                (d, i) -> {
                  if (!idle()) return;
                  if (i == 0) select((AlertDialog) d, id);
                  if (i == 1) backups(id);
                  if (i == 2)
                    new AlertDialog.Builder(this)
                        .setTitle("Delete this profile?")
                        .setMessage(
                            "The original file stays on your device. If selected, the provider will"
                                + " return to VPN Gate.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(
                            "Delete",
                            (z, w) -> {
                              if (idle()) {
                                Profiles.remove(p, id);
                                render();
                              }
                            })
                        .show();
                })
            .setNegativeButton("Close", null)
            .show();
  }

  void backups(String id) {
    List<String> keys = new ArrayList<>();
    keys.add("");
    keys.add(Profiles.GATE);
    for (String k : Profiles.ids(p))
      if (!k.equals(id) && Profiles.country(p, k).equals(Profiles.country(p, id))) keys.add(k);
    String[] labels = new String[keys.size()];
    labels[0] = "Off";
    for (int i = 1; i < labels.length; i++) labels[i] = Profiles.label(p, keys.get(i));
    new AlertDialog.Builder(this)
        .setTitle("If this profile fails")
        .setItems(
            labels,
            (x, i) -> {
              String backup = keys.get(i);
              Runnable save =
                  () -> {
                    if (idle()) {
                      p.edit().putString("backup." + id, backup).apply();
                      toast("Fallback saved");
                    }
                  };
              if (backup.isEmpty()) save.run();
              else
                new AlertDialog.Builder(this)
                    .setTitle("Allow automatic fallback?")
                    .setMessage(
                        "Traffic will switch to "
                            + labels[i]
                            + " in "
                            + flagged(Profiles.country(p, id))
                            + " if this profile fails. "
                            + (backup.equals(Profiles.GATE)
                                ? "VPN Gate volunteers log connection details and packet headers."
                                : "The backup provider will handle your traffic."))
                    .setPositiveButton("Allow", (z, w) -> save.run())
                    .setNegativeButton("Cancel", null)
                    .show();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void importFile(Uri uri) {
    if (uri == null || !"content".equals(uri.getScheme())) {
      toast("Select a local profile");
      return;
    }
    new Thread(
            () -> {
              try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] data = in.readNBytes(131073);
                Profiles.require(data.length <= 131072);
                String source = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                Relay parsed = Profiles.parse(source);
                h.post(
                    () -> {
                      if (!isDestroyed()) profileForm(source, parsed);
                    });
              } catch (WireProfile.Invalid e) {
                h.post(() -> toast(e.getMessage()));
              } catch (Exception e) {
                h.post(
                    () ->
                        toast(
                            "Unsupported profile. Use an inline OpenVPN file or a one-peer"
                                + " full-tunnel WireGuard configuration."));
              }
            })
        .start();
  }

  EditText field(LinearLayout list, String hint) {
    EditText t = new EditText(this);
    t.setHint(hint);
    t.setSingleLine();
    t.setTextColor(TEXT);
    t.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    list.addView(t);
    return t;
  }

  void profileForm(String source, Relay parsed) {
    LinearLayout form = column();
    form.setPadding(dp(16), dp(10), dp(16), dp(14));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(form);
    form.addView(
        label(
            "Confirm the expected exit country. Saving does not select this profile.", 14, MUTED));
    EditText name = field(form, "Profile name"), iso = field(form, "Country code");
    iso.setText(Relay.country(p));
    EditText user = field(form, "OpenVPN username"), pass = field(form, "OpenVPN password");
    pass.setInputType(129);
    if (!parsed.auth) {
      user.setVisibility(View.GONE);
      pass.setVisibility(View.GONE);
    }
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("Import " + (parsed.wg == null ? "OpenVPN" : "WireGuard"))
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create();
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    dialog.show();
    dialog.getWindow().setBackgroundDrawable(bg(BG));
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              String label = name.getText().toString().trim(),
                  code = iso.getText().toString().trim().toUpperCase(Locale.ROOT);
              if (label.isEmpty()
                  || label.length() > 32
                  || label.equalsIgnoreCase("VPN Gate")
                  || Profiles.ids(p).stream()
                      .anyMatch(k -> label.equalsIgnoreCase(Profiles.label(p, k)))) {
                name.setError("Enter a unique name up to 32 characters");
                return;
              }
              if (!Arrays.asList(Locale.getISOCountries()).contains(code)) {
                iso.setError("Use a two-letter code such as JP");
                return;
              }
              String u = user.getText().toString(), pw = pass.getText().toString();
              if (parsed.auth && (u.isEmpty() || pw.isEmpty())) {
                pass.setError("Enter both credentials");
                return;
              }
              try {
                Profiles.quote(u);
                Profiles.quote(pw);
              } catch (Exception e) {
                toast("Invalid credentials");
                return;
              }
              dialog.dismiss();
              new Thread(
                      () -> {
                        try {
                          Profiles.save(p, label, code, source, u, pw);
                          h.post(
                              () -> {
                                if (!isDestroyed()) {
                                  toast("Saved · current provider unchanged");
                                  providers();
                                }
                              });
                        } catch (Exception e) {
                          h.post(() -> toast("Could not encrypt and save profile"));
                        }
                      })
                  .start();
            });
  }

  void dashboard() {
    LinearLayout card = column();
    card.setGravity(Gravity.CENTER);
    card.setPadding(dp(8), dp(14), dp(8), dp(15));
    card.setBackground(bg(CARD));
    ImageView mark = new ImageView(this);
    mark.setImageResource(R.drawable.mark);
    if (!wide()) card.addView(mark, dp(76), dp(76));
    title = label("", 22, TEXT);
    title.setGravity(Gravity.CENTER);
    card.addView(title);
    sub = label("", 14, MUTED);
    sub.setMinLines(2);
    sub.setGravity(Gravity.CENTER);
    card.addView(sub);
    stats = label("", 14, AQUA);
    stats.setMinLines(2);
    stats.setGravity(Gravity.CENTER);
    card.addView(stats);
    if (!wide()) add(card);
    connect = button("Connect", this::toggle);
    connect.setTextColor(BG);
    connect.setBackground(bg(AQUA));
    connect.setMinHeight(dp(56));
    if (wide()) {
      LinearLayout row = new LinearLayout(this);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.addView(card, new LinearLayout.LayoutParams(0, -2, 1.25f));
      LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, -2, 1);
      a.leftMargin = dp(12);
      row.addView(connect, a);
      add(row);
    } else add(connect);
    String provider = Profiles.selected(p);
    add(button("Provider · " + Profiles.label(p, provider), this::providers));
    if (provider.equals(Profiles.GATE)) {
      add(label("LOCATION", 12, MUTED));
      String country = Relay.country(p);
      pair(
          button(
              flagged(country)
                  + "   ·   "
                  + (p.getString("server", "").isEmpty() ? "Automatic" : p.getString("server", "")),
              () -> {
                tab = 1;
                render();
              }),
          star("country." + country, name(country)));
      add(
          button(
              "Switch server",
              () -> {
                if (Tunnel.connected && Tunnel.current != null) Tunnel.current.switchServer();
                else {
                  tab = 1;
                  render();
                }
              }));
    } else add(label("Expected exit · " + flagged(Profiles.country(p, provider)), 14, MUTED));
    info = label("", 13, MUTED);
    add(info);
    add(
        label(
            !provider.equals(Profiles.GATE)
                ? "Fallback · "
                    + Profiles.label(p, p.getString("backup." + provider, ""))
                        .replace("Missing profile", "Off")
                    + " · Check your provider’s privacy policy."
                : "VPN Gate uses volunteer servers and logs connection details and packet headers."
                    + " Avoid sensitive traffic.",
            13,
            MUTED));
    update();
  }

  TextView star(String key, String title) {
    TextView b = button("", () -> {});
    b.setTextSize(21);
    b.setText(p.getBoolean(key, false) ? "★" : "☆");
    b.setContentDescription("Favorite " + title);
    b.setOnClickListener(
        v -> {
          boolean f = !p.getBoolean(key, false);
          p.edit().putBoolean(key, f).apply();
          b.setText(f ? "★" : "☆");
        });
    return b;
  }

  String bytes(long b) {
    return b < 1024
        ? b + " B"
        : b < 1048576
            ? String.format(Locale.US, "%.1f KB", b / 1024d)
            : String.format(Locale.US, "%.1f MB", b / 1048576d);
  }

  void update() {
    if (tab != 0) return;
    Tunnel service = Tunnel.current;
    boolean on = Tunnel.connected && service != null && !service.switchNow;
    boolean connecting = service != null && !on;
    title.setText(
        connecting ? (service.switchNow ? "Switching servers…" : "Connecting…") : Tunnel.phase);
    title.setTextColor(on ? AQUA : TEXT);
    long t = (SystemClock.elapsedRealtime() - Tunnel.started) / 1000;
    sub.setText(
        on
            ? flagged(Tunnel.exit)
                + " · "
                + Tunnel.endpoint
                + "\n"
                + String.format(Locale.US, "%02d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
            : connecting ? Tunnel.phase + "\n" + Tunnel.endpoint : "Ready when you are");
    stats.setText(
        on
            ? "↓ "
                + bytes(Tunnel.down)
                + "/s    ↑ "
                + bytes(Tunnel.up)
                + "/s\n"
                + bytes(Tunnel.rx + Tunnel.tx)
                + " transferred"
            : "↓ —     ↑ —");
    connect.setText(
        service == null
            ? "Connect to " + flagged(Profiles.country(p, Profiles.selected(p)))
            : connecting ? "Cancel" : "Disconnect");
    connect.setEnabled(true);
    int n = p.getStringSet("apps", Collections.emptySet()).size();
    String active = service == null ? "" : service.activeProvider;
    String hint =
        service != null && !active.equals(Profiles.selected(p))
            ? "Using backup · " + Profiles.label(p, active) + "\n"
            : "";
    info.setText(
        hint
            + (n == 0 ? "All apps" : n + " selected apps")
            + "   ·   "
            + (p.getBoolean("retry", true) ? "Auto reconnect on" : "Manual reconnect")
            + "\n"
            + (service == null
                ? "Kill switch in Android VPN settings"
                : service.isLockdownEnabled()
                    ? "Android kill switch on"
                    : "Android kill switch off"));
  }

  Runnable tick =
      new Runnable() {
        public void run() {
          update();
          h.postDelayed(this, 1000);
        }
      };

  final Runnable statusUpdate = this::update;

  void transition(String text) {
    title.setText(text);
    connect.setEnabled(false);
    connect.setText(text);
    h.removeCallbacks(tick);
    h.postDelayed(tick, 1000);
  }

  protected void onResume() {
    super.onResume();
    Tunnel.onStatus = statusUpdate;
    h.post(tick);
  }

  protected void onPause() {
    if (Tunnel.onStatus == statusUpdate) Tunnel.onStatus = null;
    h.removeCallbacks(tick);
    super.onPause();
  }

  void toggle() {
    if (Tunnel.current != null) {
      transition("Disconnecting…");
      Tunnel.stop(this);
      return;
    }
    if (!p.getBoolean("consent", false)) {
      new AlertDialog.Builder(this)
          .setTitle("Before you connect")
          .setMessage(
              "VPN Gate is a public volunteer network. Relays can see destinations and unencrypted"
                  + " traffic. Connection details and packet headers are logged. This replaces your"
                  + " current Android VPN. OCEAN contacts VPN Gate for servers, ipinfo.io for the"
                  + " exit country and Google for connection checks.")
          .setNegativeButton("Cancel", null)
          .setPositiveButton(
              "Continue",
              (d, i) -> {
                p.edit().putBoolean("consent", true).apply();
                permission();
              })
          .show();
    } else permission();
  }

  void permission() {
    Intent ask = VpnService.prepare(this);
    if (ask != null) startActivityForResult(ask, 42);
    else start();
  }

  void start() {
    transition("Connecting…");
    Tunnel.start(this, p.getString("server", null));
  }

  protected void onActivityResult(int r, int code, Intent data) {
    super.onActivityResult(r, code, data);
    if (r == 78 && code == RESULT_OK && data != null) importFile(data.getData());
    if (r == 42) {
      if (code == RESULT_OK) start();
      else toast("VPN permission required");
    }
  }

  void load(boolean force) {
    if (fetching) return;
    fetching = true;
    note = "Checking response times…";
    new Thread(
            () -> {
              String msg = "";
              try {
                Relay.refresh(this, force);
                Relay.measure(this, Relay.ranked(p, Relay.country(p)));
              } catch (Exception e) {
                msg = "Directory unavailable. Tap Refresh to retry.";
              }
              String result = msg;
              h.post(
                  () -> {
                    fetching = false;
                    note =
                        result.isEmpty()
                            ? "Observed speeds come from your traffic. Other speeds are relay"
                                + " estimates."
                            : result;
                    if (tab == 1 && !isDestroyed()) render();
                  });
            })
        .start();
  }

  void servers() {
    if (!Profiles.GATE.equals(Profiles.selected(p))) {
      add(label("Personal profiles", 24, TEXT));
      add(button(Profiles.label(p, Profiles.selected(p)) + " · Manage", this::providers));
      add(label("Choose VPN Gate to browse volunteer servers.", 14, MUTED));
      return;
    }
    if (note.isEmpty()
        && (Relay.all.isEmpty()
            || Relay.ranked(p, Relay.country(p)).stream().anyMatch(r -> !r.udp && r.ms == 0)))
      load(false);
    String code = Relay.country(p);
    pair(button(flagged(code) + "   ▾", this::countries), star("country." + code, name(code)));
    add(
        button(
            "Refresh and test TCP latency",
            () -> {
              load(true);
              render();
            }));
    add(
        label(
            note.isEmpty()
                ? "Observed speeds come from your traffic. Other speeds are relay estimates."
                : note,
            13,
            MUTED));
    add(button("Automatic · " + name(code), () -> choose("")));
    List<Relay> rows = Relay.ranked(p, code);
    if (rows.isEmpty() && !fetching)
      add(label("No compatible servers here. Select a different country or refresh.", 14, MUTED));
    for (Relay r : rows) {
      String text =
          r.protocol()
              + " · "
              + r.ip
              + ":"
              + r.port
              + (r.udp || r.ms == 0 ? "" : r.ms < 0 ? " · Offline" : " · " + r.ms + " ms")
              + "\n"
              + r.rate(p)
              + " · "
              + r.load
              + " online";
      TextView server = button(text, () -> choose(r.key()));
      server.setTextSize(14);
      server.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
      pair(server, star("fav." + r.ip, r.ip));
    }
  }

  void countries() {
    List<String> keys = new ArrayList<>();
    for (Relay r : Relay.all) if (!keys.contains(r.code)) keys.add(r.code);
    keys.sort(
        Comparator.comparing((String k) -> !p.getBoolean("country." + k, false))
            .thenComparing(this::name));
    if (keys.isEmpty()) {
      toast("Refresh the server list first");
      return;
    }
    String[] items = new String[keys.size()];
    for (int i = 0; i < items.length; i++) {
      String k = keys.get(i);
      items[i] = (p.getBoolean("country." + k, false) ? "★  " : "") + flagged(k);
    }
    new AlertDialog.Builder(this)
        .setTitle("Country")
        .setItems(
            items,
            (d, i) -> {
              if (Tunnel.current != null) {
                toast("Disconnect before changing country");
                return;
              }
              p.edit().putString("country", keys.get(i)).remove("server").apply();
              load(false);
              render();
            })
        .show();
  }

  void choose(String server) {
    if (Tunnel.current != null) {
      toast("Disconnect before changing preference");
      return;
    }
    p.edit().putString("server", server).apply();
    tab = 0;
    render();
  }

  void history() {
    add(label("Connection history", 24, TEXT));
    add(label("Last 40 events on this phone. No browsing history.", 14, MUTED));
    add(
        button(
            "Clear history",
            () -> {
              p.edit().remove("history").apply();
              render();
            }));
    try {
      org.json.JSONArray a = new org.json.JSONArray(p.getString("history", "[]"));
      for (int i = 0; i < a.length(); i++) {
        TextView t = label(a.getString(i), 14, TEXT);
        t.setBackground(bg(CARD));
        add(t);
      }
    } catch (Exception ignored) {
    }
  }

  void settings() {
    add(label("Connection", 24, TEXT));
    add(button("Providers and profiles", this::providers));
    Switch udp = new Switch(this);
    udp.setText("VPN Gate · Prefer UDP");
    udp.setTextColor(TEXT);
    udp.setChecked(p.getBoolean("udp", true));
    udp.setMinHeight(dp(54));
    udp.setOnCheckedChangeListener((b, on) -> p.edit().putBoolean("udp", on).apply());
    boolean gate = Profiles.GATE.equals(Profiles.selected(p));
    if (gate) {
      add(udp);
      add(
          label(
              "Off prefers TCP. A selected server goes first. Changes apply next time you connect.",
              13,
              MUTED));
    }
    Switch retry = new Switch(this);
    retry.setText("Auto reconnect and switch servers");
    retry.setTextColor(TEXT);
    retry.setChecked(p.getBoolean("retry", true));
    retry.setMinHeight(dp(54));
    retry.setOnCheckedChangeListener((b, on) -> p.edit().putBoolean("retry", on).apply());
    add(retry);
    add(
        label(
            !gate
                ? "Personal profiles retry only the selected profile and its explicitly chosen"
                    + " backup."
                : "Retries stay in the selected country. One TCP fallback is allowed even with"
                    + " retries off.",
            13,
            MUTED));
    add(button("Choose apps", this::apps));
    add(
        label(
            "All apps use the tunnel unless you choose a list. Other apps then use their normal"
                + " connection.",
            13,
            MUTED));
    add(
        button(
            "Kill switch · Android VPN settings",
            () -> startActivity(new Intent(android.provider.Settings.ACTION_VPN_SETTINGS))));
    add(
        label(
            "Tap the gear beside OCEAN VPN. Enable Always-on VPN and Block connections without VPN."
                + " This can block other apps too. Use all-app routing with lockdown. Without"
                + " lockdown traffic may use the normal network when the VPN stops.",
            14,
            MUTED));
    add(
        button(
            "Add Quick Settings tile",
            () -> {
              if (Build.VERSION.SDK_INT >= 33)
                getSystemService(StatusBarManager.class)
                    .requestAddTileService(
                        new ComponentName(this, Quick.class),
                        "OCEAN VPN",
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.shield),
                        getMainExecutor(),
                        r ->
                            toast(
                                r == 2 || r == 1
                                    ? "Tile available"
                                    : "Use Edit in Quick Settings"));
              else toast("Use Edit in Quick Settings");
            }));
    add(
        button(
            "Open OCEAN Browser",
            () -> {
              Intent i = getPackageManager().getLaunchIntentForPackage("dev.ocean.browser");
              if (i == null) toast("OCEAN Browser is not installed");
              else startActivity(i);
            }));
    add(
        label(
            "In OCEAN Browser, choose Settings → VPN settings → Require Android VPN. Include the"
                + " browser if using an app list.",
            14,
            MUTED));
    add(
        label(
            "Speed estimates use relay reports or observed tunnel traffic. Directory and TCP probes"
                + " use the underlying network. Exit checks use ipinfo.io and connection checks use"
                + " Google through the tunnel. Missing relay DNS falls back to Cloudflare.",
            13,
            MUTED));
    add(
        button(
            "About and licenses",
            () ->
                new AlertDialog.Builder(this)
                    .setTitle("OCEAN VPN 0.2.1")
                    .setMessage(
                        "Independent client for VPN Gate. Not affiliated with the University of"
                            + " Tsukuba. Uses OpenVPN for Android 0.7.69 native OpenVPN engine by"
                            + " Arne Schwabe and contributors. OpenVPN © OpenVPN Inc. GPLv2 with"
                            + " OpenSSL exception.\n\n"
                            + "https://github.com/schwabe/ics-openvpn\n"
                            + "https://www.vpngate.net/en/about_abuse.aspx")
                    .setPositiveButton(
                        "Source and licenses",
                        (d, w) ->
                            startActivity(
                                new android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(
                                        "https://github.com/RRSlider/OCEAN-VPN"))))
                    .show()));
  }

  void apps() {
    if (Tunnel.current != null) {
      toast("Disconnect before changing apps");
      return;
    }
    PackageManager pm = getPackageManager();
    List<ResolveInfo> options =
        pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
    TreeMap<String, String> sorted = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (ResolveInfo r : options) {
      String pkg = r.activityInfo.packageName;
      if (!pkg.equals(getPackageName())) sorted.put(r.loadLabel(pm) + "\n" + pkg, pkg);
    }
    String[] names = sorted.keySet().toArray(new String[0]);
    Set<String> picked = new HashSet<>(p.getStringSet("apps", Collections.emptySet()));
    picked.retainAll(sorted.values());
    boolean[] checked = new boolean[names.length];
    for (int j = 0; j < names.length; j++) checked[j] = picked.contains(sorted.get(names[j]));
    new AlertDialog.Builder(this)
        .setTitle("VPN apps · none means all")
        .setMultiChoiceItems(
            names,
            checked,
            (d, k, on) -> {
              String pkg = sorted.get(names[k]);
              if (on) picked.add(pkg);
              else picked.remove(pkg);
            })
        .setPositiveButton(
            "Save",
            (d, i) -> {
              p.edit().putStringSet("apps", picked).apply();
              render();
            })
        .setNeutralButton("All apps", (d, i) -> p.edit().remove("apps").apply())
        .setNegativeButton("Cancel", null)
        .show();
  }
}
