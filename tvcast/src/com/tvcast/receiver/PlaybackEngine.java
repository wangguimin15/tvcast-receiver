package com.tvcast.receiver;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import com.tvcast.receiver.dlna.Didl;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Single media pipeline used by the DLNA renderer.
 * All MediaPlayer calls are serialised on the main looper.
 */
public final class PlaybackEngine {

    public enum State {
        NO_MEDIA, STOPPED, PLAYING, PAUSED, TRANSITIONING
    }

    public interface Listener {
        void onState(State state);

        void onMediaInfo(String title, boolean isVideo);

        void onPhoto(Bitmap bitmap);

        void onVideoSize(int width, int height);

        void onError(String message);
    }

    private static final String TAG = "Player";
    private static final int PREPARE_TIMEOUT_MS = 15000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private MediaPlayer player;
    private Surface surface;
    private Surface ijkSurface;
    private Listener listener;

    private State state = State.NO_MEDIA;
    private String uri = "";
    private String rawMetadata = "";
    private String title = "";
    private boolean video;
    private boolean image;
    private boolean pendingStart;
    private int pendingSeekMs = -1;
    private long generation;
    private boolean uiActive = true;

    private java.util.List<String> variants = java.util.Collections.emptyList();
    private int variantIndex;
    private boolean videoSizeSeen;
    private ExoVideo exo;
    private volatile int exoPos;
    private volatile int exoDur;
    private final Runnable exoTick = new Runnable() {
        @Override
        public void run() {
            ExoVideo v = exo;
            if (v != null) {
                exoPos = v.position();
                exoDur = v.duration();
                main.postDelayed(this, 500);
            }
        }
    };

    private final Runnable audioOnlyCheck = new Runnable() {
        @Override
        public void run() {
            if (state != State.PLAYING || videoSizeSeen || player == null || image || !video) {
                return;
            }
            if (variantIndex + 1 < variants.size()) {
                AppLog.w(TAG, "有声音没画面，换下一个码流");
                long gen = generation;
                releasePlayer();
                startVariant(gen, variants, variantIndex + 1);
            } else if (variants.size() > 1) {
                AppLog.e(TAG, "有声音没画面，且没有可切换的码流");
                releasePlayer();
                setState(State.STOPPED);
                error("只有声音没有画面：这条流电视解码不了，请在咪咕里换 H.264 或低一档清晰度");
            }
        }
    };

    private final Runnable prepareTimeout = new Runnable() {
        @Override
        public void run() {
            if (state == State.TRANSITIONING) {
                AppLog.w(TAG, "prepare timed out: " + uri);
                releasePlayer();
                setState(State.STOPPED);
                error("连接媒体超时，请检查手机与电视是否在同一局域网");
            }
        }
    };

    public void setListener(Listener l) {
        listener = l;
    }

    /** When the app has no visible screen we refuse to start playback at all. */
    public void setUiActive(boolean active) {
        uiActive = active;
    }

    public State state() {
        return state;
    }

    public String title() {
        return title;
    }

    public boolean isVideo() {
        return video;
    }

    public boolean isImage() {
        return image;
    }

    public String uri() {
        return uri;
    }

    public void setIjkSurface(Surface s) {
        ijkSurface = s;
        ExoVideo v = exo;
        if (v != null) {
            v.setIjkSurface(s);
        }
    }

    public float fps() {
        ExoVideo v = exo;
        if (v != null) {
            return v.fps();
        }
        return 0f;
    }

    public boolean isFlvPlayback() {
        return uri != null && uri.toLowerCase(java.util.Locale.US).contains(".flv");
    }

    public void setSurface(Surface s) {
        surface = s;
        if (exo != null) {
            exo.setSurface(s);
        }
        if (player != null) {
            try {
                player.setSurface(s);
            } catch (Throwable t) {
                AppLog.w(TAG, "setSurface failed: " + t);
            }
        }
    }

    /** DLNA SetAVTransportURI: load but do not start. */
    public void prepare(String newUri, String metadata) {
        load(newUri, metadata, false);
    }

    /** DLNA SetAVTransportURI followed by implicit start. */
    public void play(String newUri, String metadata) {
        load(newUri, metadata, true);
    }

