package com.tvcast.receiver;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/** Local network identity helpers. */
public final class Net {

    private Net() {
    }

    public static InetAddress localIpv4() {
        InetAddress siteLocal = null;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface nif = ifs.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
                    continue;
                }
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase();
                boolean preferred = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap");
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) {
                        continue;
                    }
                    if (preferred) {
                        return a;
                    }
                    if (siteLocal == null && a.isSiteLocalAddress()) {
                        siteLocal = a;
                    }
                }
            }
        } catch (Throwable t) {
            AppLog.w("Net", "scan interfaces failed: " + t);
        }
        if (siteLocal != null) {
            return siteLocal;
        }
        try {
            return InetAddress.getByName("127.0.0.1");
        } catch (Exception e) {
            return null;
        }
    }

    public static String ipString() {
        InetAddress a = localIpv4();
        return a == null ? "0.0.0.0" : a.getHostAddress();
    }

    public static String interfaceName() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            InetAddress target = localIpv4();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface nif = ifs.nextElement();
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    if (addrs.nextElement().equals(target)) {
                        return nif.getName();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    public static String macAddress() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface nif = ifs.nextElement();
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase();
                if (!name.startsWith("wlan") && !name.startsWith("eth")) {
                    continue;
                }
                byte[] mac = nif.getHardwareAddress();
                if (mac == null || mac.length < 6) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 6; i++) {
                    if (i > 0) {
                        sb.append(':');
                    }
                    sb.append(String.format("%02X", mac[i] & 0xFF));
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return "02:00:00:00:00:01";
    }
}
