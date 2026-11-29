package com.codelphi.airplay;

import com.tvcast.receiver.R;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** AirPlay 接收前台服务：启动 C 运行时，用 NsdManager 注册 _raop/_airplay 服务 */
public class AirPlayService extends Service implements NativeBridge.Listener {

    /** 返回键主动断开后的冷却时间：避免界面立刻又被"会话开始"拉回去 */
    private static volatile long suppressAutoOpenUntil;
    private static volatile boolean sessionActive;
    private static volatile boolean pendingOpen;
    /** 只有用户主动返回造成的断开，才拒绝发送端的自动重连探测 */
    private static volatile boolean userTeardown;
    public static final String ACTION_STOP = "com.codelphi.airplay.STOP";
    public static final String ACTION_RENAME = "com.codelphi.airplay.RENAME";

    private static final String CHANNEL = "airplay";
    private static final int NOTIF_ID = 2;
    /** NsdManager 注册无响应的兜底超时：部分电视 ROM 的 NsdManager 回调永不到达 */
    private static final long REGISTER_TIMEOUT_MS = 15000;
    public static volatile boolean running;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener raopListener, airplayListener;
    /** NsdManager 注册结果：0=等待回调 1=成功 -1=失败 */
    private volatile int raopState, airplayState;
    private volatile String serviceName;
    private static boolean nativeStarted;
    private static String lastDeviceId, lastPk;
    private static int lastPort = -1;
    private static String lastName;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable registerTimeout;

    /** 返回键退出投屏时调用：结束当前会话并停止服务，让发送端断开 */
    public static void stopSession(Context context) {
        Intent i = new Intent(context, AirPlayService.class);
        i.setAction(ACTION_STOP);
        try {
            context.startService(i);
        } catch (Throwable t) {
            android.util.Log.w("AirPlay", "stopSession failed", t);
        }
    }

    private void openMirrorUi() {
        try {
            Intent ui = new Intent(this, MirrorActivity.class);
            ui.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(ui);
        } catch (Exception e) {
            android.util.Log.e("AirPlay", "open mirror ui failed", e);
        }
    }

    /** 开启 AirPlay / 启动应用时调用：清掉上一次返回留下的抑制状态 */
    public static void resetGate() {
        suppressAutoOpenUntil = 0;
        userTeardown = false;
    }

    private static Context staticCtx;
    private static volatile boolean uiOpened;

    /** 原生首帧到达：如果界面还没起来，说明 session 回调没触发，这里兜底打开 */
    public static void onVideoData() {
        if (staticCtx == null) return;
        if (System.currentTimeMillis() < suppressAutoOpenUntil) return;  /* 冷却期不拉起页面 */
        if (MirrorActivity.visible) return;      /* 界面已在前台，不重复拉起 */
        uiOpened = true;
        uiOpened = true;
        try {
            Intent ui = new Intent(staticCtx, MirrorActivity.class);
            ui.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            staticCtx.startActivity(ui);
            android.util.Log.i("AirPlay", "首帧到达，打开镜像页");
        } catch (Throwable t) {
            android.util.Log.w("AirPlay", "open on first frame failed", t);
        }
    }

    public static void resetUiFlag() {
        uiOpened = false;
    }

    public static void suppressAutoOpen(long millis) {
        if (millis <= 0) {
            /* 不拒绝任何重连：手机自动探测和手动重连都应被正常接待 */
            suppressAutoOpenUntil = 0;
            userTeardown = false;
            try {
                NativeBridge.nativeSetRejectWindow(0);
            } catch (Throwable ignored) { }
            return;
        }
        userTeardown = true;
        try {
            NativeBridge.nativeSetRejectWindow((int) Math.ceil(millis / 1000.0));
        } catch (Throwable t) {
            android.util.Log.w("AirPlay", "set reject window failed", t);
        }
        suppressAutoOpenUntil = System.currentTimeMillis() + millis;
    }

