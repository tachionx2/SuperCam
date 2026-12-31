package app.ultrazoom.sr.core;

import java.util.Arrays;

/**
 * Sub-pixel frame registration: global coarse search + pyramidal Lucas-Kanade on a regular node grid
 * (inverse-compositional, translation per node), confidence-weighted regularisation and affine model fit.
 * All images here are the half-resolution luminance proxies (level 0); output flow is in full-res pixels.
 */
public final class Align {
    public static final int S = 16;          // node spacing at level 0
    public static final int NS = 2 * S;      // node spacing in full-res pixels
    public static final int LOCAL = 0, AFFINE = 1, SMOOTH = 2;
    private static final int W = 7;          // LK half window

    public static final class Pyr {
        public int n; public int[] w, h; public float[][] im;
    }

    public static final class Flow {
        public int nx, ny;
        public float[] dx, dy, conf;          // full-res pixel displacement ref -> frame
        public float[] aff = new float[6];    // dx = a0 + a1*i + a2*j ; dy = a3 + a4*i + a5*j (node indices)
        public float residual;                // mean abs residual after alignment (grey levels)
    }

    public static Pyr pyramid(float[] g, int w, int h) {
        Pyr p = new Pyr();
        p.w = new int[8]; p.h = new int[8]; p.im = new float[8][];
        p.w[0] = w; p.h[0] = h; p.im[0] = g; p.n = 1;
        if (w >= 3 && h >= 3) { // binomial pre-filter: suppresses aliasing that would bias the sub-pixel estimate
            float[] t = new float[w * h];
            for (int y = 0; y < h; y++) { int o = y * w; t[o] = g[o]; t[o + w - 1] = g[o + w - 1];
                for (int x = 1; x < w - 1; x++) t[o + x] = 0.25f * (g[o + x - 1] + g[o + x + 1]) + 0.5f * g[o + x]; }
            for (int y = 1; y < h - 1; y++) { int o = y * w;
                for (int x = 0; x < w; x++) g[o + x] = 0.25f * (t[o + x - w] + t[o + x + w]) + 0.5f * t[o + x]; }
        }
        while (p.n < 8 && Math.min(p.w[p.n - 1], p.h[p.n - 1]) >= 80) {
            int l = p.n, pw = p.w[l - 1], nw = pw / 2, nh = p.h[l - 1] / 2;
            float[] a = p.im[l - 1], b = new float[nw * nh];
            for (int y = 0; y < nh; y++) {
                int o = y * nw, q = 2 * y * pw;
                for (int x = 0; x < nw; x++, q += 2) b[o + x] = (a[q] + a[q + 1] + a[q + pw] + a[q + pw + 1]) * 0.25f;
            }
            p.w[l] = nw; p.h[l] = nh; p.im[l] = b; p.n++;
        }
        return p;
    }

    /** Exhaustive translation search on the coarsest level. Returns {dx,dy} in level-0 pixels. */
    static float[] global(Pyr r, Pyr c) {
        int l = r.n - 1, w = r.w[l], h = r.h[l];
        float[] a = r.im[l], b = c.im[l];
        int R = Math.max(3, Math.min(24, Math.min(w, h) / 3));
        double best = Double.MAX_VALUE; int bx = 0, by = 0;
        double ma = 0, mb = 0;
        for (int i = 0; i < w * h; i++) { ma += a[i]; mb += b[i]; }
        float off = (float) ((mb - ma) / (w * h));
        for (int dy = -R; dy <= R; dy++) for (int dx = -R; dx <= R; dx++) {
            int x0 = Math.max(0, -dx), x1 = Math.min(w, w - dx), y0 = Math.max(0, -dy), y1 = Math.min(h, h - dy);
            double s = 0;
            for (int y = y0; y < y1; y++) {
                int o = y * w, q = (y + dy) * w + dx;
                for (int x = x0; x < x1; x++) s += Math.abs(b[q + x] - a[o + x] - off);
            }
            s = s / ((double) (x1 - x0) * (y1 - y0)) * (1.0 + 0.002 * (Math.abs(dx) + Math.abs(dy)));
            if (s < best) { best = s; bx = dx; by = dy; }
        }
        return new float[]{bx * (float) (1 << l), by * (float) (1 << l)};
    }

