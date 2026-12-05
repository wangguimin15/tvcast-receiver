package com.tvcast.receiver;

import android.content.Context;
import android.net.Uri;
import android.view.Surface;

import androidx.media3.common.MediaItem;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import androidx.media3.common.Format;
import android.os.SystemClock;
import android.media.MediaFormat;
import androidx.media3.exoplayer.video.VideoFrameMetadataListener;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Thin wrapper around ExoPlayer for the DLNA renderer's video path. */
final class ExoVideo {

    interface Callback {
        void onBuffering();

        void onReady(boolean playing);

        void onEnded();

        void onError(String message);

        void onVideoSize(int width, int height);

        void onSlowFlv(double fps);

        void onPlayingChanged(boolean playing);
    }

    private final Callback cb;
    private ExoPlayer player;
    private IjkMediaPlayer ijk;
    /** ijkplayer: MEDIA_INFO_VIDEO_ROTATION_CHANGED(10001) 上报的旋转角 */
    private int ijkRotation;
    private volatile int flvDurationMs;
    private volatile float streamFps;
    private volatile float measuredFps;
    private int frameCount;
    private long frameWindowStart;

    ExoVideo(Callback cb) {
        this.cb = cb;
    }

    boolean isReady() {
        return player != null;
    }

    void load(Context context, String uri, Surface surface, boolean playWhenReady) {
        release();
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(context)
                .setMediaCodecSelector(new KickFreeSelector())
                .forceEnableMediaCodecAsynchronousQueueing()
                .setEnableDecoderFallback(true);
        boolean isFlv = uri != null && uri.toLowerCase(Locale.US).contains(".flv");
        if (isFlv) {
            loadIjk(context, uri, surface, playWhenReady);
            return;
        }
        LoadControl loadControl = isFlv
                ? new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(5000, 15000, 1500, 3000)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build()
                : new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(2000, 30000, 1000, 2000)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build();
        ExoPlayer p = new ExoPlayer.Builder(context, renderers)
                .setLoadControl(loadControl)
                .build();
        player = p;
        if (surface != null && surface.isValid()) {
            p.setVideoSurface(surface);
        }
        p.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                AppLog.i("ExoVideo", "state=" + state + " playWhenReady=" + (player != null && player.getPlayWhenReady()));
                if (state == Player.STATE_BUFFERING) {
                    cb.onBuffering();
                } else if (state == Player.STATE_READY) {
                    cb.onReady(player != null && player.getPlayWhenReady());
                } else if (state == Player.STATE_ENDED) {
                    cb.onEnded();
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                if (size.width <= 0 || size.height <= 0) {
                    return;
                }
                /* 竖屏视频通常是横向编码 + rotation=90/270，直接用 width/height
                   会被当成横屏内容，结果是比例错误。这里换算成显示尺寸。 */
                int w = size.width;
                int h = size.height;
                int rot = size.unappliedRotationDegrees;
                if (rot == 90 || rot == 270) {
                    int t = w;
                    w = h;
                    h = t;
                }
                float par = size.pixelWidthHeightRatio;
                if (par > 0f && Math.abs(par - 1f) > 0.01f) {
                    h = Math.round(h / par);
                }
                cb.onVideoSize(w, h);
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                AppLog.i("ExoVideo", "isPlaying=" + isPlaying);
                cb.onPlayingChanged(isPlaying);
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Throwable cause = error.getCause();
                String detail = cause == null ? error.getMessage()
                        : (cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
                cb.onError(error.getErrorCodeName() + ": " + detail);
            }
        });
        p.setVideoFrameMetadataListener(new VideoFrameMetadataListener() {
            @Override
            public void onVideoFrameAboutToBeRendered(long presentationTimeUs, long releaseTimeNs,
                                                      Format format, MediaFormat mediaFormat) {
                onFrameRendered();
            }
        });
        p.setMediaSource(mediaSource(context, uri, isFlv));
        p.setPlayWhenReady(playWhenReady);
        p.prepare();
    }

    /** FLV goes through our HEVC-capable extractor; everything else uses the defaults. */
    private static MediaSource mediaSource(Context context, String uri, boolean isFlv) {
        MediaItem item = MediaItem.fromUri(uri);
        String lower = uri == null ? "" : uri.toLowerCase(Locale.US);
        AppLog.i("ExoVideo", "source flv=" + lower.contains(".flv") + " uri=" + uri);
        if (!isFlv) {
            return new DefaultMediaSourceFactory(context).createMediaSource(item);
        }
        ExtractorsFactory extractors = new ExtractorsFactory() {
            @Override
            public Extractor[] createExtractors() {
                return new Extractor[]{new FlvHevcExtractor()};
            }

            @Override
            public Extractor[] createExtractors(android.net.Uri uri, Map<String, List<String>> headers) {
                List<Extractor> list = new ArrayList<>();
                list.add(new FlvHevcExtractor());
                Collections.addAll(list, new DefaultExtractorsFactory().createExtractors(uri, headers));
                return list.toArray(new Extractor[0]);
            }
        };
        DataSource.Factory dataSource = new DefaultDataSource.Factory(context);
        return new ProgressiveMediaSource.Factory(dataSource, extractors).createMediaSource(item);
    }

    /** Skips the ".kick" HEVC component, which cannot map native buffers on this TV. */
    static final class KickFreeSelector implements MediaCodecSelector {
        @Override
        public List<MediaCodecInfo> getDecoderInfos(String mimeType, boolean requiresSecureDecoder,
                                                    boolean requiresTunnelingDecoder)
                throws MediaCodecUtil.DecoderQueryException {
            List<MediaCodecInfo> infos = MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if (!mimeType.startsWith("video/")) {
                return infos;
            }
            List<MediaCodecInfo> filtered = new ArrayList<>();
            for (MediaCodecInfo info : infos) {
                String name = info.name == null ? "" : info.name.toLowerCase(Locale.US);
                if (name.contains(".kick")) {
                    continue;
                }
                filtered.add(info);
            }
            return filtered.isEmpty() ? infos : filtered;
        }
    }

    private void loadIjk(final Context context, final String url, Surface surface, boolean playWhenReady) {
        try {
            IjkMediaPlayer.loadLibrariesOnce(null);
        } catch (Throwable t) {
            AppLog.w("ExoVideo", "ijk libs: " + t);
        }
        flvDurationMs = 0;
        streamFps = 0;
        new Thread(new Runnable() {
            @Override
            public void run() {
                FlvMeta.Info info = FlvMeta.fetch(url);
                if (info != null) {
                    flvDurationMs = info.durationMs;
                    streamFps = info.fps;
                    AppLog.i("ExoVideo", "flv meta durationMs=" + info.durationMs + " fps=" + info.fps);
                }
            }
        }, "flv-meta").start();
        IjkMediaPlayer p = new IjkMediaPlayer();
        ijk = p;
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 1L);
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1L);
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1L);
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1L);
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", 2000000L);
        p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize", 5242880L);
        if (surface != null && surface.isValid()) {
            p.setSurface(surface);
        }
        p.setOnPreparedListener(new IMediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(IMediaPlayer mp) {
                AppLog.i("ExoVideo", "ijk prepared " + mp.getVideoWidth() + "x" + mp.getVideoHeight());
                cb.onVideoSize(mp.getVideoWidth(), mp.getVideoHeight());
                cb.onReady(true);
                cb.onPlayingChanged(true);
                mp.start();
            }
        });
        p.setOnCompletionListener(new IMediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(IMediaPlayer mp) {
                cb.onEnded();
            }
        });
        p.setOnErrorListener(new IMediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(IMediaPlayer mp, int what, int extra) {
                cb.onError("ijk error " + what + "/" + extra);
                return true;
            }
        });
        p.setOnVideoSizeChangedListener(new IMediaPlayer.OnVideoSizeChangedListener() {
            @Override
            public void onVideoSizeChanged(IMediaPlayer mp, int width, int height, int sarNum, int sarDen) {
                int w = width;
                int h = height;
                if (ijkRotation == 90 || ijkRotation == 270) {
                    int t = w;
                    w = h;
                    h = t;
                }
                if (sarNum > 0 && sarDen > 0 && sarNum != sarDen) {
                    h = (int) Math.round(h * (double) sarDen / sarNum);
                }
                cb.onVideoSize(w, h);
            }
        });
        p.setOnInfoListener(new IMediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(IMediaPlayer mp, int what, int extra) {
                if (what == IMediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    cb.onBuffering();
                } else if (what == 10001) {         /* MEDIA_INFO_VIDEO_ROTATION_CHANGED */
                    ijkRotation = extra;
                    AppLog.i("ExoVideo", "ijk rotation=" + extra);
                }
                return true;
            }
        });
        try {
            p.setDataSource(url);
            p.prepareAsync();
            AppLog.i("ExoVideo", "ijk load " + url);
        } catch (Throwable t) {
            cb.onError("ijk load: " + t);
        }
    }

    void play() {
        if (ijk != null) {
            ijk.start();
            return;
        }
        if (player != null) {
            player.setPlayWhenReady(true);
        }
    }

    void pause() {
        if (ijk != null) {
            ijk.pause();
            return;
        }
        if (player != null) {
            player.setPlayWhenReady(false);
        }
    }

    float fps() {
        return ijk != null ? streamFps : measuredFps;
    }

    private void onFrameRendered() {
        frameCount++;
        long now = android.os.SystemClock.elapsedRealtime();
        if (frameWindowStart == 0) {
            frameWindowStart = now;
        } else if (now - frameWindowStart >= 1000) {
            measuredFps = frameCount * 1000f / (now - frameWindowStart);
            frameCount = 0;
            frameWindowStart = now;
        }
    }

    void setIjkSurface(Surface surface) {
        if (ijk != null && surface != null && surface.isValid()) {
            ijk.setSurface(surface);
        }
    }

    void setSurface(Surface surface) {
        if (ijk != null) {
            ijk.setSurface(surface);
            return;
        }
        if (player != null) {
            player.setVideoSurface(surface);
        }
    }

    void seek(int ms) {
        if (ijk != null) {
            ijk.seekTo(ms);
            return;
        }
        if (player != null) {
            player.seekTo(Math.max(0, ms));
        }
    }

    int position() {
        try {
            if (ijk != null) {
                return (int) Math.max(0, ijk.getCurrentPosition());
            }
            return player == null ? 0 : (int) Math.max(0, player.getCurrentPosition());
        } catch (Throwable t) {
            return 0;
        }
    }

    int duration() {
        try {
            if (ijk != null) {
                if (flvDurationMs > 0) {
                    return flvDurationMs;
                }
                long d = ijk.getDuration();
                return d < 0 ? 0 : (int) d;
            }
            if (player == null) {
                return 0;
            }
            long d = player.getDuration();
            return d < 0 ? 0 : (int) d;
        } catch (Throwable t) {
            return 0;
        }
    }

    void release() {
        IjkMediaPlayer ip = ijk;
        ijk = null;
        if (ip != null) {
            try {
                ip.setSurface(null);
            } catch (Throwable ignored) {
            }
            try {
                ip.stop();
            } catch (Throwable ignored) {
            }
            try {
                ip.release();
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        ExoPlayer p = player;
        player = null;
        if (p != null) {
            try {
                p.stop();
            } catch (Throwable ignored) {
            }
            try {
                p.release();
            } catch (Throwable ignored) {
            }
        }
    }
}
