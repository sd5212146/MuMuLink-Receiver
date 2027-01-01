package com.mumulink.receiver;

import java.util.HashMap;
import java.util.Locale;

/**
 * 双语支持（和 PC 端 App/Lang.cs 同一套思路）：代码里继续写中文，界面上通过
 * {@link #tr(String)} 查一张「中文 → English」表；表里没有的键原样显示中文，
 * 所以漏翻不会崩、只会露出中文。日志始终中文（方便排查，和 PC 端一致）。
 *
 * 用法：
 * <ul>
 *   <li>固定文字：{@code Lang.tr("连接")}</li>
 *   <li>带参数：{@code Lang.f("找到 {0} 台可连的掌机", n)}（先按整句查表，再填参数）</li>
 *   <li>入口：设置页 → 关于 → 语言（中文 / English），存 {@code cfg_lang}，切换后重建界面</li>
 * </ul>
 * 翻译挂在 UiKit / 各页面文字工厂里，绝大多数标签会自动过一遍表，不用逐处改。
 */
final class Lang {

    static final int ZH = 0;
    static final int EN = 1;
    /** 跟随系统：系统语言是中文就中文，否则英文。 */
    static final int AUTO = 2;

    private static int mode = AUTO;
    private static boolean en;

    private Lang() { }

    /** 启动 / 改设置时调用。mode：0 中文、1 English、2 跟随系统。 */
    static void apply(int m, Locale sys) {
        mode = m;
        if (m == AUTO) {
            String tag = sys == null ? "zh" : sys.getLanguage().toLowerCase(Locale.US);
            en = tag.startsWith("zh");
        } else {
            en = (m == EN);
        }
    }

    static int mode() {
        return mode;
    }

    static boolean isEn() {
        return en;
    }

    /** 中文原句 → 英文（当前是英文界面且表里有）。 */
    static String tr(String zh) {
        if (!en || zh == null) return zh;
        String hit = T.get(zh);
        return hit == null ? zh : hit;
    }

