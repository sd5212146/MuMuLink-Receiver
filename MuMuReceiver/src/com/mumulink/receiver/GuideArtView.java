package com.mumulink.receiver;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/**
 * 连接引导示意图（对应 PC 端 SwitchGuideArt）：全部 Canvas 手绘，
 * 430×264 设计稿按视图宽度等比缩放。
 * 风格照 PC 端：机身竖向渐变 + 地面阴影 + 亮屏里的假游戏画面（蓝天/太阳/云/山/草地）+ 玻璃反光斜带，
 * 设备有摇杆、十字键、彩色按键和肩键，不再是一块块纯色色块。
 * phase（0~1，和引导倒计时同步）驱动轻微的呼吸/流动光点。
 */
final class GuideArtView extends View {

    static final int K_USB = 0;        // 掌机 + 电脑 + 数据线（用电脑开通无线调试）
    static final int K_WIRELESS = 1;   // 掌机已开无线调试
    static final int K_WIFI = 2;       // 两台连同一个 Wi-Fi
    static final int K_PICK = 3;       // 本机列表里点掌机
    static final int K_CONNECTED = 4;  // 连上了，画面和声音都过来了
    static final int K_PC_LINK = 5;    // 电脑投送：电脑先连好掌机 / Switch
    static final int K_PICK_PC = 6;    // 电脑投送：本机列表里点电脑
    static final int K_ALLOW = 7;      // 首次连接：掌机上的「允许 USB 调试吗？」

    private static final float DW = 430f, DH = 264f;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final PathMeasure pm = new PathMeasure();
    private final float[] pos = new float[2];
    private int kind = K_USB;
    private float phase = 0f;

    GuideArtView(Context ctx) {
        super(ctx);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
    }

    void setKind(int kind) {
        if (this.kind == kind) return;
        this.kind = kind;
        phase = 0f;
        invalidate();
    }

