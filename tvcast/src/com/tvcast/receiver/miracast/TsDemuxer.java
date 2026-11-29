package com.tvcast.receiver.miracast;

import com.tvcast.receiver.AppLog;

import java.io.ByteArrayOutputStream;

/**
 * MPEG-2 transport stream demuxer for Miracast: turns the TS carried inside RTP payloads into
 * H.264 access units and audio PES payloads. Ported from the MIT-licensed MiracastReceiver project.
 */
public final class TsDemuxer {

    public enum AudioCodec { AAC_ADTS, LPCM }

    public interface Callback {
        void onAccessUnit(byte[] data, long ptsUs);

        void onDiscontinuity();

        void onAudioPes(AudioCodec codec, byte[] data);

        void onAudioDiscontinuity();
    }

    private static final int TS_PACKET_SIZE = 188;
    private static final int SYNC_BYTE = 0x47;
    private static final int STREAM_TYPE_H264 = 0x1B;
    private static final int STREAM_TYPE_HEVC = 0x24;
    private static final int STREAM_TYPE_AAC_ADTS = 0x0F;
    private static final int STREAM_TYPE_LPCM = 0x83;

    private final Callback cb;

    private int pmtPid = -1;
    private int videoPid = -1;
    private int audioPid = -1;
    private AudioCodec audioCodec = AudioCodec.AAC_ADTS;

    private final PesAssembler videoPes;
    private final PesAssembler audioPes;

    public TsDemuxer(Callback cb) {
        this.cb = cb;
        this.videoPes = new PesAssembler("video", new PesAssembler.Sink() {
            @Override
            public void onUnit(byte[] data, long ptsUs) {
                cb.onAccessUnit(data, ptsUs);
            }
        });
        this.audioPes = new PesAssembler("audio", new PesAssembler.Sink() {
            @Override
            public void onUnit(byte[] data, long ptsUs) {
                cb.onAudioPes(audioCodec, data);
            }
        });
    }

    public int videoPid() {
        return videoPid;
    }

    public int audioPid() {
        return audioPid;
    }

    public AudioCodec audioCodec() {
        return audioCodec;
    }

    /** Feed a chunk that is aligned on 188-byte TS packets (RTP payloads satisfy this). */
    public void feed(byte[] data, int offset, int length) {
        int pos = offset;
        int end = offset + length;
        while (pos + TS_PACKET_SIZE <= end) {
            if ((data[pos] & 0xFF) != SYNC_BYTE) {
                pos++;
                continue;
            }
            handlePacket(data, pos);
            pos += TS_PACKET_SIZE;
        }
    }

    private void handlePacket(byte[] data, int start) {
        int b1 = data[start + 1] & 0xFF;
        int b2 = data[start + 2] & 0xFF;
        int b3 = data[start + 3] & 0xFF;

        if ((b1 & 0x80) != 0) {
            return;
        }
        boolean payloadUnitStart = (b1 & 0x40) != 0;
        int pid = ((b1 & 0x1F) << 8) | b2;
        int adaptationControl = (b3 >> 4) & 0x03;

        if (adaptationControl == 0 || adaptationControl == 2) {
            return;
        }

        int payloadStart = start + 4;
        if (adaptationControl == 3) {
            int adaptationLength = data[start + 4] & 0xFF;
            payloadStart = start + 5 + adaptationLength;
        }
        int payloadEnd = start + TS_PACKET_SIZE;
        if (payloadStart >= payloadEnd) {
            return;
        }

        int continuity = b3 & 0x0F;
        if (pid == 0) {
            parsePat(data, payloadStart, payloadEnd, payloadUnitStart);
        } else if (pid == pmtPid) {
            parsePmt(data, payloadStart, payloadEnd, payloadUnitStart);
        } else if (pid == videoPid) {
            if (videoPes.checkContinuity(continuity)) {
                cb.onDiscontinuity();
            }
            videoPes.onPacket(data, payloadStart, payloadEnd, payloadUnitStart);
        } else if (pid == audioPid) {
            if (audioPes.checkContinuity(continuity)) {
                cb.onAudioDiscontinuity();
            }
            audioPes.onPacket(data, payloadStart, payloadEnd, payloadUnitStart);
        }
    }

    private void parsePat(byte[] data, int start, int end, boolean payloadUnitStart) {
        if (pmtPid >= 0) {
            return;
        }
        int pos = start;
        if (payloadUnitStart) {
            pos += 1 + (data[pos] & 0xFF);
        }
        if (pos + 12 > end) {
            return;
        }
        if ((data[pos] & 0xFF) != 0x00) {
            return;
        }
        int sectionLength = ((data[pos + 1] & 0x0F) << 8) | (data[pos + 2] & 0xFF);
        int entry = pos + 8;
        int loopEnd = Math.min(pos + 3 + sectionLength - 4, end);
        while (entry + 4 <= loopEnd) {
            int programNumber = ((data[entry] & 0xFF) << 8) | (data[entry + 1] & 0xFF);
            int pid = ((data[entry + 2] & 0x1F) << 8) | (data[entry + 3] & 0xFF);
            if (programNumber != 0) {
                pmtPid = pid;
                AppLog.i("Miracast", "TS: PMT pid = " + pmtPid + " (program " + programNumber + ")");
                return;
            }
            entry += 4;
        }
    }

