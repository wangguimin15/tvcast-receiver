package com.tvcast.receiver.dlna;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses the DIDL-Lite metadata that controllers attach to a cast request. */
public final class Didl {

    public static final class Meta {
        public String title = "";
        public String upnpClass = "";
        public String protocolInfo = "";
        public boolean image;
        public boolean video;
        public boolean audio;

        public boolean hasMedia() {
            return image || video || audio;
        }
    }

    private static final Pattern TITLE = Pattern.compile("<dc:title>(.*?)</dc:title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern CLASS = Pattern.compile("<upnp:class>(.*?)</upnp:class>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern RES = Pattern.compile("<res\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROTOCOL = Pattern.compile("protocolInfo\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);

    private Didl() {
    }

    public static Meta parse(String didl) {
        Meta meta = new Meta();
        if (didl == null || didl.length() == 0) {
            return meta;
        }
        Matcher m = TITLE.matcher(didl);
        if (m.find()) {
            meta.title = decode(m.group(1)).trim();
        }
        m = CLASS.matcher(didl);
        if (m.find()) {
            meta.upnpClass = m.group(1).trim();
        }
        m = RES.matcher(didl);
        if (m.find()) {
            Matcher p = PROTOCOL.matcher(m.group(1));
            if (p.find()) {
                meta.protocolInfo = p.group(1).trim();
            }
        }
        classify(meta);
        return meta;
    }

    public static Meta classify(Meta meta) {
        String cls = meta.upnpClass == null ? "" : meta.upnpClass.toLowerCase(Locale.US);
        if (cls.contains("imageitem")) {
            meta.image = true;
            return meta;
        }
        if (cls.contains("videoitem")) {
            meta.video = true;
            return meta;
        }
        if (cls.contains("audioitem")) {
            meta.audio = true;
            return meta;
        }
        String type = contentType(meta.protocolInfo);
        if (type.startsWith("image/")) {
            meta.image = true;
        } else if (type.startsWith("video/")) {
            meta.video = true;
        } else if (type.startsWith("audio/")) {
            meta.audio = true;
        }
        return meta;
    }

    public static String contentType(String protocolInfo) {
        if (protocolInfo == null) {
            return "";
        }
        String[] parts = protocolInfo.split(":");
        if (parts.length >= 3) {
            return parts[2].toLowerCase(Locale.US).trim();
        }
        return "";
    }

    public static void classifyByUri(Meta meta, String uri) {
        String path = uri == null ? "" : uri.toLowerCase(Locale.US);
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        if (path.matches(".*\\.(jpg|jpeg|png|gif|bmp|webp|heic)$")) {
            meta.image = true;
        } else if (path.matches(".*\\.(mp3|aac|m4a|flac|wav|ogg|wma|ape)$")) {
            meta.audio = true;
        } else if (path.matches(".*\\.(mp4|m4v|mkv|avi|mov|ts|m3u8|flv|wmv|mpg|mpeg|webm)$")) {
            meta.video = true;
        }
    }

    public static String titleFromUri(String uri) {
        if (uri == null) {
            return "";
        }
        String p = uri;
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        int slash = p.lastIndexOf('/');
        if (slash >= 0) {
            p = p.substring(slash + 1);
        }
        try {
            p = java.net.URLDecoder.decode(p, "UTF-8");
        } catch (Exception ignored) {
        }
        return p.length() == 0 ? uri : p;
    }

    public static String decode(String xml) {
        if (xml == null) {
            return "";
        }
        return xml.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    public static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                        sb.append(' ');
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
