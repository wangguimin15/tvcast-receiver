package com.tvcast.receiver;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import com.tvcast.receiver.miracast.MiracastServer;
import com.tvcast.receiver.miracast.RtpReceiver;
import com.tvcast.receiver.miracast.WifiDirectManager;
import com.tvcast.receiver.miracast.WfdIeInjector;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.tvcast.receiver.diag.Diagnostics;

import java.util.Locale;

public class MainActivity extends Activity
        implements CastCore.Listener, PlaybackEngine.Listener, AppLog.Listener {

    private static final int REQ_NOTIFICATIONS = 21;
    private static final int HIDE_DELAY_MS = 4000;
    private static final int SEEK_STEP_MS = 10000;

    private final Handler main = new Handler(Looper.getMainLooper());

    private TextView statusView;
    private TextView endpointView;
    private TextView statusPill;
    private TextView chipDevice;
    private TextView chipIp;
    private TextView chipProto;
    private TextView chipAirplay;
    private TextView lastEvent;
    private TextView nowPlaying;
    private TextView timeText;
    private Button btnToggle;
    private FrameLayout playerLayer;
    private SurfaceView surfaceView;
    private SurfaceView surfaceViewIjk;
    private MiracastServer miracast;
    private Button btnMiracast;
    private Button btnAirplay;
    private android.view.View exitChip;
    private android.view.Surface dummySurface;
    private WifiDirectManager p2p;
    private ImageView photoView;
    private LinearLayout controller;
    private SeekBar seekBar;
    private TextView overlayTitle;
    private TextView overlayRes;
    private ImageView stateIcon;
    private ImageView centerState;
    private int videoWidth;
    private int videoHeight;

    private CastCore core;
    private Prefs prefs;
    private boolean playerVisible;

    private final Runnable hideControllerTask = new Runnable() {
        @Override
        public void run() {
            controller.setVisibility(View.GONE);
            overlayTitle.setVisibility(View.GONE);
            overlayRes.setVisibility(View.GONE);
        }
    };

    private final Runnable progressTask = new Runnable() {
        @Override
        public void run() {
            if (!playerVisible) {
                return;
            }
            updateProgress();
            if (core.player().state() == PlaybackEngine.State.PLAYING) {
                main.postDelayed(this, 500);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        core = CastCore.get(this);
        prefs = core.prefs();

        statusView = findViewById(R.id.status);
        endpointView = findViewById(R.id.endpoint);
        statusPill = findViewById(R.id.statusPill);
        chipDevice = findViewById(R.id.chipDevice);
        chipIp = findViewById(R.id.chipIp);
        chipProto = findViewById(R.id.chipProto);
        chipAirplay = findViewById(R.id.chipAirplay);
        lastEvent = findViewById(R.id.lastEvent);
        nowPlaying = findViewById(R.id.nowPlaying);
        timeText = findViewById(R.id.timeText);
        btnToggle = findViewById(R.id.btnToggle);
        btnMiracast = findViewById(R.id.btnMiracast);
        btnMiracast.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (miracast != null) {
                    stopMiracast();
                } else {
                    beginMiracast();
                }
                updateStatusText();
            }
        });
        playerLayer = findViewById(R.id.playerLayer);
        surfaceView = findViewById(R.id.surfaceView);
        surfaceViewIjk = findViewById(R.id.surfaceViewIjk);
        photoView = findViewById(R.id.photoView);
        controller = findViewById(R.id.controller);
        seekBar = findViewById(R.id.seekBar);
        overlayTitle = findViewById(R.id.overlayTitle);
        overlayRes = findViewById(R.id.overlayRes);
        stateIcon = findViewById(R.id.stateIcon);
        centerState = findViewById(R.id.centerState);

        lastEvent.setText("服务已启动，等待手机投屏…");

        surfaceViewIjk.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                core.player().setIjkSurface(holder.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                core.player().setIjkSurface(holder.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                core.player().setIjkSurface(null);
            }
        });

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                core.player().setSurface(holder.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                core.player().setSurface(holder.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                core.player().setSurface(null);
            }
        });


        if (getIntent() != null && getIntent().getBooleanExtra("miracast", false)) {
            playerLayer.setVisibility(View.VISIBLE);
            surfaceViewIjk.setVisibility(View.VISIBLE);
            surfaceViewIjk.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder holder) {
                    startMiracast(holder);
                }

                @Override
                public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder holder) {
                }
            });
        }

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (core.isRunning()) {
                    prefs.setReceiverEnabled(false);
                    stopService(new Intent(MainActivity.this, CastService.class));
                    core.stop();
                } else {
                    prefs.setReceiverEnabled(true);
                    startCastService();
                }
                updateToggle();
                updateStatusText();
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateStatusText();
                    }
                }, 300);
            }
        });

        findViewById(R.id.btnDiag).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDiagnostics();
            }
        });

        findViewById(R.id.btnRename).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });

        findViewById(R.id.btnLog).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, LogActivity.class));
            }
        });

        btnAirplay = findViewById(R.id.btnAirplay);
        btnAirplay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleAirPlay();
            }
        });

        addExitButton();
        parkFocus();
        core.player().setListener(this);
        AppLog.addListener(this);
        requestNotificationPermission();
        prefs.setReceiverEnabled(true);
        startCastService();
        if (!getSharedPreferences("tvcast", 0).getBoolean("defaultsApplied", false)) {
            getSharedPreferences("tvcast", 0).edit().putBoolean("defaultsApplied", true).apply();
            applyDefaultServices();
        }
        ensureAirPlayDefault();
        updateToggle();
        updateStatusText();
    }

    @Override
    protected void onStart() {
        super.onStart();
        core.addListener(this);
        core.activityStarted();
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            if (prefs.receiverEnabled() && !core.isRunning()) {
                AppLog.i("Core", "回到前台，重新拉起 DLNA 接收");
                startCastService();
            }
        } catch (Throwable ignored) { }
        if (btnMiracast != null) {
            btnMiracast.setSelected(miracastEnabled);
        }
        updateStatusText();
        applyKeepScreenOn();
        btnToggle.post(new Runnable() {
            @Override
            public void run() {
                if (!playerVisible && miracast == null) {
                    /* focus unchanged */
                }
            }
        });
    }

    private void applyKeepScreenOn() {
        if (core.prefs().keepScreenOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    protected void onStop() {
        core.removeListener(this);
        core.activityStopped();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        core.player().setListener(null);
        AppLog.removeListener(this);
        main.removeCallbacks(progressTask);
        main.removeCallbacks(hideControllerTask);
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !playerVisible) {
            btnToggle.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!playerVisible && miracast == null) {
                        /* focus unchanged */
                    }
                }
            }, 150);
        }
    }

    private void startCastService() {
        Intent i = new Intent(this, CastService.class).setAction(CastService.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }


    private boolean miracastStreaming;
    private static boolean miracastEnabled;
    private static boolean airplayEnabled;

    private void setServiceButton(android.widget.Button button, String label, boolean on) {
        if (button == null) {
            return;
        }
        String text = "\u25cf " + label;
        android.text.SpannableString span = new android.text.SpannableString(text);
        span.setSpan(new android.text.style.ForegroundColorSpan(on ? 0xFF4ADE80 : 0xFFF87171),
                0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(span);
    }

    private void updateServiceDots() {
        setServiceButton(btnToggle, "DLNA", core.isRunning());
        setServiceButton(btnMiracast, "Miracast", miracastEnabled);
        setServiceButton(btnAirplay, "AirPlay", airplayEnabled);
    }

    /** A stale "enabled" flag without a live server must not keep the indicators green. */
    private void reconcileMiracastState() {
        if (miracastEnabled && miracast == null) {
            miracastEnabled = false;
            if (btnMiracast != null) {
                btnMiracast.setSelected(false);
            }
            AppLog.w("Miracast", "reconcile: enabled flag reset (no server instance)");
        }
    }


    /** 首次启动默认开启全部投屏能力，并统一设备名 */
    private void showSavedDialog(String message) {
        try {
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setBackgroundResource(R.drawable.bg_card);
            int pad = Math.round(32 * getResources().getDisplayMetrics().density);
            box.setPadding(pad, pad, pad, pad);

            android.widget.TextView title = new android.widget.TextView(this);
            title.setText("已保存");
            title.setTextColor(0xFFE6EDF7);
            title.setTextSize(24);
            box.addView(title);

            android.widget.TextView body = new android.widget.TextView(this);
            body.setText(message);
            body.setTextColor(0xFF8FA3BF);
            body.setTextSize(15);
            android.widget.LinearLayout.LayoutParams lp =
                    new android.widget.LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Math.round(10 * getResources().getDisplayMetrics().density);
            box.addView(body, lp);

            android.app.Dialog dlg = new android.app.Dialog(this);
            dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            dlg.setContentView(box);
            dlg.setCancelable(true);
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                dlg.getWindow().setLayout(Math.round(520 * getResources().getDisplayMetrics().density),
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            dlg.show();
            main.postDelayed(() -> { if (dlg.isShowing()) dlg.dismiss(); }, 1600);
        } catch (Throwable t) {
            AppLog.w("UI", "saved dialog failed: " + t);
        }
    }


    /** 改名后重建 Miracast：轮询 P2P 组是否已消失，成功后再设名字并重建，带超时兜底 */
    private void refreshMiracastName(final int attempt) {
        if (!miracastEnabled) {
            return;
        }
        if (attempt == 0) {
            stopMiracast();
        }
        final android.net.wifi.p2p.WifiP2pManager mgr =
                (android.net.wifi.p2p.WifiP2pManager) getSystemService(WIFI_P2P_SERVICE);
        if (mgr == null || p2pChannelRef == null) {
            beginMiracast();
            return;
        }
        try {
            mgr.requestGroupInfo((android.net.wifi.p2p.WifiP2pManager.Channel) p2pChannelRef,
                    group -> {
                        if (group == null) {
                            AppLog.i("Miracast", "p2p group gone, rebuild with new name");
                            applyDeviceNameToServices();
                            beginMiracast();
                        } else if (attempt >= 8) {
                            AppLog.w("Miracast", "rename timeout, force rebuild");
                            beginMiracast();
                        } else {
                            main.postDelayed(() -> refreshMiracastName(attempt + 1), 400);
                        }
                    });
        } catch (Throwable t) {
            AppLog.w("Miracast", "refresh name failed: " + t);
            beginMiracast();
        }
    }

    /** 每次启动都按用户偏好恢复 AirPlay（默认开启），避免"只有 DLNA 起来了" */
    private void ensureAirPlayDefault() {
        boolean wanted = getSharedPreferences("tvcast", 0).getBoolean("airplayWanted", true);
        if (!wanted || airplayEnabled) {
            return;
        }
        airplayEnabled = true;
        com.codelphi.airplay.AirPlayService.resetGate();
        if (btnAirplay != null) {
            btnAirplay.setSelected(true);
        }
        writeAirplayName();
        try {
            com.codelphi.airplay.AirPlayService.start(this);
            AppLog.i("AirPlay", "auto-started on launch (default on)");
        } catch (Throwable t) {
            AppLog.w("AirPlay", "auto start failed: " + t);
        }
    }

    private void addExitButton() {
        try {
            android.view.ViewGroup root = findViewById(android.R.id.content);
            if (root == null) return;
            android.widget.TextView exit = new android.widget.TextView(this);
            exit.setId(R.id.btnExitApp);
            exit.setText("\u5b8c\u5168\u9000\u51fa");
            exit.setTextSize(13);
            exit.setTextColor(getResources().getColorStateList(R.color.btn_miracast_text));
            exit.setBackgroundResource(R.drawable.bg_btn_miracast);
            exit.setPadding(24, 8, 24, 8);
            exit.setFocusable(true);
            exit.setClickable(true);
            android.widget.FrameLayout.LayoutParams lp =
                    new android.widget.FrameLayout.LayoutParams(-2, -2);
            lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.END;
            android.widget.LinearLayout panel = findViewById(R.id.panel);
            int insetR = panel != null ? panel.getPaddingRight() : 0;
            int insetB = panel != null ? panel.getPaddingBottom() : 0;
            lp.bottomMargin = Math.round(22 * getResources().getDisplayMetrics().density);
            lp.rightMargin = insetR;
            ((android.widget.FrameLayout) root).addView(exit, lp);
            exitChip = exit;
            exit.setOnClickListener(v -> confirmExit());
        } catch (Throwable t) {
            AppLog.w("UI", "exit button failed: " + t);
        }
    }

    /** 完全退出：二次确认 → 停止所有接收服务 → 结束进程 */
    private void confirmExit() {
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);

        android.widget.TextView title = new android.widget.TextView(this);
        title.setText("\u5b8c\u5168\u9000\u51fa\uff1f");
        title.setTextColor(0xFFE6EDF7);
        title.setTextSize(18);
        box.addView(title);

        android.widget.TextView body = new android.widget.TextView(this);
        body.setText("\u9000\u51fa\u540e\u5c06\u505c\u6b62 DLNA / AirPlay / Miracast \u63a5\u6536");
        body.setTextColor(0xFF8FA3BF);
        body.setTextSize(13);
        android.widget.LinearLayout.LayoutParams blp =
                new android.widget.LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = Math.round(8 * getResources().getDisplayMetrics().density);
        box.addView(body, blp);

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        android.widget.LinearLayout.LayoutParams rlp =
                new android.widget.LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = Math.round(16 * getResources().getDisplayMetrics().density);
        box.addView(row, rlp);

        android.widget.Button cancel = new android.widget.Button(this, null, 0);
        cancel.setText("\u53d6\u6d88");
        cancel.setTextSize(13);
        cancel.setMinHeight(Math.round(40 * getResources().getDisplayMetrics().density));
        cancel.setMinWidth(0);
        cancel.setPadding(0, 0, 0, 0);
        cancel.setBackgroundResource(R.drawable.bg_dialog_btn);
        cancel.setTextColor(getResources().getColorStateList(R.color.dialog_btn_text));
        cancel.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams clp =
                new android.widget.LinearLayout.LayoutParams(0, Math.round(40 * getResources().getDisplayMetrics().density), 1);
        row.addView(cancel, clp);

        android.widget.Button ok = new android.widget.Button(this, null, 0);
        ok.setText("\u786e\u8ba4");
        ok.setTextSize(13);
        ok.setMinHeight(Math.round(40 * getResources().getDisplayMetrics().density));
        ok.setMinWidth(0);
        ok.setPadding(0, 0, 0, 0);
        ok.setBackgroundResource(R.drawable.bg_dialog_btn);
        ok.setTextColor(getResources().getColorStateList(R.color.dialog_btn_text));
        ok.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams okp =
                new android.widget.LinearLayout.LayoutParams(0, -2, 1);
        okp.leftMargin = Math.round(10 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout.LayoutParams okp2 =
                new android.widget.LinearLayout.LayoutParams(0, Math.round(40 * getResources().getDisplayMetrics().density), 1);
        okp2.leftMargin = Math.round(10 * getResources().getDisplayMetrics().density);
        row.addView(ok, okp2);

        android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dlg.setContentView(box);
        holder[0] = dlg;
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.getWindow().setLayout(Math.round(420 * getResources().getDisplayMetrics().density),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        cancel.setOnClickListener(v -> dlg.dismiss());
        ok.setOnClickListener(v -> {
            dlg.dismiss();
            shutdownEverything();
        });
        dlg.show();
    }

    private void shutdownEverything() {
        try { if (miracast != null) stopMiracast(); } catch (Throwable ignored) { }
        try {
            stopService(new android.content.Intent(this, com.codelphi.airplay.AirPlayService.class));
        } catch (Throwable ignored) { }
        try {
            stopService(new android.content.Intent(this, CastService.class));
        } catch (Throwable ignored) { }
        try { finishAffinity(); } catch (Throwable ignored) { }
        main.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 300);
    }

    private void applyDefaultServices() {
        if (!airplayEnabled) {
            airplayEnabled = true;
            if (btnAirplay != null) btnAirplay.setSelected(true);
            writeAirplayName();
            com.codelphi.airplay.AirPlayService.start(this);
        }
        /* Miracast 默认关闭，由用户手动开启 */
        applyDeviceNameToServices();
    }

    /** 把设置里的设备名同步给三个接收端 */
    private void applyDeviceNameToServices() {
        String name = prefs.deviceName();
        if (name == null || name.trim().isEmpty()) return;
        writeAirplayName();
        try {
            Object mgr = getSystemService(android.content.Context.WIFI_P2P_SERVICE);
            java.lang.reflect.Method m = android.net.wifi.p2p.WifiP2pManager.class.getMethod(
                    "setDeviceName", android.net.wifi.p2p.WifiP2pManager.Channel.class,
                    String.class, android.net.wifi.p2p.WifiP2pManager.ActionListener.class);
            if (mgr != null) {
                if (p2pChannelRef == null) {
                    p2pChannelRef = ((android.net.wifi.p2p.WifiP2pManager) mgr)
                            .initialize(this, getMainLooper(), null);
                }
                m.invoke(mgr, p2pChannelRef, name, null);
            }
        } catch (Throwable t) {
            AppLog.w("Miracast", "setDeviceName failed: " + t);
        }
    }

    private Object p2pChannelRef;

    private android.view.View focusPark;

    /** 启动时不选中任何按钮：焦点先停在容器上，等遥控器有动作再落到第一个按钮 */
    private void parkFocus() {
        try {
            android.view.View root = findViewById(android.R.id.content);
            if (root != null) {
                root.setFocusableInTouchMode(true);
                root.setFocusable(true);
                root.requestFocus();
                focusPark = root;
            }
        } catch (Throwable t) {
            AppLog.w("UI", "parkFocus failed: " + t);
        }
    }


    private void writeAirplayName() {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(
                    new java.io.File(getFilesDir(), "airplay_name"));
            out.write(prefs.deviceName().getBytes("UTF-8"));
            out.close();
        } catch (Throwable t) {
            AppLog.w("AirPlay", "name write failed: " + t);
        }
    }

    private void toggleAirPlay() {
        getSharedPreferences("tvcast", 0).edit().putBoolean("airplayWanted", false).apply();
        if (airplayEnabled) {
            airplayEnabled = false;
            btnAirplay.setSelected(false);
            try {
                stopService(new android.content.Intent(this, com.codelphi.airplay.AirPlayService.class));
            } catch (Throwable t) {
                AppLog.w("AirPlay", "stop service failed: " + t);
            }
        } else {
            getSharedPreferences("tvcast", 0).edit().putBoolean("airplayWanted", true).apply();
            airplayEnabled = true;
            com.codelphi.airplay.AirPlayService.resetGate();
            writeAirplayName();
            com.codelphi.airplay.AirPlayService.start(this);
            btnAirplay.setSelected(true);

        }
        updateStatusText();
    }

    private void updateStatusPill() {
        boolean dlna = core.isRunning();
        boolean mira = miracastEnabled;
        boolean air = airplayEnabled;
        int onCount = (dlna ? 1 : 0) + (mira ? 1 : 0) + (air ? 1 : 0);
        String text;
        int color;
        if (miracastStreaming) {
            text = "\u25cf \u955c\u50cf\u4e2d";
            color = 0xFF4ADE80;
        } else if (onCount == 3) {
            text = "\u25cf \u8fd0\u884c\u4e2d";
            color = 0xFF4ADE80;
        } else if (onCount > 0) {
            StringBuilder off = new StringBuilder();
            if (!dlna) off.append("DLNA ");
            if (!mira) off.append("Miracast ");
            if (!air) off.append("AirPlay ");
            text = "\u25cf " + off.toString().trim().replace(' ', '/') + " \u5df2\u5173";
            color = 0xFFFB923C;
        } else {
            text = "\u25cf \u5df2\u505c\u6b62";
            color = 0xFFF87171;
        }
        if (statusPill != null) {
            statusPill.setText(text);
            statusPill.setTextColor(color);
            if (onCount == 3) {
                statusPill.setBackgroundResource(R.drawable.bg_pill);
            } else if (onCount > 0) {
                statusPill.setBackgroundResource(R.drawable.bg_pill_warn);
            } else {
                statusPill.setBackgroundResource(R.drawable.bg_pill_off);
            }
        }
        updateServiceDots();
    }

    private void updateStatusText() {
        reconcileMiracastState();
        boolean dlna = core.isRunning();
        boolean mira = miracastEnabled;
        boolean air = airplayEnabled;
        if (dlna || mira || air) {
            statusView.setText("\u7b49\u5f85\u8fde\u63a5...");
        } else {
            statusView.setText("\u63a5\u6536\u5df2\u5173\u95ed");
        }
        StringBuilder sb = new StringBuilder();
        if (dlna) sb.append("DLNA \u6295\u5c4f / ");
        if (air) sb.append("AirPlay \u955c\u50cf / ");
        if (mira) sb.append("Miracast \u65e0\u7ebf\u663e\u793a / ");
        if (sb.length() > 0) {
            endpointView.setText(sb.substring(0, sb.length() - 3) + " \u53ef\u7528");
        } else {
            endpointView.setText("\u70b9\u51fb\u300cDLNA\u300d/\u300cMiracast\u300d/\u300cAirPlay\u300d\u5f00\u542f\u63a5\u6536");
        }
        updateStatusPill();
    }

    private void updateToggle() {
        btnToggle.setSelected(core.isRunning());
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }

    // ---- playback overlay ----

    private void showController() {
        if (!playerVisible) {
            return;
        }
        controller.setVisibility(View.VISIBLE);
        seekBar.setVisibility(core.player().isImage() ? View.GONE : View.VISIBLE);
        String title = core.player().title();
        nowPlaying.setText(title == null || title.length() == 0 ? "投屏中" : title);
        updateProgress();
        updatePlaybackIcon(core.player().state());
        showOverlays(title);
        main.removeCallbacks(hideControllerTask);
        int seconds = prefs.overlayHideSeconds();
        if (seconds > 0) {
            AppLog.i("UI", "overlay auto-hide in " + seconds + "s");
            main.postDelayed(hideControllerTask, seconds * 1000L);
        } else {
            AppLog.i("UI", "overlay stays on (常显)");
        }
    }

    /** Mirror the transport state: pause bars while playing, play triangle while paused. */
    private void updatePlaybackIcon(PlaybackEngine.State state) {
        if (state == PlaybackEngine.State.PAUSED) {
            stateIcon.setImageResource(R.drawable.ic_play);
            centerState.setVisibility(View.VISIBLE);
        } else {
            stateIcon.setImageResource(R.drawable.ic_pause);
            centerState.setVisibility(View.GONE);
        }
    }




    private void showCastRequest(final String peerAddress) {
        final android.view.View view = getLayoutInflater().inflate(R.layout.dialog_cast_request, null);
        android.widget.TextView message = view.findViewById(R.id.dlgMessage);
        message.setText("\u8bbe\u5907 " + peerAddress + " \u8bf7\u6c42\u6295\u5c4f\u5230\u672c\u673a\u3002");
        final android.widget.TextView countdown = view.findViewById(R.id.dlgCountdown);
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this,
                android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                .setView(view)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        final int[] left = {10};
        final boolean[] decided = {false};
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dialog.isShowing() || decided[0]) {
                    return;
                }
                left[0]--;
                if (left[0] <= 0) {
                    countdown.setText("\u5df2\u81ea\u52a8\u5141\u8bb8\uff0c\u6b63\u5728\u8fde\u63a5...");
                    decided[0] = true;
                    dialog.dismiss();
                    if (miracast != null) {
                        miracast.accept();
                    }
                    return;
                }
                countdown.setText(left[0] + " \u79d2\u540e\u81ea\u52a8\u5141\u8bb8");
                handler.postDelayed(this, 1000);
            }
        };
        view.findViewById(R.id.dlgAllow).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                handler.removeCallbacks(tick);
                if (decided[0]) {
                    return;
                }
                decided[0] = true;
                dialog.dismiss();
                if (miracast != null) {
                    miracast.accept();
                }
            }
        });
        view.findViewById(R.id.dlgDeny).setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                handler.removeCallbacks(tick);
                if (decided[0]) {
                    return;
                }
                decided[0] = true;
                dialog.dismiss();
                if (miracast != null) {
                    miracast.reject();
                }
            }
        });
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                handler.removeCallbacks(tick);
            }
        });
        dialog.show();
        handler.postDelayed(tick, 1000);
    }

    private boolean miracastBackHandled;

    private void beginMiracast() {
        if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION"}, 1001);
            return;
        }
        showPlayer(false);
        miracastEnabled = true;
        applyDeviceNameToServices();
        btnMiracast.setSelected(true);
        btnMiracast.requestFocus();
        startMiracastWithProvider(new RtpReceiver.SurfaceProvider() {
            @Override
            public android.view.Surface surface() {
                android.view.Surface s = surfaceViewIjk.getHolder().getSurface();
                return (s != null && s.isValid()) ? s : null;
            }
        });
    }

    private void waitAndStartMiracast(final int attempt) {
        android.view.Surface s = surfaceViewIjk.getHolder().getSurface();
        if (s != null && s.isValid()) {
            startMiracastWithSurface(s);
        } else if (attempt < 20) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    waitAndStartMiracast(attempt + 1);
                }
            }, 100);
        } else {
            AppLog.w("Miracast", "surface not ready");
        }
    }

    private void startMiracastWithSurface(final android.view.Surface surface) {
        startMiracastWithProvider(new RtpReceiver.SurfaceProvider() {
            @Override
            public android.view.Surface surface() {
                return (surface != null && surface.isValid()) ? surface : null;
            }
        });
    }

    private void startMiracastWithProvider(RtpReceiver.SurfaceProvider provider) {
        if (miracast != null) {
            return;
        }
        miracast = new MiracastServer(provider, new MiracastServer.StateListener() {
            @Override
            public void onMiracastState(final String state) {
                AppLog.i("Miracast", "ui state " + state);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        lastEvent.setText("Miracast: " + state);
                        if (btnMiracast != null) {
                            btnMiracast.requestFocus();
                        }
                        if ("STREAMING".equals(state)) {
                            surfaceView.setVisibility(View.GONE);
                            surfaceViewIjk.setVisibility(View.VISIBLE);
                            showPlayer(true);
                        } else if ("WAITING".equals(state) || "STOPPED".equals(state)) {
                            showPlayer(false);
                            updateStatusText();
                        }
                    }
                });
            }

            @Override
            public void onConnectionRequest(final String peerAddress) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        showCastRequest(peerAddress);
                    }
                });
            }
        });
        updateStatusText();
        miracast.start();
        try {
            p2p = new WifiDirectManager(this, new WifiDirectManager.Listener() {
                @Override
                public void onGroupReady(String address) {
                    AppLog.i("Miracast", "p2p group ready, go=" + address);
                }

                @Override
                public void onPeerConnected(String peerAddress) {
                    AppLog.i("Miracast", "peer connected " + peerAddress);
                    if (miracast != null) {
                        miracast.onPeerConnected(peerAddress);
                    }
                }

                @Override
                public void onError(String message) {
                    AppLog.w("Miracast", "p2p error: " + message);
                }
            });
            p2p.start();
        } catch (Throwable t) {
            AppLog.w("Miracast", "p2p start failed: " + t);
        }
    }

    private void stopMiracast() {
        if (miracast != null) {
            miracast.stop();
            miracast = null;
        }
        if (p2p != null) {
            p2p.stop();
            p2p = null;
        }
        miracastEnabled = false;
        btnMiracast.setSelected(false);
        updateStatusText();
        btnMiracast.postDelayed(new Runnable() {
            @Override
            public void run() {
                btnMiracast.requestFocus();
            }
        }, 200);
        surfaceViewIjk.setVisibility(View.GONE);
        surfaceView.setVisibility(View.VISIBLE);
    }

    private void startMiracast(final SurfaceHolder holder) {
        if (miracast != null) {
            return;
        }
        miracast = new MiracastServer(new RtpReceiver.SurfaceProvider() {
            @Override
            public android.view.Surface surface() {
                return holder.getSurface();
            }
        }, new MiracastServer.StateListener() {
            @Override
            public void onMiracastState(final String state) {
                AppLog.i("Miracast", "ui state " + state);
            }
        });
        miracast.start();
        try {
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION"}, 1001);
            }
            p2p = new WifiDirectManager(this, new WifiDirectManager.Listener() {
                @Override
                public void onGroupReady(String address) {
                    AppLog.i("Miracast", "p2p group ready, go=" + address);
                }

                @Override
                public void onError(String message) {
                    AppLog.w("Miracast", "p2p error: " + message);
                }
            });
            p2p.start();
        } catch (Throwable t) {
            AppLog.w("Miracast", "p2p start failed: " + t);
        }
    }

    private void updateOverlayRes() {
        if (videoWidth <= 0 || videoHeight <= 0) {
            return;
        }
        String text = videoWidth + " \u00d7 " + videoHeight;
        float f = core.player().fps();
        if (f > 1f) {
            text += " \u00b7 " + Math.round(f) + " fps";
        }
        overlayRes.setText(text);
    }

    private void showOverlays(String title) {
        if (!prefs.showOverlay()) {
            overlayTitle.setVisibility(View.GONE);
            overlayRes.setVisibility(View.GONE);
            return;
        }
        if (title != null && title.length() > 0) {
            overlayTitle.setText(title);
            overlayTitle.setVisibility(View.VISIBLE);
        }
        if (videoWidth > 0 && videoHeight > 0) {
            updateOverlayRes();
            overlayRes.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void onVideoSize(int width, int height) {
        videoWidth = width;
        videoHeight = height;
        applyVideoAspect(width, height);
        if (overlayRes.getVisibility() == View.VISIBLE && prefs.showOverlay()) {
            updateOverlayRes();
        }
    }

    /** 按视频真实宽高做等比缩放，避免竖屏视频被拉满全屏 */
    private void applyVideoAspect(int vw, int vh) {
        if (vw <= 0 || vh <= 0 || surfaceView == null || surfaceViewIjk == null) {
            return;
        }
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int sw = dm.widthPixels;
        int sh = dm.heightPixels;
        if (sw <= 0 || sh <= 0) {
            return;
        }
        double videoAr = (double) vw / vh;
        double screenAr = (double) sw / sh;
        int w;
        int h;
        if (videoAr > screenAr) {
            w = sw;
            h = (int) Math.round(sw / videoAr);
        } else {
            h = sh;
            w = (int) Math.round(sh * videoAr);
        }
        boolean flv = core.player().isFlvPlayback();
        SurfaceView target = flv ? surfaceViewIjk : surfaceView;
        SurfaceView other = flv ? surfaceView : surfaceViewIjk;

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = android.view.Gravity.CENTER;
        target.setLayoutParams(lp);

        FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT);
        other.setLayoutParams(full);
    }

    /** 退出播放时恢复满屏布局，避免下次进入仍是上次的比例 */
    private void resetVideoAspect() {
        if (surfaceView == null || surfaceViewIjk == null) {
            return;
        }
        FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT);
        surfaceView.setLayoutParams(full);
        surfaceViewIjk.setLayoutParams(full);
    }

    private void hideController() {
        main.removeCallbacks(hideControllerTask);
        controller.setVisibility(View.GONE);
        overlayTitle.setVisibility(View.GONE);
        overlayRes.setVisibility(View.GONE);
    }

    /** MENU brings the overlay set back (title + transport bar + resolution) and re-arms the auto-hide timer. */
    private void toggleOverlay() {
        if (!playerVisible) {
            return;
        }
        showController();
        main.removeCallbacks(hideControllerTask);
        int seconds = prefs.overlayHideSeconds();
        if (seconds > 0) {
            main.postDelayed(hideControllerTask, seconds * 1000L);
        }
    }

    private void updateProgress() {
        if (overlayRes.getVisibility() == View.VISIBLE) {
            updateOverlayRes();
        }
        int duration = core.player().duration();
        int position = core.player().position();
        if (duration > 0) {
            seekBar.setMax(duration);
            seekBar.setProgress(Math.max(0, Math.min(position, duration)));
            timeText.setText(fmt(position) + " / " + fmt(duration));
        } else {
            seekBar.setProgress(0);
            timeText.setText("正在连接…");
        }
    }

    private void startProgressUpdates() {
        main.removeCallbacks(progressTask);
        main.post(progressTask);
    }

    private void stopProgressUpdates() {
        main.removeCallbacks(progressTask);
    }

    private static String fmt(int ms) {
        int total = Math.max(0, ms) / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private void togglePlayPause() {
        PlaybackEngine.State state = core.player().state();
        if (state == PlaybackEngine.State.PLAYING) {
            core.player().pause();
        } else if (state == PlaybackEngine.State.PAUSED) {
            core.player().start();
        }
        showController();
    }

    private void seekBy(int deltaMs) {
        int duration = core.player().duration();
        if (duration <= 0) {
            return;
        }
        int target = Math.max(0, Math.min(duration, core.player().position() + deltaMs));
        core.player().seekTo(target);
        seekBar.setProgress(target);
        timeText.setText(fmt(target) + " / " + fmt(duration));
        showController();
    }

    // ---- CastCore.Listener ----

    @Override
    public void onStatus(String head, String detail) {
        updateStatusText();

        boolean running = core.isRunning();
        updateStatusPill();

        chipDevice.setText("设备 · " + prefs.deviceName());
        chipIp.setText("IP · " + Net.ipString());
        int port = core.dlnaPort();
        chipProto.setText(running && port > 0 ? "DLNA · " + port : "DLNA · 未就绪");
        chipAirplay.setVisibility(android.view.View.GONE);

        updateToggle();
    }

    // ---- PlaybackEngine.Listener ----

    private void applySurfaceChoice() {
        if (core.player().isFlvPlayback()) {
            surfaceView.setVisibility(View.GONE);
            surfaceViewIjk.setVisibility(View.VISIBLE);
        } else {
            surfaceViewIjk.setVisibility(View.GONE);
            surfaceView.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void onState(PlaybackEngine.State state) {
        updatePlaybackIcon(state);
        applySurfaceChoice();
        if (core.player().isVideo()) {
            photoView.setVisibility(View.GONE);
            photoView.setImageDrawable(null);
            applySurfaceChoice();
        }

        switch (state) {
            case PLAYING:
                showPlayer(true);
                showController();
                startProgressUpdates();
                break;
            case PAUSED:
                showPlayer(true);
                showController();
                break;
            case TRANSITIONING:
                showPlayer(true);
                showController();
                break;
            default:
                showPlayer(false);
                stopProgressUpdates();
                hideController();
                break;
        }
        updateStatusText();
        core.broadcast();
    }

    @Override
    public void onMediaInfo(String title, boolean isVideo) {
        nowPlaying.setText(title == null ? "" : title);
    }

    @Override
    public void onPhoto(final Bitmap bitmap) {
        if (bitmap == null) {
            photoView.setVisibility(View.GONE);
            photoView.setImageDrawable(null);
            surfaceView.setVisibility(View.VISIBLE);
            return;
        }
        photoView.setImageBitmap(bitmap);
        photoView.setVisibility(View.VISIBLE);
        surfaceView.setVisibility(View.GONE);
        showPlayer(true);
        showController();
    }

    @Override
    public void onError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showPlayer(boolean show) {
        playerVisible = show;
        if (exitChip != null) {
            exitChip.setVisibility(show ? android.view.View.GONE : android.view.View.VISIBLE);
        }
        playerLayer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            hideController();
            resetVideoAspect();
        }
    }

    // ---- AppLog.Listener ----

    @Override
    public void onLog(final String line) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (lastEvent != null) {
                    lastEvent.setText(pretty(line));
                }
            }
        });
    }

    /** Map raw protocol log lines onto short, human sentences. */
    private static String pretty(String line) {
        if (line == null) {
            return "";
        }
        String text = line.replaceFirst("^\\d{2}:\\d{2}:\\d{2}\\s+[IWED]/[A-Za-z]+\\s+", "");
        if (text.contains("ssdp:alive")) {
            return "广播已启动，等待连接";
        }
        if (text.contains("设备搜索")) {
            return text;
        }
        if (text.contains("投屏请求来自")) {
            return "收到投屏请求 · " + text.substring(text.indexOf("投屏请求来自") + 5).trim();
        }
        if (text.contains("M-SEARCH")) {
            return "有设备正在搜索投屏";
        }
        if (text.contains("SetAVTransportURI")) {
            return "收到投屏请求";
        }
        if (text.contains("prepared duration")) {
            return "已开始播放";
        }
        if (text.contains("playback completed")) {
            return "播放结束";
        }
        if (text.contains("seek complete")) {
            return "已跳转";
        }
        if (text.contains("已退到后台")) {
            return "已退到后台，播放已停止";
        }
        if (text.contains("Application") || text.contains("ssdp:byebye")) {
            return "服务已停止";
        }
        return text;
    }

    // ---- dialogs ----

    private void showDiagnostics() {
        Toast.makeText(this, "正在检测设备能力…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String report = Diagnostics.report(MainActivity.this);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        Intent intent = new Intent(MainActivity.this, DiagActivity.class);
                        intent.putExtra(DiagActivity.EXTRA_REPORT, report);
                        startActivity(intent);
                    }
                });
            }
        }, "diag").start();
    }

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 32, 48, 16);

        TextView label = new TextView(this);
        label.setText("电视上显示的名称（手机投屏列表里看到的名称）");
        label.setTextColor(0xFF94A3B8);
        label.setTextSize(13f);
        box.addView(label);

        final EditText name = new EditText(this);
        name.setInputType(InputType.TYPE_CLASS_TEXT);
        name.setText(prefs.deviceName());
        name.setSelectAllOnFocus(true);
        box.addView(name);

        final CheckBox dlna = new CheckBox(this);
        dlna.setText("启用 DLNA 接收（安卓 / 鸿蒙投屏）");
        dlna.setChecked(prefs.dlnaEnabled());
        box.addView(dlna);

        TextView note = new TextView(this);
        note.setText("修改后接收服务会自动重启。退出界面不会停止接收；要彻底退出请按「停止接收」。");
        note.setTextColor(0xFF64748B);
        note.setTextSize(12f);
        note.setPadding(0, 8, 0, 0);
        box.addView(note);

        new AlertDialog.Builder(this)
                .setTitle(R.string.btn_settings)
                .setView(box)
                .setPositiveButton("保存", (dialog, which) -> {
                    prefs.setDeviceName(name.getText().toString());
                    prefs.setDlnaEnabled(dlna.isChecked());
                    writeAirplayName();
                    applyDeviceNameToServices();
                    /* AirPlay：重启服务让新名字生效 */
                    if (airplayEnabled) {
                        stopService(new android.content.Intent(MainActivity.this,
                                com.codelphi.airplay.AirPlayService.class));
                        main.postDelayed(() -> {
                            writeAirplayName();
                            com.codelphi.airplay.AirPlayService.start(MainActivity.this);
                        }, 400);
                    }
                    /* Miracast：等 removeGroup 真正完成后再 setDeviceName + createGroup */
                    if (miracastEnabled) {
                        refreshMiracastName(0);
                    }
                    core.restart();
                    updateStatusText();
                    updateToggle();
                    showSavedDialog("\u8bbe\u5907\u540d\u5df2\u5e94\u7528\u5230 DLNA / AirPlay / Miracast");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int pk = event.getKeyCode();
        boolean nav = pk == KeyEvent.KEYCODE_DPAD_UP || pk == KeyEvent.KEYCODE_DPAD_DOWN
                || pk == KeyEvent.KEYCODE_DPAD_LEFT || pk == KeyEvent.KEYCODE_DPAD_RIGHT
                || pk == KeyEvent.KEYCODE_DPAD_CENTER || pk == KeyEvent.KEYCODE_ENTER;
        if (nav && focusPark != null && focusPark.isFocused()
                && event.getAction() == KeyEvent.ACTION_DOWN) {
            focusPark.clearFocus();
            if (btnToggle != null) {
                btnToggle.requestFocus();
            }
            focusPark = null;
            return true;   /* 第一次按键只把焦点落到按钮上，不触发点击 */
        }
        if (playerVisible && event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    togglePlayPause();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    togglePlayPause();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    seekBy(-SEEK_STEP_MS);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    seekBy(SEEK_STEP_MS);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    showController();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    toggleOverlay();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_STOP:
                    core.player().stop();
                    return true;
                default:
                    break;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && !playerVisible && getCurrentFocus() == null) {
            int key = event.getKeyCode();
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                    || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                    || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
                // a TV remote expects the first press to land somewhere useful
                /* focus unchanged */
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && playerVisible) {
            if (controller.getVisibility() == View.VISIBLE) {
                hideController();
            } else {
                core.player().stop();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
