package com.tvcast.receiver;

import android.content.Context;
import android.content.Intent;

import com.codelphi.airplay.AirPlayService;

/** 把设置里的设备名/端口等变化同步给三个接收端，避免“改完要手动重启才生效”。 */
public final class ServiceSync {

    private static String lastAppliedName;

    private ServiceSync() { }

    /** 写 airplay_name → 通知 AirPlay 重新广播 → 更新 P2P 设备名 */
    public static void apply(Context ctx) {
        if (ctx == null) return;
        String name = new Prefs(ctx).deviceName();
        if (name == null || name.trim().isEmpty()) return;

        try {
            java.io.FileOutputStream out =
                    new java.io.FileOutputStream(new java.io.File(ctx.getFilesDir(), "airplay_name"));
            out.write(name.getBytes("UTF-8"));
            out.close();
        } catch (Throwable t) {
            AppLog.w("AirPlay", "name write failed: " + t);
        }

        try {
            AirPlayService.rename(ctx);
        } catch (Throwable t) {
            AppLog.w("AirPlay", "rename service failed: " + t);
        }

        try {
            android.net.wifi.p2p.WifiP2pManager mgr =
                    (android.net.wifi.p2p.WifiP2pManager) ctx.getSystemService(Context.WIFI_P2P_SERVICE);
            if (mgr != null) {
                android.net.wifi.p2p.WifiP2pManager.Channel ch =
                        mgr.initialize(ctx, ctx.getMainLooper(), null);
                java.lang.reflect.Method m = android.net.wifi.p2p.WifiP2pManager.class.getMethod(
                        "setDeviceName", android.net.wifi.p2p.WifiP2pManager.Channel.class,
                        String.class, android.net.wifi.p2p.WifiP2pManager.ActionListener.class);
                m.invoke(mgr, ch, name, null);
            }
        } catch (Throwable t) {
            AppLog.w("Miracast", "setDeviceName failed: " + t);
        }

        lastAppliedName = name;
    }

    public static String lastApplied() {
        return lastAppliedName;
    }
}
