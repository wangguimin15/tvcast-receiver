package com.tvcast.receiver.miracast;

import com.tvcast.receiver.AppLog;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Miracast RTP receiver: strips the RTP header (payload type 33 = MP2T), feeds the 7x188-byte TS
 * packets to {@link TsDemuxer}, and hands decoded units to the video/audio sinks.
 * Ported from the MIT-licensed MiracastReceiver project.
 */
public final class RtpReceiver {

    public interface SurfaceProvider {
        android.view.Surface surface();
    }

    private final int port;
    private final SurfaceProvider surfaceProvider;
    private final TsDemuxer demuxer;
    private final VideoSink videoSink;
    private final AudioSink audioSink;

    private final ArrayBlockingQueue<byte[]> payloadQueue = new ArrayBlockingQueue<>(256);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private DatagramSocket socket;
    private Thread receiveThread;
    private Thread decodeThread;

    private volatile long packetsLost;
    private volatile long packetsReceived;
    private volatile long bytesReceived;
    private volatile String error;

    public RtpReceiver(int port, SurfaceProvider surfaceProvider, VideoSink videoSink, AudioSink audioSink) {
        this.port = port;
        this.surfaceProvider = surfaceProvider;
        this.videoSink = videoSink;
        this.audioSink = audioSink;
        this.demuxer = new TsDemuxer(new TsDemuxer.Callback() {
            @Override
            public void onAccessUnit(byte[] data, long ptsUs) {
                videoSink.onAccessUnit(data, ptsUs);
            }

            @Override
            public void onDiscontinuity() {
                videoSink.onDiscontinuity();
            }

            @Override
            public void onAudioPes(TsDemuxer.AudioCodec codec, byte[] data) {
                if (surfaceProvider.surface() != null) {
                    audioSink.onAudioPes(codec, data);
                }
            }

            @Override
            public void onAudioDiscontinuity() {
                audioSink.onDiscontinuity();
            }
        });
    }

    public long packetsReceived() {
        return packetsReceived;
    }

    public long packetsLost() {
        return packetsLost;
    }

    public long bytesReceived() {
        return bytesReceived;
    }

    public String error() {
        return error;
    }

    public boolean isRunning() {
        return running.get();
    }

    public void start() {
        if (!running.compareAndSet(false, true)) {
            AppLog.w("Miracast", "RTP receiver already running");
            return;
        }
        decodeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runDecoder();
            }
        }, "miracast-demux");
        decodeThread.start();
        receiveThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runReceiver();
            }
        }, "miracast-rtp");
        receiveThread.start();
    }

    private void runReceiver() {
        try {
            socket = new DatagramSocket(port);
            try {
                socket.setReceiveBufferSize(1024 * 1024);
            } catch (Throwable ignored) {
            }
            AppLog.i("Miracast", "RTP listening on UDP " + port + " (MPEG-2 TS, PT=33)");
            byte[] buffer = new byte[65536];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            boolean loggedFirst = false;
            int expectedSeq = -1;
            while (running.get()) {
                try {
                    packet.setLength(buffer.length);
                    socket.receive(packet);
                    if (packet.getLength() <= 0) {
                        continue;
                    }
                    packetsReceived++;
                    bytesReceived += packet.getLength();
                    int payloadOffset = rtpHeaderLength(packet.getData(), packet.getLength());
                    if (payloadOffset <= 0 || payloadOffset >= packet.getLength()) {
                        continue;
                    }
                    if (!loggedFirst) {
                        loggedFirst = true;
                        int pt = packet.getData()[1] & 0x7F;
                        AppLog.i("Miracast", "first RTP packet " + packet.getLength() + "B pt=" + pt);
                    }
                    int seq = ((packet.getData()[2] & 0xFF) << 8) | (packet.getData()[3] & 0xFF);
                    if (expectedSeq >= 0 && seq != expectedSeq) {
                        int lost = (seq - expectedSeq + 0x10000) & 0xFFFF;
                        packetsLost += lost;
                        videoSink.onDiscontinuity();
                        audioSink.onDiscontinuity();
                    }
                    expectedSeq = (seq + 1) & 0xFFFF;

                    byte[] payload = new byte[packet.getLength() - payloadOffset];
                    System.arraycopy(packet.getData(), payloadOffset, payload, 0, payload.length);
                    if (!payloadQueue.offer(payload)) {
                        payloadQueue.poll();
                        payloadQueue.offer(payload);
                        videoSink.onDiscontinuity();
                        audioSink.onDiscontinuity();
                    }
                } catch (Throwable t) {
                    if (running.get()) {
                        AppLog.w("Miracast", "RTP receive error: " + t);
                    }
                }
            }
        } catch (Throwable t) {
            error = "RTP start failed: " + t;
            AppLog.w("Miracast", error);
            running.set(false);
        }
    }

    private void runDecoder() {
        while (running.get()) {
            byte[] payload;
            try {
                payload = payloadQueue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (payload == null) {
                continue;
            }
            try {
                demuxer.feed(payload, 0, payload.length);
            } catch (Throwable t) {
                AppLog.w("Miracast", "demux error: " + t);
                videoSink.onDiscontinuity();
            }
        }
    }

    private static int rtpHeaderLength(byte[] data, int length) {
        if (length < 12) {
            return -1;
        }
        int version = (data[0] >> 6) & 0x03;
        if (version != 2) {
            return -1;
        }
        int csrcCount = data[0] & 0x0F;
        boolean hasExtension = ((data[0] >> 4) & 0x01) == 1;
        int headerLength = 12 + csrcCount * 4;
        if (hasExtension) {
            if (length < headerLength + 4) {
                return -1;
            }
            int extWords = ((data[headerLength + 2] & 0xFF) << 8) | (data[headerLength + 3] & 0xFF);
            headerLength += 4 + extWords * 4;
        }
        return headerLength < length ? headerLength : -1;
    }

    public void stop() {
        running.set(false);
        if (receiveThread != null) {
            receiveThread.interrupt();
            receiveThread = null;
        }
        if (decodeThread != null) {
            decodeThread.interrupt();
            decodeThread = null;
        }
        if (videoSink != null) {
            videoSink.release();
        }
        if (audioSink != null) {
            audioSink.release();
        }
        demuxer.reset();
        if (socket != null) {
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
            socket = null;
        }
        AppLog.i("Miracast", "RTP stopped: " + packetsReceived + " packets, " + (bytesReceived / 1024) + "KB");
    }
}
