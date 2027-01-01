package com.mumulink.receiver;

import android.opengl.GLES20;
import android.opengl.GLES30;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;

/**
 * 内置光流补帧（安卓接收端版，算法等价于 PC 端 Core/Render/FrameGen/BuiltInFrameGen.cs 的方案 B）。
 *
 * 实现方式：**全部用 fragment shader + 半浮点渲染目标（FBO）**，不用 compute、不用 image load/store。
 * 原因：真机实测（Retroid Pocket Flip2 / Adreno 650 / OpenGL ES 3.2）驱动只允许把 r32f 当可写图像，
 * rgba8 / rgba16f / rg16f / r16f 全部报 "unsupported format on read/write image"；而 RGBA16F 作为
 * 颜色渲染目标 + 线性过滤是 GLES 3.0 必选项，所有 ES 3.x 设备（Adreno / Mali / PowerVR）都能用。
 *
 * 流程（每来一帧新画面跑一遍 1~9，每个屏幕刷新跑一遍 10）：
 *   1) 当前帧亮度降到 flow 分辨率（div×div 平均）；
 *   2) 再降 1/2、1/4 两级，凑成三级亮度金字塔（上一帧的同名数据按帧奇偶双缓冲保留）；
 *   3) 最粗一级大半径块匹配（抓大位移）；4) 中间一级在其基础上精修；
 *   5) flow 级再精修 + 抛物线亚像素拟合，同时把匹配残差塞进 .z；
 *   6) 流场 3×3 中值滤（去孤立错配）；7) 3×3 高斯（压块缝）；
 *   8) 前向-后向一致性 + 残差 + 越界 → 置信度；9) 置信度 3×3 平滑；
 *   10) 按相位 t 把 prev / cur 双向 warp 到中间时刻混合，低置信处回退到同位置最近的真帧。
 *
 * 对外接口（全部在 GL 线程调用）：
 *   ensure(w,h,div) → newFrame(curTex)（每来一帧）→ warp(prevTex, curTex, t)（每刷新一次，返回可上屏纹理）。
 *
 * GLSL 源码只允许 ASCII（含注释），部分驱动会因非 ASCII 字节编译失败。
 */
final class GlFrameGen {

    private static final String TAG = "MuMuGL";

    // 搜索半径（与 PC 端一致）
    private static final int COARSE_R2 = 10, COARSE_STEP2 = 2;
    private static final int COARSE_R = 4;
    private static final float OCCL_LO = 1.5f, OCCL_HI = 4.0f;
    private static final float ERR_LO = 0.05f, ERR_HI = 0.18f;

    private int w, h, div;                 // 源尺寸 / flow 分辨率分母（4 标准、2 精细）
    private int fw, fh, cw, ch, cw2, ch2;
    private int fineR = 2;

    private boolean broken;                // 编译/资源失败，上层自动回落帧混合
    private long frameIndex;
    private double lastFlowMs, lastWarpMs;

    private int prLumaFlow, prLumaDown, prFlowC2, prFlowC1, prFlowFine,
            prFlowMed, prFlowSmooth, prFlowConf, prConfSmooth, prWarp;
    private FloatBuffer quad;

    private final T[] lumaFlow = new T[2];
    private final T[] lumaC = new T[2];
    private final T[] lumaC2 = new T[2];
    private T flowFC2, flowFC1, flowFF, flowFMed, flowFSm;
    private T flowGC2, flowGC1, flowGF, flowGMed, flowGSm;
    private T confRaw, conf, mid;

    /** 一张 RGBA16F（或 RGBA8）渲染目标：纹理 + FBO。 */
    private static final class T {
        int tex, fbo;

        void free() {
            if (tex != 0) GLES20.glDeleteTextures(1, new int[]{tex}, 0);
            if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
            tex = 0;
            fbo = 0;
        }
    }

    // ================================ GLSL ================================

    private static final String VS =
            "#version 300 es\n" +
            "in vec2 aPos;\n" +
            "in vec2 aUv;\n" +
            "out vec2 vUv;\n" +
            "void main() {\n" +
            "    vUv = aUv;\n" +
            "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    private static final String FS_HDR =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp int;\n" +
            "in vec2 vUv;\n" +
            "out vec4 fragColor;\n";

    // 1) full-res RGBA -> flow-res luma (div x div box average), luma in .r
    private static final String FS_LUMA_FLOW = FS_HDR +
            "uniform sampler2D uSrc;\n" +
            "uniform int uW, uH, uDiv;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    int bx = id.x * uDiv;\n" +
            "    int by = id.y * uDiv;\n" +
            "    float sum = 0.0;\n" +
            "    for (int j = 0; j < uDiv; j++) {\n" +
            "        for (int i = 0; i < uDiv; i++) {\n" +
            "            ivec2 p = ivec2(min(bx + i, uW - 1), min(by + j, uH - 1));\n" +
            "            vec3 c = texelFetch(uSrc, p, 0).rgb;\n" +
            "            sum += dot(c, vec3(0.2126, 0.7152, 0.0722));\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(sum / float(uDiv * uDiv), 0.0, 0.0, 1.0);\n" +
            "}\n";

