package com.mumulink.receiver;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 视频显示视图（替代原来的 SurfaceView）：MediaCodec 解码到 Surface → OES 纹理 → 调色
 * → 可选补帧（帧混合 / 双向光流）→ 可选 FSR 1.0（EASU 放大 + RCAS 锐化）→ 屏幕。
 *
 * 管线：
 *   1. OES 采样 + 亮度/对比度/饱和度调整 → 源分辨率离屏纹理（cur/prev 双缓冲）
 *   2. 补帧（源帧间隔大于 20ms、即低于 ~50fps 时才生效），每次屏幕刷新按时间进度算相位 t：
 *      · 帧混合（GLES2 像素着色器）：prev/cur 按 t 混合，零额外延迟、快动作有重影；
 *      · 光流（GLES3 片元着色器管线，见 GlFrameGen）：与 PC 端 BuiltInFrameGen 同一套算法（
 *        三级亮度金字塔块匹配 + 双向流 + 3x3 中值/高斯 + 置信度遮挡回退），需设备支持 OpenGL ES 3.0，
 *        不支持时自动回落成帧混合。
 *   3. 超分辨率：视图比源大时走 FSR（EASU 边缘自适应放大到视图大小 → RCAS 锐化上屏）
 *   4. 不放大时直接上屏，可按「清晰度」做亮度 unsharp（对应 PC 端的 Sharpen）
 *
 * 缩放模式由 onMeasure 决定视图实际大小：0 保持比例（居中留黑边）/ 1 铺满 / 2 原始 1:1。
 */
final class GlVideoView extends GLSurfaceView implements GLSurfaceView.Renderer {

    interface SurfaceCallback {
        /** GL 线程就绪后（主线程回调）：把解码输出 Surface 交给 Player。 */
        void onDecodeSurface(Surface s);
    }

    private static final String TAG = "MuMuGL";

    // ---- 配置（主线程写，GL 线程读）----
    private volatile boolean optFsr;
    private volatile float optFsrSharp = 0.2f;     // 0..1 → RCAS stops = 2×
    private volatile int optInterpMode;            // 0 关 / 1 帧混合 / 2 光流（不可用时自动回落 1）
    private volatile int optFlowQuality;           // 0 标准（div4）/ 1 精细（div2）
    private volatile int optTargetFps = 60;        // 目标（最低）显示帧率，0 = 铺满屏幕刷新率
    private volatile float optSharp = 0.35f;       // 清晰度 0..1（非超分路径的 unsharp）
    private volatile int optScale = 0;             // 0 保持比例 / 1 铺满 / 2 1:1
    private volatile float optBright = 0f;         // -0.5..0.5
    private volatile float optContrast = 1f;       // 0.5..1.5
    private volatile float optSat = 1f;            // 0..2
    private volatile int srcW, srcH;               // 源视频尺寸

    // ---- 光流补帧状态（GL 线程写，主线程读来做 HUD 显示）----
    private volatile boolean flowLive;
    private volatile double flowMs, warpMs;
    // 输出帧率（源帧 + 补出来的帧，不是屏幕刷新次数）
    private long fpsWinNs;
    private int fpsSrc, fpsGen, tickCount;
    private volatile double displayFps;
    private final boolean es3Available;

    private final SurfaceCallback callback;

    // ---- GL 对象（只在 GL 线程访问）----
    private Surface surface;
    private SurfaceTexture st;
    private FloatBuffer quad;

    private int progOes, progCopy, progBlend, progEasu, progRcas, progSharp;
    private int oesTex;
    private int curFbo, prevFbo, blendFbo, upFbo;
    private int curTex, prevTex, blendTex, upTex;
    private int curW, curH;        // 源尺寸离屏缓存大小
    private int upW, upH;          // FSR 放大目标大小（= 视图大小）
    private boolean hasCur, hasPrev;
    private boolean glReady;
    private boolean flowBroken;     // 光流管线不可用（着色器编译 / FBO 创建失败），后续不再重试
    private GlFrameGen gen;
    // 目标帧率节拍（GL 线程）
    private double panelHz = 60;      // 屏幕真实刷新率（onSurfaceCreated 里读）
    private int emittedIdx;           // 当前这张源帧已经铺到第几格（0 = 真帧本身）
    private long lastOutNs;
    private int holdTex;              // 上一张真正显示的画面（真帧或补出来的帧）
    private long lastTs = -1;
    private long lastNewNs = 0;
    private double frameIntervalMs = 33.3;
    private final float[] mtx = new float[16];

    // ================= Shader（只允许 ASCII 字符） =================

    private static final String VS_PLAIN =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "    vUv = aUv;\n" +
            "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    private static final String VS_MTX =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "uniform mat4 uMtx;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "    vec4 t = uMtx * vec4(aUv, 0.0, 1.0);\n" +
            "    vUv = t.xy;\n" +
            "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    private static final String FS_HEADER =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
            "precision highp float;\n" +
            "#else\n" +
            "precision mediump float;\n" +
            "#endif\n";

