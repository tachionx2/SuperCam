package app.ultrazoom.sr.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Minimal baseline TIFF: 16-bit RGB, uncompressed, single strip, little-endian. */
public final class Tiff {
    public static final int DATA_OFFSET = 256;
    public int w, h, orientation = 1;
    private RandomAccessFile f;
    private byte[] rowBuf;

    public static int orientationFor(int rot) { return rot == 90 ? 6 : rot == 180 ? 3 : rot == 270 ? 8 : 1; }
    public static int rotFor(int orientation) { return orientation == 6 ? 90 : orientation == 3 ? 180 : orientation == 8 ? 270 : 0; }

    public static Tiff create(File file, int w, int h, int orientation) throws IOException {
        Tiff t = new Tiff();
        t.w = w; t.h = h; t.orientation = orientation;
        t.f = new RandomAccessFile(file, "rw");
        t.f.setLength(0);
        ByteBuffer b = ByteBuffer.allocate(DATA_OFFSET).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        int n = 11;
        b.putShort((short) n);
        int bps = 8 + 2 + n * 12 + 4;
        long bytes = (long) w * h * 6;
        ent(b, 256, 4, 1, w); ent(b, 257, 4, 1, h); ent(b, 258, 3, 3, bps); ent(b, 259, 3, 1, 1);
        ent(b, 262, 3, 1, 2); ent(b, 273, 4, 1, DATA_OFFSET); ent(b, 274, 3, 1, orientation); ent(b, 277, 3, 1, 3);
        ent(b, 278, 4, 1, h); ent(b, 279, 4, 1, (int) bytes); ent(b, 284, 3, 1, 1);
        b.putInt(0);
        b.putShort((short) 16).putShort((short) 16).putShort((short) 16);
        t.f.write(b.array());
        t.f.setLength(DATA_OFFSET + bytes);
        return t;
    }

    private static void ent(ByteBuffer b, int tag, int type, int cnt, int val) {
        b.putShort((short) tag).putShort((short) type).putInt(cnt);
        if (type == 3 && cnt == 1) { b.putShort((short) val).putShort((short) 0); } else b.putInt(val);
    }

    public static Tiff open(File file) throws IOException { return open(file, "r"); }

    public static Tiff openRW(File file) throws IOException { return open(file, "rw"); }

    private static Tiff open(File file, String mode) throws IOException {
        Tiff t = new Tiff();
        t.f = new RandomAccessFile(file, mode);
        byte[] hd = new byte[DATA_OFFSET];
        t.f.readFully(hd);
        ByteBuffer b = ByteBuffer.wrap(hd).order(ByteOrder.LITTLE_ENDIAN);
        if (b.get(0) != 'I' || b.getShort(2) != 42) throw new IOException("not an UltraZoom TIFF");
        int off = b.getInt(4), n = b.getShort(off) & 0xFFFF;
        int bits = 0, dataOff = 0;
        for (int i = 0; i < n; i++) {
            int p = off + 2 + i * 12, tag = b.getShort(p) & 0xFFFF, type = b.getShort(p + 2) & 0xFFFF;
            int val = type == 3 ? (b.getShort(p + 8) & 0xFFFF) : b.getInt(p + 8);
            if (tag == 256) t.w = val; else if (tag == 257) t.h = val; else if (tag == 274) t.orientation = val;
            else if (tag == 273) dataOff = val; else if (tag == 258) bits = b.getInt(p + 4) == 3 ? (b.getShort(b.getInt(p + 8)) & 0xFFFF) : val;
        }
        if (bits != 16 || dataOff != DATA_OFFSET) throw new IOException("unsupported TIFF layout");
        return t;
    }

    /** Write rows from 16-bit interleaved RGB samples. */
    public synchronized void writeRows(int y0, int rows, short[] rgb) throws IOException {
        int len = rows * w * 6;
        if (rowBuf == null || rowBuf.length < len) rowBuf = new byte[len];
        ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(rgb, 0, rows * w * 3);
        f.seek(DATA_OFFSET + (long) y0 * w * 6);
        f.write(rowBuf, 0, len);
    }

    public synchronized void writeRowsAt(int y0, int rows, short[] rgb, int off) throws IOException {
        int len = rows * w * 6;
        if (rowBuf == null || rowBuf.length < len) rowBuf = new byte[len];
        ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(rgb, off, rows * w * 3);
        f.seek(DATA_OFFSET + (long) y0 * w * 6);
        f.write(rowBuf, 0, len);
    }

