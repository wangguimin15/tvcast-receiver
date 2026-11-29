package com.tvcast.receiver;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal HLS master-playlist handling.
 *
 * <p>Android's MediaPlayer picks a variant on its own and often lands on an audio-only
 * rendition (咪咕 4K streams show this as "有声音没画面"). We read the master playlist and
 * hand MediaPlayer an explicit video variant, with an H.264 fallback for sets/streams
 * where the HEVC rendition does not decode.</p>
 */
final class Hls {

    private static final String TAG = "Hls";
    private static final Pattern RES = Pattern.compile("RESOLUTION=(\\d+)x(\\d+)");
    private static final Pattern BW = Pattern.compile("BANDWIDTH=(\\d+)");

    private static Boolean hevcSupported;

    private Hls() {
    }

    static final class Variant {
        final String url;
        final int height;
        final long bandwidth;
        final boolean avc;
        final boolean hevc;

        Variant(String url, int height, long bandwidth, boolean avc, boolean hevc) {
            this.url = url;
            this.height = height;
            this.bandwidth = bandwidth;
            this.avc = avc;
            this.hevc = hevc;
        }
    }

    static boolean isPlaylist(String url) {
        String p = stripQuery(url);
        return p.endsWith(".m3u8") || p.endsWith(".m3u");
    }

    static boolean isFlv(String url) {
        return stripQuery(url).endsWith(".flv");
    }

    private static String stripQuery(String url) {
        if (url == null) {
            return "";
        }
        String p = url.toLowerCase(Locale.ROOT);
        int q = p.indexOf('?');
        return q >= 0 ? p.substring(0, q) : p;
    }

    /** URLs to try in order: best video rendition, best H.264 rendition, H.264-rewritten URL, original. */
    static List<String> candidates(String url) {
        if (isFlv(url)) {
            // some CDNs also publish the same item as HLS; MediaPlayer cannot play live FLV
            String alt = url.replaceFirst("\\.flv(?=\\?)", ".m3u8");
            String probe = fetch(alt);
            if (probe != null && probe.contains("#EXTM3U")) {
                AppLog.i(TAG, "FLV 地址存在 HLS 版本，改用 " + alt);
                url = alt;
            } else {
                AppLog.w(TAG, "FLV 地址没有 HLS 版本，系统播放器无法解码");
            }
        }
        List<Variant> parsed = parseMaster(url);
        LinkOrder order = new LinkOrder();

        if (!parsed.isEmpty()) {
            boolean hevc = hasHevcDecoder();
            Collections.sort(parsed, comparator(hevc));
            Variant first = parsed.get(0);
            order.add(first.url);
            Variant bestAvc = null;
            for (Variant v : parsed) {
                if (v.avc && bestAvc == null) {
                    bestAvc = v;
                }
            }
            if (bestAvc != null) {
                order.add(bestAvc.url);
            }
            AppLog.i(TAG, "master: " + parsed.size() + " video renditions, hevc=" + hevc
                    + ", pick " + first.height + "p/" + (first.avc ? "avc" : first.hevc ? "hevc" : "?")
                    + " " + (first.bandwidth / 1000) + "kbps");
        }

        String h264 = url.replace("videocodec=h265", "videocodec=h264")
                .replace("videocodec=hevc", "videocodec=h264");
        if (!h264.equals(url)) {
            order.add(h264);
        }
        order.add(url);
        return order.list;
    }

    private static Comparator<Variant> comparator(final boolean hevcSupported) {
        return new Comparator<Variant>() {
            @Override
            public int compare(Variant a, Variant b) {
                // without a working HEVC decoder, H.264 variants win regardless of resolution
                if (!hevcSupported) {
                    if (a.avc != b.avc) {
                        return a.avc ? -1 : 1;
                    }
                }
                if (a.height != b.height) {
                    return b.height - a.height;
                }
                return Long.compare(b.bandwidth, a.bandwidth);
            }
        };
    }

    private static final class LinkOrder {
        final LinkedHashSet<String> set = new LinkedHashSet<>();
        final List<String> list = new ArrayList<>();

        void add(String url) {
            if (url != null && url.length() > 0 && set.add(url)) {
                list.add(url);
            }
        }
    }

    static boolean hasHevcDecoder() {
        if (hevcSupported != null) {
            return hevcSupported;
        }
        boolean found = false;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) {
                    continue;
                }
                for (String type : info.getSupportedTypes()) {
                    if ("video/hevc".equalsIgnoreCase(type) || "video/h265".equalsIgnoreCase(type)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    break;
                }
            }
        } catch (Throwable t) {
            AppLog.w(TAG, "codec probe failed: " + t);
        }
        hevcSupported = found;
        AppLog.i(TAG, "HEVC decoder present: " + found);
        return found;
    }

    private static List<Variant> parseMaster(String url) {
        String body = fetch(url);
        if (body == null || !body.contains("#EXT-X-STREAM-INF")) {
            return Collections.emptyList();
        }
        List<Variant> out = new ArrayList<>();
        String[] lines = body.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) {
                continue;
            }
            String attrs = line.substring("#EXT-X-STREAM-INF:".length());
            String ref = null;
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j].trim();
                if (next.length() == 0 || next.startsWith("#")) {
                    continue;
                }
                ref = next;
                break;
            }
            if (ref == null) {
                continue;
            }
            Matcher res = RES.matcher(attrs);
            Matcher bw = BW.matcher(attrs);
            int height = res.find() ? Integer.parseInt(res.group(2)) : 0;
            long bandwidth = bw.find() ? Long.parseLong(bw.group(1)) : 0;
            String codecs = attrs.toUpperCase(Locale.ROOT);
            boolean avc = codecs.contains("AVC1") || codecs.contains("AVC3");
            boolean hevc = codecs.contains("HVC1") || codecs.contains("HEV1");
            if (height == 0 && !avc && !hevc) {
                continue; // audio-only rendition
            }
            out.add(new Variant(absolute(url, ref), height, bandwidth, avc, hevc));
        }
        return out;
    }

    private static String absolute(String base, String ref) {
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Throwable t) {
            return ref;
        }
    }

    private static String fetch(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "TVCast/1.0 UPnP/1.1 DLNADOC/1.50");
            if (conn.getResponseCode() != 200) {
                AppLog.w(TAG, "playlist http " + conn.getResponseCode());
                return null;
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(chunk)) > 0 && total < 512 * 1024) {
                buf.write(chunk, 0, n);
                total += n;
            }
            in.close();
            return buf.toString("UTF-8");
        } catch (Throwable t) {
            AppLog.w(TAG, "playlist fetch failed: " + t);
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
