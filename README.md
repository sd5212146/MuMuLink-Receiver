<div align="center">

<img src="icon-256.png" width="128" alt="MuMuLink Receiver logo"/>

# MuMuLink Receiver 接收端

**把安卓掌机的画面和声音，无线投到安卓电视 / 显示器 / 便携屏上**——电视端不用装电脑。

<sub>简体中文 | [English](README.en.md)</sub>

</div>

> **直接下载**：[Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest) 里的 `MuMuLink-Receiver.apk`（约 1.1 MB），拷到电视上安装即可。
>
> **电脑端 MuMuLink**：想把掌机投到电脑、并用电脑的鼠标键盘手柄反向操作掌机，去 [MuMu_Link](https://github.com/sd5212146/MuMu_Link)（本项目就是它的电视端兄弟项目，纯 Java、无 AndroidX、无 Gradle）。

---

## 先看一眼

<img src="docs/img/real-setup.jpg" width="880" alt="实拍：掌机 + 电脑 + 第二块屏">

<p align="center"><sub>▲ 实拍场景：① 掌机（画面来源）　② 电脑上的 MuMuLink（可选，主要用来一键开通无线调试）　③ 装了本 App 的第二块屏</sub></p>

<table>
  <tr>
    <td align="center"><img src="docs/img/real-screen.jpg" width="400" alt="第二块屏特写"></td>
    <td width="46%" valign="middle"><sub><b>第二块屏特写</b><br>这块屏没有接掌机的数据线，也不经过电脑中转——App 自己在局域网里连上掌机取流，画面右上角是自带的性能角标（帧率 / 延迟 / 码率）。家里的电视、便携屏、旧手机、备用掌机都能当这块屏。</sub></td>
  </tr>
</table>

---

## 这是什么

一台闲置的安卓电视（或 HDMI 棒、便携屏、旧手机）装上下面的 APK，就能当掌机的第二块屏幕：掌机用数据线开一次无线调试，之后**不用电脑**，电视端自己发现掌机、直接连、直接看。

> 掌机侧的画面采集用的是 [scrcpy](https://github.com/Genymobile/scrcpy) 的服务端（本仓库随包附带 `scrcpy-server`，Apache-2.0）。电视端只做显示和声音，不反向控制掌机。

---

## 下载与要求

从 [Releases](https://github.com/sd5212146/MuMuLink-Receiver/releases/latest) 下载 `MuMuLink-Receiver.apk`，拷到电视上安装（需要允许「安装未知来源应用」）。

- 系统要求：Android 7.0+（API 24）。
- 超分辨率与光流补帧需要 OpenGL ES 3.0 以上的设备，老盒子会自动退回帧混合。
- 纯观看端，不支持用电视反向操作掌机。

---

## 怎么用

1. **掌机开一次无线调试**（两种方式任选）
   - 有电脑：电脑装 [MuMuLink](https://github.com/sd5212146/MuMu_Link)，菜单「连接 → 连接安卓 TV」，弹窗里点「用数据线开通无线调试」，成功后拔掉数据线；
   - 没电脑：掌机「设置 → 开发者选项 → 无线调试 / 无线 ADB」直接打开。
2. **两台设备连同一个 Wi-Fi**（掌机建议连 5 GHz；路由器别开「访客网络 / AP 隔离」）。
3. 打开电视端的 MuMuLink Receiver，等列表里出现掌机（每 4 秒自动刷新），点一下选中 → 点「连接」。
4. **第一次连接**要在掌机上点「允许 USB 调试」，勾上「一律允许」以后就不再问。
5. 播放中：**点屏幕 / 遥控器 OK** 显示或隐藏性能角标（HUD）；**按返回键**弹出快捷设置（拉伸方式、插帧、超分、HUD）。
6. 忘了怎么连、参数怎么选？App 里自带说明：**设置 → 关于 → 使用说明**（中英两份，随安装包打进 App，断网也能看）。

---

## 功能

| 项目 | 说明 |
|---|---|
| 画面 | H.264 / H.265 硬解（MediaCodec），960×640 到 1080p，码率 2–30 Mbps 可调 |
| 声音 | 48 kHz 立体声直通（AudioTrack），可调音量 |
| 超分辨率 | FSR 1.0（EASU 边缘自适应放大 + RCAS 锐化），画面比屏幕小时生效 |
| 插帧 | 三档：关 / **帧混合**（默认，零延迟、最柔和）/ **光流补帧**（三级亮度金字塔 + 双向运动估计 + 遮挡置信度回退，精度可选标准/精细） |
| 最低显示帧数 | 30 / 60 / 90 / 120（默认 60）：掌机帧数不够时自动补到这个档位 |
| 清晰度 | 亮度通道 unsharp（未放大画面时生效） |
| 显示方式 | 保持比例 / 铺满 / 1:1 像素 |
| HUD | 帧率（输出）· 延迟 · 码率 · 解码 · 上屏 · 峰值 · 音频缓冲 · 丢包 · 补帧状态，四角可放 |
| 语言 | 中文 / English / 跟随系统（设置 → 关于 → 语言） |
| 内置说明 | App 内「设置 → 关于 → 使用说明」：第一次怎么连、画面参数怎么选、连不上怎么办，中英两份打进安装包，离线可看 |
| 断线 | 自动重连；记住上次设备，开机可直接连 |

界面是应用内中英双语（不是靠系统语言），所以任何一台电视都能切中英文。

---

## 自己编译

不需要 Gradle，只要 Android SDK（build-tools 36 + platform android-36）和一个 JDK（17+ 均可，脚本里写的是 `C:\JDK21`）：

```powershell
# 1) 从 icon-256.png 生成图标 / 横幅 / LOGO（仓库里已经带产物，可跳过）
powershell -ExecutionPolicy Bypass -File .\make_assets.ps1

# 2) 编译并签名 APK（在脚本同目录生成 MuMuLink-Receiver.apk）
powershell -ExecutionPolicy Bypass -File .\build_apk.ps1
```

- 版本号写在仓库根的 `version.txt`，`build_apk.ps1` 优先读它（本机旁没有主仓时会回退去读电脑端 csproj）。
- **签名密钥没有随仓库提供**：脚本第一次运行会用 `keytool` 现场生成一个自签 keystore（`mumulink.keystore`，已加入 `.gitignore`）。用自签包升级官方 Release 的 APK 会签名不符，需要先卸载再安装；想自己持续发布就换成长期保管的密钥。

源码结构：

```
MuMuReceiver/
  AndroidManifest.xml
  assets/scrcpy-server          掌机侧采集服务（scrcpy 5.2，Apache-2.0）
  assets/help-zh.txt  help-en.txt  App 内使用说明的中英正文
  res/                          图标、横幅
  src/com/mumulink/receiver/
    MainActivity.java           引导页 / 设备列表 / 4 段地址 / 播放层
    Player.java                 自研 ADB 主机 + 解码 + 音频
    AdbHost.java  AdbKeys.java   纯 Java ADB 主机（握手、推包、开流）
    LanScan.java                 局域网 :5555 扫描
    GlVideoView.java             GLES 渲染：调色 → 补帧 → FSR → 上屏
    GlFrameGen.java              光流补帧（GLES 3.0 片元着色器 + RGBA16F FBO）
    Lang.java                    中英双语词条表
    HelpPage.java                使用说明页（读 assets 里的 txt 自己排版，不引 WebView）
    HudView.java  SettingsPage.java  QuickPanel.java  SettingsStore.java
    UiKit.java  GuideArtView.java  StepRailView.java  RowListView.java
```

---

## 说明

- 电视端是**纯观看**：不反向操作掌机（要键鼠/手柄控制掌机请用电脑端 MuMuLink）。
- 光流补帧会引入约 1 帧延迟；竞技类游戏建议关掉插帧或只用帧混合。
- 掌机重启后无线调试会关闭，需要重新开一次（电脑端一键，或掌机开发者选项里手动）。
- 补帧「补出来的是中间帧」，屏只有 60Hz 时最高也就 60 帧；想更顺的做法是先把掌机游戏帧率锁到 45 或 60 再开补帧。

---

## 许可与第三方

本项目源码与 [MuMuLink](https://github.com/sd5212146/MuMu_Link) 主仓库保持一致（未声明许可证时保留所有权利）。随包附带的 `scrcpy-server` 属于 [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)，Apache License 2.0；FSR 1.0 的 EASU/RCAS 着色器来自 [AMD FidelityFX](https://github.com/GPUOpen-Effects/FidelityFX-FSR1)，MIT。明细见 [THIRD-PARTY.md](THIRD-PARTY.md)。

---

<p align="center">作者：Hua Miller · MuMu SD</p>