    // 1b) generic 2x2 luma downsample
    private static final String FS_LUMA_DOWN = FS_HDR +
            "uniform sampler2D uSrc;\n" +
            "uniform int uSW, uSH;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    int bx = id.x * 2;\n" +
            "    int by = id.y * 2;\n" +
            "    float sum = 0.0;\n" +
            "    for (int j = 0; j < 2; j++) {\n" +
            "        for (int i = 0; i < 2; i++) {\n" +
            "            ivec2 p = ivec2(min(bx + i, uSW - 1), min(by + j, uSH - 1));\n" +
            "            sum += texelFetch(uSrc, p, 0).r;\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(sum * 0.25, 0.0, 0.0, 1.0);\n" +
            "}\n";

    // 2a) coarsest block matching (wide search). flow stored in .xy
    private static final String FS_FLOW_C2 = FS_HDR +
            "uniform sampler2D uPrev, uCur;\n" +
            "uniform int uCW, uCH, uR, uStep;\n" +
            "float cost(ivec2 p, ivec2 d) {\n" +
            "    float c = 0.0;\n" +
            "    ivec2 hi = ivec2(uCW - 1, uCH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            ivec2 pc = clamp(p + ivec2(i, j), ivec2(0), hi);\n" +
            "            ivec2 pp = clamp(pc + d, ivec2(0), hi);\n" +
            "            c += abs(texelFetch(uCur, pc, 0).r - texelFetch(uPrev, pp, 0).r);\n" +
            "        }\n" +
            "    }\n" +
            "    return c + 0.003 * float(abs(d.x) + abs(d.y));\n" +
            "}\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    float best = 1e9;\n" +
            "    ivec2 bestD = ivec2(0);\n" +
            "    for (int dy = -uR; dy <= uR; dy += uStep) {\n" +
            "        for (int dx = -uR; dx <= uR; dx += uStep) {\n" +
            "            float c = cost(id, ivec2(dx, dy));\n" +
            "            if (c < best) { best = c; bestD = ivec2(dx, dy); }\n" +
            "        }\n" +
            "    }\n" +
            "    ivec2 base = bestD;\n" +
            "    for (int ry = -1; ry <= 1; ry++) {\n" +
            "        for (int rx = -1; rx <= 1; rx++) {\n" +
            "            if (rx == 0 && ry == 0) continue;\n" +
            "            ivec2 d = base + ivec2(rx, ry);\n" +
            "            float c = cost(id, d);\n" +
            "            if (c < best) { best = c; bestD = d; }\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(float(bestD.x), float(bestD.y), 0.0, 1.0);\n" +
            "}\n";

    // 2b) coarse block matching, initialised from the coarsest level
    private static final String FS_FLOW_C1 = FS_HDR +
            "uniform sampler2D uPrev, uCur, uInit;\n" +
            "uniform int uCW, uCH, uCW2, uCH2, uR;\n" +
            "float cost(ivec2 p, ivec2 d) {\n" +
            "    float c = 0.0;\n" +
            "    ivec2 hi = ivec2(uCW - 1, uCH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            ivec2 pc = clamp(p + ivec2(i, j), ivec2(0), hi);\n" +
            "            ivec2 pp = clamp(pc + d, ivec2(0), hi);\n" +
            "            c += abs(texelFetch(uCur, pc, 0).r - texelFetch(uPrev, pp, 0).r);\n" +
            "        }\n" +
            "    }\n" +
            "    return c + 0.003 * float(abs(d.x) + abs(d.y));\n" +
            "}\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    ivec2 q = ivec2(min(id.x >> 1, uCW2 - 1), min(id.y >> 1, uCH2 - 1));\n" +
            "    vec2 iv = texelFetch(uInit, q, 0).xy * 2.0;\n" +
            "    ivec2 init = ivec2(floor(iv.x + 0.5), floor(iv.y + 0.5));\n" +
            "    float best = cost(id, ivec2(0));\n" +
            "    ivec2 bestD = ivec2(0);\n" +
            "    for (int dy = -uR; dy <= uR; dy++) {\n" +
            "        for (int dx = -uR; dx <= uR; dx++) {\n" +
            "            ivec2 d = init + ivec2(dx, dy);\n" +
            "            float c = cost(id, d);\n" +
            "            if (c < best) { best = c; bestD = d; }\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(float(bestD.x), float(bestD.y), 0.0, 1.0);\n" +
            "}\n";

