# PlugHub

PlugHub finds and controls 2.4 GHz Wi-Fi smart plugs on your home network, from many brands, with no cloud and no account. Everything runs on your Wi-Fi.

## Build

Requirements: JDK 21 (17+ works), Android SDK with platform 37.

```bash
./gradlew assembleDebug          # APK in app/build/outputs/apk/debug/
./gradlew :core:test             # protocol unit tests (pure JVM, no Android SDK needed)
./gradlew :app:testDebugUnitTest # app unit tests
./gradlew :app:lintDebug
```

Install on a phone: `adb install -r app/build/outputs/apk/debug/app-debug.apk`, or download the `PlugHub-debug-apk` artifact from the latest GitHub Actions run.

No hardware? Open the app and tap **Try with demo plugs** (or Settings > Demo plugs). Demo mode includes a power strip, a metering plug, a flaky plug, an offline plug and one that needs a key, so every UI path can be tried.

### Stack

Kotlin 2.4 (AGP 9 built-in Kotlin), Jetpack Compose + Material 3 (dynamic color, dark mode), single activity, MVVM with unidirectional state, Hilt, Room, DataStore, Coroutines/Flow, OkHttp 5, kotlinx.serialization, NsdManager (mDNS), WorkManager, Glance. minSdk 26, compile/target SDK 37. Versions live in `gradle/libs.versions.toml`.

## Modules

| Module | What it holds |
|---|---|
| `:core` | Pure Kotlin/JVM. Every protocol, driver, codec and the discovery coordinator. Fully unit-tested without Android. |
| `:provisioning` | Android library. Puts factory-reset plugs on Wi-Fi (AP mode, `WifiNetworkSpecifier`). |
| `:app` | Compose UI, Room/DataStore, Tink secret storage, device controller, schedules, widget, Quick Settings tile. |

Every brand implements `PlugDriver` (`discover`, `probe`, `getState`, `setPower`) plus optional capability interfaces (countdown, on-plug schedules, LED, rename, push). The UI shows a control only if the device has that capability. Devices are identified by MAC or vendor device ID, never by IP; when a plug stops answering, PlugHub looks for it again and updates its address automatically (DHCP changes).

## Supported devices

| Family | Discovery | Control | Metering | Strips | On-plug schedules / countdown | LED | Needs |
|---|---|---|---|---|---|---|---|
| Smart Life / Tuya 3.1, 3.3, 3.4, 3.5 | UDP 6666/6667/7000 (+3.5 request) | TCP 6668 | DP 18–20 (or cloud mapping) | DP 1..n | Countdown DP | – | Local key (import) |
| TP-Link Kasa (legacy) | UDP 9999 | XOR TCP 9999 | Yes (HS110/KP115…) | Yes (HS300, KP303…) | Schedules + countdown | Yes | Nothing |
| TP-Link Kasa (KLAP firmware) / Tapo | UDP 20002 | KLAP over HTTP | Yes (P110/P115…) | Yes (P300…) | Countdown | Yes | TP-Link account |
| Shelly Gen1 | mDNS `_http._tcp` / sweep | `/relay/N` | Yes | Yes | Schedules + countdown | Yes | Password if set |
| Shelly Plus/Pro (Gen2+) | mDNS `_shelly._tcp` | RPC `Switch.Set` (digest auth) | Yes | Yes | Schedules + countdown | – | Password if set |
| Tasmota | sweep (port 80, `Status 0`) | `/cm?cmnd=Power` | Yes | POWER1..n | Timers | Yes | User/password if set |
| ESPHome | mDNS `_esphomelib._tcp` | REST + event stream (push) | Yes (sensor) | Yes | – | – | Web server component |
| Sonoff DIY / LAN | mDNS `_ewelink._tcp` | HTTP 8081 `/zeroconf/switch` | – | Yes | – | – | Device key for encrypted LAN mode |
| Belkin WeMo | SSDP | SOAP `SetBinaryState` | Insight only | – | – | – | Nothing |
| Custom web plug | add by IP | user URLs, JSON path / regex | Optional JSON path | – | – | – | – |
| Matter | mDNS `_matter._tcp` | Not controlled: sent to Google Home | – | – | – | – | – |

## Getting Smart Life / Tuya local keys

Tuya plugs only accept commands encrypted with a per-device **local key**. You fetch it once:

