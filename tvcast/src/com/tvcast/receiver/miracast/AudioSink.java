package com.tvcast.receiver.miracast;

/** Sink for demuxed Miracast audio PES payloads. */
public interface AudioSink {
    void onAudioPes(TsDemuxer.AudioCodec codec, byte[] data);

    void onDiscontinuity();

    void release();
}