    // 3) refine at flow res; residual packed into .z
    private static final String FS_FLOW_FINE = FS_HDR +
            "uniform sampler2D uPrev, uCur, uLow;\n" +
            "uniform int uFW, uFH, uCW, uCH, uR, uRatio;\n" +
            "float cost(ivec2 p, ivec2 d) {\n" +
            "    float c = 0.0;\n" +
            "    ivec2 hi = ivec2(uFW - 1, uFH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            ivec2 pc = clamp(p + ivec2(i, j), ivec2(0), hi);\n" +
            "            ivec2 pp = clamp(pc + d, ivec2(0), hi);\n" +
            "            c += abs(texelFetch(uCur, pc, 0).r - texelFetch(uPrev, pp, 0).r);\n" +
            "        }\n" +
            "    }\n" +
            "    return c + 0.003 * float(abs(d.x) + abs(d.y));\n" +
            "}\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    ivec2 low = ivec2(min(id.x / uRatio, uCW - 1), min(id.y / uRatio, uCH - 1));\n" +
            "    vec2 lv = texelFetch(uLow, low, 0).xy * float(uRatio);\n" +
            "    ivec2 init = ivec2(floor(lv.x + 0.5), floor(lv.y + 0.5));\n" +
            "    float best = cost(id, init);\n" +
            "    ivec2 bestD = init;\n" +
            "    for (int ry = -uR; ry <= uR; ry++) {\n" +
            "        for (int rx = -uR; rx <= uR; rx++) {\n" +
            "            if (rx == 0 && ry == 0) continue;\n" +
            "            ivec2 d = init + ivec2(rx, ry);\n" +
            "            float c = cost(id, d);\n" +
            "            if (c < best) { best = c; bestD = d; }\n" +
            "        }\n" +
            "    }\n" +
            "    float cL = cost(id, bestD + ivec2(-1, 0));\n" +
            "    float cR = cost(id, bestD + ivec2(1, 0));\n" +
            "    float cM = cost(id, bestD + ivec2(0, -1));\n" +
            "    float cP = cost(id, bestD + ivec2(0, 1));\n" +
            "    float denX = 2.0 * (cL - 2.0 * best + cR);\n" +
            "    float denY = 2.0 * (cM - 2.0 * best + cP);\n" +
            "    float sx = denX > 1e-4 ? (cL - cR) / denX : 0.0;\n" +
            "    float sy = denY > 1e-4 ? (cM - cP) / denY : 0.0;\n" +
            "    sx = clamp(sx, -0.5, 0.5);\n" +
            "    sy = clamp(sy, -0.5, 0.5);\n" +
            "    float pen = 0.003 * (float(abs(bestD.x)) + float(abs(bestD.y)));\n" +
            "    float err = clamp((best - pen) / 9.0, 0.0, 1.0);\n" +
            "    fragColor = vec4(float(bestD.x) + sx, float(bestD.y) + sy, err, 1.0);\n" +
            "}\n";

    // 4) 3x3 median of the vector field (kills isolated mis-matched blocks)
    private static final String FS_FLOW_MED = FS_HDR +
            "uniform sampler2D uSrc;\n" +
            "uniform int uFW, uFH;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    float vx[9];\n" +
            "    float vy[9];\n" +
            "    int k = 0;\n" +
            "    ivec2 hi = ivec2(uFW - 1, uFH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            vec2 c = texelFetch(uSrc, clamp(id + ivec2(i, j), ivec2(0), hi), 0).xy;\n" +
            "            vx[k] = c.x;\n" +
            "            vy[k] = c.y;\n" +
            "            k++;\n" +
            "        }\n" +
            "    }\n" +
            "    for (int a = 0; a < 8; a++) {\n" +
            "        for (int b = 0; b < 8 - a; b++) {\n" +
            "            if (vx[b] > vx[b + 1]) { float t = vx[b]; vx[b] = vx[b + 1]; vx[b + 1] = t; }\n" +
            "            if (vy[b] > vy[b + 1]) { float t = vy[b]; vy[b] = vy[b + 1]; vy[b + 1] = t; }\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(vx[4], vy[4], 0.0, 1.0);\n" +
            "}\n";

    // 4b) 3x3 gaussian blend of the vector field (softens block seams)
    private static final String FS_FLOW_SMOOTH = FS_HDR +
            "uniform sampler2D uSrc;\n" +
            "uniform int uFW, uFH;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    vec2 acc = vec2(0.0);\n" +
            "    float ws = 0.0;\n" +
            "    ivec2 hi = ivec2(uFW - 1, uFH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            float wl = (i == 0 && j == 0) ? 4.0 : ((i == 0 || j == 0) ? 2.0 : 1.0);\n" +
            "            acc += texelFetch(uSrc, clamp(id + ivec2(i, j), ivec2(0), hi), 0).xy * wl;\n" +
            "            ws += wl;\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(acc / ws, 0.0, 1.0);\n" +
            "}\n";

