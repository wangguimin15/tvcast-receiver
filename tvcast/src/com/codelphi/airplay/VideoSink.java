package com.codelphi.airplay;

import android.view.Surface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;

/** 视频解码驱动：C 侧 NALU → AvCC→AnnexB 转换 → MediaCodec（csd 惰性配置）→ Surface */
public class VideoSink {

    /** 视频真实分辨率回调（UI 层据此做 letterbox 等比缩放，避免拉伸） */
    public interface VideoSizeListener { void onVideoSize(int width, int height); }

    private static final boolean H265_SUPPORTED = detectH265Support();
    private static volatile VideoSizeListener sizeListener;
    private static volatile int lastWidth, lastHeight;
    private int lastReportedW, lastReportedH;

    public static boolean isH265Supported() { return H265_SUPPORTED; }

    private static boolean detectH265Support() {
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (MediaFormat.MIMETYPE_VIDEO_HEVC.equalsIgnoreCase(type)) return true;
                }
            }
        } catch (Exception e) {
            android.util.Log.w("VideoSink", "HEVC 解码能力检测失败", e);
        }
        return false;
    }

    public static void setVideoSizeListener(VideoSizeListener l) {
        sizeListener = l;
        // 首个会话可能在监听器挂上之前就已知尺寸：立即回放一次，保证能等比缩放
        if (l != null && lastWidth > 0 && lastHeight > 0) {
            l.onVideoSize(lastWidth, lastHeight);
        }
    }

    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(16);
    private MediaCodec codec;
    private Thread thread;
    private volatile boolean running;
    private volatile boolean csdConfigured;
    private Surface surface;
    private boolean h265;
    private final java.util.ArrayDeque<byte[]> pendingFrames = new java.util.ArrayDeque<>();
    private long pendingBytes;
    private static final int PENDING_MAX_FRAMES = 180;
    private static final long PENDING_MAX_BYTES = 8L * 1024 * 1024;
    private long cntPush, cntFed, cntIn, cntOut, lastStatsAt;
    private long cntTryAgain, cntFmt, cntOther, cntOutKey;
    private final int[] typeHist = new int[40];
    private long cntRawAnnexB, cntRawAvcc, cntPendingStored, cntPendingDropped;

    private byte[] vpsNal;  /* H.265：含起始码的 VPS */
    private byte[] spsNal;  /* 含起始码的 SPS */
    private byte[] ppsNal;  /* 含起始码的 PPS */

    public synchronized boolean isRunning() { return running; }

    public static int getLastWidth() { return lastWidth; }

    public static int getLastHeight() { return lastHeight; }

    /** 新会话可能换了分辨率，必须重新通知，否则 letterbox 会用上一场的尺寸 */
    public void resetReportedSize() { lastReportedW = -1; lastReportedH = -1; }

    public synchronized void start(boolean h265, Surface surface) {
        if (this.h265 != h265) clearParameterSets();
        this.h265 = h265;
        this.surface = surface;
        if (running) {
            return;      /* 已在解码，只更新输出 Surface */
        }
        if (!hasParameterSets()) {
            android.util.Log.i("VideoSink", "等待参数集后再启动解码器");
            return;      /* 参数集到达后由 push() 启动 */
        }
        startDecoderLocked();
    }

    /** 用已缓存的参数集启动解码器；调用方需持有锁 */
    private void startDecoderLocked() {
        if (running) return;
        if (codec != null) {
            try { codec.stop(); } catch (Exception ignored) { }
            try { codec.release(); } catch (Exception ignored) { }
            codec = null;
        }
        try {
            csdConfigured = true;
            createCodec();
            running = true;
            thread = new Thread(this::loop, "videosink");
            thread.start();
            android.util.Log.i("VideoSink", "解码器已启动（csd+surface 就绪）");
            /* 关键：解码器可能是在 start()（surface 就绪）里启动的，此时 push() 的
               重放分支根本没机会执行，缓存的 IDR 会永远留在队列外 → out=0。 */
            if (!pendingFrames.isEmpty()) {
                android.util.Log.i("VideoSink", "重放缓存 " + pendingFrames.size() + " 帧 / " + pendingBytes + "B");
                while (!pendingFrames.isEmpty()) {
                    queue.offer(pendingFrames.pollFirst());
                    cntPush++;
                }
                pendingBytes = 0;
            }
        } catch (Exception e) {
            running = false;
            android.util.Log.e("VideoSink", "启动失败", e);
        }
    }

    /** 把解码输出切到新的 Surface（不重启解码器，避免丢参数集/关键帧）。 */
    public synchronized void switchSurface(android.view.Surface target) {
        if (target == null) {
            return;
        }
        this.surface = target;
        try {
            if (codec != null && running) {
                codec.setOutputSurface(target);
                android.util.Log.i("VideoSink", "输出 Surface 已切换");
                return;
            }
        } catch (Exception e) {
            android.util.Log.w("VideoSink", "setOutputSurface 失败，改为重启解码器", e);
        }
        start(h265, target);
    }

    private void clearParameterSets() {
        vpsNal = null;
        spsNal = null;
        ppsNal = null;
        csdConfigured = false;
    }

    private byte[] joinParameterSets() {
        byte[] csd = new byte[vpsNal.length + spsNal.length + ppsNal.length];
        System.arraycopy(vpsNal, 0, csd, 0, vpsNal.length);
        System.arraycopy(spsNal, 0, csd, vpsNal.length, spsNal.length);
        System.arraycopy(ppsNal, 0, csd, vpsNal.length + spsNal.length, ppsNal.length);
        return csd;
    }


    /** MTK 等 OMX 解码器要求 csd 是 AVCC 形式（不带 00 00 00 01 起始码） */
    private static byte[] stripStartCode(byte[] nal) {
        if (nal == null) return null;
        int i = 0;
        while (i + 3 < nal.length && nal[i] == 0) i++;
        if (i + 1 < nal.length && nal[i] == 1) return java.util.Arrays.copyOfRange(nal, i + 1, nal.length);
        return nal;
    }

    private void createCodec() throws Exception {
        String mime = h265 ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, 1920, 1080);
        if (csdConfigured) {
            if (h265) {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(stripStartCode(joinParameterSets())));
            } else {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(stripStartCode(spsNal).clone()));
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(stripStartCode(ppsNal).clone()));
            }
        }
        codec = MediaCodec.createDecoderByType(mime);
        codec.configure(fmt, surface, null, 0);
        /* 现在只在 csd + Surface 都就绪后才创建解码器，可以直接绑定 Surface；
           用 null 配置会进入 ByteBuffer 输出模式，之后 setOutputSurface 会抛
           IllegalStateException（codec was not configured for an output surface）。 */
        codec.start();
        byte[] csd0 = null;
        try {
            java.nio.ByteBuffer bb = fmt.getByteBuffer("csd-0");
            if (bb != null) { csd0 = new byte[bb.remaining()]; bb.get(csd0); }
        } catch (Exception ignored) { }
        logCsdBuf(fmt, "csd-0");
        logCsdBuf(fmt, "csd-1");
    }

    private void logCsdBuf(MediaFormat fmt, String key) {
        logCsdBuf(fmt, key, key);
    }

    private void logCsdBuf(MediaFormat fmt, String key, String label) {
        try {
            java.nio.ByteBuffer bb = fmt.getByteBuffer(key);
            if (bb == null) {
                android.util.Log.i("VideoSink", label + " absent");
                return;
            }
            byte[] b = new byte[bb.remaining()];
            bb.get(b);
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(16, b.length); i++) hex.append(String.format("%02x", b[i]));
            android.util.Log.i("VideoSink", label + " len=" + b.length + " hex=" + hex);
        } catch (Exception e) {
            android.util.Log.w("VideoSink", label + " read failed", e);
        }
    }

    private void reconfigureWithCsd() {
        csdConfigured = true;
        running = false;
        queue.clear();
        if (thread != null) { thread.interrupt(); try { thread.join(500); } catch (InterruptedException ignored) { } thread = null; }
        if (codec != null) { try { codec.stop(); codec.release(); } catch (Exception ignored) { } codec = null; }
        try {
            createCodec();
            running = true;
            thread = new Thread(this::loop, "videosink");
            thread.start();
            android.util.Log.i("VideoSink", "已用 csd 重配置解码器");
        } catch (Exception e) {
            running = false;
            android.util.Log.e("VideoSink", "csd 重配置失败", e);
        }
    }

    public synchronized void push(byte[] nal, boolean h265) {
        long tEnter = System.nanoTime();
        if (this.h265 != h265) {
            clearParameterSets();
            this.h265 = h265;
        }
        boolean wasAnnexB = nal.length >= 4 && nal[0] == 0 && nal[1] == 0 && nal[2] == 0 && nal[3] == 1;
        byte[] annexb = avccToAnnexB(nal);
        if (wasAnnexB) cntRawAnnexB++; else cntRawAvcc++;
        if (cntRawAnnexB + cntRawAvcc <= 5) {
        }
        countTypes(annexb);
        try { AirPlayService.onVideoData(); } catch (Throwable ignored) { }
        int beforeSps = spsNal == null ? 0 : 1;
        extractParameterSets(annexb);
        if (beforeSps == 0 && spsNal != null) {
            android.util.Log.i("VideoSink", "SPS captured len=" + spsNal.length + " head=" + headHex(spsNal, 6));
        }
        if (ppsNal != null && ppsNal.length > 0 && ppsNal.length <= 8 && cntRawAnnexB + cntRawAvcc <= 5) {
            android.util.Log.i("VideoSink", "PPS suspicious len=" + ppsNal.length + " head=" + headHex(ppsNal, 6));
        }

        if (surface == null) {
        }
        if (!running) {
            /* buffer the full GOP until the decoder is ready */
            boolean key = isKeyFrame(annexb);
            if (key) {
                pendingFrames.clear();
                pendingBytes = 0;
            }
            if (!pendingFrames.isEmpty() || key) {
                pendingFrames.addLast(annexb);
                cntPendingStored++;
                if (cntPendingStored <= 5) {
                }
                pendingBytes += annexb.length;
                while (pendingFrames.size() > PENDING_MAX_FRAMES || pendingBytes > PENDING_MAX_BYTES) {
                    byte[] dropped = pendingFrames.pollFirst();
                    if (dropped != null) pendingBytes -= dropped.length;
                }
            }
            /* Surface 已就绪但参数集是本次会话新到的：此时需要在这里启动解码器，
               否则退出再手动重连后参数集被清空，surface 路径启动不了，表现就是连上但黑屏 */
            if (hasParameterSets() && surface != null && surface.isValid()) {
                startDecoderLocked();
            }
            if (!running) {
                return;
            }
            android.util.Log.i("VideoSink", "重放缓存 " + pendingFrames.size() + " 帧 / " + pendingBytes + "B");
            while (!pendingFrames.isEmpty()) {
                queue.offer(pendingFrames.pollFirst());
                cntPush++;
            }
            pendingBytes = 0;
            diagPush(tEnter);
            return;
        }
        queue.offer(annexb);
        cntPush++;
        diagPush(tEnter);
    }


    private void diagPush(long tEnter) {
        long waitMs = (System.nanoTime() - tEnter) / 1000000L;
        if (cntPush <= 5 || cntPush % 60 == 0 || waitMs > 50) {
        }
    }

    /** 判断 Annex-B 码流里是否含 IDR（H.264 type5 / H.265 19、20） */
    private static String headHex(byte[] b, int n) {
        if (b == null) return "-";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) sb.append(String.format("%02x", b[i]));
        return sb.toString();
    }

    /** 统计 Annex-B 码流里各 NAL 类型数量，用于确认 IDR 是否存在 */
    private void countTypes(byte[] b) {
        int i = 0;
        while (i < b.length - 4) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) {
                int header = b[i + 4] & 0xff;
                int type = h265 ? ((header >> 1) & 0x3f) : (header & 0x1f);
                if (type >= 0 && type < typeHist.length) typeHist[type]++;
                i += 4;
            } else {
                i++;
            }
        }
    }

    private boolean isKeyFrame(byte[] b) {
        int i = 0;
        while (i < b.length - 4) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) {
                int header = b[i + 4] & 0xff;
                int type = h265 ? ((header >> 1) & 0x3f) : (header & 0x1f);
                if (h265 ? (type == 19 || type == 20) : (type == 5)) {
                    return true;
                }
                i += 4;
            } else {
                i++;
            }
        }
        return false;
    }

    private boolean hasParameterSets() {
        return spsNal != null && ppsNal != null && (!h265 || vpsNal != null);
    }

    /** H.264 提取 SPS/PPS；H.265 提取 VPS/SPS/PPS（均含起始码） */
    private void extractParameterSets(byte[] b) {
        int i = 0;
        while (i < b.length - 4) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) {
                int next = findNextStartCode(b, i + 4);
                int nalEnd = next < 0 ? b.length : next;
                saveParameterSet(b[i + 4] & 0xff, b, i, nalEnd);
                i = i + 4;
            } else {
                i++;
            }
        }
    }

    private void saveParameterSet(int header, byte[] b, int from, int to) {
        int type;
        int vpsType = -1;
        int spsType = 7;
        int ppsType = 8;
        if (h265) {
            type = (header >> 1) & 0x3f;
            vpsType = 32;
            spsType = 33;
            ppsType = 34;
        } else {
            type = header & 0x1f;
        }
        if (type == vpsType && vpsNal == null) vpsNal = slice(b, from, to);
        if (type == spsType && spsNal == null) spsNal = slice(b, from, to);
        if (type == ppsType && ppsNal == null) ppsNal = slice(b, from, to);
    }

    private static int findNextStartCode(byte[] b, int from) {
        for (int i = from; i < b.length - 3; i++)
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 0 && b[i + 3] == 1) return i;
        return -1;
    }

    private static byte[] slice(byte[] b, int from, int to) {
        byte[] r = new byte[to - from];
        System.arraycopy(b, from, r, 0, r.length);
        return r;
    }

    /** AvCC（4 字节大端长度前缀）转 Annex-B；UxPlay 已转换的 Annex-B 输入原样返回 */
    private static byte[] avccToAnnexB(byte[] avcc) {
        if (avcc.length >= 4 && avcc[0] == 0 && avcc[1] == 0 && avcc[2] == 0 && avcc[3] == 1) return avcc;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(avcc.length + 16);
        java.nio.ByteBuffer wrap = java.nio.ByteBuffer.wrap(avcc);
        byte[] sc = {0, 0, 0, 1};
        while (wrap.remaining() >= 4) {
            int len = wrap.getInt();
            if (len <= 0 || len > wrap.remaining()) return avcc;  /* 已是 Annex-B 或格式异常 */
            out.write(sc, 0, 4);
            byte[] nal = new byte[len];
            wrap.get(nal);
            out.write(nal, 0, len);
        }
        return out.toByteArray();
    }

    public synchronized void stop() {
        running = false;
        /* 同编码的参数集刻意保留：Surface 重建后带缓存 csd 启动可立即出画 */
        WorkerThread.stop(thread);
        thread = null;
        if (codec != null) { codec.stop(); codec.release(); codec = null; }
        queue.clear();
    }

    private void diagSize(String where) {
    }

    public synchronized void endSession() {
        stop();
        clearParameterSets();
        resetReportedSize();
        diagSize("endSession");
    }

    public synchronized void clearSurface() {
        surface = null;
    }

    /** 从输出格式解析实际显示尺寸：优先 crop 裁剪框（硬解常带对齐 padding），否则退回 width/height */
    private static int[] displaySizeOf(MediaFormat f) {
        int w = -1, h = -1;
        try {
            if (f.containsKey("crop-right") && f.containsKey("crop-left"))
                w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1;
            else if (f.containsKey("width")) w = f.getInteger("width");
            if (f.containsKey("crop-bottom") && f.containsKey("crop-top"))
                h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1;
            else if (f.containsKey("height")) h = f.getInteger("height");
        } catch (Exception ignored) { }
        return new int[]{w, h};
    }

    /** 分辨率没变化不重复通知；iPhone 横竖屏切换、iPad 接入都会带新分辨率进来 */
    private void reportVideoSize(int w, int h) {
        diagSize("report(" + w + "x" + h + ")");
        if (w <= 0 || h <= 0) return;
        if (w == lastReportedW && h == lastReportedH) return;
        lastReportedW = w;
        lastReportedH = h;
        lastWidth = w;
        lastHeight = h;
        VideoSizeListener l = sizeListener;
        if (l != null) l.onVideoSize(w, h);
    }

    /** 热循环：按 FIFO 喂入一帧后榨干输出；输入缓冲不可用时保留 pending，绝不重新排队乱序 */
    private void loop() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); } catch (Exception ignored) { }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] pending = null;
        long ts = 0;
        while (running) {
            try {
                boolean fed = false;
                if (pending == null) pending = queue.poll();
                if (pending != null) {
                    int inIdx = codec.dequeueInputBuffer(0);
                    if (inIdx >= 0) {
                        cntIn++;
                        ByteBuffer in = codec.getInputBuffer(inIdx);
                        in.clear();
                        in.put(pending);
                        int flags = isKeyFrame(pending) ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        if (cntFed < 3) {
                            StringBuilder h = new StringBuilder();
                            for (int k = 0; k < Math.min(8, pending.length); k++) h.append(String.format("%02x", pending[k]));
                        }
                        codec.queueInputBuffer(inIdx, 0, pending.length, ts += 33367, flags);
                        cntFed++;
                        pending = null;
                        fed = true;
                    }
                }
                /* 榨干全部输出 */
                boolean got = false;
                while (running) {
                    int outIdx = codec.dequeueOutputBuffer(info, fed ? 0 : 10000);
                    if (outIdx >= 0) {
                        cntOut++;
                        if (cntOut == 1) android.util.Log.i("VideoSink", "首帧解码完成");
                        if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) cntOutKey++;
                        codec.releaseOutputBuffer(outIdx, true);
                        got = true;
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        cntTryAgain++;
                        if (!fed) Thread.sleep(10);
                        break;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    cntFmt++;
                    android.util.Log.i("VideoSink", "INFO_OUTPUT_FORMAT_CHANGED #" + cntOut);
                        MediaFormat f = codec.getOutputFormat();
                        int[] disp = displaySizeOf(f);
                        android.util.Log.i("VideoSink", "格式: " + f + " → 显示 " + disp[0] + "x" + disp[1]);
                        reportVideoSize(disp[0], disp[1]);
                    } else {
                        cntOther++;
                        if (cntOther <= 3) {
                            android.util.Log.i("VideoSink", "dequeueOutputBuffer code=" + outIdx);
                        }
                        break;
                    }
                }
                long now = System.currentTimeMillis();
                if (now - lastStatsAt >= 2000) {
                    lastStatsAt = now;
                }
                if (!fed && !got) Thread.sleep(10);   /* 空闲降温 */
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (running) android.util.Log.e("VideoSink", "解码异常", e);
            }
        }
    }
}
