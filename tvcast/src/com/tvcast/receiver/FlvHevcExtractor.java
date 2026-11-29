package com.tvcast.receiver;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimal FLV extractor with HEVC support.
 *
 * <p>Media3's built-in FlvExtractor only understands AVC (codec id 7); Migu's 4K live
 * streams use HEVC inside FLV (codec id 12), which no Android extractor handles. This
 * extractor feeds the same MediaCodec pipeline used for HLS/HEVC playback.</p>
 */
public final class FlvHevcExtractor implements Extractor {

    private static final int TAG_AUDIO = 8;
    private static final int TAG_VIDEO = 9;
    private static final int TAG_SCRIPT = 18;

    private static final int CODEC_HEVC = 12;
    private static final int SOUND_FORMAT_AAC = 10;

    private static final int STATE_HEADER = 0;
    private static final int STATE_TAGS = 1;

    private final ParsableByteArray body = new ParsableByteArray();
    private final ParsableByteArray sample = new ParsableByteArray();

    private ExtractorOutput output;
    private TrackOutput videoTrack;
    private TrackOutput audioTrack;

    private boolean videoFormatSent;
    private boolean audioFormatSent;
    private int state = STATE_HEADER;
    private int dataOffset = 9;
    private int tagCount;
    private long firstVideoUs = -1;
    private List<byte[]> videoCsd;
    private long firstAudioUs = -1;
    private boolean firstSample = true;

    @Override
    public boolean sniff(ExtractorInput input) throws IOException {
        byte[] header = new byte[13];
        input.resetPeekPosition();
        if (!input.peekFully(header, 0, header.length, true)) {
            input.resetPeekPosition();
            return false;
        }
        if (header[0] != 'F' || header[1] != 'L' || header[2] != 'V') {
            input.resetPeekPosition();
            return false;
        }
        int offset = ((header[5] & 0xFF) << 24) | ((header[6] & 0xFF) << 16)
                | ((header[7] & 0xFF) << 8) | (header[8] & 0xFF);
        if (offset < 9 || offset > 4096) {
            offset = 9;
        }
        AppLog.i("FlvHevc", "sniff header ok dataOffset=" + offset);
        try {
            if (offset > header.length) {
                input.advancePeekPosition(offset - header.length, true);
            }
            byte[] tag = new byte[11];
            for (int i = 0; i < 16; i++) {
                if (!input.peekFully(tag, 0, 11, true)) {
                    break;
                }
                int type = tag[0] & 0xFF;
                int size = ((tag[1] & 0xFF) << 16) | ((tag[2] & 0xFF) << 8) | (tag[3] & 0xFF);
                if (type == TAG_VIDEO && size > 0) {
                    byte[] codec = new byte[1];
                    boolean ok = input.peekFully(codec, 0, 1, true);
                    int id = ok ? (codec[0] & 0x0F) : -1;
                    AppLog.i("FlvHevc", "sniff: first video tag codec id=" + id);
                    return ok && id == CODEC_HEVC;
                }
                input.advancePeekPosition(size + 4, true);
            }
        } catch (Throwable t) {
            AppLog.w("FlvHevc", "sniff failed: " + t + "\n" + android.util.Log.getStackTraceString(t));
        } finally {
            input.resetPeekPosition();
        }
        return false;
    }

