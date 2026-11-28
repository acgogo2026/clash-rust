# Clash Verge for Android

An unofficial Android port of Clash Verge Rev. The desktop source remains at the
repository root; the Android application lives in this directory. The starting
upstream revision is `e287628bf9b9fdad9f14b1a89eba368f5e41951d`.

The phone interface uses a graphite and blue palette, restrained cards, proxy groups,
light/dark themes and consistent navigation labels. Navigation moves to the bottom on phones
and to a sidebar on wider screens. React and Material UI render locally in an
Android WebView; no remote website is required to display the application.

## Supported devices

Android 14 (API 34) or newer, `arm64-v8a` or `x86_64`. The minimum version matches
the Android API targeted by this port's pinned core build. This port does not claim support
for older Android releases or 32-bit devices.

## Features

- HTTPS subscriptions in Clash YAML, node-link lists or Base64 format; local file and pasted-text import.
- Persistent profiles, editable subscription addresses and local source content, manual refresh, profile switching with automatic reconnection and deletion.
- Node share-link export and YAML export, with copying or Android's system file-save dialog.
- Android VPN permission, foreground notification, connect/disconnect and permission revocation.
- Node previews and individual/batch latency tests without enabling the VPN; connected Mihomo proxy groups, node selection, latency/name sorting, rule/global/direct modes.
- Connection traffic, connection termination, bounded logs and theme settings.
- IPv4/IPv6 routes and DNS interception through the Android VPN interface.

An Android `VpnService` creates the tunnel. A small JNI launcher passes its file
descriptor to the Mihomo executable built from a pinned upstream commit. A narrow
source patch skips package-list access only when an existing tunnel descriptor is
provided with automatic routing disabled: ordinary apps cannot read Android's
`/data/system/packages.xml`, and Android already owns the VPN routing rules. The
unmodified command-line Android release must not be substituted for this build.
The userspace gVisor stack handles packets from the descriptor. The application
UID is excluded from the VPN to keep the core's outbound sockets from looping into the tunnel. This
also means subscription downloads made by this application use the underlying
network. The controller binds only to loopback and uses a new random secret per
session. Imported configurations cannot override the Android tunnel, expose local
proxy ports or supply an external web dashboard.

## Build

Use Node.js 22.12+ (24 recommended), JDK 17, Git, Go 1.26.1 and these Android SDK packages:

```text
platforms;android-35
build-tools;35.0.0
platform-tools
ndk;27.2.12479018
cmake;3.22.1
```

Set `JAVA_HOME` and `ANDROID_HOME`, then run from `mobile/`:

```sh
npm ci
npm run android:build
```

The build obtains the exact official Mihomo source revision recorded in
[`scripts/core-manifest.json`](scripts/core-manifest.json), verifies and applies
the Android patch, compiles the core for both ABIs, records binary SHA-256 values
and verifies ELF architecture. It builds the interface, runs Android unit tests and lint, and
assembles `android/app/build/outputs/apk/debug/app-debug.apk`. Both ABIs are bundled.
Gradle rejects missing cores or build receipts that do not match the pinned
source and patch. The build also downloads GeoIP, GeoSite and ASN databases from
the fixed commit in [`scripts/geodata-manifest.json`](scripts/geodata-manifest.json),
checks their sizes and SHA-256 hashes, and bundles them in the APK. Gradle rejects
missing or mismatched geodata. The Gradle wrapper also pins its distribution checksum. The debug APK is suitable
for local testing; publishing requires your own release signing configuration.

The build script can also use SDK and Gradle installations in the repository's
ignored `.tools/` directory. Dependencies and SDK installations are not committed.

To build individual layers:

