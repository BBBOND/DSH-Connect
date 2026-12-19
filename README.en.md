<div align="center">
  <img src="docs/media/dsh-app-icon.png" alt="DSH Connect" width="96">
</div>

<h1 align="center">DSH Connect</h1>

<p align="center"><a href="README.md">简体中文</a> | English</p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/rust.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/rust.yml/badge.svg?branch=main" alt="Rust (CLI &amp; Desktop) CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/android.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/android.yml/badge.svg?branch=main" alt="Android CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/ios.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/ios.yml/badge.svg?branch=main" alt="iOS CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/gateway-image.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/gateway-image.yml/badge.svg?branch=main" alt="Gateway image CI"></a>
</p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/releases/latest"><img src="https://img.shields.io/github/v/release/BBBOND/DSH-Connect?display_name=tag&amp;label=latest%20release" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/BBBOND/DSH-Connect" alt="License"></a>
  <img src="https://img.shields.io/badge/platforms-Android%20%7C%20iOS%20%7C%20macOS%20%7C%20Linux-blue" alt="Platforms: Android | iOS | macOS | Linux">
  <a href="https://github.com/BBBOND/DSH-Connect/pkgs/container/dsh-connect-gateway"><img src="https://img.shields.io/badge/GHCR-ghcr.io%2Fbbbond%2Fdsh--connect--gateway%200.7.0-blue?logo=github" alt="GHCR: ghcr.io/bbbond/dsh-connect-gateway 0.7.0"></a>
</p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.7.0"><img src="https://img.shields.io/badge/CLI-0.7.0-blue" alt="CLI 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.7.0"><img src="https://img.shields.io/badge/Desktop-0.7.0-blue" alt="Desktop 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/android-v0.7.0"><img src="https://img.shields.io/badge/Android-0.7.0-blue" alt="Android 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/ios-v0.7.0"><img src="https://img.shields.io/badge/iOS-0.7.0-blue" alt="iOS 0.7.0"></a>
</p>

Bring your desktop DeepSeek Harness workspace to your phone. Manage connections through a native interface, connect using a link or QR code, and open DSH Web inside the app.

The iOS app uses SwiftUI and WKWebView, with Liquid Glass controls on iOS 26 and later. Android uses Kotlin, Jetpack Compose, and WebView, with a connection list, default workspace card, and capsule buttons that follow the same content hierarchy as iOS.

On Linux and macOS, the [Rust CLI](cli/README.md) can start a local DSH Web service and issue device tokens and QR codes. The [GPUI desktop app](desktop/README.md) also lets you start and stop services, open workspaces, and manage DSH versions.

| Component | Purpose |
| --- | --- |
| iOS and Android | Save DSH Web connections, add devices using links or QR codes, and open workspaces inside the app |
| macOS and Linux desktop app | Manage local services and remote connections, and open workspaces from the status bar or tray |
| `dshctl` | Start a gateway on macOS or Linux, and manage device tokens, listening addresses, and network access |

## What you can do

- **Long-press to scan:** On iOS and Android, long-press either the empty-state Add Connection button or the plus button at the top right. A valid launch code saves a connection and leaves you on the home screen, without opening the workspace or making it the default. On Android, the scanner follows the system orientation and rotation lock.
- **Manage multiple workspaces:** Keep a default connection at the top with an Open Workspace button. Use each row's horizontal `⋯` menu to edit, favorite, copy the address, or clear its login session. Long names stay on one line with an ellipsis, while the favorite marker remains visible. The bottom Add Connection button is shown only when the list is empty.
- **Give the webpage more room:** The iOS workspace hides its title and navigation bar. The vertical More and Back controls on the right collapse into an edge handle when idle. Tap or drag left to reveal them; long-press the handle to move it vertically. Android keeps the webpage fullscreen and uses the system Back action.
- **Split workspace (iOS / Android)** lets you keep up to three live previews beside the main pane. Enter from the connection menu, the iOS workspace menu or the Android Back confirmation panel. Tap an empty slot to move the current page there and show Connections in the main pane. The top list includes all saved connections in home screen order. Select a direct connection to open it or tap a preview to bring it back without reloading. If another page is already in the main pane, the two swap places.
- **Adjust the appearance:** Choose light or dark mode and an accent color. iOS uses system glass buttons for save actions; Android uses capsule buttons with subtle highlights and grouped content cards.
- **Keep connections and protect credentials:** Launch tokens are encrypted locally. Uploads and downloads use the app and system file interfaces; download URLs and webpage login credentials are not passed to an external browser.

