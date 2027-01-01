package com.mumulink.receiver;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import java.util.Locale;

/**
 * 性能 HUD（复刻 PC 端 Theme.HudPanel）：
 * 三栏主指标（帧率 / 延迟 / 码率，颜色分级 绿=正常 黄=注意 红=偏高）
 * + 分隔线 + 四行细节（分辨率/解码/上屏/峰值、音缓冲/丢包、补帧超分状态、画面参数）
 * + 最近 60 次延迟的迷你曲线。整块自绘，按 450px 设计稿等比缩放。
 */
final class HudView extends View {

    // 与 UiKit 一致的配色（单色蓝 + 薄荷绿数值，炭灰底）
    private static final int C_ACCENT = 0xFF4A9CFF;     // 主色
    private static final int C_TEXT_DIM = 0xFF9AA1AC;   // 次要文字
    private static final int C_VALUE = 0xFF7EDEB0;      // 正常（薄荷绿）
    private static final int C_WARN = 0xFFF0B26B;       // 注意（琥珀）
    private static final int C_BAD = 0xFFE87A7A;        // 偏高（砖红）
    private static final int C_LINE = 0xFF2A2E35;       // 分隔线

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curvePath = new Path();
    private final RectF box = new RectF();

    private double fps, lat = -1, latMax, dec = -1, ren, mbps, outFps;
    private int srcFps;
    private int dropped, audioMs, srcW, srcH;
    private String fgInfo = "", cfgInfo = "";
    private final double[] hist = new double[60];
    private int histCount, histPos;

    HudView(Context ctx) {
        super(ctx);
        valuePaint.setTypeface(Typeface.DEFAULT_BOLD);
        curvePaint.setStyle(Paint.Style.STROKE);
        curvePaint.setStrokeCap(Paint.Cap.ROUND);
        curvePaint.setStrokeJoin(Paint.Join.ROUND);
        setWillNotDraw(false);
    }

    /** 每秒一次（主线程调用）。outFps = 屏幕上真正出现的不同画面数（源 + 补帧）。 */
    void setData(Player.Stats st, int w, int h, String fg, String cfg, double outFps) {
        if (st != null) {
            fps = st.fps;
            lat = st.lat;
            latMax = st.latMax;
            dec = st.dec;
            ren = st.ren;
            mbps = st.mbps;
            dropped = st.dropped;
            audioMs = st.audioMs;
            if (lat >= 0) {
                hist[histPos] = lat;
                histPos = (histPos + 1) % hist.length;
                if (histCount < hist.length) histCount++;
            }
        }
        srcW = w;
        srcH = h;
        this.outFps = outFps;
        srcFps = (int) Math.round(fps);
        fgInfo = fg == null ? "" : fg;
        cfgInfo = cfg == null ? "" : cfg;
        invalidate();
    }

    void clearHistory() {
        histCount = 0;
        histPos = 0;
        fps = 0;
        lat = -1;
        latMax = 0;
        dec = -1;
        ren = 0;
        mbps = 0;
        dropped = 0;
        audioMs = 0;
        invalidate();
    }

    private float scale() {
        return Math.max(0.5f, getWidth() / (float) 450);
    }

