package com.tvcast.receiver;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a DLNA/HTTP User-Agent string into "型号（Android 版本）". */
public final class Ua {

    private static final Pattern ANDROID = Pattern.compile(
            "Android\\s+([\\d.]+)[^;]*;\\s*([^;)]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BUILD = Pattern.compile("\\s+Build/.*$", Pattern.CASE_INSENSITIVE);

    private Ua() {
    }

    public static String describe(String ua) {
        if (ua == null || ua.trim().length() == 0) {
            return "未知设备";
        }
        String text = ua.trim();
        Matcher m = ANDROID.matcher(text);
        if (m.find()) {
            String version = m.group(1);
            String model = BUILD.matcher(m.group(2)).replaceAll("").trim();
            if (model.length() > 0) {
                return model + "（Android " + version + "）";
            }
        }
        return text.length() > 64 ? text.substring(0, 64) + "…" : text;
    }
}