## Demo

[![DSH Connect: updated connection lists, long-press scanning, and iOS glass controls](docs/media/dsh-connect-cover.png)](docs/media/dsh-connect-1080p60.mp4)

[Full video, 45 seconds](docs/media/dsh-connect-1080p60.mp4) · [Social media cut, 15 seconds](docs/media/dsh-connect-short-1080p60.mp4) · [HTML timeline](docs/promo/index.html)

4:3 · 1440×1080 · 60 fps, with an original soundtrack and Chinese and English subtitles. The video recreates the current interface in HTML/CSS/SVG and exports it frame by frame. Addresses, input text, and pairing patterns are demonstration data. See the [promotional asset guide](docs/promo/README.md) for production details and accompanying copy.

The video shows the Chinese UI. Download the English subtitles for the [full video](docs/media/dsh-connect.en.srt) or the [short cut](docs/media/dsh-connect-short.en.srt).

## Download and install

Starting with 0.7.0, components have separate GitHub Releases (all four components are stable `0.7.0`): CLI uses `cli-v0.7.0`, Desktop uses `desktop-v0.7.0`, Android uses `android-v0.7.0`, and iOS source uses `ios-v0.7.0`. A `v0.7.0` migration Release is kept last for legacy clients and contains migration notes only (no binary assets). Packages keep the `DSH-Connect-<version>-<platform>-<architecture>` naming; release note templates are in [docs/releases/](docs/releases/):

