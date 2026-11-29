package com.tvcast.receiver.miracast;

import com.tvcast.receiver.AppLog;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wi-Fi Display session initiator (sink side). In WFD the SOURCE listens on TCP 7236 and the
 * sink must dial it; both sides then speak RTSP over the same connection (M1..M7).
 */
public final class WfdSession {

    public interface Listener {
        void onSessionStarted(String peerAddress);

        void onStreamStart(int rtpPort);

        void onStreamStop();

        void onSessionFailed(String reason);
    }

    private static final int RTSP_PORT = 7236;
    private static final int RTP_PORT = 19000;
    private static final int CONNECT_TIMEOUT_MS = 400;
    private static final String VIDEO_FORMATS =
            "00 00 02 10 000001C0 00000000 00000000 00 0000 0000 00 none none";

    private final Listener listener;
    private volatile boolean running;
    private Thread thread;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private int outCseq = 1;
    private String presentationUrl = "";
    private String sessionId = "";
    private boolean setupSent;
    private boolean playSent;

    public WfdSession(Listener listener) {
        this.listener = listener;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "wfd-session");
        thread.start();
    }

    private void loop() {
        while (running) {
            Socket s = dialSource();
            if (s == null) {
                sleep(2000);
                continue;
            }
            try {
                socket = s;
                in = s.getInputStream();
                out = s.getOutputStream();
                String peer = s.getInetAddress().getHostAddress();
                AppLog.i("Miracast", "WFD session connected to source " + peer);
                listener.onSessionStarted(peer);
                sendOptions();
                sessionLoop();
            } catch (Throwable t) {
                AppLog.w("Miracast", "WFD session error: " + t);
                listener.onSessionFailed(String.valueOf(t));
            } finally {
                close();
                listener.onStreamStop();
            }
            if (running) {
                sleep(1000);
            }
        }
    }

    /** Finds the peer that listens on 7236 inside the p2p subnet; keeps that socket for the session. */
    private Socket dialSource() {
        String prefix = p2pPrefix();
        if (prefix == null) {
            return null;
        }
        for (int host = 2; host <= 254; host++) {
            if (!running) {
                return null;
            }
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(prefix + host, RTSP_PORT), CONNECT_TIMEOUT_MS);
                return s;
            } catch (Throwable ignored) {
                try {
                    s.close();
                } catch (Throwable ignored2) {
                }
            }
        }
        return null;
    }

    private static String p2pPrefix() {
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : all) {
                String name = ni.getName();
                if (name == null || !name.startsWith("p2p")) {
                    continue;
                }
                for (java.net.InterfaceAddress addr : ni.getInterfaceAddresses()) {
                    java.net.InetAddress ip = addr.getAddress();
                    if (ip instanceof java.net.Inet4Address) {
                        String host = ip.getHostAddress();
                        int dot = host.lastIndexOf('.');
                        if (dot > 0) {
                            return host.substring(0, dot + 1);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "192.168.49.";
    }

    private void sendOptions() {
        String req = "OPTIONS * RTSP/1.0\r\nCSeq: " + (outCseq++) + "\r\n"
                + "Require: org.wfa.wfd1.0\r\n\r\n";
        write(req);
    }

    private void sessionLoop() throws Exception {
        while (running && socket != null && !socket.isClosed()) {
            String msg = readMessage();
            if (msg == null) {
                return;
            }
            if (msg.startsWith("RTSP/1.0")) {
                handleResponse(msg);
            } else {
                handleRequest(msg);
            }
        }
    }

    private void handleRequest(String msg) {
        String first = firstLine(msg);
        String cseq = header(msg, "CSeq");
        if (first.startsWith("OPTIONS")) {
            reply(cseq, "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER, SETUP, PLAY, PAUSE, TEARDOWN");
        } else if (first.startsWith("GET_PARAMETER")) {
            String body = "wfd_video_formats: " + VIDEO_FORMATS + "\r\n"
                    + "wfd_audio_codecs: AAC 00000001 00\r\n"
                    + "wfd_client_rtp_ports: RTP/AVP/UDP;unicast " + RTP_PORT + " 0 mode=play\r\n"
                    + "wfd_content_protection: none\r\n"
                    + "wfd_uibc_capability: none\r\n";
            replyWithBody(cseq, body);
        } else if (first.startsWith("SET_PARAMETER")) {
            String body = bodyOf(msg);
            if (body.contains("wfd_presentation_URL")) {
                Matcher m = Pattern.compile("wfd_presentation_URL:\\s*(\\S+)").matcher(body);
                if (m.find()) {
                    presentationUrl = m.group(1);
                    AppLog.i("Miracast", "presentation url " + presentationUrl);
                }
            }
            if (body.contains("wfd_trigger_method")) {
                if (body.contains("SETUP")) {
                    sendSetup();
                } else if (body.contains("PLAY")) {
                    sendPlay();
                } else if (body.contains("TEARDOWN")) {
                    running = false;
                }
            }
            reply(cseq, null);
        } else if (first.startsWith("TEARDOWN")) {
            reply(cseq, null);
            running = false;
        } else {
            reply(cseq, null);
        }
    }

    private void handleResponse(String msg) {
        String first = firstLine(msg);
        if (first.contains("200") && setupSent && !playSent) {
            sendPlay();
        }
        if (first.contains("200") && msg.contains("Session:")) {
            String s = header(msg, "Session");
            if (s != null && !s.isEmpty()) {
                sessionId = s.split(";")[0].trim();
            }
        }
    }

    private void sendSetup() {
        String url = presentationUrl.isEmpty() ? "rtsp://localhost/wfd1.0/streamid=0" : presentationUrl;
        String req = "SETUP " + url + " RTSP/1.0\r\nCSeq: " + (outCseq++) + "\r\n"
                + "Transport: RTP/AVP/UDP;unicast;client_port=" + RTP_PORT + "\r\n"
                + (sessionId.isEmpty() ? "" : "Session: " + sessionId + "\r\n")
                + "\r\n";
        write(req);
        setupSent = true;
        AppLog.i("Miracast", "sent SETUP client_port=" + RTP_PORT);
    }

    private void sendPlay() {
        String url = presentationUrl.isEmpty() ? "rtsp://localhost/wfd1.0/streamid=0" : presentationUrl;
        String req = "PLAY " + url + " RTSP/1.0\r\nCSeq: " + (outCseq++) + "\r\n"
                + (sessionId.isEmpty() ? "" : "Session: " + sessionId + "\r\n")
                + "\r\n";
        write(req);
        playSent = true;
        AppLog.i("Miracast", "sent PLAY, RTP expected on " + RTP_PORT);
        listener.onStreamStart(RTP_PORT);
    }

    private void reply(String cseq, String extraHeader) {
        StringBuilder sb = new StringBuilder();
        sb.append("RTSP/1.0 200 OK\r\n");
        sb.append("CSeq: ").append(cseq == null ? "1" : cseq).append("\r\n");
        if (sessionId != null && !sessionId.isEmpty()) {
            sb.append("Session: ").append(sessionId).append("\r\n");
        }
        if (extraHeader != null) {
            sb.append(extraHeader).append("\r\n");
        }
        sb.append("\r\n");
        write(sb.toString());
    }

    private void replyWithBody(String cseq, String body) {
        StringBuilder sb = new StringBuilder();
        sb.append("RTSP/1.0 200 OK\r\n");
        sb.append("CSeq: ").append(cseq == null ? "1" : cseq).append("\r\n");
        sb.append("Content-Type: text/parameters\r\n");
        sb.append("Content-Length: ").append(body.getBytes(StandardCharsets.UTF_8).length).append("\r\n\r\n");
        sb.append(body);
        write(sb.toString());
    }

    private void write(String s) {
        try {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.flush();
            AppLog.i("Miracast", "RTSP >> " + firstLine(s));
        } catch (Throwable t) {
            AppLog.w("Miracast", "write failed: " + t);
        }
    }

    private String readMessage() {
        try {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                sb.append((char) c);
                if (sb.length() >= 4 && sb.charAt(sb.length() - 4) == '\r' && sb.charAt(sb.length() - 3) == '\n'
                        && sb.charAt(sb.length() - 2) == '\r' && sb.charAt(sb.length() - 1) == '\n') {
                    break;
                }
                if (sb.length() > 64 * 1024) {
                    return null;
                }
            }
            if (sb.length() == 0) {
                return null;
            }
            int len = 0;
            Matcher m = Pattern.compile("(?i)Content-Length:\\s*(\\d+)").matcher(sb);
            if (m.find()) {
                len = Integer.parseInt(m.group(1));
            }
            if (len > 0) {
                byte[] body = new byte[len];
                int read = 0;
                while (read < len) {
                    int n = in.read(body, read, len - read);
                    if (n <= 0) {
                        break;
                    }
                    read += n;
                }
                sb.append(new String(body, 0, read, StandardCharsets.UTF_8));
            }
            String msg = sb.toString();
            AppLog.i("Miracast", "RTSP << " + firstLine(msg));
            return msg;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstLine(String msg) {
        int idx = msg.indexOf("\r\n");
        return idx > 0 ? msg.substring(0, idx) : msg;
    }

    private static String header(String msg, String name) {
        for (String line : msg.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return null;
    }

    private static String bodyOf(String msg) {
        int idx = msg.indexOf("\r\n\r\n");
        return idx >= 0 ? msg.substring(idx + 4) : "";
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void close() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Throwable ignored) {
        }
        socket = null;
        in = null;
        out = null;
    }

    public void stop() {
        running = false;
        close();
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }
}