    private float rowH() {
        float s = scale();
        smallPaint.setTextSize(11.5f * s);
        Paint.FontMetrics fm = smallPaint.getFontMetrics();
        return (fm.descent - fm.ascent) + 3 * s;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (w <= 0) w = 360;
        float s = w / 450f;
        float rh = 11.5f * s * 1.15f + 3 * s; // 粗略行高（与 onDraw 中一致按实测）
        Paint p = new Paint();
        p.setTextSize(11.5f * s);
        Paint.FontMetrics fm = p.getFontMetrics();
        rh = (fm.descent - fm.ascent) + 3 * s;
        float curveY = 56 * s + 4 * rh + 4 * s;
        int h = Math.round(curveY + 13 * s + 7 * s);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float s = scale();
        int w = getWidth(), h = getHeight();
        float r = 8 * s;

        // 整块深色底（约 72% 不透明，中性灰）+ 细边框
        bgPaint.setColor((184 << 24) | 0x141619);
        box.set(0, 0, w, h);
        canvas.drawRoundRect(box, r, r, bgPaint);
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(Math.max(1f, s));
        edgePaint.setColor((90 << 24) | (C_LINE & 0xFFFFFF));
        canvas.drawRoundRect(new RectF(Math.max(1f, s), Math.max(1f, s), w - Math.max(1f, s), h - Math.max(1f, s)), r, r, edgePaint);

        int fpsColor = fps >= 55 ? C_VALUE : fps >= 30 ? C_WARN : C_BAD;
        // 左上主指标用输出帧率（否则开了补帧也永远显示源帧率，看着像没生效）
        double shownFps = outFps > 0 ? outFps : fps;
        int outColor = shownFps >= 55 ? C_VALUE : shownFps >= 30 ? C_WARN : C_BAD;
        int latColor = lat < 0 ? C_TEXT_DIM : (lat <= 80 ? C_VALUE : lat <= 200 ? C_WARN : C_BAD);

        // 三栏主指标
        float labelSize = 11f * s;
        float valueSize = 22f * s;
        float unitSize = 12f * s;
        labelPaint.setTextSize(labelSize);
        labelPaint.setColor(C_TEXT_DIM);
        valuePaint.setTextSize(valueSize);
        unitPaint.setTextSize(unitSize);
        unitPaint.setColor(C_TEXT_DIM);

        float colW = (w - 20 * s) / 3f;
        metric(canvas, s, 12 * s, 8 * s, "帧率", fmt("%.0f", shownFps), "", outColor);
        metric(canvas, s, 12 * s + colW, 8 * s, "延迟", lat < 0 ? "--" : fmt("%.1f", lat), "ms", latColor);
        metric(canvas, s, 12 * s + colW * 2, 8 * s, "码率", fmt("%.1f", mbps), "Mbps",
                mbps > 0 ? C_VALUE : C_TEXT_DIM);

        // 分隔线
        linePaint.setStrokeWidth(Math.max(1f, s));
        linePaint.setColor((70 << 24) | (C_LINE & 0xFFFFFF));
        canvas.drawLine(12 * s, 51 * s, w - 12 * s, 51 * s, linePaint);

        // 细节四行
        float rh = rowH();
        smallPaint.setTextSize(11.5f * s);
        Paint.FontMetrics fm = smallPaint.getFontMetrics();
        float base0 = (fm.descent - fm.ascent) * 0.82f;
        float maxW = w - 24 * s;
        row(canvas, 12 * s, 56 * s + 0 * rh + base0, maxW,
                fmt("源 %d  %d×%d  解码 %sms  上屏 %sms  峰值 %sms",
                        srcFps, srcW, srcH, dec < 0 ? "-" : fmt("%.1f", dec), fmt("%.1f", ren),
                        fmt("%.0f", latMax)), C_TEXT_DIM);
        row(canvas, 12 * s, 56 * s + 1 * rh + base0, maxW,
                fmt("音缓冲 %dms  丢包 %d", audioMs, dropped), C_TEXT_DIM);
        row(canvas, 12 * s, 56 * s + 2 * rh + base0, maxW, fgInfo, C_ACCENT);
        row(canvas, 12 * s, 56 * s + 3 * rh + base0, maxW, cfgInfo, C_TEXT_DIM);

        // 最近 60 次延迟的迷你曲线
        float curveY = 56 * s + 4 * rh + 4 * s;
        float plotH = 11 * s;
        float plotL = 12 * s, plotW = w - 24 * s;
        if (histCount >= 2) {
            double max = 20;
            for (int i = 0; i < histCount; i++) if (hist[i] > max) max = hist[i];
            curvePath.reset();
            // 从最旧的样本开始，按时间顺序铺满整条宽度
            int start = histCount < hist.length ? 0 : histPos;
            for (int i = 0; i < histCount; i++) {
                double v = hist[(start + i) % hist.length];
                float x = plotL + plotW * i / 59f;
                float y = curveY + plotH - (float) (v / max * plotH);
                if (y < curveY) y = curveY;
                if (y > curveY + plotH) y = curveY + plotH;
                if (i == 0) curvePath.moveTo(x, y);
                else curvePath.lineTo(x, y);
            }
            curvePaint.setColor(latColor);
            curvePaint.setStrokeWidth(Math.max(1.3f, 1.3f * s));
            canvas.drawPath(curvePath, curvePaint);
        }
    }

    private void metric(Canvas c, float s, float x, float y, String label, String value,
                        String unit, int color) {
        c.drawText(Lang.tr(label), x, y + labelPaint.getTextSize() * 0.95f, labelPaint);
        valuePaint.setColor(color);
        float valBase = y + 12 * s + valuePaint.getTextSize() * 0.86f;
        c.drawText(value, x, valBase, valuePaint);
        if (unit.length() > 0) {
            float vw = valuePaint.measureText(value);
            c.drawText(unit, x + vw + 2 * s, y + 25 * s + unitPaint.getTextSize() * 0.9f, unitPaint);
        }
    }

    private void row(Canvas c, float x, float baseline, float maxW, String text, int color) {
        if (text == null || text.isEmpty()) return;
        smallPaint.setColor(color);
        CharSequence out = text;
        if (smallPaint.measureText(text) > maxW) {
            TextPaint tp = new TextPaint(smallPaint);
            out = TextUtils.ellipsize(text, tp, maxW, TextUtils.TruncateAt.END);
        }
        c.drawText(out, 0, out.length(), x, baseline, smallPaint);
    }

    private static String fmt(String f, Object... args) {
        // 格式串也过一遍双语表（中英两边占位符一致）
        return String.format(Locale.US, Lang.tr(f), args);
    }
}
