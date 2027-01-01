<div align="center">

# MuMuLink Receiver 接收端

**把安卓掌机的画面和声音，无线投到安卓电视 / 显示器 / 便携屏上**
**Mirror your Android handheld to an Android TV / monitor / portable screen, wirelessly**

纯 Java、无 AndroidX、无 Gradle、不装电脑也能跑 · APK 约 1.1 MB

[下载 APK / Download](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest) · [电脑端 MuMuLink](https://github.com/sd5212146/MuMu_Link)

</div>

---

## 这是什么 / What is this

一台闲置的安卓电视（或 HDMI 棒、便携屏、旧手机）装上下面的 APK，就能当掌机的第二块屏幕：掌机用数据线开一次无线调试，之后**不用电脑**，电视端自己发现掌机、直接连、直接看。

Install the APK below on a spare Android TV (or HDMI stick / portable screen / old phone) and it becomes a second display for your handheld. After the handheld has wireless debugging enabled once, **no PC is needed** — the TV side finds the handheld, connects and plays by itself.

> 掌机侧的画面采集用的是 [scrcpy](https://github.com/Genymobile/scrcpy) 的服务端（本仓库随包附带 `scrcpy-server`，Apache-2.0）。电视端只做显示和声音，不反向控制掌机。
> The handheld side uses scrcpy's server component (bundled here as `MuMuReceiver/assets/scrcpy-server`, Apache-2.0). The TV side is view-only.

---

## 下载 / Download

从 [Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest) 下载 `MuMuLink-Receiver.apk`，拷到电视上安装（需要允许"安装未知来源应用"）。

Get `MuMuLink-Receiver.apk` from [Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest), copy it to the TV and install (allow "install unknown apps").

要求 / Requirements: Android 7.0+（API 24）。超分和光流补帧需要 OpenGL ES 3.0 以上的设备，老盒子会自动退回普通模式。
Android 7.0+ (API 24). Upscaling and optical-flow interpolation need OpenGL ES 3.0+; older devices fall back automatically.

---

## 怎么用 / How to use

1. **掌机开一次无线调试**（两种方式任选）
   - 有电脑：电脑装 [MuMuLink](https://github.com/sd5212146/MuMu_Link)，菜单「连接 → 连接安卓 TV」，弹窗里点「用数据线开通无线调试」，成功后拔掉数据线；
   - 没电脑：掌机「设置 → 开发者选项 → 无线调试 / 无线 ADB」直接打开。
2. **两台设备连同一个 Wi-Fi**（掌机建议连 5 GHz；路由器别开"访客网络 / AP 隔离"）。
3. 打开电视端的 MuMuLink Receiver，等列表里出现掌机（每 4 秒自动刷新），点一下选中 → 点「连接」。
4. **第一次连接**要在掌机上点「允许 USB 调试」，勾上"一律允许"以后就不再问。
5. 播放中：**点屏幕 / 遥控器 OK** 显示或隐藏性能角标（HUD）；**按返回键**弹出快捷设置（拉伸方式、插帧、超分、HUD）。

1. **Enable wireless debugging on the handheld once** — either with the PC app (Connect → Connect Android TV → "Enable wireless debugging over USB"), or directly in the handheld's Developer options.
2. **Put both devices on the same Wi-Fi** (5 GHz on the handheld is steadier; disable guest network / AP isolation).
3. Open the receiver on the TV, wait for the handheld to appear (auto-refresh every 4 s), tap it, then tap **Connect**.
4. On the **first connection**, tap **Allow** on the handheld's "Allow USB debugging?" dialog and tick "always allow".
5. While playing: **tap the screen / press OK** toggles the performance overlay, **Back** opens quick settings (stretch, interpolation, FSR, HUD).

---

## 功能 / Features

| 项目 | 说明 |
|---|---|
| 画面 | H.264 / H.265 硬解（MediaCodec），960×640 到 1080p，码率 2–30 Mbps 可调 |
| 声音 | 48 kHz 立体声直通（AudioTrack），可调音量 |
| 超分辨率 | FSR 1.0（EASU 边缘自适应放大 + RCAS 锐化），画面比屏幕小时生效 |
| 插帧 | 三档：关 / **帧混合**（默认，零延迟、最柔和）/ **光流补帧**（三级亮度金字塔 + 双向运动估计 + 遮挡置信度回退，精度可选标准/精细） |
| 最低显示帧数 | 30 / 60 / 90 / 120：掌机帧数不够时自动补到这个档位 |
| 清晰度 | 亮度通道 unsharp（不放大画面时生效） |
| 显示方式 | 保持比例 / 铺满 / 1:1 像素 |
| HUD | 帧率（输出）· 延迟 · 码率 · 解码 · 上屏 · 峰值 · 音频缓冲 · 丢包 · 补帧状态，四角可放 |
| 语言 | 中文 / English / 跟随系统（设置 → 关于 → 语言） |
| 断线 | 自动重连；记住上次设备，开机可直接连 |

---

## 自己编译 / Build it yourself

不需要 Gradle，只要 Android SDK（build-tools 36 + platform android-36）和一个 JDK（17+ 均可，脚本里写的是 `C:\JDK21`）：

```powershell
# 1) generate launcher icon / banner from icon-256.png (optional, assets are committed)
powershell -ExecutionPolicy Bypass -File .\make_assets.ps1

# 2) build + sign the APK (creates MuMuLink-Receiver.apk next to the script)
powershell -ExecutionPolicy Bypass -File .\build_apk.ps1
```

- 版本号在 `version.txt`（和电脑端 MuMuLink 保持一致）。
- **签名密钥没有随仓库提供**：脚本第一次运行会用 `keytool` 现场生成一个自签 keystore（`mumulink.keystore`，已加入 `.gitignore`）。用自签包升级官方 Release 的 APK 会签名不符，需要先卸载再安装；想自己发布就换成长期保管的密钥。
- No signing key is published in this repository: the script generates a self-signed keystore on first run. A self-signed build cannot upgrade-install over the official APK (uninstall first).

源码结构 / Layout:

```
MuMuReceiver/
  AndroidManifest.xml
  assets/scrcpy-server          掌机侧采集服务（scrcpy 5.2, Apache-2.0）
  res/                          图标、横幅
  src/com/mumulink/receiver/
    MainActivity.java           引导页 / 设备列表 / 4 段地址 / 播放层
    Player.java                 自研 ADB 主机 + 解码 + 音频
    AdbHost.java  AdbKeys.java   纯 Java ADB 主机（握手、推包、开流）
    LanScan.java                 局域网 :5555 扫描
    GlVideoView.java             GLES 渲染：调色 → 补帧 → FSR → 上屏
    GlFrameGen.java              光流补帧（GLES 3.0 片元着色器 + RGBA16F FBO）
    HudView.java  SettingsPage.java  QuickPanel.java  SettingsStore.java
    UiKit.java  GuideArtView.java  StepRailView.java  RowListView.java  Lang.java
```

---

## 说明 / Notes

- 电视端是**纯观看**：不反向操作掌机（要键鼠/手柄控制掌机请用电脑端 MuMuLink）。
- 光流补帧会引入约 1 帧延迟；竞技类游戏建议关掉插帧或只用帧混合。
- 掌机重启后无线调试会关闭，需要重新开一次（电脑端一键，或掌机开发者选项里手动）。
- View-only by design; use the PC app for keyboard/mouse/controller input to the handheld.
- Optical-flow interpolation adds about one frame of latency — turn it off for competitive games.
- Wireless debugging is disabled after a handheld reboot and must be enabled again.

## 许可 / License

本项目源码与 [MuMuLink](https://github.com/sd5212146/MuMu_Link) 主仓库保持一致（未声明许可证时保留所有权利）。随包附带的 `scrcpy-server` 属于 [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)，Apache License 2.0；FSR 1.0 的 EASU/RCAS 着色器来自 [AMD FidelityFX](https://github.com/GPUOpen-Effects/FidelityFX-FSR1)，MIT。

---

<p align="center">作者 Author: Hua Miller · MuMu SD</p>