1. Set the plug up in **Smart Life** as normal (2.4 GHz Wi-Fi).
2. On a computer, create a free account at **iot.tuya.com** → Cloud → Development → Create Cloud Project (industry "Smart Home", pick your data center).
3. In the project: **Devices → Link App Account → Add App Account**, and scan the QR code with Smart Life (Me tab → scan icon).
4. Then either:
   - **In PlugHub:** Settings → Smart Life keys → *Get them from Tuya*, paste the project's **Access ID** and **Access Secret**, choose the same data center. This is the only network call PlugHub makes outside your LAN, and only when you tap it. The secret is not stored.
   - **Or with tinytuya:** `pip install tinytuya && python -m tinytuya wizard`, then in PlugHub choose *Import a file* and pick the generated `devices.json`.
5. PlugHub listens for the plugs' broadcasts to match each key to its IP and protocol version, then adds them.

If you re-pair a plug in Smart Life, its key changes; import again.

## Permissions

| Permission | Why |
|---|---|
| `ACCESS_LOCAL_NETWORK` (Android 17+) | Talk to plugs on your Wi-Fi. Asked with an explanation before the first search. |
| `NEARBY_WIFI_DEVICES` / location (Android ≤ 12) | Only for setting up a brand-new plug (seeing Wi-Fi networks, 5 GHz check). |
| `CHANGE_WIFI_MULTICAST_STATE` | Multicast lock during discovery (mDNS/SSDP). |
| `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`, battery-optimisation exemption | Schedules that run from the phone (for plugs that can't store their own). |

## Security and privacy

- Keys and passwords are encrypted with Tink AEAD, keyset protected by the Android Keystore.
- Diagnostics logs are in memory only and redact every key and password before storing a line.
- Export (Settings → Back up) leaves secrets out unless you tick *Include keys and passwords*.
- No analytics, no backend. Cleartext HTTP is allowed because local plugs only speak HTTP.

## Reliability design

- One mutex per device, so commands never interleave; 2–3 s timeouts with retries for transient errors only.
- Offline devices back off (doubling up to 5 minutes) and trigger a re-locate by device ID.
- Polling only while the app is in the foreground; push where the device supports it (Tuya heartbeat + status updates, ESPHome events).
- Toggles are optimistic and roll back with a snackbar ("Try again") on failure.
- Schedules are stored on the plug when it supports them. Otherwise they are labelled **Runs from this phone** and use exact alarms with a WorkManager retry and safety net. On Samsung, set PlugHub's battery use to *Unrestricted* (Settings explains the steps).

## What has been verified, and what hasn't

Verified:
- All protocol codecs have unit tests with known vectors generated from reference implementations: Tuya 3.1/3.3/3.4/3.5 framing, CRC/HMAC, ECB/GCM and session-key negotiation match **tinytuya** byte for byte; Kasa XOR and the KLAP v1/v2 handshake and encryption match **python-kasa**; Shelly digest auth matches RFC 7616.
- Drivers are tested end to end against simulated devices (fake Tuya TCP server for every version, fake Kasa XOR server, MockWebServer for Tapo KLAP, Shelly, Tasmota, ESPHome, WeMo and Generic).
- `assembleDebug`, unit tests and lint run in GitHub Actions on every push (see the Actions tab for the current status).

Needs real hardware (not tested on physical plugs):
- Every brand against real firmware, especially Tuya 3.5, Tapo/KLAP on newer firmware, Sonoff encrypted LAN mode and WeMo.
- Discovery on a real network (mDNS on Samsung One UI, UDP broadcast reception, multicast lock).
- AP-mode Wi-Fi provisioning flows.
- Phone-run schedule timing under One UI's battery management.

## Known limitations

- **Tuya:** needs a local key from the Tuya cloud (one time). Some newer Tuya firmware disables local control entirely. Protocol 3.5 support follows tinytuya; unusual DP layouts may need the cloud mapping (fetched automatically with *Get them from Tuya*).
- **Tapo/Kasa KLAP:** needs the TP-Link account password; new KLAP-only plugs must be set up in the Kasa/Tapo app first. Tapo schedules are not edited from PlugHub (phone-run schedules are used instead).
- **Matter:** PlugHub detects Matter devices but doesn't include a Matter controller; it sends you to Google Home.
- **Sonoff:** encrypted LAN mode (non-DIY) is best-effort and needs the device key from an eWeLink export.
- **Wi-Fi setup:** only Shelly, Tasmota and older Kasa plugs can be set up from PlugHub. Smart Life, Tapo and others use their own apps first.
- The subnet sweep is limited to a /24 around the phone's address.
- Uncertain protocol details are marked with `TODO(` comments in the code.

## Layout

See [PLAN.md](PLAN.md) for the plan and the file tree.