    private void load(final String newUri, final String metadata, final boolean autoStart) {
        main.post(new Runnable() {
            @Override
            public void run() {
                final long gen = ++generation;
                main.removeCallbacks(unsupportedFlvTimeout);
                releasePlayer();
                uri = newUri == null ? "" : newUri.trim();
                rawMetadata = metadata == null ? "" : metadata;
                Didl.Meta meta = Didl.parse(rawMetadata);
                if (!meta.hasMedia()) {
                    Didl.classifyByUri(meta, uri);
                }
                image = meta.image;
                video = meta.video;
                title = meta.title.length() > 0 ? meta.title : Didl.titleFromUri(uri);
                pendingStart = autoStart;
                pendingSeekMs = -1;
                AppLog.i(TAG, "load " + (image ? "image" : video ? "video" : "audio") + " -> " + uri);
                if (!uiActive) {
                    AppLog.i(TAG, "应用在后台，忽略本次播放请求");
                    setState(State.STOPPED);
                    notifyInfo();
                    return;
                }
                setState(State.TRANSITIONING);
                notifyInfo();
                if (image) {
                    loadImage(gen);
                } else {
                    exoLoad(gen);
                }
            }
        });
    }

    private void openMedia(final long gen) {
        if (Hls.isPlaylist(uri)) {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    final java.util.List<String> list = Hls.candidates(uri);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != generation) {
                                return;
                            }
                            startVariant(gen, list, 0);
                        }
                    });
                }
            });
        } else {
            startVariant(gen, java.util.Collections.singletonList(uri), 0);
        }
    }

    private void startVariant(final long gen, final java.util.List<String> list, final int index) {
        variants = list;
        variantIndex = index;
        videoSizeSeen = false;
        main.removeCallbacks(audioOnlyCheck);
        final String target = list.get(index);
        AppLog.i(TAG, "open [" + (index + 1) + "/" + list.size() + "] " + target);

        MediaPlayer p = new MediaPlayer();
        try {
            p.setDataSource(target);
            p.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(video ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (surface != null && surface.isValid()) {
                p.setSurface(surface);
            }
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    if (gen != generation) {
                        return;
                    }
                    main.removeCallbacks(prepareTimeout);
                    if (pendingSeekMs > 0) {
                        try {
                            mp.seekTo(pendingSeekMs);
                        } catch (Throwable ignored) {
                        }
                        pendingSeekMs = -1;
                    }
                    if (pendingStart) {
                        try {
                            mp.start();
                            setState(State.PLAYING);
                            main.postDelayed(audioOnlyCheck, 4000);
                        } catch (Throwable t) {
                            error("播放失败: " + t.getMessage());
                            setState(State.STOPPED);
                        }
                    } else {
                        setState(State.PAUSED);
                    }
                    AppLog.i(TAG, "prepared duration=" + mp.getDuration()
                            + " video=" + mp.getVideoWidth() + "x" + mp.getVideoHeight());
                }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    if (gen == generation) {
                        AppLog.i(TAG, "playback completed");
                        // free the decoder while the session sits idle
                        releasePlayer();
                        setState(State.STOPPED);
                    }
                }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    if (gen != generation) {
                        return true;
                    }
                    AppLog.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra + " on " + target);
                    main.removeCallbacks(prepareTimeout);
                    main.removeCallbacks(audioOnlyCheck);
                    releasePlayer();
                    if (variantIndex + 1 < variants.size()) {
                        AppLog.w(TAG, "这条流解不了，换下一个码流再试");
                        startVariant(gen, variants, variantIndex + 1);
                    } else {
                        setState(State.STOPPED);
                        error(decodeFailureMessage(what, extra));
                    }
                    return true;
                }
            });
            p.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
                    if (gen == generation) {
                        if (width > 0 && height > 0) {
                            videoSizeSeen = true;
                        }
                        AppLog.i(TAG, "video size " + width + "x" + height);
                        if (listener != null) {
                            listener.onVideoSize(width, height);
                        }
                    }
                }
            });
            p.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
                @Override
                public void onSeekComplete(MediaPlayer mp) {
                    if (gen == generation) {
                        AppLog.i(TAG, "seek complete -> " + mp.getCurrentPosition());
                    }
                }
            });
            player = p;
            p.prepareAsync();
            main.postDelayed(prepareTimeout, PREPARE_TIMEOUT_MS);
        } catch (Throwable t) {
            AppLog.e(TAG, "setDataSource failed", t);
            try {
                p.release();
            } catch (Throwable ignored) {
            }
            player = null;
            if (variantIndex + 1 < variants.size()) {
                startVariant(gen, variants, variantIndex + 1);
            } else {
                setState(State.STOPPED);
                error("无法打开媒体地址: " + t.getMessage());
            }
        }
    }

    private String decodeFailureMessage(int what, int extra) {
        if (Hls.isFlv(uri)) {
            return "咪咕的 FLV 直播流电视端解码器不支持，请在咪咕里换清晰度或线路后再投屏";
        }
        if (Hls.isPlaylist(uri)) {
            return "这条 HLS 流解码失败（HEVC 或加密封装），请在咪咕里换清晰度再试";
        }
        return "媒体解码失败 (code " + what + "/" + extra + ")";
    }

    private void exoLoad(final long gen) {
        releaseExo();
        ExoVideo v = new ExoVideo(new ExoVideo.Callback() {
            @Override
            public void onBuffering() {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == generation) {
                            setState(State.TRANSITIONING);
                        }
                    }
                });
            }

            @Override
            public void onReady(final boolean playing) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation) {
                            return;
                        }
                        main.removeCallbacks(prepareTimeout);
                        if (pendingStart || playing) {
                            pendingStart = false;
                            setState(State.PLAYING);
                        } else {
                            setState(State.PAUSED);
                        }
                    }
                });
            }

            @Override
            public void onEnded() {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == generation) {
                            releaseExo();
                            setState(State.STOPPED);
                        }
                    }
                });
            }

            @Override
            public void onError(final String message) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == generation) {
                            handleExoError(message);
                        }
                    }
                });
            }

            @Override
            public void onPlayingChanged(final boolean playing) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation) {
                            return;
                        }
                        if (playing) {
                            pendingStart = false;
                            setState(State.PLAYING);
                        } else if (state == State.PLAYING) {
                            setState(State.PAUSED);
                        }
                    }
                });
            }

            @Override
            public void onSlowFlv(final double fps) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        AppLog.w(TAG, "flv decode slow: " + String.format(java.util.Locale.US, "%.1f", fps) + "fps");
                        android.widget.Toast.makeText(TvCastApp.get(),
                                "当前清晰度解码吃力（约 " + Math.round(fps) + " 帧/秒），建议在手机上切换低一档清晰度",
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                });
            }

            @Override
            public void onVideoSize(final int width, final int height) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == generation) {
                            AppLog.i(TAG, "video size " + width + "x" + height);
                            if (listener != null) {
                                listener.onVideoSize(width, height);
                            }
                        }
                    }
                });
            }
        });
        exo = v;
        AppLog.i(TAG, "exo open " + uri);
        try {
            Surface target = isFlvPlayback() && ijkSurface != null ? ijkSurface : surface;
        v.load(TvCastApp.get(), uri, target, pendingStart);
        } catch (Throwable t) {
            AppLog.e(TAG, "exo load failed", t);
            releaseExo();
            setState(State.STOPPED);
            error("播放引擎初始化失败：" + t);
            return;
        }
        main.postDelayed(prepareTimeout, PREPARE_TIMEOUT_MS);
        main.removeCallbacks(exoTick);
        main.postDelayed(exoTick, 500);
    }

    private final Runnable unsupportedFlvTimeout = new Runnable() {
        @Override
        public void run() {
            if (state == State.TRANSITIONING) {
                AppLog.e(TAG, "4K FLV 等待超时");
                releaseExo();
                setState(State.STOPPED);
                error("这条 4K 直播流电视解不了，请在咪咕里换一档清晰度");
            }
        }
    };

    /** Migu's 4K FLV uses HEVC (codec id 12), which Android FLV extractors reject. */
    private void handleExoError(String message) {
        AppLog.e(TAG, "exoplayer error: " + message);
        if (isHevcFlv(uri, message)) {
            AppLog.w(TAG, "4K FLV（HEVC）不支持，等待控制端切换 HLS");
            releaseExo();
            main.removeCallbacks(prepareTimeout);
            main.removeCallbacks(unsupportedFlvTimeout);
            main.postDelayed(unsupportedFlvTimeout, 30000);
            return;
        }
        releaseExo();
        setState(State.STOPPED);
        error("这条流播放失败：" + message);
    }

    private static boolean isHevcFlv(String url, String message) {
        if (url == null || message == null) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.US);
        String m = message.toLowerCase(java.util.Locale.US);
        return u.contains(".flv") && (m.contains("not supported") || m.contains("format"));
    }

    private void releaseExo() {
        main.removeCallbacks(exoTick);
        exoPos = 0;
        exoDur = 0;
        ExoVideo v = exo;
        exo = null;
        if (v != null) {
            v.release();
        }
    }

    private void loadImage(final long gen) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = null;
                HttpURLConnection conn = null;
                try {
                    URL u = new URL(uri);
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("User-Agent", "TVCast/1.0 UPnP/1.1 DLNADOC/1.50");
                    conn.connect();
                    byte[] raw = readAll(conn.getInputStream(), 48 * 1024 * 1024);
                    if (raw == null || raw.length == 0) {
                        throw new IllegalStateException("empty image body");
                    }
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
                    int sample = 1;
                    int longest = Math.max(bounds.outWidth, bounds.outHeight);
                    while (longest / sample > 2560) {
                        sample *= 2;
                    }
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
                } catch (Throwable t) {
                    AppLog.e(TAG, "image download failed", t);
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
                final Bitmap result = bmp;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation) {
                            return;
                        }
                        if (result == null) {
                            setState(State.STOPPED);
                            error("图片加载失败");
                            return;
                        }
                        setState(State.PLAYING);
                        if (listener != null) {
                            listener.onPhoto(result);
                        }
                    }
                });
            }
        });
    }

    public void start() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!uiActive) {
                    return;
                }
                if (image) {
                    return;
                }
                if (state == State.TRANSITIONING) {
                    pendingStart = true;
                    if (exo != null) {
                        exo.play();
                    }
                    return;
                }
                if (exo != null) {
                    pendingStart = true;
                    exo.play();
                    return;
                }
                if (player == null) {
                    if (uri.length() > 0) {
                        load(uri, rawMetadata, true);
                    }
                    return;
                }
                try {
                    player.start();
                    setState(State.PLAYING);
                } catch (Throwable t) {
                    error("恢复播放失败: " + t.getMessage());
                }
            }
        });
    }

    public void pause() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (exo != null) {
                    exo.pause();
                    pendingStart = false;
                    setState(State.PAUSED);
                } else if (player != null && state == State.PLAYING) {
                    try {
                        player.pause();
                        setState(State.PAUSED);
                    } catch (Throwable t) {
                        AppLog.w(TAG, "pause failed: " + t);
                    }
                } else if (state == State.TRANSITIONING) {
                    pendingStart = false;
                }
            }
        });
    }

    public void stop() {
        main.post(new Runnable() {
            @Override
            public void run() {
                generation++;
                releasePlayer();
                releaseExo();
                main.removeCallbacks(unsupportedFlvTimeout);
                main.removeCallbacks(prepareTimeout);
                main.removeCallbacks(audioOnlyCheck);
                image = false;
                pendingStart = false;
                pendingSeekMs = -1;
                // keep the current URI so a later Play can restart it, like a real renderer
                setState(uri.length() > 0 ? State.STOPPED : State.NO_MEDIA);
                notifyInfo();
                if (listener != null) {
                    listener.onPhoto(null);
                }
            }
        });
    }

    public void seekTo(final int ms) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (exo != null) {
                    exo.seek(ms);
                    return;
                }
                if (player == null) {
                    pendingSeekMs = Math.max(0, ms);
                    return;
                }
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        player.seekTo(Math.max(0, ms), MediaPlayer.SEEK_CLOSEST);
                    } else {
                        player.seekTo(Math.max(0, ms));
                    }
                } catch (Throwable t) {
                    AppLog.w(TAG, "seek failed: " + t);
                }
            }
        });
    }

    public int position() {
        if (exo != null) {
            return exoPos;
        }
        try {
            if (player != null && (state == State.PLAYING || state == State.PAUSED)) {
                return player.getCurrentPosition();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    public int duration() {
        return safeDuration();
    }

    private int safeDuration() {
        if (exo != null) {
            return exoDur;
        }
        // getDuration() outside PREPARED/STARTED/PAUSED makes NuPlayer raise error -38,
        // and a DLNA control point polls GetPositionInfo while we are still preparing.
        if (state != State.PLAYING && state != State.PAUSED) {
            return 0;
        }
        try {
            if (player != null) {
                int d = player.getDuration();
                return d < 0 ? 0 : d;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static byte[] readAll(InputStream in, int limit) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) {
                throw new java.io.IOException("image larger than " + limit + " bytes");
            }
            out.write(buf, 0, n);
        }
        in.close();
        return out.toByteArray();
    }

    private void releasePlayer() {
        MediaPlayer p = player;
        player = null;
        if (p != null) {
            try {
                p.reset();
            } catch (Throwable ignored) {
            }
            try {
                p.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private void setState(State s) {
        if (state == s) {
            return;
        }
        state = s;
        if (listener != null) {
            listener.onState(s);
        }
    }

    private void notifyInfo() {
        if (listener != null) {
            listener.onMediaInfo(title, video);
        }
    }

    private void error(String msg) {
        AppLog.e(TAG, msg);
        if (listener != null) {
            listener.onError(msg);
        }
    }
}