    // OES 纹理采样 + 调色（亮度/对比度/饱和度）
    private static final String FS_OES =
            "#extension GL_OES_EGL_image_external : require\n" +
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform samplerExternalOES uTex;\n" +
            "uniform float uBright;\n" +
            "uniform float uContrast;\n" +
            "uniform float uSat;\n" +
            "void main() {\n" +
            "    vec3 c = texture2D(uTex, vUv).rgb;\n" +
            "    c = (c - 0.5) * uContrast + 0.5 + uBright;\n" +
            "    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    c = mix(vec3(l), c, uSat);\n" +
            "    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n" +
            "}\n";

    private static final String FS_COPY =
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "void main() {\n" +
            "    gl_FragColor = vec4(texture2D(uTex, vUv).rgb, 1.0);\n" +
            "}\n";

    // 帧混合补帧：uPrev -> uCur 按 uAlpha 混合
    private static final String FS_BLEND =
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uPrev;\n" +
            "uniform sampler2D uCur;\n" +
            "uniform float uAlpha;\n" +
            "void main() {\n" +
            "    vec3 a = texture2D(uPrev, vUv).rgb;\n" +
            "    vec3 b = texture2D(uCur, vUv).rgb;\n" +
            "    gl_FragColor = vec4(mix(a, b, uAlpha), 1.0);\n" +
            "}\n";

    // 清晰度：亮度通道 unsharp mask（4 邻域），与 PC 端 D3D11Renderer PSMain 一致
    private static final String FS_SHARP =
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform vec2 uTexel;\n" +
            "uniform float uAmount;\n" +
            "float lum(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }\n" +
            "void main() {\n" +
            "    vec3 c = texture2D(uTex, vUv).rgb;\n" +
            "    vec3 b = texture2D(uTex, vUv + vec2(0.0, -uTexel.y)).rgb;\n" +
            "    vec3 d = texture2D(uTex, vUv - vec2(uTexel.x, 0.0)).rgb;\n" +
            "    vec3 f = texture2D(uTex, vUv + vec2(uTexel.x, 0.0)).rgb;\n" +
            "    vec3 h = texture2D(uTex, vUv + vec2(0.0, uTexel.y)).rgb;\n" +
            "    float avg = (lum(b) + lum(d) + lum(f) + lum(h)) * 0.25;\n" +
            "    float amt = uAmount * (lum(c) - avg);\n" +
            "    gl_FragColor = vec4(clamp(c + amt, 0.0, 1.0), 1.0);\n" +
            "}\n";

