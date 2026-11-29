package com.tvcast.receiver;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import java.util.Locale;
import java.util.UUID;

/** Persisted receiver configuration. */
public final class Prefs {

    private static final String FILE = "tvcast";
    private static final String K_UUID = "uuid";
    private static final String K_NAME = "device_name";
    private static final String K_DLNA = "dlna_enabled";
    private static final String K_ENABLED = "receiver_enabled";
    private static final String K_PORT = "dlna_port";
    private static final String K_BOOT = "boot_start";
    private static final String K_STOP_BG = "stop_on_background";
    private static final String K_HIDE = "overlay_hide_seconds";
    private static final String K_VOLUME = "default_volume";
    private static final String K_OVERLAY = "show_overlay";
    private static final String K_KEEP_ON = "keep_screen_on";
    private static final String K_AUTO_RAISE = "auto_raise";

    public static final int DEFAULT_PORT = 8080;

    private final Context context;
    private final SharedPreferences sp;

    public Prefs(Context context) {
        this.context = context.getApplicationContext();
        sp = this.context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        if (!sp.contains(K_UUID)) {
            sp.edit().putString(K_UUID, UUID.randomUUID().toString()).apply();
        }
    }

    public String uuid() {
        return sp.getString(K_UUID, UUID.randomUUID().toString());
    }

    public String deviceName() {
        String saved = sp.getString(K_NAME, null);
        if (saved != null && saved.trim().length() > 0) {
            return saved.trim();
        }
        String system = systemDeviceName();
        if (system != null) {
            return system;
        }
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (model.length() == 0) {
            model = "Android TV";
        }
        return model + " 投屏";
    }

    /** The TV's own name (Bluetooth / device name), used to pre-fill the first run. */
    private String systemDeviceName() {
        try {
            String name = Settings.Global.getString(context.getContentResolver(), "device_name");
            if (name == null || name.trim().length() == 0) {
                name = Settings.Global.getString(context.getContentResolver(), "bluetooth_name");
            }
            if (name == null || name.trim().length() == 0) {
                name = Settings.Secure.getString(context.getContentResolver(), "bluetooth_name");
            }
            if (name != null && name.trim().length() > 0) {
                return name.trim();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public void setDeviceName(String name) {
        sp.edit().putString(K_NAME, name == null ? "" : name.trim()).apply();
    }

    public boolean dlnaEnabled() {
        return sp.getBoolean(K_DLNA, true);
    }

    public void setDlnaEnabled(boolean enabled) {
        sp.edit().putBoolean(K_DLNA, enabled).apply();
    }

    /** True while the user wants the receiver running (also drives boot auto-start). */
    public boolean receiverEnabled() {
        return sp.getBoolean(K_ENABLED, true);
    }

    public void setReceiverEnabled(boolean enabled) {
        sp.edit().putBoolean(K_ENABLED, enabled).apply();
    }

    public int dlnaPort() {
        int port = sp.getInt(K_PORT, DEFAULT_PORT);
        if (port < 1024 || port > 65535) {
            port = DEFAULT_PORT;
        }
        return port;
    }

    public void setDlnaPort(int port) {
        sp.edit().putInt(K_PORT, port).apply();
    }

    public boolean bootStart() {
        return sp.getBoolean(K_BOOT, true);
    }

    public void setBootStart(boolean enabled) {
        sp.edit().putBoolean(K_BOOT, enabled).apply();
    }

    public boolean stopOnBackground() {
        return sp.getBoolean(K_STOP_BG, true);
    }

    public void setStopOnBackground(boolean enabled) {
        sp.edit().putBoolean(K_STOP_BG, enabled).apply();
    }

    /** 0 means "never hide". */
    public int overlayHideSeconds() {
        int s = sp.getInt(K_HIDE, 5);
        if (s < 0 || s > 30) {
            s = 5;
        }
        return s;
    }

    public void setOverlayHideSeconds(int seconds) {
        sp.edit().putInt(K_HIDE, seconds).apply();
    }

    /** -1 means "leave the TV volume alone". */
    public int defaultVolume() {
        int v = sp.getInt(K_VOLUME, -1);
        return (v < 0 || v > 100) ? -1 : v;
    }

    public void setDefaultVolume(int volume) {
        sp.edit().putInt(K_VOLUME, volume).apply();
    }

    public boolean showOverlay() {
        return sp.getBoolean(K_OVERLAY, true);
    }

    public void setShowOverlay(boolean enabled) {
        sp.edit().putBoolean(K_OVERLAY, enabled).apply();
    }

    public boolean keepScreenOn() {
        return sp.getBoolean(K_KEEP_ON, true);
    }

    public void setKeepScreenOn(boolean enabled) {
        sp.edit().putBoolean(K_KEEP_ON, enabled).apply();
    }

    /** Bring the receiver UI to front when a cast arrives (needs the overlay grant on Android 12+). */
    public boolean autoRaise() {
        return sp.getBoolean(K_AUTO_RAISE, true);
    }

    public void setAutoRaise(boolean enabled) {
        sp.edit().putBoolean(K_AUTO_RAISE, enabled).apply();
    }

    /** Stable per-install identifier used as the DLNA UDN. */
    public String deviceIdUpper() {
        return uuid().replace("-", "").toUpperCase(Locale.US).substring(0, 12);
    }
}
