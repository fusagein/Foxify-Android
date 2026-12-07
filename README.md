# Foxify Android

<p align="left">
  <img src="app/src/main/res/drawable/foxify_brand_icon.png" alt="Foxify Logo" width="72" />
</p>

Native **Kotlin + Jetpack Compose** Android client compatible with **Mozilla's Firefox Built-in VPN (HTTP/2 CONNECT)** infrastructure (`FxA` + `Guardian` + `Remote Settings` + `Android VpnService`).

- **Package ID:** `com.foxify.vpn`
- **Current Version:** `1.0.0` (`versionCode = 5`)
- **Min / Target SDK:** Android 7.0 (API 24) / Android 15 (API 35)
- **ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86_64`

## Direct Download
- **[Download Foxify.apk (Latest Release)](https://github.com/fusagein/Foxify-Android/releases/latest/download/Foxify.apk)**
- Browse all releases on the [Releases page](https://github.com/fusagein/Foxify-Android/releases).

## Key Features
- **Native Jetpack Compose UI**: Custom dark theme with `@tabler/icons` (`v3.28.1`), bilingual **English (LTR · Inter)** and **Persian (RTL · Vazirmatn)** support, and an animated 60fps orbital power button.
- **Mozilla Account & Anti-Bot Resilience**:
  - Direct `api.accounts.firefox.com/v1` authentication (`PBKDF2-SHA256` + `HKDF-SHA256` + `Hawk` MAC + `OAuth 2.0` + `email-2fa` & `totp-2fa`).
  - In-app **Continue with Gmail (Google Sign-In)** & **Browser Sign-In** (`oauth_webchannel_v1` PKCE `S256`, `androidx.webkit` `REQUESTED_WITH_HEADER_ALLOW_LIST`, and `WebChannel` bridge) alongside native credential login.
  - Multi-layer **Fastly Anti-Bot Challenge Solver** (`MozillaVPN/2.24.0` UA + `SHA-256` PoW / `PAT` / `clientmetrics`, `SimpleCookieJar` + `PinnedSessionDns`, same-origin Chromium `WebView` `fetch()` with host-sticky preference & `/__version__` warmup, and `InteractiveVerificationDialog` fallback).
  - Tokens encrypted at rest via **`AndroidKeystore` (`AES-256-GCM`)**.
- **HTTP/2 CONNECT Tunnel (`sing-box 1.15.0-foxify`)**:
  - Powered by prebuilt `app/libs/libbox.aar` via foreground `FoxifyVpnService`.
  - Dynamic Guardian JWT renewal (`Libbox.setBearerToken`), up-to-3-server fallback, pre-resolved `edge-hosts` + DoH DNS (`Cloudflare`, `Google`, `Quad9`, custom DoH), IPv4/IPv6 modes, LAN bypass, custom MTU, and **TLS ClientHello SNI fragmentation**.

## Project Structure
```text
FoxifyAndroid/
├── app/
│   ├── libs/libbox.aar              # Prebuilt sing-box 1.15.0-foxify AAR (arm64-v8a, armeabi-v7a, x86_64)
│   ├── proguard-rules.pro           # R8 keep rules for libbox, kotlinx.serialization, & WebView bridges
│   └── src/
│       ├── main/java/app/foxify/vpn/
│       │   ├── model/               # Settings, account, proxy pass, & traffic state models
│       │   ├── network/             # ControlPlaneHttp, FastlyChallengeSolver, FxA, Guardian, Remote Settings
│       │   ├── security/            # AndroidKeystore AES-GCM & LogSanitizer
│       │   ├── ui/                  # Compose theme, Tabler icons, EN/FA i18n, Home/Servers/Stats/Settings
│       │   └── vpn/                 # FoxifyVpnService, SingBoxConfigBuilder, DnsWireFallback, ExitIpVerifier
│       └── test/java/app/foxify/vpn/# JUnit unit tests (16/16 passing)
├── docs/                            # Technical spec, build guide, test reports, changelog, & licenses
├── scripts/build-libbox.sh          # Optional script to rebuild libbox.aar from Go source
└── gradle/                          # Gradle 8.11.1 wrapper & version catalog
```

## Quick Build
```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk

# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
```
For signed release builds (`FOXIFY_KEYSTORE_PATH` / `keystore.properties`) and `libbox.aar` compilation instructions, see [`docs/Build-Guide.md`](docs/Build-Guide.md).

## Documentation
- [`docs/Project-Spec.md`](docs/Project-Spec.md) — Architecture, protocol specification, UI parity, & feature matrix
- [`docs/Build-Guide.md`](docs/Build-Guide.md) — Reproducible APK & `libbox.aar` build instructions
- [`docs/Test-Report.md`](docs/Test-Report.md) — Unit test results & release APK verification (`16/16` passing)
- [`docs/Changelog.md`](docs/Changelog.md) — Release history
- [`docs/THIRD-PARTY-LICENSES.md`](docs/THIRD-PARTY-LICENSES.md) — Open-source notices (`GPL-3.0`, `Apache-2.0`, `OFL-1.1`, `MIT`)
