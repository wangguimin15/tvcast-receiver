package com.tvcast.receiver.miracast;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;

import com.tvcast.receiver.AppLog;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Plays Miracast audio (AAC ADTS or WFD LPCM) with a very shallow buffer, decoded on its own thread. */
public final class MiracastAudioPlayer implements AudioSink {

    private static final int QUEUE_CAPACITY = 64;
    private static final int MAX_BACKLOG = 8;
    private static final int QUEUE_KEEP = 2;
    private static final int[] SAMPLE_RATES = {
            96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    };

    private static final class Entry {
        final TsDemuxer.AudioCodec codec;
        final byte[] data;

        Entry(TsDemuxer.AudioCodec codec, byte[] data) {
            this.codec = codec;
            this.data = data;
        }
    }

    private final ArrayBlockingQueue<Entry> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private volatile boolean running;
    private volatile boolean released;
    private volatile boolean resyncRequested;
    private Thread thread;

    private MediaCodec codec;
    private int codecConfig;
    private AudioTrack track;
    private int trackSampleRate;
    private int trackChannels;
    private final ByteArrayOutputStream adts = new ByteArrayOutputStream(16 * 1024);
    private boolean firstPcm = true;
    private long droppedPes;

    @Override
    public void onAudioPes(TsDemuxer.AudioCodec codecType, byte[] data) {
        if (released) {
            return;
        }
        if (!running) {
            start();
        }
        Entry entry = new Entry(codecType, data);
        if (!queue.offer(entry)) {
            queue.poll();
            queue.offer(entry);
            droppedPes++;
        }
    }

    @Override
    public void onDiscontinuity() {
        resyncRequested = true;
    }

