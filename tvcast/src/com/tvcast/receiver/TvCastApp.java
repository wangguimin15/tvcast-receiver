package com.tvcast.receiver;

import android.app.Application;
import android.util.Log;

/** Application entry point: mirrors the in-app log into logcat for adb debugging. */
public class TvCastApp extends Application {

    private static TvCastApp instance;

    public static TvCastApp get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        BootJobService.schedule(this);
        AppLog.addListener(new AppLog.Listener() {
            @Override
            public void onLog(String line) {
                Log.i("TVCast", line);
            }
        });
        AppLog.i("App", "TVCast 启动 · " + android.os.Build.MODEL);
    }
}
