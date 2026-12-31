package app.ultrazoom.sr.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Exposure fusion of a bracketed sequence (Mertens-style): frames are registered (histogram-matched, affine),
 * the low-frequency band is fused with a Laplacian pyramid, the detail band with smooth well-exposedness weights.
 */
public final class Hdr {
    private static float[] down(float[] a, int w, int h) {
        int nw = Math.max(1, w / 2), nh = Math.max(1, h / 2); float[] b = new float[nw * nh];
        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
            int x1 = Math.min(w - 1, 2 * x + 1), y1 = Math.min(h - 1, 2 * y + 1);
            b[y * nw + x] = 0.25f * (a[2 * y * w + 2 * x] + a[2 * y * w + x1] + a[y1 * w + 2 * x] + a[y1 * w + x1]);
        }
        return b;
    }

    static float bil(float[] a, int w, int h, float x, float y) {
        if (x < 0) x = 0; else if (x > w - 1) x = w - 1;
        if (y < 0) y = 0; else if (y > h - 1) y = h - 1;
        int ix = (int) x, iy = (int) y; if (ix >= w - 1) ix = Math.max(0, w - 2); if (iy >= h - 1) iy = Math.max(0, h - 2);
        float fx = x - ix, fy = y - iy; int p = iy * w + ix, dx = w > 1 ? 1 : 0, dy = h > 1 ? w : 0;
        float t = a[p] + (a[p + dx] - a[p]) * fx, b = a[p + dy] + (a[p + dy + dx] - a[p + dy]) * fx;
        return t + (b - t) * fy;
    }

    private static float[] up(float[] a, int w, int h, int nw, int nh) {
        float[] o = new float[nw * nh];
        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) o[y * nw + x] = bil(a, w, h, (x + 0.5f) * w / nw - 0.5f, (y + 0.5f) * h / nh - 0.5f);
        return o;
    }

    private static void match(float[] g, float[] ref) { // monotone tone mapping of g onto ref's histogram
        int[] hg = new int[256], hr = new int[256];
        for (float v : g) hg[Math.max(0, Math.min(255, (int) v))]++;
        for (float v : ref) hr[Math.max(0, Math.min(255, (int) v))]++;
        float[] lut = new float[256]; long cg = 0, cr = 0; int j = 0; long n = g.length, m = ref.length;
        for (int i = 0; i < 256; i++) {
            cg += hg[i];
            while (j < 255 && (cr + hr[j]) * n < cg * m) cr += hr[j++];
            lut[i] = j;
        }
        for (int i = 0; i < g.length; i++) g[i] = lut[Math.max(0, Math.min(255, (int) g[i]))];
    }

    public static Stacker.Result run(final Session s, File outTiff, final float strength, final Stacker.Progress pr) throws IOException {
        final int n = s.n; if (n < 2) throw new IOException("HDR needs at least 2 frames");
        final int gw = s.w / 2, gh = s.h / 2, ref = n / 2;
        final float[] refRaw = s.gray(ref);
        final Align.Pyr rp = Align.pyramid(refRaw.clone(), gw, gh);
        final int lv = Math.min(2, rp.n - 1), lw = rp.w[lv], lh = rp.h[lv]; final float F = 2 << lv;
        final float[][] B = new float[n][], W = new float[n][];
        final Align.Flow[] fl = new Align.Flow[n];
        final int[] done = {0};
        Par.range(0, n, Math.min(Par.threads, 3), new Par.Body() {
            public void run(int k) throws Exception {
                float[] raw = k == ref ? refRaw : s.gray(k);
                if (k == ref) { fl[k] = new Align.Flow(); fl[k].nx = 1; fl[k].ny = 1; fl[k].dx = new float[1]; fl[k].dy = new float[1]; }
                else {
                    float[] m = raw.clone(); match(m, refRaw);
                    Align.Pyr mp = Align.pyramid(m, gw, gh);
                    float[] sh = Align.mtbShift(rp, mp);
                    Align.Flow f = Align.align(rp, mp, Align.AFFINE, false, 0, sh[0], sh[1]);
                    // accept the sub-pixel/rotation refinement only if it stays consistent with the exposure-invariant estimate
                    float ci = (f.nx - 1) * 0.5f, cj = (f.ny - 1) * 0.5f, cxv = f.aff[0] + f.aff[1] * ci + f.aff[2] * cj, cyv = f.aff[3] + f.aff[4] * ci + f.aff[5] * cj;
                    boolean ok = Math.abs(cxv - 2 * sh[0]) < 4f && Math.abs(cyv - 2 * sh[1]) < 4f && Math.abs(f.aff[1]) + Math.abs(f.aff[2]) + Math.abs(f.aff[4]) + Math.abs(f.aff[5]) < 1.5f;
                    if (!ok) { f.aff[0] = 2 * sh[0]; f.aff[1] = 0; f.aff[2] = 0; f.aff[3] = 2 * sh[1]; f.aff[4] = 0; f.aff[5] = 0; }
                    fl[k] = f;
                }
                Align.Pyr p = Align.pyramid(raw, gw, gh);
                if (k == ref) B[k] = p.im[lv].clone();
                else {
                    Align.Flow f = fl[k]; float[] b = new float[lw * lh];
                    for (int y = 0; y < lh; y++) for (int x = 0; x < lw; x++) {
                        float X = (x + 0.5f) * F - 0.5f, Y = (y + 0.5f) * F - 0.5f, gi = (X + 0.5f) / Align.NS - 0.5f, gj = (Y + 0.5f) / Align.NS - 0.5f;
                        float u = (X + f.aff[0] + f.aff[1] * gi + f.aff[2] * gj + 0.5f) / F - 0.5f, v = (Y + f.aff[3] + f.aff[4] * gi + f.aff[5] * gj + 0.5f) / F - 0.5f;
                        b[y * lw + x] = u < -0.5f || v < -0.5f || u > lw - 0.5f || v > lh - 0.5f ? Float.NaN : bil(p.im[lv], lw, lh, u, v);
                    }
                    B[k] = b;
                }
                synchronized (done) { done[0]++; pr.on("align", done[0] / (float) n); }
            }
        });
        if (pr.cancelled()) return null;
        // weights: well-exposedness of the local mean
        float[] tmp = new float[lw * lh];
        for (int k = 0; k < n; k++) {
            W[k] = new float[lw * lh];
            for (int i = 0; i < lw * lh; i++) {
                float b = B[k][i];
                if (b != b) { W[k][i] = 0; B[k][i] = B[ref][i]; continue; }
                float d = b / 255f - 0.5f; W[k][i] = (float) Math.exp(-d * d / (2 * 0.2f * 0.2f)) + 1e-4f;
                if (k == ref) W[k][i] += 0.02f;
            }
        }
        float[][] Ws = new float[n][];
        for (int i = 0; i < lw * lh; i++) { float sum = 0; for (int k = 0; k < n; k++) sum += W[k][i]; for (int k = 0; k < n; k++) W[k][i] /= sum; }
        for (int k = 0; k < n; k++) { Ws[k] = W[k].clone(); Align.box(Ws[k], lw, lh, 2, tmp); Align.box(Ws[k], lw, lh, 2, tmp); }
        for (int i = 0; i < lw * lh; i++) { float sum = 0; for (int k = 0; k < n; k++) sum += Ws[k][i]; for (int k = 0; k < n; k++) Ws[k][i] /= sum; }
        // Laplacian-pyramid fusion of the low-frequency band
        int L = 1; { int w = lw, h = lh; while (Math.min(w, h) >= 8 && L < 8) { w /= 2; h /= 2; L++; } }
        int[] pw = new int[L], ph = new int[L]; pw[0] = lw; ph[0] = lh; for (int l = 1; l < L; l++) { pw[l] = Math.max(1, pw[l - 1] / 2); ph[l] = Math.max(1, ph[l - 1] / 2); }
        float[][] acc = new float[L][]; for (int l = 0; l < L; l++) acc[l] = new float[pw[l] * ph[l]];
        for (int k = 0; k < n; k++) {
            float[] g = B[k], wg = W[k];
            for (int l = 0; l < L; l++) {
                if (l == L - 1) { for (int i = 0; i < g.length; i++) acc[l][i] += wg[i] * g[i]; break; }
                float[] gd = down(g, pw[l], ph[l]), gu = up(gd, pw[l + 1], ph[l + 1], pw[l], ph[l]);
                for (int i = 0; i < g.length; i++) acc[l][i] += wg[i] * (g[i] - gu[i]);
                g = gd; wg = down(wg, pw[l], ph[l]);
            }
        }
        float[] fused = acc[L - 1];
        for (int l = L - 2; l >= 0; l--) { float[] u = up(fused, pw[l + 1], ph[l + 1], pw[l], ph[l]); for (int i = 0; i < u.length; i++) u[i] += acc[l][i]; fused = u; }
        final float[] Fl = fused; final float[][] WsF = Ws;
        // full-resolution pass
        final int w = s.w, h = s.h, cw = w / 2, chh = h / 2;
        final byte[][] Yp = new byte[n][], Up = new byte[n][], Vp = new byte[n][];
        for (int k = 0; k < n; k++) {
            RandomAccessFile f = new RandomAccessFile(s.frame(k), "r");
            try { Yp[k] = new byte[w * h]; Up[k] = new byte[cw * chh]; Vp[k] = new byte[cw * chh]; f.readFully(Yp[k]); f.readFully(Up[k]); f.readFully(Vp[k]); } finally { f.close(); }
        }
        final float up = Math.max(1f, Math.min(32f, 3000f / Math.max(s.cropW, s.cropH)));   // digital-zoom crops are enlarged to a usable size
        final int OW = Math.round(s.cropW * up) & ~1, OH = Math.round(s.cropH * up) & ~1;
        final Tiff tiff = Tiff.create(outTiff, OW, OH, Tiff.orientationFor(s.rot));
        final float dg = 1f + 0.35f * strength, sat = 1f + 0.15f * strength;
        try {
            final int BH = 32; final short[] out = new short[BH * OW * 3];
            for (int j0 = 0; j0 < OH; j0 += BH) {
                if (pr.cancelled()) return null;
                final int jb = Math.min(OH, j0 + BH), base = j0;
                Par.range(j0, jb, new Par.Body() {
                    public void run(int j) {
                        float Y = s.cropY + (j + 0.5f) / up - 0.5f, ly = (Y + 0.5f) / F - 0.5f, gj = (Y + 0.5f) / Align.NS - 0.5f;
                        for (int i = 0; i < OW; i++) {
                            float X = s.cropX + (i + 0.5f) / up - 0.5f, lx = (X + 0.5f) / F - 0.5f, gi = (X + 0.5f) / Align.NS - 0.5f;
                            float yv = bil(Fl, lw, lh, lx, ly), uu = 0, vv = 0, ws = 0;
                            for (int k = 0; k < n; k++) {
                                float wk = bil(WsF[k], lw, lh, lx, ly);
                                if (wk < 0.003f) continue;
                                float[] a = fl[k].aff; float u = X, v = Y;
                                if (k != ref) { u += a[0] + a[1] * gi + a[2] * gj; v += a[3] + a[4] * gi + a[5] * gj; }
                                if (u < 0 || v < 0 || u > w - 1.001f || v > h - 1.001f) continue;
                                int iu = (int) u, iv = (int) v; float fu = u - iu, fv = v - iv; int p = iv * w + iu; byte[] yb = Yp[k];
                                float t = (yb[p] & 255) + ((yb[p + 1] & 255) - (yb[p] & 255)) * fu, b = (yb[p + w] & 255) + ((yb[p + w + 1] & 255) - (yb[p + w] & 255)) * fu;
                                yv += wk * dg * (t + (b - t) * fv - bil(B[k], lw, lh, lx, ly));
                                int pc = Math.min(chh - 1, iv / 2) * cw + Math.min(cw - 1, iu / 2);
                                uu += wk * (Up[k][pc] & 255); vv += wk * (Vp[k][pc] & 255); ws += wk;
                            }
                            if (ws > 0) { uu = (uu / ws - 128f) * sat; vv = (vv / ws - 128f) * sat; } else { uu = 0; vv = 0; }
                            int d = ((j - base) * OW + i) * 3;
                            out[d] = c16((yv + 1.402f * vv) / 255f); out[d + 1] = c16((yv - 0.344136f * uu - 0.714136f * vv) / 255f); out[d + 2] = c16((yv + 1.772f * uu) / 255f);
                        }
                    }
                });
                tiff.writeRows(j0, jb - j0, out);
                pr.on("merge", jb / (float) OH);
            }
        } finally { tiff.close(); }
        Stacker.Result r = new Stacker.Result(); r.w = OW; r.h = OH; r.used = n; r.total = n; r.scale = up; r.support = n;
        return r;
    }

    private static short c16(float v) { return (short) (v <= 0f ? 0 : v >= 1f ? 65535 : (int) (v * 65535f + 0.5f)); }
}