    // 5) confidence: forward-backward consistency + residual + out of range
    private static final String FS_FLOW_CONF = FS_HDR +
            "uniform sampler2D uF, uG;\n" +
            "uniform int uFW, uFH;\n" +
            "uniform float uOcclLo, uOcclHi, uErrLo, uErrHi;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    vec4 f = texelFetch(uF, id, 0);\n" +
            "    vec2 gpos = vec2(float(id.x), float(id.y)) + f.xy + 0.5;\n" +
            "    vec2 uv = gpos / vec2(float(uFW), float(uFH));\n" +
            "    vec4 g = textureLod(uG, uv, 0.0);\n" +
            "    float rc = length(f.xy + g.xy);\n" +
            "    float occ = smoothstep(uOcclLo, uOcclHi, rc);\n" +
            "    float err = max(f.z, g.z);\n" +
            "    float lowm = smoothstep(uErrLo, uErrHi, err);\n" +
            "    vec2 src = vec2(float(id.x), float(id.y)) + f.xy;\n" +
            "    float outr = 0.0;\n" +
            "    if (src.x < 0.0 || src.y < 0.0 || src.x > float(uFW - 1) || src.y > float(uFH - 1)) outr = 1.0;\n" +
            "    float c = clamp((1.0 - occ) * (1.0 - lowm) * (1.0 - outr), 0.0, 1.0);\n" +
            "    fragColor = vec4(c, 0.0, 0.0, 1.0);\n" +
            "}\n";

    // 5b) 3x3 blur of the confidence mask
    private static final String FS_CONF_SMOOTH = FS_HDR +
            "uniform sampler2D uSrc;\n" +
            "uniform int uFW, uFH;\n" +
            "void main() {\n" +
            "    ivec2 id = ivec2(gl_FragCoord.xy);\n" +
            "    float acc = 0.0;\n" +
            "    ivec2 hi = ivec2(uFW - 1, uFH - 1);\n" +
            "    for (int j = -1; j <= 1; j++) {\n" +
            "        for (int i = -1; i <= 1; i++) {\n" +
            "            acc += texelFetch(uSrc, clamp(id + ivec2(i, j), ivec2(0), hi), 0).r;\n" +
            "        }\n" +
            "    }\n" +
            "    fragColor = vec4(acc / 9.0, 0.0, 0.0, 1.0);\n" +
            "}\n";

    // 6) bidirectional warp + blend at phase t, with confidence fallback (full res)
    private static final String FS_WARP = FS_HDR +
            "uniform sampler2D uPrev, uCur, uFlow, uConf;\n" +
            "uniform vec2 uSize;\n" +
            "uniform float uPhase, uFlowDiv;\n" +
            "void main() {\n" +
            "    vec2 uv = vUv;\n" +
            "    float t = uPhase;\n" +
            "    vec2 o = textureLod(uFlow, uv, 0.0).xy;\n" +
            "    float fd = uFlowDiv;\n" +
            "    vec2 pos = uv * uSize;\n" +
            "    vec2 uvP = (pos + o * (fd * t)) / uSize;\n" +
            "    vec2 uvC = (pos - o * (fd * (1.0 - t))) / uSize;\n" +
            "    vec3 cp = textureLod(uPrev, uvP, 0.0).rgb;\n" +
            "    vec3 cc = textureLod(uCur, uvC, 0.0).rgb;\n" +
            "    vec3 col = mix(cp, cc, t);\n" +
            "    float lp = dot(cp, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    float lc = dot(cc, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    float bias = clamp((abs(lp - lc) - 0.18) * 3.0, 0.0, 1.0) * 0.5;\n" +
            "    col = mix(col, cc, bias);\n" +
            "    float c = textureLod(uConf, uv, 0.0).r;\n" +
            "    float wm = smoothstep(0.05, 0.6, c);\n" +
            "    vec3 fp = textureLod(uPrev, uv, 0.0).rgb;\n" +
            "    vec3 fc = textureLod(uCur, uv, 0.0).rgb;\n" +
            "    vec3 fallback = (t < 0.5) ? fp : fc;\n" +
            "    col = mix(fallback, col, wm);\n" +
            "    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);\n" +
            "}\n";

    // ================================ 生命周期 ================================