    /** 设备名变化：撤销旧广播、用新名字重新注册，服务不重启 */
    public static void rename(Context context) {
        Intent i = new Intent(context, AirPlayService.class);
        i.setAction(ACTION_RENAME);
        try {
            context.startService(i);
        } catch (Throwable t) {
            android.util.Log.w("AirPlay", "rename dispatch failed", t);
        }
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, AirPlayService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_RENAME.equals(intent.getAction())) {
            String nm = readSmallFile("airplay_name");
            if (nm != null && lastPort > 0) {
                unregister(raopListener);
                unregister(airplayListener);
                lastName = nm;
                register("_raop._tcp.", nm, lastPort, false, lastDeviceId, lastPk);
                register("_airplay._tcp.", nm, lastPort, true, lastDeviceId, lastPk);
                running = true;
        staticCtx = this;
                android.util.Log.i("AirPlay", "renamed and re-registered: " + nm);
            }
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            /* nativeStop() 在会话结束时会让原生线程 abort（SIGABRT 杀死整个进程），
               所以这里只恢复状态，不做原生拆除。真正断开需要 native 侧提供会话级 teardown。 */
            android.util.Log.w("AirPlay", "ACTION_STOP ignored: native teardown would abort the process");
            return START_STICKY;
        }
        /* 开机自启后用户再打开界面时会重复进入：服务已在运行且就绪时不重置状态 */
        boolean fresh = !running;
        running = true;
        startForeground(NOTIF_ID, notif("AirPlay 接收端运行中"));
        NativeBridge.setListener(this);
        /* 后台服务在会话接入时自动唤起画面（Android 10+ 后台启动 Activity 需 appops 授予悬浮窗权限） */
        NativeBridge.setSessionListener(() -> {
            android.util.Log.i("AirPlay", "镜像会话开始");
            NativeBridge.diagSessionStart();
            sessionActive = true;
            long left = suppressAutoOpenUntil - System.currentTimeMillis();
            boolean reject = left > 0 && userTeardown;
            if (reject) {
                /* native 已在连接阶段拒绝它，这里只需忽略这次回调 */
                sessionActive = false;
                return;
            }
            /* 非主动断开（手机自己停止、网络抖动、冷却已过）的重连必须正常接受 */
            userTeardown = false;
            /* 会话建立即打开镜像页：native 只有在 surface 连上后才推送视频帧，
               所以不能等首帧——那会形成死锁。探测连接已被 1.2s 拒绝窗口挡住。 */
            openMirrorUi();
        });

        String name = intent != null ? intent.getStringExtra("name") : null;
        String mac = intent != null ? intent.getStringExtra("mac") : null;
        /* 名称优先级：文件覆盖（filesDir/airplay_name）> intent extra > 默认 */
        if (name == null) name = readSmallFile("airplay_name");
        if (name == null) name = "AirPlay-Receiver";
        mac = mac != null ? mac : loadOrMakeMac();
        serviceName = name;

        NativeBridge.nativeSetInfo(name, mac, VideoSink.isH265Supported());
        NativeBridge.nativeSetFilesDir(getFilesDir().getAbsolutePath());
        /* 个别 ROM getExternalFilesDir 返回 null，回退到内部目录避免 NPE */
        File dumpDir = getExternalFilesDir(null);
        AudioSink.dumpDir = (dumpDir != null ? dumpDir : getFilesDir()).getAbsolutePath();
        if (fresh || NativeBridge.getServiceState() == NativeBridge.STATE_FAILED) {
            raopState = 0;
            airplayState = 0;
            NativeBridge.setServiceState(NativeBridge.STATE_STARTING);
        }
        if (nativeStarted) {
            if (lastPort > 0) {
                /* 名称可能已在设置里改过：以文件内容为准重新注册 */
                String current = readSmallFile("airplay_name");
                if (current == null) current = lastName;
                unregister(raopListener);
                unregister(airplayListener);
                register("_raop._tcp.", current, lastPort, false, lastDeviceId, lastPk);
                register("_airplay._tcp.", current, lastPort, true, lastDeviceId, lastPk);
                android.util.Log.i("AirPlay", "re-registered with name=" + current);
            }
            armRegisterTimeout();
            return START_STICKY;
        }
        if (NativeBridge.nativeStart() != 0) {
            running = false;
            android.util.Log.e("AirPlay", "原生 AirPlay 服务启动失败");
            NativeBridge.setServiceState(NativeBridge.STATE_FAILED);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        nativeStarted = true;
        armRegisterTimeout();
        return START_STICKY;
    }

