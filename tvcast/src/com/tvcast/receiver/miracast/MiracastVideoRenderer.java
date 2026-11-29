package com.tvcast.receiver.miracast;

import android.view.Surface;

import com.tvcast.receiver.AppLog;

/** Feeds demuxed H.264 access units straight into MediaCodec, low latency, no player clock. */
public final class MiracastVideoRenderer implements VideoSink {

    private final RtpReceiver.SurfaceProvider surfaceProvider;

    private H264Decoder decoder;
    private Surface configuredSurface;
    private byte[] sps;
    private byte[] pps;
    private boolean awaitingKeyframe = true;
    private int droppedBeforeConfig;
    private final java.util.concurrent.ArrayBlockingQueue<Object[]> decodeQueue =
            new java.util.concurrent.ArrayBlockingQueue<>(64);
    private Thread decodeThread;

    public MiracastVideoRenderer(RtpReceiver.SurfaceProvider surfaceProvider) {
        this.surfaceProvider = surfaceProvider;
        decodeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                decodeLoop();
            }
        }, "miracast-decode");
        decodeThread.start();
    }

    private void decodeLoop() {
        while (true) {
            Object[] item;
            try {
                item = decodeQueue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (item == null) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                continue;
            }
            H264Decoder d = decoder;
            if (d != null) {
                d.decodeNalUnit((byte[]) item[0], (Long) item[1]);
            }
        }
    }

    @Override
    public void onDiscontinuity() {
        if (!awaitingKeyframe) {
            awaitingKeyframe = true;
            AppLog.w("Miracast", "data loss, waiting for next keyframe");
        }
    }

    @Override
    public void onAccessUnit(byte[] unit, long ptsUs) {
        captureParameterSets(unit);
        Surface surface = surfaceProvider.surface();
        if (surface == null || !surface.isValid()) {
            releaseDecoder();
            return;
        }
        if (decoder == null || surface != configuredSurface) {
            if (!rebuildDecoder(surface)) {
                droppedBeforeConfig++;
                return;
            }
        }
        if (awaitingKeyframe) {
            if (!containsIdr(unit)) {
                return;
            }
            awaitingKeyframe = false;
            AppLog.i("Miracast", "keyframe found, decoding");
        }
        if (decoder != null) {
            decoder.decodeNalUnit(unit, ptsUs);
        }
    }

    private boolean rebuildDecoder(Surface surface) {
        if (sps == null || pps == null) {
            return false;
        }
        releaseDecoder();
        H264Sps.Size size = H264Sps.parse(sps);
        int w = size != null ? size.width : 1920;
        int h = size != null ? size.height : 1080;
        AppLog.i("Miracast", "SPS size " + w + "x" + h);
        decoder = new H264Decoder(surface);
        decoder.initialize(sps, pps, w, h);
        configuredSurface = surface;
        awaitingKeyframe = true;
        return decoder.isStarted();
    }

    private void captureParameterSets(byte[] unit) {
        if (sps != null && pps != null) {
            return;
        }
        forEachNal(unit, new NalVisitor() {
            @Override
            public void visit(byte[] data, int start, int end) {
                int nalType = data[start] & 0x1F;
                if (nalType == 7 || nalType == 8) {
                    byte[] withStartCode = new byte[4 + (end - start)];
                    withStartCode[3] = 1;
                    System.arraycopy(data, start, withStartCode, 4, end - start);
                    if (nalType == 7 && sps == null) {
                        sps = withStartCode;
                        AppLog.i("Miracast", "SPS captured " + (end - start) + " bytes");
                    } else if (nalType == 8 && pps == null) {
                        pps = withStartCode;
                        AppLog.i("Miracast", "PPS captured " + (end - start) + " bytes");
                    }
                }
            }
        });
    }

    private boolean containsIdr(byte[] unit) {
        final boolean[] found = {false};
        forEachNal(unit, new NalVisitor() {
            @Override
            public void visit(byte[] data, int start, int end) {
                if ((data[start] & 0x1F) == 5) {
                    found[0] = true;
                }
            }
        });
        return found[0];
    }

    private interface NalVisitor {
        void visit(byte[] data, int start, int end);
    }

    private static void forEachNal(byte[] data, NalVisitor visitor) {
        int i = 0;
        int nalStart = -1;
        while (i + 3 <= data.length) {
            boolean start3 = data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1;
            boolean start4 = i + 4 <= data.length && data[i] == 0 && data[i + 1] == 0
                    && data[i + 2] == 0 && data[i + 3] == 1;
            if (start3 || start4) {
                if (nalStart >= 0) {
                    visitor.visit(data, nalStart, i);
                }
                i += start4 ? 4 : 3;
                nalStart = i;
            } else {
                i++;
            }
        }
        if (nalStart >= 0 && nalStart < data.length) {
            visitor.visit(data, nalStart, data.length);
        }
    }

    private void releaseDecoder() {
        if (decoder != null) {
            decoder.release();
            decoder = null;
        }
        configuredSurface = null;
    }

    @Override
    public void release() {
        if (decodeThread != null) {
            decodeThread.interrupt();
            decodeThread = null;
        }
        decodeQueue.clear();
        releaseDecoder();
        sps = null;
        pps = null;
        awaitingKeyframe = true;
    }
}
