package dev.ocean.vpn;

import android.content.*;
import android.security.keystore.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class Profiles {
  static final String GATE = "gate", ALIAS = "ocean.profiles.v1";

  static String selected(SharedPreferences p) {
    return p.getString("provider", GATE);
  }

  static String label(SharedPreferences p, String id) {
    return GATE.equals(id) ? "VPN Gate" : p.getString("label." + id, "Missing profile");
  }

  static String country(SharedPreferences p, String id) {
    return GATE.equals(id) ? Relay.country(p) : p.getString("iso." + id, "");
  }

  static List<String> ids(SharedPreferences p) {
    List<String> ids = new ArrayList<>(p.getStringSet("profiles", Collections.emptySet()));
    ids.sort(Comparator.comparing(id -> label(p, id), String.CASE_INSENSITIVE_ORDER));
    return ids;
  }

  static synchronized SecretKey key() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
    KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    gen.init(
        new KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes("GCM")
            .setEncryptionPaddings("NoPadding")
            .build());
    return gen.generateKey();
  }

  static String save(
      SharedPreferences p, String name, String iso, String source, String user, String pass)
      throws Exception {
    String id = UUID.randomUUID().toString();
    JSONObject data = new JSONObject().put("source", source).put("user", user).put("pass", pass);
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, key());
    c.updateAAD((id + iso).getBytes(StandardCharsets.UTF_8));
    Base64.Encoder b = Base64.getEncoder();
    String sealed =
        b.encodeToString(c.getIV())
            + "."
            + b.encodeToString(c.doFinal(data.toString().getBytes(StandardCharsets.UTF_8)));
    Set<String> ids = new HashSet<>(ids(p));
    ids.add(id);
    if (!p.edit()
        .putStringSet("profiles", ids)
        .putString("profile." + id, sealed)
        .putString("label." + id, name)
        .putString("iso." + id, iso)
        .commit()) throw new IOException();
    return id;
  }

  static Relay read(SharedPreferences p, String id) throws Exception {
    String[] values = p.getString("profile." + id, "").split("\\.");
    String iso = country(p, id);
    Base64.Decoder b = Base64.getDecoder();
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, b.decode(values[0])));
    c.updateAAD((id + iso).getBytes(StandardCharsets.UTF_8));
    JSONObject data =
        new JSONObject(new String(c.doFinal(b.decode(values[1])), StandardCharsets.UTF_8));
    Relay r = parse(data.getString("source"));
    r.user = data.getString("user");
    r.secret = data.getString("pass");
    r.id = id;
    r.code = iso;
    r.country = new Locale("", iso).getDisplayCountry(Locale.ENGLISH);
    return r;
  }

  static void remove(SharedPreferences p, String id) {
    Set<String> set = new HashSet<>(ids(p));
    set.remove(id);
    SharedPreferences.Editor e =
        p.edit()
            .putStringSet("profiles", set)
            .remove("profile." + id)
            .remove("label." + id)
            .remove("iso." + id)
            .remove("backup." + id);
    if (id.equals(selected(p))) e.remove("provider");
    for (String k : set) if (id.equals(p.getString("backup." + k, ""))) e.remove("backup." + k);
    e.apply();
  }

  static void require(boolean ok) throws IOException {
    if (!ok) throw new IOException("Unsupported profile");
  }

  static Relay parse(String source) throws Exception {
    require(source.length() <= 131072 && source.indexOf(0) < 0);
    Relay r = new Relay();
    r.personal = true;
    if (source.contains("[Interface]")) {
      r.wg = WireProfile.parse(source);
      r.ip = r.wg.host;
      r.port = r.wg.port;
      r.udp = true;
      return r;
    }
    // Rebuild from a narrow set of directives. Never pass a raw profile to the engine.
    StringBuilder cfg =
        new StringBuilder(
            "client\n"
                + "dev tun\n"
                + "nobind\n"
                + "remote-cert-tls server\n"
                + "redirect-gateway def1\n"
                + "connect-retry-max 1\n"
                + "connect-timeout 8\n"
                + "hand-window 15\n"
                + "verb 3\n");
    Set<String> blocks = new HashSet<>();
    String block = "", proto = "";
    boolean ca = false;
    for (String raw : source.split("\n")) {
      String line = raw.trim();
      if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
      if (!block.isEmpty()) {
        if (line.equals("</" + block + ">")) block = "";
        else require(line.matches("[a-zA-Z0-9+/= -]+"));
        cfg.append(line).append('\n');
        continue;
      }
      if (line.matches("<(ca|cert|key|tls-auth|tls-crypt)>")) {
        block = line.substring(1, line.length() - 1);
        require(blocks.add(block));
        ca |= block.equals("ca");
        cfg.append(line).append('\n');
        continue;
      }
      String[] a = line.split("\\s+");
      switch (a[0]) {
        case "remote":
          require(
              a.length == 3
                  && a[1].matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}")
                  && a[2].matches("[0-9]{1,5}"));
          int port = Integer.parseInt(a[2]);
          require(port > 0 && port <= 65535);
          if (r.ip == null) {
            r.ip = a[1];
            r.port = port;
          }
          cfg.append("remote ").append(a[1]).append(" ").append(port).append('\n');
          break;
        case "proto":
          require(a.length == 2 && a[1].matches("udp4?|tcp4?(-client)?"));
          proto = a[1].startsWith("udp") ? "udp4" : "tcp-client";
          break;
        case "auth-user-pass":
          require(a.length == 1);
          r.auth = true;
          cfg.append("auth-user-pass\n");
          break;
        case "verify-x509-name":
          require(line.matches("verify-x509-name [A-Za-z0-9_.-]+ (name|name-prefix)"));
          cfg.append(line).append('\n');
          break;
        case "auth":
        case "cipher":
        case "data-ciphers":
        case "data-ciphers-fallback":
        case "key-direction":
        case "tls-version-min":
        case "tun-mtu":
        case "mssfix":
        case "reneg-sec":
        case "tls-cipher":
          require(
              a.length == 2 && a[1].matches("[A-Za-z0-9.:_-]+") && !a[1].equalsIgnoreCase("none"));
          cfg.append(a[0]).append(' ').append(a[1]).append('\n');
          break;
        case "remote-cert-tls":
          require(line.equals("remote-cert-tls server"));
          break;
        case "client":
        case "dev":
        case "nobind":
        case "persist-key":
        case "persist-tun":
        case "verb":
        case "resolv-retry":
        case "explicit-exit-notify":
        case "remote-random":
        case "redirect-gateway":
        case "auth-nocache":
        case "script-security":
        case "fast-io":
        case "pull":
        case "resolv-retry-max":
        case "mute-replay-warnings":
        case "sndbuf":
        case "rcvbuf":
        case "ping":
        case "ping-restart":
        case "keepalive":
          break;
        default:
          throw new IOException("Unsupported setting");
      }
    }
    require(
        ca
            && block.isEmpty()
            && r.ip != null
            && !proto.isEmpty()
            && (r.auth || blocks.containsAll(Arrays.asList("cert", "key"))));
    r.udp = proto.startsWith("udp");
    r.config = cfg.append("proto ").append(proto).append("\nping 10\nping-exit 45\n").toString();
    return r;
  }

  static String quote(String s) throws IOException {
    require(s.length() <= 512 && !s.matches("(?s).*\\p{Cntrl}.*"));
    return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }
}