    /** Read full rows as 16-bit interleaved RGB samples. */
    public synchronized void readRows(int y0, int rows, short[] rgb) throws IOException {
        int len = rows * w * 6;
        if (rowBuf == null || rowBuf.length < len) rowBuf = new byte[len];
        f.seek(DATA_OFFSET + (long) y0 * w * 6);
        f.readFully(rowBuf, 0, len);
        ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rgb, 0, rows * w * 3);
    }

    /** Read a region, sub-sampled by `step`, into float RGB planes scaled 0..1. Returns {r,g,b}. */
    public synchronized float[][] read(int x0, int y0, int rw, int rh, int step) throws IOException {
        int ow = (rw + step - 1) / step, oh = (rh + step - 1) / step;
        float[][] o = new float[3][ow * oh];
        byte[] b = new byte[rw * 6];
        for (int j = 0; j < oh; j++) {
            f.seek(DATA_OFFSET + ((long) (y0 + j * step) * w + x0) * 6);
            f.readFully(b);
            for (int i = 0; i < ow; i++) {
                int p = i * step * 6;
                o[0][j * ow + i] = ((b[p] & 255) | (b[p + 1] & 255) << 8) * (1f / 65535f);
                o[1][j * ow + i] = ((b[p + 2] & 255) | (b[p + 3] & 255) << 8) * (1f / 65535f);
                o[2][j * ow + i] = ((b[p + 4] & 255) | (b[p + 5] & 255) << 8) * (1f / 65535f);
            }
        }
        return o;
    }

    /** Catmull-Rom enlargement of a (small) TIFF into a new file. */
    public static void resize(File src, File dst, final int ow, final int oh) throws IOException {
        Tiff a = open(src);
        final int w = a.w, h = a.h; final short[] in = new short[w * h * 3];
        try { for (int y = 0; y < h; y += 256) { int n = Math.min(256, h - y); short[] b = new short[n * w * 3]; a.readRows(y, n, b); System.arraycopy(b, 0, in, y * w * 3, n * w * 3); } } finally { a.close(); }
        final Tiff o = create(dst, ow, oh, a.orientation);
        try {
            final int B = 32; final short[] out = new short[B * ow * 3];
            final float sx = w / (float) ow, sy = h / (float) oh;
            for (int y0 = 0; y0 < oh; y0 += B) {
                final int base = y0, n = Math.min(B, oh - y0);
                Par.range(y0, y0 + n, new Par.Body() {
                    public void run(int y) {
                        float fy = (y + 0.5f) * sy - 0.5f; int iy = (int) Math.floor(fy); float ty = fy - iy; float[] wy = cr(ty), wx;
                        for (int x = 0; x < ow; x++) {
                            float fx = (x + 0.5f) * sx - 0.5f; int ix = (int) Math.floor(fx); wx = cr(fx - ix);
                            float r = 0, g = 0, b = 0;
                            for (int m = 0; m < 4; m++) {
                                int yy = iy - 1 + m; yy = yy < 0 ? 0 : yy >= h ? h - 1 : yy; float rr = 0, gg = 0, bb = 0;
                                for (int k = 0; k < 4; k++) { int xx = ix - 1 + k; xx = xx < 0 ? 0 : xx >= w ? w - 1 : xx; int q = (yy * w + xx) * 3; rr += wx[k] * (in[q] & 0xFFFF); gg += wx[k] * (in[q + 1] & 0xFFFF); bb += wx[k] * (in[q + 2] & 0xFFFF); }
                                r += wy[m] * rr; g += wy[m] * gg; b += wy[m] * bb;
                            }
                            int d = ((y - base) * ow + x) * 3;
                            out[d] = (short) (r <= 0 ? 0 : r >= 65535f ? 65535 : (int) (r + 0.5f)); out[d + 1] = (short) (g <= 0 ? 0 : g >= 65535f ? 65535 : (int) (g + 0.5f)); out[d + 2] = (short) (b <= 0 ? 0 : b >= 65535f ? 65535 : (int) (b + 0.5f));
                        }
                    }
                });
                o.writeRows(y0, n, out);
            }
        } finally { o.close(); }
    }

    private static float[] cr(float t) {
        float t2 = t * t, t3 = t2 * t;
        return new float[]{-0.5f * t3 + t2 - 0.5f * t, 1.5f * t3 - 2.5f * t2 + 1f, -1.5f * t3 + 2f * t2 + 0.5f * t, 0.5f * t3 - 0.5f * t2};
    }

    public void close() { try { if (f != null) f.close(); } catch (IOException e) { /* ignore */ } f = null; }
}
