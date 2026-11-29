package com.tvcast.receiver;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Reads the FLV onMetaData script tag to recover duration / frame rate for live-style FLV. */
final class FlvMeta {

    static final class Info {
        int durationMs;
        float fps;
    }

    static Info fetch(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "TVCast/1.0 UPnP/1.1 DLNADOC/1.50");
            InputStream in = new BufferedInputStream(conn.getInputStream(), 16 * 1024);
            byte[] head = new byte[13];
            if (!readFully(in, head, 13)) {
                return null;
            }
            if (head[0] != 'F' || head[1] != 'L' || head[2] != 'V') {
                return null;
            }
            byte[] hdr = new byte[11];
            byte[] body = new byte[256 * 1024];
            int tags = 0;
            while (tags++ < 3) {
                if (!readFully(in, hdr, 11)) {
                    return null;
                }
                int type = hdr[0] & 0xFF;
                int size = ((hdr[1] & 0xFF) << 16) | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
                if (size <= 0 || size > body.length) {
                    return null;
                }
                if (!readFully(in, body, size)) {
                    return null;
                }
                byte[] skip = new byte[4];
                readFully(in, skip, 4);
                if (type == 18) {
                    return parseScript(body, size);
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static Info parseScript(byte[] b, int size) {
        try {
            int p = 0;
            // AMF0: string "onMetaData"
            if ((b[p] & 0xFF) != 0x02) {
                return null;
            }
            int len = ((b[p + 1] & 0xFF) << 8) | (b[p + 2] & 0xFF);
            String name = new String(b, p + 3, len, "UTF-8");
            p += 3 + len;
            if (!"onMetaData".equals(name)) {
                return null;
            }
            int type = b[p++] & 0xFF;
            if (type != 0x08 && type != 0x03) {
                return null;
            }
            if (type == 0x08) {
                p += 4;
            }
            Info info = new Info();
            while (p + 3 < size) {
                int keyType = b[p++] & 0xFF;
                if (keyType != 0x02) {
                    break;
                }
                int klen = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
                p += 2;
                String key = new String(b, p, klen, "UTF-8");
                p += klen;
                int vt = b[p++] & 0xFF;
                if (vt == 0x00 && p + 8 <= size) {
                    long bits = 0;
                    for (int i = 0; i < 8; i++) {
                        bits = (bits << 8) | (b[p + i] & 0xFF);
                    }
                    p += 8;
                    double v = Double.longBitsToDouble(bits);
                    if ("duration".equals(key) && v > 0) {
                        info.durationMs = (int) Math.round(v * 1000);
                    } else if ("framerate".equals(key) && v > 0) {
                        info.fps = (float) v;
                    }
                } else if (vt == 0x02) {
                    int slen = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
                    p += 2 + slen;
                } else if (vt == 0x01) {
                    p += 1;
                } else {
                    break;
                }
            }
            return info;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean readFully(InputStream in, byte[] buf, int len) throws java.io.IOException {
        int done = 0;
        while (done < len) {
            int n = in.read(buf, done, len - done);
            if (n < 0) {
                return false;
            }
            done += n;
        }
        return true;
    }
}