    // FSR 1.0 EASU：从 PC 端 D3D11Renderer.cs 的 PSEasu HLSL 移植（MIT / AMD FidelityFX FSR1）
    private static final String FS_EASU =
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uSrc;\n" +
            "uniform vec2 uSrcSize;\n" +
            "uniform vec2 uDstSize;\n" +
            "\n" +
            "vec3 easuSample(vec2 px) {\n" +
            "    return texture2D(uSrc, (px + 0.5) / uSrcSize).rgb;\n" +
            "}\n" +
            "\n" +
            "void easuTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len,\n" +
            "             float lob, float clp, vec3 c) {\n" +
            "    vec2 v;\n" +
            "    v.x = off.x * dir.x + off.y * dir.y;\n" +
            "    v.y = off.x * (-dir.y) + off.y * dir.x;\n" +
            "    v *= len;\n" +
            "    float d2 = dot(v, v);\n" +
            "    d2 = min(d2, clp);\n" +
            "    float wB = (2.0 / 5.0) * d2 - 1.0;\n" +
            "    float wA = lob * d2 - 1.0;\n" +
            "    wB *= wB;\n" +
            "    wA *= wA;\n" +
            "    wB = (25.0 / 16.0) * wB - (25.0 / 16.0 - 1.0);\n" +
            "    float w = wB * wA;\n" +
            "    aC += c * w;\n" +
            "    aW += w;\n" +
            "}\n" +
            "\n" +
            "void easuSet(inout vec2 dir, inout float len, float w,\n" +
            "             float lA, float lB, float lC, float lD, float lE) {\n" +
            "    float dc = lD - lC;\n" +
            "    float cb = lC - lB;\n" +
            "    float lenX = max(abs(dc), abs(cb));\n" +
            "    float dirX = lD - lB;\n" +
            "    dir.x += dirX * w;\n" +
            "    float rX = clamp(abs(dirX) / max(lenX, 1e-6), 0.0, 1.0);\n" +
            "    len += rX * rX * w;\n" +
            "    float ec = lE - lC;\n" +
            "    float ca = lC - lA;\n" +
            "    float lenY = max(abs(ec), abs(ca));\n" +
            "    float dirY = lE - lA;\n" +
            "    dir.y += dirY * w;\n" +
            "    float rY = clamp(abs(dirY) / max(lenY, 1e-6), 0.0, 1.0);\n" +
            "    len += rY * rY * w;\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    vec2 pp = vUv * uSrcSize - 0.5;\n" +
            "    vec2 fp = floor(pp);\n" +
            "    pp -= fp;\n" +
            "\n" +
            "    vec3 tb = easuSample(fp + vec2( 0.0, -1.0));\n" +
            "    vec3 tc = easuSample(fp + vec2( 1.0, -1.0));\n" +
            "    vec3 te = easuSample(fp + vec2(-1.0,  0.0));\n" +
            "    vec3 tf = easuSample(fp + vec2( 0.0,  0.0));\n" +
            "    vec3 tg = easuSample(fp + vec2( 1.0,  0.0));\n" +
            "    vec3 th = easuSample(fp + vec2( 2.0,  0.0));\n" +
            "    vec3 ti = easuSample(fp + vec2(-1.0,  1.0));\n" +
            "    vec3 tj = easuSample(fp + vec2( 0.0,  1.0));\n" +
            "    vec3 tk = easuSample(fp + vec2( 1.0,  1.0));\n" +
            "    vec3 tl = easuSample(fp + vec2( 2.0,  1.0));\n" +
            "    vec3 tn = easuSample(fp + vec2( 0.0,  2.0));\n" +
            "    vec3 to = easuSample(fp + vec2( 1.0,  2.0));\n" +
            "\n" +
            "    float bL = tb.b * 0.5 + (tb.r * 0.5 + tb.g);\n" +
            "    float cL = tc.b * 0.5 + (tc.r * 0.5 + tc.g);\n" +
            "    float eL = te.b * 0.5 + (te.r * 0.5 + te.g);\n" +
            "    float fL = tf.b * 0.5 + (tf.r * 0.5 + tf.g);\n" +
            "    float gL = tg.b * 0.5 + (tg.r * 0.5 + tg.g);\n" +
            "    float hL = th.b * 0.5 + (th.r * 0.5 + th.g);\n" +
            "    float iL = ti.b * 0.5 + (ti.r * 0.5 + ti.g);\n" +
            "    float jL = tj.b * 0.5 + (tj.r * 0.5 + tj.g);\n" +
            "    float kL = tk.b * 0.5 + (tk.r * 0.5 + tk.g);\n" +
            "    float lL = tl.b * 0.5 + (tl.r * 0.5 + tl.g);\n" +
            "    float nL = tn.b * 0.5 + (tn.r * 0.5 + tn.g);\n" +
            "    float oL = to.b * 0.5 + (to.r * 0.5 + to.g);\n" +
            "\n" +
            "    vec2 dir = vec2(0.0, 0.0);\n" +
            "    float len = 0.0;\n" +
            "    float w0 = (1.0 - pp.x) * (1.0 - pp.y);\n" +
            "    float w1 = pp.x * (1.0 - pp.y);\n" +
            "    float w2 = (1.0 - pp.x) * pp.y;\n" +
            "    float w3 = pp.x * pp.y;\n" +
            "    easuSet(dir, len, w0, bL, eL, fL, gL, jL);\n" +
            "    easuSet(dir, len, w1, cL, fL, gL, hL, kL);\n" +
            "    easuSet(dir, len, w2, fL, iL, jL, kL, nL);\n" +
            "    easuSet(dir, len, w3, gL, jL, kL, lL, oL);\n" +
            "\n" +
            "    vec2 dir2 = dir * dir;\n" +
            "    float dirR = dir2.x + dir2.y;\n" +
            "    bool zro = dirR < (1.0 / 32768.0);\n" +
            "    float invR = zro ? 1.0 : inversesqrt(dirR);\n" +
            "    dir.x = zro ? 1.0 : dir.x;\n" +
            "    dir *= invR;\n" +
            "\n" +
            "    len = len * 0.5;\n" +
            "    len *= len;\n" +
            "    float stretch = dot(dir, dir) / max(abs(dir.x), abs(dir.y));\n" +
            "    vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);\n" +
            "    float lob = 0.5 + (0.25 - 0.04 - 0.5) * len;\n" +
            "    float clp = 1.0 / lob;\n" +
            "\n" +
            "    vec3 min4 = min(min(tf, tg), min(tj, tk));\n" +
            "    vec3 max4 = max(max(tf, tg), max(tj, tk));\n" +
            "\n" +
            "    vec3 aC = vec3(0.0, 0.0, 0.0);\n" +
            "    float aW = 0.0;\n" +
            "    easuTap(aC, aW, vec2( 0.0, -1.0) - pp, dir, len2, lob, clp, tb);\n" +
            "    easuTap(aC, aW, vec2( 1.0, -1.0) - pp, dir, len2, lob, clp, tc);\n" +
            "    easuTap(aC, aW, vec2(-1.0,  1.0) - pp, dir, len2, lob, clp, ti);\n" +
            "    easuTap(aC, aW, vec2( 0.0,  1.0) - pp, dir, len2, lob, clp, tj);\n" +
            "    easuTap(aC, aW, vec2( 0.0,  0.0) - pp, dir, len2, lob, clp, tf);\n" +
            "    easuTap(aC, aW, vec2(-1.0,  0.0) - pp, dir, len2, lob, clp, te);\n" +
            "    easuTap(aC, aW, vec2( 1.0,  1.0) - pp, dir, len2, lob, clp, tk);\n" +
            "    easuTap(aC, aW, vec2( 2.0,  1.0) - pp, dir, len2, lob, clp, tl);\n" +
            "    easuTap(aC, aW, vec2( 2.0,  0.0) - pp, dir, len2, lob, clp, th);\n" +
            "    easuTap(aC, aW, vec2( 1.0,  0.0) - pp, dir, len2, lob, clp, tg);\n" +
            "    easuTap(aC, aW, vec2( 1.0,  2.0) - pp, dir, len2, lob, clp, to);\n" +
            "    easuTap(aC, aW, vec2( 0.0,  2.0) - pp, dir, len2, lob, clp, tn);\n" +
            "\n" +
            "    vec3 pix = clamp(aC / aW, min4, max4);\n" +
            "    gl_FragColor = vec4(pix, 1.0);\n" +
            "}\n";

