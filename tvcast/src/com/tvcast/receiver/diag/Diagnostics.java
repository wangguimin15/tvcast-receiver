package com.tvcast.receiver.diag;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;

import com.tvcast.receiver.Net;
import com.tvcast.receiver.Prefs;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

/**
 * Answers the question "what can this particular TV box actually receive?".
 * Everything here is read-only diagnostics; nothing is changed on the device.
 */
public final class Diagnostics {

    /** Packages probed for vendor casting stacks (also listed in AndroidManifest <queries>). */
    static final String[] CAST_PACKAGES = {
            "com.hpplay.happyplay.aw", "com.hpplay.happyplay", "tv.huan.xiaoyoucast",
            "com.sony.dtv.multiscreendemo", "com.huawei.castplus", "com.huawei.hicar",
            "com.xiaomi.mirror", "com.miui.cast", "com.miui.tvcast",
            "com.mediatek.wfd", "com.realtek.wfd", "com.amlogic.wfd", "com.rockchip.wfd",
            "com.google.android.gms.cast"
    };

    private Diagnostics() {
    }

    private static void line(StringBuilder sb, String label, String value) {
        sb.append(label).append("：").append(value).append('\n');
    }

    public static String report(Context ctx) {
        StringBuilder sb = new StringBuilder(4096);
        PackageManager pm = ctx.getPackageManager();

        sb.append("== 设备 ==\n");
        line(sb, "厂商/型号", Build.MANUFACTURER + " / " + Build.MODEL);
        line(sb, "设备代号", Build.DEVICE + " (" + Build.PRODUCT + ")");
        line(sb, "Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        line(sb, "构建标签", Build.TAGS);
        StringBuilder abis = new StringBuilder();
        for (String abi : Build.SUPPORTED_ABIS) {
            abis.append(abi).append(' ');
        }
        line(sb, "ABI", abis.toString().trim());
        line(sb, "本机名称", new Prefs(ctx).deviceName());

        sb.append("\n== 网络 ==\n");
        line(sb, "IPv4", Net.ipString());
        line(sb, "网卡", Net.interfaceName());
        line(sb, "MAC", Net.macAddress());
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            line(sb, "Wi-Fi", wm != null && wm.isWifiEnabled() ? "已开启" : "关闭或使用有线");
        } catch (Throwable ignored) {
        }

        sb.append("\n== 系统投屏能力 ==\n");
        sb.append(feature(pm, PackageManager.FEATURE_WIFI_DIRECT, "Wi-Fi Direct（Miracast 基础）"));
        sb.append(feature(pm, PackageManager.FEATURE_WIFI, "Wi-Fi"));
        sb.append(feature(pm, PackageManager.FEATURE_LEANBACK, "Android TV（Leanback）"));
        sb.append(feature(pm, PackageManager.FEATURE_SCREEN_LANDSCAPE, "横屏"));

        Intent cast = new Intent(Settings.ACTION_CAST_SETTINGS);
        boolean castSettings = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && pm.queryIntentActivities(cast, PackageManager.MATCH_DEFAULT_ONLY).size() > 0;
        line(sb, "系统投屏设置页", castSettings ? "存在" : "未找到");

        sb.append("\n== 已知投屏相关组件 ==\n");
        int found = 0;
        for (String p : CAST_PACKAGES) {
            try {
                ApplicationInfo ai = pm.getApplicationInfo(p, 0);
                sb.append("  ✔ ").append(p);
                if (ai != null) {
                    sb.append("（").append(pm.getApplicationLabel(ai)).append("）");
                }
                sb.append('\n');
                found++;
            } catch (Throwable ignored) {
            }
        }
        if (found == 0) {
            sb.append("  未发现已知厂商投屏组件\n");
        }

        sb.append("\n== 权限与调试 ==\n");
        line(sb, "Root", hasRoot() ? "有 su（可争取系统权限）" : "无 su");
        line(sb, "可调试构建",
                (ctx.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0 ? "是" : "否");

        sb.append("\n== 解码能力 ==\n");
        sb.append(codecSupport("video/avc", "H.264"));
        sb.append(codecSupport("video/hevc", "H.265 / HEVC"));
        sb.append(codecSupport("audio/mp4a-latm", "AAC"));

        sb.append("\n== 端口 ==\n");
        line(sb, "8080（本应用 DLNA）", portState(8080));
        line(sb, "7000（系统/AirPlay 应用）", portState(7000));

        sb.append("\n== 运行状态 ==\n");
        boolean airRunning = false;
        try { airRunning = com.codelphi.airplay.AirPlayService.running; } catch (Throwable ignored) { }
        line(sb, "DLNA 接收", new Prefs(ctx).receiverEnabled() ? "已开启" : "已关闭");
        line(sb, "AirPlay 接收", airRunning ? "已开启" : "已关闭");
        boolean wanted = ctx.getSharedPreferences("tvcast", 0).getBoolean("airplayWanted", true);
        line(sb, "AirPlay 默认", wanted ? "开机自动开启" : "手动开启");

        sb.append("\n== 结论 ==\n");
        boolean p2p = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
        sb.append("· DLNA：本应用内置，手机相册 / 视频 App 的「投屏」按钮可用。\n");
        sb.append("· AirPlay：本应用已内嵌接收（基于 UxPlay + 系统硬解），"
                ).append("无需安装任何额外应用；iPhone / Mac 的「屏幕镜像」可直接投到本机。\n");
        if (p2p) {
            sb.append("· Miracast：硬件支持 Wi-Fi Direct，本应用可通过 P2P + WFD 广播做接收端，"
                    ).append("在主界面开启 Miracast 后，安卓手机的「无线投屏」即可搜索到本机。\n");
        } else {
            sb.append("· Miracast：未检测到 Wi-Fi Direct，本机无法作为 Miracast 接收端。\n");
        }
        sb.append("· 视频解码：").append(codecSupport("video/avc", "H.264").trim())
          .append("；").append(codecSupport("video/hevc", "H.265").trim()).append("\n");
        return sb.toString();
    }

    private static String feature(PackageManager pm, String name, String label) {
        boolean has;
        try {
            has = pm.hasSystemFeature(name);
        } catch (Throwable t) {
            has = false;
        }
        return "  " + label + "：" + (has ? "支持" : "不支持") + "\n";
    }

    private static boolean hasRoot() {
        String[] paths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su"};
        for (String p : paths) {
            try {
                if (new File(p).exists()) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String codecSupport(String mime, String label) {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            int count = 0;
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) {
                    continue;
                }
                for (String type : info.getSupportedTypes()) {
                    if (type.equalsIgnoreCase(mime)) {
                        count++;
                        break;
                    }
                }
            }
            return "  " + label + "：" + (count > 0 ? count + " 个解码器" : "无硬件解码器") + "\n";
        } catch (Throwable t) {
            return "  " + label + "：检测失败\n";
        }
    }

    private static String portState(int port) {
        ServerSocket s = null;
        try {
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(port));
            return "空闲";
        } catch (Throwable t) {
            return "被占用";
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
