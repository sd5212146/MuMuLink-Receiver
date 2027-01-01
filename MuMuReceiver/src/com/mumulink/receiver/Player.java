package com.mumulink.receiver;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 接收端播放核心，支持两种来源：
 *  - 电脑投送：连上电脑 MuMuLink 的「投送转播」服务（TCP 27184），电脑端转发原始
 *    H.264 / H.265 帧（Annex-B）和解码好的 PCM（48kHz/2ch/16bit）。
 *  - 直连掌机：本机自己当 ADB 主机连掌机的无线调试端口（默认 5555），把内嵌的
 *    scrcpy-server 推到掌机上启动，直接收 H.264 码流和 raw PCM。
 * 两种来源进来的数据都走同一套队列：MediaCodec 硬解吐到 SurfaceView，AudioTrack 播声音。
 *
 * 线程模型：
 *   readLoop / directLoop 网络收包、拆帧、入队（断线自动重连）
 *   directAudioLoop       直连模式的音频流读取
 *   decodeLoop            唯一操作 MediaCodec 的线程
 *   audioLoop             唯一操作 AudioTrack 的线程
 *   statsLoop             每秒报一次帧率/延迟/码率
 */
final class Player {
    interface Listener {
        void onState(int state, String detail);

        void onStreamInfo(int width, int height, String codec, String pcName);

        void onStats(Stats s);

        void onError(String message);
    }

    /** 每秒一次的性能统计（HUD 用），对应 PC 端 HudPanel.SetData 的各项。 */
    static final class Stats {
        double fps;        // 解码上屏帧率
        double lat;        // 延迟 EWMA（收到 → 解码输出）
        double latMax;     // 最近 60 帧延迟峰值
        double dec;        // 解码耗时 EWMA（交给解码器 → 解出）
        double ren;        // 上屏调用耗时 EWMA
        double mbps;       // 视频码率
        int dropped;       // 累计丢帧
        int queued;        // 视频队列积压
        int audioMs;       // 音频缓冲（毫秒）
    }

    /** 直连模式需要宿主提供：ADB 密钥（存本地，掌机授权一次就记住）和内嵌的 scrcpy-server 包。 */
    interface DirectEnv {
        KeyPair adbKeys() throws Exception;

        byte[] serverJar() throws Exception;
    }

    static final int STATE_CONNECTING = 0;
    static final int STATE_WAIT_STREAM = 1;
    static final int STATE_PLAYING = 2;
    static final int STATE_RECONNECTING = 3;
    static final int STATE_STOPPED = 4;

    static final int DEFAULT_PORT = 27184;
    static final int DEFAULT_DIRECT_PORT = 5555;

    private static final int PKT_CSD = 0, PKT_KEY = 1, PKT_DELTA = 2, PKT_PCM = 3, PKT_INFO = 5;
    private static final int VIDEO_QUEUE = 90;     // 视频最多积压 90 帧，超了丢最旧（约 1.5 秒）
    private static final int AUDIO_QUEUE = 40;     // 音频最多积压 40 包（约 0.8 秒）
    private static final int MAX_PACKET = 16 * 1024 * 1024;
    private static final int RECONNECT_DELAY_MS = 1500;

    private static final class Pkt {
        final int type;
        final byte[] data;
        final long tNs;     // 收到时刻（System.nanoTime），用于算延迟

        Pkt(int type, byte[] data) {
            this.type = type;
            this.data = data;
            this.tNs = System.nanoTime();
        }
    }

    private final Listener listener;
    private final DirectEnv env;
    private final Object lock = new Object();

    private volatile boolean running;
    private volatile boolean directMode;
    private volatile String host = "";
    private volatile int port = DEFAULT_PORT;
    private volatile String directHost = "";
    private volatile int directPort = DEFAULT_DIRECT_PORT;
    private volatile Socket socket;
    private volatile AdbHost adb;
    private volatile AdbHost.AdbStream directVideo, directAudio;
    private Thread readThread, decodeThread, audioThread, statsThread, directAudioThread;
    private final StringBuilder directShellLog = new StringBuilder();
    private volatile boolean directShellExited;

    // ---- 流状态：网络线程写，解码线程读（lock 保护） ----
    private String streamCodec = "none";   // hevc / avc / av1 / none
    private int streamW, streamH, streamFps = 60;
    private String pcName = "";
    private byte[] csd;                    // Annex-B 参数集
    private int cfgGen;                    // 参数集 / 编码 / 分辨率变化都 +1，解码线程据此重建解码器
    private volatile Surface surface;

    private final ArrayBlockingQueue<Pkt> videoQueue = new ArrayBlockingQueue<>(VIDEO_QUEUE);
    private final ArrayBlockingQueue<Pkt> audioQueue = new ArrayBlockingQueue<>(AUDIO_QUEUE);

