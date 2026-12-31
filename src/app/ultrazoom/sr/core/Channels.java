package app.ultrazoom.sr.core;

import java.io.File;
import java.io.IOException;

/** Single colour channels, channel differences (computed in linear light) and alignment of the R and B planes on G. */
public final class Channels {
    public static final String[] NAMES = {"RGB", "R", "G", "B", "R\u2212B", "B\u2212R", "B\u2212G", "G\u2212B", "R\u2212G", "G\u2212R"};
    public static final String[] TAGS = {"", "R", "G", "B", "R-B", "B-R", "B-G", "G-B", "R-G", "G-R"};
    private static final int[] A = {0, 0, 1, 2, 0, 2, 2, 1, 0, 1}, B = {0, -1, -1, -1, 2, 0, 1, 2, 1, 0};
    private static float[] dec, enc;

    private Channels() { }

    private static synchronized void luts() {
        if (dec != null) return;
        float[] d = new float[65536], e = new float[65536];
        for (int i = 0; i < 65536; i++) { d[i] = (float) Math.pow(i / 65535.0, 2.2); e[i] = (float) Math.pow(i / 65535.0, 1 / 2.2); }
        enc = e; dec = d;
    }

    private static int q16(float v) { int i = (int) (v * 65535f + 0.5f); return i < 0 ? 0 : i > 65535 ? 65535 : i; }

    /** Gamma-encoded planes in 0..1; the result is a grey image (all three planes equal). */
    public static void apply(float[][] rgb, int n, int mode) {
        if (mode <= 0 || mode >= NAMES.length) return;
        float[] a = rgb[A[mode]], o0 = rgb[0], o1 = rgb[1], o2 = rgb[2];
        if (B[mode] < 0) { for (int i = 0; i < n; i++) { float v = a[i]; o0[i] = v; o1[i] = v; o2[i] = v; } return; }
        luts(); float[] b = rgb[B[mode]], d = dec, e = enc;
        for (int i = 0; i < n; i++) { float v = d[q16(a[i])] - d[q16(b[i])]; v = v <= 0 ? 0 : e[q16(v)]; o0[i] = v; o1[i] = v; o2[i] = v; }
    }

    /** 8-bit ARGB pixels (live preview, video frames). */
    public static void apply(int[] px, int n, int mode) {
        if (mode <= 0 || mode >= NAMES.length) return;
        int sa = 16 - 8 * A[mode];
        if (B[mode] < 0) { for (int i = 0; i < n; i++) { int v = (px[i] >> sa) & 255; px[i] = 0xFF000000 | v << 16 | v << 8 | v; } return; }
        luts(); int sb = 16 - 8 * B[mode]; float[] d = dec, e = enc;
        for (int i = 0; i < n; i++) {
            float f = d[((px[i] >> sa) & 255) * 257] - d[((px[i] >> sb) & 255) * 257];
            int v = f <= 0 ? 0 : (int) (e[q16(f)] * 255f + 0.5f);
            px[i] = 0xFF000000 | v << 16 | v << 8 | v;
        }
    }

    /** 16-bit RGB working TIFF, in place. */
    public static void applyTiff(File f, int mode) throws IOException {
        if (mode <= 0 || mode >= NAMES.length) return;
        luts(); float[] d = dec, e = enc; int ia = A[mode], ib = B[mode];
        Tiff t = Tiff.openRW(f);
        try {
            int w = t.w, h = t.h, R = 64; short[] buf = new short[R * w * 3];
            for (int y = 0; y < h; y += R) {
                int n = Math.min(R, h - y); short[] b = n == R ? buf : new short[n * w * 3];
                t.readRows(y, n, b);
                for (int i = 0, m = n * w * 3; i < m; i += 3) {
                    int v = b[i + ia] & 0xFFFF;
                    if (ib >= 0) { float x = d[v] - d[b[i + ib] & 0xFFFF]; v = x <= 0 ? 0 : (int) (e[q16(x)] * 65535f + 0.5f); }
                    b[i] = (short) v; b[i + 1] = (short) v; b[i + 2] = (short) v;
                }
                t.writeRows(y, n, b);
            }
        } finally { t.close(); }
    }

