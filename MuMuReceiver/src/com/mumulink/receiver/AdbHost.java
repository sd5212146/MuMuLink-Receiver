package com.mumulink.receiver;

import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 极简 ADB 主机端（纯 Java，不依赖电脑上的 adb 程序），给「直连掌机」模式用：
 * 连上掌机的 ADB TCP 端口（adb tcpip 5555 开出来的 :5555），完成 CNXN / AUTH(RSA) 握手，
 * 然后在同一条 TCP 连接上复用多条流：
 *   shell:...            启动 / 读取掌机端 scrcpy-server 的日志
 *   sync:                把内嵌的 scrcpy-server 推到 /data/local/tmp
 *   localabstract:xxx    直接连设备端 abstract socket（等价于 adb forward，不需要 adb）
 *
 * 报文格式（全部小端）：
 *   24 字节头：command, arg0, arg1, data_length, data_crc(负载字节和), magic(= command ^ -1)
 *   后面跟 data_length 字节负载。
 * 流模型：主机分配 localId；OPEN(arg0=localId, arg1=0, "目的\0")；
 *   设备回 OKAY(arg0=设备端 id, arg1=localId)。之后双方发的包都按「arg0=自己的 id、arg1=对端的 id」，
 *   收到的包用 arg1 == localId 找流。设备发 WRTE 我们要回 OKAY 表示收下；我们发 WRTE 要等设备回 OKAY 才能发下一包。
 */
final class AdbHost {
    private static final String TAG = "MuMuDirect";

    static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSA_PUBLIC = 3;
    private static final int CMD_CNXN = 0x4e584e43, CMD_AUTH = 0x48545541, CMD_OPEN = 0x4e45504f,
            CMD_OKAY = 0x59414b4f, CMD_CLSE = 0x45534c43, CMD_WRTE = 0x45545257;

    private static final int MAX_RX_PACKET = 4 * 1024 * 1024;
    private static final int OWN_MAX_DATA = 256 * 1024;
    private static final long STREAM_RX_CAP = 12L * 1024 * 1024;
    private static final byte[] EMPTY = new byte[0];

    interface AuthPrompt {
        /** 设备不认识我们的密钥，已把公钥发过去，等用户在掌机上点「允许」。 */
        void onPromptUser();
    }

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, AdbStream> streams = new ConcurrentHashMap<>();
    private volatile int remoteMaxData = 4096;
    private volatile boolean closed;
    private Thread reader;

    private AdbHost(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = new BufferedOutputStream(socket.getOutputStream(), 256 * 1024);
    }

