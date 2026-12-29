# OCEAN VPN for Android

[Download the signed APK](https://github.com/RRSlider/OCEAN-VPN/releases/latest/download/OCEAN-VPN.apk) · [Release notes and engine source](https://github.com/RRSlider/OCEAN-VPN/releases/latest)

An independent Android client for volunteer [VPN Gate](https://www.vpngate.net/) relays. Choose a country, rank servers, save favorites, select apps and reconnect through another relay when a connection fails. The OpenVPN engine is included. OCEAN Browser is optional.

**Experimental 0.2.1** · Android 11+ · ARM64 only. Tested on one Moto G7 Power running LineageOS. Other devices and 16 KB page sizes are unverified. No independent security audit.

VPN Gate remains the default and needs no account. You can also [import a WireGuard or OpenVPN profile](PROFILES.md). The app includes both engines. You supply your own trusted configuration. A backup provider is optional.

With automatic reconnect enabled, OCEAN watches validated networks and prefers Wi-Fi when choosing the physical network. It reconnects when the connection changes. The exit country is checked at connection, after about a minute and then about every five minutes through ipinfo.io. A mismatch stops the session. Traffic may flow between checks.

## Connect

1. Install the APK, read the relay disclosure and choose a location. Japan is the initial selection.
2. Tap Connect and approve Android’s VPN prompt. This can replace an existing VPN. Wait for Connected and check the exit country.
3. In Settings choose Add Quick Settings tile, or edit Android’s tile panel manually. Tap the tile to disconnect or connect. Unlock the phone if prompted.
4. OCEAN Browser works independently. To route it through this VPN, include it in the app selection.

## Transport and recovery

Automatic selection prefers UDP. Switch off **Prefer UDP** in Settings to try TCP first on the next connection. An explicit server selection takes priority. A failed UDP connection triggers a TCP attempt using advertised profiles in the same country. The IP may change. With retries enabled, the client can continue through additional relays. With retries disabled one TCP fallback is still allowed. Android Always-on can override the retry setting.

The connection screen and Quick Settings show the active protocol. History records recent failures, including timeouts and failed country checks. UDP checks idle connections more frequently than TCP. Repeated failures increase the retry delay with a small randomized offset. After UDP fails, a successful TCP fallback is preferred for five minutes on quick reconnects within the same country and network. A healthy TCP connection stays on TCP until a switch or reconnect.

**Server ranking** uses favorites, latency where available, load and past results. Observed Mbps is a smoothed estimate from active download intervals on that endpoint, including tunnel overhead. Reported Mbps is the directory estimate. Neither guarantees future speed. No separate benchmark download runs automatically. TCP probes measure TCP only.

The app uses up to three valid IPv4 DNS servers from the relay. If none are supplied it configures Cloudflare (1.1.1.1 and 1.0.0.1) through the tunnel. Android Private DNS can affect resolver selection. The client checks the exit after bringing up the tunnel, so the country preference is not a traffic barrier during verification.

## Kill switch

For device-wide protection use all apps. Open Android VPN settings, tap the gear next to OCEAN VPN and enable **Always-on VPN** and **Block connections without VPN**. This can also block apps excluded from the tunnel. A deliberate disconnect can leave the phone offline until you reconnect. To restore ordinary access, disable blocking and Always-on in the same panel. Automatic retries alone allow gaps in coverage.

On the test phone a separate app could obtain a VPN route before disconnect, could obtain no route during lockdown after a tile disconnect, and regained the VPN route after reconnecting. This was a socket routing check. DNS, IPv6, reboot and every possible outage have not been independently tested.

## Privacy and trust

Volunteer operators control the exit. [VPN Gate logs connection information and packet headers](https://www.vpngate.net/en/about_abuse.aspx). Use HTTPS and avoid sensitive activity. Relay availability and speeds vary. The client contacts VPN Gate for the directory, ipinfo.io for exit country and connectivitycheck.gstatic.com for reachability. Country checks depend on third-party geolocation. Connection history and preferences are local. The upstream native engine includes developer debug support. Review logs for sensitive details before sharing.

Independent project. No affiliation with the University of Tsukuba, VPN Gate or OpenVPN Inc.

## Build from this checkout

Use Go 1.27.5, Bash, JDK 17, Python 3, curl, unzip, sha256sum and Android SDK platform 35 with build-tools 35.0.0. Set ANDROID_HOME. Use a new private signing key outside the checkout. For example, use the same password for the key and keystore.

```bash
export OCEAN_KEYSTORE="$HOME/ocean-local.jks"
keytool -genkeypair -keystore "$OCEAN_KEYSTORE" -alias local -keyalg RSA -keysize 3072 -validity 10000
read -rsp "Keystore password " OCEAN_KEYSTORE_PASSWORD
export OCEAN_KEYSTORE_PASSWORD
./prepare-engine.sh
./prepare-wireguard.sh
./build.sh
unset OCEAN_KEYSTORE_PASSWORD
```

The result is out/OCEAN-VPN.apk. A different signing key prevents updating the published app in place. Start with a clean checkout for each build.

## Source and licensing

RRSlider’s code is under [GPL version 2](LICENSE) with [additional linking permission](assets/notices/OCEAN.txt). See [third-party notices](assets/notices/) for component terms and exceptions. The APK contains the same notices.

The preparation script verifies [OpenVPN for Android 0.7.69](https://github.com/schwabe/ics-openvpn/releases/tag/v0.7.69) and extracts two unchanged ARM64 libraries. The [corresponding source archive](https://github.com/RRSlider/OCEAN-VPN/releases/download/v0.2.1/ics-openvpn-0.7.69-source.tar.gz) includes upstream commit f669267e2547fddca04d0bc699739137085eb633, build scripts, expanded submodules and their revisions in modules. OpenVPN core is c29ee42e48df0de5993f7b256829196e67e76006.

For native development extract the archive, enter src and follow .github/workflows/build.yaml for UiOvpn23 with the NDK pinned in main/build.gradle.kts. Run ./gradlew assembleUiOvpn23Release -PicsopenvpnDebugSign=true with a local debug key. Copy libopenvpn.so and libovpnexec.so from the resulting APK’s lib/arm64-v8a directory into this checkout’s lib/ and run ./build.sh without prepare-engine.sh. Native rebuilds may differ from upstream binaries. Release testing used the verified upstream binaries.

The WireGuard engine uses [wireguard-go](https://github.com/WireGuard/wireguard-go/tree/f333402bd9cb) under MIT with Go and Go module notices in [wireguard.txt](assets/notices/wireguard.txt). The adapter is in wire/. The preparation script verifies module checksums through Go and builds for Android ARM64. The release includes wireguard-source.tar.gz with the adapter and vendored dependencies. For an offline engine build, extract that archive over the checkout and use -mod=vendor in prepare-wireguard.sh. Vendored builds have different embedded module metadata.
