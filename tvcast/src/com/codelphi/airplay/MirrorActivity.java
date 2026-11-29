package com.codelphi.airplay;

import com.tvcast.receiver.R;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MirrorActivity extends Activity {

    /** 镜像页是否在前台：首帧兜底据此判断要不要拉起界面 */
    public static volatile boolean visible;

    private SurfaceView surfaceView;
    private TextView status;
    private final Handler uiHandler = new Handler();
    private final NativeBridge.SessionEndListener sessionEndListener = this::endMirroringSession;
    private long lastBack;

    /* 有帧时隐藏等待层；无帧时按服务状态显示"初始化/等待连接/失败"，只有 conn_destroy 才回到等待界面 */
    private final Runnable uiTick = new Runnable() {
        @Override public void run() {
            if (NativeBridge.videoIdleMs() < 3000) {
                status.setVisibility(View.GONE);
            } else {
                status.setVisibility(View.VISIBLE);
                int state = NativeBridge.getServiceState();
                if (state == NativeBridge.STATE_FAILED) {
                    status.setText(R.string.airplay_start_failed);
                } else if (state == NativeBridge.STATE_READY) {
                    status.setText(R.string.airplay_waiting);
                }
                /* STATE_STARTING：保持"初始化…" */
            }
            uiHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.airplay_mirror);

        surfaceView = findViewById(R.id.surface);
        status = findViewById(R.id.status);

        NativeBridge.setSessionEndListener(sessionEndListener);
        /* 解码器报出真实分辨率后按比例重排 SurfaceView：保持宽高比居中，多余部分留黑边，绝不拉伸 */
        VideoSink.setVideoSizeListener((w, h) -> runOnUiThread(() -> applyLetterbox(w, h)));

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                NativeBridge.setSurface(holder.getSurface());
                NativeBridge.nativeConnectSurface(holder.getSurface());
                VideoSink sink = NativeBridge.getVideoSink();
                if (sink.isRunning()) {
                    sink.switchSurface(holder.getSurface());
                } else {
                    sink.start(NativeBridge.isVideoH265(), holder.getSurface());
                }
                AudioSink sink2 = NativeBridge.getAudioSink();
                if (!sink2.isRunning()) sink2.start();          /* 音频解码驱动（此前漏启动） */
            }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
                int vw = VideoSink.getLastWidth();
                int vh = VideoSink.getLastHeight();
                if (vw > 0 && vh > 0) {
                    applyLetterbox(vw, vh);
                }
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                NativeBridge.nativeDisconnectSurface();
                NativeBridge.setSurface(null);
                VideoSink sink = NativeBridge.getVideoSink();
                sink.stop();
                sink.clearSurface();
                NativeBridge.getAudioSink().stop();
            }
        });

        uiHandler.postDelayed(uiTick, 1200);
        AirPlayService.start(this);

        applyLetterbox(16, 9);
    }

    @Override
    public void onBackPressed() {
        userExited = true;
        /* 先结束原生会话（手机侧会断开），再关闭镜像页；
           下一次重连由会话回调重新拉起页面并重建解码器 */
        AirPlayService.suppressAutoOpen(3000);   /* 冷却期内 native 直接拒绝新连接 */
        try {
            NativeBridge.nativeStopSession();
        } catch (Throwable ignored) { }
        finish();
    }


    private boolean prewarmed;

    /** 预热模式：窗口缩到 1x1 且不可交互，只为了让 Surface 提前创建 */
    private void enterPrewarm() {
        prewarmed = true;
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.width = 1;
            lp.height = 1;
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            lp.flags |= android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) { }
    }

    private void exitPrewarm() {
        if (!prewarmed) {
            return;
        }
        prewarmed = false;
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = android.view.Gravity.CENTER;
            lp.flags &= ~(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null || !intent.getBooleanExtra("prewarm", false)) {
            exitPrewarm();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        int vw = VideoSink.getLastWidth();
        int vh = VideoSink.getLastHeight();
        if (vw > 0 && vh > 0) {
            applyLetterbox(vw, vh);
        }
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        visible = false;
        try {
            NativeBridge.getVideoSink().endSession();   /* 清参数集，保证下次重连从头初始化 */
        } catch (Throwable ignored) { }
        uiHandler.removeCallbacksAndMessages(null);
        NativeBridge.clearSessionEndListener(sessionEndListener);   /* 静态槽位持 Activity 引用，销毁时清掉防泄漏 */
        VideoSink.setVideoSizeListener(null);   /* Activity 可重建，避免持着旧实例泄漏 */
        super.onDestroy();
    }

    /** letterbox 等比缩放：视频比例与屏幕一致时恢复满屏；不一致时居中 + 黑边（更宽→上下黑边，更窄→左右黑边） */
    private void applyLetterbox(int vw, int vh) {
        if (vw <= 0 || vh <= 0 || surfaceView == null) return;
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int sw = dm.widthPixels, sh = dm.heightPixels;
        if (sw <= 0 || sh <= 0) return;
        double videoAr = (double) vw / vh;
        double screenAr = (double) sw / sh;
        int w, h;
        if (videoAr > screenAr) {
            w = sw;
            h = (int) Math.round(sw / videoAr);
        } else {
            h = sh;
            w = (int) Math.round(sh * videoAr);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        surfaceView.setLayoutParams(lp);
        android.util.Log.i("MirrorActivity", "letterbox: 视频 " + vw + "x" + vh + " → 显示 " + w + "x" + h + " (屏 " + sw + "x" + sh + ")");
    }

    /** 真正断开时才清参数集并显示等待层 */
    private boolean userExited;

    private void endMirroringSession() {
        NativeBridge.getVideoSink().endSession();
        runOnUiThread(this::finish);
    }

}
