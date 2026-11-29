package com.tvcast.receiver.miracast;

import android.net.wifi.p2p.WifiP2pManager;

import com.tvcast.receiver.AppLog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Non-root Wi-Fi Display advertisement: builds the hidden WifiP2pWfdInfo and calls the hidden
 * WifiP2pManager#setWfdInfo so the P2P device carries the WFD IE (primary sink, session available).
 */
public final class WfdIeInjector {

    public static final String TAG = "WfdIe";

    private WfdIeInjector() {
    }

    public static boolean attach(WifiP2pManager manager, WifiP2pManager.Channel channel) {
        if (manager == null || channel == null) {
            return false;
        }
        try {
            Class<?> wfdClass = Class.forName("android.net.wifi.p2p.WifiP2pWfdInfo");
            Constructor<?> ctor = wfdClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object info = ctor.newInstance();

            invoke(wfdClass, info, "setDeviceType", new Class<?>[]{int.class}, new Object[]{1});
            invoke(wfdClass, info, "setSessionAvailable", new Class<?>[]{boolean.class}, new Object[]{true});
            invoke(wfdClass, info, "setControlPort", new Class<?>[]{int.class}, new Object[]{7236});
            invoke(wfdClass, info, "setMaxThroughput", new Class<?>[]{int.class}, new Object[]{50});
            invoke(wfdClass, info, "setContentProtectionSupported", new Class<?>[]{boolean.class}, new Object[]{false});
            AppLog.i(TAG, "WFD info deviceType=1 session=1 controlPort=7236");

            final Method setWfdInfo = WifiP2pManager.class.getMethod("setWfdInfo",
                    WifiP2pManager.Channel.class, wfdClass, WifiP2pManager.ActionListener.class);
            setWfdInfo.setAccessible(true);
            setWfdInfo.invoke(manager, channel, info, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    AppLog.i(TAG, "setWfdInfo OK - WFD IE advertised");
                }

                @Override
                public void onFailure(int reason) {
                    AppLog.w(TAG, "setWfdInfo failed reason=" + reason);
                }
            });
            try {
                Method support = WifiP2pManager.class.getMethod("setWfdSupport", boolean.class);
                support.setAccessible(true);
                support.invoke(manager, true);
                AppLog.i(TAG, "setWfdSupport(true) OK");
            } catch (Throwable t) {
                AppLog.w(TAG, "setWfdSupport failed: " + t);
            }
            return true;
        } catch (Throwable t) {
            AppLog.w(TAG, "attach failed: " + t + " cause=" + (t.getCause() == null ? "-" : t.getCause()));
            return false;
        }
    }

    private static void invoke(Class<?> cls, Object target, String name, Class<?>[] types, Object[] args) {
        try {
            Method m = cls.getMethod(name, types);
            m.setAccessible(true);
            m.invoke(target, args);
        } catch (Throwable t) {
            AppLog.w(TAG, name + " failed: " + t);
        }
    }
}