    /** 注册迟迟无回调时兜底置失败，让等待界面给出可操作提示而不是永远"初始化" */
    private void armRegisterTimeout() {
        if (registerTimeout != null) mainHandler.removeCallbacks(registerTimeout);
        registerTimeout = () -> {
            if (raopState == 0 || airplayState == 0) {
                android.util.Log.e("AirPlay", "mDNS 注册超时：NsdManager 无响应（网络或 ROM 异常）");
                NativeBridge.setServiceState(NativeBridge.STATE_FAILED);
                nm().notify(NOTIF_ID, notif("服务注册超时，请检查网络"));
            }
        };
        mainHandler.postDelayed(registerTimeout, REGISTER_TIMEOUT_MS);
    }

    /** 汇总两路 NsdManager 注册结果：双成功→就绪；任一失败且另一路已有结论→失败 */
    private void onNsdResult(String type, int state) {
        if ("_raop._tcp.".equals(type)) raopState = state; else airplayState = state;
        if (raopState == 0 || airplayState == 0) return;   /* 还有一路没结论 */
        if (registerTimeout != null) mainHandler.removeCallbacks(registerTimeout);
        if (raopState == 1 && airplayState == 1) {
            NativeBridge.setServiceState(NativeBridge.STATE_READY);
            String n = serviceName;
            nm().notify(NOTIF_ID, notif("AirPlay 接收就绪" + (n != null ? "（" + n + "）" : "")));
        } else {
            NativeBridge.setServiceState(NativeBridge.STATE_FAILED);
            nm().notify(NOTIF_ID, notif("服务注册失败，请检查网络"));
        }
    }

    private NotificationManager nm() { return (NotificationManager) getSystemService(NOTIFICATION_SERVICE); }

    private Notification notif(String text) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm().createNotificationChannel(new NotificationChannel(CHANNEL, "AirPlay", NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .build();
    }

    private String loadOrMakeMac() {
        File f = new File(getFilesDir(), "airplay_mac");
        try {
            if (f.exists()) {
                byte[] b = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) { in.read(b); }
                return new String(b).trim();
            }
            StringBuilder sb = new StringBuilder();
            java.security.SecureRandom r = new java.security.SecureRandom();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02X", r.nextInt(256))).append(i < 5 ? ":" : "");
            FileOutputStream out = new FileOutputStream(f);
            out.write(sb.toString().getBytes());
            out.close();
            return sb.toString();
        } catch (Exception e) {
            return "AA:BB:CC:DD:EE:FF";
        }
    }