    public static Flow align(Pyr r, Pyr c, int mode, boolean coarseSearch) { return align(r, c, mode, coarseSearch, 0, 0f, 0f); }

    /** minLevel: finest pyramid level used (>0 when the frames differ in blur); ix,iy: initial shift in level-0 pixels. */
    public static Flow align(Pyr r, Pyr c, int mode, boolean coarseSearch, int minLevel, float ix, float iy) {
        final int w0 = r.w[0], h0 = r.h[0];
        Flow f = new Flow();
        f.nx = Math.max(1, (w0 + S / 2) / S); f.ny = Math.max(1, (h0 + S / 2) / S);
        int nn = f.nx * f.ny;
        float[] fx = new float[nn], fy = new float[nn], cf = new float[nn];
        if (coarseSearch) { float[] g = global(r, c); Arrays.fill(fx, g[0]); Arrays.fill(fy, g[1]); }
        else { Arrays.fill(fx, ix); Arrays.fill(fy, iy); }
        minLevel = Math.max(0, Math.min(r.n - 1, minLevel));
        float[] tx = new float[(2 * W + 1) * (2 * W + 1)], ty = new float[tx.length];
        for (int l = r.n - 1; l >= minLevel; l--) {
            final int w = r.w[l], h = r.h[l];
            final float[] T = r.im[l], I = c.im[l];
            final float sc = 1f / (1 << l);
            int iters = l == minLevel ? 5 : 3;
            final int nq = Math.max(1, (1 << l) / 4); // coarse levels: neighbouring nodes share almost the same window
            for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int k = j * f.nx + i;
                if (i % nq != 0 || j % nq != 0) continue;
                int xc = Math.round(((i + 0.5f) * S - 0.5f) * sc), yc = Math.round(((j + 0.5f) * S - 0.5f) * sc);
                int x0 = Math.max(1, xc - W), x1 = Math.min(w - 2, xc + W), y0 = Math.max(1, yc - W), y1 = Math.min(h - 2, yc + W);
                if (x1 - x0 < 4 || y1 - y0 < 4) { cf[k] = 0; continue; }
                int ww = x1 - x0 + 1;
                float gxx = 0, gxy = 0, gyy = 0;
                for (int y = y0; y <= y1; y++) {
                    int o = y * w;
                    for (int x = x0; x <= x1; x++) {
                        float a = (T[o + x + 1] - T[o + x - 1]) * 0.5f, b = (T[o + x + w] - T[o + x - w]) * 0.5f;
                        int q = (y - y0) * ww + (x - x0);
                        tx[q] = a; ty[q] = b; gxx += a * a; gxy += a * b; gyy += b * b;
                    }
                }
                int np = ww * (y1 - y0 + 1);
                float tr = gxx + gyy, det = gxx * gyy - gxy * gxy;
                float lmin = 0.5f * (tr - (float) Math.sqrt(Math.max(0f, tr * tr - 4 * det))) / np;
                cf[k] = lmin / (lmin + 2.0f);
                if (lmin < 0.15f || det <= 1e-6f) continue;
                // Tikhonov-damped normal equations: poorly determined directions (aperture problem) stay near the prior
                gxx += 1.0f * np; gyy += 1.0f * np; det = gxx * gyy - gxy * gxy;
                float dx = fx[k] * sc, dy = fy[k] * sc, idet = 1f / det;
                for (int it = 0; it < iters; it++) {
                    float bx = 0, by = 0;
                    for (int y = y0; y <= y1; y++) {
                        float v = y + dy; int iv = (int) Math.floor(v); float fv = v - iv;
                        if (iv < 0 || iv >= h - 1) continue;
                        int o = y * w, oi = iv * w;
                        for (int x = x0; x <= x1; x++) {
                            float u = x + dx; int iu = (int) Math.floor(u);
                            if (iu < 0 || iu >= w - 1) continue;
                            float fu = u - iu; int p = oi + iu;
                            float top = I[p] + (I[p + 1] - I[p]) * fu, bot = I[p + w] + (I[p + w + 1] - I[p + w]) * fu;
                            float e = top + (bot - top) * fv - T[o + x];
                            int q = (y - y0) * ww + (x - x0);
                            bx += tx[q] * e; by += ty[q] * e;
                        }
                    }
                    float ux = -(gyy * bx - gxy * by) * idet, uy = -(gxx * by - gxy * bx) * idet;
                    float m = Math.max(Math.abs(ux), Math.abs(uy));
                    if (m > 2f) { ux *= 2f / m; uy *= 2f / m; }
                    dx += ux; dy += uy;
                    if (m < 0.01f) break;
                }
                fx[k] = dx / sc; fy[k] = dy / sc;
            }
            if (nq > 1) for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int src = (j - j % nq) * f.nx + (i - i % nq), k = j * f.nx + i;
                fx[k] = fx[src]; fy[k] = fy[src]; cf[k] = cf[src];
            }
            smooth(fx, fy, cf, f.nx, f.ny, l == 0 ? 0.25f : 0.6f);
            // pull weakly textured nodes onto the robust affine model of this level
            fitAffine(fx, fy, cf, f.nx, f.ny, f.aff);
            for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int k = j * f.nx + i; float t = Math.min(1f, cf[k] / 0.5f);
                float ax = f.aff[0] + f.aff[1] * i + f.aff[2] * j, ay = f.aff[3] + f.aff[4] * i + f.aff[5] * j;
                fx[k] = ax + (fx[k] - ax) * t; fy[k] = ay + (fy[k] - ay) * t;
            }
        }
        // affine fit (robust, confidence weighted)
        fitAffine(fx, fy, cf, f.nx, f.ny, f.aff);
        if (mode == AFFINE) {
            for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int k = j * f.nx + i;
                fx[k] = f.aff[0] + f.aff[1] * i + f.aff[2] * j; fy[k] = f.aff[3] + f.aff[4] * i + f.aff[5] * j;
            }
        } else {
            float[] rx = new float[nn], ry = new float[nn];
            for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int k = j * f.nx + i;
                rx[k] = fx[k] - (f.aff[0] + f.aff[1] * i + f.aff[2] * j); ry[k] = fy[k] - (f.aff[3] + f.aff[4] * i + f.aff[5] * j);
                if (cf[k] < 0.05f) { rx[k] = 0; ry[k] = 0; }
            }
            if (mode == SMOOTH) { // static scenes: keep only the slowly varying, consensus part of the non-rigid residual
                float[] wr = new float[nn];
                for (int k = 0; k < nn; k++) wr[k] = cf[k] / (1f + (rx[k] * rx[k] + ry[k] * ry[k]) / 0.04f);
                for (int it = 0; it < 16; it++) smooth(rx, ry, wr, f.nx, f.ny, 8.0f);
            } else {
                smooth(rx, ry, cf, f.nx, f.ny, 1.0f);
                smooth(rx, ry, cf, f.nx, f.ny, 1.0f);
            }
            for (int j = 0; j < f.ny; j++) for (int i = 0; i < f.nx; i++) {
                int k = j * f.nx + i;
                fx[k] = rx[k] + f.aff[0] + f.aff[1] * i + f.aff[2] * j; fy[k] = ry[k] + f.aff[3] + f.aff[4] * i + f.aff[5] * j;
            }
        }
        f.dx = fx; f.dy = fy; f.conf = cf;
        for (int k = 0; k < nn; k++) { fx[k] *= 2f; fy[k] *= 2f; }
        for (int k = 0; k < 6; k++) f.aff[k] *= 2f;
        return f;
    }

    /** Confidence-weighted normalised smoothing (3x3). */
    static void smooth(float[] fx, float[] fy, float[] cf, int nx, int ny, float lambda) {
        int nn = nx * ny;
        float[] ox = new float[nn], oy = new float[nn];
        for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
            float sw = 0, sx = 0, sy = 0;
            for (int b = Math.max(0, j - 1); b <= Math.min(ny - 1, j + 1); b++)
                for (int a = Math.max(0, i - 1); a <= Math.min(nx - 1, i + 1); a++) {
                    int q = b * nx + a; float wq = cf[q] + 1e-4f;
                    sw += wq; sx += wq * fx[q]; sy += wq * fy[q];
                }
            int k = j * nx + i; float c = cf[k];
            ox[k] = (c * fx[k] + lambda * sx / sw) / (c + lambda);
            oy[k] = (c * fy[k] + lambda * sy / sw) / (c + lambda);
        }
        System.arraycopy(ox, 0, fx, 0, nn); System.arraycopy(oy, 0, fy, 0, nn);
    }

    static void fitAffine(float[] fx, float[] fy, float[] cf, int nx, int ny, float[] out) {
        int nn = nx * ny;
        float[] wt = new float[nn];
        for (int k = 0; k < nn; k++) wt[k] = cf[k] + 1e-5f;
        double[] px = new double[3], py = new double[3];
        for (int round = 0; round < 4; round++) {
            double[][] A = new double[3][3]; double[] bx = new double[3], by = new double[3];
            for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
                int k = j * nx + i; double wk = wt[k];
                double[] v = {1, i, j};
                for (int a = 0; a < 3; a++) {
                    for (int b = 0; b < 3; b++) A[a][b] += wk * v[a] * v[b];
                    bx[a] += wk * v[a] * fx[k]; by[a] += wk * v[a] * fy[k];
                }
            }
            if (nx < 3 || ny < 3) { // too few nodes for a stable affine: translation only
                px = new double[]{bx[0] / A[0][0], 0, 0}; py = new double[]{by[0] / A[0][0], 0, 0};
            } else {
                for (int a = 0; a < 3; a++) A[a][a] += 1e-9;
                px = solve3(A, bx); py = solve3(A, by);
            }
            for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
                int k = j * nx + i;
                double ex = fx[k] - (px[0] + px[1] * i + px[2] * j), ey = fy[k] - (py[0] + py[1] * i + py[2] * j);
                wt[k] = (float) ((cf[k] + 1e-5f) / (1.0 + (ex * ex + ey * ey) / 0.25));
            }
        }
        out[0] = (float) px[0]; out[1] = (float) px[1]; out[2] = (float) px[2];
        out[3] = (float) py[0]; out[4] = (float) py[1]; out[5] = (float) py[2];
    }

    static double[] solve3(double[][] M, double[] b) {
        double[][] a = new double[3][4];
        for (int i = 0; i < 3; i++) { System.arraycopy(M[i], 0, a[i], 0, 3); a[i][3] = b[i]; }
        for (int c = 0; c < 3; c++) {
            int p = c;
            for (int r = c + 1; r < 3; r++) if (Math.abs(a[r][c]) > Math.abs(a[p][c])) p = r;
            double[] t = a[c]; a[c] = a[p]; a[p] = t;
            if (Math.abs(a[c][c]) < 1e-12) return new double[]{0, 0, 0};
            for (int r = 0; r < 3; r++) if (r != c) {
                double m = a[r][c] / a[c][c];
                for (int k = c; k < 4; k++) a[r][k] -= m * a[c][k];
            }
        }
        return new double[]{a[0][3] / a[0][0], a[1][3] / a[1][1], a[2][3] / a[2][2]};
    }

    /** Warp the frame's level-l image into reference coordinates using the flow. */
    public static float[] warp(Pyr c, int l, Flow f, float gain) {
        final int w = c.w[l], h = c.h[l];
        final float[] I = c.im[l], o = new float[w * h];
        final float inv = (float) (1 << l) / S, ds = 0.5f / (1 << l);
        for (int y = 0; y < h; y++) {
            float gy = (y + 0.5f) * inv - 0.5f;
            int iy = (int) Math.floor(gy); float ty = gy - iy;
            int j0 = Math.max(0, Math.min(f.ny - 1, iy)), j1 = Math.max(0, Math.min(f.ny - 1, iy + 1));
            for (int x = 0; x < w; x++) {
                float gx = (x + 0.5f) * inv - 0.5f;
                int ix = (int) Math.floor(gx); float tx = gx - ix;
                int i0 = Math.max(0, Math.min(f.nx - 1, ix)), i1 = Math.max(0, Math.min(f.nx - 1, ix + 1));
                float a = f.dx[j0 * f.nx + i0], b = f.dx[j0 * f.nx + i1], cc = f.dx[j1 * f.nx + i0], d = f.dx[j1 * f.nx + i1];
                float t0 = a + (b - a) * tx, t1 = cc + (d - cc) * tx;
                float dx = (t0 + (t1 - t0) * ty) * ds;
                a = f.dy[j0 * f.nx + i0]; b = f.dy[j0 * f.nx + i1]; cc = f.dy[j1 * f.nx + i0]; d = f.dy[j1 * f.nx + i1];
                t0 = a + (b - a) * tx; t1 = cc + (d - cc) * tx;
                float dy = (t0 + (t1 - t0) * ty) * ds;
                float u = x + dx, v = y + dy;
                int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
                if (iu < 0 || iv < 0 || iu >= w - 1 || iv >= h - 1) { o[y * w + x] = Float.NaN; continue; }
                float fu = u - iu, fv = v - iv; int p = iv * w + iu;
                float top = I[p] + (I[p + 1] - I[p]) * fu, bot = I[p + w] + (I[p + w + 1] - I[p + w]) * fu;
                o[y * w + x] = (top + (bot - top) * fv) * gain;
            }
        }
        return o;
    }

    /** Box filter (radius r) in place using a scratch buffer; NaN-free input expected. */
    public static void box(float[] a, int w, int h, int r, float[] tmp) {
        float norm = 1f / (2 * r + 1);
        for (int y = 0; y < h; y++) {
            int o = y * w; float s = 0;
            for (int x = -r; x <= r; x++) s += a[o + Math.max(0, Math.min(w - 1, x))];
            for (int x = 0; x < w; x++) {
                tmp[o + x] = s * norm;
                s += a[o + Math.min(w - 1, x + r + 1)] - a[o + Math.max(0, x - r)];
            }
        }
        for (int x = 0; x < w; x++) {
            float s = 0;
            for (int y = -r; y <= r; y++) s += tmp[Math.max(0, Math.min(h - 1, y)) * w + x];
            for (int y = 0; y < h; y++) {
                a[y * w + x] = s * norm;
                s += tmp[Math.min(h - 1, y + r + 1) * w + x] - tmp[Math.max(0, y - r) * w + x];
            }
        }
    }

    /** Local standard deviation (5x5) of the reference, used as an aliasing/misalignment tolerance. */
    public static float[] localStd(float[] g, int w, int h) {
        float[] m = g.clone(), m2 = new float[w * h], tmp = new float[w * h];
        for (int i = 0; i < m2.length; i++) m2[i] = g[i] * g[i];
        box(m, w, h, 2, tmp); box(m2, w, h, 2, tmp);
        for (int i = 0; i < m.length; i++) m[i] = (float) Math.sqrt(Math.max(0f, m2[i] - m[i] * m[i]));
        return m;
    }

    /**
     * Robustness map in reference coordinates (same size as the inputs), 0..255.
     * warped: frame warped to reference (NaN outside). thr scales the rejection thresholds.
     */
    public static byte[] robust(float[] ref, float[] refStd, float[] warped, int w, int h, float thr, Flow f) {
        float[] d = new float[w * h], tmp = new float[w * h];
        int cnt = 0; float[] smp = new float[(w / 5 + 1) * (h / 5 + 1)];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x; float v = warped[i];
            float e = v != v ? 1e3f : Math.abs(v - ref[i]);
            d[i] = e;
            if (x % 5 == 2 && y % 5 == 2 && e < 1e3f) smp[cnt++] = e;
        }
        float sigma = 1f;
        if (cnt > 16) { Arrays.sort(smp, 0, cnt); sigma = Math.max(0.5f, 1.4826f * smp[cnt / 2]); }
        double acc = 0; for (int i = 0; i < cnt; i++) acc += smp[i];
        f.residual = cnt > 0 ? (float) (acc / cnt) : 0;
        box(d, w, h, 2, tmp);
        float lo = 1.3f * thr, hi = 2.6f * thr;
        for (int i = 0; i < d.length; i++) {
            float se = (float) Math.sqrt(sigma * sigma + 0.49f * refStd[i] * refStd[i]);
            float t = d[i] / se;
            d[i] = t <= lo ? 1f : t >= hi ? 0f : (hi - t) / (hi - lo);
        }
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float m = 1f;
            for (int b = Math.max(0, y - 1); b <= Math.min(h - 1, y + 1); b++)
                for (int a = Math.max(0, x - 1); a <= Math.min(w - 1, x + 1); a++) m = Math.min(m, d[b * w + a]);
            out[y * w + x] = (byte) Math.round(m * 255f);
        }
        return out;
    }

    /** Local sharpness map (mean absolute Laplacian over ~33px windows) (same size as input). */
    public static float[] sharpMap(float[] g, int w, int h) {
        float[] l = new float[w * h], tmp = new float[w * h];
        for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) {
            int i = y * w + x;
            float c = g[i], s = g[i - 1] + g[i + 1] + g[i - w] + g[i + w];
            float v = s != s || c != c ? 0f : Math.abs(4 * c - s);
            l[i] = v;
        }
        box(l, w, h, 8, tmp);
        return l;
    }

    /** Global sharpness score of a level-0 image (mean abs Laplacian over the central 80%). */
    public static float sharpness(float[] g, int w, int h) {
        double s = 0; long n = 0;
        int x0 = Math.max(1, w / 10), x1 = Math.min(w - 1, w - w / 10), y0 = Math.max(1, h / 10), y1 = Math.min(h - 1, h - h / 10);
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int i = y * w + x;
            s += Math.abs(4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w]); n++;
        }
        return n > 0 ? (float) (s / n) : 0;
    }

    public static float mean(float[] g) {
        double s = 0; for (float v : g) s += v; return (float) (s / Math.max(1, g.length));
    }

    /** Exposure-invariant translation (Ward's median-threshold bitmaps). Returns {dx,dy} in level-0 pixels. */
    public static float[] mtbShift(Pyr r, Pyr c) {
        int sx = 0, sy = 0;
        for (int l = r.n - 1; l >= 0; l--) {
            final int w = r.w[l], h = r.h[l];
            float mr = median(r.im[l]), mc = median(c.im[l]);
            sx *= 2; sy *= 2;
            long best = Long.MAX_VALUE; int bx = 0, by = 0;
            int R = l == r.n - 1 ? 3 : 1;
            for (int dy = -R; dy <= R; dy++) for (int dx = -R; dx <= R; dx++) {
                int ox = sx + dx, oy = sy + dy; long err = 0, cnt = 0;
                int step = Math.max(1, Math.min(w, h) / 400);
                for (int y = Math.max(0, -oy); y < Math.min(h, h - oy); y += step) {
                    int o = y * w, q = (y + oy) * w + ox;
                    for (int x = Math.max(0, -ox); x < Math.min(w, w - ox); x += step) {
                        float a = r.im[l][o + x] - mr, b = c.im[l][q + x] - mc;
                        if (Math.abs(a) < 4f || Math.abs(b) < 4f) continue;
                        cnt++; if ((a > 0) != (b > 0)) err++;
                    }
                }
                long e = cnt > 0 ? err * 100000L / cnt + Math.abs(dx) + Math.abs(dy) : Long.MAX_VALUE;
                if (e < best) { best = e; bx = dx; by = dy; }
            }
            sx += bx; sy += by;
        }
        return new float[]{sx, sy};
    }

    static float median(float[] a) {
        int[] h = new int[1024];
        for (float v : a) h[Math.max(0, Math.min(1023, (int) (v * 4)))]++;
        long c = 0; for (int i = 0; i < 1024; i++) { c += h[i]; if (c * 2 >= a.length) return i / 4f; }
        return 128;
    }
}
