package com.tvcast.receiver.dlna;

import android.content.Context;
import android.media.AudioManager;

import com.tvcast.receiver.AppLog;
import com.tvcast.receiver.Net;
import com.tvcast.receiver.PlaybackEngine;
import com.tvcast.receiver.Prefs;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * UPnP MediaRenderer (DMR) HTTP endpoint: device description, SCPD documents,
 * SOAP control, event subscription stub.
 */
public final class DlnaServer {

    private static final String TAG = "DLNA";

    private static final String AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    private static final String RCS = "urn:schemas-upnp-org:service:RenderingControl:1";
    private static final String CMS = "urn:schemas-upnp-org:service:ConnectionManager:1";

    private static final String AVT_ID = "urn:upnp-org:serviceId:AVTransport";
    private static final String RCS_ID = "urn:upnp-org:serviceId:RenderingControl";
    private static final String CMS_ID = "urn:upnp-org:serviceId:ConnectionManager";

    private final Context ctx;
    private final Prefs prefs;
    private final PlaybackEngine player;
    private final AudioManager audio;

    private volatile boolean running;
    private ServerSocket server;
    private ExecutorService pool;
    private int port;

    public DlnaServer(Context context, Prefs prefs, PlaybackEngine player) {
        this.ctx = context;
        this.prefs = prefs;
        this.player = player;
        this.audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    public int port() {
        return port;
    }

    public void start() {
        pool = Executors.newFixedThreadPool(16);
        ServerSocket bound = null;
        int first = prefs.dlnaPort();
        for (int p = first; p <= first + 10 && p <= 65535; p++) {
            try {
                ServerSocket candidate = new ServerSocket();
                candidate.setReuseAddress(true);
                candidate.bind(new InetSocketAddress(p));
                bound = candidate;
                port = p;
                break;
            } catch (IOException e) {
                AppLog.w(TAG, "端口 " + p + " 不可用: " + e.getMessage());
            }
        }
        if (bound == null) {
            AppLog.e(TAG, "没有可用端口，DLNA 未启动");
            return;
        }
        server = bound;
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "dlna-http");
        t.setDaemon(true);
        t.start();
        AppLog.i(TAG, "HTTP 服务已启动，端口 " + port);
    }

