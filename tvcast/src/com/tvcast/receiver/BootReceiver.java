package com.tvcast.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Re-arms the receiver after a TV reboot, unless the user stopped it explicitly. */
public class BootReceiver extends BroadcastReceiver {

    private static void startFgs(Context context, Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable t) {
            AppLog.e("Boot", "服务启动失败", t);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        Prefs prefs = new Prefs(context);
        if (!prefs.receiverEnabled() || !prefs.bootStart()) {
            AppLog.i("Boot", "开机自启未开启（用户停止过或设置里关闭），跳过");
            return;
        }
        AppLog.i("Boot", "开机自启：拉起 DLNA + AirPlay 接收服务");
        startFgs(context, new Intent(context, CastService.class).setAction(CastService.ACTION_START));

        /* AirPlay 默认开启：开机时一并拉起，否则重启后手机搜不到 */
        try {
            boolean wanted = context.getSharedPreferences("tvcast", 0)
                    .getBoolean("airplayWanted", true);
            if (wanted) {
                java.io.FileOutputStream out = new java.io.FileOutputStream(
                        new java.io.File(context.getFilesDir(), "airplay_name"));
                out.write(prefs.deviceName().getBytes("UTF-8"));
                out.close();
                Intent ap = new Intent(context, com.codelphi.airplay.AirPlayService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(ap);
                } else {
                    context.startService(ap);
                }
                AppLog.i("Boot", "AirPlay 服务已拉起");
            }
        } catch (Throwable t) {
            AppLog.e("Boot", "AirPlay 开机自启失败", t);
        }

        /* 部分 ROM 开机瞬间网络尚未就绪，15 秒后再补一次 */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (!com.codelphi.airplay.AirPlayService.running) {
                    Intent retry = new Intent(context, com.codelphi.airplay.AirPlayService.class);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(retry);
                    } else {
                        context.startService(retry);
                    }
                    AppLog.i("Boot", "AirPlay 延迟补启动");
                }
            } catch (Throwable ignored) { }
        }, 15000);
    }
}