    @Override
    public void init(ExtractorOutput extractorOutput) {
        output = extractorOutput;
        videoTrack = extractorOutput.track(0, C.TRACK_TYPE_VIDEO);
        audioTrack = extractorOutput.track(1, C.TRACK_TYPE_AUDIO);
        extractorOutput.endTracks();
        extractorOutput.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        if (state == STATE_HEADER) {
            if (!input.skipFully(dataOffset, true) || !input.skipFully(4, true)) {
                return RESULT_END_OF_INPUT;
            }
            state = STATE_TAGS;
        }

        byte[] tag = new byte[11];
        if (!input.readFully(tag, 0, 11, true)) {
            return RESULT_END_OF_INPUT;
        }
        int type = tag[0] & 0xFF;
        int size = ((tag[1] & 0xFF) << 16) | ((tag[2] & 0xFF) << 8) | (tag[3] & 0xFF);
        long timestampMs = ((tag[4] & 0xFF) << 16) | ((tag[5] & 0xFF) << 8) | (tag[6] & 0xFF);
        timestampMs |= ((long) (tag[7] & 0xFF)) << 24;

        if (size <= 0 || size > 16 * 1024 * 1024) {
            if (!input.skipFully(size + 4, true)) {
                return RESULT_END_OF_INPUT;
            }
            return RESULT_CONTINUE;
        }

        body.reset(size);
        if (!input.readFully(body.getData(), 0, size, true)) {
            return RESULT_END_OF_INPUT;
        }
        body.setPosition(0);
        body.setLimit(size);

        if (!input.skipFully(4, true)) {
            return RESULT_END_OF_INPUT;
        }

        if (type == TAG_VIDEO) {
            parseVideo(body, size, timestampMs);
        } else if (type == TAG_AUDIO) {
            parseAudio(body, size, timestampMs);
        } else if (type == TAG_SCRIPT) {
            // metadata (duration, width, height) - ignored for live streams
        }
        return RESULT_CONTINUE;
    }

    private void parseVideo(ParsableByteArray data, int size, long timestampMs) {
        if (size < 5) {
            return;
        }
        int frameAndCodec = data.readUnsignedByte();
        int frameType = (frameAndCodec >> 4) & 0x0F;
        int codecId = frameAndCodec & 0x0F;
        if (codecId != CODEC_HEVC) {
            return; // sniff only claims HEVC streams
        }
        int packetType = data.readUnsignedByte();
        int compositionTime = readSigned24(data);

        if (packetType == 0) {
            // HEVCDecoderConfigurationRecord
            int configOffset = data.getPosition();
            int configLength = size - (configOffset);
            if (configLength <= 0) {
                return;
            }
            byte[] hvcC = new byte[configLength];
            System.arraycopy(data.getData(), configOffset, hvcC, 0, configLength);
            int[] dimension = HevcSps.parse(hvcC);
            AppLog.i("FlvHevc", "hevc dims=" + (dimension == null ? "?" : dimension[0] + "x" + dimension[1])
                    + " lengthSize=" + (hvcC.length > 21 ? ((hvcC[21] & 0x03) + 1) : -1));
            List<byte[]> csd = HevcSps.annexBConfig(hvcC);
            videoCsd = csd;
            Format.Builder builder = new Format.Builder()
                    .setSampleMimeType(MimeTypes.VIDEO_H265)
                    .setInitializationData(csd.isEmpty() ? Collections.singletonList(hvcC) : csd)
                    .setMaxInputSize(8 * 1024 * 1024);
            if (dimension != null && dimension[0] >= 64 && dimension[0] <= 8192
                    && dimension[1] >= 64 && dimension[1] <= 8192) {
                builder.setWidth(dimension[0]).setHeight(dimension[1]);
            }
            videoTrack.format(builder.build());
            videoFormatSent = true;
            return;
        }

        if (packetType != 1 || !videoFormatSent) {
            return;
        }
        int offset = data.getPosition();
        int length = size - offset;
        if (length <= 0) {
            return;
        }
        byte[] annexB = toAnnexB(data.getData(), offset, length);
        if (annexB == null) {
            annexB = new byte[length];
            System.arraycopy(data.getData(), offset, annexB, 0, length);
        }
        if (frameType == 1) {
            annexB = withAccessUnitHeader(annexB, true);
        } else {
            annexB = withAccessUnitHeader(annexB, false);
        }
        final int sampleLength = annexB.length;
        sample.reset(sampleLength);
        System.arraycopy(annexB, 0, sample.getData(), 0, sampleLength);
        sample.setPosition(0);
        sample.setLimit(sampleLength);
        long timeUs = (timestampMs + compositionTime) * 1000L;
        if (firstVideoUs < 0) {
            firstVideoUs = timeUs;
        }
        videoTrack.sampleData(sample, sampleLength);
        int flags = frameType == 1 ? C.BUFFER_FLAG_KEY_FRAME : 0;
        videoTrack.sampleMetadata(timeUs - firstVideoUs, flags, sampleLength, 0, null);
    }

