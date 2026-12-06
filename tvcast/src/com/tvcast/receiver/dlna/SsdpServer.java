package com.tvcast.receiver.dlna;

import com.tvcast.receiver.AppLog;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** SSDP discovery endpoint (UPnP 1.0). */
public final class SsdpServer {

    private static final String TAG = "SSDP";
    private static final String GROUP = "239.255.255.250";
    private static final int PORT = 1900;
    private static final String DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1";

    private static final String[] SERVICES = {
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:schemas-upnp-org:service:RenderingControl:1",
            "urn:schemas-upnp-org:service:ConnectionManager:1"
    };

    private final String uuid;
    private final String name;
    private final int httpPort;
    private final String ip;
    private final Random random = new Random();

    private volatile boolean running;
    private MulticastSocket socket;
    private Thread receiver;
    private Thread announcer;
    private ScheduledExecutorService replyExecutor;

    public SsdpServer(String uuid, String name, int httpPort, String ip) {
        this.uuid = uuid;
        this.name = name;
        this.httpPort = httpPort;
        this.ip = ip;
    }

    public void start() {
        if (httpPort <= 0) {
            AppLog.w(TAG, "DLNA HTTP 未就绪，SSDP 不启动");
            return;
        }
        try {
            socket = new MulticastSocket(null);
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(PORT));
            socket.setTimeToLive(4);
            try {
                socket.joinGroup(new InetSocketAddress(GROUP, PORT), null);
            } catch (Throwable t) {
                AppLog.w(TAG, "joinGroup 失败（仍可接收单播搜索）: " + t);
            }
        } catch (Throwable t) {
            AppLog.e(TAG, "无法绑定 1900 端口", t);
            return;
        }
        running = true;
        // one shared scheduler: M-SEARCH storms must not create a thread each
        replyExecutor = Executors.newSingleThreadScheduledExecutor();
        receiver = new Thread(new Runnable() {
            @Override
            public void run() {
                receiveLoop();
            }
        }, "ssdp-rx");
        receiver.setDaemon(true);
        receiver.start();

        announcer = new Thread(new Runnable() {
            @Override
            public void run() {
                announceLoop();
            }
        }, "ssdp-tx");
        announcer.setDaemon(true);
        announcer.start();

