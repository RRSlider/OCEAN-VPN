# Using personal profiles in OCEAN VPN 0.2.1

VPN Gate is the initial and account-free provider. Tap Provider or Settings → Providers and profiles to import a trusted local .ovpn or .conf file. Saving leaves your current provider unchanged. Disconnect to select or delete a profile. Supply an expected two-letter exit country. A profile can have one explicit backup in the same country, including VPN Gate. Backups do not chain. To change credentials delete and reimport. Deleting the selected profile returns selection to VPN Gate.

Use a self-contained client OpenVPN file with inline CA, explicit protocol and port, certificate and key or plain auth-user-pass prompt. Enter provider-issued OpenVPN credentials if requested. Only a limited set of directives is supported. No scripts or external key paths are executed. WireGuard imports require one peer, IPv4 interface and a default IPv4 route. Android handles app selection. No split routing or IPv6 forwarding. Only use files meant for full-tunnel use.

Profile contents and credentials are encrypted with Android Keystore AES-GCM. Names, expected country, choices and connection history are ordinary private app data. Delete imported source files separately. Exit checks use ipinfo.io after tunnel establishment. Enable Android lockdown to block direct app traffic while connecting.

WireGuard accepts one IPv4 interface address, numeric DNS servers, an endpoint, an optional preshared key, listen port, keepalive and MTU from 1280 to 1500. Include 0.0.0.0/0 in AllowedIPs. IPv6 traffic is blocked. If no IPv4 DNS is supplied, the app uses Cloudflare through the tunnel. Unknown or repeated fields are rejected.

## WireGuard test scope for 0.2.0

On a Moto G7 Power running Android 15, the system file picker imported a temporary profile with fallback disabled. A USB bridge carried encrypted datagrams to an isolated Linux WireGuard peer on the PC, forwarding through a Japanese VPN Gate relay. The PC was also connected through Japan. This setup needed no account for the peer or relay.

The peer saw two distinct handshakes. After both connect and reconnect, an independent Android app verified the VPN route, DNS, a Japanese exit and a complete 1,128,375-byte HTTPS transfer. An IPv6 socket had no route. Public WireGuard hosting, roaming and NAT traversal remain untested. The temporary profile was deleted and the default provider restored.

## 0.2.1 checks

On the Moto G7 Power, the import tests covered an accepted configuration, malformed keys, split routes, extra peers and unsupported directives. A live VPN Gate session verified Japan periodically, recovered from Wi-Fi loss and passed an independent DNS and download probe. Network change decisions were simulated for Wi-Fi and cellular. No active SIM was available to test a cellular transfer.
