package com.tvcast.receiver;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Full screen capability report; a dialog was unreadable with a TV remote. */
public class DiagActivity extends Activity {

    public static final String EXTRA_REPORT = "report";

    private CastCore core;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_diag);
        core = CastCore.get(this);

        final String report = getIntent().getStringExtra(EXTRA_REPORT);
        TextView text = findViewById(R.id.text);
        text.setText(report == null ? "" : report);

        ScrollView scroll = findViewById(R.id.scroll);
        scroll.requestFocus();

        findViewById(R.id.btnClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        findViewById(R.id.btnCopy).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("TVCast 诊断", report == null ? "" : report));
                    Toast.makeText(DiagActivity.this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        core.activityStarted();
    }

    @Override
    protected void onStop() {
        core.activityStopped();
        super.onStop();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        ScrollView scroll = findViewById(R.id.scroll);
        int step = 120;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (scroll != null) {
                    scroll.smoothScrollBy(0, step);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (scroll != null) {
                    scroll.smoothScrollBy(0, -step);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (scroll != null) {
                    scroll.smoothScrollBy(0, scroll.getHeight());
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_PAGE_UP:
                if (scroll != null) {
                    scroll.smoothScrollBy(0, -scroll.getHeight());
                    return true;
                }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, event);
    }
}