    // FSR 1.0 RCAS：对比度自适应锐化（从 PC 端 PSRcas HLSL 移植）
    private static final String FS_RCAS =
            FS_HEADER +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform vec2 uDstSize;\n" +
            "uniform float uSharp;\n" +
            "\n" +
            "vec3 rcasLoad(vec2 p, vec2 maxp) {\n" +
            "    vec2 q = clamp(p, vec2(0.0, 0.0), maxp);\n" +
            "    return texture2D(uTex, (q + 0.5) / uDstSize).rgb;\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    vec2 maxp = uDstSize - vec2(1.0, 1.0);\n" +
            "    vec2 p = clamp(floor(vUv * uDstSize), vec2(0.0, 0.0), maxp);\n" +
            "    vec3 b = rcasLoad(p + vec2( 0.0, -1.0), maxp);\n" +
            "    vec3 d = rcasLoad(p + vec2(-1.0,  0.0), maxp);\n" +
            "    vec3 e = rcasLoad(p, maxp);\n" +
            "    vec3 f = rcasLoad(p + vec2( 1.0,  0.0), maxp);\n" +
            "    vec3 h = rcasLoad(p + vec2( 0.0,  1.0), maxp);\n" +
            "\n" +
            "    float bL = b.b * 0.5 + (b.r * 0.5 + b.g);\n" +
            "    float dL = d.b * 0.5 + (d.r * 0.5 + d.g);\n" +
            "    float eL = e.b * 0.5 + (e.r * 0.5 + e.g);\n" +
            "    float fL = f.b * 0.5 + (f.r * 0.5 + f.g);\n" +
            "    float hL = h.b * 0.5 + (h.r * 0.5 + h.g);\n" +
            "\n" +
            "    float nz = 0.25 * bL + 0.25 * dL + 0.25 * fL + 0.25 * hL - eL;\n" +
            "    float nzMax = max(max(max(bL, dL), max(eL, fL)), hL);\n" +
            "    float nzMin = min(min(min(bL, dL), min(eL, fL)), hL);\n" +
            "    nz = clamp(abs(nz) / max(nzMax - nzMin, 1e-6), 0.0, 1.0);\n" +
            "    nz = -0.5 * nz + 1.0;\n" +
            "\n" +
            "    float mn4R = min(min(b.r, d.r), min(f.r, h.r));\n" +
            "    float mn4G = min(min(b.g, d.g), min(f.g, h.g));\n" +
            "    float mn4B = min(min(b.b, d.b), min(f.b, h.b));\n" +
            "    float mx4R = max(max(b.r, d.r), max(f.r, h.r));\n" +
            "    float mx4G = max(max(b.g, d.g), max(f.g, h.g));\n" +
            "    float mx4B = max(max(b.b, d.b), max(f.b, h.b));\n" +
            "\n" +
            "    float hitMinR = min(mn4R, e.r) / max(4.0 * mx4R, 1e-5);\n" +
            "    float hitMinG = min(mn4G, e.g) / max(4.0 * mx4G, 1e-5);\n" +
            "    float hitMinB = min(mn4B, e.b) / max(4.0 * mx4B, 1e-5);\n" +
            "    float hitMaxR = (1.0 - max(mx4R, e.r)) / min(4.0 * mn4R - 4.0, -1e-5);\n" +
            "    float hitMaxG = (1.0 - max(mx4G, e.g)) / min(4.0 * mn4G - 4.0, -1e-5);\n" +
            "    float hitMaxB = (1.0 - max(mx4B, e.b)) / min(4.0 * mn4B - 4.0, -1e-5);\n" +
            "    float lobeR = max(-hitMinR, hitMaxR);\n" +
            "    float lobeG = max(-hitMinG, hitMaxG);\n" +
            "    float lobeB = max(-hitMinB, hitMaxB);\n" +
            "    float lobe = max(-0.1875, min(max(max(lobeR, lobeG), lobeB), 0.0)) * uSharp;\n" +
            "    lobe *= nz;\n" +
            "\n" +
            "    float rcpL = 1.0 / (4.0 * lobe + 1.0);\n" +
            "    vec3 pix = (lobe * (b + d + h + f) + e) * rcpL;\n" +
            "    gl_FragColor = vec4(clamp(pix, 0.0, 1.0), 1.0);\n" +
            "}\n";

    // ================= 生命周期 / 对外接口 =================

    GlVideoView(Context ctx, SurfaceCallback cb) {
        super(ctx);
        this.callback = cb;
        // 光流补帧要 GLES 3.0（RGBA16F 渲染目标 + texelFetch）；不支持就继续用 ES 2 环境
        es3Available = probeEs3();
        setEGLContextClientVersion(es3Available ? 3 : 2);
        setRenderer(this);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }

    /** 当前屏幕上是不是真在用光流补帧（给 HUD 用）。 */
    boolean isFlowLive() {
        return flowLive;
    }

    double flowMs() {
        return flowMs;
    }

    double warpMs() {
        return warpMs;
    }

    /** 屏幕上一秒真正出现了多少张不同的画面（源帧 + 补帧）。 */
    double displayFps() {
        return displayFps;
    }

    /** 目标（最低）显示帧率，给 HUD 用。 */
    int targetFps() {
        return optTargetFps;
    }

