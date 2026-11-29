package com.tvcast.receiver.miracast;

import android.content.Context;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;

import com.tvcast.receiver.AppLog;

/** Brings up a Wi-Fi Direct group so Miracast sources can reach the RTSP sink. */
public final class WifiDirectManager {

    public interface Listener {
        void onGroupReady(String groupOwnerAddress);

        default void onPeerConnected(String peerAddress) {
        }

        void onError(String message);
    }

    private final Context context;
    private final Listener listener;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private android.content.BroadcastReceiver receiver;

    public WifiDirectManager(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    @SuppressWarnings("MissingPermission")
    public void start() {
        try {
            manager = (WifiP2pManager) context.getSystemService(Context.WIFI_P2P_SERVICE);
            if (manager == null) {
                fail("Wi-Fi Direct not supported");
                return;
            }
            registerReceiver();
            channel = manager.initialize(context, context.getMainLooper(), new WifiP2pManager.ChannelListener() {
                @Override
                public void onChannelDisconnected() {
                    AppLog.w("Miracast", "p2p channel disconnected");
                }
            });
            manager.createGroup(channel, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    AppLog.i("Miracast", "p2p group created, requesting info");
                    retryInfo(0);
                }

                @Override
                public void onFailure(int reason) {
                    AppLog.w("Miracast", "createGroup failed " + reason);
                    if (reason == WifiP2pManager.BUSY) {
                        AppLog.i("Miracast", "p2p group already exists, reusing it");
                        retryInfo(0);
                    } else {
                        fail("createGroup failed " + reason);
                    }
                }
            });
        } catch (Throwable t) {
            fail("p2p start failed: " + t);
        }
    }

    @SuppressWarnings("MissingPermission")
    private void retryInfo(final int attempt) {
        requestInfo(attempt);
    }

    @SuppressWarnings("MissingPermission")
    private void registerReceiver() {
        if (receiver != null) {
            return;
        }
        receiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context c, android.content.Intent intent) {
                if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(intent.getAction())) {
                    checkPeers();
                }
            }
        };
        context.registerReceiver(receiver, new android.content.IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
    }

    @SuppressWarnings("MissingPermission")
    private void checkPeers() {
        if (manager == null || channel == null) {
            return;
        }
        manager.requestGroupInfo(channel, group -> {
            if (group == null) {
                return;
            }
            java.util.Collection<WifiP2pDevice> clients = group.getClientList();
            if (clients != null && !clients.isEmpty()) {
                String address = clients.iterator().next().deviceAddress;
                AppLog.i("Miracast", "p2p client joined: " + address);
                listener.onPeerConnected(address);
            }
        });
        manager.requestConnectionInfo(channel, info -> {
            if (info != null && info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null) {
                String address = info.groupOwnerAddress.getHostAddress();
                AppLog.i("Miracast", "joined group owned by " + address);
                listener.onPeerConnected(address);
            }
        });
    }

    @SuppressWarnings("MissingPermission")
    private void requestInfo(final int attempt) {
        manager.requestGroupInfo(channel, group -> {
            if (group == null) {
                fail("empty p2p group");
                return;
            }
            AppLog.i("Miracast", "p2p group iface=" + group.getInterface() + " owner=" + group.getOwner().deviceAddress);
        });
        manager.requestConnectionInfo(channel, (WifiP2pInfo info) -> {
            if (info == null) {
                return;
            }
            String address = info.groupOwnerAddress != null ? info.groupOwnerAddress.getHostAddress() : null;
            AppLog.i("Miracast", "p2p info groupFormed=" + info.groupFormed
                    + " isGo=" + info.isGroupOwner + " go=" + address);
            if (info.groupFormed) {
                listener.onGroupReady(address);
            } else if (attempt < 8) {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        () -> requestInfo(attempt + 1), 1000);
            }
        });
    }

    private void fail(String message) {
        AppLog.w("Miracast", message);
        listener.onError(message);
    }

    @SuppressWarnings("MissingPermission")
    public void stop() {
        try {
            if (receiver != null) {
                context.unregisterReceiver(receiver);
                receiver = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (manager != null && channel != null) {
                WfdIeInjector.attach(manager, channel);
            manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                    @Override
                    public void onSuccess() {
                        AppLog.i("Miracast", "p2p group removed");
                    }

                    @Override
                    public void onFailure(int reason) {
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }
}
