package com.mumulink.receiver;

import android.util.Base64;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 局域网自动发现：每 2 秒广播一次 "MUMULINK_CAST_DISCOVER" 到 UDP 27185，
 * 电脑端 MuMuLink（开了「投送」）会单播回复
 *   "MUMULINK_CAST 1 &lt;tcp端口&gt; &lt;电脑名base64&gt;"
 * 收回复后上报设备列表（按 IP+端口去重，8 秒没再收到就移出列表）。
 */
final class Discovery {
    interface Listener {
        void onDevices(List<Device> devices);
    }

    static final class Device {
        final String name;
        final String host;
        final int port;
        long lastSeen;

        Device(String name, String host, int port) {
            this.name = name;
            this.host = host;
            this.port = port;
        }
    }

    private static final int UDP_PORT = 27185;
    private static final String REQUEST = "MUMULINK_CAST_DISCOVER";
    private static final long STALE_MS = 8000;

    private volatile boolean running;
    private Thread thread;
    private final AtomicInteger gen = new AtomicInteger();
    private final Map<String, Device> devices = new LinkedHashMap<>();

    void start(Listener listener) {
        if (running) return;
        running = true;
        final int myGen = gen.incrementAndGet();
        synchronized (devices) { devices.clear(); }
        thread = new Thread(() -> loop(listener, myGen), "cast-discovery");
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
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(300);
            byte[] req = REQUEST.getBytes(StandardCharsets.US_ASCII);
            byte[] buf = new byte[512];
            long lastSend = 0;
            boolean dirty = false;
            while (running && gen.get() == myGen) {
                long now = System.currentTimeMillis();
                if (now - lastSend >= 2000) {
                    lastSend = now;
                    for (InetAddress addr : broadcastAddresses()) {
                        try {
                            sock.send(new DatagramPacket(req, req.length, addr, UDP_PORT));
                        } catch (Exception ignored) {
                        }
                    }
                }
                boolean changed = false;
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    Device d = parseReply(p);
                    if (d != null) {
                        String key = d.host + ":" + d.port;
                        synchronized (devices) {
                            Device old = devices.get(key);
                            if (old == null) {
                                devices.put(key, d);
                                changed = true;
                            } else {
                                old.lastSeen = now;
                            }
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                } catch (Exception ignored) {
                }
                // 清理超时的电脑
                synchronized (devices) {
                    Iterator<Map.Entry<String, Device>> it = devices.entrySet().iterator();
                    while (it.hasNext()) {
                        Device d = it.next().getValue();
                        if (now - d.lastSeen > STALE_MS) {
                            it.remove();
                            changed = true;
                        }
                    }
                    if (changed || dirty) {
                        dirty = false;
                        List<Device> snapshot = new ArrayList<>(devices.values());
                        listener.onDevices(snapshot);
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
    }

    private static Device parseReply(DatagramPacket p) {
        try {
            String s = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII).trim();
            String[] parts = s.split(" ");
            if (parts.length < 4 || !"MUMULINK_CAST".equals(parts[0])) return null;
            int port = Integer.parseInt(parts[2]);
            if (port <= 0 || port > 65535) return null;
            String name = new String(Base64.decode(parts[3], Base64.DEFAULT), StandardCharsets.UTF_8);
            Device d = new Device(name.trim(), p.getAddress().getHostAddress(), port);
            d.lastSeen = System.currentTimeMillis();
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** 广播目标：全网广播 + 每块网卡的子网广播（部分路由器/电视盒子只认其中一个）。 */
    private static List<InetAddress> broadcastAddresses() {
        List<InetAddress> list = new ArrayList<>();
        try {
            list.add(InetAddress.getByName("255.255.255.255"));
        } catch (Exception ignored) {
        }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null) list.add(b);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }
}
