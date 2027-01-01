package com.mumulink.receiver;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 设置页（复刻 PC 端 SettingsPanel / SettingsForm）：
 * 顶栏标题 + 中间可滚动分组设置（画面 / 声音 / 超分辨率 / 补帧 / 显示 / HUD / 关于）
 * + 底栏「恢复默认 / 完成」。每项下方带一句人话解释，改完自动保存。
 */
final class SettingsPage extends FrameLayout {

    interface Listener {
        /** 某项设置变了（应用新参数到播放器 / GL 视图 / HUD）。 */
        void onChanged();

        /** 要求关闭设置页（按返回键 / 点「完成」）。 */
        void onCloseRequested();

        /** 改了界面语言（需要重建一次界面）。 */
        void onLanguageChanged();

        /** 要求打开「使用说明」页（整篇说明随包打进 assets，装机后不用再去翻网页）。 */
        void onOpenHelp();
    }

    private static final String[] CODEC_ITEMS = {"H.264（默认，兼容老设备）", "H.265（更清晰省带宽）"};
    private static final int[] SIZE_VALUES = {0, 720, 1080, 1280, 1600};
    private static final String[] SIZE_ITEMS = {
            "不限制（掌机原始分辨率）", "720（更流畅）", "1080", "1280", "1600"};
    private static final String[] FPS_ITEMS = {"30 fps（省电、更稳）", "45 fps", "60 fps（默认，最流畅）"};
    private static final int[] FPS_VALUES = {30, 45, 60};
    private static final String[] SCALE_ITEMS = {
            "保持比例（留黑边）", "铺满屏幕（会拉伸）", "1:1 像素（最清晰）"};
    private static final String[] CORNER_ITEMS = {"左上", "右上", "左下", "右下"};
    private static final String[] INTERP_ITEMS = {
            "关（原样显示）",
            "帧混合（默认：最柔和、不增加延迟，快动作会有重影）",
            "光流补帧（按运动轨迹补中间帧，边缘更实，但动画类内容偶尔会破面）"};
    private static final String[] FLOWQ_ITEMS = {
            "标准（省电，马赛克格子粗一点）", "精细（默认：更准、拖影和破面少，但更耗性能）"};
    private static final String[] LANG_ITEMS = {"中文", "English", "跟随系统"};
    private static final int[] TARGET_VALUES = {0, 30, 60, 90, 120};
    private static final String[] TARGET_ITEMS = {
            "不限制（铺满屏幕刷新率）", "30 帧", "60 帧（推荐）", "90 帧", "120 帧"};

    private final Context ctx;
    private final SettingsStore store;
    private final Listener listener;
    private final LinearLayout content;