```sh
npm run build
npm test
npm run prepare:core
npm run prepare:geodata
cd android
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Use `gradlew.bat` on Windows. Install on a connected device with USB debugging:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Import your own subscription or node links, select the profile, tap connect and accept Android's
VPN permission prompt. Select a node in the proxy page after the core starts.
Selecting another profile while connected stops the old core and reconnects with
the selected profile. The switch can be cancelled; if the new core fails to start,
the selected profile remains active and the VPN stops with an error. Profiles can be edited or
refreshed while connected; saved content takes effect on the next connection, leaving the
current session running. Wait for connection transitions to finish before editing. Disconnect
before changing IPv6. Importing and deleting inactive profiles are allowed while connected.
Deleting the active profile requires confirmation to disconnect; deletion waits for the VPN
to stop and leaves the profile intact if stopping times out. Subscription and permission
errors remain visible instead of being reported as a successful connection.

## Import, export and editing

The subscription dialog accepts HTTPS addresses or a single node link. The local
tab accepts pasted text and `.yaml`, `.yml`, `.json` or `.txt` files, up to 8 MiB.
All conversion happens on the device; no subscription-conversion service receives
the node credentials.

Subscription requests identify the bundled Mihomo core and its actual version.
This lets subscription servers choose the supported format and protocols without
mistaking this port's application version for an old desktop Verge release.
The URL path and query parameters are preserved. An HTTP 404 is reported as a
download failure without exposing the subscription URL or response body; client
identification, the complete address and the network used to access it may need
to be compared with a working client.

| Input | Supported conversion |
| --- | --- |
| Clash / Mihomo YAML | Full profiles and bare `proxies` collections |
| Share links and Base64 lists | SS, SSR, VMess, VLESS, Trojan, Hysteria2 / HY2, TUIC, AnyTLS |
| sing-box JSON | SS, VMess, VLESS, Trojan, Hysteria2, TUIC, AnyTLS, SOCKS5, HTTP outbounds |
| Xray JSON | SS, VMess, VLESS, Trojan, SOCKS5, HTTP outbounds |

Supported transports include common TCP, WebSocket, HTTPUpgrade and gRPC forms;
node links additionally support the implemented H2/HTTP variants. TLS and supported
Reality options are preserved. JSON conversion extracts proxy outbounds only: it
does not migrate the original routing, DNS, inbounds or selectors. Converted nodes
receive a selectable `PROXY` group and a `MATCH,PROXY` rule. Unsupported transports
or fields, including XHTTP and chained outbounds, produce an error instead of
silently discarding settings. Keep Clash YAML for configurations outside this
conversion scope.

Use the profile's edit action to rename it, change its HTTPS subscription address,
or edit local node links, Base64, YAML or JSON content in the local-content tab.
New local imports retain their original text in private storage. Profiles imported by
older versions show their stored YAML because the original input was not retained.
A changed address is downloaded and validated before replacing the existing
profile; a failed download leaves the previous profile available. Clearing the
address converts it to a local profile while keeping its nodes. Saving the local-content
tab converts a remote subscription to a local profile. Invalid edits leave the previous
configuration intact, and an error loading the editor prevents an empty overwrite.

The proxy page can display saved nodes without starting the VPN. It uses local nodes,
inline providers and available caches for the current provider source, without exposing
credentials or claiming a live selected node. Missing caches and providers or groups that
require core-specific filtering are identified as requiring a connection for complete
results. Node selection requires a running VPN; latency testing does not.

Tap a node's test button for a single latency measurement, or use batch testing to test
the profile's nodes. While disconnected, a temporary Mihomo process loads the profile and
providers without a TUN interface or local proxy listeners. It makes test requests over the
underlying network, does not ask for VPN permission, and does not route other apps' traffic.
Batch testing can load uncached provider nodes first. Provider download errors are reported
instead of treating an incomplete list as ready. Duplicate node names that cannot be resolved
unambiguously are excluded from testing until renamed.

The temporary core shares up to three probes, shuts down after 15 seconds without requests,
and is cancelled when leaving the proxy page or changing profiles. Its private temporary
configuration is removed during cleanup. Both connected and disconnected tests measure
HTTPS latency to `https://www.gstatic.com/generate_204`, with a five-second probe timeout;
they do not measure download bandwidth. Results remain subject to the profile's unified-delay
setting and need not match clients using different test URLs or timing methods.

Clash YAML chains using `dialer-proxy`, including provider overrides, retain their
entry groups during disconnected tests. Manual group choices are saved per profile
and configuration content, then restored in the temporary core. Changing the source
configuration invalidates those saved choices. Core startup waits until provider
initialization and cached selection restoration finish. Automatic groups keep their
health checks; a first probe can still fail while an initial health check is pending.
Legacy `relay` groups are rejected with guidance to use `dialer-proxy`.

For an entry/exit provider chain, point the exit provider's override at a selector
using the entry provider. Select an entry node and an exit node in their respective
groups. Adding the entry group or `DIRECT` to the exit selector also permits paths
that bypass the exit provider; omit those alternatives when every selection should
use both hops.