    /**
     * Move the R and B planes: p = {R dx, R dy, R radial, B dx, B dy, B radial} in full-resolution pixels (radial = displacement at
     * the image corner, positive = that colour is enlarged). The planes are a tile at (x0,y0) sampled every `step` pixels of a W x H image.
     */
    public static void align(float[][] rgb, final int w, final int h, final int step, final int x0, final int y0, int W, int H, float[] p) {
        final float cx = W * 0.5f, cy = H * 0.5f, hd = (float) Math.max(1.0, Math.hypot(cx, cy));
        for (int c = 0; c < 3; c += 2) {
            final float dx = p[c == 0 ? 0 : 3], dy = p[c == 0 ? 1 : 4], rad = p[c == 0 ? 2 : 5] / hd;
            if (dx == 0 && dy == 0 && rad == 0) continue;
            final float[] src = rgb[c].clone(), dst = rgb[c];
            Par.range(0, h, new Par.Body() {
                public void run(int j) {
                    float Y = y0 + j * step, fy = (Y - dy - rad * (Y - cy) - y0) / step;
                    for (int i = 0; i < w; i++) {
                        float X = x0 + i * step, fx = (X - dx - rad * (X - cx) - x0) / step;
                        dst[j * w + i] = bil(src, w, h, fx, fy);
                    }
                }
            });
        }
    }

    private static float bil(float[] a, int w, int h, float x, float y) {
        if (x < 0) x = 0; else if (x > w - 1.001f) x = w - 1.001f;
        if (y < 0) y = 0; else if (y > h - 1.001f) y = h - 1.001f;
        int ix = (int) x, iy = (int) y; float tx = x - ix, ty = y - iy; int q = iy * w + ix;
        if (ix + 1 >= w || iy + 1 >= h) return a[q];
        return (a[q] * (1 - tx) + a[q + 1] * tx) * (1 - ty) + (a[q + w] * (1 - tx) + a[q + w + 1] * tx) * ty;
    }

    private static float[] grad(float[] a, int w, int h) {
        float[] s = a.clone(), g = new float[w * h]; Align.box(s, w, h, 1, new float[w * h]);
        for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) { int q = y * w + x; g[q] = Math.abs(s[q + 1] - s[q - 1]) + Math.abs(s[q + w] - s[q - w]); }
        return g;
    }

    private static double score(float[] gg, float[] gc, int w, int h, float dx, float dy, float rad) {
        float cx = w * 0.5f, cy = h * 0.5f; int m = 12; double sp = 0, sc = 0;
        for (int y = m; y < h - m; y += 2) {
            float fy = y - dy - rad * (y - cy);
            for (int x = m + (y & 2) / 2; x < w - m; x += 2) {
                float g = gg[y * w + x]; if (g <= 0) continue;
                float v = bil(gc, w, h, x - dx - rad * (x - cx), fy);
                sp += g * v; sc += v * v;
            }
        }
        return sc <= 0 ? 0 : sp / Math.sqrt(sc);
    }

    /**
     * Find the shift and radial scale of R and B that best superimpose their edges on those of G.
     * Returns {R dx, R dy, R radial, B dx, B dy, B radial} in pixels of the given image (radial = at the corner), ready for align().
     */
    public static float[] estimate(float[][] rgb, int w, int h) {
        float[] out = new float[6];
        if (w < 48 || h < 48) return out;
        float[] gg = grad(rgb[1], w, h); float hd = (float) Math.hypot(w * 0.5, h * 0.5), lim = 8f;
        for (int c = 0; c < 3; c += 2) {
            float[] gc = grad(rgb[c], w, h); float[] p = new float[3]; double best = score(gg, gc, w, h, 0, 0, 0), zero = best;
            float[] steps = {2f, 1f, 0.5f, 0.25f, 0.1f, 0.05f};
            for (int si = 0; si < steps.length; si++) {
                for (int it = 0; it < 6; it++) {
                    boolean moved = false;
                    for (int k = 0; k < 3; k++) for (int sg = -1; sg <= 1; sg += 2) {
                        float old = p[k], nv = old + sg * steps[si]; if (Math.abs(nv) > lim) continue;
                        p[k] = nv; double sc = score(gg, gc, w, h, p[0], p[1], p[2] / hd);
                        if (sc > best * 1.00001) { best = sc; moved = true; } else p[k] = old;
                    }
                    if (!moved) break;
                }
            }
            if (best < zero * 1.002) p = new float[3];   // no measurable gain: leave this colour where it is
            System.arraycopy(p, 0, out, c == 0 ? 0 : 3, 3);
        }
        return out;
    }
}