    SettingsPage(Context c, SettingsStore store, Listener l) {
        super(c);
        this.ctx = c;
        this.store = store;
        this.listener = l;
        setBackground(UiKit.windowBg());
        setClickable(true);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        addView(root, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 顶栏 ----
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(UiKit.barBg());
        top.setPadding(UiKit.dp(c, 16), 0, UiKit.dp(c, 16), 0);
        TextView title = UiKit.text(c, "设置", 17.5f, UiKit.TEXT, true);
        View topLogo = UiKit.logo(c, 24);
        LinearLayout.LayoutParams tllp = UiKit.lp(UiKit.dp(c, 24), UiKit.dp(c, 24));
        tllp.rightMargin = UiKit.dp(c, 9);
        top.addView(topLogo, tllp);
        top.addView(title);
        TextView sub = UiKit.text(c, "  改完自动保存 · 画面项下次连接生效", 11.5f, UiKit.TEXT_DIM, false);
        top.addView(sub);
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(c, 50)));
        root.addView(divider(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, UiKit.dp(c, 1))));

        // ---- 可滚动内容 ----
        ScrollView sv = new ScrollView(c);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        int padH = UiKit.dp(c, 14);
        content.setPadding(padH, UiKit.dp(c, 4), padH, UiKit.dp(c, 16));
        sv.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        buildContent();

        // ---- 底栏 ----
        root.addView(divider(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, UiKit.dp(c, 1))));
        LinearLayout bottom = new LinearLayout(c);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        bottom.setBackground(UiKit.barBg());
        bottom.setPadding(UiKit.dp(c, 16), 0, UiKit.dp(c, 16), 0);
        Button btnReset = UiKit.button(c, "恢复默认", false);
        bottom.addView(btnReset, UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, UiKit.dp(c, 10), 0));
        Button btnDone = UiKit.button(c, "完成", true);
        bottom.addView(btnDone);
        root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(c, 58)));

        btnReset.setOnClickListener(v -> confirmReset());
        btnDone.setOnClickListener(v -> {
            store.save();
            if (listener != null) listener.onCloseRequested();
        });
    }

    /** 1dp 水平细分割线。 */
    private static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(UiKit.LINE);
        return v;
    }

    private void rebuild() {
        content.removeAllViews();
        store.load();
        buildContent();
    }

    /** 打开设置页前调一下：按最新 store 重建内容（快捷设置改过的值也能显示正确）。 */
    void refresh() {
        rebuild();
    }

    private void commit() {
        store.save();
        if (listener != null) listener.onChanged();
    }

    private void confirmReset() {
        new AlertDialog.Builder(ctx)
                .setTitle(Lang.tr("恢复默认设置"))
                .setMessage(Lang.tr("所有设置都会回到默认值（画面编码 H.264、码率 8 Mbps、超分关闭、补帧为帧混合 60 帧、清晰度 35）。"))
                .setPositiveButton(Lang.tr("恢复默认"), (d, w) -> {
                    resetDefaults();
                    commit();
                    rebuild();
                })
                .setNegativeButton(Lang.tr("取消"), null)
                .show();
    }

    private void resetDefaults() {
        store.bitrateMbps = 8;
        store.maxFps = 60;
        store.maxSize = 0;
        store.h265 = false;
        store.audio = true;
        store.volume = 100;
        store.fsr = false;
        store.fsrSharp = 20;
        store.interpMode = 1;
        store.flowQuality = 1;
        store.targetFps = 60;
        store.scaleMode = 0;
        store.sharp = 35;
        store.bright = 0;
        store.contrast = 100;
        store.sat = 100;
        store.hud = true;
        store.hudCorner = 0;
    }

    // ================= 内容构建 =================

    private void buildContent() {
        // ---- 画面 ----
        addSection("画面（改这些要重新连接才生效）");
        int codecIdx = store.h265 ? 1 : 0;
        comboRow("编码方式", "掌机把画面压成什么格式。H.264 兼容性最好（默认）；H.265 同画质更省带宽，但对两台设备的解码芯片要求更高。",
                CODEC_ITEMS, codecIdx, i -> store.h265 = i == 1);
        sliderRow("画面数据量（Mbps）", "数值越大越清晰，也越占 Wi-Fi 带宽。日常 6–20 就够；调太高反而会卡。",
                2, 30, store.bitrateMbps, v -> String.valueOf(v), v -> store.bitrateMbps = v);
        int fpsIdx = store.maxFps == 30 ? 0 : store.maxFps == 45 ? 1 : 2;
        comboRow("每秒帧数（fps）", "60 最流畅（推荐）。Wi-Fi 不稳或画面卡时降到 30 会稳很多。",
                FPS_ITEMS, fpsIdx, i -> store.maxFps = FPS_VALUES[i]);
        int sizeIdx = 0;
        for (int i = 0; i < SIZE_VALUES.length; i++) {
            if (SIZE_VALUES[i] == store.maxSize) { sizeIdx = i; break; }
        }
        comboRow("最大分辨率", "不限制 = 用掌机原始分辨率。选 720 能明显更流畅、更省带宽，但画面上的小字会变小。",
                SIZE_ITEMS, sizeIdx, i -> store.maxSize = SIZE_VALUES[i]);

        // ---- 声音 ----
        addSection("声音");
        checkRow("打开声音", "关掉后只有画面、没有声音，画面不受影响。",
                store.audio, v -> store.audio = v);
        sliderRow("音量（0–100）", "这台设备这边的音量。别忘了掌机自身也有音量，两边都要调够。",
                0, 100, store.volume, v -> String.valueOf(v), v -> store.volume = v);

        // ---- 超分辨率（FSR）----
        addSection("超分辨率（FSR 放大）");
        checkRow("开启超分辨率（FSR）", "把低分辨率画面按边缘智能放大到屏幕大小，比普通拉伸更清楚、边缘更利（画面比屏幕小时才生效）。",
                store.fsr, v -> store.fsr = v);
        sliderRow("超分锐化", "只在上面的超分开启且画面被放大时生效。默认 20 比较自然；觉得边缘不够利就往上加，太高会有白边/颗粒。",
                0, 100, store.fsrSharp, v -> String.valueOf(v), v -> store.fsrSharp = v);

        // ---- 补帧 ----
        addSection("补帧（让低帧率画面变顺）");
        comboRow("补帧方式", "只在掌机输出的画面低于 50 帧时生效。选「光流补帧」时，这台设备会自己算出物体怎么动、再补出中间那一帧，比简单的半透叠帧清楚很多；代价是画面会比原来晚一帧左右出现。设备太老不支持时会自动退回帧混合。",
                INTERP_ITEMS, SettingsStore.clamp(store.interpMode, 0, 2), i -> store.interpMode = i);
        comboRow("光流精度", "选精细后运动估得更细、拖影和破面都更少，但更吃显卡、更容易发热。掌机发烫或卡就换回标准。只影响「光流补帧」。",
                FLOWQ_ITEMS, SettingsStore.clamp(store.flowQuality, 0, 1), i -> store.flowQuality = i);
        int targetIdx = 0;
        for (int i = 0; i < TARGET_VALUES.length; i++) {
            if (TARGET_VALUES[i] == store.targetFps) { targetIdx = i; break; }
        }
        comboRow("最低显示帧数", "不管掌机发多少帧，这台电视上至少显示到这个数：不够就自动补。玩游戏建议 60；选太高会多耗显卡、更容易热。源画面已经比这个数快时不会补（也不额外增加延迟）。",
                TARGET_ITEMS, targetIdx, i -> store.targetFps = TARGET_VALUES[i]);

        // ---- 显示 ----
        addSection("显示");
        comboRow("画面怎么铺满", "怕画面变形就选「保持比例」；想让画面占满整块屏幕选「铺满」；「1:1 像素」最清晰但屏幕较小时四周会留黑边。",
                SCALE_ITEMS, store.scaleMode, i -> store.scaleMode = i);
        sliderRow("清晰度", "不放大画面时直接生效（开了超分则由超分锐化接管）。默认 35；调太高颗粒和白边会变多。",
                0, 100, store.sharp, v -> String.valueOf(v), v -> store.sharp = v);
        sliderRow("亮度", "纯个人喜好，不影响延迟。", -50, 50, store.bright,
                v -> (v > 0 ? "+" : "") + v, v -> store.bright = v);
        sliderRow("对比度", "纯个人喜好，不影响延迟。", 50, 150, store.contrast,
                v -> String.valueOf(v), v -> store.contrast = v);
        sliderRow("色彩鲜艳度", "调到 0 会变成黑白画面。", 0, 200, store.sat,
                v -> String.valueOf(v), v -> store.sat = v);

        // ---- HUD ----
        addSection("性能角标（HUD）");
        checkRow("播放时显示 HUD", "屏幕上角的三栏性能面板（帧率 / 延迟 / 码率 + 明细 + 延迟曲线）。播放时按遥控器 OK 键或点一下屏幕也能随时隐藏/显示。",
                store.hud, v -> store.hud = v);
        comboRow("HUD 位置", "面板贴在屏幕的哪个角。", CORNER_ITEMS, store.hudCorner,
                i -> store.hudCorner = i);

        // ---- 关于 ----
        addSection("关于");
        comboRow("语言", "界面用中文还是英文。改完界面会重新载入一次（正在投送的话需要重新点「连接」）。",
                LANG_ITEMS, SettingsStore.clamp(store.lang, 0, 2),
                i -> store.lang = SettingsStore.clamp(i, 0, 2),
                () -> { if (listener != null) listener.onLanguageChanged(); });
        content.addView(brandCard(), UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 6)));
        aboutRow("版本", Lang.f("MuMuLink 接收端 {0}（安卓 · 纯 Java 无第三方库）", appVersion()));
        aboutRow("怎么连", "电视 / 大屏和掌机连同一个 Wi-Fi，掌机先开通一次无线调试（用电脑 MuMuLink 的「无线连接」开，或在掌机开发者选项里开），在列表里点一下掌机就能把画面和声音投过来。");
        helpRow();
    }

    /** 「使用说明」入口行：跟下拉行同样的外观，点了打开整篇说明页。 */
    private void helpRow() {
        LinearLayout row = addRow();
        row.setClickable(true);
        row.setBackgroundColor(0x00000000);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(labelView("使用说明"), UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView open = UiKit.text(ctx, Lang.tr("打开") + " ▸", 12.5f, UiKit.ACCENT, true);
        open.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 4), UiKit.dp(ctx, 8), UiKit.dp(ctx, 4));
        open.setBackground(UiKit.roundRect(UiKit.FIELD, UiKit.dpf(ctx, 6),
                Math.max(1, UiKit.dp(ctx, 1)), UiKit.BORDER));
        head.addView(open);
        row.addView(head, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tv = tipView("第一次怎么连、画面参数怎么选、连不上怎么办，全写在这一页里（说明文字打进安装包里，断网也能看）。");
        LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = UiKit.dp(ctx, 3);
        row.addView(tv, tlp);

        row.setOnClickListener(v -> { if (listener != null) listener.onOpenHelp(); });
        head.setOnClickListener(v -> { if (listener != null) listener.onOpenHelp(); });
    }

    /** 「关于」品牌卡片：MuMuLink LOGO + 名称 + 版本 + 一句简介。 */
    private View brandCard() {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.panelBg(ctx, 12));
        card.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12));

        View logo = UiKit.logo(ctx, 56);
        LinearLayout.LayoutParams llp = UiKit.lp(UiKit.dp(ctx, 56), UiKit.dp(ctx, 56));
        llp.rightMargin = UiKit.dp(ctx, 14);
        card.addView(logo, llp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(UiKit.text(ctx, "MuMuLink 接收端", 17f, UiKit.TEXT, true));
        TextView ver = UiKit.text(ctx, Lang.f("版本 {0} · 安卓接收端", appVersion()), 11.5f, UiKit.VALUE, false);
        LinearLayout.LayoutParams vlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = UiKit.dp(ctx, 3);
        col.addView(ver, vlp);
        TextView desc = UiKit.text(ctx, "把掌机的画面和声音，实时投到这台电视 / 大屏上。",
                11.5f, UiKit.TEXT_DIM, false);
        LinearLayout.LayoutParams dlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = UiKit.dp(ctx, 4);
        col.addView(desc, dlp);
        card.addView(col, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    /** 读安装包 versionName——build_apk.ps1 从 PC 端 csproj 的 <Version> 取，两端版本号保持一致。 */
    private String appVersion() {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private void addSection(String title) {
        TextView t = UiKit.sectionLabel(ctx, title);
        content.addView(t, UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, UiKit.dp(ctx, 14), 0, UiKit.dp(ctx, 2)));
    }

    private LinearLayout addRow() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(UiKit.dp(ctx, 2), UiKit.dp(ctx, 8), UiKit.dp(ctx, 2), UiKit.dp(ctx, 8));
        content.addView(row, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        View div = new View(ctx);
        div.setBackgroundColor(0x882A2E35);
        content.addView(div, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return row;
    }

    private TextView labelView(String label) {
        return UiKit.text(ctx, label, 13.5f, UiKit.TEXT, false);
    }

    private TextView tipView(String tip) {
        TextView t = UiKit.text(ctx, tip, 10.5f, UiKit.TEXT_DIM, false);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private interface IntSetter {
        void set(int v);
    }

    private interface BoolSetter {
        void set(boolean v);
    }

    /** 开关行：左标签 + 解释，右复选框（主题色描边）。 */
    private void checkRow(String label, String tip, boolean value, BoolSetter setter) {
        LinearLayout row = addRow();
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(labelView(label));
        if (tip != null && !tip.isEmpty()) {
            TextView tv = tipView(tip);
            LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = UiKit.dp(ctx, 3);
            left.addView(tv, tlp);
        }
        row.addView(left, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        CheckBox cb = new CheckBox(ctx);
        cb.setButtonTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{UiKit.ACCENT, UiKit.BORDER}));
        cb.setChecked(value);
        cb.setPadding(0, 0, 0, 0);
        cb.setMinimumWidth(UiKit.dp(ctx, 44));
        cb.setMinimumHeight(UiKit.dp(ctx, 44));
        cb.setGravity(Gravity.CENTER);
        cb.setOnCheckedChangeListener((b, checked) -> {
            setter.set(checked);
            commit();
        });
        LinearLayout.LayoutParams clp = UiKit.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = UiKit.dp(ctx, 10);
        row.addView(cb, clp);
    }

    /** 滑块行：第一行 标签 + 实时数值；第二行 解释；第三行 SeekBar。 */
    private void sliderRow(String label, String tip, int min, int max, int value,
                           java.util.function.IntFunction<String> fmt, IntSetter setter) {
        LinearLayout row = addRow();

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(labelView(label), UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView val = UiKit.text(ctx, fmt.apply(value), 13.5f, UiKit.VALUE, true);
        val.setTypeface(Typeface.MONOSPACE);
        val.setGravity(Gravity.END);
        head.addView(val);
        row.addView(head, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        if (tip != null && !tip.isEmpty()) {
            TextView tv = tipView(tip);
            LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = UiKit.dp(ctx, 3);
            row.addView(tv, tlp);
        }

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(max - min);
        sb.setProgress(StoreClamp(value - min, 0, max - min));
        sb.setProgressTintList(ColorStateList.valueOf(UiKit.ACCENT));
        sb.setThumbTintList(ColorStateList.valueOf(UiKit.ACCENT));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(UiKit.LINE));
        sb.setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 4));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                val.setText(fmt.apply(v));
                if (fromUser) {
                    setter.set(v);
                    commit();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) { }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        row.addView(sb, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 下拉选择行：点击整行弹单选对话框。 */
    private void comboRow(String label, String tip, String[] items, int idx, IntSetter setter) {
        comboRow(label, tip, items, idx, setter, null);
    }

    /** after 不为空时在「保存 + 通知」之后执行（用于改语言这种要重建界面的项）。 */
    private void comboRow(String label, String tip, String[] items, int idx, IntSetter setter, Runnable after) {
        LinearLayout row = addRow();
        row.setClickable(true);
        row.setBackgroundColor(0x00000000);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(labelView(label), UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int[] cur = {Math.max(0, Math.min(items.length - 1, idx))};
        TextView val = UiKit.text(ctx, Lang.tr(items[cur[0]]) + " ▾", 12.5f, UiKit.ACCENT, true);
        val.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 4), UiKit.dp(ctx, 8), UiKit.dp(ctx, 4));
        val.setBackground(UiKit.roundRect(UiKit.FIELD, UiKit.dpf(ctx, 6),
                Math.max(1, UiKit.dp(ctx, 1)), UiKit.BORDER));
        head.addView(val);
        row.addView(head, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        if (tip != null && !tip.isEmpty()) {
            TextView tv = tipView(tip);
            LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = UiKit.dp(ctx, 3);
            row.addView(tv, tlp);
        }

        final CharSequence[] opts = new CharSequence[items.length];
        for (int i = 0; i < items.length; i++) opts[i] = Lang.tr(items[i]);
        Runnable open = () -> new AlertDialog.Builder(ctx)
                .setTitle(Lang.tr(label))
                .setSingleChoiceItems(opts, cur[0], (d, which) -> {
                    cur[0] = which;
                    val.setText(Lang.tr(items[cur[0]]) + " ▾");
                    setter.set(which);
                    commit();
                    d.dismiss();
                    if (after != null) after.run();
                })
                .setNegativeButton(Lang.tr("取消"), null)
                .show();
        row.setOnClickListener(v -> open.run());
        head.setOnClickListener(v -> open.run());
        val.setOnClickListener(v -> open.run());
    }

    private void aboutRow(String label, String text) {
        LinearLayout row = addRow();
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        // 标签列按英文那行（How to connect）留够宽度，否则说明文字会顶到标签后面
        head.addView(labelView(label), UiKit.lp(UiKit.dp(ctx, 124), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView val = UiKit.text(ctx, text, 12f, UiKit.TEXT_DIM, false);
        head.addView(val, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(head);
    }

    private static int StoreClamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