    void setPhase(float p) {
        p = Math.max(0f, Math.min(1f, p));
        if (Math.abs(p - phase) < 0.004f) return;
        phase = p;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = Math.round(w * DH / DW);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        if (w <= 0) return;
        float k = w / DW;
        float h = w * DH / DW;

        // 圆角面板底：竖向渐变 + 细描边
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF2C323C, 0xFF191D23, Shader.TileMode.CLAMP));
        r.set(0, 0, w, h);
        canvas.drawRoundRect(r, 10 * k, 10 * k, p);
        p.setShader(null);
        float sw = Math.max(1f, 1.4f * k);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setColor(0xFF3A4049);
        r.set(sw / 2, sw / 2, w - sw / 2, h - sw / 2);
        canvas.drawRoundRect(r, 10 * k, 10 * k, p);

        canvas.save();
        canvas.scale(k, k);
        // 圆角裁切（设计坐标下做）
        path.reset();
        r.set(1, 1, DW - 1, DH - 1);
        path.addRoundRect(r, 10, 10, Path.Direction.CW);
        canvas.clipPath(path);
        // 背景左上角一点主题色光晕，别太素
        glow(canvas, 64, 12, 170, 0x1E4A9CFF);
        glow(canvas, 372, 250, 150, 0x142E7CE0);

        switch (kind) {
            case K_USB:       drawUsb(canvas); break;
            case K_WIRELESS:  drawWireless(canvas); break;
            case K_WIFI:      drawWifiPair(canvas); break;
            case K_PICK:      drawPick(canvas); break;
            case K_CONNECTED: drawConnected(canvas); break;
            case K_PC_LINK:   drawPcLink(canvas); break;
            case K_PICK_PC:   drawPickPc(canvas); break;
            case K_ALLOW:     drawAllow(canvas); break;
            default:          drawWifiPair(canvas); break;
        }
        canvas.restore();
    }

    // ================= 各步骤插画 =================

    /** 用数据线把掌机连到电脑，让电脑 MuMuLink 帮掌机开一次无线调试。 */
    private void drawUsb(Canvas c) {
        handheld(c, 106, 142, 186, 90);
        pc(c, 308, 122, 152, 102);

        // 数据线：掌机右侧 → 电脑左下（下面垫一层黑色描边当阴影）
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        path.moveTo(197, 156);
        path.cubicTo(208, 194, 222, 196, 238, 160);
        c.save();
        c.translate(0, 2.6f);
        p.setStrokeWidth(6.8f);
        p.setColor(0x66000000);
        c.drawPath(path, p);
        c.restore();
        p.setStrokeWidth(4.4f);
        p.setColor(UiKit.ACCENT);
        c.drawPath(path, p);
        p.setStrokeWidth(1.5f);
        p.setColor(0x59FFFFFF);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT);

        // 线两头的插头
        fillRR(c, 190, 148, 17, 16, 4.5f, 0xFFB9C2D0);
        fillRR(c, 193.5f, 151.5f, 10, 9, 2.5f, 0xFF77818F);
        fillRR(c, 232, 148, 16, 16, 4.5f, 0xFFB9C2D0);
        fillRR(c, 235.5f, 151.5f, 9, 9, 2.5f, 0xFF77818F);

        flowDot(c, path, phase, 0xFFFFFFFF);
        label(c, "用数据线把掌机连到电脑", 215, 248, 0xFFC8D0DC, 15.5f);
    }

    /** 掌机已经开着无线调试（没插线）。 */
    private void drawWireless(Canvas c) {
        handheld(c, 108, 150, 176, 86);
        tv(c, 322, 144, 156, 112, 0, false);
        wifi(c, 217, 90, 40, UiKit.ACCENT, true);

        // 中间橙色小闪电（表示“无线调试已打开”）
        c.save();
        c.translate(-12f, 0f);
        glow(c, 228, 148, 40, 0x55F0B26B);
        p.setStyle(Paint.Style.FILL);
        p.setColor(UiKit.WARN);
        path.reset();
        path.moveTo(236, 110);
        path.lineTo(220, 146);
        path.lineTo(232, 146);
        path.lineTo(224, 174);
        path.lineTo(250, 134);
        path.lineTo(236, 134);
        path.lineTo(248, 110);
        path.close();
        c.drawPath(path, p);
        c.restore();

        label(c, "掌机已经开着无线调试", 215, 248, 0xFFC8D0DC, 15.5f);
    }

    /** 两台设备连同一个 Wi-Fi。 */
    private void drawWifiPair(Canvas c) {
        handheld(c, 98, 154, 170, 84);
        tv(c, 322, 148, 160, 114, 0, false);
        wifi(c, 214, 76, 46, UiKit.ACCENT, true);

        // 两台设备之间的虚线 + 来回流动的光点
        path.reset();
        path.moveTo(186, 158);
        path.lineTo(238, 158);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0x994A9CFF);
        p.setPathEffect(new android.graphics.DashPathEffect(new float[]{7, 7}, (float) (phase * -14)));
        c.drawPath(path, p);
        p.setPathEffect(null);
        p.setStrokeCap(Paint.Cap.BUTT);
        flowDot(c, path, phase, 0xFFFFFFFF);
        // 两端小圆点
        p.setStyle(Paint.Style.FILL);
        p.setColor(UiKit.ACCENT);
        c.drawCircle(186, 158, 3.2f, p);
        c.drawCircle(238, 158, 3.2f, p);

        label(c, "两台设备连同一个 Wi-Fi", 215, 248, 0xFFC8D0DC, 15.5f);
    }

    /** 在本机的设备列表里点一下掌机。 */
    private void drawPick(Canvas c) {
        handheld(c, 82, 112, 152, 78);
        wifi(c, 150, 40, 20, UiKit.ACCENT, true);

        // 电视大屏放大展示列表（指尖点第一条在 tv() 里画）
        tv(c, 296, 150, 178, 128, 1, true);

        label(c, "在列表里点一下掌机", 215, 250, 0xFFC8D0DC, 15.5f);
    }

    /** 连上了：掌机的画面和声音都过来了。 */
    private void drawConnected(Canvas c) {
        handheld(c, 102, 150, 184, 88);
        tv(c, 318, 144, 162, 116, 0, false);
        wifi(c, 212, 72, 40, UiKit.ACCENT, true);

        // 右下角绿色对勾徽标
        float bx = 372, by = 176, br = 20;
        glow(c, bx, by, br * 2.1f, 0x557EDEB0);
        p.setStyle(Paint.Style.FILL);
        p.setColor(UiKit.VALUE);
        c.drawCircle(bx, by, br, p);
        p.setColor(0xFF2A3A33);
        c.drawCircle(bx, by, br - 3.5f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(4.2f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(UiKit.VALUE);
        path.reset();
        path.moveTo(bx - 8, by + 1);
        path.lineTo(bx - 2, by + 7.5f);
        path.lineTo(bx + 9, by - 6.5f);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeJoin(Paint.Join.MITER);

        label(c, "连上了，画面和声音都过来了", 215, 250, 0xFFC8D0DC, 15.5f);
    }

    /** 电脑投送：电脑上先连好掌机 / Switch。 */
    private void drawPcLink(Canvas c) {
        pc(c, 120, 122, 178, 116);
        handheld(c, 294, 184, 116, 64);
        wifi(c, 286, 96, 24, UiKit.ACCENT, true);

        // 电脑和掌机之间的连线 + 流动光点
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        path.reset();
        path.moveTo(196, 158);
        path.cubicTo(210, 176, 222, 180, 238, 182);
        c.save();
        c.translate(0, 2.2f);
        p.setStrokeWidth(5.6f);
        p.setColor(0x66000000);
        c.drawPath(path, p);
        c.restore();
        p.setStrokeWidth(3.6f);
        p.setColor(UiKit.ACCENT);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        fillRR(c, 190, 151, 14, 14, 4, 0xFFB9C2D0);
        flowDot(c, path, phase, 0xFFFFFFFF);

        label(c, "电脑先连好掌机 / Switch", 215, 250, 0xFFC8D0DC, 15.5f);
    }

    /** 电脑投送：在本机列表里点一下电脑。 */
    private void drawPickPc(Canvas c) {
        pc(c, 104, 116, 152, 104);
        wifi(c, 222, 82, 28, UiKit.ACCENT, true);

        tv(c, 296, 150, 176, 126, 1, true);

        label(c, "在列表里点一下电脑", 215, 250, 0xFFC8D0DC, 15.5f);
    }

    /** 首次连接：掌机上弹「允许 USB 调试吗？」——勾一律允许，点允许。 */
    private void drawAllow(Canvas c) {
        float x = 46, y = 36, w = 338, h = 172;
        glow(c, 215, 122, 190, 0x264A9CFF);
        // 弹窗卡片（阴影 + 渐变底 + 描边）
        shadowRR(c, x, y, w, h, 12, 4);
        vGradRR(c, x, y, w, h, 12, 0xFF3B4352, 0xFF262C37);
        strokeRR(c, x, y, w, h, 12, 1.6f, 0xFF737D90);

        // 左侧小掌机图标
        handheld(c, x + 34, y + 32, 44, 28);
        // 标题
        txt(c, "允许 USB 调试吗？", x + 64, y + 38, 16.5f, 0xFFF2F5F9, true, Paint.Align.LEFT);
        // 说明
        txt(c, "这台设备将可以完全控制你的掌机", x + 26, y + 64, 10.5f, UiKit.TEXT_DIM, false, Paint.Align.LEFT);
        // 细分隔线
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x55FFFFFF);
        c.drawRect(x + 26, y + 74, x + w - 26, y + 75.2f, p);

        // 勾选框 + 「一律允许使用这台计算机」
        float cbS = 16, cbx = x + 26, cby = y + 88;
        fillRR(c, cbx, cby, cbS, cbS, 4, UiKit.ACCENT);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.2f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(0xFFFFFFFF);
        path.reset();
        path.moveTo(cbx + 3.4f, cby + 8.2f);
        path.lineTo(cbx + 6.8f, cby + 11.6f);
        path.lineTo(cbx + 12.4f, cby + 4.8f);
        c.drawPath(path, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeJoin(Paint.Join.MITER);
        txt(c, "一律允许使用这台计算机", cbx + cbS + 8, cby + 12.5f, 12f, 0xFFE8ECF2, false, Paint.Align.LEFT);

        // 底部按钮：取消 / 允许
        float bh = 30, bw = 78, by = y + h - 16 - bh;
        float bx2 = x + w - 22 - bw;       // 允许
        float bx1 = bx2 - 10 - bw;         // 取消
        fillRR(c, bx1, by, bw, bh, 7, 0xFF2C333F);
        strokeRR(c, bx1, by, bw, bh, 7, 1.2f, 0xFF5A6474);
        txtMid(c, "取消", bx1 + bw / 2f, by + bh / 2f, 12f, 0xFFD6DCE6, true);
        fillRR(c, bx2, by, bw, bh, 7, 0xFF2E7CE0);
        strokeRR(c, bx2, by, bw, bh, 7, 1.2f, 0xFF4A9CFF);
        txtMid(c, "允许", bx2 + bw / 2f, by + bh / 2f, 12f, 0xFFFFFFFF, true);

        // 手指正点在「允许」上
        float tapX = bx2 + bw - 24, tapY = by + bh - 13;
        tapRipple(c, tapX, tapY);
        cursor(c, tapX, tapY, 1.05f);

        label(c, "第一次连接在掌机上点「允许」", 215, 248, 0xFFC8D0DC, 15.5f);
    }

    // ================= 设备图元（430×264 设计坐标） =================

    /** 掌机：两侧彩色手柄（左蓝右红）+ 中间深色机身 + 大屏假游戏画面 + 摇杆/十字键/ABXY + 肩键。 */
    private void handheld(Canvas c, float cx, float cy, float w, float h) {
        float x = cx - w / 2f, y = cy - h / 2f;
        float rad = Math.min(h * 0.40f, 22f);
        boolean tiny = h < 40f;
        groundShadow(c, cx, y + h + 3.2f, w * 0.54f, Math.max(3.4f, h * 0.10f));

        // 肩键（机身上沿露出一点，跟手柄同色系）
        float shW = w * 0.14f, shH = h * 0.12f;
        vGradRR(c, x + w * 0.10f, y - shH * 0.42f, shW, shH, shH * 0.45f, 0xFF5FA7CF, 0xFF2E6C93);
        vGradRR(c, x + w * 0.90f - shW, y - shH * 0.42f, shW, shH, shH * 0.45f, 0xFFD4837B, 0xFF9E4F49);

        // 机身：两侧彩色手柄 + 中间深色，整体裁剪在圆角轮廓里
        c.save();
        path.reset();
        r.set(x, y, x + w, y + h);
        path.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(path);

        float sideW = Math.min(w * 0.20f, rad + 6f);
        p.setStyle(Paint.Style.FILL);
        // 左侧蓝色手柄
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFF4E93BD, 0xFF24597F, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + sideW, y + h, p);
        // 右侧红色手柄
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFFD2837B, 0xFF964B45, Shader.TileMode.CLAMP));
        c.drawRect(x + w - sideW, y, x + w, y + h, p);
        // 中间深色机身
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFF3A4250, 0xFF1B2029, Shader.TileMode.CLAMP));
        c.drawRect(x + sideW, y, x + w - sideW, y + h, p);
        p.setShader(null);
        // 手柄内侧暗缝 + 顶部高光
        p.setColor(0x33000000);
        c.drawRect(x + sideW, y, x + sideW + 1.2f, y + h, p);
        c.drawRect(x + w - sideW - 1.2f, y, x + w - sideW, y + h, p);
        p.setShader(new LinearGradient(x, y, x, y + h * 0.45f, 0x44FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h * 0.45f, p);
        p.setShader(null);
        c.restore();

        // 外轮廓描边
        strokeRR(c, x, y, w, h, rad, Math.max(1.1f, h * 0.014f), 0xFF7C8799);

        // 屏幕：16:9 宽屏（先按高度定屏高，再按 16:9 算屏宽；机身不够宽就反过来收）
        float sh = h * 0.72f;
        float sw = sh * 16f / 9f;
        if (sw > w * 0.58f) { sw = w * 0.58f; sh = sw * 9f / 16f; }
        float sx = cx - sw / 2f, sy = cy - sh / 2f;
        fillRR(c, sx - 2.6f, sy - 2.6f, sw + 5.2f, sh + 5.2f, 6f, 0xFF0C0F14);
        strokeRR(c, sx - 2.6f, sy - 2.6f, sw + 5.2f, sh + 5.2f, 6f, 1f, 0xFF3B4352);
        gameScreen(c, sx, sy, sw, sh, 4f);

        // 左蓝手柄：摇杆（上）+ 十字键（下）
        float lx = x + sideW * 0.5f;
        float stickR = Math.max(2.2f, Math.min(h * 0.115f, 8.2f));
        if (!tiny) {
            float stickY = cy - h * 0.19f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF141820);
            c.drawCircle(lx, stickY, stickR, p);
            vGradCircle(c, lx, stickY, stickR * 0.56f, 0xFF5A6478, 0xFF2B323E);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF9AA5B8);
            c.drawCircle(lx - stickR * 0.16f, stickY - stickR * 0.16f, stickR * 0.16f, p);

            float arm = Math.min(h * 0.13f, 10.5f), th = arm * 0.62f;
            float dy = cy + h * 0.19f;
            fillRR(c, lx - arm, dy - th / 2f, arm * 2, th, th * 0.35f, 0xFF1A2029);
            fillRR(c, lx - th / 2f, dy - arm, th, arm * 2, th * 0.35f, 0xFF1A2029);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF4C5768);
            c.drawCircle(lx, dy, th * 0.24f, p);
        } else {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF1A2029);
            c.drawCircle(lx, cy - h * 0.16f, stickR * 0.8f, p);
            c.drawCircle(lx, cy + h * 0.16f, stickR * 0.8f, p);
        }

        // 右红手柄：ABXY 菱形四键 + 下方小圆键
        float rx = x + w - sideW * 0.5f;
        float off = Math.min(h * 0.115f, 8.8f), bR = Math.max(1.6f, Math.min(h * 0.052f, 4.2f));
        if (!tiny) {
            float rBy = cy - h * 0.02f;
            int[] cols = {0xFF5AA7CC, 0xFFD3AE5F, 0xFFCC7A73, 0xFF6FB893}; // 上 右 下 左
            float[] bx = {rx, rx + off, rx, rx - off};
            float[] by = {rBy - off, rBy, rBy + off, rBy};
            for (int i = 0; i < 4; i++) {
                vGradCircle(c, bx[i], by[i], bR, lighten(cols[i]), darken(cols[i]));
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(0.9f);
                p.setColor(0x55000000);
                c.drawCircle(bx[i], by[i], bR, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF20252F);
            c.drawCircle(rx, cy + h * 0.25f, Math.max(1.4f, Math.min(h * 0.045f, 3.4f)), p);
        } else {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFD3AE5F);
            c.drawCircle(rx, cy - h * 0.16f, bR * 0.9f, p);
            c.drawCircle(rx, cy + h * 0.16f, bR * 0.9f, p);
        }
    }

    /** 电视 / 大屏（本机）：16:9 屏幕 + 窄边框 + 底座支架 + 亮屏（游戏画面或设备列表）。 */
    private void tv(Canvas c, float cx, float cy, float w, float h, int screen, boolean tap) {
        float standH = h * 0.13f;
        float bodyH = h - standH;
        float bz = Math.max(3.2f, w * 0.02f);
        float chin = Math.max(2.5f, bodyH * 0.06f);
        float sw = w - bz * 2f;
        float sh = sw * 9f / 16f;
        if (sh > bodyH - bz - chin) {            // 高度不够就按高度缩，屏幕永远是 16:9
            sh = bodyH - bz - chin;
            sw = sh * 16f / 9f;
        }
        float x = cx - w / 2f, y = cy - h / 2f;

        glow(c, cx, cy, Math.max(w, h) * 0.72f, 0x224A9CFF);
        groundShadow(c, cx, y + h + 2.5f, w * 0.42f, Math.max(3.6f, h * 0.07f));

        // 底座：中间短柱 + 横向底盘
        float neckW = Math.max(8f, w * 0.10f), neckH = standH * 0.62f;
        vGradRR(c, cx - neckW / 2f, y + bodyH - 1f, neckW, neckH + 1f, 2f, 0xFF5A6373, 0xFF333A46);
        float baseW = Math.max(28f, w * 0.42f), baseH = Math.max(4.2f, standH * 0.34f);
        vGradRR(c, cx - baseW / 2f, y + bodyH + neckH - 1f, baseW, baseH, baseH * 0.5f, 0xFF5A6373, 0xFF2C323D);

        // 电视机身：圆角 + 渐变 + 主题色描边
        float rad = Math.max(4f, w * 0.035f);
        vGradRR(c, x, y, w, bodyH, rad, 0xFF303744, 0xFF181C23);
        strokeRR(c, x, y, w, bodyH, rad, Math.max(1.4f, w * 0.016f), UiKit.ACCENT);

        // 屏幕（严格 16:9）
        float sx = cx - sw / 2f, sy = y + bz, srad = Math.max(2.5f, rad * 0.55f);
        fillRR(c, sx - 1.2f, sy - 1.2f, sw + 2.4f, sh + 2.4f, srad + 1f, 0xFF0F1217);
        if (screen == 1) listScreen(c, sx, sy, sw, sh, srad);
        else gameScreen(c, sx, sy, sw, sh, srad);

        // 下边框小电源灯
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF6FD39A);
        c.drawCircle(cx, y + bodyH - chin * 0.5f, Math.max(1.2f, chin * 0.16f), p);

        if (tap) {
            // 指尖点在设备列表第一条上（和 listScreen 的行布局对齐）
            float barH = Math.max(10f, sh * 0.13f);
            float rowH = Math.max(9f, sh * 0.14f);
            float tx = sx + sw * 0.70f;
            float ty = sy + barH + sh * 0.06f + rowH * 0.5f;
            tapRipple(c, tx, ty);
            cursor(c, tx, ty, 1.0f);
        }
    }

    /** 电脑显示器：渐变外框 + MuMuLink 窗口（顶栏 + 游戏画面）+ 支架。 */
    private void pc(Canvas c, float cx, float cy, float w, float h) {
        float standH = Math.max(12f, h * 0.15f);
        float x = cx - w / 2f, y = cy - h / 2f;
        float scrH = h - standH;
        groundShadow(c, cx, y + h + 2f, w * 0.42f, Math.max(3.5f, h * 0.07f));

        // 支架
        vGradRR(c, cx - w * 0.06f, y + scrH - 1.5f, w * 0.12f, standH * 0.8f, 2f, 0xFF5A6373, 0xFF333A46);
        vGradRR(c, cx - w * 0.22f, y + h - standH * 0.34f, w * 0.44f, Math.max(4.8f, standH * 0.36f), 3f, 0xFF5A6373, 0xFF2C323D);

        // 显示器外框
        vGradRR(c, x, y, w, scrH, 7f, 0xFF3C4351, 0xFF20242D);
        strokeRR(c, x, y, w, scrH, 7f, 1.4f, 0xFF6E788B);

        // MuMuLink 窗口：顶栏 + 游戏画面
        float sx = x + w * 0.045f, sy = y + scrH * 0.07f;
        float sw = w - w * 0.09f, sh = scrH - scrH * 0.15f;
        float tb = Math.max(10f, sh * 0.17f);
        float srad = 3.5f;
        c.save();
        path.reset();
        r.set(sx, sy, sx + sw, sy + sh);
        path.addRoundRect(r, srad, srad, Path.Direction.CW);
        c.clipPath(path);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF232A36);
        c.drawRect(sx, sy, sx + sw, sy + tb, p);
        int[] dc = {0xFFE06C75, 0xFFF0C15C, 0xFF6FD39A};
        for (int i = 0; i < 3; i++) {
            p.setColor(dc[i]);
            c.drawCircle(sx + tb * (0.42f + i * 0.44f), sy + tb * 0.5f, Math.max(1.3f, tb * 0.13f), p);
        }
        tp.setTextAlign(Paint.Align.LEFT);
        tp.setTextSize(Math.max(7.5f, tb * 0.62f));
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        tp.setColor(UiKit.ACCENT);
        c.drawText("MuMuLink", sx + tb * 1.9f, sy + tb * 0.7f, tp);
        tp.setTextAlign(Paint.Align.CENTER);
        scene(c, sx, sy + tb, sw, sh - tb);
        gloss(c, sx + sw * 0.55f, sy + tb, sw * 0.6f, sh - tb);
        c.restore();
        strokeRR(c, sx, sy, sw, sh, srad, 1f, 0x22FFFFFF);
    }

    /** Wi-Fi 扇形信号（圆弧朝上，点在下方）；pulse=true 时带一层呼吸光晕。 */
    private void wifi(Canvas c, float cx, float cy, float rad, int color, boolean pulse) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        if (pulse) {
            float s = 0.5f + 0.5f * (float) Math.sin(phase * Math.PI * 2);
            int ga = (int) (22 + 40 * s);
            p.setColor((color & 0x00FFFFFF) | (ga << 24));
            for (int i = 1; i <= 3; i++) {
                float rr = rad * i / 3f;
                p.setStrokeWidth(8f + i * 2f);
                r.set(cx - rr, cy - rr, cx + rr, cy + rr);
                c.drawArc(r, -138, 96, false, p);
            }
        }
        p.setColor(color);
        for (int i = 1; i <= 3; i++) {
            float rr = rad * i / 3f;
            p.setStrokeWidth(3f + i * 0.7f);
            r.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.drawArc(r, -138, 96, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawCircle(cx, cy, rad * 0.12f + 2f, p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStrokeWidth(2.5f);
    }

    /** 亮屏：裁剪成圆角 + 假游戏画面 + 玻璃反光 + 细白边。 */
    private void gameScreen(Canvas c, float x, float y, float w, float h, float rad) {
        if (w < 6 || h < 6) return;
        c.save();
        path.reset();
        r.set(x, y, x + w, y + h);
        path.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(path);
        scene(c, x, y, w, h);
        gloss(c, x, y, w, h);
        c.restore();
        strokeRR(c, x, y, w, h, rad, 1f, 0x22FFFFFF);
    }

    /** 假游戏画面本体（假设已经被裁剪好）：天空渐变 + 太阳 + 云 + 两层山 + 草地 + 小方块。 */
    private void scene(Canvas c, float x, float y, float w, float h) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFF4B9FE8, 0xFFC3E2F8, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h, p);
        p.setShader(null);

        // 太阳
        float sr = Math.max(3.2f, h * 0.15f);
        float scx = x + w - sr * 2.1f, scy = y + sr * 1.5f;
        glow(c, scx, scy, sr * 2.8f, 0x66FFE08C);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFE08C);
        c.drawCircle(scx, scy, sr, p);

        // 云
        p.setColor(0xCCFFFFFF);
        cloud(c, x + w * 0.20f, y + h * 0.22f, Math.max(4f, w * 0.09f), Math.max(2.2f, h * 0.06f));
        cloud(c, x + w * 0.56f, y + h * 0.13f, Math.max(3f, w * 0.06f), Math.max(1.8f, h * 0.045f));

        // 远山
        p.setColor(0xFF6C9E84);
        path.reset();
        path.moveTo(x - 3, y + h * 0.74f);
        path.lineTo(x + w * 0.30f, y + h * 0.36f);
        path.lineTo(x + w * 0.64f, y + h * 0.74f);
        path.close();
        c.drawPath(path, p);
        // 近山 + 草地
        p.setColor(0xFF3E9A64);
        path.reset();
        path.moveTo(x + w * 0.28f, y + h * 0.80f);
        path.lineTo(x + w * 0.68f, y + h * 0.42f);
        path.lineTo(x + w + 3, y + h * 0.80f);
        path.close();
        c.drawPath(path, p);
        c.drawRect(x, y + h * 0.78f, x + w, y + h, p);

        // 草地上的小方块和红球（游戏感）
        float bs = Math.max(2.6f, h * 0.10f);
        p.setColor(0xFFF2C14E);
        r.set(x + w * 0.13f, y + h * 0.73f, x + w * 0.13f + bs * 1.6f, y + h * 0.73f + bs);
        c.drawRoundRect(r, bs * 0.25f, bs * 0.25f, p);
        r.set(x + w * 0.27f, y + h * 0.69f, x + w * 0.27f + bs * 1.6f, y + h * 0.69f + bs);
        c.drawRoundRect(r, bs * 0.25f, bs * 0.25f, p);
        p.setColor(0xFFE85C56);
        c.drawCircle(x + w * 0.80f, y + h * 0.84f, Math.max(1.8f, bs * 0.7f), p);
    }

    /** 玻璃反光斜带（从左上斜下来的淡白条）。 */
    private void gloss(Canvas c, float x, float y, float w, float h) {
        if (w < 8 || h < 8) return;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x1CFFFFFF);
        path.reset();
        path.moveTo(x + w * 0.12f, y);
        path.lineTo(x + w * 0.34f, y);
        path.lineTo(x + w * 0.06f, y + h);
        path.lineTo(x - w * 0.06f, y + h);
        path.close();
        c.drawPath(path, p);
        p.setColor(0x12FFFFFF);
        path.reset();
        path.moveTo(x + w * 0.42f, y);
        path.lineTo(x + w * 0.50f, y);
        path.lineTo(x + w * 0.22f, y + h);
        path.lineTo(x + w * 0.14f, y + h);
        path.close();
        c.drawPath(path, p);
    }

    /** 屏幕里的「设备列表」界面：顶栏 + 三行设备（第一行高亮选中）+ 右下角「连接」按钮。 */
    private void listScreen(Canvas c, float x, float y, float w, float h, float rad) {
        if (w < 20 || h < 30) return;
        c.save();
        path.reset();
        r.set(x, y, x + w, y + h);
        path.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(path);

        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFF1F2633, 0xFF141922, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h, p);
        p.setShader(null);

        // 顶栏：小 logo 圆点 + 标题条
        float barH = Math.max(10f, h * 0.13f);
        p.setColor(0xFF232A35);
        c.drawRect(x, y, x + w, y + barH, p);
        p.setColor(UiKit.ACCENT);
        c.drawCircle(x + barH * 0.55f, y + barH * 0.5f, barH * 0.22f, p);
        fillRR(c, x + barH * 0.95f, y + barH * 0.34f, w * 0.42f, barH * 0.32f, barH * 0.16f, 0xFFE3E8EF);

        // 三条设备行
        float padX = w * 0.07f;
        float rowH = Math.max(9f, h * 0.14f);
        float gap = h * 0.045f;
        float top = y + barH + h * 0.06f;
        for (int i = 0; i < 3; i++) {
            float ry = top + i * (rowH + gap);
            boolean sel = i == 0;
            fillRR(c, x + padX, ry, w - padX * 2, rowH, rowH * 0.26f, sel ? 0x334A9CFF : 0xFF252B35);
            if (sel) strokeRR(c, x + padX, ry, w - padX * 2, rowH, rowH * 0.26f, 1.2f, UiKit.ACCENT);
            p.setStyle(Paint.Style.FILL);
            p.setColor(UiKit.VALUE);
            c.drawCircle(x + padX + rowH * 0.42f, ry + rowH * 0.5f, rowH * 0.16f, p);
            fillRR(c, x + padX + rowH * 0.78f, ry + rowH * 0.32f, (w - padX * 2) * (sel ? 0.58f : 0.46f),
                    rowH * 0.34f, rowH * 0.17f, sel ? 0xFFFFFFFF : 0xFF7C8695);
        }
        // 底部「连接」按钮
        float bw = (w - padX * 2) * 0.42f, bh = Math.max(8f, h * 0.12f);
        vGradRR(c, x + w - padX - bw, y + h - bh - h * 0.06f, bw, bh, bh * 0.32f, 0xFF63B0FF, 0xFF2E7CE0);

        gloss(c, x, y, w, h);
        c.restore();
        strokeRR(c, x, y, w, h, rad, 1f, 0x22FFFFFF);
    }

    // ================= 小部件 =================

    private void cloud(Canvas c, float cx, float cy, float w, float h) {
        p.setStyle(Paint.Style.FILL);
        r.set(cx - w, cy - h * 0.5f, cx + w * 0.1f, cy + h * 0.6f);
        c.drawOval(r, p);
        r.set(cx - w * 0.35f, cy - h * 1.1f, cx + w * 0.5f, cy + h * 0.5f);
        c.drawOval(r, p);
        r.set(cx - w * 0.05f, cy - h * 0.4f, cx + w, cy + h * 0.6f);
        c.drawOval(r, p);
    }

    /** 屏幕手指指针（白色箭头 + 深色描边）。 */
    private void cursor(Canvas c, float x, float y, float s) {
        path.reset();
        path.moveTo(x, y);
        path.lineTo(x, y + 17 * s);
        path.lineTo(x + 4.5f * s, y + 13 * s);
        path.lineTo(x + 7.5f * s, y + 19.5f * s);
        path.lineTo(x + 10.5f * s, y + 18 * s);
        path.lineTo(x + 7.5f * s, y + 11.5f * s);
        path.lineTo(x + 12.5f * s, y + 11.5f * s);
        path.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        c.drawPath(path, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.4f * s);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(0xFF14171C);
        c.drawPath(path, p);
        p.setStrokeJoin(Paint.Join.MITER);
    }

    /** 点击处的两圈扩散水波纹（跟倒计时同步循环）。 */
    private void tapRipple(Canvas c, float x, float y) {
        float t = phase;
        for (int i = 0; i < 2; i++) {
            float tt = (t + i * 0.5f) % 1f;
            float rr = 6f + tt * 20f;
            int a = (int) (120 * (1f - tt));
            if (a <= 0) continue;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.8f);
            p.setColor((UiKit.ACCENT & 0x00FFFFFF) | (a << 24));
            c.drawCircle(x, y, rr, p);
        }
    }

    /** 沿路径流动的小光点（表示数据在走）。 */
    private void flowDot(Canvas c, Path pth, float t, int color) {
        pm.setPath(pth, false);
        float len = pm.getLength();
        if (len <= 0) return;
        if (!pm.getPosTan(len * (t % 1f), pos, null)) return;
        glow(c, pos[0], pos[1], 9.5f, (color & 0x00FFFFFF) | 0x66000000);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawCircle(pos[0], pos[1], 3.2f, p);
    }

    private void label(Canvas c, String s, float cx, float baseline, int color, float size) {
        s = Lang.tr(s);
        tp.setTextSize(size);
        tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tp.setColor(color);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, cx, baseline, tp);
    }

    private void txt(Canvas c, String s, float x, float baseline, float size, int color,
                     boolean bold, Paint.Align align) {
        s = Lang.tr(s);
        tp.setTextSize(size);
        tp.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tp.setColor(color);
        tp.setTextAlign(align);
        c.drawText(s, x, baseline, tp);
        tp.setTextAlign(Paint.Align.CENTER);
    }

    private void txtMid(Canvas c, String s, float cx, float cy, float size, int color, boolean bold) {
        s = Lang.tr(s);
        tp.setTextSize(size);
        tp.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setColor(color);
        Paint.FontMetrics fm = tp.getFontMetrics();
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, tp);
    }

    private void glow(Canvas c, float cx, float cy, float rad, int color) {
        if (rad <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx, cy, rad, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rad, p);
        p.setShader(null);
    }

    private void groundShadow(Canvas c, float cx, float cy, float rx, float ry) {
        if (rx <= 0 || ry <= 0) return;
        c.save();
        c.translate(cx, cy);
        c.scale(1f, ry / rx);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(0, 0, rx, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
        p.setColor(0xFFFFFFFF);
        c.drawCircle(0, 0, rx, p);
        p.setShader(null);
        p.setColor(0xFF000000);
        c.restore();
    }

    /** 生硬的投影（往下一层偏移的黑色圆角块，弹窗/卡片用）。 */
    private void shadowRR(Canvas c, float x, float y, float w, float h, float rad, float dy) {
        fillRR(c, x + 1, y + dy, w, h, rad, 0x59000000);
        fillRR(c, x - 1, y + dy + 2, w + 2, h, rad, 0x33000000);
    }

    private void fillRR(Canvas c, float x, float y, float w, float h, float rad, int fill) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        r.set(x, y, x + w, y + h);
        c.drawRoundRect(r, rad, rad, p);
    }

    private void vGradCircle(Canvas c, float cx, float cy, float rad, int top, int bottom) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(cx, cy - rad, cx, cy + rad, top, bottom, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rad, p);
        p.setShader(null);
    }

    private static int mixColor(int color, int target, float t) {
        int r = (int) (((color >> 16) & 0xFF) * (1 - t) + ((target >> 16) & 0xFF) * t);
        int g = (int) (((color >> 8) & 0xFF) * (1 - t) + ((target >> 8) & 0xFF) * t);
        int b = (int) ((color & 0xFF) * (1 - t) + (target & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int lighten(int color) {
        return mixColor(color, 0xFFFFFF, 0.35f);
    }

    private static int darken(int color) {
        return mixColor(color, 0x000000, 0.30f);
    }

    private void vGradRR(Canvas c, float x, float y, float w, float h, float rad, int top, int bottom) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(x, y, x, y + h, top, bottom, Shader.TileMode.CLAMP));
        r.set(x, y, x + w, y + h);
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(null);
    }

    private void strokeRR(Canvas c, float x, float y, float w, float h, float rad,
                          float sw, int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setColor(color);
        r.set(x, y, x + w, y + h);
        c.drawRoundRect(r, rad, rad, p);
    }
}