    /** 尺寸或精度档位变化时重建资源；失败置 broken（上层回落帧混合）。 */
    void ensure(int width, int height, int flowDiv) {
        if (width == w && height == h && flowDiv == div && (broken || prWarp != 0)) return;
        release();
        w = width;
        h = height;
        div = flowDiv == 2 ? 2 : 4;
        fineR = div == 2 ? 3 : 2;
        if (w < 64 || h < 64) {
            broken = true;
            return;
        }
        fw = Math.max(8, w / div);
        fh = Math.max(8, h / div);
        cw = Math.max(4, fw / 2);
        ch = Math.max(4, fh / 2);
        cw2 = Math.max(4, cw / 2);
        ch2 = Math.max(4, ch / 2);

        quad = makeQuad();
        prLumaFlow = program(VS, FS_LUMA_FLOW, "lumaFlow");
        prLumaDown = program(VS, FS_LUMA_DOWN, "lumaDown");
        prFlowC2 = program(VS, FS_FLOW_C2, "flowC2");
        prFlowC1 = program(VS, FS_FLOW_C1, "flowC1");
        prFlowFine = program(VS, FS_FLOW_FINE, "flowFine");
        prFlowMed = program(VS, FS_FLOW_MED, "flowMed");
        prFlowSmooth = program(VS, FS_FLOW_SMOOTH, "flowSmooth");
        prFlowConf = program(VS, FS_FLOW_CONF, "flowConf");
        prConfSmooth = program(VS, FS_CONF_SMOOTH, "confSmooth");
        prWarp = program(VS, FS_WARP, "warp");
        if (prLumaFlow == 0 || prLumaDown == 0 || prFlowC2 == 0 || prFlowC1 == 0
                || prFlowFine == 0 || prFlowMed == 0 || prFlowSmooth == 0
                || prFlowConf == 0 || prConfSmooth == 0 || prWarp == 0) {
            broken = true;
            Log.w(TAG, "framegen programs unavailable for " + w + "x" + h);
            return;
        }
        lumaFlow[0] = target(fw, fh, false);
        lumaFlow[1] = target(fw, fh, false);
        lumaC[0] = target(cw, ch, false);
        lumaC[1] = target(cw, ch, false);
        lumaC2[0] = target(cw2, ch2, false);
        lumaC2[1] = target(cw2, ch2, false);
        flowFC2 = target(cw2, ch2, false);
        flowFC1 = target(cw, ch, false);
        flowFF = target(fw, fh, false);
        flowFMed = target(fw, fh, false);
        flowFSm = target(fw, fh, true);
        flowGC2 = target(cw2, ch2, false);
        flowGC1 = target(cw, ch, false);
        flowGF = target(fw, fh, false);
        flowGMed = target(fw, fh, false);
        flowGSm = target(fw, fh, true);
        confRaw = target(fw, fh, false);
        conf = target(fw, fh, true);
        mid = target(w, h, true);
        if (!targetOk(lumaFlow[0]) || !targetOk(mid)) {
            broken = true;
            Log.w(TAG, "framegen FBO incomplete (RGBA16F render target unsupported?)");
            return;
        }
        frameIndex = 0;
        broken = false;
        Log.i(TAG, "framegen ready " + w + "x" + h + " flow=" + fw + "x" + fh + " div=" + div);
    }

    boolean usable() {
        return !broken && prWarp != 0;
    }

    /** 至少要有两帧才算得出光流。 */
    boolean ready() {
        return usable() && frameIndex >= 1;
    }

    double lastFlowMs() {
        return lastFlowMs;
    }

    double lastWarpMs() {
        return lastWarpMs;
    }

    /** 每来一帧新画面调一次：建当前帧金字塔，并在已有上一帧时算双向光流。 */
    void newFrame(int curRgbaTex) {
        if (broken) return;
        long t0 = System.nanoTime();
        int slot = (int) (frameIndex & 1);
        int prevSlot = slot ^ 1;
        T cur0 = lumaFlow[slot], prv0 = lumaFlow[prevSlot];
        T cur1 = lumaC[slot], prv1 = lumaC[prevSlot];
        T cur2 = lumaC2[slot], prv2 = lumaC2[prevSlot];

        lumaFlowStage(curRgbaTex, cur0);
        downsample(cur0, fw, fh, cur1, cw, ch);
        downsample(cur1, cw, ch, cur2, cw2, ch2);

        if (frameIndex >= 1) {
            // forward F: cur(p) ~ prev(p + F)
            flowC2(prv2, cur2, flowFC2, cw2, ch2);
            flowC1(prv1, cur1, flowFC2, flowFC1);
            flowFine(prv0, cur0, flowFC1, flowFF);
            med(flowFF, flowFMed);
            smoothStage(flowFMed, flowFSm);
            // reverse G: prev(q) ~ cur(q + G)
            flowC2(cur2, prv2, flowGC2, cw2, ch2);
            flowC1(cur1, prv1, flowGC2, flowGC1);
            flowFine(cur0, prv0, flowGC1, flowGF);
            med(flowGF, flowGMed);
            smoothStage(flowGMed, flowGSm);
            confidence();
            if (Log.isLoggable(TAG, Log.DEBUG) && (frameIndex % 30L) == 0L) {
                logFlowEnergy();
            }
        }
        frameIndex++;
        lastFlowMs = lastFlowMs * 0.8 + (System.nanoTime() - t0) / 1e6 * 0.2;
    }

