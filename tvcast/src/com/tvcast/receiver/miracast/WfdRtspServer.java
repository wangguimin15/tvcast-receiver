package com.tvcast.receiver.miracast;

import com.tvcast.receiver.AppLog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal Wi-Fi Display (Miracast) RTSP sink: answers M1 (GET_PARAMETER), accepts M2/M3
 * (SET_PARAMETER), performs M4 SETUP / M5 PLAY towards the source and then lets RTP flow.
 */
public final class WfdRtspServer {

    public interface Listener {
        /** The source is about to send RTP to this local port. */
        void onStreamPort(int rtpPort);

        void onPlay();

        void onTeardown();

        void onError(String message);
    }

    private static final int DEFAULT_RTSP_PORT = 7236;
    private static final int RTP_PORT = 19000;

    private final Listener listener;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;

    private String sessionId = "1234567890";
    private int negotiatedRtpPort = RTP_PORT;

    public WfdRtspServer(Listener listener) {
        this.listener = listener;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "wfd-rtsp");
        acceptThread.start();
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket(DEFAULT_RTSP_PORT);
            AppLog.i("Miracast", "RTSP sink listening on " + DEFAULT_RTSP_PORT);
            while (running) {
                final Socket socket = serverSocket.accept();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handleConnection(socket);
                    }
                }, "wfd-rtsp-conn");
                t.start();
            }
        } catch (Throwable t) {
            if (running) {
                AppLog.w("Miracast", "RTSP accept failed: " + t);
                listener.onError("RTSP accept failed: " + t);
            }
        }
    }

    private void handleConnection(Socket socket) {
        try {
            socket.setSoTimeout(30000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            while (running && !socket.isClosed()) {
                String requestLine = reader.readLine();
                if (requestLine == null) {
                    break;
                }
                if (requestLine.isEmpty()) {
                    continue;
                }
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int c = line.indexOf(':');
                    if (c > 0) {
                        headers.put(line.substring(0, c).trim().toLowerCase(Locale.US),
                                line.substring(c + 1).trim());
                    }
                }
                int contentLength = 0;
                try {
                    contentLength = Integer.parseInt(headers.getOrDefault("content-length", "0"));
                } catch (NumberFormatException ignored) {
                }
                char[] body = new char[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = reader.read(body, read, contentLength - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                String payload = new String(body, 0, read);
                AppLog.i("Miracast", "RTSP << " + requestLine + " body=" + payload.replace("\r\n", "|"));

                String[] parts = requestLine.split(" ");
                String method = parts[0].toUpperCase(Locale.US);
                String cseq = headers.getOrDefault("cseq", "1");
                String response = handleRequest(method, headers, payload, cseq);
                if (response != null) {
                    out.write(response.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                if ("PLAY".equals(method)) {
                    // the source replies to our PLAY, then streams; nothing more to read here
                }
            }
        } catch (Throwable t) {
            AppLog.w("Miracast", "RTSP connection error: " + t);
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private String handleRequest(String method, Map<String, String> headers, String body, String cseq) {
        switch (method) {
            case "OPTIONS":
                return reply(200, "OK", cseq, null,
                        "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER, SETUP, PLAY, PAUSE, TEARDOWN\r\n");
            case "GET_PARAMETER":
                return reply(200, "OK", cseq, sinkParameters(), null);
            case "SET_PARAMETER":
                if (body.contains("wfd_trigger_method: SETUP")) {
                    listener.onStreamPort(negotiatedRtpPort);
                    String setup = sendSetup(headers);
                    return reply(200, "OK", cseq, null, null) + (setup == null ? "" : setup);
                }
                return reply(200, "OK", cseq, null, null);
            case "SETUP":
                negotiatedRtpPort = parseClientPort(headers.get("transport"), negotiatedRtpPort);
                listener.onStreamPort(negotiatedRtpPort);
                return reply(200, "OK", cseq, null,
                        "Transport: RTP/AVP/UDP;unicast;client_port=" + negotiatedRtpPort + "\r\n"
                                + "Session: " + sessionId + ";timeout=30\r\n");
            case "PLAY":
                listener.onPlay();
                return reply(200, "OK", cseq, null, "Session: " + sessionId + "\r\n");
            case "PAUSE":
            case "TEARDOWN":
                listener.onTeardown();
                return reply(200, "OK", cseq, null, null);
            default:
                return reply(501, "Not Implemented", cseq, null, null);
        }
    }

    private String sendSetup(Map<String, String> headers) {
        String url = headers.getOrDefault("x-wfd-presentation-url", "rtsp://localhost/wfd1.0/streamid=0");
        return "SETUP " + url + " RTSP/1.0\r\n"
                + "CSeq: 2\r\n"
                + "Transport: RTP/AVP/UDP;unicast;client_port=" + negotiatedRtpPort + "\r\n"
                + "Session: " + sessionId + "\r\n\r\n"
                + "PLAY " + url + " RTSP/1.0\r\n"
                + "CSeq: 3\r\n"
                + "Session: " + sessionId + "\r\n\r\n";
    }

    private static int parseClientPort(String transport, int fallback) {
        if (transport == null) {
            return fallback;
        }
        int idx = transport.indexOf("client_port=");
        if (idx < 0) {
            return fallback;
        }
        String rest = transport.substring(idx + "client_port=".length());
        int end = 0;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) {
            end++;
        }
        try {
            return Integer.parseInt(rest.substring(0, end));
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static String sinkParameters() {
        return "wfd_video_formats: 00 00 02 10 0001FFFF 1FFFFFFF 00000FFF 00 0000 0000 00 00\r\n"
                + "wfd_audio_codecs: AAC 00000007 00\r\n"
                + "wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play\r\n"
                + "wfd_uibc_capability: none\r\n"
                + "wfd_content_protection: none\r\n";
    }

    private static String reply(int code, String reason, String cseq, String body, String extraHeaders) {
        StringBuilder sb = new StringBuilder();
        sb.append("RTSP/1.0 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("CSeq: ").append(cseq).append("\r\n");
        if (extraHeaders != null) {
            sb.append(extraHeaders);
        }
        if (body != null && !body.isEmpty()) {
            sb.append("Content-Type: text/parameters\r\n");
            sb.append("Content-Length: ").append(body.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
        }
        sb.append("\r\n");
        if (body != null && !body.isEmpty()) {
            sb.append(body);
        }
        return sb.toString();
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
        }
    }
}
