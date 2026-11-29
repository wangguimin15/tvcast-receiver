package com.tvcast.receiver;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Personalisation screen: device identity, ports, overlays, background behaviour, boot. */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private EditText etName;
    private EditText etPort;
    private Switch swStopBg;
    private Switch swOverlay;
    private Switch swBoot;
    private Switch swKeepOn;
    private Switch swVolume;
    private Switch swAutoRaise;
    private SeekBar sbVolume;
    private TextView tvVolume;
    private TextView tvOverlay;
    private int hideSeconds;

    private Button[] segments;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);

        etName = findViewById(R.id.etName);
        etPort = findViewById(R.id.etPort);
        swStopBg = findViewById(R.id.swStopBg);
        swOverlay = findViewById(R.id.swOverlay);
        swBoot = findViewById(R.id.swBoot);
        swKeepOn = findViewById(R.id.swKeepOn);
        swVolume = findViewById(R.id.swVolume);
        sbVolume = findViewById(R.id.sbVolume);
        tvVolume = findViewById(R.id.tvVolume);
        swAutoRaise = findViewById(R.id.swAutoRaise);
        tvOverlay = findViewById(R.id.tvOverlay);

        etName.setText(prefs.deviceName());
        etPort.setText(String.valueOf(prefs.dlnaPort()));
        swStopBg.setChecked(prefs.stopOnBackground());
        swOverlay.setChecked(prefs.showOverlay());
        swBoot.setChecked(prefs.bootStart());
        swKeepOn.setChecked(prefs.keepScreenOn());
        swAutoRaise.setChecked(prefs.autoRaise());

        findViewById(R.id.btnOverlay).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverlaySettings();
            }
        });

        int volume = prefs.defaultVolume();
        boolean volumeOn = volume >= 0;
        swVolume.setChecked(volumeOn);
        sbVolume.setEnabled(volumeOn);
        sbVolume.setProgress(volumeOn ? volume : 40);
        updateVolumeLabel();

        swVolume.setOnCheckedChangeListener((buttonView, isChecked) -> {
            sbVolume.setEnabled(isChecked);
            updateVolumeLabel();
        });
        sbVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                updateVolumeLabel();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        segments = new Button[]{
                findViewById(R.id.seg3), findViewById(R.id.seg5),
                findViewById(R.id.seg8), findViewById(R.id.seg0)
        };
        int[] values = {3, 5, 8, 0};
        hideSeconds = prefs.overlayHideSeconds();
        for (int i = 0; i < segments.length; i++) {
            final int value = values[i];
            segments[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    hideSeconds = value;
                    updateSegments();
                }
            });
        }
        updateSegments();

        findViewById(R.id.btnCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btnSave).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });

        findViewById(R.id.btnSave).requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean granted = Settings.canDrawOverlays(this);
        tvOverlay.setText(granted
                ? "已授权 · 后台投屏会自动打开播放界面"
                : "未授权 · 后台投屏不会自动打开，点右侧去授权");
        tvOverlay.setTextColor(granted ? 0xFF4ADE80 : 0xFFF87171);
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            Toast.makeText(this, "请在系统设置中开启「显示在其他应用上层」", Toast.LENGTH_LONG).show();
        }
    }

    private void updateVolumeLabel() {
        if (!swVolume.isChecked()) {
            tvVolume.setText("关闭（保持电视当前音量）");
        } else {
            tvVolume.setText("投屏开始时设为 " + sbVolume.getProgress() + "%");
        }
    }

    private void updateSegments() {
        int[] values = {3, 5, 8, 0};
        for (int i = 0; i < segments.length; i++) {
            segments[i].setSelected(hideSeconds == values[i]);
            segments[i].setTextColor(hideSeconds == values[i] ? 0xFF06121F : 0xFFE2E8F0);
        }
    }

    /** 保存成功的卡片式提示：无图标、与整体风格一致，1.4s 后自动关闭 */
    private void showSavedCard() {
        try {
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setBackgroundResource(R.drawable.bg_card);
            float d = getResources().getDisplayMetrics().density;
            int pad = Math.round(18 * d);
            box.setPadding(pad, pad, pad, pad);

            android.widget.TextView title = new android.widget.TextView(this);
            title.setText("\u8bbe\u7f6e\u5df2\u4fdd\u5b58");
            title.setTextColor(0xFFE6EDF7);
            title.setTextSize(16);
            box.addView(title);

            // 只提示保存成功，不再展示同步细节

            final android.app.Dialog dlg = new android.app.Dialog(this);
            dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            dlg.setContentView(box);
            dlg.setCancelable(false);
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                dlg.getWindow().setLayout(Math.round(300 * d),
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            dlg.show();
            new android.os.Handler(getMainLooper()).postDelayed(() -> {
                try { dlg.dismiss(); } catch (Throwable ignored) { }
                finish();
            }, 1200);
        } catch (Throwable t) {
            finish();
        }
    }

    private void save() {
        String name = etName.getText().toString().trim();
        if (name.length() == 0) {
            Toast.makeText(this, "设备名称不能为空", Toast.LENGTH_SHORT).show();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
        } catch (Exception e) {
            port = -1;
        }
        if (port < 1024 || port > 65535) {
            Toast.makeText(this, "端口需在 1024–65535 之间", Toast.LENGTH_SHORT).show();
            return;
        }

        boolean needsRestart = !name.equals(prefs.deviceName()) || port != prefs.dlnaPort();
        prefs.setDeviceName(name);
        prefs.setDlnaPort(port);
        prefs.setStopOnBackground(swStopBg.isChecked());
        prefs.setShowOverlay(swOverlay.isChecked());
        prefs.setBootStart(swBoot.isChecked());
        prefs.setKeepScreenOn(swKeepOn.isChecked());
        prefs.setOverlayHideSeconds(hideSeconds);
        prefs.setAutoRaise(swAutoRaise.isChecked());
        prefs.setDefaultVolume(swVolume.isChecked() ? sbVolume.getProgress() : -1);

        CastCore core = CastCore.get(this);
        if (needsRestart && core.isRunning()) {
            core.restart();
        }
        ServiceSync.apply(this);
        showSavedCard();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
