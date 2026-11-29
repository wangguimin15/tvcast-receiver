package com.tvcast.receiver.miracast;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import com.tvcast.receiver.AppLog;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/** Low-latency H.264 decoder for Miracast: asynchronous MediaCodec, never drops inputs when busy. */
public final class H264Decoder {

    private final Surface surface;

    private MediaCodec codec;
    private HandlerThread thread;
    private Handler handler;
    private final ArrayDeque<Integer> freeInputs = new ArrayDeque<>();
    private final ArrayDeque<Object[]> pendingUnits = new ArrayDeque<>();
    private volatile boolean started;

    private int fpsCounter;
    private long fpsWindowStart;

    public H264Decoder(Surface surface) {
        this.surface = surface;
    }

    public boolean isStarted() {
        return started;
    }

    public void initialize(byte[] sps, byte[] pps, int width, int height) {
        try {
            byte[] rawSps = stripStartCode(sps);
            byte[] rawPps = stripStartCode(pps);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                    Math.max(16, width), Math.max(16, height));
            format.setByteBuffer("csd-0", ByteBuffer.wrap(buildAvcC(rawSps, rawPps)));
            format.setByteBuffer("csd-1", ByteBuffer.wrap(rawPps));
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024);

            thread = new HandlerThread("miracast-decoder");
            thread.start();
            handler = new Handler(thread.getLooper());

            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.setCallback(new MediaCodec.Callback() {
                @Override
                public void onInputBufferAvailable(MediaCodec mc, int index) {
                    freeInputs.add(index);
                    feed();
                }

                @Override
                public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
                    try {
                        mc.releaseOutputBuffer(index, true);
                    } catch (Throwable ignored) {
                    }
                    countFrame();
                }

                @Override
                public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                    AppLog.w("Miracast", "decoder error: " + e);
                }

                @Override
                public void onOutputFormatChanged(MediaCodec mc, MediaFormat fmt) {
                    AppLog.i("Miracast", "decoder output format " + fmt);
                }
            }, handler);
            codec.configure(format, surface, null, 0);
            codec.start();
            started = true;
            AppLog.i("Miracast", "H264 decoder started " + width + "x" + height + " (async)");
        } catch (Throwable t) {
            AppLog.w("Miracast", "H264 decoder init failed: " + t);
            release();
        }
    }

    public void decodeNalUnit(byte[] data, long ptsUs) {
        if (!started || data == null || data.length == 0) {
            return;
        }
        synchronized (pendingUnits) {
            if (pendingUnits.size() > 24) {
                pendingUnits.pollFirst();
            }
            pendingUnits.addLast(new Object[]{data, ptsUs});
        }
        Handler h = handler;
        if (h != null) {
            h.post(new Runnable() {
                @Override
                public void run() {
                    feed();
                }
            });
        }
    }

    private void feed() {
        while (true) {
            Integer index;
            Object[] unit;
            synchronized (pendingUnits) {
                if (freeInputs.isEmpty() || pendingUnits.isEmpty()) {
                    return;
                }
                index = freeInputs.pollFirst();
                unit = pendingUnits.pollFirst();
            }
            MediaCodec mc = codec;
            if (mc == null || index == null || unit == null) {
                return;
            }
            try {
                ByteBuffer buffer = mc.getInputBuffer(index);
                if (buffer != null) {
                    byte[] data = (byte[]) unit[0];
                    buffer.clear();
                    int n = Math.min(buffer.capacity(), data.length);
                    buffer.put(data, 0, n);
                    mc.queueInputBuffer(index, 0, n, (Long) unit[1], 0);
                }
            } catch (Throwable t) {
                AppLog.w("Miracast", "queue input failed: " + t);
            }
        }
    }

    private void countFrame() {
        fpsCounter++;
        long now = android.os.SystemClock.elapsedRealtime();
        if (fpsWindowStart == 0) {
            fpsWindowStart = now;
        } else if (now - fpsWindowStart >= 2000) {
            AppLog.i("Miracast", "decode fps " + (fpsCounter * 1000f / (now - fpsWindowStart)));
            fpsCounter = 0;
            fpsWindowStart = now;
        }
    }

    private static byte[] stripStartCode(byte[] nal) {
        int off = 0;
        if (nal.length > 4 && nal[0] == 0 && nal[1] == 0 && nal[2] == 0 && nal[3] == 1) {
            off = 4;
        } else if (nal.length > 3 && nal[0] == 0 && nal[1] == 0 && nal[2] == 1) {
            off = 3;
        }
        byte[] out = new byte[nal.length - off];
        System.arraycopy(nal, off, out, 0, out.length);
        return out;
    }

    private static byte[] buildAvcC(byte[] sps, byte[] pps) {
        int size = 11 + sps.length + pps.length;
        byte[] avcC = new byte[size];
        avcC[0] = 1;
        avcC[1] = sps.length > 1 ? sps[1] : 0x42;
        avcC[2] = sps.length > 2 ? sps[2] : 0;
        avcC[3] = sps.length > 3 ? sps[3] : 0x1F;
        avcC[4] = (byte) 0xFF;
        avcC[5] = (byte) 0xE1;
        avcC[6] = (byte) ((sps.length >> 8) & 0xFF);
        avcC[7] = (byte) (sps.length & 0xFF);
        System.arraycopy(sps, 0, avcC, 8, sps.length);
        int p = 8 + sps.length;
        avcC[p++] = 1;
        avcC[p++] = (byte) ((pps.length >> 8) & 0xFF);
        avcC[p++] = (byte) (pps.length & 0xFF);
        System.arraycopy(pps, 0, avcC, p, pps.length);
        return avcC;
    }

    public void release() {
        started = false;
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable ignored) {
            }
            try {
                c.release();
            } catch (Throwable ignored) {
            }
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
        synchronized (pendingUnits) {
            pendingUnits.clear();
        }
        freeInputs.clear();
    }
}