    /** 每个屏幕刷新建一张中间帧，返回可直接上屏的 RGBA 纹理。 */
    int warp(int prevRgbaTex, int curRgbaTex, float phase) {
        if (broken || frameIndex < 1) return 0;
        long t0 = System.nanoTime();
        resetSamplers();
        GLES20.glUseProgram(prWarp);
        set1i(prWarp, "uPrev", 0);
        set1i(prWarp, "uCur", 1);
        set1i(prWarp, "uFlow", 2);
        set1i(prWarp, "uConf", 3);
        set2f(prWarp, "uSize", (float) w, (float) h);
        set1f(prWarp, "uPhase", Math.max(0f, Math.min(1f, phase)));
        set1f(prWarp, "uFlowDiv", (float) div);
        bind(0, prevRgbaTex);
        bind(1, curRgbaTex);
        bind(2, flowFSm.tex);
        bind(3, conf.tex);
        drawTo(prWarp, mid, w, h);
        lastWarpMs = lastWarpMs * 0.8 + (System.nanoTime() - t0) / 1e6 * 0.2;
        return mid.tex;
    }

    /** 断线重连 / 换分辨率前清历史，避免拿旧画面算流。 */
    void resetHistory() {
        frameIndex = 0;
    }

    void release() {
        for (int i = 0; i < 2; i++) {
            if (lumaFlow[i] != null) lumaFlow[i].free();
            if (lumaC[i] != null) lumaC[i].free();
            if (lumaC2[i] != null) lumaC2[i].free();
            lumaFlow[i] = lumaC[i] = lumaC2[i] = null;
        }
        T[] all = {flowFC2, flowFC1, flowFF, flowFMed, flowFSm,
                flowGC2, flowGC1, flowGF, flowGMed, flowGSm, confRaw, conf, mid};
        for (T t : all) if (t != null) t.free();
        flowFC2 = flowFC1 = flowFF = flowFMed = flowFSm = null;
        flowGC2 = flowGC1 = flowGF = flowGMed = flowGSm = null;
        confRaw = conf = mid = null;
        int[] progs = {prLumaFlow, prLumaDown, prFlowC2, prFlowC1, prFlowFine,
                prFlowMed, prFlowSmooth, prFlowConf, prConfSmooth, prWarp};
        for (int p : progs) if (p != 0) GLES20.glDeleteProgram(p);
        prLumaFlow = prLumaDown = prFlowC2 = prFlowC1 = prFlowFine = 0;
        prFlowMed = prFlowSmooth = prFlowConf = prConfSmooth = prWarp = 0;
        frameIndex = 0;
        broken = false;
    }

    // ================================ 各阶段 ================================

    private void lumaFlowStage(int srcTex, T dst) {
        resetSamplers();
        GLES20.glUseProgram(prLumaFlow);
        set1i(prLumaFlow, "uSrc", 0);
        set1i(prLumaFlow, "uW", w);
        set1i(prLumaFlow, "uH", h);
        set1i(prLumaFlow, "uDiv", div);
        bind(0, srcTex);
        drawTo(prLumaFlow, dst, fw, fh);
    }

    private void downsample(T src, int sw, int sh, T dst, int dw, int dh) {
        resetSamplers();
        GLES20.glUseProgram(prLumaDown);
        set1i(prLumaDown, "uSrc", 0);
        set1i(prLumaDown, "uSW", sw);
        set1i(prLumaDown, "uSH", sh);
        bind(0, src.tex);
        drawTo(prLumaDown, dst, dw, dh);
    }

    private void flowC2(T prev, T cur, T dst, int tw, int th) {
        resetSamplers();
        GLES20.glUseProgram(prFlowC2);
        set1i(prFlowC2, "uPrev", 0);
        set1i(prFlowC2, "uCur", 1);
        set1i(prFlowC2, "uCW", tw);
        set1i(prFlowC2, "uCH", th);
        set1i(prFlowC2, "uR", COARSE_R2);
        set1i(prFlowC2, "uStep", COARSE_STEP2);
        bind(0, prev.tex);
        bind(1, cur.tex);
        drawTo(prFlowC2, dst, tw, th);
    }

    private void flowC1(T prev, T cur, T init, T dst) {
        resetSamplers();
        GLES20.glUseProgram(prFlowC1);
        set1i(prFlowC1, "uPrev", 0);
        set1i(prFlowC1, "uCur", 1);
        set1i(prFlowC1, "uInit", 2);
        set1i(prFlowC1, "uCW", cw);
        set1i(prFlowC1, "uCH", ch);
        set1i(prFlowC1, "uCW2", cw2);
        set1i(prFlowC1, "uCH2", ch2);
        set1i(prFlowC1, "uR", COARSE_R);
        bind(0, prev.tex);
        bind(1, cur.tex);
        bind(2, init.tex);
        drawTo(prFlowC1, dst, cw, ch);
    }