    /** 整句查表后再 String.format（占位符统一用 {0} {1}，不用 %s，免得中英两边格式串打架）。 */
    static String f(String zhPattern, Object... args) {
        String s = tr(zhPattern);
        if (args == null || args.length == 0) return s;
        for (int i = 0; i < args.length; i++) {
            s = s.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return s;
    }

    /** 数字/单位这类两边一样的直接透传，写代码时统一走 tr 更省心。 */
    static String num(String s) {
        return s;
    }

    // ============================ 词条表 ============================

    private static final HashMap<String, String> T = new HashMap<String, String>();

    private static void put(String zh, String enText) {
        T.put(zh, enText);
    }

    static {
        // ---------- 通用按钮 / 标题 ----------
        put("MuMuLink 接收端", "MuMuLink Receiver");
        put("设置", "Settings");
        put("连接", "Connect");
        put("刷新", "Refresh");
        put("取消", "Cancel");
        put("完成", "Done");
        put("恢复默认", "Reset");
        put("关闭", "Close");
        put("使用说明", "How to use");
        put("返回", "Back");
        put("打开", "Open");
        put("第一次用先看这里 · 离线可看", "Read this first - works offline");
        put("第一次怎么连、画面参数怎么选、连不上怎么办，全写在这一页里（说明文字打进安装包里，断网也能看）。",
                "How to connect for the first time, what each picture option does and what to do when nothing shows up - "
                        + "all on one page, bundled inside the APK so it works offline.");
        put("MuMuLink 接收端 {0} · 本说明随安装包一起打进 App，断网也能看",
                "MuMuLink Receiver {0} - this guide ships inside the APK, so it works offline");
        put("◀ 上一步", "◀ Back");
        put("下一步 ▶", "Next ▶");
        put("自动翻页中", "Auto paging");
        put("手动翻页", "Manual paging");
        put("掌机", "handheld");

        // ---------- 引导页 ----------
        put("把掌机的画面和声音，无线投到这台电视 / 大屏",
                "Mirror your handheld's picture and sound to this TV / big screen, wirelessly");
        put("电脑端", "On the PC");
        put("掌机端", "On the handheld");
        put("本机", "This device");
        put("先用电脑帮掌机开一次无线调试",
                "First use a PC to enable wireless debugging once");
        put("拿一根能传数据的数据线，把掌机插到电脑上。电脑打开 MuMuLink → 连接 → 连接安卓 TV，在弹窗下面点「用数据线开通无线调试」，"
                        + "成功后拔掉数据线：掌机会一直开着无线调试，直到掌机重启。",
                "Connect the handheld to your PC with a data cable. Open MuMuLink on the PC, then Connect → Connect Android TV, "
                        + "and tap \"Enable wireless debugging over USB\" at the bottom of the dialog. "
                        + "Then unplug the cable: wireless debugging stays on until the handheld reboots.");
        put("没有电脑？在掌机上打开 设置 → 开发者选项 → 无线调试 / 无线 ADB 开关（各品牌名字不一样）。",
                "No PC? On the handheld open Settings → Developer options → Wireless debugging / Wireless ADB "
                        + "(the name differs by brand).");
        put("两台设备连同一个 Wi-Fi", "Join both devices to the same Wi-Fi");
        put("掌机和这台设备要连同一个路由器（掌机连 5G Wi-Fi 更稳）。电脑开通完会显示掌机地址，一般是 192.168.0.x 这样。",
                "The handheld and this device must be on the same router (5 GHz Wi-Fi is more stable for the handheld). "
                        + "After the PC enables it, the handheld address is shown, usually something like 192.168.0.x.");
        put("路由器里别开「访客网络 / AP 隔离」，掌机也别开 VPN，否则两台设备互相找不到。",
                "Turn off Guest network / AP isolation on the router, and don't use a VPN on the handheld, "
                        + "otherwise the two devices cannot see each other.");
        put("在下面的列表里点一下掌机", "Tap the handheld in the list below");
        put("列表每 4 秒自动刷新，出现 192.168.0.x 就是掌机：点一下选中，再点右下角「连接」。一直没出现？"
                        + "把电脑上显示的掌机地址填到右下角的地址格里，再点「连接」。",
                "The list refreshes every 4 seconds; 192.168.0.x is the handheld: tap it, then tap Connect at the bottom right. "
                        + "Not showing up? Type the handheld address shown on the PC into the boxes at the bottom right and tap Connect.");
        put("掌机重启后无线调试会关掉，重新用电脑开通一次就行。",
                "Wireless debugging turns off after a reboot; just enable it again with the PC.");
        put("第一次连接要在掌机上点「允许」", "On the first connection, tap Allow on the handheld");
        put("掌机会弹出「允许 USB 调试吗？」：先勾上「一律允许使用这台计算机」，再点「允许」。以后自动记住，不用再点。",
                "The handheld shows \"Allow USB debugging?\": tick \"Always allow from this computer\", then tap Allow. "
                        + "It is remembered, so you won't be asked again.");
        put("没弹窗？看看掌机是不是锁屏了；或到 开发者选项 → 撤销 USB 调试授权 后重新连一次。",
                "No dialog? Check the handheld isn't locked, or use Developer options → Revoke USB debugging "
                        + "authorisations and connect again.");
        put("开始游玩", "Start playing");
        put("连上后掌机的画面和声音就出现在这台设备上。点一下屏幕或按遥控器 OK 键可以显示 / 隐藏性能角标；按返回键弹出快捷设置"
                        + "（拉伸方式、插帧、超分 FSR、HUD），里面的「断开投送」重新选设备，「更多设置」里能调清晰度和声音。",
                "Once connected, the handheld's picture and sound appear on this device. Tap the screen (or press OK on the "
                        + "remote) to show / hide the performance overlay; press Back for quick settings "
                        + "(stretch, frame interpolation, FSR, HUD). Disconnect picks another device, "
                        + "More settings has sharpness and audio.");
        put("画面卡：把「画面数据量」降到 6~10 Mbps，或最大分辨率改成 720。想更清晰：保持原始分辨率并打开超分（FSR）。",
                "Stuttering? Lower \"Bitrate\" to 6-10 Mbps, or set Max resolution to 720. "
                        + "For a sharper picture keep the original resolution and turn on FSR upscaling.");

        // ---------- 首页 / 设备列表 ----------
        put("发现的设备（自动刷新）", "Devices found (auto refresh)");
        put("正在自动搜索掌机…\n每 4 秒刷新一次，发现会自动出现在这里",
                "Searching for handhelds…\nRefreshes every 4 seconds; anything found appears here");
        put("正在自动搜索掌机…", "Searching for handhelds…");
        put("掌机地址", "Handheld address");
        put("本机 {0} · ", "This device {0} · ");
        put("自动搜索中 · {0} 刚刚刷新", "Auto search · just refreshed at {0}");
        put("{0}（掌机 · 点一下选中）", "{0} (handheld · tap to select)");
        put("找到 {0} 台可连的掌机：点一下选中，再点右下角「连接」",
                "Found {0} connectable handheld(s): tap to select, then tap Connect at the bottom right");
        put("先在列表里点一台设备选中，或填好地址，再点右下角「连接」",
                "Pick a device in the list, or fill in the address, then tap Connect at the bottom right");
        put("地址要 4 段都填好（每段 1～254，例如 192.168.0.105）",
                "Fill in all 4 address parts (each 1-254, e.g. 192.168.0.105)");
        put("正在连接掌机…", "Connecting to handheld…");
        put("已连接掌机，正在获取画面…", "Connected, waiting for video…");
        put("连接断开了，正在重连…\n按返回键可重新选择掌机",
                "Connection lost, reconnecting…\nPress Back to pick another device");
        put("正在搜索…", "Searching…");

        // ---------- 步骤条 ----------
        put("第 {0} / {1} 步", "Step {0} / {1}");
        put("第 {0} / {1} 步 · {2} 秒后翻页", "Step {0} / {1} · page turns in {2}s");
        put("第 {0} / {1} 步 · {2} 秒", "Step {0} / {1} · {2}s");

        // ---------- 引导插画里的文字 ----------
        put("用数据线把掌机连到电脑", "Connect the handheld to the PC with a USB cable");
        put("掌机已经开着无线调试", "Wireless debugging is already on");
        put("两台设备连同一个 Wi-Fi。", "Both devices on the same Wi-Fi.");
        put("在列表里点一下掌机", "Tap the handheld in the list");
        put("连上了，画面和声音都过来了", "Connected: picture and sound are here");
        put("电脑先连好掌机 / Switch", "PC connects the handheld / Switch first");
        put("在列表里点一下电脑", "Tap the PC in the list");
        put("允许 USB 调试吗？", "Allow USB debugging?");
        put("这台设备将可以完全控制你的掌机", "This device will be able to fully control your handheld");
        put("一律允许使用这台计算机", "Always allow from this computer");
        put("允许", "Allow");
        put("第一次连接在掌机上点「允许」", "On the first connection tap Allow on the handheld");

        // ---------- 快捷抽屉 ----------
        put("快捷设置", "Quick settings");
        put("返回键收起", "Back to close");
        put("方向键移动 · OK 切换 · 触摸直接点", "D-pad to move · OK to toggle · or just tap");
        put("拉伸方式", "Stretch");
        put("保持比例", "Keep ratio");
        put("铺满", "Fill");
        put("补帧与超分", "Interpolation & upscaling");
        put("插帧：关", "Interp: off");
        put("插帧：帧混合", "Interp: Blend");
        put("插帧：光流", "Interp: Optical flow");
        put("FSR 锐化", "FSR sharpen");
        put("性能角标（HUD）", "Performance overlay (HUD)");
        put("HUD：开", "HUD: on");
        put("HUD：关", "HUD: off");
        put("HUD 位置：左上", "HUD corner: top-left");
        put("HUD 位置：右上", "HUD corner: top-right");
        put("HUD 位置：左下", "HUD corner: bottom-left");
        put("HUD 位置：右下", "HUD corner: bottom-right");
        put("更多设置", "More settings");
        put("断开投送", "Disconnect");
        put("：开", ": on");
        put("：关", ": off");

        // ---------- HUD ----------
        put("帧率", "FPS");
        put("延迟", "Latency");
        put("码率", "Bitrate");
        put("源帧率", "Source");
        put("输出帧率", "Output");
        put("%d×%d  解码 %sms  上屏 %sms  峰值 %sms", "%d×%d  decode %sms  show %sms  peak %sms");
        put("音缓冲 %dms  丢包 %d", "audio buf %dms  dropped %d");
        put("补帧 光流 {0}ms+{1}ms", "Flow {0}ms+{1}ms");
        put("补帧 帧混合（本机不支持光流）", "Interp: Blend (no optical flow here)");
        put("补帧 光流", "Interp: Optical flow");
        put("补帧 光流 待机（画面已够快或刚起步）", "Interp: Flow idle (source already fast)");
        put("源 %d  %d×%d  解码 %sms  上屏 %sms  峰值 %sms",
                "src %d  %d×%d  decode %sms  show %sms  peak %sms");
        put("所有设置都会回到默认值（画面编码 H.264、码率 8 Mbps、超分关闭、补帧为帧混合 60 帧、清晰度 35）。",
                "Everything goes back to defaults (H.264, 8 Mbps, upscaling off, blend interpolation to 60 fps, sharpen 35).");
        put("补帧 帧混合", "Interp: Blend");
        put("补帧 关", "Interp: off");
        put("超分 FSR", "FSR on");
        put("超分 关", "FSR off");
        put(" · 超分 FSR", " · FSR on");
        put(" · 超分 关", " · FSR off");
        put(" · 清晰度 {0}", " · Sharpen {0}");
        put(" · 输出 {0}fps", " · out {0}fps");
        put(" · 目标 {0}", " · target {0}");
        put("最低显示帧数", "Minimum displayed fps");
        put("不管掌机发多少帧，这台电视上至少显示到这个数：不够就自动补。玩游戏建议 60；选太高会多耗显卡、更容易热。源画面已经比这个数快时不会补（也不额外增加延迟）。",
                "Whatever the handheld sends, this TV shows at least this many distinct images per second — short ones are filled in. "
                        + "60 is good for games; higher costs more GPU and heat. When the source is already faster, nothing is added "
                        + "(and no extra latency).");
        put("不限制（铺满屏幕刷新率）", "No cap (fill the screen refresh rate)");
        put("30 帧", "30 fps");
        put("60 帧（推荐）", "60 fps (recommended)");
        put("90 帧", "90 fps");
        put("120 帧", "120 fps");
        put(" · 超分", " · FSR");
        put(" · 光流", " · Flow");
        put(" · 补帧", " · Interp");

        // ---------- 设置页 ----------
        put("  改完自动保存 · 画面项下次连接生效", "  Saved automatically · picture options apply on next connect");
        put("恢复默认设置", "Reset to defaults");
        put("所有设置都会回到默认值（画面编码 H.264、码率 8 Mbps、超分与补帧关闭、清晰度 35）。",
                "Everything goes back to defaults (H.264, 8 Mbps, upscaling and interpolation off, sharpen 35).");
        put("画面（改这些要重新连接才生效）", "Picture (reconnect to apply)");
        put("编码方式", "Codec");
        put("H.264（默认，兼容老设备）", "H.264 (default, best compatibility)");
        put("H.265（更清晰省带宽）", "H.265 (sharper, less bandwidth)");
        put("掌机把画面压成什么格式。H.264 兼容性最好（默认）；H.265 同画质更省带宽，但对两台设备的解码芯片要求更高。",
                "How the handheld encodes video. H.264 has the best compatibility; H.265 saves bandwidth at the same "
                        + "quality but needs better decoders on both devices.");
        put("画面数据量（Mbps）", "Bitrate (Mbps)");
        put("数值越大越清晰，也越占 Wi-Fi 带宽。日常 6–20 就够；调太高反而会卡。",
                "Higher is sharper but uses more Wi-Fi bandwidth. 6-20 is enough usually; too high causes stutter.");
        put("每秒帧数（fps）", "Frame rate (fps)");
        put("30 fps（省电、更稳）", "30 fps (battery friendly, steadier)");
        put("60 fps（默认，最流畅）", "60 fps (default, smoothest)");
        put("60 最流畅（推荐）。Wi-Fi 不稳或画面卡时降到 30 会稳很多。",
                "60 is the smoothest (recommended). Drop to 30 when Wi-Fi is weak or the picture stutters.");
        put("最大分辨率", "Max resolution");
        put("不限制（掌机原始分辨率）", "No limit (handheld native)");
        put("720（更流畅）", "720 (smoother)");
        put("不限制 = 用掌机原始分辨率。选 720 能明显更流畅、更省带宽，但画面上的小字会变小。",
                "No limit = the handheld's own resolution. 720 is clearly smoother and lighter, but small text gets smaller.");
        put("声音", "Sound");
        put("打开声音", "Enable audio");
        put("关掉后只有画面、没有声音，画面不受影响。", "Off means picture only, no sound; the video is unaffected.");
        put("音量（0–100）", "Volume (0-100)");
        put("这台设备这边的音量。别忘了掌机自身也有音量，两边都要调够。",
                "Volume on this device. The handheld has its own volume too; turn both up.");
        put("超分辨率（FSR 放大）", "Upscaling (FSR)");
        put("开启超分辨率（FSR）", "Enable FSR upscaling");
        put("把低分辨率画面按边缘智能放大到屏幕大小，比普通拉伸更清楚、边缘更利（画面比屏幕小时才生效）。",
                "Scales a smaller picture up to the screen using edge-aware upsampling — sharper than plain stretching "
                        + "(only active when the picture is smaller than the screen).");
        put("超分锐化", "FSR sharpness");
        put("只在上面的超分开启且画面被放大时生效。默认 20 比较自然；觉得边缘不够利就往上加，太高会有白边/颗粒。",
                "Only applies when FSR is on and the picture is enlarged. 20 looks natural; higher adds halos / grain.");
        put("补帧（让低帧率画面变顺）", "Frame interpolation (smooth low-fps picture)");
        put("补帧方式", "Interpolation mode");
        put("关（原样显示）", "Off (show as-is)");
        put("帧混合（默认：最柔和、不增加延迟，快动作会有重影）",
                "Blend (default: softest, no extra latency, ghosting on fast motion)");
        put("光流补帧（按运动轨迹补中间帧，边缘更实，但动画类内容偶尔会破面）",
                "Optical flow (builds in-between frames from motion; crisper edges, but may tear on animated content)");
        put("只在掌机输出的画面低于 50 帧时生效。选「光流补帧」时，这台设备会自己算出物体怎么动、再补出中间那一帧，比简单的半透叠帧清楚很多；代价是画面会比原来晚一帧左右出现。设备太老不支持时会自动退回帧混合。",
                "Only active when the handheld sends below 50 fps. Optical flow works out how things move and builds the "
                        + "in-between frame, much cleaner than simple blending, at the cost of about one frame of delay. "
                        + "Old devices that cannot run it fall back to Blend automatically.");
        put("光流精度", "Flow quality");
        put("标准（省电，马赛克格子粗一点）", "Standard (lighter, coarser motion cells)");
        put("精细（默认：更准、拖影和破面少，但更耗性能）",
                "Fine (default: more accurate, less smearing and tearing, heavier)");
        put("选精细后运动估得更细、拖影和破面都更少，但更吃显卡、更容易发热。掌机发烫或卡就换回标准。只影响「光流补帧」。",
                "Fine estimates motion on a denser grid - less smearing and less tearing, but more GPU and heat. "
                        + "Switch back to Standard if the handheld gets hot or stutters. Only affects optical flow.");
        put("显示", "Display");
        put("画面怎么铺满", "Screen fit");
        put("保持比例（留黑边）", "Keep aspect (black bars)");
        put("铺满屏幕（会拉伸）", "Stretch to fill");
        put("1:1 像素（最清晰）", "1:1 pixels (sharpest)");
        put("怕画面变形就选「保持比例」；想让画面占满整块屏幕选「铺满」；「1:1 像素」最清晰但屏幕较小时四周会留黑边。",
                "Keep aspect avoids distortion; Fill covers the whole screen; 1:1 pixels is sharpest but may leave bars.");
        put("清晰度", "Sharpness");
        put("不放大画面时直接生效（开了超分则由超分锐化接管）。默认 35；调太高颗粒和白边会变多。",
                "Applies when the picture is not enlarged (FSR takes over when it is). Default 35; too high adds grain and halos.");
        put("亮度", "Brightness");
        put("对比度", "Contrast");
        put("色彩鲜艳度", "Saturation");
        put("纯个人喜好，不影响延迟。", "Personal taste; does not affect latency.");
        put("调到 0 会变成黑白画面。", "Set to 0 for a black-and-white picture.");
        put("播放时显示 HUD", "Show HUD while playing");
        put("屏幕上角的三栏性能面板（帧率 / 延迟 / 码率 + 明细 + 延迟曲线）。播放时按遥控器 OK 键或点一下屏幕也能随时隐藏/显示。",
                "The three-column performance panel in the corner (FPS / latency / bitrate + details + curve). "
                        + "During playback, press OK on the remote or tap the screen to hide / show it.");
        put("HUD 位置", "HUD corner");
        put("面板贴在屏幕的哪个角。", "Which screen corner the panel sticks to.");
        put("关于", "About");
        put("语言", "Language");
        put("跟随系统", "Follow system");
        put("中文", "中文");
        put("English", "English");
        put("界面用中文还是英文。改完界面会重新载入一次（正在投送的话需要重新点「连接」）。",
                "Chinese or English for the interface. The screen reloads after you change it "
                        + "(if you are mirroring, tap Connect again).");
        put("版本", "Version");
        put("MuMuLink 接收端 {0}（安卓 · 纯 Java 无第三方库）", "MuMuLink Receiver {0} (Android · pure Java, no third-party libs)");
        put("版本 {0} · 安卓接收端", "Version {0} · Android receiver");
        put("把掌机的画面和声音，实时投到这台电视 / 大屏上。",
                "Streams your handheld's picture and sound to this TV / big screen in real time.");
        put("怎么连", "How to connect");
        put("电视 / 大屏和掌机连同一个 Wi-Fi，掌机先开通一次无线调试（用电脑 MuMuLink 的「无线连接」开，或在掌机开发者选项里开），在列表里点一下掌机就能把画面和声音投过来。",
                "Put the TV and the handheld on the same Wi-Fi, enable wireless debugging on the handheld once "
                        + "(with the PC MuMuLink, or in its developer options), then tap the handheld in the list.");

        // ---------- 连接过程提示（Player / AdbHost） ----------
        put("正在连接掌机 {0}:{1} …", "Connecting to handheld {0}:{1} …");
        put("正在和掌机建立 ADB 连接…", "Setting up the ADB link with the handheld…");
        put("等待掌机授权：请在掌机上点「允许 USB 调试」\n勾选「一律允许使用这台计算机进行调试」以后就不用再点",
                "Waiting for authorisation: tap Allow USB debugging on the handheld.\n"
                        + "Tick Always allow from this computer so you won't be asked again.");
        put("正在把启动组件传到掌机（{0} KB）…", "Pushing the launcher component to the handheld ({0} KB)…");
        put("正在启动掌机端服务…", "Starting the handheld service…");
        put("正在连接画面通道…", "Opening the video channel…");
        put("找不到内置的 scrcpy-server 组件", "Bundled scrcpy-server component not found");
        put("掌机返回了不支持的视频编码 0x{0}", "Handheld reported an unsupported video codec 0x{0}");
        put("连接断开了，正在重新连接掌机…\n{0}", "Connection lost, reconnecting to the handheld…\n{0}");
        put("音频通道没连上，只投画面", "Audio channel unavailable, video only");
    }
}
