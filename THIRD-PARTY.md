# 第三方组件 / Third-party components

本仓库包含或使用了以下第三方内容。仓库内**不包含**它们的源码副本（`scrcpy-server` 除外，见下）。

| 组件 | 用途 | 上游 | 许可 |
|---|---|---|---|
| `scrcpy-server`（在掌机上运行，负责采集与编码） | 画面/声音采集 | [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) 5.2 | Apache License 2.0 |
| FSR 1.0 EASU / RCAS 着色器（`GlVideoView` 内的超分实现） | 超分辨率与锐化 | [AMD FidelityFX-FSR1](https://github.com/GPUOpen-Effects/FidelityFX-FSR1) | MIT |
| 光流补帧算法思路（三级金字塔 + 双向运动估计 + 遮挡置信度） | 插帧 | 参考 AMD FidelityFX Frame Interpolation、FFmpeg `minterpolate` 的 MCI 思路，以及 MuMuLink 电脑端 `BuiltInFrameGen` 的自研实现 | 自研实现，仅借鉴公开算法思路 |

`scrcpy-server` 二进制随包分发（放在 `MuMuReceiver/assets/`，运行时推送到掌机），完整许可文本见上游仓库：<https://github.com/Genymobile/scrcpy/blob/master/LICENSE>。

The bundled `scrcpy-server` binary is redistributed under Apache-2.0; see the upstream LICENSE link above. The FSR 1.0 shaders are AMD's MIT-licensed reference implementation, ported from HLSL to GLSL by this project.