    // ---- 直连参数（设置页改，重连生效） ----
    volatile int cfgBitrate = 8_000_000;
    volatile int cfgMaxFps = 60;
    volatile int cfgMaxSize = 0;        // 0 = 不限制（掌机原生分辨率）
    volatile boolean cfgH265 = false;   // 直连视频编码：false=H.264 true=H.265
    volatile boolean cfgAudio = true;
    volatile float cfgVolume = 1f;      // 0..1

    // ---- 状态与统计 ----
    private volatile int state = STATE_STOPPED;
    private volatile String stateDetail;
    private volatile double latEwma = -1;
    private volatile double decEwma = -1, renEwma;
    private final double[] latHist = new double[60];
    private volatile int latHistCount, latHistPos;
    private volatile int audioBufMs;

    private final AtomicLong bytesIn = new AtomicLong();     // 收到的视频负载字节
    private final AtomicLong rendered = new AtomicLong();    // 已上屏帧数
    private final AtomicLong dropped = new AtomicLong();     // 丢弃帧数（队列满 / 等关键帧时丢弃）
    private final AtomicLong droppedAtQueue = new AtomicLong();

    Player(Listener listener, DirectEnv env) {
        this.listener = listener;
        this.env = env;
    }

    // ================= 对外控制 =================

    void start(String host, int port) {
        directMode = false;
        this.host = host;
        this.port = port > 0 ? port : DEFAULT_PORT;
        startCommon();
    }

    /** 直连掌机：本机当 ADB 主机连掌机的无线调试端口。 */
    void startDirect(String host, int port) {
        directMode = true;
        this.directHost = host;
        this.directPort = port > 0 ? port : DEFAULT_DIRECT_PORT;
        startCommon();
    }

    private void startCommon() {
        stop();
        running = true;
        state = STATE_STOPPED;
        stateDetail = null;
        latEwma = -1;
        bytesIn.set(0);
        rendered.set(0);
        dropped.set(0);
        droppedAtQueue.set(0);
        resetStreamLocked();

        final boolean direct = directMode;
        readThread = new Thread(direct ? this::directLoop : this::readLoop,
                direct ? "direct-main" : "cast-read");
        decodeThread = new Thread(this::decodeLoop, "cast-decode");
        audioThread = new Thread(this::audioLoop, "cast-audio");
        statsThread = new Thread(this::statsLoop, "cast-stats");
        readThread.setDaemon(true);
        decodeThread.setDaemon(true);
        audioThread.setDaemon(true);
        statsThread.setDaemon(true);
        readThread.start();
        decodeThread.start();
        audioThread.start();
        statsThread.start();
    }

    void stop() {
        running = false;
        closeDirect();
        closeSocket();
        Thread[] ts = {readThread, directAudioThread, decodeThread, audioThread, statsThread};
        for (Thread t : ts) {
            if (t != null) t.interrupt();
        }
        for (Thread t : ts) {
            if (t != null && t != Thread.currentThread()) {
                try { t.join(500); } catch (InterruptedException ignored) { }
            }
        }
        readThread = directAudioThread = decodeThread = audioThread = statsThread = null;
        resetStreamLocked();
        state = STATE_STOPPED;
        stateDetail = null;
    }

    boolean isRunning() {
        return running;
    }

    void setSurface(Surface s) {
        synchronized (lock) {
            if (surface == s) return;
            surface = s;
            // 上屏目标变了：让解码线程重建解码器
            cfgGen++;
            videoQueue.clear();
        }
    }

    // ================= 网络收包 =================

    private void readLoop() {
        boolean first = true;
        while (running) {
            Socket s = null;
            try {
                setState(first ? STATE_CONNECTING : STATE_RECONNECTING, null);
                s = new Socket();
                s.connect(new InetSocketAddress(host, port), 4000);
                s.setTcpNoDelay(true);
                s.setReceiveBufferSize(1 << 20);
                socket = s;
                resetStreamLocked();
                first = false;
                setState(STATE_WAIT_STREAM, null);

                DataInputStream in = new DataInputStream(
                        new BufferedInputStream(s.getInputStream(), 256 * 1024));
                byte[] header = new byte[5];
                while (running) {
                    in.readFully(header);
                    int len = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                            | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
                    int type = header[4] & 0xFF;
                    if (len < 0 || len > MAX_PACKET) throw new IOException("bad len " + len);
                    byte[] data = new byte[len];
                    if (len > 0) in.readFully(data);
                    handlePacket(type, data);
                }
            } catch (Exception e) {
                // 断线：退出内层循环，下面统一处理重连
            } finally {
                closeQuietly(s);
                socket = null;
            }
            if (!running) break;
            resetStreamLocked();
            setState(STATE_RECONNECTING, null);
            try { Thread.sleep(RECONNECT_DELAY_MS); } catch (InterruptedException ignored) { }
        }
        setState(STATE_STOPPED, null);
    }

