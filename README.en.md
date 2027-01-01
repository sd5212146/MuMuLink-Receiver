<div align="center">

<img src="icon-256.png" width="128" alt="MuMuLink Receiver logo"/>

# MuMuLink Receiver

**Mirror your Android handheld to an Android TV / monitor / portable screen — wirelessly, with no PC involved.**

<sub>[简体中文](README.md) | English</sub>

</div>

> **Download**: grab `MuMuLink-Receiver.apk` (~1.1 MB) from [Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest) and install it on the TV.
>
> **PC side**: if you want to mirror the handheld to a computer *and* control it with mouse / keyboard / gamepad, see [MuMu_Link](https://github.com/sd5212146/MuMu_Link) — this receiver is the TV-side sibling of that project. Pure Java, no AndroidX, no Gradle.

---

## See it in action

<img src="docs/img/real-setup-en.jpg" width="880" alt="Real setup: handheld + PC + second screen">

<p align="center"><sub>▲ Shot on a real desk: ① the handheld (video source)　② MuMuLink on a PC (optional — mainly used to switch wireless debugging on with one click)　③ a second screen running this app</sub></p>

<table>
  <tr>
    <td align="center"><img src="docs/img/real-screen.jpg" width="400" alt="Close-up of the second screen"></td>
    <td width="46%" valign="middle"><sub><b>Close-up of the second screen</b><br>No cable to the handheld and no PC relaying it — the app connects to the handheld over the LAN on its own, and the overlay in the top-right corner is the built-in HUD (frame rate / latency / bitrate). A TV, a portable screen, an old phone or a spare handheld all work as this second display.</sub></td>
  </tr>
</table>

---

## What is this

Install the APK on a spare Android TV (or an HDMI stick, a portable screen, an old phone) and it becomes a second display for your handheld. Enable wireless debugging on the handheld once, and from then on **no PC is needed** — the TV side finds the handheld, connects and plays by itself.

> Video capture on the handheld uses [scrcpy](https://github.com/Genymobile/scrcpy)'s server component (bundled in this repo as `MuMuReceiver/assets/scrcpy-server`, Apache-2.0). The TV side is view-only.

---

## Download & requirements

Download `MuMuLink-Receiver.apk` from [Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest), copy it to the TV and install it (allow "install unknown apps").

- Android 7.0+ (API 24).
- Upscaling and optical-flow interpolation require OpenGL ES 3.0+; older boxes fall back to frame blending automatically.
- View-only by design — the TV cannot send input back to the handheld.

---

## How to use

1. **Enable wireless debugging on the handheld once** — either with the PC app ([MuMuLink](https://github.com/sd5212146/MuMu_Link) → Connect → Connect Android TV → "Enable wireless debugging over USB"), or directly in the handheld's *Settings → Developer options → Wireless debugging / Wireless ADB*.
2. **Put both devices on the same Wi-Fi** (5 GHz on the handheld is steadier; turn off guest network / AP isolation on the router).
3. Open MuMuLink Receiver on the TV, wait for the handheld to appear in the list (auto-refresh every 4 s), tap it to select, then tap **Connect**.
4. On the **first connection**, tap **Allow** on the handheld's "Allow USB debugging?" dialog and tick "always allow" so it won't ask again.
5. While playing: **tap the screen / press OK** on the remote toggles the performance overlay (HUD); **press Back** opens quick settings (stretch mode, interpolation, upscaling, HUD).
6. Forgot how to connect or what a picture option does? The app ships its own guide: **Settings → About → How to use** (Chinese and English, bundled inside the APK, works offline).

---

## Features

| Area | Details |
|---|---|
| Video | H.264 / H.265 hardware decoding (MediaCodec), 960×640 up to 1080p, bitrate adjustable 2–30 Mbps |
| Audio | 48 kHz stereo passthrough (AudioTrack), adjustable volume |
| Upscaling | FSR 1.0 (EASU edge-adaptive upscale + RCAS sharpening), kicks in when the picture is smaller than the screen |
| Frame interpolation | Three modes: off / **frame blending** (default — zero extra latency, softest look) / **optical flow** (three-level luma pyramid + bidirectional motion estimation + occlusion-confidence fallback; standard or fine quality) |
| Minimum displayed frame rate | 30 / 60 / 90 / 120 (default 60) — interpolates up to it when the handheld drops below |
| Sharpness | Luma-channel unsharp mask (used when the picture is not upscaled) |
| Fit | Keep aspect / stretch to fill / 1:1 pixels |
| HUD | Output frame rate · latency · bitrate · decode · present · peak · audio buffer · dropped frames · interpolation state, any corner |
| Language | 中文 / English / follow system (Settings → About → Language) — built into the app, not tied to the system locale |
| Built-in guide | Settings → About → How to use: first connection, what every picture option does, troubleshooting — in Chinese and English, bundled in the APK so it works offline |
| Reconnect | Automatic reconnection; remembers the last device so you can connect right after boot |

---

## Build it yourself

No Gradle — just the Android SDK (build-tools 36 + platform android-36) and a JDK (17+ works; the scripts point at `C:\JDK21`):

```powershell
# 1) regenerate launcher icon / banner / logo from icon-256.png (optional, assets are committed)
powershell -ExecutionPolicy Bypass -File .\make_assets.ps1

# 2) compile + sign the APK (produces MuMuLink-Receiver.apk next to the script)
powershell -ExecutionPolicy Bypass -File .\build_apk.ps1
```

- The version lives in `version.txt` at the repo root; `build_apk.ps1` reads it first (and only falls back to the PC project's csproj if the main repo sits next to it).
- **No signing key is published in this repository**: the script generates a self-signed keystore on the first run (`mumulink.keystore`, git-ignored). A self-signed build cannot upgrade-install over the official APK — uninstall first. Keep your own key if you want to publish updates.

Source layout:

```
MuMuReceiver/
  AndroidManifest.xml
  assets/scrcpy-server          handheld-side capture service (scrcpy 5.2, Apache-2.0)
  assets/help-zh.txt  help-en.txt  text of the in-app guide, Chinese and English
  res/                          icons, banner
  src/com/mumulink/receiver/
    MainActivity.java           setup guide / device list / 4-field address / player layer
    Player.java                 own ADB host + decoding + audio
    AdbHost.java  AdbKeys.java   pure-Java ADB host (handshake, push, start stream)
    LanScan.java                 LAN :5555 scanner
    GlVideoView.java             GLES pipeline: colour → interpolation → FSR → screen
    GlFrameGen.java              optical-flow frame generation (GLES 3.0 fragment shaders + RGBA16F FBO)
    Lang.java                    bilingual string table
    HelpPage.java                in-app guide (lays out the assets text itself, no WebView)
    HudView.java  SettingsPage.java  QuickPanel.java  SettingsStore.java
    UiKit.java  GuideArtView.java  StepRailView.java  RowListView.java
```

---

## Notes

- The TV side is **view-only**: it does not drive the handheld (use the PC app for keyboard / mouse / gamepad input).
- Optical-flow interpolation costs about one extra frame of latency — turn it off, or stay on frame blending, for competitive games.
- Wireless debugging switches off when the handheld reboots and has to be enabled again (one click in the PC app, or manually in developer options).
- Interpolation only produces in-between frames: on a 60 Hz screen the ceiling stays 60 fps. For a smoother picture, lock the handheld game to 45 or 60 fps first.

---

## License & third-party

The source of this project follows the [MuMuLink](https://github.com/sd5212146/MuMu_Link) main repository (all rights reserved while no license is declared). The bundled `scrcpy-server` belongs to [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) under Apache License 2.0; the FSR 1.0 EASU/RCAS shaders come from [AMD FidelityFX](https://github.com/GPUOpen-Effects/FidelityFX-FSR1) under MIT. See [THIRD-PARTY.md](THIRD-PARTY.md).

---

<p align="center">Author: Hua Miller · MuMu SD</p>