    boolean isEs3Available() {
        return es3Available;
    }

    /** 重新拉流 / 断线重连：丢掉已积累的运动与帧历史（GL 线程执行）。 */
    void resetFlow() {
        flowLive = false;
        queueEvent(() -> {
            if (gen != null) gen.resetHistory();
            hasPrev = false;
            holdTex = 0;
            lastOutNs = 0;
        });
    }

    /**
     * 临时建一个 1x1 pbuffer 的 ES 3 上下文，读 glGetString(GL_VERSION) 确认能不能用
     * RGBA16F 渲染目标 / texelFetch（光流补帧需要的最低能力，ES 3.0 即可）。
     * （Android 的 PackageManager 里没有可靠的 GLES 版本常量/特性可用，直接问驱动最准。）
     */
    private static boolean probeEs3() {
        try {
            android.opengl.EGLDisplay dpy = android.opengl.EGL14.eglGetDisplay(
                    android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
            if (dpy == null || dpy.equals(android.opengl.EGL14.EGL_NO_DISPLAY)) return false;
            int[] v = new int[2];
            if (!android.opengl.EGL14.eglInitialize(dpy, v, 0, v, 1)) return false;
            final int EGL_OPENGL_ES3_BIT = 0x0040;
            int[] cfgAttribs = {
                    android.opengl.EGL14.EGL_RED_SIZE, 8,
                    android.opengl.EGL14.EGL_GREEN_SIZE, 8,
                    android.opengl.EGL14.EGL_BLUE_SIZE, 8,
                    android.opengl.EGL14.EGL_ALPHA_SIZE, 8,
                    android.opengl.EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT,
                    android.opengl.EGL14.EGL_NONE};
            android.opengl.EGLConfig[] cfgs = new android.opengl.EGLConfig[1];
            int[] num = new int[1];
            boolean got = android.opengl.EGL14.eglChooseConfig(dpy, cfgAttribs, 0, cfgs, 0, 1, num, 0)
                    && num[0] > 0 && cfgs[0] != null;
            if (!got) {
                android.opengl.EGL14.eglTerminate(dpy);
                return false;
            }
            int[] sAttribs = {android.opengl.EGL14.EGL_WIDTH, 1,
                    android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE};
            android.opengl.EGLSurface surf = android.opengl.EGL14.eglCreatePbufferSurface(dpy, cfgs[0], sAttribs, 0);
            int[] cAttribs = {android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                    0x30FB /* EGL_CONTEXT_MINOR_VERSION_KHR */, 1,
                    android.opengl.EGL14.EGL_NONE};
            android.opengl.EGLContext c = android.opengl.EGL14.eglCreateContext(dpy, cfgs[0],
                    android.opengl.EGL14.EGL_NO_CONTEXT, cAttribs, 0);
            boolean ok = false;
            if (c != null && !c.equals(android.opengl.EGL14.EGL_NO_CONTEXT)
                    && !surf.equals(android.opengl.EGL14.EGL_NO_SURFACE)
                    && android.opengl.EGL14.eglMakeCurrent(dpy, surf, surf, c)) {
                String ver = GLES20.glGetString(GLES20.GL_VERSION);
                ok = ver != null && ver.contains("OpenGL ES 3.");
                Log.i(TAG, "probe gl version: " + ver);
                android.opengl.EGL14.eglMakeCurrent(dpy, android.opengl.EGL14.EGL_NO_SURFACE,
                        android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
            }
            if (c != null) android.opengl.EGL14.eglDestroyContext(dpy, c);
            if (surf != null) android.opengl.EGL14.eglDestroySurface(dpy, surf);
            android.opengl.EGL14.eglTerminate(dpy);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "es3 probe failed: " + t);
            return false;
        }
    }

    /** 拿屏幕对象（多窗口/无窗口时返回 null，不影响主流程）。 */
    private android.view.Display getDisplaySafely() {
        try {
            android.content.Context c = getContext();
            if (android.os.Build.VERSION.SDK_INT >= 28 && c instanceof android.app.Activity) {
                return ((android.app.Activity) c).getDisplay();
            }
            android.view.WindowManager wm = (android.view.WindowManager)
                    c.getSystemService(android.content.Context.WINDOW_SERVICE);
            return wm == null ? null : wm.getDefaultDisplay();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 源画面尺寸变化（主线程调用）。 */
    void setSourceSize(int w, int h) {
        if (w == srcW && h == srcH) return;
        srcW = w;
        srcH = h;
        requestLayout();
    }

    /** 应用设置页参数（主线程调用）。 */
    void applySettings(boolean fsr, int fsrSharpPct, int interpMode, int flowQuality, int targetFps,
                       int sharpPct, int scaleMode, int bright, int contrast, int sat) {
        boolean relayout = optScale != scaleMode;
        optFsr = fsr;
        optFsrSharp = Math.max(0, Math.min(100, fsrSharpPct)) / 100f;
        optInterpMode = SettingsStore.clamp(interpMode, 0, 2);
        optFlowQuality = SettingsStore.clamp(flowQuality, 0, 1);
        optTargetFps = SettingsStore.clamp(targetFps, 0, 240);
        optSharp = Math.max(0, Math.min(100, sharpPct)) / 100f;
        optScale = scaleMode;
        optBright = bright / 100f;
        optContrast = Math.max(0.2f, contrast / 100f);
        optSat = Math.max(0f, sat / 100f);
        if (relayout) requestLayout();
        // 设了目标帧率就顺带向系统申请匹配的刷新率（90Hz 屏上跑 60 张画面会 1.5 帧一换，轻易有抖动感）
        // View.setRequestedFrameRate 是 Android 12（API 31）才有的公开 API
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                setRequestedFrameRate(optTargetFps > 0 && optInterpMode != 0 ? optTargetFps : 0f);
            } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        try {
            Log.i(TAG, "gl context version: " + GLES20.glGetString(GLES20.GL_VERSION)
                    + " | shader: " + GLES20.glGetString(GLES20.GL_SHADING_LANGUAGE_VERSION));
        } catch (Throwable ignored) { }
        releaseGlObjects();
        quad = makeQuad();
        progOes = buildProgram(VS_MTX, FS_OES);
        try {
            android.view.Display d = getDisplaySafely();
            if (d != null) {
                double hz = d.getRefreshRate();
                if (hz > 20 && hz < 300) panelHz = hz;
            }
        } catch (Throwable ignored) { }
        progCopy = buildProgram(VS_PLAIN, FS_COPY);
        progBlend = buildProgram(VS_PLAIN, FS_BLEND);
        progEasu = buildProgram(VS_PLAIN, FS_EASU);
        progRcas = buildProgram(VS_PLAIN, FS_RCAS);
        progSharp = buildProgram(VS_PLAIN, FS_SHARP);
        flowBroken = false;
        if (gen == null) gen = new GlFrameGen();
        else gen.resetHistory();
        GLES20.glClearColor(0f, 0f, 0f, 1f);

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        st = new SurfaceTexture(oesTex);
        surface = new Surface(st);
        glReady = progOes != 0 || progCopy != 0;
        final Surface s = surface;
        post(() -> callback.onDecodeSurface(s));
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
    }

    private void releaseGlObjects() {
        if (surface != null) {
            try { surface.release(); } catch (Throwable ignored) { }
            surface = null;
        }
        if (st != null) {
            try { st.release(); } catch (Throwable ignored) { }
            st = null;
        }
        int[] fbos = {curFbo, prevFbo, blendFbo, upFbo};
        for (int f : fbos) if (f != 0) GLES20.glDeleteFramebuffers(1, new int[]{f}, 0);
        int[] texs = {curTex, prevTex, blendTex, upTex};
        for (int t : texs) if (t != 0) GLES20.glDeleteTextures(1, new int[]{t}, 0);
        if (oesTex != 0) GLES20.glDeleteTextures(1, new int[]{oesTex}, 0);
        if (gen != null) {
            gen.release();
            gen = null;
        }
        int[] progs = {progOes, progCopy, progBlend, progEasu, progRcas, progSharp};
        for (int p : progs) if (p != 0) GLES20.glDeleteProgram(p);
        curFbo = prevFbo = blendFbo = upFbo = 0;
        curTex = prevTex = blendTex = upTex = 0;
        progOes = progCopy = progBlend = progEasu = progRcas = progSharp = 0;
        oesTex = 0;
        curW = curH = upW = upH = 0;
        hasCur = hasPrev = false;
        lastTs = -1;
    }

    // ================= 每帧渲染 =================

    @Override
    public void onDrawFrame(GL10 gl) {
        int vw = getWidth(), vh = getHeight();
        GLES20.glViewport(0, 0, vw, vh);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (st == null || vw <= 0 || vh <= 0) return;

        st.updateTexImage();
        long ts = st.getTimestamp();
        boolean newFrame = ts != 0 && ts != lastTs;
        if (newFrame) lastTs = ts;
        st.getTransformMatrix(mtx);

        int sw = srcW, sh = srcH;
        if (sw <= 0 || sh <= 0) return;
        ensureSrcTargets(sw, sh);

        long nowNs = System.nanoTime();
        tickCount++;
        if (newFrame) {
            if (lastNewNs != 0) {
                double dtMs = (nowNs - lastNewNs) / 1e6;
                if (dtMs > 4 && dtMs < 250) {
                    frameIntervalMs = frameIntervalMs * 0.85 + dtMs * 0.15;
                }
            }
            lastNewNs = nowNs;

            // 交换 cur / prev：旧 cur 变成 prev，新帧画进新的 cur
            int tf = curFbo, tt = curTex;
            curFbo = prevFbo;
            curTex = prevTex;
            prevFbo = tf;
            prevTex = tt;
            hasPrev = hasCur;

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, curFbo);
            GLES20.glViewport(0, 0, sw, sh);
            drawOes();
            hasCur = true;
        }
        if (!hasCur) return;

        // ---- 补帧（帧混合 / 光流，按「目标帧率」均匀分格出帧）----
        double wantFps = optTargetFps > 0 ? optTargetFps : panelHz;
        if (wantFps < 10) wantFps = 10;
        // 只有源比目标慢才需要补；源已经够快就不动（也不增加延迟）
        boolean slow = frameIntervalMs > 1000.0 / wantFps * 1.05 && frameIntervalMs < 220.0;
        // 一张源帧的寿命里要铺几张画面（含真帧本身）：30fps 源 + 60 目标 = 2
        int per = (int) Math.round(frameIntervalMs / 1000.0 * wantFps);
        if (per < 1) per = 1;
        if (per > 8) per = 8;
        double alpha = (nowNs - lastNewNs) / 1e6 / frameIntervalMs;
        if (alpha < 0) alpha = 0;
        if (alpha > 1) alpha = 1;
        // 上一张出图到现在至少应该隔 1/目标帧率（留 4ms 容差给 vsync 抖动）
        long minGapNs = (long) (1e9 / wantFps);
        boolean gapOk = (nowNs - lastOutNs) >= (minGapNs - 4_000_000L);
        boolean interpOn = optInterpMode != 0 && hasPrev && slow;

        // 光流始终在新源帧时重算一次（不管这一刷要不要出帧），否则运动会落后
        boolean flowReady = false;
        if (optInterpMode == 2 && es3Available && !flowBroken && interpOn) {
            if (gen == null) gen = new GlFrameGen();
            gen.ensure(sw, sh, optFlowQuality == 1 ? 2 : 4);
            if (!gen.usable()) {
                flowBroken = true;          // 驱动不支持（编译/建目标失败），不再每帧重试
            } else {
                if (newFrame) gen.newFrame(curTex);
                flowReady = gen.ready();
            }
        }
        int srcTexId;
        if (newFrame) {
            // 真帧优先上屏，并重置这一帧的分格计数
            srcTexId = curTex;
            holdTex = curTex;
            emittedIdx = 1;
            lastOutNs = nowNs;
            flowLive = false;
        } else if (interpOn && emittedIdx < per && gapOk) {
            // 到了下一格：按格子位置（而不是实际经过时间）出帧，运动节奏才是均匀的
            double phase = emittedIdx / (double) per;
            srcTexId = holdTex != 0 ? holdTex : curTex;
            emittedIdx++;
            lastOutNs = nowNs;
            if (flowReady) {
                int mid = gen.warp(prevTex, curTex, (float) phase);
                if (mid != 0) {
                    srcTexId = mid;
                    holdTex = mid;
                    flowLive = true;
                    flowMs = gen.lastFlowMs();
                    warpMs = gen.lastWarpMs();
                    fpsGen++;
                } else {
                    flowLive = false;
                }
            }
            if (!flowLive) {
                ensureBlendTarget(sw, sh);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, blendFbo);
                GLES20.glViewport(0, 0, sw, sh);
                drawBlend(prevTex, curTex, (float) phase);
                srcTexId = blendTex;
                holdTex = blendTex;
                fpsGen++;
            }
        } else if (interpOn) {
            // 还没到下一格：继续显示上一张（不能退回真帧，否则画面会往回跳）
            srcTexId = holdTex != 0 ? holdTex : curTex;
            flowLive = false;
        } else {
            srcTexId = curTex;
            holdTex = curTex;
            flowLive = false;
        }

        // ---- FSR 超分 / 普通上屏 ----
        boolean fsr = optFsr && (vw > sw || vh > sh);
        if (fsr) {
            ensureUpTarget(vw, vh);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, upFbo);
            GLES20.glViewport(0, 0, upW, upH);
            drawEasu(srcTexId, sw, sh, upW, upH);

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, vw, vh);
            drawRcas(upTex, upW, upH, optFsrSharp * 2f);
        } else if (optSharp > 0.001f) {
            // 没放大时用「清晰度」（超分开启时由 RCAS 负责锐化，不叠两次）
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, vw, vh);
            drawSharp(srcTexId, sw, sh, optSharp);
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, vw, vh);
            drawCopy(srcTexId);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);

        // ---- 输出帧率统计（每 0.5 秒算一次）----
        long winNs = System.nanoTime();
        if (fpsWinNs == 0) fpsWinNs = winNs;
        if (newFrame) fpsSrc++;
        long el = winNs - fpsWinNs;
        if (el >= 500_000_000L) {
            displayFps = (fpsSrc + fpsGen) * 1e9 / (double) el;
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "pace ticks=" + tickCount + " src=" + fpsSrc + " gen=" + fpsGen
                        + " intervalMs=" + (int) frameIntervalMs + " per=" + per
                        + " slow=" + slow + " interp=" + interpOn + " out=" + (int) displayFps);
            }
            tickCount = 0;
            fpsSrc = 0;
            fpsGen = 0;
            fpsWinNs = winNs;
        }
    }

    // ================= 离屏缓存 =================

    private void ensureSrcTargets(int w, int h) {
        if (curFbo != 0 && curW == w && curH == h) return;
        releaseTarget(curFbo, curTex);
        releaseTarget(prevFbo, prevTex);
        int[] a = createTarget(w, h);
        int[] b = createTarget(w, h);
        curFbo = a[0]; curTex = a[1];
        prevFbo = b[0]; prevTex = b[1];
        curW = w; curH = h;
        hasCur = hasPrev = false;
    }

    private void ensureBlendTarget(int w, int h) {
        if (blendFbo != 0 && curW == w && curH == h) return;  // 与源缓存同尺寸
        releaseTarget(blendFbo, blendTex);
        int[] a = createTarget(w, h);
        blendFbo = a[0]; blendTex = a[1];
    }

    private void ensureUpTarget(int w, int h) {
        if (upFbo != 0 && upW == w && upH == h) return;
        releaseTarget(upFbo, upTex);
        int[] a = createTarget(w, h);
        upFbo = a[0]; upTex = a[1];
        upW = w; upH = h;
    }

    private static void releaseTarget(int fbo, int tex) {
        if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
        if (tex != 0) GLES20.glDeleteTextures(1, new int[]{tex}, 0);
    }

    /** 建一个 RGBA 离屏纹理 + FBO，返回 {fbo, tex}。 */
    private static int[] createTarget(int w, int h) {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        int[] fbo = new int[1];
        GLES20.glGenFramebuffers(1, fbo, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, tex[0], 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "FBO incomplete: 0x" + Integer.toHexString(status) + " " + w + "x" + h);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        return new int[]{fbo[0], tex[0]};
    }

    // ================= 绘制 =================

    private void drawOes() {
        if (progOes == 0) return;
        GLES20.glUseProgram(progOes);
        bindQuad(progOes);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glUniform1i(loc(progOes, "uTex"), 0);
        GLES20.glUniformMatrix4fv(loc(progOes, "uMtx"), 1, false, mtx, 0);
        GLES20.glUniform1f(loc(progOes, "uBright"), optBright);
        GLES20.glUniform1f(loc(progOes, "uContrast"), optContrast);
        GLES20.glUniform1f(loc(progOes, "uSat"), optSat);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void drawCopy(int tex) {
        if (progCopy == 0) return;
        GLES20.glUseProgram(progCopy);
        bindQuad(progCopy);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(loc(progCopy, "uTex"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void drawSharp(int tex, int sw, int sh, float amount) {
        if (progSharp == 0) {
            drawCopy(tex);
            return;
        }
        GLES20.glUseProgram(progSharp);
        bindQuad(progSharp);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(loc(progSharp, "uTex"), 0);
        GLES20.glUniform2f(loc(progSharp, "uTexel"), 1f / Math.max(1, sw), 1f / Math.max(1, sh));
        GLES20.glUniform1f(loc(progSharp, "uAmount"), amount);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void drawBlend(int prev, int cur, float alpha) {
        if (progBlend == 0) return;
        GLES20.glUseProgram(progBlend);
        bindQuad(progBlend);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prev);
        GLES20.glUniform1i(loc(progBlend, "uPrev"), 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cur);
        GLES20.glUniform1i(loc(progBlend, "uCur"), 1);
        GLES20.glUniform1f(loc(progBlend, "uAlpha"), alpha);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private void drawEasu(int tex, int sw, int sh, int dw, int dh) {
        if (progEasu == 0) return;
        GLES20.glUseProgram(progEasu);
        bindQuad(progEasu);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(loc(progEasu, "uSrc"), 0);
        GLES20.glUniform2f(loc(progEasu, "uSrcSize"), sw, sh);
        GLES20.glUniform2f(loc(progEasu, "uDstSize"), dw, dh);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void drawRcas(int tex, int dw, int dh, float sharp) {
        if (progRcas == 0) return;
        GLES20.glUseProgram(progRcas);
        bindQuad(progRcas);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(loc(progRcas, "uTex"), 0);
        GLES20.glUniform2f(loc(progRcas, "uDstSize"), dw, dh);
        GLES20.glUniform1f(loc(progRcas, "uSharp"), sharp);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    // ================= 工具 =================

    private static FloatBuffer makeQuad() {
        float[] v = {
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f,
        };
        FloatBuffer b = ByteBuffer.allocateDirect(v.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(v);
        b.position(0);
        return b;
    }

    private void bindQuad(int prog) {
        int aPos = GLES20.glGetAttribLocation(prog, "aPos");
        int aUv = GLES20.glGetAttribLocation(prog, "aUv");
        quad.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aUv);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(0);
    }

    private static int loc(int prog, String name) {
        return GLES20.glGetUniformLocation(prog, name);
    }

    private static int buildProgram(String vs, String fs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        if (v == 0 || f == 0) return 0;
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "program link failed: " + GLES20.glGetProgramInfoLog(p));
            GLES20.glDeleteProgram(p);
            p = 0;
        }
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        return p;
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "shader compile failed: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    // ================= 视图尺寸（缩放模式） =================

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int pw = MeasureSpec.getSize(widthMeasureSpec);
        int ph = MeasureSpec.getSize(heightMeasureSpec);
        int w = pw, h = ph;
        int sw = srcW, sh = srcH;
        if (sw > 0 && sh > 0 && pw > 0 && ph > 0) {
            int mode = optScale;
            if (mode == 0) {
                // 保持比例，尽量占满父容器（居中由父布局 Gravity.CENTER 负责）
                float sa = (float) sw / sh;
                float pa = (float) pw / ph;
                if (sa > pa) {
                    w = pw;
                    h = Math.round(pw / sa);
                } else {
                    h = ph;
                    w = Math.round(ph * sa);
                }
            } else if (mode == 2) {
                // 原始大小 1:1；父容器放不下时等比缩小
                w = Math.min(sw, pw);
                h = Math.min(sh, ph);
                float sa = (float) sw / sh;
                if ((float) w / h > sa) w = Math.round(h * sa);
                else h = Math.round(w / sa);
            }
            // mode == 1：铺满父容器，保持 w = pw, h = ph
        }
        setMeasuredDimension(Math.max(1, w), Math.max(1, h));
    }
}