    private void handlePacket(int type, byte[] data) throws Exception {
        switch (type) {
            case PKT_INFO: {
                String json = new String(data, StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(json);
                applyInfo(o.optString("name", ""), o.optString("codec", "none"),
                        o.optInt("w", 0), o.optInt("h", 0), o.optInt("fps", 60));
                break;
            }
            case PKT_CSD: {
                synchronized (lock) {
                    csd = data;
                    cfgGen++;
                    videoQueue.clear();
                }
                break;
            }
            case PKT_KEY:
            case PKT_DELTA: {
                bytesIn.addAndGet(data.length);
                if (!offerDropOld(videoQueue, new Pkt(type, data))) {
                    droppedAtQueue.incrementAndGet();
                    dropped.incrementAndGet();
                }
                break;
            }
            case PKT_PCM: {
                if (data.length > 0) {
                    offerDropOld(audioQueue, new Pkt(type, data));
                }
                break;
            }
            default:
                break;
        }
    }

    /** 流信息（编码 / 分辨率 / 设备名）有变化时通知界面并让解码器重建。 */
    private void applyInfo(String name, String codec, int w, int h, int fps) {
        boolean geom;
        boolean nameChanged;
        synchronized (lock) {
            geom = !codec.equals(streamCodec) || w != streamW || h != streamH;
            nameChanged = !name.equals(pcName);
            pcName = name;
            streamFps = fps > 0 ? fps : 60;
            if (geom) {
                streamCodec = codec;
                streamW = w;
                streamH = h;
                csd = null;
                cfgGen++;
                videoQueue.clear();
            }
        }
        if (geom || nameChanged) {
            listener.onStreamInfo(w, h, codec, name);
        }
        if ("none".equals(codec)) {
            setState(STATE_WAIT_STREAM, null);
        } else if (state != STATE_PLAYING) {
            setState(STATE_WAIT_STREAM, null);
        }
    }

    /** 入队；队列满时丢最旧的再放（宁可画面/声音跳一下也不要越积越卡）。 */
    private static <T> boolean offerDropOld(ArrayBlockingQueue<T> q, T item) {
        if (q.offer(item)) return true;
        q.poll();
        return q.offer(item);
    }

    private void resetStreamLocked() {
        synchronized (lock) {
            streamCodec = "none";
            streamW = 0;
            streamH = 0;
            csd = null;
            cfgGen++;
        }
        videoQueue.clear();
        audioQueue.clear();
        latEwma = -1;
        decEwma = -1;
        renEwma = 0;
        latHistCount = 0;
        latHistPos = 0;
        audioBufMs = 0;
    }

    // ================= 直连掌机（本机当 ADB 主机 → 启动掌机上的 scrcpy-server） =================

    private static final String TAG = "MuMuDirect";
    private static final String SCRCPY_SERVER_VERSION = "5.2";
    private static final int DIRECT_VIDEO_BITRATE = 8_000_000;
    private static final int SCRCPY_VIDEO_H264 = 0x68323634;
    private static final int SCRCPY_VIDEO_H265 = 0x68323635;
    private static final int SCRCPY_AUDIO_RAW = 0x00726177;

    private void directLoop() {
        boolean first = true;
        while (running) {
            String err = null;
            try {
                resetStreamLocked();
                setState(first ? STATE_CONNECTING : STATE_RECONNECTING,
                        Lang.f("正在连接掌机 {0}:{1} …", directHost, directPort));
                first = false;
                runDirectSession();
            } catch (Throwable e) {
                err = e.getMessage();
                if (err == null || err.trim().isEmpty()) err = e.getClass().getSimpleName();
                if (running) Log.i(TAG, "直连结束: " + e);
            } finally {
                closeDirect();
            }
            if (!running) break;
            resetStreamLocked();
            setState(STATE_RECONNECTING, Lang.f("连接断开了，正在重新连接掌机…\n{0}", err));
            try { Thread.sleep(RECONNECT_DELAY_MS); } catch (InterruptedException ignored) { }
        }
        resetStreamLocked();
        setState(STATE_STOPPED, null);
    }

    /** 一次完整的直连会话：ADB 握手 → 推 scrcpy-server → 启动 → 连视频/音频通道 → 解帧入队。返回即断开。 */
    private void runDirectSession() throws Exception {
        KeyPair keys = env.adbKeys();
        byte[] jar = env.serverJar();
        if (jar == null || jar.length == 0) throw new IOException("找不到内置的 scrcpy-server 组件");

        AdbHost a = AdbHost.connect(directHost, directPort, 5000);
        adb = a;
        if (!running) return;

        setState(STATE_CONNECTING, "正在和掌机建立 ADB 连接…");
        a.handshake(keys, () -> setState(STATE_CONNECTING,
                "等待掌机授权：请在掌机上点「允许 USB 调试」\n勾选「一律允许使用这台计算机进行调试」以后就不用再点"), 150000);
        if (!running) return;

        // 清掉上次直连残留的服务进程和文件（只清直连自己的 mumulink_d*，不碰电脑投屏的会话）
        execShellQuiet(a, "pkill -f 'mumulink_d[0-9a-f]*[.]jar'; rm -f /data/local/tmp/mumulink_d*.jar");
        if (!running) return;

        int scidInt = (int) (System.nanoTime() ^ (System.currentTimeMillis() << 7));
        scidInt &= 0x7FFFFFFF;
        if (scidInt == 0) scidInt = 0x5c0c8d1;
        String scid = String.format(Locale.US, "%08x", scidInt);
        String remoteJar = "/data/local/tmp/mumulink_d" + scid + ".jar";

        setState(STATE_CONNECTING, Lang.f("正在把启动组件传到掌机（{0} KB）…", jar.length / 1024));
        a.push(jar, remoteJar);
        if (!running) return;

        String shellCmd = "CLASSPATH=" + remoteJar + " app_process / com.genymobile.scrcpy.Server "
                + SCRCPY_SERVER_VERSION
                + " scid=" + scid
                + " log_level=warn"
                + " send_dummy_byte=false"
                + " send_device_meta=true"
                + " send_stream_meta=true"
                + " tunnel_forward=true"
                + " send_frame_meta=true"
                + " video_codec=" + (cfgH265 ? "h265" : "h264")
                + " video_bit_rate=" + cfgBitrate
                + " max_fps=" + cfgMaxFps
                + (cfgMaxSize >= 16 ? " max_size=" + cfgMaxSize : "")
                + (cfgAudio ? " audio_codec=raw audio_source=output" : " audio=false")
                + " control=false"
                + " stay_awake=true";
        setState(STATE_CONNECTING, "正在启动掌机端服务…");
        Log.i(TAG, "启动掌机端服务 scid=" + scid);
        directShellExited = false;
        synchronized (directShellLog) { directShellLog.setLength(0); }
        final AdbHost.AdbStream shell = a.open("shell:" + shellCmd);
        Thread drain = new Thread(() -> drainShell(shell), "direct-shell");
        drain.setDaemon(true);
        drain.start();

        // tunnel_forward=true：设备端在 localabstract:scrcpy_<scid> 上监听，按 视频 → 音频 顺序 accept
        String dest = "localabstract:scrcpy_" + scid;
        setState(STATE_CONNECTING, "正在连接画面通道…");
        AdbHost.AdbStream video = openRetry(a, dest, 10000);
        if (!running) return;
        directVideo = video;

        AdbHost.AdbStream audio = null;
        if (cfgAudio) {
            try {
                audio = openRetry(a, dest, 6000);
                directAudio = audio;
            } catch (Exception e) {
                Log.i(TAG, "音频通道没连上，只投画面: " + e);
            }
        }
        if (!running) return;
        if (audio != null) {
            final AdbHost.AdbStream audioStream = audio;
            directAudioThread = new Thread(() -> directAudioLoop(audioStream), "direct-audio");
            directAudioThread.setDaemon(true);
            directAudioThread.start();
        }

        // 视频流握手：64 字节设备名 → 4 字节 codec id → 12 字节帧头循环
        byte[] meta = new byte[64];
        video.readFully(meta, 0, 64);
        int nul = 0;
        while (nul < 64 && meta[nul] != 0) nul++;
        String devName = new String(meta, 0, nul, StandardCharsets.UTF_8).trim();
        if (devName.isEmpty()) devName = "掌机";
        byte[] cb = new byte[4];
        video.readFully(cb, 0, 4);
        int vcodecId = readU32BE(cb, 0);
        final String codec;
        if (vcodecId == SCRCPY_VIDEO_H264) codec = "avc";
        else if (vcodecId == SCRCPY_VIDEO_H265) codec = "hevc";
        else throw new IOException("掌机返回了不支持的视频编码 0x" + Integer.toHexString(vcodecId));
        Log.i(TAG, "直连已连上: 设备=" + devName + " 编码=" + codec + " 音频=" + (audio != null));
        directInfo(devName, codec, 0, 0, 60);

        byte[] hdr = new byte[12];
        while (running) {
            video.readFully(hdr, 0, 12);
            long hi = readU32BE(hdr, 0) & 0xFFFFFFFFL;
            if ((hi & 0x80000000L) != 0) {
                // session meta：flags | width | height（设备旋转/改分辨率时会重发）
                int w = readU32BE(hdr, 4);
                int h = readU32BE(hdr, 8);
                Log.i(TAG, "直连画面尺寸: " + w + "x" + h);
                directInfo(devName, codec, w, h, 60);
                continue;
            }
            long ptsFlags = (hi << 32) | (readU32BE(hdr, 4) & 0xFFFFFFFFL);
            int size = readU32BE(hdr, 8);
            if (size <= 0 || size > MAX_PACKET) throw new IOException("画面数据异常（长度 " + size + "）");
            byte[] data = new byte[size];
            video.readFully(data, 0, size);
            if ((ptsFlags & (1L << 62)) != 0) {
                // 配置包（SPS/PPS/VPS）：提取参数集给解码器，本身不入帧队列
                byte[] ps = extractParamSets(data, codec);
                directCsd(ps != null && ps.length > 0 ? ps : data);
                continue;
            }
            boolean key = (ptsFlags & (1L << 61)) != 0 || containsKeyNal(data, codec);
            directVideoFrame(data, key);
        }
    }

    private void directAudioLoop(AdbHost.AdbStream audio) {
        try {
            byte[] cb = new byte[4];
            audio.readFully(cb, 0, 4);
            int codecId = readU32BE(cb, 0);
            if (codecId == 0) {
                Log.i(TAG, "掌机没有声音流，只投画面");
                return;
            }
            if (codecId == 1) throw new IOException("掌机声音配置失败");
            boolean raw = codecId == SCRCPY_AUDIO_RAW;
            Log.i(TAG, "直连音频编码: 0x" + Integer.toHexString(codecId));
            byte[] hdr = new byte[12];
            while (running) {
                audio.readFully(hdr, 0, 12);
                long hi = readU32BE(hdr, 0) & 0xFFFFFFFFL;
                long ptsFlags = (hi << 32) | (readU32BE(hdr, 4) & 0xFFFFFFFFL);
                int size = readU32BE(hdr, 8);
                if (size <= 0 || size > MAX_PACKET) throw new IOException("声音数据异常（长度 " + size + "）");
                byte[] data = new byte[size];
                audio.readFully(data, 0, size);
                if ((ptsFlags & (1L << 62)) != 0) continue;        // 音频配置包
                if (raw) directPcm(data);                           // raw = 48000Hz 立体声 16bit PCM
            }
        } catch (Throwable e) {
            if (running) Log.i(TAG, "直连音频结束: " + e);
        }
    }

    private void drainShell(AdbHost.AdbStream shell) {
        byte[] buf = new byte[4096];
        try {
            while (true) {
                int n = shell.read(buf, 0, buf.length);
                if (n < 0) break;
                String s = new String(buf, 0, n, StandardCharsets.UTF_8);
                if (!s.trim().isEmpty()) Log.i(TAG, "[掌机端] " + s.trim());
                synchronized (directShellLog) {
                    directShellLog.append(s);
                    if (directShellLog.length() > 3000) {
                        directShellLog.delete(0, directShellLog.length() - 2000);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            directShellExited = true;
        }
    }

    /** 设备端服务刚启动时 socket 可能还没监听，OPEN 被拒绝就隔一会儿重试。 */
    private AdbHost.AdbStream openRetry(AdbHost a, String dest, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        IOException last = null;
        while (running && System.currentTimeMillis() < deadline) {
            try {
                return a.open(dest);
            } catch (IOException e) {
                last = e;
            }
            if (directShellExited) break;
            sleepQuiet(120);
        }
        String tail;
        synchronized (directShellLog) { tail = directShellLog.toString().trim(); }
        if (directShellExited && !tail.isEmpty()) {
            if (tail.length() > 600) tail = tail.substring(tail.length() - 600);
            throw new IOException("掌机端服务启动失败：\n" + tail);
        }
        throw new IOException("连不上掌机端服务：" + (last != null ? last.getMessage() : "超时"));
    }

    /** 在掌机上跑一条短命令并等它结束（最多 2 秒），输出丢掉。 */
    private static void execShellQuiet(AdbHost a, String cmd) {
        AdbHost.AdbStream s = null;
        try {
            s = a.open("shell:" + cmd);
            final AdbHost.AdbStream ref = s;
            Thread t = new Thread(() -> {
                byte[] buf = new byte[256];
                try {
                    while (ref.read(buf, 0, buf.length) >= 0) { /* 丢弃输出 */ }
                } catch (Throwable ignored) { }
            }, "direct-cleanup");
            t.setDaemon(true);
            t.start();
            t.join(2000);
        } catch (Throwable ignored) {
        } finally {
            if (s != null) { try { s.close(); } catch (Throwable ignored) { } }
        }
    }

    private void directInfo(String name, String codec, int w, int h, int fps) {
        applyInfo(name, codec, w, h, fps);
    }

    private void directCsd(byte[] paramSets) {
        synchronized (lock) {
            csd = paramSets;
            cfgGen++;
            videoQueue.clear();
        }
    }

    private void directVideoFrame(byte[] data, boolean key) {
        bytesIn.addAndGet(data.length);
        if (!offerDropOld(videoQueue, new Pkt(key ? PKT_KEY : PKT_DELTA, data))) {
            droppedAtQueue.incrementAndGet();
            dropped.incrementAndGet();
        }
    }

    private void directPcm(byte[] data) {
        if (data.length > 0) offerDropOld(audioQueue, new Pkt(PKT_PCM, data));
    }

    private void closeDirect() {
        AdbHost a = adb;
        adb = null;
        if (a != null) {
            try { a.close(); } catch (Throwable ignored) { }
        }
        AdbHost.AdbStream v = directVideo;
        directVideo = null;
        if (v != null) { try { v.close(); } catch (Throwable ignored) { } }
        AdbHost.AdbStream au = directAudio;
        directAudio = null;
        if (au != null) { try { au.close(); } catch (Throwable ignored) { } }
    }

    private static int readU32BE(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    /** 从 Annex-B 码流里挑出参数集 NAL（H.265: VPS/SPS/PPS=32/33/34；H.264: SPS/PPS=7/8），拼成 csd。 */
    private static byte[] extractParamSets(byte[] data, String codec) {
        boolean hevc = "hevc".equals(codec);
        int n = data.length;
        int outLen = 0;
        byte[] out = new byte[n];
        int i = 0;
        while (i + 3 <= n) {
            int scLen;
            if (i + 4 <= n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) {
                scLen = 4;
            } else if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                scLen = 3;
            } else {
                i++;
                continue;
            }
            int nalStart = i + scLen;
            int next = n;
            int j = nalStart;
            while (j + 3 <= n) {
                if (j + 4 <= n && data[j] == 0 && data[j + 1] == 0 && data[j + 2] == 0 && data[j + 3] == 1) {
                    next = j;
                    break;
                }
                if (data[j] == 0 && data[j + 1] == 0 && data[j + 2] == 1) {
                    next = j;
                    break;
                }
                j++;
            }
            if (nalStart < next) {
                int type = hevc ? ((data[nalStart] & 0xFF) >> 1) & 0x3F : (data[nalStart] & 0xFF) & 0x1F;
                boolean keep = hevc ? (type == 32 || type == 33 || type == 34) : (type == 7 || type == 8);
                if (keep) {
                    int len = 4 + (next - nalStart);
                    if (outLen + len <= out.length) {
                        out[outLen++] = 0;
                        out[outLen++] = 0;
                        out[outLen++] = 0;
                        out[outLen++] = 1;
                        System.arraycopy(data, nalStart, out, outLen, next - nalStart);
                        outLen += next - nalStart;
                    }
                }
            }
            if (next >= n) break;
            i = next;
        }
        if (outLen == 0) return null;
        byte[] r = new byte[outLen];
        System.arraycopy(out, 0, r, 0, outLen);
        return r;
    }

    /** 判断这一帧里有没有关键帧 NAL（H.264: IDR=5；H.265: 16..21）。 */
    private static boolean containsKeyNal(byte[] data, String codec) {
        boolean hevc = "hevc".equals(codec);
        int n = data.length;
        int i = 0;
        while (i + 3 <= n) {
            int scLen;
            if (i + 4 <= n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) {
                scLen = 4;
            } else if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                scLen = 3;
            } else {
                i++;
                continue;
            }
            int t = i + scLen;
            if (t >= n) break;
            int type = hevc ? ((data[t] & 0xFF) >> 1) & 0x3F : (data[t] & 0xFF) & 0x1F;
            if (hevc ? (type >= 16 && type <= 21) : (type == 5)) return true;
            i = t;
        }
        return false;
    }

    // ================= 视频解码 =================

    private void decodeLoop() {
        MediaCodec codec = null;
        int codecGen = -1;
        int failedGen = -1;
        boolean needKey = true;
        Pkt pending = null;
        MediaCodec.BufferInfo outInfo = new MediaCodec.BufferInfo();
        ArrayDeque<long[]> inQ = new ArrayDeque<>(); // {ptsUs, 交给解码器时刻 ns}

        while (running) {
            byte[] wantCsd;
            String wantCodec;
            int wantW, wantH, gen;
            Surface surf;
            synchronized (lock) {
                wantCsd = csd;
                wantCodec = streamCodec;
                wantW = streamW;
                wantH = streamH;
                gen = cfgGen;
                surf = surface;
            }
            boolean ready = surf != null && surf.isValid()
                    && wantCsd != null && wantCsd.length > 0
                    && wantW > 0 && wantH > 0
                    && ("hevc".equals(wantCodec) || "avc".equals(wantCodec));

            if (!ready) {
                if (codec != null) {
                    releaseCodec(codec);
                    codec = null;
                    codecGen = -1;
                    needKey = true;
                    pending = null;
                }
                sleepQuiet(15);
                continue;
            }

            if (codec == null || codecGen != gen) {
                if (codec != null) {
                    releaseCodec(codec);
                    codec = null;
                }
                codecGen = -1;
                needKey = true;
                pending = null;
                if (failedGen == gen) {
                    sleepQuiet(30);
                    continue;
                }
                try {
                    codec = createCodec(wantCodec, wantW, wantH, wantCsd, surf);
                    codecGen = gen;
                } catch (Throwable t) {
                    codec = null;
                    failedGen = gen;
                    listener.onError(codecErrorText(wantCodec, t));
                    sleepQuiet(50);
                    continue;
                }
            }

            try {
                // ---- 取帧送解码器 ----
                if (pending == null) {
                    pending = videoQueue.poll(10, TimeUnit.MILLISECONDS);
                }
                if (pending != null) {
                    Pkt p = pending;
                    if (needKey && p.type != PKT_KEY) {
                        dropped.incrementAndGet();
                        pending = null;
                    } else if (p.data.length == 0) {
                        pending = null;
                    } else {
                        int inIdx = codec.dequeueInputBuffer(3000);
                        if (inIdx >= 0) {
                            ByteBuffer ib = codec.getInputBuffer(inIdx);
                            if (ib != null) {
                                ib.clear();
                                if (p.data.length <= ib.capacity()) {
                                    ib.put(p.data);
                                    long ptsUs = p.tNs / 1000L;
                                    int flags = p.type == PKT_KEY ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                                    codec.queueInputBuffer(inIdx, 0, p.data.length, ptsUs, flags);
                                    long qNs = System.nanoTime();
                                    while (inQ.size() >= 8) inQ.pollFirst();
                                    inQ.addLast(new long[]{ptsUs, qNs});
                                    if (p.type == PKT_KEY) needKey = false;
                                } else {
                                    dropped.incrementAndGet();
                                    codec.queueInputBuffer(inIdx, 0, 0, p.tNs / 1000L, 0);
                                }
                            }
                            pending = null;
                        }
                    }
                }

                // ---- 取解码结果上屏 ----
                while (true) {
                    int oi = codec.dequeueOutputBuffer(outInfo, 0);
                    if (oi >= 0) {
                        boolean render = (outInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
                        if (render) {
                            long nowUs = System.nanoTime() / 1000L;
                            double lat = (nowUs - outInfo.presentationTimeUs) / 1000.0;
                            if (lat >= 0 && lat < 5000) {
                                latEwma = latEwma < 0 ? lat : latEwma * 0.85 + lat * 0.15;
                                latHist[latHistPos] = lat;
                                latHistPos = (latHistPos + 1) % latHist.length;
                                if (latHistCount < latHist.length) latHistCount++;
                            }
                            long decStartNs = -1;
                            long[] head;
                            while ((head = inQ.peekFirst()) != null
                                    && head[0] <= outInfo.presentationTimeUs) {
                                decStartNs = head[1];
                                inQ.pollFirst();
                            }
                            if (decStartNs > 0) {
                                double decMs = (System.nanoTime() - decStartNs) / 1e6;
                                if (decMs >= 0 && decMs < 2000) {
                                    decEwma = decEwma < 0 ? decMs : decEwma * 0.85 + decMs * 0.15;
                                }
                            }
                            rendered.incrementAndGet();
                            if (state != STATE_PLAYING) {
                                setState(STATE_PLAYING, null);
                            }
                        }
                        long renT0 = render ? System.nanoTime() : 0;
                        codec.releaseOutputBuffer(oi, render);
                        if (render) {
                            double renMs = (System.nanoTime() - renT0) / 1e6;
                            if (renMs >= 0 && renMs < 1000) {
                                renEwma = renEwma * 0.9 + renMs * 0.1;
                            }
                        }
                    } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                            || oi == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                        continue;
                    } else {
                        // INFO_TRY_AGAIN_LATER 或错误
                        break;
                    }
                }
            } catch (IllegalStateException e) {
                // 解码器状态异常：释放，下轮按当前配置重建
                releaseCodec(codec);
                codec = null;
                codecGen = -1;
                needKey = true;
                pending = null;
                inQ.clear();
            } catch (InterruptedException e) {
                break;
            }
        }

        if (codec != null) releaseCodec(codec);
    }

    private static MediaCodec createCodec(String codecName, int w, int h, byte[] csd,
                                          Surface surface) throws Exception {
        String mime = "hevc".equals(codecName) ? "video/hevc" : "video/avc";
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
        ByteBuffer csdBuf = ByteBuffer.allocateDirect(csd.length);
        csdBuf.put(csd);
        csdBuf.flip();
        fmt.setByteBuffer("csd-0", csdBuf);
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            } catch (Throwable ignored) {
            }
        }
        MediaCodec c = MediaCodec.createDecoderByType(mime);
        try {
            c.configure(fmt, surface, null, 0);
            c.start();
        } catch (Throwable t) {
            try { c.release(); } catch (Throwable ignored) { }
            throw t;
        }
        return c;
    }

    private static void releaseCodec(MediaCodec c) {
        try { c.stop(); } catch (Throwable ignored) { }
        try { c.release(); } catch (Throwable ignored) { }
    }

    private static String codecErrorText(String codecName, Throwable t) {
        String what = "hevc".equals(codecName) ? "H.265 (HEVC)" : "H.264 (AVC)";
        String why = "这台设备解不了 " + what + " 视频";
        if ("hevc".equals(codecName)) {
            why += "\n请回到电脑 MuMuLink：画面 → 高级设置 → 画面编码 改成 H.264，再重新连接掌机 / Switch";
        }
        return why + "\n(" + t.getClass().getSimpleName() + ")";
    }

    // ================= 音频播放 =================

    private void audioLoop() {
        AudioTrack track = null;
        boolean audioFailed = false;
        long writtenFrames = 0;
        float appliedVol = -1f;
        try {
            while (running) {
                Pkt p;
                try {
                    p = audioQueue.poll(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    break;
                }
                if (p == null) continue;
                if (track == null && !audioFailed) {
                    try {
                        track = createAudioTrack();
                        Log.i(TAG, "音频输出已启动（48000Hz 立体声）");
                    } catch (Throwable t) {
                        audioFailed = true;
                        track = null;
                        Log.i(TAG, "音频输出启动失败: " + t);
                    }
                }
                if (track == null) continue;
                try {
                    float v = cfgVolume;
                    if (v != appliedVol) {
                        track.setVolume(v);
                        appliedVol = v;
                    }
                    track.write(p.data, 0, p.data.length, AudioTrack.WRITE_BLOCKING);
                    writtenFrames += p.data.length / 4;   // 16bit 立体声 = 每帧 4 字节
                    long played = 0;
                    try { played = track.getPlaybackHeadPosition() & 0xFFFFFFFFL; } catch (Throwable ignored) { }
                    long pending = writtenFrames - played;
                    if (pending < 0) pending = 0;
                    long ms = pending * 1000L / 48000L;
                    audioBufMs = (int) Math.min(2000, ms);
                } catch (Throwable ignored) {
                }
            }
        } finally {
            if (track != null) {
                try { track.stop(); } catch (Throwable ignored) { }
                try { track.release(); } catch (Throwable ignored) { }
            }
        }
    }

    private static AudioTrack createAudioTrack() {
        int sampleRate = 48000;
        int minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        // 20ms 立体声 16bit = 3840 字节；给 3 包缓冲（约 60ms）足够抗抖动又不拖延迟
        int bufSize = Math.max(minBuf > 0 ? minBuf : 0, 3840 * 3);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
        AudioFormat fmt = new AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build();
        AudioTrack.Builder b = new AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM);
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            } catch (Throwable ignored) {
            }
        }
        AudioTrack t = b.build();
        t.play();
        return t;
    }

    // ================= 统计 =================

    private void statsLoop() {
        long lastRendered = 0;
        long lastBytes = 0;
        while (running) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                break;
            }
            if (!running) break;
            long r = rendered.get();
            long b = bytesIn.get();
            Stats st = new Stats();
            st.fps = (double) (r - lastRendered);
            st.mbps = (double) (b - lastBytes) * 8.0 / 1000000.0;
            lastRendered = r;
            lastBytes = b;
            double max = 0;
            int n = latHistCount;
            for (int i = 0; i < n; i++) {
                if (latHist[i] > max) max = latHist[i];
            }
            st.lat = latEwma;
            st.latMax = max;
            st.dec = decEwma;
            st.ren = renEwma;
            st.dropped = (int) dropped.get();
            st.queued = videoQueue.size();
            st.audioMs = audioBufMs;
            listener.onStats(st);
        }
    }

    // ================= 工具 =================

    private void setState(int s, String detail) {
        if (state == s && detail == null && stateDetail == null) return;
        if (state == s && detail != null && detail.equals(stateDetail)) return;
        state = s;
        stateDetail = detail;
        listener.onState(s, detail);
    }

    private void closeSocket() {
        Socket s = socket;
        socket = null;
        closeQuietly(s);
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