    private void parsePmt(byte[] data, int start, int end, boolean payloadUnitStart) {
        if (videoPid >= 0) {
            return;
        }
        int pos = start;
        if (payloadUnitStart) {
            pos += 1 + (data[pos] & 0xFF);
        }
        if (pos + 12 > end) {
            return;
        }
        if ((data[pos] & 0xFF) != 0x02) {
            return;
        }
        int sectionLength = ((data[pos + 1] & 0x0F) << 8) | (data[pos + 2] & 0xFF);
        int programInfoLength = ((data[pos + 10] & 0x0F) << 8) | (data[pos + 11] & 0xFF);
        int entry = pos + 12 + programInfoLength;
        int loopEnd = Math.min(pos + 3 + sectionLength - 4, end);
        while (entry + 5 <= loopEnd) {
            int streamType = data[entry] & 0xFF;
            int pid = ((data[entry + 1] & 0x1F) << 8) | (data[entry + 2] & 0xFF);
            int esInfoLength = ((data[entry + 3] & 0x0F) << 8) | (data[entry + 4] & 0xFF);
            if ((streamType == STREAM_TYPE_H264 || streamType == STREAM_TYPE_HEVC) && videoPid < 0) {
                videoPid = pid;
                AppLog.i("Miracast", "TS: video pid = " + videoPid + " type 0x" + Integer.toHexString(streamType));
            } else if ((streamType == STREAM_TYPE_AAC_ADTS || streamType == STREAM_TYPE_LPCM) && audioPid < 0) {
                audioPid = pid;
                audioCodec = streamType == STREAM_TYPE_LPCM ? AudioCodec.LPCM : AudioCodec.AAC_ADTS;
                AppLog.i("Miracast", "TS: audio pid = " + audioPid + " codec " + audioCodec);
            }
            entry += 5 + esInfoLength;
        }
    }

    public void reset() {
        pmtPid = -1;
        videoPid = -1;
        audioPid = -1;
        videoPes.reset();
        audioPes.reset();
    }

    private static final class PesAssembler {

        interface Sink {
            void onUnit(byte[] data, long ptsUs);
        }

        private final String name;
        private final Sink sink;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(64 * 1024);
        private long pendingPts;
        private boolean hasPending;
        private int expectedLength;
        private int lastContinuity = -1;
        private int lossCount;

        PesAssembler(String name, Sink sink) {
            this.name = name;
            this.sink = sink;
        }

        boolean checkContinuity(int continuity) {
            boolean gap = lastContinuity >= 0 && continuity != (lastContinuity + 1) % 16;
            lastContinuity = continuity;
            if (!gap) {
                return false;
            }
            lossCount++;
            AppLog.w("Miracast", "TS: " + name + " continuity gap, total " + lossCount);
            discardPending();
            return true;
        }

        void onPacket(byte[] data, int start, int end, boolean payloadUnitStart) {
            int pos = start;
            if (payloadUnitStart) {
                flush();
                if (pos + 9 > end) {
                    return;
                }
                if ((data[pos] & 0xFF) != 0x00 || (data[pos + 1] & 0xFF) != 0x00
                        || (data[pos + 2] & 0xFF) != 0x01) {
                    return;
                }
                int packetLength = ((data[pos + 4] & 0xFF) << 8) | (data[pos + 5] & 0xFF);
                int flags2 = data[pos + 7] & 0xFF;
                int headerDataLength = data[pos + 8] & 0xFF;
                boolean ptsPresent = (flags2 & 0x80) != 0;
                if (ptsPresent && pos + 14 <= end) {
                    pendingPts = readPts(data, pos + 9);
                }
                expectedLength = packetLength > 0 ? packetLength - 3 - headerDataLength : 0;
                hasPending = true;
                pos += 9 + headerDataLength;
                if (pos >= end) {
                    return;
                }
            }
            if (!hasPending) {
                return;
            }
            buffer.write(data, pos, end - pos);
            if (expectedLength > 0 && buffer.size() >= expectedLength) {
                flush();
            }
        }

        private long readPts(byte[] data, int p) {
            long b0 = data[p] & 0xFF;
            long b1 = data[p + 1] & 0xFF;
            long b2 = data[p + 2] & 0xFF;
            long b3 = data[p + 3] & 0xFF;
            long b4 = data[p + 4] & 0xFF;
            long pts90k = ((b0 & 0x0E) << 29) | (b1 << 22) | ((b2 & 0xFE) << 14)
                    | (b3 << 7) | ((b4 & 0xFE) >> 1);
            return pts90k * 1000 / 90;
        }

        private void flush() {
            if (!hasPending || buffer.size() == 0) {
                discardPending();
                return;
            }
            byte[] unit = buffer.toByteArray();
            discardPending();
            sink.onUnit(unit, pendingPts);
        }

        private void discardPending() {
            buffer.reset();
            hasPending = false;
        }

        void reset() {
            lastContinuity = -1;
            discardPending();
        }
    }
}
