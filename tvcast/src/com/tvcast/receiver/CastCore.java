package com.tvcast.receiver;

import android.content.Context;
import android.net.wifi.WifiManager;

import com.tvcast.receiver.dlna.DlnaServer;
import com.tvcast.receiver.dlna.SsdpServer;

import java.util.concurrent.CopyOnWriteArrayList;

/** Owns the DLNA servers and the shared playback pipeline. */
public final class CastCore {

    public interface Listener {
        void onStatus(String head, String detail);
    }

    private static CastCore instance;

    public static synchronized CastCore get(Context context) {
        if (instance == null) {
            instance = new CastCore(context.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private final Prefs prefs;
    private final PlaybackEngine player = new PlaybackEngine();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private SsdpServer ssdp;
    private DlnaServer dlna;
    private WifiManager.MulticastLock multicastLock;
    private boolean running;
    private int startedActivities;
    private Boolean airplayInstalled;

    private CastCore(Context context) {
        app = context;
        prefs = new Prefs(context);
    }

    public PlaybackEngine player() {
        return player;
    }

    public Prefs prefs() {
        return prefs;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        AppLog.i("Core", "启动接收服务 · " + prefs.deviceName() + " · " + Net.ipString());

        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("tvcast-ssdp");
                multicastLock.setReferenceCounted(true);
                multicastLock.acquire();
            }
        } catch (Throwable t) {
            AppLog.w("Core", "multicast lock 获取失败: " + t);
        }

        if (prefs.dlnaEnabled()) {
            try {
                dlna = new DlnaServer(app, prefs, player);
                dlna.start();
                ssdp = new SsdpServer(prefs.uuid(), prefs.deviceName(), dlna.port(), Net.ipString());
                ssdp.start();
            } catch (Throwable t) {
                AppLog.e("Core", "DLNA 服务启动失败", t);
            }
        } else {
            AppLog.i("Core", "DLNA 已在设置中关闭");
        }

        broadcast();
    }

    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        if (ssdp != null) {
            ssdp.stop();
            ssdp = null;
        }
        if (dlna != null) {
            dlna.stop();
            dlna = null;
        }
        player.stop();
        if (multicastLock != null) {
            try {
                if (multicastLock.isHeld()) {
                    multicastLock.release();
                }
            } catch (Throwable ignored) {
            }
            multicastLock = null;
        }
        AppLog.i("Core", "接收服务已停止");
        broadcast();
    }

    public synchronized void restart() {
        stop();
        start();
    }

    public String statusHead() {
        if (!running) {
            return "接收服务已停止";
        }
        PlaybackEngine.State s = player.state();
        switch (s) {
            case PLAYING:
                return "正在投屏：" + (player.title().length() > 0 ? player.title() : "媒体");
            case PAUSED:
                return "已暂停：" + (player.title().length() > 0 ? player.title() : "媒体");
            case TRANSITIONING:
                return "正在连接手机…";
            default:
                return "等待连接…";
        }
    }

    public String statusDetail() {
        if (!running) {
            return "点「开始接收」重新广播本机";
        }
        PlaybackEngine.State s = player.state();
        if (s == PlaybackEngine.State.PLAYING || s == PlaybackEngine.State.PAUSED) {
            return "遥控器：← → 快进/快退 · OK 暂停/继续 · 返回 停止";
        }
        return "在手机上打开相册或视频 App，点「投屏」并选择本机";
    }

    public int dlnaPort() {
        return dlna == null ? 0 : dlna.port();
    }


    private String pendingUri;
    private String pendingMeta;
    private boolean pendingPlay;

    /** True when the OS lets us start the UI from the background (needs "display over other apps"). */
    public boolean canDrawOverlays() {
        try {
            return android.provider.Settings.canDrawOverlays(app);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Try to bring the receiver UI forward when a cast arrives (Android 10+ needs the overlay grant). */
    public void raiseUi() {
        try {
            android.content.Intent i = new android.content.Intent(app, MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            app.startActivity(i);
            AppLog.i("Core", "raiseUi overlay=" + canDrawOverlays());
        } catch (Throwable t) {
            AppLog.e("Core", "raiseUi 失败: " + t);
        }
    }

    /** DLNA SetAVTransportURI entry point; may wait until the UI is actually visible. */
    public synchronized void requestCast(String uri, String meta) {
        if (startedActivities > 0) {
            player.prepare(uri, meta);
            return;
        }
        if (prefs.autoRaise() && canDrawOverlays()) {
            pendingUri = uri;
            pendingMeta = meta;
            pendingPlay = false;
            AppLog.i("Core", "应用在后台 · 拉起界面后开始投屏");
            raiseUi();
        } else {
            AppLog.i("Core", "应用在后台 · 忽略本次投屏（未开启自动打开或缺少悬浮窗权限）");
        }
    }

    public synchronized void requestPlay() {
        if (pendingUri != null) {
            pendingPlay = true;
            return;
        }
        player.start();
    }

    /** Called from every Activity.onStart; playback is only allowed while some UI is visible. */
    public synchronized void activityStarted() {
        startedActivities++;
        player.setUiActive(true);
        if (pendingUri != null) {
            String uri = pendingUri;
            String meta = pendingMeta;
            boolean play = pendingPlay;
            pendingUri = null;
            pendingMeta = null;
            pendingPlay = false;
            AppLog.i("Core", "界面已就绪 · 开始投屏");
            if (play) {
                player.play(uri, meta);
            } else {
                player.prepare(uri, meta);
            }
        }
    }

    /** Called from every Activity.onStop; when the last screen leaves, playback stops if enabled. */
    public synchronized void activityStopped() {
        startedActivities = Math.max(0, startedActivities - 1);
        if (startedActivities == 0) {
            player.setUiActive(false);
            if (prefs.stopOnBackground()) {
                player.stop();
                AppLog.i("Core", "界面已退到后台，停止播放");
            } else {
                AppLog.i("Core", "界面已退到后台，按设置继续播放");
            }
        }
    }

    public void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onStatus(statusHead(), statusDetail());
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void broadcast() {
        String head = statusHead();
        String detail = statusDetail();
        for (Listener l : listeners) {
            try {
                l.onStatus(head, detail);
            } catch (Throwable ignored) {
            }
        }
    }
}
