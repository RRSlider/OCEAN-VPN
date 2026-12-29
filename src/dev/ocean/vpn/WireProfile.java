package dev.ocean.vpn;

import static dev.ocean.vpn.Profiles.require;

import android.net.InetAddresses;
import java.net.*;
import java.util.*;

final class WireProfile {
  String host, address, keys;
  int port, mtu, keep, listen;
  final List<String> dns = new ArrayList<>();

  private static int number(String text, int min, int max) {
    if (!text.matches("[0-9]{1,5}")) throw new IllegalArgumentException();
    int n = Integer.parseInt(text);
    if (n < min || n > max) throw new IllegalArgumentException();
    return n;
  }

  private static String key(String value) throws Exception {
    byte[] data = Base64.getDecoder().decode(value);
    require(data.length == 32 && !Arrays.equals(data, new byte[32]));
    String digits = "0123456789abcdef";
    StringBuilder hex = new StringBuilder();
    for (byte b : data) hex.append(digits.charAt((b & 255) >> 4)).append(digits.charAt(b & 15));
    return hex.toString();
  }

  static WireProfile parse(String source) throws Exception {
    WireProfile w = new WireProfile();
    Map<String, String> fields = new HashMap<>();
    int section = 0;
    for (String raw : source.split("\n")) {
      String s = raw.split("#", 2)[0].trim();
      if (s.isEmpty()) continue;
      if (s.equals("[Interface]")) {
        require(section == 0);
        section++;
        continue;
      }
      if (s.equals("[Peer]")) {
        require(section == 1);
        section++;
        continue;
      }
      String[] pair = s.split("=", 2);
      require(section > 0 && pair.length == 2);
      String k = pair[0].trim().toLowerCase(Locale.ROOT);
      require(
          k.matches(
              section == 1
                  ? "privatekey|address|dns|mtu|listenport"
                  : "publickey|endpoint|allowedips|persistentkeepalive|presharedkey"));
      require(fields.put(k, pair[1].trim()) == null);
    }
    require(
        fields
            .keySet()
            .containsAll(
                Arrays.asList("address", "allowedips", "privatekey", "publickey", "endpoint")));
    for (String item : fields.get("address").split(",", -1)) {
      String[] p = item.trim().split("/", -1);
      require(p.length <= 2);
      InetAddress a = InetAddresses.parseNumericAddress(p[0]);
      require(!a.isAnyLocalAddress() && !a.isLoopbackAddress() && !a.isMulticastAddress());
      if (p.length == 2) number(p[1], 0, a instanceof Inet4Address ? 32 : 128);
      if (a instanceof Inet4Address) {
        require(w.address == null);
        w.address = a.getHostAddress();
      }
    }
    require(w.address != null);
    if (fields.containsKey("dns"))
      for (String item : fields.get("dns").split(",", -1)) {
        InetAddress d = InetAddresses.parseNumericAddress(item.trim());
        require(!d.isAnyLocalAddress() && !d.isLoopbackAddress() && !d.isMulticastAddress());
        if (d instanceof Inet4Address) w.dns.add(d.getHostAddress());
      }
    Set<String> routes = new HashSet<>();
    for (String item : fields.get("allowedips").split(",", -1)) routes.add(item.trim());
    require(routes.remove("0.0.0.0/0"));
    routes.remove("::/0");
    require(routes.isEmpty());
    String ep = fields.get("endpoint");
    int colon = ep.lastIndexOf(':');
    require(colon > 0);
    w.host = ep.substring(0, colon);
    if (w.host.startsWith("[") && w.host.endsWith("]")) {
      w.host = w.host.substring(1, w.host.length() - 1);
      require(InetAddresses.parseNumericAddress(w.host) instanceof Inet6Address);
    } else require(w.host.length() <= 253 && w.host.matches("[A-Za-z0-9.-]+"));
    w.port = number(ep.substring(colon + 1), 1, 65535);
    w.keep = number(fields.getOrDefault("persistentkeepalive", "0"), 0, 65535);
    w.listen = number(fields.getOrDefault("listenport", "0"), 0, 65535);
    w.mtu = number(fields.getOrDefault("mtu", "1280"), 1280, 1500);
    w.keys =
        "private_key="
            + key(fields.get("privatekey"))
            + "\nlisten_port="
            + w.listen
            + "\nreplace_peers=true\npublic_key="
            + key(fields.get("publickey"))
            + "\n";
    if (fields.containsKey("presharedkey"))
      w.keys += "preshared_key=" + key(fields.get("presharedkey")) + "\n";
    return w;
  }

  String config(InetAddress addr) {
    String ip = addr.getHostAddress();
    return keys
        + "endpoint="
        + (addr instanceof Inet6Address ? "[" + ip + "]" : ip)
        + ":"
        + port
        + "\npersistent_keepalive_interval="
        + keep
        + "\nreplace_allowed_ips=true\nallowed_ip=0.0.0.0/0\n";
  }
}