| Component / platform | Architecture | Release / package | Notes |
| --- | --- | --- | --- |
| Android 8.0+ | arm64-v8a, armeabi-v7a, x86, x86_64 | `android-v0.7.0`: `-android-release.apk` | One universal APK contains all four ABIs; minSdk 26 / targetSdk 36. Builds signed with the same key can upgrade an existing installation. |
| macOS 11+ | Universal: arm64 + x86_64 | `desktop-v0.7.0`: `-macos-universal.dmg` | Includes `DSH Connect.app` and `dshctl` for Apple Silicon and Intel. Developer ID signing/notarization is not verified in the current public repository environment; ad hoc packages require right-click Open on first launch. |
| Linux | x86_64 | `desktop-v0.7.0`: `-linux-x86_64.tar.gz` | Includes `dsh-desktop` and `dshctl`. Requires GTK 3, WebKitGTK 4.1, AppIndicator, and xdotool. |
| Linux | aarch64 | `desktop-v0.7.0`: `-linux-aarch64.tar.gz` | The same components for ARM64 Linux desktops, including Asahi Linux and Raspberry Pi desktop environments. |
| macOS / Linux | Universal, x86_64, aarch64 | `cli-v0.7.0`: `-cli-<platform>.tar.gz` | Standalone command-line package containing only `dshctl`, `LICENSE`, and third-party notices. No GTK or WebKit dependency. |
| iOS 17+ | arm64 | `ios-v0.7.0`: source only | No IPA/prebuilt package. Requires Apple developer signing, including the share extension and Packet Tunnel capabilities. Follow the [iOS build instructions](#build-ios). |

Each binary package has a matching `.sha256` checksum file. Desktop packages use ad hoc signing and are not Developer ID signed or notarized (a credential-bearing environment is still required to verify signing/notarization before the 0.7.0 public distribution).

Update checks are available in the apps: Settings → About DSH Connect on desktop, Settings → About → Version Update on Android, and `dshctl self check` in the CLI. Starting with 0.7.0, each client discovers the latest stable release matching its own component prefix (`cli-v` / `desktop-v` / `android-v` / `ios-v`) through paginated GitHub Releases API results, skipping other components, prereleases and drafts. Legacy clients only accept the `v0.7.0` and `v0.6.18` legacy tag whitelist; they see the `v0.7.0` migration notes and install from the linked component Releases manually. The GitHub-release Android build and the macOS desktop app download and verify the installer in-app after the user asks (SHA-256, package identity, signature and version), then hand it to the system installer (Android) or mount the DMG read-only and open Finder for the drag to Applications (macOS); incomplete or invalid assets keep the current version and only offer the release page. Linux keeps manual installation. On iOS, Settings → About → Check for Updates shows the latest version: 0.7.0 uses the source channel with release notes and re-signing instructions, while builds configured for App Store or TestFlight open their official entry; the app never installs an IPA itself. `dshctl self update` still replaces the CLI binary after verifying SHA-256. See [in-app updates and release channels](docs/app-updates.md) and [component release notes](docs/RELEASING.md).

When the desktop runs a newer `dshctl` gateway with the remote update API, the Android / iOS home list shows a blue dot at the top-right of a connection's “More” button whenever that desktop has a DSH update. The menu then offers “Update desktop DSH to x.y.z”. After confirmation, the phone uses its device token to ask that computer's gateway to install the latest release in its current channel while the old service keeps running, briefly stop the gateway, switch and restart, with automatic rollback on startup failure; the phone keeps tracking the task across the gateway restart. Older gateways, plain DSH Web URLs and connections without a pairing token show no update entry. Phones cannot choose arbitrary versions or downgrade, and this does not update the DSH Connect desktop app itself. The gateway checks every 30 minutes; see the [CLI documentation](cli/README.md) for the API and task files.

The desktop app currently has macOS (Cocoa / WKWebView) and Linux (GTK / WebKitGTK) backends. Windows is not supported.

**Known 0.7.0 limitations:** Docker images are researched/documented for local deployment only and are **not published to GHCR or any registry**; real multi-arch Docker builds, Android device upgrade testing, macOS Developer ID signing/notarization, and real App Store/TestFlight channels have not been verified in the corresponding environments; iOS 0.7.0 is source-only.

## Interface preview

The mobile illustrations below share their HTML components with the promotional video and recreate the current native layouts and colors. Desktop images are screenshots from a test environment. Connections use example domains such as `example.com`; no real server addresses, tokens, or working pairing codes are included.

### iOS

iPhone connection home, the glass Save button, and the workspace with its floating controls expanded:

<p>
  <img src="docs/media/current-ui/ios-home.png" width="250" alt="iOS connection home: default workspace card and grouped list">
  <img src="docs/media/current-ui/ios-form.png" width="250" alt="iOS connection editor: Liquid Glass Save button at the bottom">
  <img src="docs/media/current-ui/ios-workspace.png" width="250" alt="iOS workspace: floating More and Back glass controls">
</p>

The iPad layout shows the connection list, default workspace details, and management actions side by side:

<p>
  <img src="docs/media/current-ui/ipad.png" width="720" alt="Illustration of iPad connection management in a two-pane layout">
</p>

### Android

The connection list aligned with iOS, the fixed bottom Save button, and the theme selector and accent color palette:

<p>
  <img src="docs/media/current-ui/android-home.png" width="250" alt="Android connection home: default workspace and horizontal overflow menus">
  <img src="docs/media/current-ui/android-form.png" width="250" alt="Android Add Connection page: fixed Save and Open button">
  <img src="docs/media/current-ui/android-settings.png" width="250" alt="Android settings: segmented theme selector and two-row accent palette">
</p>

### Desktop

`dsh-desktop` uses a Smartisan-inspired management interface for local DSH services and versions:

<p>
  <img src="docs/screenshots/desktop-settings.png" width="420" alt="Desktop settings">
  <img src="docs/screenshots/desktop-updates.png" width="420" alt="Desktop version management">
</p>

DSH Connect uses the workspace and runtime provided by DeepSeek Harness. If you already have a DSH Web service, connect to it directly. To manage a local service, first install `dsh` so it is available in `PATH`, then follow the [CLI quick start](cli/README.md) to start the gateway. The desktop app can connect over a local network, Tailscale, a VPN, or a reverse proxy, depending on the destination's reachability and gateway configuration.

- [Desktop installation and usage](desktop/README.md)
- [Privacy and data storage](docs/PRIVACY.md)
- [Source preparation, builds, and releases](docs/RELEASING.md)
- [0.7.0 component release note templates](docs/releases/)
- [In-app updates and release channels](docs/app-updates.md)
- [Docker / Compose deployment](docs/docker.md)
- [Report a security issue](SECURITY.md)

## Getting started

Button names below are translated for reference; the mobile illustrations show the Chinese UI.

1. On first launch, the connection list is empty. Tap Add Connection (`添加连接`) in the center, or the plus button at the top right, to open the form. Long-press either entry to scan a QR code and save the connection directly. Once connections exist, only the top Add button remains. Android's foldable two-pane layout places it at the top of the sidebar.
2. For manual entry, enter a name and DSH Web address, paste the complete launch URL printed by the terminal, or scan a code inside the form. Tap Save and Open (`保存并打开`) at the bottom. The app separates and encrypts the launch token; the stored `baseUrl` excludes the token, fragment, and sensitive query parameters. When editing an existing connection, the button reads Save Changes (`保存修改`).
3. Choose Direct, Tailscale, or WireGuard. Tailscale uses its official client. For WireGuard, import a configuration to start a tunnel, or check and use an already connected system VPN. Plain HTTP connections require permission under the app's network policy.
4. Tap a connection row or the default card's Open Workspace button to enter DSH Web. On Android, system Back navigates webpage history first, then returns to the connection list at the beginning of that history. On iOS, use the floating More menu for webpage actions and the lower Back button to return to connection home.
5. Use a row's `⋯` menu to edit, favorite, set a default, clear its login session, or delete it. Android also supports long-pressing the row to open this menu. Settings include light/dark mode, accent colors, reduced motion, background preview protection, and diagnostics that omit sensitive data.
6. Launch tokens use Keystore-protected encryption on Android and Keychain-protected encrypted storage on iOS. Subsequent opens start with the stable entry URL and cookies. A main-frame 401 triggers at most one recovery attempt using the saved token; if that fails, the app asks you to update the token or authenticate again. A revoked or replaced server token must be entered again.

Use the public launch address printed by the terminal, preserving its port and path prefix. Do not add `/ui/` yourself when the service is hosted at the domain root.

On Android, scanning the same address and token again preserves the existing configuration; a different token creates a separate connection. Scanning never grants HTTP permission automatically. Any HTTP address can be saved, but before opening it, enable Allow this connection to use plain HTTP (`允许此连接使用明文 HTTP`) in the editor. Once enabled, no IP-range or domain-suffix restriction applies: public IPv4, IPv6, and any valid domain name are supported. The iOS workspace also remembers the vertical position of its edge handle.

## Language

The mobile apps support English and Simplified Chinese and follow the system language by default:

- **Android:** Choose Follow System, 简体中文, or English under Settings → Language. On Android 13+, the same preference is available in system App Languages settings and stays synchronized.
- **iOS:** Open Settings → Language → Change App Language to go to the app’s iOS settings, then select English or Simplified Chinese. iOS saves and applies the selection.

The setting affects the native interface. Connection names, addresses, remote DSH webpages, and server-provided content are preserved. See the [localization guide](docs/LOCALIZATION.md) for translation resources and maintenance.

## Build

<a id="build-ios"></a>

### iOS

Requires Xcode, XcodeGen, and Go; the minimum deployment target is iOS 17. The repository pins the WireGuardKit source. The first build downloads its Go modules.

```sh
brew install xcodegen go
cd ios
xcodegen generate
open DSHApp.xcodeproj
```

Choose a simulator in Xcode to run the app. For a physical device, configure your development team for the main app, ShareExtension, and PacketTunnel, with the required capabilities, matching App Group, and dedicated shared Keychain groups. The project is generated reproducibly with XcodeGen; generated Xcode projects are not committed.

```sh
xcodebuild -project DSHApp.xcodeproj -scheme DSHApp \
  -destination 'platform=iOS Simulator,name=iPhone Air' test
```

Adjust the destination to a simulator available on your machine. An unsigned device archive verifies compilation only; it is not an installable IPA.

To share a link on iOS, choose Save to DSH Connect in the system share sheet. The extension confirms receipt and stages the link in encrypted storage. The main app prefills the Add Connection form on its next launch; you still confirm the save. This flow requires correct team signing and shared-container permissions.

### iOS navigation and workspace

Connection home is the root of a `NavigationStack`. Workspaces, editors, and settings are pushed onto the stack. Editors and settings retain the system navigation bar. The workspace hides its title and navigation bar, with two vertical native glass controls on the right: More above, Back to Connection Home below.

The workspace More menu provides Back, Forward, Reload, Copy Current Address with sensitive information removed, Open in Safari, Connection Home, and Clear This Connection's Login Session. After about four seconds of inactivity, the controls collapse into a short edge handle. Tap it or drag left to reveal them. Auto-hide pauses while a menu is open, a finger is held on the controls, or VoiceOver is active.

The controls respect screen safe areas. Expanding or collapsing them does not resize or reload the webpage. iOS 26 and later use system Liquid Glass; earlier systems and Reduce Transparency mode use fallback surfaces.

### iOS connection home

Connection and adaptive-layout behavior follows `DSH_iOS_Connections_Design_Spec_v2.0.md`. See the [Liquid Glass interface notes](docs/ui-design/ios-liquid-glass-smartisan/README.md) for the current appearance and interactions:

- With no connections, show the empty state and Add Connection button. With one connection, show one card. With multiple connections, place the default first and retain a stable order for the others.
- Regular windows show a default card and grouped connection rows. Tap a row or Open Workspace on the default card to enter the workspace. Each horizontal `⋯` menu offers Open, Edit, Default on/off, Favorite, Copy Address with sensitive information removed, Clear Login Session, and Delete confirmation. Names stay on one line with an ellipsis; accessibility labels retain the full name.
- Layout follows the available geometry: a width below 520 pt or height below 480 pt uses a compact single column. A regular split layout requires at least 520 pt of available width; 820 pt is the regular content's maximum width, not the two-pane threshold. When the system reports a vertical division region, the panes follow the actual fold position.
- Displayed and copied addresses omit user information, queries, and fragments. Connections that have not been probed do not claim to be online or logged in.
- Open, Edit, Delete, and Default actions use the existing `ProfileRepository` and `WebSession` flows, preserving token, cookie, WebView, and authentication behavior.

### iOS app icons

The icons share Android's source artwork, `icon-complete.svg` from `DSH_Icon_Theme_Kit_v1.0`. They are rasterized as opaque 1024×1024 PNGs in `ios/DSHApp/Resources/Assets.xcassets/AppIcon.appiconset`:

- `AppIcon-1024.png`: Official Light, with a light background, dark lettering, and a `#4176E6` arrow.
- `AppIcon-1024-dark.png`: Terminal Dark, with a dark blue background, white lettering, and `#7AAAFF`. On iOS 18 and later, the system selects it for the Dark icon appearance.
- `AppIcon-1024-tinted.png`: grayscale artwork for tinted icons on iOS 18 and later.

iOS currently has no in-app icon switcher. Light and dark icons follow the system's Home Screen → Edit → Customize appearance setting. Android provides an in-app switch.

### Android

Requires JDK 17+ and the Android SDK, including platform 36 and build-tools 36.0.0. Set the SDK location through `ANDROID_HOME` or a local `android/local.properties` file.

```sh
cd android
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest
```

Android retains the V1 feature boundaries from `DSH_Android_Design.md`. Connection lists, editors, and settings use the `ui/smartisan` component layer, with layouts described in the [current Android/iOS alignment notes](design/smartisan/android-ios-alignment.md): a separate default card, 44 dp brand tiles, single-line titles, horizontal overflow menus, and capsule Save buttons. It supports light/dark mode, five fixed accent colors, and system dynamic colors on Android 12+. The workspace WebView has no native toolbar or bottom navigation overlay; it retains the system status bar and Back action.

Connection isolation prefers AndroidX WebKit `MULTI_PROFILE`, bound before the first page load. WebViews without that capability use shared storage and explicitly warn about same-host connection limitations. Global cookie deletion is not used to simulate isolation. Connection metadata and UI preferences use Preferences DataStore. Launch tokens are stored only as Keystore-encrypted envelopes bound to the profile ID, normalized `baseUrl`, and parameter name; plaintext tokens do not enter `Profile`, `StateFlow`, or logs. The old AES vault is migrated once. Tokens stripped by versions before 0.3.0 cannot be recovered and must be entered again after upgrading.

Uploads use the Storage Access Framework (SAF) system document picker, without requesting full-storage access. Authenticated HTTP(S) downloads use SAF CreateDocument and check the exact origin on every hop before sending cookies. Cross-origin redirects are stopped. Blob files are saved inside the app through a bridge restricted to the connection's origin; same-origin iframes can also use it. If the message channel or document-start script is unavailable, the app asks for an upgrade. It has no late-injection fallback after page load and does not hand the download to an external browser or WebView. The system save interface receives only file contents. When you explicitly open a saved file, the viewer receives read-only access to a separate cached copy. TLS errors are always rejected, without a Trust and Continue option.

Debug builds use `com.bbbond.dshapp.debug`, separate from the production package. Instrumentation tests reset the test target's connection vault and WebView data, leaving production data in `com.bbbond.dshapp` untouched.

Release signing reads the local, ignored `android/keystore.properties` file. See `android/keystore.properties.example` for its format. For initial setup, run the interactive script; passwords are not echoed and are written only to the local file:

```sh
bash scripts/setup-android-signing.sh "/absolute/path/to/your.keystore"
```

Without signing configuration, `assembleRelease` produces an unsigned APK. After configuring signing, use `apksigner verify --print-certs` to check the signing certificate fingerprint.

Always use the repository's Gradle 8.14 wrapper. AGP 8.13.x is incompatible with system Gradle 9.6+. Debug APKs can be installed locally; release builds require your release-signing configuration.

```sh
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest
```

Device tests create and remove sample connections inside the test app. Run `adb devices` to find a simulator or test device, then replace `ANDROID_SERIAL` in the example. Sharing a `text/plain` launch address to Android prefills the Add Connection form.

## Storage and connections

- **Android metadata:** Non-sensitive profile fields, excluding tokens, cookies, and passwords, use Preferences DataStore. Chromium manages WebView cookies, LocalStorage, and IndexedDB per WebView Profile.
- **Android launch tokens:** Keystore-encrypted tokens are stored as ciphertext in DataStore. After a restart, the app first opens the stable `baseUrl`. A main-frame 401 triggers one attempt to recover the session using the saved token. The old AES vault is deleted only after a successful migration; failures retain it and show a notice.
- **TLS and HTTP:** TLS uses system trust validation. Certificate errors are rejected, with no bypass or persisted certificate-fingerprint trust. Android's network security `base-config` uses `cleartextTrafficPermitted=true`; `CleartextGate` and `UrlNormalizer` enforce application policy. HTTPS is allowed. Loopback HTTP is treated as device-local access. Other HTTP destinations require consent per connection; once granted, any valid host is allowed, without IP-range or domain-suffix restrictions. HTTP WebView requests must still have the exact connection origin. The system configuration produces the known lint warning `InsecureBaseConfiguration`. Enable the connection's plain HTTP option in its editor. The legacy storage key `allowPrivateHttp` is retained and now means permission for any HTTP host. On iOS, system transport permits native and WebKit HTTP requests, while the app checks connection permission before navigation, validation, and downloads. HTTPS certificates still use system trust validation.
- **Uploads and downloads:** Android uses SAF. Downloads are restricted to the connection's exact origin and check each redirect. Cross-origin redirects stop immediately without forwarding cookies. Logs and diagnostics exclude URL queries, tokens, cookies, and webpage content.
- **Android file-viewer cache:** Cached copies use a 24-hour expiration threshold and are pruned the next time the cache is prepared; they are not automatically destroyed at that time. Android manages temporary read-only URI grants, which usually end when the receiving Activity stack finishes. The grant lifetime differs from the cache threshold. Leaving the workspace does not delete a copy that a viewer may still be reading.
- **iOS sessions:** The vault is AES-encrypted with Keychain-protected keys. Each connection uses an independent in-memory WebKit session; encrypted cookie snapshots restore login state after a cold start. LocalStorage and IndexedDB do not persist across sessions. Opening a connection first uses its stable address and cookies, with at most one token-recovery attempt after a main-frame 401. Certificate errors are rejected; historical in-app fingerprint trust no longer applies.
- **iOS downloads:** Ordinary HTTP(S) downloads use WKDownload with an exact-origin check on every hop. Blob messages are checked against the frame origin supplied by WebKit. Same-origin iframes can download; cross-origin and opaque origins are rejected. The system save interface receives only file contents. Download URLs and login state are not handed to an external browser. Temporary files use separate directories and device file protection and are cleaned up after saving or cancellation.
- **Shared links and launch tokens:** They are not written to app logs or forwarded through external links to third-party sites.

## App icons

The icons directly reuse `DSH_Icon_Theme_Kit_v1.0`; the lettering has not been redrawn:

- `res/drawable-nodpi/`: `dsh_{dark,light}_background.png`, `dsh_{dark,light}_foreground.png`, and `dsh_foreground_monochrome.png`, original 1024×1024 assets.
- `res/mipmap-anydpi-v26/ic_launcher_dark.xml` and `ic_launcher_light.xml`: two adaptive icon themes, both with an Android 13+ monochrome layer for themed icons.

### Switching icons in the app

Under Settings → Icon Style, choose Dark or Light. The setting takes effect immediately.

This uses `activity-alias`: `MainActivity` has no LAUNCHER entry of its own. `.LauncherDark` and `.LauncherLight` each declare their icon, and `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)` enables the selected entry so the launcher sees only one. `LauncherIcon.resolve()` resolves the actual component name through the system: AGP rewrites alias `android:name` using the namespace, while the debug application ID has a `.debug` suffix. Simply concatenating the application ID would produce a nonexistent component.

The system persists the component state across restarts and upgrades. Some launchers take time to refresh the icon or require a launcher restart.

One adaptation is required: the original foreground occupies about 62% of a 108 dp canvas. Against a circular mask's 66 dp safe region, the right end of the underline was clipped on the MI 6. The original PNGs remain unchanged; `dsh_*_foreground_masked.xml` applies a 5% inset to scale the foreground uniformly to 90%. Device checks showed roughly 12% of the circle's radius remaining between the blue artwork and the edge.

The asset kit is an unofficial app icon proposal inspired by DSH colors. It is not an authorization to use DeepSeek trademarks; check the applicable DSH version and brand-use requirements before distribution.

## iOS VPN

- **Tailscale:** Sign in and grant VPN permission in the official client. In Shortcuts, create a shortcut containing Tailscale's Connect action and name it `DSH Tailscale Connect`, or enter another name in DSH Connect. For a Tailscale connection, tap Connect Tailscale, run the shortcut, then return to DSH Connect.
- **WireGuard:** Import a `.conf` file from Files. The configuration is stored in the device-only Keychain, and DSH Connect's Packet Tunnel extension establishes the connection. iOS routes device traffic according to AllowedIPs. When you leave the workspace, DSH Connect requests that its own tunnel stop.
- **Device signing:** Use the same development team for the main app, share extension, and PacketTunnel. The main app and PacketTunnel require the Network Extensions Packet Tunnel capability and the shared Keychain group `$(AppIdentifierPrefix)com.bbbond.dshapp.vpn`.
- **Workspace connection:** Before creating WKWebView, VPN workspaces check the tunnel path to the server address and port. Probes send no token or cookies. The webpage retains its existing TLS and authentication rules.

## Android VPN

- **Tailscale:** Install the official client, sign in, and grant permission there. Client versions that support a connection shortcut can be triggered from DSH Connect. Otherwise, connect in the official client, then verify the current VPN in DSH Connect.
- **WireGuard:** Import a `.conf` file with the system file picker. Android Keystore protects the stored configuration. The built-in tunnel is scoped to DSH Connect and released when you leave the workspace.
- **Connection checks:** Before opening a VPN workspace, the app checks the route and whether DSH Web responds over the current VPN. These probes send no launch token or cookies. Existing login, TLS, and HTTP policies still apply.
- **System VPN:** Android permits one system VPN at a time. Before switching clients, the interface explains the effect on the existing VPN.
- **Verification status:** Real tunnels and real DSH routes have not been validated in this repository. These notes describe the implementation, not a completed acceptance test.

## Known Android V1 limitations

- Verified device: MI 6 with Android API 35 and System WebView 156. Foldables, tablets, split-screen, Tailscale, system VPN, and Android 16/17 have not had equivalent device validation.
- `MULTI_PROFILE` support depends on the device's WebView engine. Without it, the app falls back to shared storage and cannot guarantee account isolation between same-host connections. Settings shows the active strategy.
- Android does not support native HTTP Basic/Digest username-and-password authentication. WebView authentication challenges are canceled without showing a password prompt or saving or submitting those credentials. Native downloads fail on such challenges. DSH token/cookie login and ordinary webpage form login remain available. HTTP password challenges do not trigger saved launch-token recovery. Servers behind reverse-proxy password authentication show an unsupported-authentication notice.
- Manual drag-and-drop ordering is not implemented. Connections are ordered by favorites, recent access, and name, with the default connection first.
- Versions before 0.3.0 stripped tokens to avoid persisting credentials. Those tokens cannot be recovered after upgrading to 0.4.0 or later and must be entered again. Subsequent tokens are encrypted and reused.
- When upgrading from 0.2.0 to 0.3.0 with independent WebView Profiles enabled, old shared cookies are not migrated, so another login may be required.

See the [Android V1 conformance record](docs/shared/android-v1-conformance.md) for implementation details, migration checks, and unverified items, and the [acceptance record](docs/shared/acceptance.md) for verification across both mobile platforms.