    public void stop() {
        running = false;
        try {
            if (server != null) {
                server.close();
            }
        } catch (Throwable ignored) {
        }
        server = null;
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket socket = server.accept();
                if (pool != null) {
                    pool.execute(new Runnable() {
                        @Override
                        public void run() {
                            handle(socket);
                        }
                    });
                } else {
                    socket.close();
                }
            } catch (Throwable t) {
                if (running) {
                    AppLog.w(TAG, "accept failed: " + t);
                }
            }
        }
    }

    // ------------------------------------------------------------------ HTTP

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            socket.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.length() == 0) {
                return;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(in)) != null && line.length() > 0) {
                int c = line.indexOf(':');
                if (c > 0) {
                    headers.put(line.substring(0, c).trim().toLowerCase(Locale.US), line.substring(c + 1).trim());
                }
            }
            byte[] body = readBody(in, headers);

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            String query = null;
            int q = path.indexOf('?');
            if (q >= 0) {
                query = path.substring(q + 1);
                path = path.substring(0, q);
            }
            if (shouldLog(method, path, body)) {
                AppLog.i(TAG, method + " " + path + (body.length > 0 ? " (" + body.length + "B)" : ""));
            }

            if ("GET".equals(method) || "HEAD".equals(method)) {
                if ("/description.xml".equals(path) || "/".equals(path)) {
                    sendXml(socket, descriptionXml());
                } else if (path.startsWith("/scpd/")) {
                    String doc = scpd(path.substring(6));
                    if (doc == null) {
                        sendStatus(socket, 404, "Not Found", "text/plain", new byte[0]);
                    } else {
                        sendXml(socket, doc);
                    }
                } else {
                    sendStatus(socket, 404, "Not Found", "text/plain", new byte[0]);
                }
            } else if ("POST".equals(method)) {
                Soap.Request req = Soap.parse(body);
                String xml = dispatch(path, req, headers.get("user-agent"));
                if (xml.startsWith("#FAULT#")) {
                    send(socket, 500, "Internal Server Error", "text/xml; charset=\"utf-8\"",
                            xml.substring(7).getBytes(StandardCharsets.UTF_8), null);
                } else {
                    sendXml(socket, xml);
                }
            } else if ("SUBSCRIBE".equals(method)) {
                Map<String, String> extra = new LinkedHashMap<>();
                extra.put("SID", "uuid:" + prefs.uuid());
                extra.put("TIMEOUT", "Second-1800");
                send(socket, 200, "OK", "text/xml; charset=\"utf-8\"", new byte[0], extra);
            } else if ("UNSUBSCRIBE".equals(method)) {
                sendStatus(socket, 200, "OK", "text/plain", new byte[0]);
            } else {
                sendStatus(socket, 405, "Method Not Allowed", "text/plain", new byte[0]);
            }
        } catch (Throwable t) {
            AppLog.w(TAG, "request failed: " + t);
        } finally {
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Only log meaningful control traffic; controllers poll GetPositionInfo every second. */
    private static boolean shouldLog(String method, String path, byte[] body) {
        if (!"POST".equals(method)) {
            return true;
        }
        if (body == null || body.length == 0) {
            return false;
        }
        String xml = new String(body, StandardCharsets.UTF_8);
        return xml.contains("SetAVTransportURI") || xml.contains("<u:Play")
                || xml.contains("<u:Pause") || xml.contains("<u:Stop")
                || xml.contains("<u:Seek");
    }
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                buf.write(c);
            }
        }
        if (c == -1 && buf.size() == 0) {
            return null;
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String te = headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) {
                    break;
                }
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) {
                    sizeLine = sizeLine.substring(0, semi);
                }
                int size;
                try {
                    size = Integer.parseInt(sizeLine.trim(), 16);
                } catch (Exception e) {
                    break;
                }
                if (size <= 0) {
                    readLine(in);
                    break;
                }
                byte[] chunk = new byte[size];
                int read = 0;
                while (read < size) {
                    int n = in.read(chunk, read, size - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                out.write(chunk, 0, read);
                readLine(in);
            }
            return out.toByteArray();
        }
        String cl = headers.get("content-length");
        if (cl == null) {
            return new byte[0];
        }
        int length;
        try {
            length = Integer.parseInt(cl.trim());
        } catch (Exception e) {
            return new byte[0];
        }
        if (length <= 0 || length > 4 * 1024 * 1024) {
            return new byte[0];
        }
        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        return body;
    }

    private void sendXml(Socket socket, String xml) throws IOException {
        sendStatus(socket, 200, "OK", "text/xml; charset=\"utf-8\"", xml.getBytes(StandardCharsets.UTF_8));
    }

    private void sendStatus(Socket socket, int code, String reason, String type, byte[] body) throws IOException {
        send(socket, code, reason, type, body, null);
    }

    private void send(Socket socket, int code, String reason, String type, byte[] body,
                      Map<String, String> extra) throws IOException {
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("Server: Linux/1.0 UPnP/1.0 TVCast/1.0\r\n");
        sb.append("Date: ").append(rfc1123()).append("\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: close\r\n");
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static String rfc1123() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date());
    }

    // ------------------------------------------------------------- description

    private String baseUrl() {
        return "http://" + Net.ipString() + ":" + port;
    }

    private String descriptionXml() {
        String uuid = prefs.uuid();
        String name = prefs.deviceName();
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<device>"
                + "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
                + "<friendlyName>" + Didl.escape(name) + "</friendlyName>"
                + "<manufacturer>TVCast</manufacturer>"
                + "<manufacturerURL>https://tvcast.local/</manufacturerURL>"
                + "<modelDescription>Android TV DLNA receiver</modelDescription>"
                + "<modelName>TVCast Receiver</modelName>"
                + "<modelNumber>1.0</modelNumber>"
                + "<serialNumber>" + uuid.substring(0, 8) + "</serialNumber>"
                + "<UDN>uuid:" + uuid + "</UDN>"
                + "<dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>"
                + "<serviceList>"
                + service(AVT, AVT_ID, "/scpd/AVTransport.xml", "/control/AVTransport", "/event/AVTransport")
                + service(RCS, RCS_ID, "/scpd/RenderingControl.xml", "/control/RenderingControl", "/event/RenderingControl")
                + service(CMS, CMS_ID, "/scpd/ConnectionManager.xml", "/control/ConnectionManager", "/event/ConnectionManager")
                + "</serviceList>"
                + "</device></root>";
    }

    private String service(String type, String id, String scpd, String control, String event) {
        String base = baseUrl();
        return "<service>"
                + "<serviceType>" + type + "</serviceType>"
                + "<serviceId>" + id + "</serviceId>"
                + "<SCPDURL>" + scpd + "</SCPDURL>"
                + "<controlURL>" + control + "</controlURL>"
                + "<eventSubURL>" + event + "</eventSubURL>"
                + "</service>";
    }

    private String scpd(String file) {
        if ("AVTransport.xml".equals(file)) {
            return Scpd.avTransport();
        }
        if ("RenderingControl.xml".equals(file)) {
            return Scpd.renderingControl();
        }
        if ("ConnectionManager.xml".equals(file)) {
            return Scpd.connectionManager();
        }
        return null;
    }

    // -------------------------------------------------------------- SOAP calls

    private String dispatch(String path, Soap.Request req, String userAgent) {
        try {
            if (path.endsWith("/AVTransport")) {
                return avTransport(req, userAgent);
            }
            if (path.endsWith("/RenderingControl")) {
                return renderingControl(req);
            }
            if (path.endsWith("/ConnectionManager")) {
                return connectionManager(req);
            }
        } catch (Throwable t) {
            AppLog.e(TAG, "SOAP " + req.action + " failed", t);
            return Soap.fault(501, "Action Failed");
        }
        return Soap.fault(401, "Invalid Action");
    }

    private String avTransport(Soap.Request req, String userAgent) {
        String a = req.action;
        if ("SetAVTransportURI".equals(a)) {
            String uri = req.arg("CurrentURI");
            String meta = req.arg("CurrentURIMetaData");
            AppLog.i(TAG, "投屏请求来自 " + com.tvcast.receiver.Ua.describe(userAgent) + " · " + uri);
            applyDefaultVolume();
            com.tvcast.receiver.CastCore.get(ctx).requestCast(uri, meta);
            return ok(AVT, a);
        }
        if ("SetNextAVTransportURI".equals(a)) {
            return ok(AVT, a);
        }
        if ("Play".equals(a)) {
            AppLog.i(TAG, "Play");
            com.tvcast.receiver.CastCore.get(ctx).requestPlay();
            return ok(AVT, a);
        }
        if ("Pause".equals(a)) {
            AppLog.i(TAG, "Pause");
            player.pause();
            return ok(AVT, a);
        }
        if ("Stop".equals(a)) {
            AppLog.i(TAG, "Stop");
            player.stop();
            return ok(AVT, a);
        }
        if ("Seek".equals(a)) {
            int ms = parseTime(req.arg("Target"));
            AppLog.i(TAG, "Seek " + req.arg("Unit") + " -> " + ms + "ms");
            player.seekTo(ms);
            return ok(AVT, a);
        }
        if ("Next".equals(a) || "Previous".equals(a) || "SetPlayMode".equals(a)) {
            return ok(AVT, a);
        }
        if ("GetTransportInfo".equals(a)) {
            return Soap.envelope(AVT, a,
                    "CurrentTransportState", transportState(),
                    "CurrentTransportStatus", "OK",
                    "CurrentSpeed", "1");
        }
        if ("GetPositionInfo".equals(a)) {
            int pos = player.position();
            return Soap.envelope(AVT, a,
                    "Track", "1",
                    "TrackDuration", hms(player.duration()),
                    "TrackMetaData", "",
                    "TrackURI", player.uri(),
                    "RelTime", hms(pos),
                    "AbsTime", hms(pos),
                    "RelCount", "2147483647",
                    "AbsCount", "2147483647");
        }
        if ("GetMediaInfo".equals(a)) {
            return Soap.envelope(AVT, a,
                    "NrTracks", "1",
                    "MediaDuration", hms(player.duration()),
                    "CurrentURI", player.uri(),
                    "CurrentURIMetaData", "",
                    "NextURI", "",
                    "NextURIMetaData", "",
                    "PlayMedium", "NETWORK",
                    "RecordMedium", "NOT_IMPLEMENTED",
                    "WriteStatus", "NOT_IMPLEMENTED");
        }
        if ("GetTransportSettings".equals(a)) {
            return Soap.envelope(AVT, a,
                    "PlayMode", "NORMAL",
                    "RecQualityMode", "NOT_IMPLEMENTED");
        }
        if ("GetDeviceCapabilities".equals(a)) {
            return Soap.envelope(AVT, a,
                    "PlayMedia", "NETWORK",
                    "RecMedia", "NOT_IMPLEMENTED",
                    "RecQualityModes", "NOT_IMPLEMENTED");
        }
        if ("GetCurrentTransportActions".equals(a)) {
            String actions = player.uri().length() > 0 ? "Play,Pause,Stop,Seek" : "";
            return Soap.envelope(AVT, a, "Actions", actions);
        }
        return Soap.fault(401, "Invalid Action");
    }

    private String renderingControl(Soap.Request req) {
        String a = req.action;
        if ("GetVolume".equals(a)) {
            return Soap.envelope(RCS, a, "CurrentVolume", String.valueOf(volumePercent()));
        }
        if ("SetVolume".equals(a)) {
            setVolumePercent(parseInt(req.arg("DesiredVolume"), 50));
            return ok(RCS, a);
        }
        if ("GetMute".equals(a)) {
            return Soap.envelope(RCS, a, "CurrentMute", isMuted() ? "1" : "0");
        }
        if ("SetMute".equals(a)) {
            boolean mute = "1".equals(req.arg("DesiredMute"));
            if (audio != null) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            }
            return ok(RCS, a);
        }
        if ("ListPresets".equals(a)) {
            return Soap.envelope(RCS, a, "CurrentPresetNameList", "FactoryDefaults");
        }
        if ("SelectPreset".equals(a)) {
            return ok(RCS, a);
        }
        return Soap.fault(401, "Invalid Action");
    }

    private String connectionManager(Soap.Request req) {
        String a = req.action;
        if ("GetProtocolInfo".equals(a)) {
            return Soap.envelope(CMS, a, "Source", "", "Sink", sinkProtocols());
        }
        if ("GetCurrentConnectionIDs".equals(a)) {
            return Soap.envelope(CMS, a, "ConnectionIDs", "0");
        }
        if ("GetCurrentConnectionInfo".equals(a)) {
            return Soap.envelope(CMS, a,
                    "RcsID", "0",
                    "AVTransportID", "0",
                    "ProtocolInfo", "",
                    "PeerConnectionManager", "",
                    "PeerConnectionID", "-1",
                    "Direction", "Input",
                    "Status", "OK");
        }
        return Soap.fault(401, "Invalid Action");
    }

    private static String sinkProtocols() {
        String[] types = {
                "video/mp4", "video/x-matroska", "video/mpeg", "video/avi", "video/x-msvideo",
                "video/quicktime", "video/webm", "video/mp2t", "video/x-flv",
                "application/vnd.apple.mpegurl", "application/x-mpegurl",
                "audio/mpeg", "audio/mp4", "audio/aac", "audio/flac", "audio/wav", "audio/x-wav",
                "audio/ogg", "audio/x-ms-wma",
                "image/jpeg", "image/png", "image/gif", "image/bmp", "image/webp"
        };
        StringBuilder sb = new StringBuilder(768);
        for (String t : types) {
            sb.append("http-get:*:").append(t).append(":*,");
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    private String transportState() {
        PlaybackEngine.State s = player.state();
        switch (s) {
            case PLAYING:
                return "PLAYING";
            case PAUSED:
                return "PAUSED_PLAYBACK";
            case TRANSITIONING:
                return "TRANSITIONING";
            case STOPPED:
                return "STOPPED";
            default:
                return "NO_MEDIA_PRESENT";
        }
    }

    private int volumePercent() {
        if (audio == null) {
            return 50;
        }
        try {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            return max <= 0 ? 0 : Math.round(cur * 100f / max);
        } catch (Throwable t) {
            return 50;
        }
    }

    private void setVolumePercent(int percent) {
        if (audio == null) {
            return;
        }
        try {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int value = Math.max(0, Math.min(max, Math.round(max * percent / 100f)));
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
            AppLog.i(TAG, "音量 -> " + percent + "%");
        } catch (Throwable t) {
            AppLog.w(TAG, "set volume failed: " + t);
        }
    }

    private void applyDefaultVolume() {
        int vol = prefs.defaultVolume();
        if (vol >= 0) {
            setVolumePercent(vol);
        }
    }

    private boolean isMuted() {        if (audio == null) {
            return false;
        }
        try {
            return audio.isStreamMute(AudioManager.STREAM_MUSIC);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String ok(String service, String action) {
        return Soap.envelope(service, action);
    }

    static String hms(int ms) {
        if (ms < 0) {
            ms = 0;
        }
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }

    static int parseTime(String text) {
        if (text == null) {
            return 0;
        }
        String[] parts = text.trim().split(":");
        try {
            if (parts.length == 3) {
                return (int) ((Long.parseLong(parts[0]) * 3600 + Long.parseLong(parts[1]) * 60
                        + Double.parseDouble(parts[2])) * 1000);
            }
            if (parts.length == 2) {
                return (int) ((Long.parseLong(parts[0]) * 60 + Double.parseDouble(parts[1])) * 1000);
            }
            return (int) (Double.parseDouble(text) * 1000);
        } catch (Exception e) {
            return 0;
        }
    }

    static int parseInt(String text, int def) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
