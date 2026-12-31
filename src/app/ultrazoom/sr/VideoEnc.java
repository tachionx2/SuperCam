package app.ultrazoom.sr;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/** Minimal H.264 / MP4 writer fed with ARGB frames. */
final class VideoEnc {
    private final MediaCodec c; private final MediaMuxer m; private final MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
    private final int w, h; private int track = -1; private boolean started; private long lastPts;

    VideoEnc(File out, int w, int h, int fps) throws Exception {
        this.w = w; this.h = h;
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        f.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2000000, w * h * 10)); f.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(1, fps)); f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        c = MediaCodec.createEncoderByType("video/avc"); c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start();
        m = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    void frame(int[] px, long ptsUs) {
        int idx; int guard = 0;
        while ((idx = c.dequeueInputBuffer(20000)) < 0 && guard++ < 500) drain(false);
        if (idx < 0) throw new RuntimeException("encoder stalled");
        Image img = c.getInputImage(idx);
        Image.Plane[] pl = img.getPlanes();
        ByteBuffer yb = pl[0].getBuffer(), ub = pl[1].getBuffer(), vb = pl[2].getBuffer();
        int ys = pl[0].getRowStride(), us = pl[1].getRowStride(), up = pl[1].getPixelStride(), vs = pl[2].getRowStride(), vp = pl[2].getPixelStride();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = px[y * w + x], r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
            yb.put(y * ys + x, (byte) (16 + ((66 * r + 129 * g + 25 * b + 128) >> 8)));
            if ((x & 1) == 0 && (y & 1) == 0) {
                ub.put((y / 2) * us + (x / 2) * up, (byte) (128 + ((-38 * r - 74 * g + 112 * b + 128) >> 8)));
                vb.put((y / 2) * vs + (x / 2) * vp, (byte) (128 + ((112 * r - 94 * g - 18 * b + 128) >> 8)));
            }
        }
        c.queueInputBuffer(idx, 0, w * h * 3 / 2, ptsUs, 0); lastPts = ptsUs;
        drain(false);
    }

    private void drain(boolean eos) {
        int idle = 0;
        for (;;) {
            int o = c.dequeueOutputBuffer(bi, eos ? 20000 : 0);
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!eos || ++idle > 250) return; continue; }
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { if (!started) { track = m.addTrack(c.getOutputFormat()); m.start(); started = true; } continue; }
            if (o < 0) continue;
            ByteBuffer buf = c.getOutputBuffer(o);
            if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) bi.size = 0;
            if (bi.size > 0 && started && buf != null) { buf.position(bi.offset); buf.limit(bi.offset + bi.size); m.writeSampleData(track, buf, bi); }
            c.releaseOutputBuffer(o, false);
            if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
        }
    }

    void finish() {
        try {
            int idx, guard = 0;
            while ((idx = c.dequeueInputBuffer(20000)) < 0 && guard++ < 500) drain(false);
            if (idx >= 0) c.queueInputBuffer(idx, 0, 0, lastPts + 33000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(true);
        } finally {
            try { c.stop(); } catch (Throwable t) { /* ignore */ } c.release();
            try { if (started) m.stop(); } catch (Throwable t) { /* ignore */ } m.release();
        }
    }
}