    private String readSmallFile(String name) {
        File f = new File(getFilesDir(), name);
        try {
            if (!f.exists()) return null;
            byte[] b = new byte[(int) Math.min(f.length(), 256)];
            try (FileInputStream in = new FileInputStream(f)) { int n = in.read(b); if (n <= 0) return null; }
            String s = new String(b).trim();
            return s.isEmpty() ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    /** AirPlay 实例 UUID：每安装随机生成并持久化，避免同网络多台接收端 pi 冲突 */
    private String loadOrMakePi() {
        File f = new File(getFilesDir(), "airplay_pi");
        try {
            if (f.exists()) {
                byte[] b = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) { in.read(b); }
                String s = new String(b).trim();
                if (!s.isEmpty()) return s;
            }
            String pi = java.util.UUID.randomUUID().toString();
            FileOutputStream out = new FileOutputStream(f);
            out.write(pi.getBytes());
            out.close();
            return pi;
        } catch (Exception e) {
            return java.util.UUID.randomUUID().toString();
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        mainHandler.removeCallbacksAndMessages(null);
        // nativeStop() aborts on some devices (uxplay teardown); the runtime is reused on next start
        NativeBridge.setListener(null);
        NativeBridge.setSessionListener(null);
        unregister(raopListener);
        unregister(airplayListener);
        super.onDestroy();
    }

    private void unregister(NsdManager.RegistrationListener l) {
        if (nsdManager != null && l != null) nsdManager.unregisterService(l);
    }

    // ---- NsdManager 回调 → 汇总注册结果 ----

    @Override
    public void onRegister(String name, int port, String deviceId, String pk, boolean airplay) {
        lastDeviceId = deviceId;
        lastPk = pk;
        lastPort = port;
        lastName = name;
        register(airplay ? "_airplay._tcp." : "_raop._tcp.", name, port, airplay, deviceId, pk);
    }

    private void register(String type, String name, int port, boolean airplay, String deviceId, String pk) {
        nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(name);
        info.setServiceType(type);
        info.setPort(port);
        /* TXT 属性按 UxPlay dnssd.c + 可被发现于 macOS 选择器的实例（乐播）对齐：
           pk/deviceid/vn/protovers/acl/rsf/gcgl 是选择器过滤的关键字段 */
        if (deviceId != null) info.setAttribute("deviceid", deviceId);
        if (pk != null) info.setAttribute("pk", pk);
        info.setAttribute("srcvers", "220.68");
        info.setAttribute("vv", "2");
        if (airplay) {
            /* 仅在设备支持 HEVC 解码时增加 bit 42（H.265） */
            info.setAttribute("features", VideoSink.isH265Supported() ? "0x527FFFF7,0x41E" : "0x527FFFF7,0x1E");
            info.setAttribute("model", "AppleTV3,2");
            info.setAttribute("flags", "0x4");
            info.setAttribute("pw", "false");
            info.setAttribute("pi", loadOrMakePi());
            info.setAttribute("vn", "65537");
            info.setAttribute("protovers", "1.1");
            info.setAttribute("acl", "0");
            info.setAttribute("rsf", "0");
            info.setAttribute("gcgl", "0");
        } else {
            info.setAttribute("ch", "2");
            info.setAttribute("cn", "0,1,2,3");
            info.setAttribute("da", "true");
            info.setAttribute("et", "0,3,5");
            info.setAttribute("ft", "0x5A7FFEE6,0x0");
            info.setAttribute("am", "AppleTV3,2");
            info.setAttribute("md", "0,1,2");
            info.setAttribute("rhd", "5.6.0.0");
            info.setAttribute("sf", "0x4");
            info.setAttribute("sr", "44100");
            info.setAttribute("ss", "16");
            info.setAttribute("sv", "false");
            info.setAttribute("tp", "UDP");
            info.setAttribute("txtvers", "1");
            info.setAttribute("vs", "220.68");
            info.setAttribute("vn", "65537");
            info.setAttribute("pw", "false");
        }
        NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) {
                android.util.Log.i("AirPlay", "已注册: " + i.getServiceName() + " " + type);
                onNsdResult(type, 1);
            }
            @Override public void onRegistrationFailed(NsdServiceInfo i, int e) {
                android.util.Log.e("AirPlay", "注册失败: " + type + " err=" + e);
                onNsdResult(type, -1);
            }
            @Override public void onServiceUnregistered(NsdServiceInfo i) { }
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int e) { }
        };
        if (airplay) { airplayListener = listener; } else { raopListener = listener; }
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception e) {
            /* 个别 ROM 对异常 TXT/端口直接抛异常，而不是走 onRegistrationFailed */
            android.util.Log.e("AirPlay", "NsdManager 注册异常: " + type, e);
            onNsdResult(type, -1);
        }
    }

}