    private void flowFine(T prev, T cur, T low, T dst) {
        resetSamplers();
        GLES20.glUseProgram(prFlowFine);
        set1i(prFlowFine, "uPrev", 0);
        set1i(prFlowFine, "uCur", 1);
        set1i(prFlowFine, "uLow", 2);
        set1i(prFlowFine, "uFW", fw);
        set1i(prFlowFine, "uFH", fh);
        set1i(prFlowFine, "uCW", cw);
        set1i(prFlowFine, "uCH", ch);
        set1i(prFlowFine, "uR", fineR);
        set1i(prFlowFine, "uRatio", 2);
        bind(0, prev.tex);
        bind(1, cur.tex);
        bind(2, low.tex);
        drawTo(prFlowFine, dst, fw, fh);
    }

    private void med(T src, T dst) {
        resetSamplers();
        GLES20.glUseProgram(prFlowMed);
        set1i(prFlowMed, "uSrc", 0);
        set1i(prFlowMed, "uFW", fw);
        set1i(prFlowMed, "uFH", fh);
        bind(0, src.tex);
        drawTo(prFlowMed, dst, fw, fh);
    }

    private void smoothStage(T src, T dst) {
        resetSamplers();
        GLES20.glUseProgram(prFlowSmooth);
        set1i(prFlowSmooth, "uSrc", 0);
        set1i(prFlowSmooth, "uFW", fw);
        set1i(prFlowSmooth, "uFH", fh);
        bind(0, src.tex);
        drawTo(prFlowSmooth, dst, fw, fh);
    }

    private void confidence() {
        resetSamplers();
        GLES20.glUseProgram(prFlowConf);
        set1i(prFlowConf, "uF", 0);
        set1i(prFlowConf, "uG", 1);
        set1i(prFlowConf, "uFW", fw);
        set1i(prFlowConf, "uFH", fh);
        set1f(prFlowConf, "uOcclLo", OCCL_LO);
        set1f(prFlowConf, "uOcclHi", OCCL_HI);
        set1f(prFlowConf, "uErrLo", ERR_LO);
        set1f(prFlowConf, "uErrHi", ERR_HI);
        bind(0, flowFSm.tex);
        bind(1, flowGSm.tex);
        drawTo(prFlowConf, confRaw, fw, fh);

        resetSamplers();
        GLES20.glUseProgram(prConfSmooth);
        set1i(prConfSmooth, "uSrc", 0);
        set1i(prConfSmooth, "uFW", fw);
        set1i(prConfSmooth, "uFH", fh);
        bind(0, confRaw.tex);
        drawTo(prConfSmooth, conf, fw, fh);
    }

    /**
     * 调试用（adb shell setprop log.tag.MuMuGL DEBUG 才跑）：回读流场中心区块，
     * 算平均位移，用来确认光流真的在跟踪运动（而不是全零退化成普通叠帧）。
     */
    private void logFlowEnergy() {
        try {
            double e2 = flowEnergy(flowFC2, cw2, ch2);
            double e1 = flowEnergy(flowFC1, cw, ch);
            double eF = flowEnergy(flowFF, fw, fh);
            double eS = flowEnergy(flowFSm, fw, fh);
            double dl = lumaDiff(lumaFlow[0], lumaFlow[1], fw, fh);
            double dc = lumaDiff(lumaC2[0], lumaC2[1], cw2, ch2);
            Log.d(TAG, "flow c2=" + fmt(e2) + " c1=" + fmt(e1) + " fine=" + fmt(eF)
                    + " sm=" + fmt(eS) + " | lumaDiff=" + fmt(dl) + " c2Diff=" + fmt(dc)
                    + " | conf=" + fmt(chanMean(conf, fw, fh, 0))
                    + " | luma0=" + fmt(chanMean(lumaFlow[0], fw, fh, 0))
                    + " luma1=" + fmt(chanMean(lumaFlow[1], fw, fh, 0))
                    + " mid=" + fmt(chanMean(mid, w, h, 0)));
        } catch (Throwable t) {
            Log.w(TAG, "flow readback failed: " + t);
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.US, "%.3f", v);
    }

    /** 读回整张流场纹理，算平均位移长度（中心区块往往是纯色背景，测不出运动）。 */
    private static double flowEnergy(T t, int w, int h) {
        int n = w, m = h;
        int x0 = 0, y0 = 0;
        java.nio.ShortBuffer b = readBox(t, x0, y0, n, m);
        double sum = 0, peak = 0;
        for (int i = 0; i < n * m; i++) {
            float x = Half.toFloat(b.get(i * 4));
            float y = Half.toFloat(b.get(i * 4 + 1));
            double d = Math.sqrt(x * x + y * y);
            sum += d;
            if (d > peak) peak = d;
        }
        return sum / (n * m) + peak * 1e-6;   // peak 另走日志，这里只保均值
    }