Export offers the original stored YAML or node share links. YAML preserves rules
and providers; share links contain nodes only. If a node's settings cannot be
represented without loss, or the configuration uses providers, link export fails
with a suggestion to use YAML. This includes UDP restrictions that the link format
cannot preserve. Imports retain YAML string credentials such as `on` or `yes` and
bare-profile node names used by `dialer-proxy`. Exports contain credentials and are shown only
after the user opens the export action.

Batch testing measures connection latency in milliseconds, not download bandwidth.
It tests up to three nodes at once, shows completed/success/failed counts and allows
cancellation. Cancellation stops scheduling new work and ignores late results;
already running core probes can finish in the background.
Nodes default to ascending latency order; failed and untested nodes follow the
measured nodes. The sort control also offers the subscription's original order
and name order. Sorting changes the display, not the selected node.

## Build on GitHub

Commit this Android port, including `mobile/` and
[`.github/workflows/android-apk.yml`](../.github/workflows/android-apk.yml), to your
own repository's default branch. Forking the unchanged upstream repository alone
does not include this port. Do not upload `.tools/`, `.cache/`, `node_modules/` or
generated native binaries; the workflow installs the toolchains and compiles the
patched core from source.

Open **Actions → Android APK → Run workflow**. When the run succeeds, open it and
download **clash-verge-android-debug-&lt;run number&gt;** under **Artifacts**. Extract
the archive and install `app-debug.apk` on an Android 14+ 64-bit device. The workflow
also uploads a SHA-256 checksum and Android test reports. It runs manually and
does not publish a GitHub Release. No signing secrets are needed for this debug build.

A debug APK is directly installable and includes the real VPN implementation.
Each fresh GitHub runner generates its own debug signing key, so APKs from
different runs, or this computer and GitHub, may not update one another in place.
Do not uninstall an existing installation without preserving its subscriptions;
uninstallation removes application data. Use a stable private signing key when
preparing builds intended for regular updates or distribution.

## Browser development

```sh
npm run dev
```

The browser shows an explicit preview banner and empty data. It does not simulate
a running VPN. Only theme changes work without the Android bridge. All runtime
commands go through `src/services/native.ts`; the Java dispatcher in
`MainActivity.java` implements the corresponding methods.

## Current scope

This is an initial Android port, not full desktop feature parity. Desktop tray,
system proxy/service installation, global shortcuts and the desktop updater do not
apply. Desktop Merge/Script enhancements, WebDAV backup, local file providers,
automatic subscription scheduling, per-app VPN selection and always-on/lockdown
VPN are not implemented. HTTP and inline providers are supported; remote provider
downloads must use HTTPS. Provider cache paths follow each source's identity, so
reordering providers or changing their URL cannot reuse another source's cache.

Default GeoIP, GeoSite and ASN databases are available offline. On the first
connection after installation or a bundled database update, the application
installs verified copies into each profile's private directory, replacing old
partial downloads. Subsequent core auto-updates are retained. If the core reports
an invalid default database during startup, the application stops the core,
restores that database from the APK and retries once per database within the
original startup deadline. It never replaces a file while the core is writing it.

An explicitly different `geox-url` keeps the subscription's custom data source;
that database is not replaced with bundled data and may require a working direct
download on first use. Changing a custom source URL invalidates that database's
previous cache. Remote proxy/rule providers may also require network access.
Startup errors now include the core's specific error or a geodata download hint;
URLs and credentials are redacted.

The automated tests exercise bridge responses, rejection/timeout behavior, input
validation, link and JSON conversion, export round trips, batch cancellation,
traffic calculations, runtime YAML isolation, geodata installation and
repair, startup diagnostics and removal of deleted profiles' cached credentials. Browser layout tests
and a successful APK build do not prove Android VPN connectivity: device-level
verification must also cover permission denial, actual browsing through a node,
background operation, network changes, disconnect and Android revocation.

## License and attribution

This derivative and the original icon are covered by the repository's
[GPL-3.0-only license](../LICENSE). Clash Verge Rev remains a separate upstream
project and does not endorse this port. Mihomo is obtained from
[MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo); its exact tag and checksums
and the Android source patch are recorded in the build inputs. Retain the license
and provide corresponding source
when distributing builds.
Bundled database provenance and upstream attribution are recorded in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