    /** 连到掌机的 ADB TCP 端口（默认 5555）。 */
    static AdbHost connect(String host, int port, int connectTimeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            s.setTcpNoDelay(true);
            try { s.setReceiveBufferSize(1 << 20); } catch (Throwable ignored) { }
            try { s.setSendBufferSize(1 << 18); } catch (Throwable ignored) { }
            return new AdbHost(s);
        } catch (IOException e) {
            try { s.close(); } catch (Throwable ignored) { }
            throw e;
        }
    }

    /**
     * CNXN + RSA 认证握手。成功后启动后台读线程，之后就能 open/push。
     * 设备不认密钥时会先让用户去掌机上点「允许 USB 调试」。
     */
    void handshake(KeyPair keys, AuthPrompt prompt, long authTimeoutMs) throws IOException {
        byte[] banner = "host::\0".getBytes(StandardCharsets.UTF_8);
        send(CMD_CNXN, 0x01000000, OWN_MAX_DATA, banner, 0, banner.length);

        int authState = 0;   // 0=还没认证 1=发过签名 2=发过公钥（等掌机上点允许）
        long deadline = System.currentTimeMillis() + 8000;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                throw new IOException(authState == 2
                        ? "等掌机授权超时：请在掌机上点「允许 USB 调试」后重试"
                        : "掌机没有响应（ADB 握手超时）");
            }
            try { socket.setSoTimeout((int) Math.min(left, 180000)); } catch (Throwable ignored) { }

            Msg m;
            try {
                m = readMsgOrIdle();
            } catch (SocketTimeoutException te) {
                throw new IOException("掌机响应超时（ADB 握手）");
            }
            if (m == null) continue;

            if (m.cmd == CMD_CNXN) {
                remoteMaxData = m.arg1 > 0 ? Math.min(m.arg1, 1024 * 1024) : 4096;
                try { socket.setSoTimeout(0); } catch (Throwable ignored) { }
                Log.i(TAG, "adb 握手完成，maxdata=" + remoteMaxData);
                reader = new Thread(this::readLoop, "adb-read");
                reader.setDaemon(true);
                reader.start();
                return;
            }
            if (m.cmd == CMD_AUTH && m.arg0 == AUTH_TOKEN) {
                try {
                    if (authState == 0) {
                        byte[] sig = AdbKeys.signToken(keys, m.data);
                        send(CMD_AUTH, AUTH_SIGNATURE, 0, sig, 0, sig.length);
                        authState = 1;
                    } else if (authState == 1) {
                        byte[] pub = AdbKeys.adbPublicKeyPayload(keys);
                        send(CMD_AUTH, AUTH_RSA_PUBLIC, 0, pub, 0, pub.length);
                        authState = 2;
                        deadline = System.currentTimeMillis() + authTimeoutMs;
                        if (prompt != null) prompt.onPromptUser();
                    }
                } catch (Exception e) {
                    throw new IOException("ADB 签名失败: " + e.getMessage());
                }
            }
        }
    }

    // ================= 后台收包 =================

    private void readLoop() {
        try {
            while (!closed) {
                Msg m = readMsg();
                switch (m.cmd) {
                    case CMD_OKAY: {
                        AdbStream s = streams.get(m.arg1);
                        if (s == null) break;
                        synchronized (s) {
                            if (s.remoteId == 0) {
                                s.remoteId = m.arg0;
                                s.opened = true;
                            }
                            s.writable = true;
                            s.notifyAll();
                        }
                        break;
                    }
                    case CMD_WRTE: {
                        AdbStream s = streams.get(m.arg1);
                        if (s == null) break;
                        // 先收下数据；单条流积压太多时先等一下（背压），再回 OKAY 让设备继续发
                        synchronized (s) {
                            while (!closed && !s.closed && s.rxBytes > STREAM_RX_CAP) s.wait(50);
                        }
                        if (closed || s.closed) break;
                        s.deliver(m.data);
                        sendQuiet(CMD_OKAY, s.localId, s.remoteId, 0);
                        break;
                    }
                    case CMD_CLSE: {
                        AdbStream s = streams.remove(m.arg1);
                        if (s != null) s.closeFromPeer();
                        break;
                    }
                    default:
                        // 握手后才收到 AUTH / CNXN 不正常，忽略
                        break;
                }
            }
        } catch (Exception e) {
            if (!closed) Log.i(TAG, "adb 读线程结束: " + e);
        } finally {
            shutdown();
        }
    }

    // ================= 对外接口 =================

    /** 打开一条流（"shell:命令" / "sync:" / "localabstract:名字"）。被设备拒绝会抛 IOException。 */
    AdbStream open(String dest) throws IOException {
        if (closed) throw new IOException("adb 未连接");
        int lid = nextId.getAndIncrement();
        AdbStream s = new AdbStream(this, lid);
        streams.put(lid, s);
        byte[] d = (dest + "\0").getBytes(StandardCharsets.UTF_8);
        try {
            send(CMD_OPEN, lid, 0, d, 0, d.length);
        } catch (IOException e) {
            streams.remove(lid);
            throw e;
        }
        synchronized (s) {
            long deadline = System.currentTimeMillis() + 8000;
            while (!s.opened && !s.closed && !closed) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { s.wait(Math.min(left, 100)); } catch (InterruptedException e) { break; }
            }
        }
        if (!s.opened || s.closed) {
            streams.remove(lid);
            throw new IOException("打开流被拒绝: " + dest);
        }
        return s;
    }

    /** 用 sync 协议把一段数据写成掌机上的文件（覆盖）。 */
    void push(byte[] data, String remotePath) throws IOException {
        AdbStream s = open("sync:");
        try {
            // SEND：id + 数据长度 + "路径,mode"。Android 11+ 的 adbd 要求 ID_SEND_V1 的负载是
            // “路径,十进制 mode”（如 /data/local/tmp/x.jar,33188），只发路径会被回 FAIL 并关流。
            byte[] pb = (remotePath + ",33188").getBytes(StandardCharsets.UTF_8);
            sendSyncHeader(s, "SEND", pb.length);
            s.write(pb, 0, pb.length);
            // DATA：按 64KB 分块
            int pos = 0;
            while (pos < data.length) {
                int n = Math.min(65536, data.length - pos);
                sendSyncHeader(s, "DATA", n);
                s.write(data, pos, n);
                pos += n;
            }
            // DONE：第二个字段是 mtime，不是长度
            sendSyncHeader(s, "DONE", (int) (System.currentTimeMillis() / 1000L));
            // 响应：id + len（FAIL 的话后面跟一段错误信息）
            byte[] resp = new byte[8];
            s.readFully(resp, 0, 8);
            String id = new String(resp, 0, 4, StandardCharsets.US_ASCII);
            int len = le32(resp, 4);
            if ("OKAY".equals(id)) return;
            String detail = "";
            if (len > 0) {
                int n = Math.min(len, 1024);
                byte[] m = new byte[n];
                s.readFully(m, 0, n);
                detail = new String(m, 0, n, StandardCharsets.UTF_8).trim();
            }
            throw new IOException("推送文件失败: " + (detail.isEmpty() ? id : detail));
        } finally {
            // QUIT 后关闭
            try { sendSyncHeader(s, "QUIT", 0); } catch (Throwable ignored) { }
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    void close() {
        shutdown();
    }

    // ================= 内部：收发与清理 =================

    private void shutdown() {
        if (closed) return;
        closed = true;
        try { socket.close(); } catch (Throwable ignored) { }
        for (AdbStream s : streams.values()) {
            s.markClosed();
        }
        streams.clear();
    }

    private void sendSyncHeader(AdbStream s, String id, int value) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        b.put(id.getBytes(StandardCharsets.US_ASCII));
        b.putInt(value);
        s.write(b.array(), 0, 8);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private void sendQuiet(int cmd, int arg0, int arg1, int dataLen) {
        try {
            send(cmd, arg0, arg1, null, 0, 0);
        } catch (Throwable ignored) {
        }
    }

    private void send(int cmd, int arg0, int arg1, byte[] data, int off, int len) throws IOException {
        byte[] h = new byte[24];
        ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd);
        bb.putInt(arg0);
        bb.putInt(arg1);
        bb.putInt(len);
        int sum = 0;
        if (data != null) {
            for (int i = off; i < off + len; i++) sum += data[i] & 0xFF;
        }
        bb.putInt(sum);
        bb.putInt(cmd ^ 0xFFFFFFFF);
        synchronized (writeLock) {
            if (closed) throw new IOException("adb 已关闭");
            out.write(h);
            if (data != null && len > 0) out.write(data, off, len);
            out.flush();
        }
    }

    private Msg readMsg() throws IOException {
        byte[] h = new byte[24];
        readFully(in, h, 0, 24);
        return parseMsg(h);
    }

    /** 若在报文开头就超时返回 null（只用于握手阶段，避免半包时重试导致错位）。 */
    private Msg readMsgOrIdle() throws IOException {
        int b0;
        try {
            b0 = in.read();
        } catch (SocketTimeoutException te) {
            return null;
        }
        if (b0 < 0) throw new EOFException("adb 连接已关闭");
        byte[] h = new byte[24];
        h[0] = (byte) b0;
        readFully(in, h, 1, 23);
        return parseMsg(h);
    }

    private Msg parseMsg(byte[] h) throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = bb.getInt();
        m.arg0 = bb.getInt();
        m.arg1 = bb.getInt();
        int len = bb.getInt();
        bb.getInt();                    // data_crc：只校验 magic，不校验 crc
        int magic = bb.getInt();
        if (m.cmd != (magic ^ 0xFFFFFFFF)) throw new IOException("adb 报文 magic 不对");
        if (len < 0 || len > MAX_RX_PACKET) throw new IOException("adb 报文长度异常: " + len);
        if (len > 0) {
            m.data = new byte[len];
            readFully(in, m.data, 0, len);
        } else {
            m.data = EMPTY;
        }
        return m;
    }

    static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, off + got, len - got);
            if (n < 0) throw new EOFException("adb 连接已关闭");
            got += n;
        }
    }

    // ================= 流 =================

    /** 一条 ADB 流：读是阻塞的（EOF 返回 -1 / 抛 EOFException）；写按设备 maxdata 自动分片并等流控 OKAY。 */
    static final class AdbStream {
        final AdbHost host;
        final int localId;
        volatile int remoteId;
        volatile boolean opened, writable, closed;

        private final ArrayDeque<byte[]> rx = new ArrayDeque<>();
        private long rxBytes;
        private int rxOff;

        AdbStream(AdbHost host, int localId) {
            this.host = host;
            this.localId = localId;
        }

        synchronized void deliver(byte[] data) {
            if (data == null || data.length == 0) return;
            rx.add(data);
            rxBytes += data.length;
            notifyAll();
        }

        synchronized void closeFromPeer() {
            closed = true;
            notifyAll();
        }

        synchronized void markClosed() {
            closed = true;
            notifyAll();
        }

        boolean isClosed() {
            return closed;
        }

        /** 读一些字节；流已关闭且没数据时返回 -1。 */
        int read(byte[] b, int off, int len) throws IOException {
            synchronized (this) {
                while (true) {
                    byte[] head = rx.peek();
                    if (head != null) {
                        int n = Math.min(len, head.length - rxOff);
                        System.arraycopy(head, rxOff, b, off, n);
                        rxOff += n;
                        rxBytes -= n;
                        if (rxOff >= head.length) {
                            rx.poll();
                            rxOff = 0;
                        }
                        notifyAll();        // 唤醒因背压等待的收包线程
                        return n;
                    }
                    if (closed) return -1;
                    try {
                        wait(100);
                    } catch (InterruptedException e) {
                        throw new IOException("读被中断");
                    }
                }
            }
        }

        void readFully(byte[] b, int off, int len) throws IOException {
            int got = 0;
            while (got < len) {
                int n = read(b, off + got, len - got);
                if (n < 0) throw new EOFException("adb 流已关闭");
                got += n;
            }
        }

        void write(byte[] data, int off, int len) throws IOException {
            int pos = off;
            int end = off + len;
            int maxChunk = Math.max(1024, host.remoteMaxData);
            while (pos < end) {
                int n = Math.min(end - pos, maxChunk);
                synchronized (this) {
                    while (!closed && !writable) {
                        if (host.closed) {
                            closed = true;
                            break;
                        }
                        try {
                            wait(100);
                        } catch (InterruptedException e) {
                            throw new IOException("写被中断");
                        }
                    }
                    if (closed) throw new IOException("adb 流已关闭");
                    if (remoteId == 0) throw new IOException("adb 流还没就绪");
                    writable = false;
                }
                host.send(CMD_WRTE, localId, remoteId, data, pos, n);
                pos += n;
            }
        }

        void close() {
            boolean sendClose;
            int rid;
            synchronized (this) {
                if (closed) return;
                closed = true;
                sendClose = remoteId != 0;
                rid = remoteId;
                notifyAll();
            }
            host.streams.remove(localId);
            if (sendClose) {
                try { host.send(CMD_CLSE, localId, rid, null, 0, 0); } catch (Throwable ignored) { }
            }
        }
    }
}