    /** 两张亮度纹理的平均绝对差（用来确认上一帧/当前帧真的不一样）。 */
    private static double lumaDiff(T a, T b, int w, int h) {
        int n = w, m = h;
        java.nio.ShortBuffer ba = readBox(a, 0, 0, n, m);
        java.nio.ShortBuffer bb = readBox(b, 0, 0, n, m);
        double sum = 0;
        for (int i = 0; i < n * m; i++) {
            sum += Math.abs(Half.toFloat(ba.get(i * 4)) - Half.toFloat(bb.get(i * 4)));
        }
        return sum / (n * m);
    }

    private static double chanMean(T t, int w, int h, int chan) {
        int n = Math.min(64, w), m = Math.min(64, h);
        int x0 = (w - n) / 2, y0 = (h - m) / 2;
        java.nio.ShortBuffer b = readBox(t, x0, y0, n, m);
        double sum = 0;
        for (int i = 0; i < n * m; i++) sum += Half.toFloat(b.get(i * 4 + chan));
        return sum / (n * m);
    }

    private static java.nio.ShortBuffer readBox(T t, int x0, int y0, int n, int m) {
        java.nio.ShortBuffer buf = java.nio.ByteBuffer
                .allocateDirect(n * m * 4 * 2)
                .order(java.nio.ByteOrder.nativeOrder()).asShortBuffer();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo);
        GLES20.glReadPixels(x0, y0, n, m, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, buf);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        buf.position(0);
        return buf;
    }

    /** 半浮点（16 位）转 float，只用整数运算，不依赖 Android 版本。 */
    private static final class Half {
        static float toFloat(short h) {
            int x = h & 0xFFFF;
            int sign = (x >> 15) & 1;
            int exp = (x >> 10) & 0x1F;
            int mant = x & 0x3FF;
            if (exp == 0) {
                if (mant == 0) return sign == 0 ? 0f : -0f;
                double v = mant / 1024.0 * Math.pow(2, -14);
                return (float) (sign == 0 ? v : -v);
            }
            if (exp == 31) return mant == 0 ? (sign == 0 ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY)
                    : Float.NaN;
            int f = (sign << 31) | ((exp + 112) << 23) | (mant << 13);
            return Float.intBitsToFloat(f);
        }
    }

    // ================================ GL 工具 ================================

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

    private void bind(int unit, int tex) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
    }

    /**
     * 每个阶段开画前先把采样单元清空：目标纹理很可能还挂在上一阶段的采样单元上，
     * 同一帧里既当采样又当渲染目标是未定义行为（驱动会直接丢掉这次绘制，
     * 真机上表现为流场永远全零）。同 PC 端 L-46 那个残留绑定坑。
     */
    private static void resetSamplers() {
        for (int u = 0; u < 4; u++) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + u);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        }
    }

    /** 绑定目标 FBO、画一个全屏四边形（调用前已 glUseProgram 并设好 uniform）。 */
    private void drawTo(int prog, T dst, int tw, int th) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dst.fbo);
        GLES20.glViewport(0, 0, tw, th);
        GLES20.glDisable(GLES20.GL_BLEND);
        int aPos = GLES20.glGetAttribLocation(prog, "aPos");
        int aUv = GLES20.glGetAttribLocation(prog, "aUv");
        quad.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aUv);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private final HashMap<String, Integer> locCache = new HashMap<String, Integer>();

    private int loc(int prog, String name) {
        String key = prog + "/" + name;
        Integer v = locCache.get(key);
        if (v == null) {
            v = GLES20.glGetUniformLocation(prog, name);
            locCache.put(key, v);
        }
        return v;
    }

    private void set1i(int prog, String name, int v) {
        GLES20.glUniform1i(loc(prog, name), v);
    }

    private void set1f(int prog, String name, float v) {
        GLES20.glUniform1f(loc(prog, name), v);
    }

    private void set2f(int prog, String name, float x, float y) {
        GLES20.glUniform2f(loc(prog, name), x, y);
    }

    /** 半浮点渲染目标（linear=true 时线性过滤：流场 / 置信度 / 中间帧要硬件插值）。 */
    private static T target(int w, int h, boolean linear) {
        T t = new T();
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        t.tex = tex[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.tex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null);
        int f = linear ? GLES20.GL_LINEAR : GLES20.GL_NEAREST;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, f);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, f);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        int[] fbo = new int[1];
        GLES20.glGenFramebuffers(1, fbo, 0);
        t.fbo = fbo[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, t.tex, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        return t;
    }

    private static boolean targetOk(T t) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo);
        int st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        return st == GLES20.GL_FRAMEBUFFER_COMPLETE;
    }

    private static int program(String vs, String fs, String name) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        if (v == 0 || f == 0) {
            Log.w(TAG, name + " shader failed");
            return 0;
        }
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, name + " link failed: " + GLES20.glGetProgramInfoLog(p));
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
}
