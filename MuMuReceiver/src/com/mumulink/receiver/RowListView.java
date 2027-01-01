package com.mumulink.receiver;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 可选中列表（复刻 PC 端 AndroidConnectDialog.RowList）：
 * 深色输入框底 + 细边框；每行左侧绿色圆点 + 文字（如「设备名 (IP:端口)」），
 * 选中行主题色淡填充 + 蓝框；空列表时居中显示灰字提示；最多显示 6 行，超出可滑动。
 */
final class RowListView extends View {

    interface Listener {
        void onPick(int index);
    }

    private static final int MAX_ROWS = 6;

    private final List<String> rows = new ArrayList<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private String emptyText = "正在搜索…";
    private StaticLayout emptyLayout;
    private String emptyLayoutText = "";
    private int emptyLayoutWidth = -1;
    private int selected = -1;
    private int scrollY = 0;
    private Listener listener;

    private float downY;
    private int downScroll;
    private boolean dragging;

    RowListView(Context ctx) {
        super(ctx);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setEmptyText(String s) {
        emptyText = s == null ? "" : s;
        emptyLayout = null;
        requestLayout();
        invalidate();
    }

    /** 空列表提示：支持 \n 换行和自动折行（新手引导文案较长，要能看全）。 */
    private StaticLayout emptyLayout(int width) {
        int avail = Math.max(UiKit.dp(getContext(), 80), width - UiKit.dp(getContext(), 24));
        String s = Lang.tr(emptyText);
        if (emptyLayout != null && avail == emptyLayoutWidth && s.equals(emptyLayoutText)) {
            return emptyLayout;
        }
        textPaint.setTextSize(emptyTextSize());
        textPaint.setColor(0xFFB4BCC7);
        emptyLayout = StaticLayout.Builder.obtain(s, 0, s.length(), textPaint, avail)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0, 1.28f)
                .setIncludePad(false)
                .build();
        emptyLayoutText = s;
        emptyLayoutWidth = avail;
        return emptyLayout;
    }

    private float emptyTextSize() {
        return 12.5f * getResources().getDisplayMetrics().scaledDensity;
    }

    void setRows(List<String> list) {
        rows.clear();
        if (list != null) rows.addAll(list);
        if (rows.isEmpty()) {
            selected = -1;
        } else if (selected >= rows.size()) {
            selected = rows.size() - 1;
        }
        int maxScroll = Math.max(0, Math.round(rows.size() * rowH() + 2 * pad()) - getHeight());
        if (scrollY > maxScroll) scrollY = maxScroll;
        if (scrollY < 0) scrollY = 0;
        requestLayout();
        invalidate();
    }

    int getSelectedIndex() {
        return selected;
    }

    void setSelectedIndex(int idx) {
        selected = (idx >= 0 && idx < rows.size()) ? idx : -1;
        ensureVisible();
        invalidate();
    }

    String getSelectedRow() {
        return (selected >= 0 && selected < rows.size()) ? rows.get(selected) : null;
    }

    private float rowH() {
        return UiKit.dpf(getContext(), 38);
    }

    private float pad() {
        return UiKit.dpf(getContext(), 4);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        float rh = rowH(), pd = pad();
        int contentH;
        int maxH = Math.round(MAX_ROWS * rh + pd * 2);
        int h;
        if (rows.isEmpty()) {
            int padY = UiKit.dp(getContext(), 14);
            contentH = emptyLayout(w).getHeight() + padY * 2;
            h = Math.max(UiKit.dp(getContext(), 44), Math.min(contentH, maxH));
        } else {
            contentH = Math.round(rows.size() * rh + pd * 2);
            h = Math.min(contentH, maxH);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float radius = 6 * d;
        int w = getWidth(), h = getHeight();

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(UiKit.FIELD);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, radius, radius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, 1.5f * d));
        paint.setColor(isFocused() ? UiKit.ACCENT : UiKit.LINE);
        rect.set(paint.getStrokeWidth() / 2, paint.getStrokeWidth() / 2,
                w - paint.getStrokeWidth() / 2, h - paint.getStrokeWidth() / 2);
        canvas.drawRoundRect(rect, radius, radius, paint);

