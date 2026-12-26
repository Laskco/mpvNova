<div align="center">
  <img src="fastlane/metadata/android/en-US/images/tvBanner.png" alt="mpvNova banner" width="60%" />
</div>

# mpvNova
[![GitHub release (latest by date)](https://img.shields.io/github/v/release/Laskco/mpvNova?logo=github&label=GitHub&cacheSeconds=3600)](https://github.com/Laskco/mpvNova/releases/latest)
[![GitHub all releases](https://img.shields.io/github/downloads/Laskco/mpvNova/total?logo=github&cacheSeconds=3600)](https://github.com/Laskco/mpvNova/releases/latest)
[![build](https://github.com/Laskco/mpvNova/actions/workflows/build.yml/badge.svg)](https://github.com/Laskco/mpvNova/actions/workflows/build.yml)
[![quality](https://github.com/Laskco/mpvNova/actions/workflows/quality.yml/badge.svg)](https://github.com/Laskco/mpvNova/actions/workflows/quality.yml)
[![GitHub Sponsors](https://img.shields.io/badge/GitHub%20Sponsors-sponsor-EA4AAA?logo=githubsponsors&logoColor=white&cacheSeconds=3600)](https://github.com/sponsors/Laskco)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=kofi&logoColor=white&cacheSeconds=3600)](https://ko-fi.com/laskco)
[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-FFDD00?logo=buymeacoffee&logoColor=black&cacheSeconds=3600)](https://buymeacoffee.com/laskco)
[![PayPal](https://img.shields.io/badge/PayPal-donate-00457C?logo=paypal&cacheSeconds=3600)](https://www.paypal.com/donate/?hosted_button_id=R87TNQANCT8KN)
[![TorBox referral](https://img.shields.io/badge/TorBox-referral-00A86B?cacheSeconds=3600)](https://torbox.app/subscription?referral=d85753a3-0ae7-4b0d-8501-16781b12cf24)

mpvNova is a video player for Android TV, Google TV, and Android-based Fire TV devices. It is a fork of [mpv-android](https://github.com/mpv-android/mpv-android), built on [libmpv](https://github.com/mpv-player/mpv), with a TV interface, remote controls, and player customization.

Prefer not to donate? You can also support me by using [my TorBox referral link](https://torbox.app/subscription?referral=d85753a3-0ae7-4b0d-8501-16781b12cf24).

## Documentation

- [Settings guide](docs/settings-guide.md): controls, options, defaults, and device compatibility.
- [Native build guide](buildscripts/README.md): rebuilding mpv and the bundled playback libraries.
- [Contributing](CONTRIBUTING.md): PR requirements, checks, and test APKs.

---

## TV Devices Only

mpvNova supports Android TV, Google TV, and Android-based Fire TV devices running Fire OS. Phones and tablets are not supported, and there are no plans for a mobile interface.

Vega OS Fire TV devices cannot install Android APKs and are not supported.

Fire OS support is best-effort. Some playback problems require fixes in mpv, FFmpeg, libplacebo, or device firmware and cannot be resolved in the app alone.

For phones and tablets, see [mpvEx](https://github.com/marlboro-advance/mpvEx), [mpvKt](https://github.com/abdallahmehiz/mpvKt), or [mpvRx](https://github.com/Riteshp2001/mpvRx).

---

## Screenshots
<div align="center">
  <img src="docs/screenshots/home-screen.png" alt="mpvNova home screen" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/media-library.png" alt="Media library with external storage picker" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/network-shares.png" alt="Network shares browser for SMB, WebDAV, and HTTP servers" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/settings-overview.png" alt="Settings overview" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-controls.png" alt="Player UI with updated decoder badge and audio controls" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-ui-customization.png" alt="Player UI customization with a live player bar preview" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-clock-title-customization.png" alt="Clock and title customization with live player preview" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-color-theme-studio.png" alt="Color Theme Studio with live accent, surface, and preset customization" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/shader-manager.png" alt="Managed GPU shader library with ordering and per-shader controls" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-audio.png" alt="Audio panel" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-subtitles.png" alt="Subtitle panel" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-subtitle-style.png" alt="Subtitle customization with tabbed controls, saved presets, and a separate live preview" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-onlinesubtitles.png" alt="Online subtitles search" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-custom-advanced-panel.png" alt="Custom advanced panel" width="96%" />
</div>

<div align="center">
  <img src="docs/screenshots/player-stats-overlay.png" alt="Playback stats overlay" width="96%" />
</div>

---

## Installation

Download the latest APK from the [GitHub releases page](https://github.com/Laskco/mpvNova/releases).

[![Download Release](https://img.shields.io/badge/Download-Release-blue?style=for-the-badge)](https://github.com/Laskco/mpvNova/releases/latest)

- Use the **universal** APK if you are unsure which build you need.
- Smaller builds are available for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.
- For most Android-based Fire TV sticks, use **universal** or `armeabi-v7a`.
- Check for updates under **Settings > App updates**.

Optional: [Compile mpvNova for speed after sideloading](docs/speed-compilation.md).

---

## Features

- TV interface and remote navigation
- Hyper-optimized [libass](https://github.com/Laskco/mpvNova-libass) for heavy ASS subtitles
- Live **Color Theme Studio** with 39 built-in cinema & OLED presets (including OG OLED and borderless modes), 20 accent colors, custom hex color picker, custom surfaces, panel depth, border styles, focus styling, text tones, and saved/shareable presets
- Live player bar customization (17 built-in presets, surfaces, seekbar colors, thumb outline/color, button order, focus effects) and clock/title styling (17 built-in presets)
- Subtitle styling with **Presets** (10 built-in presets, 7 bundled font families, custom font import), dual subtitles, live subtitle delay HUD (1-tap sync, voice/text sync, per-series delay), and embedded-reference subtitle auto-sync
- Built-in OpenSubtitles.com, SubDL, and Wyzie search
- Intro, outro, recap, and credits skipping
- Audio filters (tuned stock Voice boost, Volume boost, unified DRC/Leveler, Surround downmix, plus opt-in **Alternative filters** with 10 presets per category), Bluetooth delay, and video adjustments
- **HDMI audio passthrough** (Off, Automatic with per-codec HDMI EDID probing, and Manual codec selection) for AC-3, E-AC-3/Atmos, TrueHD/Atmos, DTS, and DTS-HD MA, with live HDMI hotplug handling, in-player Audio drawer controls, and automatic filter/speed/sync bypass and restore
- Automatic Hi10P/MPEG2 fallbacks and decoder controls
- Network shares & media servers browser (SMB, WebDAV, HTTP, FTP/FTPS, SFTP, NFS, DLNA/UPnP, Jellyfin/Emby, and S3-compatible storage) with LAN discovery, server reordering, and local Range-streaming proxy
- Network and buffering presets
- GPU shader management
- Playback resume, auto-next, and per-series memory
- Built-in pause screensaver
- In-app `mpv.conf` and `input.conf` editors
- Settings backup and restore
- In-app updates

See the [settings guide](docs/settings-guide.md) for individual controls and defaults.

---

## Network And Buffering

Open **Settings > Network** or the **Network** tab in the player drawer. Choose a buffering preset or set your own buffer sizes, read-ahead, and connection options.

Most changes apply during playback. **Stream read buffer** and **Connection timeout** require reopening the stream. Larger buffers use more RAM; they do not fix a consistently slow connection.

See [Network and buffering](docs/settings-guide.md#network-and-buffering) for the full list of controls.

---

## Dolby Vision And FEL

**Dolby Vision FEL decoding is disabled by default.** For interleaved Profile 7 video, mpvNova keeps the base video and RPU metadata without decoding the enhancement layer. Other Dolby Vision profiles are unaffected.

To enable FEL decoding, turn on **Dolby Vision FEL decoding** under **Settings > Advanced > Device compatibility** (or set `vd-lavc-dovi-fel=yes` in **Settings > Advanced > Edit mpv.conf**), then reopen the video. Turn it off again to restore the default. Enabling FEL can cause playback failures on some devices.

If a separate enhancement track contains the only RPU metadata, playback falls back to the base layer without it. This is not a DV7-to-DV8.1 conversion, and Dolby Vision output still depends on the device and display. See [decoder compatibility](docs/settings-guide.md#decoders-and-device-compatibility).

---

## Building

### Prerequisites

- JDK 21 (Eclipse Temurin `21.0.13`)
- Android SDK platform `37.2` and build tools `37.0.0`
- Git for version information in builds
- Gradle wrapper `9.9.4`
- Android Gradle Plugin `9.5.3`
- Kotlin `2.5.0`

### App-only build

The repository includes the native libraries. Use Gradle to build the app without rebuilding them.

**Windows**

```powershell
./gradlew.bat :app:assembleDefaultDebug
```

**Linux / macOS**

```bash
./gradlew :app:assembleDefaultDebug
```

### Full native rebuild

To rebuild mpv, FFmpeg, or the JNI libraries, follow the [native build guide](buildscripts/README.md). Native playback builds require Linux or macOS. They are not needed for Android UI changes.

### APK Variants

Available APKs:

- `universal`: all bundled ABIs in one APK
- `arm64-v8a`
- `armeabi-v7a`
- `x86`
- `x86_64`

All APKs support Android 6 and newer. On Android 11 and newer, local file browsing uses the All files access permission.

---

## Releases

### Release signing

Debug builds do not need a release key. To sign release APKs:

- Use [keystore.properties.example](keystore.properties.example) to create a local `keystore.properties`, and keep your key in `keystore/`.
- In CI, set `MPVNOVA_STORE_FILE`, `MPVNOVA_STORE_PASSWORD`, `MPVNOVA_KEY_ALIAS`, and `MPVNOVA_KEY_PASSWORD`.

Prepare release APKs with `./gradlew :app:prepareReleaseAssets` and publish the APKs from `app/build/outputs/release/`.
This also copies the universal APK to `app-api29-universal-release.apk` for older installed updaters. Keep that copy in future releases so users can skip versions without losing the update path. It is the same APK, not a separate API-29 build.

### App updates

Updates are checked from the home screen or **Settings > App updates**, not during playback. The updater downloads the appropriate APK and opens Android's installer.

---

## Official Builds And Branding

Official mpvNova builds are distributed through this repository's [GitHub Releases](https://github.com/Laskco/mpvNova/releases).

The `mpvNova` name, app icon, TV banner, package name `app.mpvnova.player`, release assets, and built-in update endpoint are reserved for official builds. Forks and redistributed builds must use their own app name, package name, signing key, artwork, and update source.

Do not upload mpvNova-branded builds to app stores or third-party stores without permission.

For a transparent launcher icon, use [mpvnova-transparent-icon.png](assets/mpvnova-transparent-icon.png). In Projectivy, long-press the mpvNova tile and select **Edit > Icon > Local file**.

---

## Privacy

[Privacy policy](docs/privacy.html).

---

## Acknowledgments

- [mpv-android](https://github.com/mpv-android/mpv-android)
- [mpv](https://github.com/mpv-player/mpv)
- The contributors to mpv-android, mpv, and their dependencies.

## Star History

[![Star History Chart](https://api.star-history.com/svg?repos=Laskco/mpvNova&type=Date&theme=dark)](https://star-history.com/#Laskco/mpvNova&Date)
