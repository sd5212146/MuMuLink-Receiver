package com.mumulink.receiver;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 使用说明页：正文随包打进 assets（help-zh.txt / help-en.txt，内容与仓库 README 对齐），
 * 按行渲染成「小标题 / 项目符号 / 提示 / 正文」，不引 WebView 也不引 Markdown 库。
 * 语言跟着 {@link Lang} 走：切了语言再进这一页就是另一份文本。遥控器上下键也能滚动。
 */
final class HelpPage extends FrameLayout {

    interface Listener {
        void onCloseRequested();
    }

    private final Context ctx;
    private final Listener listener;
    private final ScrollView scroll;

    HelpPage(Context c, Listener l) {
        super(c);
        this.ctx = c;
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
        View logo = UiKit.logo(c, 24);
        LinearLayout.LayoutParams llp = UiKit.lp(UiKit.dp(c, 24), UiKit.dp(c, 24));
        llp.rightMargin = UiKit.dp(c, 9);
        top.addView(logo, llp);
        top.addView(UiKit.text(c, "使用说明", 17.5f, UiKit.TEXT, true));
        top.addView(UiKit.text(c, "  " + Lang.tr("第一次用先看这里 · 离线可看"), 11.5f,
                UiKit.TEXT_DIM, false));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(c, 50)));
        root.addView(divider(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, UiKit.dp(c, 1))));

        // ---- 正文 ----
        scroll = new ScrollView(c);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        // 遥控器没有鼠标滚轮：让滚动容器能吃焦点，上下键在 dispatchKeyEvent 里翻页
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(false);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int padH = UiKit.dp(c, 18);
        body.setPadding(padH, UiKit.dp(c, 10), padH, UiKit.dp(c, 18));
        scroll.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        render(body, loadText());

        // 结尾补一行版本信息（截图反馈问题时能一眼对上版本）
        TextView foot = raw(c, 11f, UiKit.HINT);
        foot.setText(Lang.f("MuMuLink 接收端 {0} · 本说明随安装包一起打进 App，断网也能看", appVersion()));
        LinearLayout.LayoutParams flp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(c, 16);
        body.addView(foot, flp);

        // ---- 底栏 ----
        root.addView(divider(c), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, UiKit.dp(c, 1))));
        LinearLayout bottom = new LinearLayout(c);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        bottom.setBackground(UiKit.barBg());
        bottom.setPadding(UiKit.dp(c, 16), 0, UiKit.dp(c, 16), 0);
        Button btnClose = UiKit.button(c, "返回", true);
        bottom.addView(btnClose);
        root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(c, 58)));
        btnClose.setOnClickListener(v -> {
            if (listener != null) listener.onCloseRequested();
        });
    }

    /** 打开前调一下：语言可能变了，按当前语言重新读一遍正文。 */
    void refresh() {
        LinearLayout body = (LinearLayout) scroll.getChildAt(0);
        // 第一个控件之前没有东西，直接全清重建（结尾那行版本也一并重建）
        body.removeAllViews();
        render(body, loadText());
        TextView foot = raw(ctx, 11f, UiKit.HINT);
        foot.setText(Lang.f("MuMuLink 接收端 {0} · 本说明随安装包一起打进 App，断网也能看", appVersion()));
        LinearLayout.LayoutParams flp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(ctx, 16);
        body.addView(foot, flp);
        scroll.fullScroll(View.FOCUS_UP);
    }

    /**
     * 遥控器方向键 / 翻页键：滚正文。Android 的按键只沿焦点链分发，本页拿不到焦点，
     * 所以由 {@code MainActivity.dispatchKeyEvent} 显式转进来（返回键不在这拦，照旧关页面）。
     * 返回 true 表示已消费；抬起事件也吞掉，免得漏到底下画面触发隐藏 HUD。
     */
    boolean handleKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        if (kc != KeyEvent.KEYCODE_DPAD_DOWN && kc != KeyEvent.KEYCODE_DPAD_UP
                && kc != KeyEvent.KEYCODE_PAGE_DOWN && kc != KeyEvent.KEYCODE_PAGE_UP) {
            return false;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int step = (int) (scroll.getHeight() * 0.8f);
        if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            scroll.smoothScrollBy(0, step);
        } else if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            scroll.smoothScrollBy(0, -step);
        } else if (kc == KeyEvent.KEYCODE_PAGE_DOWN) {
            scroll.pageScroll(View.FOCUS_DOWN);
        } else {
            scroll.pageScroll(View.FOCUS_UP);
        }
        return true;
    }

    // ================= 文本读取与渲染 =================

    /** 读 assets 里对应语言的那份；读不到就退回中文，再读不到返回空串（页面只会显得短，不会崩）。 */
    private String loadText() {
        String name = Lang.isEn() ? "help-en.txt" : "help-zh.txt";
        String s = readAsset(name);
        if (s == null || s.trim().isEmpty()) s = readAsset("help-zh.txt");
        return s == null ? "" : s;
    }

    private String readAsset(String name) {
        AssetManager am = ctx.getAssets();
        try (InputStream in = am.open(name);
             BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 行首标记就是排版指令（改文案只要动 assets 里的 txt，不用改代码）：
     * 「## 」小标题、「- 」项目符号、「> 」提示语、空行留白，其余按正文。
     */
    private void render(LinearLayout body, String text) {
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                View gap = new View(ctx);
                body.addView(gap, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 6)));
                continue;
            }
            View v;
            LinearLayout.LayoutParams lp;
            if (line.startsWith("## ")) {
                TextView t = UiKit.sectionLabel(ctx, line.substring(3).trim());
                lp = UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, UiKit.dp(ctx, 10), 0, 0);
                v = t;
            } else if (line.startsWith("- ")) {
                TextView t = raw(ctx, 12.5f, UiKit.TEXT);
                t.setText("•  " + line.substring(2).trim());
                lp = UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(ctx, 4), 0, 0, 0);
                v = t;
            } else if (line.startsWith("> ")) {
                TextView t = raw(ctx, 12f, UiKit.ACCENT_SOFT);
                t.setText(line.substring(2).trim());
                t.setBackground(UiKit.roundRect(0xFF20242A, UiKit.dpf(ctx, 8),
                        Math.max(1, UiKit.dp(ctx, 1)), UiKit.LINE));
                t.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 8), UiKit.dp(ctx, 12), UiKit.dp(ctx, 8));
                lp = UiKit.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 2));
                v = t;
            } else {
                TextView t = raw(ctx, 13f, UiKit.TEXT);
                t.setText(line);
                lp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                v = t;
            }
            body.addView(v, lp);
        }
    }

    /** 正文用的 TextView：不走 {@link UiKit#text} 的翻译表（assets 里已经是当前语言的那份）。 */
    private static TextView raw(Context c, float sp, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.28f);
        return t;
    }

    private String appVersion() {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** 1dp 水平细分割线。 */
    private static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(UiKit.LINE);
        return v;
    }
}
