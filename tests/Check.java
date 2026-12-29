package dev.ocean.vpn;

import java.security.SecureRandom;
import java.util.Base64;

public class Check {
  public static void main(String[] args) throws Exception {
    if (android.os.Looper.getMainLooper() == null) android.os.Looper.prepareMainLooper();
    byte[] b = new byte[32];
    new SecureRandom().nextBytes(b);
    String k = Base64.getEncoder().encodeToString(b);
    new SecureRandom().nextBytes(b);
    String peer = Base64.getEncoder().encodeToString(b);
    String wg =
        "[Interface]\nPrivateKey = "
            + k
            + "\nAddress = 10.0.0.2/32\nDNS = 1.1.1.1\n[Peer]\nPublicKey = "
            + peer
            + "\nEndpoint = 192.0.2.1:51820\nAllowedIPs = 0.0.0.0/0\n";
    Relay r = Profiles.parse(wg);
    if (!r.wg.config(java.net.InetAddress.getByName(r.ip)).contains("endpoint=192.0.2.1:51820"))
      throw new AssertionError();
    System.out.println("WireGuard full route parsed");
    if (!Tunnel.changed("wifi", "cell")
        || !Tunnel.changed("cell", "wifi")
        || Tunnel.changed("wifi", "wifi")
        || !Tunnel.changed("wifi", null)) throw new AssertionError();
    System.out.println("Simulated transport decisions passed");
    try {
      Profiles.parse(wg.replace("0.0.0.0/0", "10.0.0.0/8"));
      throw new AssertionError();
    } catch (WireProfile.Invalid e) {
      if (!e.getMessage().contains("AllowedIPs") || e.getMessage().contains(k))
        throw new AssertionError();
      System.out.println("Safe route diagnostic passed");
    }
    for (String bad :
        new String[] {
          wg + "[Peer]\n",
          wg + "PostUp = script\n",
          wg + "DNS = 1.1.1.1\n",
          wg.replace(k, "invalid"),
          wg.replace("51820", "65536"),
          wg.replace("1.1.1.1", "127.0.0.1"),
          wg.replace("0.0.0.0/0", "10.0.0.0/8"),
          "client\nup example.sh",
          "remote 127.0.0.1 80\n",
          "auth-user-pass file"
        }) {
      try {
        Profiles.parse(bad);
        throw new AssertionError();
      } catch (Exception ok) {
      }
    }
    System.out.println("Rejected split route, script, incomplete config and credential path");
  }
}
