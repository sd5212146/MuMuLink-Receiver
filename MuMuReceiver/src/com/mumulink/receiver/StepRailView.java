package com.mumulink.receiver;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * 连接引导顶部步骤条（复刻 PC 端 AndroidGuide.CodeStepRail，并加了自动翻页倒计时）：
 * 左侧「掌机端 / 本机 / 电脑端」小胶囊 + 一排进度圆点（已完成实心蓝、当前白心蓝环 + 倒计时环、
 * 未完成空心）+ 右侧「第 n / N 步 · 3 秒后翻页」+ 底部一条细进度条（填满就自动翻到下一步）。
 */
final class StepRailView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int step = 1, total = 1;
    private boolean deviceSide;
    private String pillText = "";
    private float progress = 0f;
    private int remainSec = -1;

    StepRailView(Context ctx) {
        super(ctx);
    }

    void setStep(int index1Based, int total, boolean deviceSide, String pillText) {
        this.step = index1Based;
        this.total = Math.max(1, total);
        this.deviceSide = deviceSide;
        this.pillText = pillText == null ? "" : Lang.tr(pillText);
        invalidate();
    }

    /** p：当前步已过去的比例（0~1）；remainSec：还剩几秒翻页（<0 不显示秒数）。 */
    void setProgress(float p, int remainSec) {
        float np = Math.max(0f, Math.min(1f, p));
        if (Math.abs(np - progress) < 0.002f && remainSec == this.remainSec) return;
        progress = np;
        this.remainSec = remainSec;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, UiKit.dp(getContext(), 34));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        float h = getHeight();
        float barH = 3 * d;
        float barY = h - barH * 2;
        float cy = barY / 2f;

        // ---- 左侧胶囊 ----
        float x = UiKit.dpf(getContext(), 2);
        if (pillText.length() > 0) {
            float ts = 12f * sd;
            paint.setTextSize(ts);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.LEFT);
            float tw = paint.measureText(pillText);
            float padX = 10 * d;
            float ph = 22 * d;
            float pw = tw + padX * 2;
            rect.set(x, cy - ph / 2, x + pw, cy + ph / 2);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(deviceSide ? 0xFF24364D : 0xFF2B2F36);
            canvas.drawRoundRect(rect, ph / 2, ph / 2, paint);
            paint.setColor(deviceSide ? UiKit.ACCENT_SOFT : 0xFFB6BCC6);
            canvas.drawText(pillText, x + padX, cy + ts * 0.36f, paint);
            x += pw + 12 * d;
        }

        // ---- 进度圆点（当前圆点外面一圈倒计时环） ----
        float dotR = 3.6f * d;
        float gap = 18 * d;
        float ringR = dotR + 4.2f * d;
        for (int i = 0; i < total; i++) {
            float cx = x + ringR + i * gap;
            if (i < step - 1) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(UiKit.ACCENT);
                canvas.drawCircle(cx, cy, dotR, paint);
            } else if (i == step - 1) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.6f * d);
                paint.setColor(0xFF3A3F47);
                canvas.drawCircle(cx, cy, ringR, paint);
                if (progress > 0.001f) {
                    paint.setColor(UiKit.ACCENT);
                    rect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
                    canvas.drawArc(rect, -90, 360f * progress, false, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx, cy, dotR - 1.1f * d, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f * d);
                paint.setColor(UiKit.BORDER);
                canvas.drawCircle(cx, cy, dotR, paint);
            }
        }

        // ---- 右侧「第 n / N 步 · 几秒后翻页」（放不下就缩短，再放不下就不画） ----
        float ts = 11.5f * sd;
        paint.setTextSize(ts);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(UiKit.TEXT_DIM);
        paint.setTextAlign(Paint.Align.RIGHT);
        float tx = getWidth() - UiKit.dpf(getContext(), 2);
        float dotsEnd = x + (total - 1) * gap + ringR * 2;
        String head = Lang.f("第 {0} / {1} 步", step, total);
        String[] candidates = remainSec > 0
                ? new String[]{Lang.f("第 {0} / {1} 步 · {2} 秒后翻页", step, total, remainSec),
                               Lang.f("第 {0} / {1} 步 · {2} 秒", step, total, remainSec), head}
                : new String[]{head};
        for (String s : candidates) {
            if (tx - paint.measureText(s) > dotsEnd + 8 * d) {
                canvas.drawText(s, tx, cy + ts * 0.36f, paint);
                break;
            }
        }
        paint.setTextAlign(Paint.Align.LEFT);

        // ---- 底部倒计时进度条（从左往右填满就翻页） ----
        float trackL = UiKit.dpf(getContext(), 2);
        float trackR = getWidth() - UiKit.dpf(getContext(), 2);
        rect.set(trackL, barY, trackR, barY + barH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x552A2E35);
        canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
        if (progress > 0f) {
            float fw = Math.max(barH, (trackR - trackL) * progress);
            rect.set(trackL, barY, trackL + fw, barY + barH);
            paint.setColor(UiKit.ACCENT);
            canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
        }
        paint.setStrokeWidth(1f);
    }
}