    private void parseAudio(ParsableByteArray data, int size, long timestampMs) {
        if (size < 2) {
            return;
        }
        int header = data.readUnsignedByte();
        int soundFormat = (header >> 4) & 0x0F;
        if (soundFormat != SOUND_FORMAT_AAC) {
            return;
        }
        int packetType = data.readUnsignedByte();
        if (packetType == 0) {
            int configLength = size - data.getPosition();
            if (configLength <= 0) {
                return;
            }
            byte[] asc = new byte[configLength];
            System.arraycopy(data.getData(), data.getPosition(), asc, 0, configLength);
            int[] info = AacConfig.parse(asc);
            Format.Builder builder = new Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setInitializationData(Collections.singletonList(asc))
                    .setMaxInputSize(64 * 1024);
            if (info != null) {
                builder.setSampleRate(info[0]).setChannelCount(info[1]);
            }
            AppLog.i("FlvHevc", "aac config len=" + configLength
                    + " rate=" + (info == null ? "?" : info[0]) + " ch=" + (info == null ? "?" : info[1]));
            audioTrack.format(builder.build());
            audioFormatSent = true;
            return;
        }
        if (packetType != 1 || !audioFormatSent) {
            return;
        }
        int offset = data.getPosition();
        int length = size - offset;
        if (length <= 0) {
            return;
        }
        sample.reset(length);
        System.arraycopy(data.getData(), offset, sample.getData(), 0, length);
        sample.setPosition(0);
        sample.setLimit(length);
        long timeUs = timestampMs * 1000L;
        if (firstAudioUs < 0) {
            firstAudioUs = timeUs;
        }
        audioTrack.sampleData(sample, length);
        audioTrack.sampleMetadata(timeUs - firstAudioUs, C.BUFFER_FLAG_KEY_FRAME, length, 0, null);
    }