        AppLog.i(TAG, "SSDP 已启动 · uuid:" + uuid);
    }

    public void stop() {
        running = false;
        if (replyExecutor != null) {
            replyExecutor.shutdownNow();
            replyExecutor = null;
        }
        if (socket != null) {
            try {
                sendByeBye();
            } catch (Throwable ignored) {
            }
            try {
                socket.leaveGroup(new InetSocketAddress(GROUP, PORT), null);
            } catch (Throwable ignored) {
            }
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
            socket = null;
        }
    }

    private void receiveLoop() {
        byte[] buffer = new byte[2048];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String payload = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                if (!payload.toUpperCase(Locale.US).startsWith("M-SEARCH")) {
                    continue;
                }
                handleSearch(payload, packet.getAddress(), packet.getPort());
            } catch (Throwable t) {
                if (running) {
                    AppLog.w(TAG, "receive failed: " + t);
                }
            }
        }
    }

    private void handleSearch(String payload, final InetAddress from, final int port) {
        Map<String, String> headers = new LinkedHashMap<>();
        String[] lines = payload.split("\r\n");
        for (String line : lines) {
            int c = line.indexOf(':');
            if (c > 0) {
                headers.put(line.substring(0, c).trim().toUpperCase(Locale.US), line.substring(c + 1).trim());
            }
        }
        final String st = headers.get("ST");
        if (st == null || st.length() == 0) {
            return;
        }
        final List<String[]> targets = match(st);
        if (targets.isEmpty()) {
            return;
        }
        int mx = 1;
        try {
            mx = Math.max(1, Math.min(3, Integer.parseInt(headers.get("MX"))));
        } catch (Exception ignored) {
        }
        final int delay = random.nextInt(Math.min(180, mx * 90));
        AppLog.i(TAG, "设备搜索 " + com.tvcast.receiver.Ua.describe(headers.get("USER-AGENT"))
                + " · " + from.getHostAddress());
        final ScheduledExecutorService executor = replyExecutor;
        if (executor == null || executor.isShutdown()) {
            return;
        }
        try {
            executor.schedule(new Runnable() {
                @Override
                public void run() {
                    sendResponses(targets, from, port);
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            // executor shutting down between the check and the submit
        }    }

    private List<String[]> match(String st) {
        List<String[]> out = new ArrayList<>();
        if ("ssdp:all".equalsIgnoreCase(st)) {
            out.add(new String[]{"upnp:rootdevice", "uuid:" + uuid + "::upnp:rootdevice"});
            out.add(new String[]{"uuid:" + uuid, "uuid:" + uuid});
            out.add(new String[]{DEVICE_TYPE, "uuid:" + uuid + "::" + DEVICE_TYPE});
            for (String s : SERVICES) {
                out.add(new String[]{s, "uuid:" + uuid + "::" + s});
            }
            return out;
        }
        if ("upnp:rootdevice".equalsIgnoreCase(st)) {
            out.add(new String[]{"upnp:rootdevice", "uuid:" + uuid + "::upnp:rootdevice"});
            return out;
        }
        if (("uuid:" + uuid).equalsIgnoreCase(st)) {
            out.add(new String[]{"uuid:" + uuid, "uuid:" + uuid});
            return out;
        }
        String norm = st.trim().toLowerCase(Locale.US);
        if (DEVICE_TYPE.equalsIgnoreCase(st) || norm.contains("device:mediarenderer")) {
            out.add(new String[]{DEVICE_TYPE, "uuid:" + uuid + "::" + DEVICE_TYPE});
            return out;
        }
        for (String s : SERVICES) {
            /* tolerate ":1" / ":2" / no version suffix */
            String base = s.toLowerCase(Locale.US);
            int colon = base.lastIndexOf(":1");
            if (colon > 0) {
                base = base.substring(0, colon);
            }
            if (s.equalsIgnoreCase(st) || norm.startsWith(base)) {
                out.add(new String[]{s, "uuid:" + uuid + "::" + s});
                return out;
            }
        }
        return out;
    }

    private void sendResponses(List<String[]> targets, InetAddress to, int port) {
        DatagramSocket sender = null;
        try {
            /* Prefer the socket bound to 1900: some clients (Weibo) drop replies whose source port is not 1900. */
            DatagramSocket ssdp = socket;
            if (ssdp != null && !ssdp.isClosed()) {
                sender = ssdp;
            } else {
                sender = new DatagramSocket();
                sender.setSoTimeout(2000);
            }
            for (String[] t : targets) {
                String msg = "HTTP/1.1 200 OK\r\n"
                        + "CACHE-CONTROL: max-age=1800\r\n"
                        + "DATE: " + rfc1123() + "\r\n"
                        + "EXT:\r\n"
                        + "LOCATION: " + location() + "\r\n"
                        + "SERVER: Linux/1.0 UPnP/1.0 TVCast/1.0\r\n"
                        + "ST: " + t[0] + "\r\n"
                        + "USN: " + t[1] + "\r\n"
                        + "BOOTID.UPNP.ORG: 1\r\n"
                        + "CONFIGID.UPNP.ORG: 1\r\n"
                        + "\r\n";
                byte[] data = msg.getBytes(StandardCharsets.UTF_8);
                sender.send(new DatagramPacket(data, data.length, to, port));
            }
        } catch (Throwable t) {
            AppLog.w(TAG, "send response failed: " + t);
        } finally {
            if (sender != null && sender != socket) {
                sender.close();
            }
        }
    }

    private void announceLoop() {
        sendAlive();
        while (running) {
            for (int i = 0; i < 12 && running; i++) {   /* 每 60 秒重新宣告一次 */
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ignored) {
                }
            }
            if (running) {
                sendAlive();
            }
        }
    }

    /** 组播 socket 在休眠/网络切换后可能静默失效，这里做自愈 */
    private void ensureSocket() {
        try {
            if (socket != null && !socket.isClosed()) {
                return;
            }
            socket = new MulticastSocket(null);
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(PORT));
            socket.setTimeToLive(4);
            socket.joinGroup(new InetSocketAddress(GROUP, PORT), null);
            AppLog.i(TAG, "组播 socket 已重建");
        } catch (Throwable t) {
            AppLog.w(TAG, "socket rebuild failed: " + t);
            socket = null;
        }
    }

    private void sendAlive() {
        try {
            ensureSocket();
            if (socket == null) {
                return;
            }
            List<String[]> targets = match("ssdp:all");
            for (int round = 0; round < 2; round++) {
                for (String[] t : targets) {
                    String msg = "NOTIFY * HTTP/1.1\r\n"
                            + "HOST: " + GROUP + ":" + PORT + "\r\n"
                            + "CACHE-CONTROL: max-age=1800\r\n"
                            + "LOCATION: " + location() + "\r\n"
                            + "NT: " + t[0] + "\r\n"
                            + "NTS: ssdp:alive\r\n"
                            + "SERVER: Linux/1.0 UPnP/1.0 TVCast/1.0\r\n"
                            + "USN: " + t[1] + "\r\n"
                            + "BOOTID.UPNP.ORG: 1\r\n"
                            + "CONFIGID.UPNP.ORG: 1\r\n"
                            + "\r\n";
                    byte[] data = msg.getBytes(StandardCharsets.UTF_8);
                    socket.send(new DatagramPacket(data, data.length,
                            InetAddress.getByName(GROUP), PORT));
                }
                Thread.sleep(60);
            }
            AppLog.i(TAG, "已广播 ssdp:alive (" + name + ")");
        } catch (Throwable t) {
            AppLog.w(TAG, "announce failed, will rebuild socket: " + t);
            try {
                if (socket != null) socket.close();
            } catch (Throwable ignored) { }
            socket = null;      /* 下一次 tick 由 ensureSocket() 重建 */
        }
    }

    private void sendByeBye() {
        try {
            List<String[]> targets = match("ssdp:all");
            for (String[] t : targets) {
                String msg = "NOTIFY * HTTP/1.1\r\n"
                        + "HOST: " + GROUP + ":" + PORT + "\r\n"
                        + "NT: " + t[0] + "\r\n"
                        + "NTS: ssdp:byebye\r\n"
                        + "USN: " + t[1] + "\r\n"
                        + "\r\n";
                byte[] data = msg.getBytes(StandardCharsets.UTF_8);
                socket.send(new DatagramPacket(data, data.length,
                        InetAddress.getByName(GROUP), PORT));
            }
        } catch (Throwable ignored) {
        }
    }

    private String location() {
        String host = ip;
        try {
            String now = com.tvcast.receiver.Net.ipString();
            if (now != null && now.length() > 0 && !"0.0.0.0".equals(now)) {
                host = now;
            }
        } catch (Throwable ignored) {
        }
        return "http://" + host + ":" + httpPort + "/description.xml";
    }

    private static String rfc1123() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date());
    }
}
