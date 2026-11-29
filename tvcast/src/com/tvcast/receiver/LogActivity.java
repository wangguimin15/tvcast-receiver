package com.tvcast.receiver;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

/** Full-screen runtime log, kept off the main screen so it does not look like a debug console. */
public class LogActivity extends Activity implements AppLog.Listener {

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView text;
    private ScrollView scroll;

    private final Runnable flush = new Runnable() {
        @Override
        public void run() {
            if (text != null) {
                text.setText(AppLog.dump());
                if (scroll != null) {
                    scroll.fullScroll(View.FOCUS_DOWN);
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_log);
        text = findViewById(R.id.text);
        scroll = findViewById(R.id.scroll);
        scroll.requestFocus();
        text.setText(AppLog.dump());

        findViewById(R.id.btnClose).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btnClear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AppLog.clear();
                text.setText("");
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        AppLog.addListener(this);
    }

    @Override
    protected void onStop() {
        AppLog.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(flush);
        super.onDestroy();
    }

    @Override
    public void onLog(String line) {
        main.removeCallbacks(flush);
        main.postDelayed(flush, 200);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int step = 140;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                scroll.smoothScrollBy(0, step);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                scroll.smoothScrollBy(0, -step);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                scroll.smoothScrollBy(0, scroll.getHeight());
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
                scroll.smoothScrollBy(0, -scroll.getHeight());
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }
}