    /** Returns a length-prefixed copy when the payload uses Annex-B start codes, else null. */
    private static byte[] toLengthPrefixed(byte[] data, int offset, int length) {
        if (length < 5) {
            return null;
        }
        boolean annexB = data[offset] == 0 && data[offset + 1] == 0
                && (data[offset + 2] == 1 || (data[offset + 2] == 0 && data[offset + 3] == 1));
        if (!annexB) {
            return null;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(length + 16);
        int pos = offset;
        int end = offset + length;
        while (pos < end) {
            int start = -1;
            for (int i = pos; i + 3 < end; i++) {
                if (data[i] == 0 && data[i + 1] == 0) {
                    if (data[i + 2] == 1) {
                        start = i + 3;
                        break;
                    }
                    if (data[i + 2] == 0 && data[i + 3] == 1) {
                        start = i + 4;
                        break;
                    }
                }
            }
            if (start < 0) {
                break;
            }
            int next = end;
            for (int i = start; i + 3 < end; i++) {
                if (data[i] == 0 && data[i + 1] == 0
                        && (data[i + 2] == 1 || (data[i + 2] == 0 && data[i + 3] == 1))) {
                    next = i;
                    break;
                }
            }
            int nalLength = next - start;
            if (nalLength <= 0) {
                break;
            }
            out.write((nalLength >>> 24) & 0xFF);
            out.write((nalLength >>> 16) & 0xFF);
            out.write((nalLength >>> 8) & 0xFF);
            out.write(nalLength & 0xFF);
            out.write(data, start, nalLength);
            pos = next;
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    /** Converts length-prefixed NAL units to Annex-B; returns null if already Annex-B. */
    private byte[] withAccessUnitHeader(byte[] sample, boolean key) {
        byte[] aud = new byte[]{0, 0, 0, 1, 9, (byte) 0xF0};
        if (!key || videoCsd == null || videoCsd.isEmpty()) {
            byte[] out = new byte[aud.length + sample.length];
            System.arraycopy(aud, 0, out, 0, aud.length);
            System.arraycopy(sample, 0, out, aud.length, sample.length);
            return out;
        }
        int csdLen = 0;
        for (byte[] c : videoCsd) {
            csdLen += c.length;
        }
        byte[] out = new byte[aud.length + csdLen + sample.length];
        int pos = 0;
        System.arraycopy(aud, 0, out, pos, aud.length);
        pos += aud.length;
        for (byte[] c : videoCsd) {
            System.arraycopy(c, 0, out, pos, c.length);
            pos += c.length;
        }
        System.arraycopy(sample, 0, out, pos, sample.length);
        return out;
    }

    private static byte[] toAnnexB(byte[] data, int offset, int length) {
        if (length < 5) {
            return null;
        }
        if (data[offset] == 0 && data[offset + 1] == 0
                && (data[offset + 2] == 1 || (data[offset + 2] == 0 && data[offset + 3] == 1))) {
            return null;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(length + 16);
        int pos = offset;
        int end = offset + length;
        while (pos + 4 <= end) {
            int nalLength = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            if (nalLength <= 0 || pos + nalLength > end) {
                return null;
            }
            out.write(0);
            out.write(0);
            out.write(1);
            out.write(data, pos, nalLength);
            pos += nalLength;
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    private static int readSigned24(ParsableByteArray data) {
        int value = (data.readUnsignedByte() << 16) | (data.readUnsignedByte() << 8) | data.readUnsignedByte();
        if ((value & 0x800000) != 0) {
            value |= 0xFF000000;
        }
        return value;
    }

    @Override
    public void seek(long position, long timeUs) {
        // live FLV is not seekable
    }

    @Override
    public void release() {
        // nothing to release
    }

    private static String hex(byte[] data, int limit) {
        if (data == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length && i < limit; i++) {
            sb.append(String.format("%02x", data[i]));
        }
        return sb.toString();
    }

    /** Parses hvcC to read the SPS dimensions. */
    private static final class HevcSps {

        static int[] parse(byte[] hvcC) {
            try {
                List<byte[]> spsList = nalUnits(hvcC, 33);
                if (spsList.isEmpty()) {
                    return null;
                }
                return dimensions(spsList.get(0));
            } catch (Throwable t) {
                return null;
            }
        }

        static List<byte[]> annexBConfig(byte[] hvcC) {
            List<byte[]> out = new ArrayList<>();
            try {
                for (int type = 32; type <= 34; type++) {
                    for (byte[] nal : nalUnits(hvcC, type)) {
                        byte[] csd = new byte[nal.length + 3];
                        csd[0] = 0;
                        csd[1] = 0;
                        csd[2] = 1;
                        System.arraycopy(nal, 0, csd, 3, nal.length);
                        out.add(csd);
                    }
                }
            } catch (Throwable ignored) {
            }
            return out;
        }

        static byte[] spsOf(byte[] hvcC) {
            try {
                List<byte[]> list = nalUnits(hvcC, 33);
                return list.isEmpty() ? null : list.get(0);
            } catch (Throwable t) {
                return null;
            }
        }

        private static List<byte[]> nalUnits(byte[] hvcC, int wantedType) {
            List<byte[]> out = new ArrayList<>();
            if (hvcC.length < 23) {
                return out;
            }
            int pos = 22;
            int numArrays = hvcC[pos++] & 0xFF;
            for (int i = 0; i < numArrays && pos + 3 <= hvcC.length; i++) {
                int type = hvcC[pos] & 0x3F;
                int count = ((hvcC[pos + 1] & 0xFF) << 8) | (hvcC[pos + 2] & 0xFF);
                pos += 3;
                for (int j = 0; j < count && pos + 2 <= hvcC.length; j++) {
                    int len = ((hvcC[pos] & 0xFF) << 8) | (hvcC[pos + 1] & 0xFF);
                    pos += 2;
                    if (pos + len > hvcC.length) {
                        return out;
                    }
                    if (type == wantedType) {
                        byte[] nal = new byte[len];
                        System.arraycopy(hvcC, pos, nal, 0, len);
                        out.add(nal);
                    }
                    pos += len;
                }
            }
            return out;
        }

        private static int[] dimensions(byte[] nal) {
            byte[] rbsp = unescape(nal);
            BitReader r = new BitReader(rbsp, 2); // skip 2-byte NAL header
            r.skip(4);  // sps_video_parameter_set_id
            int maxSubLayers = r.read(3);
            r.skip(1);  // sps_temporal_id_nesting_flag
            // profile_tier_level
            r.skip(2 + 1 + 5 + 32 + 48 + 8);
            int[] subProfilePresent = new int[maxSubLayers];
            int[] subLevelPresent = new int[maxSubLayers];
            for (int i = 0; i < maxSubLayers; i++) {
                subProfilePresent[i] = r.read(1);
                subLevelPresent[i] = r.read(1);
            }
            if (maxSubLayers > 0) {
                for (int i = maxSubLayers; i < 8; i++) {
                    r.skip(2);
                }
            }
            for (int i = 0; i < maxSubLayers; i++) {
                if (subProfilePresent[i] == 1) {
                    r.skip(2 + 1 + 5 + 32 + 48);
                }
                if (subLevelPresent[i] == 1) {
                    r.skip(8);
                }
            }
            r.skipUe(); // sps_seq_parameter_set_id
            int chromaFormat = r.readUe();
            if (chromaFormat == 3) {
                r.skip(1); // separate_colour_plane_flag
            }
            int width = r.readUe();
            int height = r.readUe();
            int conformance = r.read(1);
            int left = 0, right = 0, top = 0, bottom = 0;
            if (conformance == 1) {
                left = r.readUe();
                right = r.readUe();
                top = r.readUe();
                bottom = r.readUe();
            }
            int subWidthC = (chromaFormat == 1 || chromaFormat == 2) ? 2 : 1;
            int subHeightC = chromaFormat == 1 ? 2 : 1;
            width -= subWidthC * (left + right);
            height -= subHeightC * (top + bottom);
            return new int[]{width, height};
        }

        private static byte[] unescape(byte[] nal) {
            byte[] out = new byte[nal.length];
            int len = 0;
            for (int i = 0; i < nal.length; i++) {
                if (i + 2 < nal.length && nal[i] == 0 && nal[i + 1] == 0 && nal[i + 2] == 3) {
                    out[len++] = 0;
                    out[len++] = 0;
                    i += 2;
                } else {
                    out[len++] = nal[i];
                }
            }
            byte[] res = new byte[len];
            System.arraycopy(out, 0, res, 0, len);
            return res;
        }
    }

    /** Minimal AAC AudioSpecificConfig reader. */
    private static final class AacConfig {

        private static final int[] RATES = {96000, 88200, 64000, 48000, 44100, 32000,
                24000, 22050, 16000, 12000, 11025, 8000, 7350};

        static int[] parse(byte[] asc) {
            try {
                BitReader r = new BitReader(asc, 0);
                int aot = r.read(5);
                if (aot == 31) {
                    aot = 32 + r.read(6);
                }
                int freqIndex = r.read(4);
                int rate = freqIndex == 15 ? r.read(24) : RATES[freqIndex];
                int channels = r.read(4);
                return new int[]{rate, channels};
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** Small MSB-first bit reader. */
    private static final class BitReader {
        private final byte[] data;
        private int bitPos;

        BitReader(byte[] data, int byteOffset) {
            this.data = data;
            this.bitPos = byteOffset * 8;
        }

        int read(int count) {
            int value = 0;
            for (int i = 0; i < count; i++) {
                int byteIndex = bitPos >> 3;
                if (byteIndex >= data.length) {
                    throw new IllegalStateException("bitstream overrun");
                }
                int bit = (data[byteIndex] >> (7 - (bitPos & 7))) & 1;
                value = (value << 1) | bit;
                bitPos++;
            }
            return value;
        }

        void skip(int count) {
            bitPos += count;
        }

        int readUe() {
            int zeros = 0;
            while (read(1) == 0) {
                zeros++;
                if (zeros > 31) {
                    throw new IllegalStateException("invalid exp-golomb");
                }
            }
            if (zeros == 0) {
                return 0;
            }
            return (1 << zeros) - 1 + read(zeros);
        }

        void skipUe() {
            readUe();
        }
    }
}
