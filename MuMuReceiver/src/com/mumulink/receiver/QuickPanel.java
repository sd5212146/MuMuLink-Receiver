package com.mumulink.receiver;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 播放中快捷设置抽屉（按返回键从右侧滑入，再按返回缩回去）：
 * 拉伸方式 / 补帧（帧混合）/ 超分（FSR + 锐化）/ 性能角标（HUD 显示 + 位置），
 * 底部还有「更多设置」「断开投送」「关闭」。
 * 半透明遮罩 + 右侧贴边抽屉（左边圆角、带投影）；触摸直接点；遥控器方向键移动焦点、OK 键触发。
 *
 * 焦点不用系统 requestFocus（掌机默认触摸模式下 focusable 控件拿不到焦点，
 * 第一次按 OK 还会落到底下画面触发隐藏 HUD），而是自己维护行列焦点 + setActivated 高亮。
 */
final class QuickPanel extends FrameLayout {

    interface Listener {
        /** 某项快捷设置变了（立刻生效）。 */
        void onChanged();

        /** 要求关闭面板（按返回键 / 点「关闭」/ 点遮罩）。 */
        void onDismissRequested();

        /** 点「更多设置」。 */
        void onOpenSettings();

        /** 点「断开投送」。 */
        void onDisconnect();
    }

    private static final String[] SCALE_LABELS = {"保持比例", "铺满", "1:1"};
    private static final String[] CORNER_LABELS = {"左上", "右上", "左下", "右下"};

    // ---- 抽屉尺寸 / 动画 ----
    private static final int DRAWER_MAX_DP = 300;   // 抽屉最大宽度（收窄一点，不像半屏）
    private static final int DRAWER_MIN_DP = 260;   // 竖屏等窄屏下的保底宽度（得摆得下一行三个按钮）
    private static final float DRAWER_RATIO = 0.36f; // 占屏宽比例
    private static final int DUR_IN = 230;          // 滑入时长 ms
    private static final int DUR_OUT = 180;         // 滑出时长 ms
    private static final int SCRIM_ALPHA = 0x9E;    // 遮罩最深不透明度（黑）

    private final Context ctx;
    private final SettingsStore store;
    private final Listener listener;
    private final LinearLayout card;
    private ScrollView scroll;
    private LinearLayout content;

    private final Button[] scaleBtns = new Button[3];
    private Button btnFsr, btnInterp, btnHud, btnHudCorner, btnMore, btnDisconnect, btnClose;
    private SeekBar sbSharp;
    private TextView tvSharpVal;

    /** 可聚焦控件按行分组（方向键上下左右在行/列间移动）。 */
    private final List<View[]> rows = new ArrayList<>();
    private int focusR = 0, focusC = 0;

    // ---- 滑入 / 滑出动画状态 ----
    private ValueAnimator scrimAnim;
    private float scrim = 0f;
    private boolean closing;