    private synchronized void start() {
        if (running || released) {
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                runPlayback();
            }
        }, "MiracastAudio");
        thread.start();
    }

    @Override
    public synchronized void release() {
        released = true;
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
        queue.clear();
    }

    private void runPlayback() {
        AppLog.i("Miracast", "audio playback thread started");
        try {
            while (running) {
                Entry entry;
                try {
                    entry = queue.poll(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    continue;
                }
                if (entry == null) {
                    continue;
                }
                if (queue.size() > MAX_BACKLOG) {
                    int dropped = 0;
                    while (queue.size() > QUEUE_KEEP) {
                        queue.poll();
                        dropped++;
                    }
                    droppedPes += dropped;
                    resyncRequested = true;
                    AppLog.w("Miracast", "audio behind real time, dropped " + dropped + " PES");
                }
                try {
                    if (entry.codec == TsDemuxer.AudioCodec.LPCM) {
                        handleLpcm(entry.data);
                    } else {
                        handleAac(entry.data);
                    }
                } catch (Throwable t) {
                    if (running) {
                        AppLog.w("Miracast", "audio decode error: " + t);
                    }
                    releaseCodec();
                }
            }
        } finally {
            releaseCodec();
            releaseTrack();
            AppLog.i("Miracast", "audio playback stopped, dropped " + droppedPes + " PES");
        }
    }

    private void handleAac(byte[] data) {
        if (resyncRequested) {
            resyncRequested = false;
            adts.reset();
        }
        adts.write(data, 0, data.length);
        byte[] buf = adts.toByteArray();
        int pos = 0;
        while (pos + 7 <= buf.length) {
            if ((buf[pos] & 0xFF) != 0xFF || (buf[pos + 1] & 0xF0) != 0xF0) {
                pos++;
                continue;
            }
            int b1 = buf[pos + 1] & 0xFF;
            int b2 = buf[pos + 2] & 0xFF;
            int b3 = buf[pos + 3] & 0xFF;
            int b4 = buf[pos + 4] & 0xFF;
            int b5 = buf[pos + 5] & 0xFF;
            int headerLength = (b1 & 0x01) != 0 ? 7 : 9;
            int objectType = ((b2 >> 6) & 0x03) + 1;
            int srIndex = (b2 >> 2) & 0x0F;
            int channelConfig = ((b2 & 0x01) << 2) | ((b3 >> 6) & 0x03);
            int frameLength = ((b3 & 0x03) << 11) | (b4 << 3) | ((b5 >> 5) & 0x07);
            if (srIndex >= SAMPLE_RATES.length || channelConfig == 0 || frameLength <= headerLength) {
                pos++;
                continue;
            }
            if (pos + frameLength > buf.length) {
                break;
            }
            ensureAacDecoder(objectType, srIndex, channelConfig);
            decodeAacFrame(buf, pos + headerLength, frameLength - headerLength);
            pos += frameLength;
        }
        adts.reset();
        if (pos < buf.length) {
            adts.write(buf, pos, buf.length - pos);
        }
    }

    private void ensureAacDecoder(int objectType, int srIndex, int channelConfig) {
        int asc = (objectType << 11) | (srIndex << 7) | (channelConfig << 3);
        if (codec != null && asc == codecConfig) {
            return;
        }
        releaseCodec();
        int sampleRate = SAMPLE_RATES[srIndex];
        int channels = channelConfig == 7 ? 8 : channelConfig;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
            if (objectType == 2) {
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            }
            format.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{(byte) (asc >> 8), (byte) asc}));
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(format, null, null, 0);
            codec.start();
            codecConfig = asc;
            ensureTrack(sampleRate, channels);
            AppLog.i("Miracast", "AAC decoder ready " + sampleRate + "Hz x" + channels);
        } catch (Throwable t) {
            AppLog.w("Miracast", "AAC decoder init failed: " + t);
            releaseCodec();
        }
    }

    private void decodeAacFrame(byte[] buf, int offset, int length) {
        MediaCodec mc = codec;
        if (mc == null) {
            return;
        }
        int inIdx = mc.dequeueInputBuffer(10000);
        if (inIdx >= 0) {
            ByteBuffer inBuf = mc.getInputBuffer(inIdx);
            if (inBuf != null) {
                inBuf.clear();
                inBuf.put(buf, offset, length);
                mc.queueInputBuffer(inIdx, 0, length, 0, 0);
            }
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int outIdx = mc.dequeueOutputBuffer(info, 0);
            if (outIdx >= 0) {
                ByteBuffer outBuf = mc.getOutputBuffer(outIdx);
                if (outBuf != null && info.size > 0) {
                    byte[] pcm = new byte[info.size];
                    outBuf.position(info.offset);
                    outBuf.get(pcm);
                    writePcm(pcm, pcm.length);
                }
                mc.releaseOutputBuffer(outIdx, false);
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat fmt = mc.getOutputFormat();
                ensureTrack(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
            } else {
                return;
            }
        }
    }

    private void handleLpcm(byte[] data) {
        int offset = 0;
        int sampleRate = 48000;
        int channels = 2;
        if (data.length >= 4 && (data[0] & 0xFF) == 0xA0) {
            int info = data[3] & 0xFF;
            sampleRate = ((info >> 3) & 0x07) == 1 ? 44100 : 48000;
            channels = (info & 0x07) == 0 ? 1 : 2;
            offset = 4;
        }
        int length = (data.length - offset) & ~1;
        if (length <= 0) {
            return;
        }
        byte[] pcm = new byte[length];
        for (int i = 0; i < length; i += 2) {
            pcm[i] = data[offset + i + 1];
            pcm[i + 1] = data[offset + i];
        }
        ensureTrack(sampleRate, channels);
        writePcm(pcm, length);
    }

    private void ensureTrack(int sampleRate, int channels) {
        if (track != null && sampleRate == trackSampleRate && channels == trackChannels) {
            return;
        }
        releaseTrack();
        int channelMask = channels >= 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
        int minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(channelMask)
                                .build())
                        .setBufferSizeInBytes(minBuf)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } else {
                track = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate, channelMask,
                        AudioFormat.ENCODING_PCM_16BIT, minBuf, AudioTrack.MODE_STREAM);
            }
            track.play();
            trackSampleRate = sampleRate;
            trackChannels = channels;
            AppLog.i("Miracast", "AudioTrack " + sampleRate + "Hz x" + channels + " buf=" + minBuf);
        } catch (Throwable t) {
            AppLog.w("Miracast", "AudioTrack init failed: " + t);
            track = null;
        }
    }

    private void writePcm(byte[] pcm, int length) {
        AudioTrack t = track;
        if (t == null) {
            return;
        }
        if (firstPcm) {
            firstPcm = false;
            AppLog.i("Miracast", "first PCM " + length + "B");
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                t.write(pcm, 0, length, AudioTrack.WRITE_BLOCKING);
            } else {
                t.write(pcm, 0, length);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseCodec() {
        MediaCodec c = codec;
        codec = null;
        codecConfig = 0;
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
    }

    private void releaseTrack() {
        AudioTrack t = track;
        track = null;
        trackSampleRate = 0;
        trackChannels = 0;
        if (t != null) {
            try {
                t.stop();
            } catch (Throwable ignored) {
            }
            try {
                t.release();
            } catch (Throwable ignored) {
            }
        }
    }
}
