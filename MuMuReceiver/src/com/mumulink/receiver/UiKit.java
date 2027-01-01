package com.mumulink.receiver;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 界面公用：炭灰中性底 + 单一蓝色强调（和 PC 端同一套色，扁平实色，不堆渐变和撞色），
 * 圆角控件和文字样式。
 */
final class UiKit {
    // ---- 基础色（炭灰底 + 单一蓝色强调，跟 PC 端一致）----
    static final int WINDOW = 0xFF15171A;       // 窗口底色（渐变用不到时的兜底）
    static final int WINDOW_TOP = 0xFF181A1E;   // 窗口渐变顶部（只做很轻的明暗过渡）
    static final int WINDOW_BOTTOM = 0xFF131518;// 窗口渐变底部
    static final int BAR = 0xFF1E2126;          // 顶栏 / 底栏底
    static final int BAR_TOP = 0xFF212429;      // 顶栏 / 底栏渐变顶部
    static final int BAR_BOTTOM = 0xFF1B1D21;   // 顶栏 / 底栏渐变底部
    static final int PANEL = 0xFF1C1F23;        // 面板底
    static final int PANEL_TOP = 0xFF1F2227;    // 面板渐变顶部
    static final int PANEL_BOTTOM = 0xFF1B1E22; // 面板渐变底部
    static final int SECTION = 0xFF252930;      // 分组 / 卡片底
    static final int FIELD = 0xFF121417;        // 输入框底
    static final int BORDER = 0xFF343941;       // 边框
    static final int ACCENT = 0xFF4A9CFF;       // 主色（PC 端同款蓝）
    static final int ACCENT_STRONG = 0xFF2E7CE0;// 主色深
    static final int ACCENT_END = 0xFF2E7CE0;   // 兼容旧名：不再用紫蓝渐变，与主色深相同
    static final int ACCENT_SOFT = 0xFF9CC6F5;  // 浅主色（提示文字 / 次级高亮）
    static final int TEXT = 0xFFE3E7EC;         // 正文
    static final int TEXT_DIM = 0xFF9AA1AC;     // 次要文字
    static final int VALUE = 0xFF7EDEB0;        // 数值（薄荷绿）
    static final int WARN = 0xFFF0B26B;         // 警告（琥珀）
    static final int BAD = 0xFFE87A7A;          // 错误（砖红）
    static final int LINE = 0xFF2A2E35;         // 分隔线
    static final int HINT = 0xFF767D88;         // 提示

    private UiKit() {}

    /** 整窗背景：很轻的炭灰纵向过渡。 */
    static GradientDrawable windowBg() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{WINDOW_TOP, WINDOW_BOTTOM});
    }

    /** 顶栏 / 底栏背景：比内容区稍亮一点的灰。 */
    static GradientDrawable barBg() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{BAR_TOP, BAR_BOTTOM});
    }

    /** 面板 / 卡片背景：扁平灰底 + 细边框。 */
    static GradientDrawable panelBg(Context c, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(PANEL);
        d.setCornerRadius(dpf(c, radiusDp));
        d.setStroke(Math.max(1, dp(c, 1)), BORDER);
        return d;
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    static GradientDrawable roundRect(int fill, float radiusPx, int strokePx, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    static StateListDrawable buttonBg(Context c, boolean primary) {
        float r = dpf(c, 7);
        int sw = Math.max(1, dp(c, 1));
        int fsw = Math.max(3, Math.round(dpf(c, 1.5f)));
        GradientDrawable focused, normal;
        if (primary) {
            // 主按钮：实色蓝；聚焦时提亮 + 浅色描边
            focused = roundRect(0xFF5BA8FF, r, fsw, 0xFFD6E8FF);
            normal = roundRect(ACCENT_STRONG, r, sw, ACCENT_STRONG);
        } else {
            // 次按钮：炭灰实色 + 细边；聚焦时提亮 + 主色描边
            focused = roundRect(0xFF343A43, r, fsw, ACCENT);
            normal = roundRect(0xFF262A30, r, sw, 0xFF3A3F47);
        }
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_focused}, focused);
        sl.addState(new int[]{android.R.attr.state_selected}, focused);
        sl.addState(new int[]{android.R.attr.state_pressed}, focused);
        sl.addState(new int[]{}, normal);
        return sl;
    }

    static Button button(Context c, String text, boolean primary) {
        Button b = new Button(c);
        b.setText(Lang.tr(text));
        b.setTextColor(primary ? 0xFFF5F8FC : TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        // 不能加 setFocusableInTouchMode(true)：那样第一次点按钮只会拿焦点、不触发点击（要再点一次才响应）
        b.setFocusable(true);
        b.setBackground(buttonBg(c, primary));
        b.setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8));
        b.setMinimumHeight(dp(c, 40));
        b.setMinHeight(dp(c, 40));
        b.setMinimumWidth(dp(c, 64));
        b.setStateListAnimator(null);
        return b;
    }

    /** 无背景的纯文字小按钮（例如「刷新」）。 */
    static Button smallButton(Context c, String text) {
        Button b = button(c, text, false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        b.setMinimumHeight(dp(c, 36));
        b.setMinHeight(dp(c, 36));
        b.setMinimumWidth(dp(c, 56));
        return b;
    }

    static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        // 文字工厂统一过一遍双语表（表里没有的原样显示中文）
        t.setText(s instanceof String ? Lang.tr((String) s) : s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.22f);
        return t;
    }

    /** MuMuLink LOGO（res/drawable/logo.png，256px 方图）：首页标题和设置页「关于」用。 */
    static ImageView logo(Context c, int sizeDp) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(R.drawable.logo);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("MuMuLink");
        int px = dp(c, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return iv;
    }

    static TextView sectionLabel(Context c, String title) {
        TextView t = text(c, title, 13.5f, ACCENT, true);
        t.setPadding(dp(c, 12), 0, 0, dp(c, 5));
        t.setBackground(new SectionBarDrawable(c));
        return t;
    }

    /** 分组标题背景装饰：左侧 3dp 主题色竖条 + 底部细分隔线（对应 PC 端 SectionLabel）。 */
    private static final class SectionBarDrawable extends android.graphics.drawable.Drawable {
        private final float barW, barH, left, lineStart;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        SectionBarDrawable(Context c) {
            barW = dpf(c, 3);
            barH = dpf(c, 13);
            left = dpf(c, 2);
            lineStart = dpf(c, 10);
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            paint.setColor(ACCENT);
            canvas.drawRect(b.left + left, b.top + (b.height() - barH) / 2,
                    b.left + left + barW, b.top + (b.height() + barH) / 2, paint);
            paint.setColor(0x3C000000 | (LINE & 0xFFFFFF));
            paint.setStrokeWidth(1f);
            canvas.drawLine(b.left + lineStart, b.bottom - 1, b.right, b.bottom - 1, paint);
        }

        @Override
        public void setAlpha(int alpha) { }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) { }

        @Override
        public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    static LinearLayout.LayoutParams lpMargins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    static int gravityCenter() {
        return Gravity.CENTER;
    }
}
