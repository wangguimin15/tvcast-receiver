package com.tvcast.receiver.miracast;

/** Sink for demuxed H.264 access units (implemented by the MediaCodec renderer). */
public interface VideoSink {
    void onAccessUnit(byte[] data, long ptsUs);

    void onDiscontinuity();

    void release();
}
