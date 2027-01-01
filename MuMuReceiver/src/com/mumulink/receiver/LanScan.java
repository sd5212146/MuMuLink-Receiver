package com.mumulink.receiver;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 直连掌机模式的局域网扫描：非阻塞连接同一 Wi-Fi 下每台设备的 5555 端口
 * （掌机开了 adb tcpip 5555 / 无线调试 才会通），连得上的就算一台可直连设备。
 * 每 4 秒扫一遍 /24 网段（254 个地址并发连，2.5 秒超时）。
 */
final class LanScan {
    interface Listener {
        void onHosts(List<String> hosts);
    }

    private static final int PORT = 5555;
    private static final long SCAN_TIMEOUT_MS = 2500;
    private static final long INTERVAL_MS = 4000;

    private volatile boolean running;
    private Thread thread;
    private final AtomicInteger gen = new AtomicInteger();

    void start(Listener listener) {
        running = true;
        final int myGen = gen.incrementAndGet();
        thread = new Thread(() -> loop(listener, myGen), "lan-scan");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        gen.incrementAndGet();
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void loop(Listener listener, int myGen) {
        while (running && gen.get() == myGen) {
            List<String> found;
            try {
                found = scanOnce(myGen);
            } catch (Throwable t) {
                found = new ArrayList<>();
            }
            if (!running || gen.get() != myGen) break;
            listener.onHosts(found);
            long end = System.currentTimeMillis() + INTERVAL_MS;
            while (running && gen.get() == myGen && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private List<String> scanOnce(int myGen) {
        List<String> targets = scanTargets();
        List<String> found = new ArrayList<>();
        Selector sel = null;
        Map<SocketChannel, String> pending = new LinkedHashMap<>();
        try {
            sel = Selector.open();
            for (String ip : targets) {
                try {
                    SocketChannel ch = SocketChannel.open();
                    ch.configureBlocking(false);
                    ch.connect(new InetSocketAddress(ip, PORT));
                    ch.register(sel, SelectionKey.OP_CONNECT, ip);
                    pending.put(ch, ip);
                } catch (Throwable ignored) {
                }
            }
            long deadline = System.currentTimeMillis() + SCAN_TIMEOUT_MS;
            while (running && gen.get() == myGen && !pending.isEmpty()
                    && System.currentTimeMillis() < deadline) {
                int n = sel.select(150);
                if (n > 0) {
                    Iterator<SelectionKey> it = sel.selectedKeys().iterator();
                    while (it.hasNext()) {
                        SelectionKey k = it.next();
                        it.remove();
                        SocketChannel ch = (SocketChannel) k.channel();
                        String ip = (String) k.attachment();
                        try {
                            if (ch.finishConnect()) found.add(ip);
                        } catch (Throwable ignored) {
                        }
                        pending.remove(ch);
                        try { k.cancel(); } catch (Throwable ignored) { }
                        try { ch.close(); } catch (Throwable ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            for (SocketChannel ch : pending.keySet()) {
                try { ch.close(); } catch (Throwable ignored) { }
            }
            if (sel != null) {
                try { sel.close(); } catch (Throwable ignored) { }
            }
        }
        return found;
    }

    /** 本机当前在局域网里的 IPv4（没有就返回空串）：显示在状态栏，方便和电脑上显示的地址核对是不是同一个网段。 */
    static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String s = a.getHostAddress();
                        if (s != null && !s.isEmpty()) return s;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 本机每块网卡的 /24 网段里的全部地址（去掉自己）。 */
    private static List<String> scanTargets() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address)) continue;
                    byte[] b = a.getAddress();
                    int self = ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16)
                            | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
                    int base = self & 0xFFFFFF00;
                    for (int i = 1; i <= 254; i++) {
                        int v = base | i;
                        if (v == self) continue;
                        String ip = (v >>> 24) + "." + ((v >>> 16) & 0xFF) + "."
                                + ((v >>> 8) & 0xFF) + "." + (v & 0xFF);
                        if (!out.contains(ip)) out.add(ip);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
