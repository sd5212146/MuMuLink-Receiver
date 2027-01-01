package com.mumulink.receiver;

import android.content.Context;
import android.content.SharedPreferences;

/** 设置项存储（与 MainActivity 共用的 SharedPreferences 文件 mumucast）。 */
final class SettingsStore {

    static final String PREFS = "mumucast";

    // 画面（改这些要重新连接才生效）
    int bitrateMbps = 8;     // 2..30 → video_bit_rate
    int maxFps = 60;         // 30 / 45 / 60
    int maxSize = 0;         // 0=原始；720 / 1080 / 1280 / 1600
    boolean h265 = false;    // false=H.264 true=H.265
    // 声音
    boolean audio = true;
    int volume = 100;        // 0..100
    // 超分辨率（FSR 1.0 EASU + RCAS）
    boolean fsr = false;
    int fsrSharp = 20;       // 0..100
    // 补帧：0 关 / 1 帧混合（默认：零延迟、动画类内容更柔和）/ 2 光流（需 ES 3.0）
    int interpMode = 1;
    int flowQuality = 1;     // 0 标准（1/4 分辨率算流，省显卡）/ 1 精细（1/2，默认，破面明显更少）
    int targetFps = 60;      // 目标（最低）显示帧率：源不够就补到这一档；0 = 铺满屏幕刷新率
    // 显示
    int scaleMode = 0;       // 0 保持比例 / 1 铺满 / 2 1:1
    int sharp = 35;          // 0..100 清晰度（没走超分时生效）
    int bright = 0;          // -50..50
    int contrast = 100;      // 50..150
    int sat = 100;           // 0..200
    // HUD
    boolean hud = true;
    int hudCorner = 0;       // 0 左上 / 1 右上 / 2 左下 / 3 右下
    // 界面语言（0 中文 / 1 English / 2 跟随系统）；默认中文，免得老用户升级后界面突然变英文
    int lang = 0;

    private final SharedPreferences prefs;

    SettingsStore(Context c) {
        prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load();
    }

    SharedPreferences prefs() {
        return prefs;
    }

    void load() {
        bitrateMbps = clamp(prefs.getInt("cfg_bitrate", 8), 2, 30);
        maxFps = clamp(prefs.getInt("cfg_fps", 60), 30, 60);
        maxSize = clamp(prefs.getInt("cfg_maxsize", 0), 0, 2160);
        h265 = prefs.getBoolean("cfg_h265", false);
        audio = prefs.getBoolean("cfg_audio", true);
        volume = clamp(prefs.getInt("cfg_volume", 100), 0, 100);
        fsr = prefs.getBoolean("cfg_fsr", false);
        fsrSharp = clamp(prefs.getInt("cfg_fsrsharp", 20), 0, 100);
        int im = prefs.getInt("cfg_interpmode", -1);
        interpMode = im >= 0 ? clamp(im, 0, 2) : 1;      // 旧版只有“开/关”，开了就是帧混合
        flowQuality = clamp(prefs.getInt("cfg_flowq", 1), 0, 1);
        targetFps = clamp(prefs.getInt("cfg_targetfps", 60), 0, 240);
        sharp = clamp(prefs.getInt("cfg_sharp", 35), 0, 100);
        scaleMode = clamp(prefs.getInt("cfg_scale", 0), 0, 2);
        bright = clamp(prefs.getInt("cfg_bright", 0), -50, 50);
        contrast = clamp(prefs.getInt("cfg_contrast", 100), 50, 150);
        sat = clamp(prefs.getInt("cfg_sat", 100), 0, 200);
        hud = prefs.getBoolean("cfg_hud", true);
        hudCorner = clamp(prefs.getInt("cfg_hudcorner", 0), 0, 3);
        lang = clamp(prefs.getInt("cfg_lang", 0), 0, 2);
        Lang.apply(lang, java.util.Locale.getDefault());
    }

    void save() {
        prefs.edit()
                .putInt("cfg_bitrate", bitrateMbps)
                .putInt("cfg_fps", maxFps)
                .putInt("cfg_maxsize", maxSize)
                .putBoolean("cfg_h265", h265)
                .putBoolean("cfg_audio", audio)
                .putInt("cfg_volume", volume)
                .putBoolean("cfg_fsr", fsr)
                .putInt("cfg_fsrsharp", fsrSharp)
                .putInt("cfg_interpmode", interpMode)
                .putInt("cfg_flowq", flowQuality)
                .putInt("cfg_targetfps", targetFps)
                .putInt("cfg_sharp", sharp)
                .putBoolean("cfg_interp", interpMode != 0)
                .putInt("cfg_scale", scaleMode)
                .putInt("cfg_bright", bright)
                .putInt("cfg_contrast", contrast)
                .putInt("cfg_sat", sat)
                .putBoolean("cfg_hud", hud)
                .putInt("cfg_hudcorner", hudCorner)
                .putInt("cfg_lang", lang)
                .apply();
    }

    void resetDefaults(SettingsStore d) {
        bitrateMbps = d.bitrateMbps;
        maxFps = d.maxFps;
        maxSize = d.maxSize;
        h265 = d.h265;
        audio = d.audio;
        volume = d.volume;
        fsr = d.fsr;
        fsrSharp = d.fsrSharp;
        interpMode = d.interpMode;
        flowQuality = d.flowQuality;
        targetFps = d.targetFps;
        sharp = d.sharp;
        scaleMode = d.scaleMode;
        bright = d.bright;
        contrast = d.contrast;
        sat = d.sat;
        hud = d.hud;
        hudCorner = d.hudCorner;
        save();
    }

    /** 把设置写进 Player（直连参数；音频音量也会实时读取）。 */
    void applyToPlayer(Player p) {
        if (p == null) return;
        p.cfgBitrate = bitrateMbps * 1_000_000;
        p.cfgMaxFps = maxFps;
        p.cfgMaxSize = maxSize;
        p.cfgH265 = h265;
        p.cfgAudio = audio;
        p.cfgVolume = volume / 100f;
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