        if (rows.isEmpty()) {
            StaticLayout lay = emptyLayout(w);
            int inset = UiKit.dp(getContext(), 12);
            float ty = (h - lay.getHeight()) / 2f;
            canvas.save();
            canvas.translate(inset, Math.max(0f, ty));
            lay.draw(canvas);
            canvas.restore();
            return;
        }

        canvas.save();
        canvas.clipRect(0, pad() * 0.5f, w, h - pad() * 0.5f);

        float rh = rowH(), pd = pad();
        float ts = 14f * getResources().getDisplayMetrics().scaledDensity;
        textPaint.setTextSize(ts);
        int first = Math.max(0, (int) ((scrollY - pd) / rh));
        int last = Math.min(rows.size() - 1, (int) ((scrollY + h - pd) / rh));
        for (int i = first; i <= last; i++) {
            float top = pd + i * rh - scrollY;
            float mid = top + rh / 2f;
            if (i == selected) {
                float inset = 2 * d;
                rect.set(inset, top + 1 * d, w - inset, top + rh - 1 * d);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x334A9CFF);
                canvas.drawRoundRect(rect, 5 * d, 5 * d, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 1.5f * d));
                paint.setColor(0xCC4A9CFF);
                canvas.drawRoundRect(rect, 5 * d, 5 * d, paint);
            }
            // 绿点
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(UiKit.VALUE);
            canvas.drawCircle(14 * d, mid, 4 * d, paint);
            // 文字
            textPaint.setColor(i == selected ? 0xFFFFFFFF : UiKit.TEXT);
            float tx = 26 * d;
            float maxW = w - tx - 12 * d;
            CharSequence out = rows.get(i);
            if (textPaint.measureText(out, 0, out.length()) > maxW) {
                out = TextUtils.ellipsize(out, textPaint, maxW, TextUtils.TruncateAt.END);
            }
            canvas.drawText(out, 0, out.length(), tx, mid + ts * 0.36f, textPaint);
        }
        canvas.restore();

        // 滚动条（内容超过 6 行时）
        float totalH = rows.size() * rh + pd * 2;
        if (totalH > h + 0.5f) {
            float barW = 4 * d;
            float trackH = h - 8 * d;
            float thumbH = Math.max(20 * d, trackH * h / totalH);
            float maxScroll = totalH - h;
            float thumbY = 4 * d + (trackH - thumbH) * (scrollY / maxScroll);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x669AA1AC);
            int sx = (int) (w - 6 * d);
            rect.set(sx, thumbY, sx + barW, thumbY + thumbH);
            canvas.drawRoundRect(rect, barW / 2, barW / 2, paint);
        }
    }

    private int indexAt(float y) {
        if (rows.isEmpty()) return -1;
        float rel = y + scrollY - pad();
        if (rel < 0) return -1;
        int idx = (int) (rel / rowH());
        return (idx >= 0 && idx < rows.size()) ? idx : -1;
    }

    private void ensureVisible() {
        if (selected < 0) return;
        float rh = rowH(), pd = pad();
        float top = pd + selected * rh;
        float bottom = top + rh;
        int h = getHeight();
        if (top - scrollY < pd) scrollY = (int) (top - pd);
        if (bottom - scrollY > h - pd) scrollY = (int) (bottom - h + pd);
        if (scrollY < 0) scrollY = 0;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                downScroll = scrollY;
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                requestFocus();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - downY;
                if (!dragging && Math.abs(dy) > 12 * getResources().getDisplayMetrics().density) {
                    dragging = true;
                }
                if (dragging) {
                    float totalH = rows.size() * rowH() + 2 * pad();
                    int maxScroll = Math.max(0, Math.round(totalH - getHeight()));
                    if (maxScroll > 0) {
                        scrollY = Math.max(0, Math.min(maxScroll, downScroll - (int) dy));
                        invalidate();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    int idx = indexAt(e.getY());
                    if (idx >= 0) {
                        selected = idx;
                        invalidate();
                        if (listener != null) listener.onPick(idx);
                    }
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!rows.isEmpty()) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                selected = Math.min(rows.size() - 1, selected < 0 ? 0 : selected + 1);
                ensureVisible();
                invalidate();
                if (listener != null) listener.onPick(selected);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                selected = Math.max(0, selected < 0 ? 0 : selected - 1);
                ensureVisible();
                invalidate();
                if (listener != null) listener.onPick(selected);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (selected >= 0 && listener != null) listener.onPick(selected);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }
}