    QuickPanel(Context c, SettingsStore store, Listener l) {
        super(c);
        this.ctx = c;
        this.store = store;
        this.listener = l;
        // 遮罩初始全透明；点击空白处关闭
        setBackgroundColor(0x00000000);
        setClickable(true);
        setOnClickListener(v -> {
            if (listener != null) listener.onDismissRequested();
        });

        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true); // 吞掉抽屉内空白处点击，避免误触遮罩关闭
        card.setBackground(drawerBg());
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setElevation(dp(12));
        buildCard();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(DRAWER_MAX_DP), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        addView(card, lp);
        card.setTranslationX(dp(DRAWER_MAX_DP)); // 初始藏在屏幕右侧外面
    }

    /** 抽屉背景：炭灰底 + 只有左侧圆角（贴右边）+ 细描边。 */
    private GradientDrawable drawerBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(UiKit.PANEL);
        float r = UiKit.dpf(ctx, 12);
        d.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
        d.setStroke(Math.max(1, dp(1)), UiKit.BORDER);
        return d;
    }

    private void buildCard() {
        // ---- 标题行：主色竖条 + 「快捷设置」+ 右侧「返回键收起」 ----
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View bar = new View(ctx);
        bar.setBackgroundColor(UiKit.ACCENT);
        LinearLayout.LayoutParams barlp = UiKit.lp(dp(4), dp(18));
        barlp.rightMargin = dp(8);
        titleRow.addView(bar, barlp);
        titleRow.addView(UiKit.text(ctx, "快捷设置", 17f, UiKit.TEXT, true),
                UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(UiKit.text(ctx, "返回键收起", 10.5f, UiKit.HINT, false));
        card.addView(titleRow, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView hint = UiKit.text(ctx, "方向键移动 · OK 切换 · 触摸直接点", 10.5f, UiKit.HINT, false);
        LinearLayout.LayoutParams hlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(4);
        card.addView(hint, hlp);

        // ---- 中间可滚动内容 ----
        scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(true); // 平时不显示，滑动时才出现
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, dp(4), 0);
        scroll.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(2);
        card.addView(scroll, slp);

        buildContent();
    }

    private void buildContent() {
        // ---- 拉伸方式：一行三个按钮（保持比例 / 铺满 / 1:1）----
        addSection("拉伸方式");
        LinearLayout scaleRow = new LinearLayout(ctx);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < scaleBtns.length; i++) {
            final int idx = i;
            Button b = optionButton();
            b.setOnClickListener(v -> {
                store.scaleMode = idx;
                syncUi();
                commit();
            });
            scaleBtns[i] = b;
            LinearLayout.LayoutParams blp = UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) blp.leftMargin = dp(6);
            scaleRow.addView(b, blp);
        }
        content.addView(scaleRow, rowLp(5));
        rows.add(new View[]{scaleBtns[0], scaleBtns[1], scaleBtns[2]});

        // ---- 补帧与超分 ----
        addSection("补帧与超分");
        btnInterp = optionButton();
        btnInterp.setOnClickListener(v -> {
            store.interpMode = (store.interpMode + 1) % 3;   // 关 → 帧混合 → 光流 → 关
            syncUi();
            commit();
        });
        content.addView(btnInterp, rowLp(5));
        rows.add(new View[]{btnInterp});
        btnFsr = optionButton();
        btnFsr.setOnClickListener(v -> {
            store.fsr = !store.fsr;
            syncUi();
            commit();
        });
        content.addView(btnFsr, rowLp(6));
        rows.add(new View[]{btnFsr});

        // FSR 锐化：左标签 + 中间滑块（方向键左右调）+ 右数值
        LinearLayout sharpRow = new LinearLayout(ctx);
        sharpRow.setOrientation(LinearLayout.HORIZONTAL);
        sharpRow.setGravity(Gravity.CENTER_VERTICAL);
        sharpRow.addView(UiKit.text(ctx, "FSR 锐化", 12f, UiKit.TEXT, false),
                UiKit.lp(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT));
        sbSharp = new SeekBar(ctx);
        sbSharp.setMax(100);
        sbSharp.setProgressTintList(ColorStateList.valueOf(UiKit.ACCENT));
        sbSharp.setThumbTintList(ColorStateList.valueOf(UiKit.ACCENT));
        sbSharp.setProgressBackgroundTintList(ColorStateList.valueOf(UiKit.LINE));
        sbSharp.setPadding(0, dp(4), 0, dp(4));
        sbSharp.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvSharpVal.setText(String.valueOf(progress));
                if (fromUser) {
                    store.fsrSharp = progress;
                    commit();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) { }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        LinearLayout.LayoutParams sblp = UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sblp.leftMargin = dp(4);
        sblp.rightMargin = dp(6);
        sharpRow.addView(sbSharp, sblp);
        tvSharpVal = UiKit.text(ctx, "", 12.5f, UiKit.VALUE, true);
        tvSharpVal.setTypeface(Typeface.MONOSPACE);
        tvSharpVal.setGravity(Gravity.END);
        sharpRow.addView(tvSharpVal, UiKit.lp(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(sharpRow, topLp(6));
        rows.add(new View[]{sbSharp});

        // ---- 性能角标（HUD）----
        addSection("性能角标（HUD）");
        btnHud = optionButton();
        btnHud.setOnClickListener(v -> {
            store.hud = !store.hud;
            syncUi();
            commit();
        });
        content.addView(btnHud, rowLp(5));
        rows.add(new View[]{btnHud});
        btnHudCorner = actionButton("", 13.5f);
        btnHudCorner.setOnClickListener(v -> {
            store.hudCorner = (SettingsStore.clamp(store.hudCorner, 0, 3) + 1) % CORNER_LABELS.length;
            syncUi();
            commit();
        });
        content.addView(btnHudCorner, rowLp(6));
        rows.add(new View[]{btnHudCorner});

        // ---- 底部操作：一行一个 ----
        View div = new View(ctx);
        div.setBackgroundColor(UiKit.LINE);
        content.addView(div, UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(1)), 0, dp(12), 0, dp(4)));

        btnMore = actionButton("更多设置", 13.5f);
        btnMore.setOnClickListener(v -> {
            if (listener != null) listener.onOpenSettings();
        });
        content.addView(btnMore, rowLp(6));
        rows.add(new View[]{btnMore});

        btnDisconnect = actionButton("断开投送", 13.5f);
        btnDisconnect.setTextColor(UiKit.BAD);
        btnDisconnect.setOnClickListener(v -> {
            if (listener != null) listener.onDisconnect();
        });
        content.addView(btnDisconnect, rowLp(6));
        rows.add(new View[]{btnDisconnect});

        btnClose = actionButton("关闭", 13.5f);
        btnClose.setOnClickListener(v -> {
            if (listener != null) listener.onDismissRequested();
        });
        content.addView(btnClose, rowLp(6));
        rows.add(new View[]{btnClose});
    }

    // ================= 方向键 / OK 键（由 MainActivity.dispatchKeyEvent 转发） =================

    /** 处理方向键。返回 true 表示已消费。 */
    boolean handleKeyDown(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                View cur = currentItem();
                if (cur == sbSharp) {
                    adjustSharp(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 5 : -5);
                    return true;
                }
                moveFocus(keyCode);
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveFocus(keyCode);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return true; // 抬起时再触发，避免长按重复触发
            default:
                return false;
        }
    }

    /** 处理 OK / 回车抬起：触发当前焦点控件。 */
    boolean handleKeyUp(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: {
                View cur = currentItem();
                if (cur instanceof Button) ((Button) cur).performClick();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            default:
                return false;
        }
    }

    private void moveFocus(int keyCode) {
        if (rows.isEmpty()) return;
        int r = focusR, c = focusC;
        int len = rows.get(r).length;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                c = Math.max(0, Math.min(len - 1, c) - 1);
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                c = Math.min(len - 1, Math.min(len - 1, c) + 1);
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (r > 0) r--;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (r < rows.size() - 1) r++;
                break;
            default:
                break;
        }
        focusR = r;
        focusC = Math.max(0, Math.min(rows.get(r).length - 1, c));
        updateFocusVisual();
        ensureFocusVisible();
    }

    private View currentItem() {
        if (rows.isEmpty()) return null;
        View[] row = rows.get(Math.min(focusR, rows.size() - 1));
        return row[Math.max(0, Math.min(row.length - 1, focusC))];
    }

    private void updateFocusVisual() {
        View cur = currentItem();
        for (View[] row : rows) {
            for (View v : row) {
                v.setActivated(v == cur);
            }
        }
        if (sbSharp != null) {
            sbSharp.setThumbTintList(ColorStateList.valueOf(cur == sbSharp ? UiKit.ACCENT_SOFT : UiKit.ACCENT));
        }
    }

    /** 方向键换行后把焦点控件滚进可见区域（小屏幕上内容可能超出一屏）。 */
    private void ensureFocusVisible() {
        if (scroll == null || content == null) return;
        View cur = currentItem();
        if (cur == null) return;
        int top = 0;
        View p = cur;
        while (p != null && p != content) {
            top += p.getTop();
            Object parent = p.getParent();
            p = parent instanceof View ? (View) parent : null;
        }
        int bottom = top + cur.getHeight();
        int sy = scroll.getScrollY();
        int sh = scroll.getHeight();
        int pad = dp(6);
        if (sh <= 0) return;
        if (top - pad < sy) scroll.smoothScrollTo(0, Math.max(0, top - pad));
        else if (bottom + pad > sy + sh) scroll.smoothScrollTo(0, bottom + pad - sh);
    }

    private void adjustSharp(int delta) {
        int v = SettingsStore.clamp(store.fsrSharp + delta, 0, 100);
        store.fsrSharp = v;
        sbSharp.setProgress(v); // 触发 onProgressChanged 刷新数值（fromUser=false 不会重复提交）
        commit();
    }

    // ================= 状态同步 =================

    /** 按 store 的当前值刷新面板上所有按钮/滑块（显示为开=主题色，选中=主题色）。 */
    private void syncUi() {
        int sm = SettingsStore.clamp(store.scaleMode, 0, 2);
        for (int i = 0; i < scaleBtns.length; i++) {
            styleChoice(scaleBtns[i], SCALE_LABELS[i], sm == i);
        }
        styleInterp(btnInterp, store.interpMode);
        styleToggle(btnFsr, "FSR", store.fsr);
        int sharp = SettingsStore.clamp(store.fsrSharp, 0, 100);
        if (sbSharp != null) {
            sbSharp.setProgress(sharp);
            tvSharpVal.setText(String.valueOf(sharp));
        }
        styleToggle(btnHud, "HUD", store.hud);
        int corner = SettingsStore.clamp(store.hudCorner, 0, 3);
        btnHudCorner.setText(Lang.tr("HUD 位置：" + CORNER_LABELS[corner]));
    }

    /** 弹出抽屉（主线程调用）：从右侧滑入。 */
    void showPanel() {
        syncUi();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        lp.width = Math.max(dp(DRAWER_MIN_DP),
                Math.min(dp(DRAWER_MAX_DP), Math.round(screenW * DRAWER_RATIO)));
        lp.gravity = Gravity.END;
        card.setLayoutParams(lp);
        focusR = 0; // 第一行就是拉伸方式，焦点落在当前选中的那个按钮上
        focusC = SettingsStore.clamp(store.scaleMode, 0, 2);
        closing = false;
        card.animate().cancel();
        if (scrimAnim != null) {
            scrimAnim.cancel();
            scrimAnim = null;
        }
        int w = Math.max(dp(200), lp.width);
        setVisibility(View.VISIBLE);
        card.setTranslationX(w); // 起点：整个抽屉在屏幕右边外面
        card.animate()
                .translationX(0f)
                .setDuration(DUR_IN)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
        animateScrim(scrim, 1f, DUR_IN);
        updateFocusVisual();
        scroll.scrollTo(0, 0);
    }

    /** 收起抽屉：向右滑出，滑完再隐藏。重复调用无效（正在滑出时直接忽略）。 */
    void hidePanel() {
        if (getVisibility() != View.VISIBLE || closing) return;
        closing = true;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        int w = card.getWidth() > 0 ? card.getWidth() : Math.max(dp(200), lp.width);
        card.animate().cancel();
        card.animate()
                .translationX(w)
                .setDuration(DUR_OUT)
                .setInterpolator(new AccelerateInterpolator(1.8f))
                .withEndAction(() -> {
                    if (!closing) return; // 滑出期间又被重新打开了
                    closing = false;
                    card.setTranslationX(0f);
                    setVisibility(View.GONE);
                    setScrim(0f);
                })
                .start();
        animateScrim(scrim, 0f, DUR_OUT);
    }

    /** 立即收起（不播动画）：断开投送 / 去设置页 / 状态变化时用。 */
    void hideImmediately() {
        closing = false;
        card.animate().cancel();
        if (scrimAnim != null) {
            scrimAnim.cancel();
            scrimAnim = null;
        }
        card.setTranslationX(0f);
        setScrim(0f);
        if (getVisibility() == View.VISIBLE) setVisibility(View.GONE);
    }

    private void animateScrim(float from, float to, int dur) {
        if (scrimAnim != null) scrimAnim.cancel();
        scrimAnim = ValueAnimator.ofFloat(from, to);
        scrimAnim.setDuration(dur);
        scrimAnim.setInterpolator(new DecelerateInterpolator(1.5f));
        scrimAnim.addUpdateListener(a -> setScrim((float) a.getAnimatedValue()));
        scrimAnim.start();
    }

    /** 遮罩不透明度 0..1 → 黑色背景 alpha。 */
    private void setScrim(float a) {
        scrim = Math.max(0f, Math.min(1f, a));
        int alpha = Math.round(scrim * SCRIM_ALPHA);
        setBackgroundColor(alpha << 24);
    }

    boolean isShowing() {
        return getVisibility() == View.VISIBLE;
    }

    private void commit() {
        store.save();
        if (listener != null) listener.onChanged();
    }

    // ================= 控件样式 =================

    /** 三选一 / 开关按钮：选中（开）时主色渐变填充，聚焦时提亮描边。 */
    private Button optionButton() {
        Button b = baseButton(13.5f);
        b.setBackground(optionBg());
        return b;
    }

    /** 普通动作按钮（更多设置 / 断开投送 / 关闭 / HUD 位置）：聚焦（activated）时描边提亮。 */
    private Button actionButton(String text, float sp) {
        Button b = baseButton(sp);
        b.setText(Lang.tr(text));
        b.setBackground(actionBg());
        return b;
    }

    private Button baseButton(float sp) {
        Button b = new Button(ctx);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        // 不能加 setFocusableInTouchMode(true)：那样第一次点按钮只会拿焦点、不触发点击（要再点一次才响应）
        b.setFocusable(true);
        b.setSingleLine(true);
        b.setStateListAnimator(null);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setMinimumHeight(dp(44));
        b.setMinHeight(dp(44));
        b.setMinimumWidth(dp(56));
        return b;
    }

    private StateListDrawable optionBg() {
        float r = UiKit.dpf(ctx, 7);
        int sw = Math.max(1, dp(1));
        int fsw = Math.max(4, Math.round(UiKit.dpf(ctx, 1.6f)));
        // 已选中（实色主色）再聚焦：提亮 + 浅色环，和未聚焦的选中态区分开
        GradientDrawable focusOn = UiKit.roundRect(0xFF5BA8FF, r, fsw, 0xFFD6E8FF);
        GradientDrawable focusOff = UiKit.roundRect(0xFF343A43, r, fsw, UiKit.ACCENT);
        GradientDrawable on = UiKit.roundRect(UiKit.ACCENT_STRONG, r, sw, UiKit.ACCENT_STRONG);
        GradientDrawable off = UiKit.roundRect(0xFF24282E, r, sw, 0xFF333840);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_activated, android.R.attr.state_selected}, focusOn);
        sl.addState(new int[]{android.R.attr.state_activated}, focusOff);
        sl.addState(new int[]{android.R.attr.state_focused, android.R.attr.state_selected}, focusOn);
        sl.addState(new int[]{android.R.attr.state_focused}, focusOff);
        sl.addState(new int[]{android.R.attr.state_pressed, android.R.attr.state_selected}, focusOn);
        sl.addState(new int[]{android.R.attr.state_pressed}, focusOff);
        sl.addState(new int[]{android.R.attr.state_selected}, on);
        sl.addState(new int[]{}, off);
        return sl;
    }

    private StateListDrawable actionBg() {
        float r = UiKit.dpf(ctx, 7);
        int sw = Math.max(1, dp(1));
        GradientDrawable focus = UiKit.roundRect(0xFF343A43, r, Math.max(4, Math.round(UiKit.dpf(ctx, 1.6f))), UiKit.ACCENT);
        GradientDrawable normal = UiKit.roundRect(0xFF24282E, r, sw, 0xFF333840);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_activated}, focus);
        sl.addState(new int[]{android.R.attr.state_focused}, focus);
        sl.addState(new int[]{android.R.attr.state_pressed}, focus);
        sl.addState(new int[]{}, normal);
        return sl;
    }

    private void styleChoice(Button b, String label, boolean sel) {
        b.setText(Lang.tr(label));
        b.setSelected(sel);
        b.setTextColor(sel ? 0xFFF5F8FC : UiKit.TEXT);
    }

    private void styleToggle(Button b, String label, boolean on) {
        b.setText(Lang.tr(label) + Lang.tr(on ? "：开" : "：关"));
        b.setSelected(on);
        b.setTextColor(on ? 0xFFF5F8FC : UiKit.TEXT);
    }

    /** 插帧按钮直接显示当前档位（点一下切下一档：关 / 帧混合 / 光流）。 */
    private void styleInterp(Button b, int mode) {
        b.setText(Lang.tr(mode == 2 ? "插帧：光流" : mode == 1 ? "插帧：帧混合" : "插帧：关"));
        b.setSelected(mode != 0);
        b.setTextColor(mode != 0 ? 0xFFF5F8FC : UiKit.TEXT);
    }

    // ================= 小工具 =================

    private int dp(int v) {
        return UiKit.dp(ctx, v);
    }

    private void addSection(String title) {
        content.addView(UiKit.sectionLabel(ctx, title), UiKit.lpMargins(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                0, dp(10), 0, dp(2)));
    }

    private LinearLayout.LayoutParams topLp(int topDp) {
        LinearLayout.LayoutParams lp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    /** 整行一项的按钮布局：占满抽屉宽度。 */
    private LinearLayout.LayoutParams rowLp(int topDp) {
        LinearLayout.LayoutParams lp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }
}
