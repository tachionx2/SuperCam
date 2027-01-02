package app.ultrazoom.sr.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;

/**
 * Multi-frame merge engine: frame ranking, sub-pixel alignment, robust kernel-regression merge on a
 * finer grid (super-resolution / drizzle), optional sigma-clipping (astro) and lucky-region weighting
 * (turbulence). Works on YUV420 frames or directly on Bayer raw mosaics (demosaic-free merge).
 */
public final class Stacker {
    public static final int SR = 0, ASTRO = 1, LUCKY = 2;

    public static final class Params {
        public int mode = SR;
        public float scale = 0;            // 0 = auto
        public int keepPct = 100;          // best frames kept (lucky imaging)
        public boolean robust = true, sigmaClip = false, meanFlow = false;
        public boolean preSharpened = true; // frames already sharpened by the camera (normal YUV): assume a narrower residual blur
        public float detail = 1f;          // <1 sharper kernel, >1 smoother
        public float sharpen = 0.7f;       // post unsharp amount
        public float luckyPow = 3f;
        public long maxOutPx = 24000000L;
        public float rawGain = 0;          // 0 = auto
        public int refIndex = -1;          // force reference frame (-1 = automatic)
        /** Composite long exposure: the merged picture is brightened as if the light of this many frames had been added up (1 = as is). Applied in linear light. */
        public float expGain = 1f;
        public int minLong = 3000;         // never deliver an image smaller than this on its long side (digital zoom crops are enlarged)
        public Hook hook;                  // optional: custom per-frame weight maps (focus stacking)
    }

    /** Lets a caller replace the per-frame weight maps after alignment. Maps are in reference coordinates. */
    public interface Hook {
        /** @return weight maps (one per idx entry, 0..255) of size out[0] x out[1], covering the frame at 1/out[2] of full resolution. */
        byte[][] weights(Session s, int[] idx, Align.Flow[] fl, int[] out, Progress pr) throws IOException;
    }

    public interface Progress { void on(String stage, float frac); boolean cancelled(); }

    public static final class Result {
        public int w, h, used, total; public float scale, support; public String log = "";
    }

    public static float SHARP_K = 1f, SIG_K = 1f, KB = 0f, KC = 0.5f, EPSK = 0.05f; public static boolean FLAT = true;   // phase-weighted merging left dotted edges whenever the phases were locally clustered: plain averaging of interpolated frames is used   // test hooks
    private static final int LN = 64, BH = 64, HALO = 0, MARGIN = 4;

    private static final class FrameBuf {
        RandomAccessFile f; byte[] y, u, v, io; short[] raw; int r0, nr, cr0, cnr;
    }

    public static float autoScale(Session s, Params p) {
        double px = (double) s.cropW * s.cropH;
        float sc = p.scale;
        if (sc <= 0) {
            if (p.mode == ASTRO) sc = 1f;
            else sc = (float) Math.max(p.mode == LUCKY ? 1.5 : 2.0, Math.min(8.0, Math.sqrt(8e6 / px)));
        }
        if (s.up > 1.05f && s.type == Session.YUV) sc = Math.min(sc, Math.max(1f, 3f / s.up));   // frames already enlarged by the camera: no finer real detail to place
        sc = Math.max(sc, Math.min(32f, p.minLong / (float) Math.max(s.cropW, s.cropH)));
        sc = (float) Math.min(sc, Math.sqrt(p.maxOutPx / px));
        return Math.max(1f, sc);
    }

    public static Result run(final Session s, final Params p, File outTiff, final Progress pr) throws IOException {
        final int n = s.n;
        if (n < 1) throw new IOException("empty session");
        final Result res = new Result();
        res.total = n;
        final int gw = s.w / 2, gh = s.h / 2;
        final StringBuilder log = new StringBuilder();

        // ---- phase A: rank frames
        final float[] score = new float[n], mean = new float[n];
        final int[] done = {0};
        if (n > 1) Par.range(0, n, Math.min(Par.threads, 3), new Par.Body() {
            public void run(int i) throws Exception {
                if (pr.cancelled()) return;
                float[] g = s.gray(i);
                score[i] = Align.sharpness(g, gw, gh); mean[i] = Align.mean(g);
                synchronized (done) { done[0]++; pr.on("analyze", done[0] / (float) n); }
            }
        });
        if (pr.cancelled()) return null;
        Integer[] ord = new Integer[n];
        for (int i = 0; i < n; i++) ord[i] = i;
        Arrays.sort(ord, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) { return Float.compare(score[b], score[a]); }
        });
        int keep = Math.max(Math.min(n, 3), Math.round(n * Math.min(100, Math.max(1, p.keepPct)) / 100f));
        keep = Math.min(keep, 400);
        if (p.mode == SR && p.hook == null && n >= 3) { // drop frames that are clearly blurred (focus / motion) w.r.t. the sharpest one
            int good = 0;
            for (int i = 0; i < n; i++) if (score[ord[i]] >= 0.6f * score[ord[0]]) good++;
            keep = Math.max(1, Math.min(keep, good));
        }
        int ref = ord[0];
        if (p.mode == ASTRO) { // middle frame among the kept ones (least drift on both sides)
            int[] ks = new int[keep];
            for (int i = 0; i < keep; i++) ks[i] = ord[i];
            Arrays.sort(ks); ref = ks[keep / 2];
        }
        if (p.refIndex >= 0 && p.refIndex < n) ref = p.refIndex;
        final int K = keep;
        final int[] idx = new int[K];
        idx[0] = ref;
        for (int i = 0, k = 1; i < n && k < K; i++) if (ord[i] != ref) idx[k++] = ord[i];
        res.used = K;

        // ---- phase B: align
        final Align.Flow[] fl = new Align.Flow[K];
        final byte[][] wm = new byte[K][];
        final float[][] sharp = new float[K][];
        final float[] gain = new float[K];
        final float[] refG = s.gray(ref);
        final Align.Pyr rp = Align.pyramid(refG, gw, gh);
        final int ml = rp.n > 1 ? 1 : 0, mw = rp.w[ml], mh = rp.h[ml];
        final float mscale = 1f / (2 << ml);
        final float[] refStd = Align.localStd(rp.im[ml], mw, mh);
        final float refMean = n > 1 ? mean[ref] : Align.mean(refG);
        fl[0] = new Align.Flow();
        fl[0].nx = Math.max(1, (gw + Align.S / 2) / Align.S); fl[0].ny = Math.max(1, (gh + Align.S / 2) / Align.S);
        fl[0].dx = new float[fl[0].nx * fl[0].ny]; fl[0].dy = new float[fl[0].nx * fl[0].ny];
        fl[0].conf = new float[fl[0].nx * fl[0].ny];
        gain[0] = 1f;
        if (p.mode == LUCKY) sharp[0] = Align.sharpMap(rp.im[ml], mw, mh);
        done[0] = 0;
        final float thr = p.mode == SR ? 1f : p.mode == ASTRO ? 1.6f : 2.2f;
        if (K > 1) Par.range(1, K, Math.min(Par.threads, 3), new Par.Body() {
            public void run(int k) throws Exception {
                if (pr.cancelled()) return;
                float[] g = s.gray(idx[k]);
                float gn = mean[idx[k]] > 1e-3f ? refMean / mean[idx[k]] : 1f;
                gn = Math.max(0.8f, Math.min(1.25f, gn));
                if (Math.abs(gn - 1f) < 0.01f) gn = 1f;
                gain[k] = s.type == Session.BAYER ? gn * gn : gn;
                if (gn != 1f) for (int i = 0; i < g.length; i++) g[i] *= gn;
                Align.Pyr cp = Align.pyramid(g, gw, gh);
                Align.Flow f = Align.align(rp, cp, p.mode == ASTRO ? Align.AFFINE : p.mode == SR ? Align.SMOOTH : Align.LOCAL, true, p.hook != null ? Math.min(2, rp.n - 1) : 0, 0f, 0f);
                float[] wp = Align.warp(cp, ml, f, 1f);
                if (p.robust) wm[k] = Align.robust(rp.im[ml], refStd, wp, mw, mh, thr, f);
                if (p.mode == LUCKY) sharp[k] = Align.sharpMap(wp, mw, mh);
                fl[k] = f;
                synchronized (done) { done[0]++; pr.on("align", done[0] / (float) (K - 1)); }
            }
        });
        if (pr.cancelled()) return null;
        final int nx = fl[0].nx, ny = fl[0].ny;
        if (p.mode == LUCKY && K > 2) {
            // lucky-region weights: favour, at every location, the frames that are locally sharpest
            for (int i = 0; i < mw * mh; i++) {
                float mx = 1e-6f;
                for (int k = 0; k < K; k++) mx = Math.max(mx, sharp[k][i]);
                for (int k = 0; k < K; k++) {
                    float r = wm[k] != null ? (wm[k][i] & 255) / 255f : 1f;
                    float q = (float) Math.pow(sharp[k][i] / mx, p.luckyPow) * r;
                    if (wm[k] == null) wm[k] = new byte[mw * mh];
                    wm[k][i] = (byte) Math.max(k == 0 ? 8 : 0, Math.round(q * 255f));
                }
            }
        }
        if ((p.meanFlow || p.mode == LUCKY) && K > 3) {
            // de-warp: remove the mean non-rigid displacement so the result sits on the time-averaged geometry
            float[] mx = new float[nx * ny], my = new float[nx * ny];
            for (int k = 1; k < K; k++) for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
                int q = j * nx + i; float[] a = fl[k].aff;
                mx[q] += fl[k].dx[q] - (a[0] + a[1] * i + a[2] * j); my[q] += fl[k].dy[q] - (a[3] + a[4] * i + a[5] * j);
            }
            for (int q = 0; q < nx * ny; q++) { mx[q] /= K; my[q] /= K; }
            for (int k = 0; k < K; k++) for (int q = 0; q < nx * ny; q++) { fl[k].dx[q] -= mx[q]; fl[k].dy[q] -= my[q]; }
        }
        double rs = 0; float mxs = 0;
        for (int k = 1; k < K; k++) { rs += fl[k].residual; mxs = Math.max(mxs, Math.abs(fl[k].aff[0]) + Math.abs(fl[k].aff[3])); }
        log.append(String.format(Locale.US, "frames %d/%d ref #%d, max shift %.1f px, residual %.2f", K, n, ref, mxs, K > 1 ? rs / (K - 1) : 0));

        // ---- phase C: merge
        final byte[][] wmF; final int mwF, mhF; final float mscaleF;
        if (p.hook != null) {
            int[] o = new int[3];
            wmF = p.hook.weights(s, idx, fl, o, pr); mwF = o[0]; mhF = o[1]; mscaleF = 1f / o[2];
            if (pr.cancelled()) return null;
        } else { wmF = wm; mwF = mw; mhF = mh; mscaleF = mscale; }
        // merge on a grid at most 3x finer than the sensor (beyond that there is no real detail to place); the rest is a smooth enlargement
        final float scOut = autoScale(s, p), sc = Math.min(scOut, bayerS(s) ? 3f : Math.max(1f, 3f / s.up)), inv = 1f / sc;
        final int cx = s.cropX, cy = s.cropY;
        final int OW = Math.max(2, Math.round(s.cropW * sc)) & ~1, OH = Math.max(2, Math.round(s.cropH * sc)) & ~1;
        res.w = OW; res.h = OH; res.scale = sc;
        final boolean bayer = s.type == Session.BAYER;
        float sig = (float) Math.max(0.34, Math.min(0.6, 0.62 * Math.pow(K, -0.27)));
        float div = 1f;
        if (K > 1 && p.hook == null) {
            // Sub-pixel diversity of the burst (0 = every frame samples the scene at the same phase, e.g. stabilised lens or tripod;
            // 1 = phases well spread). Without diversity the frames all carry the SAME aliasing: sharpening it would only
            // turn it into jagged edges, so detail recovery is scaled by this figure.
            double cxs = 0, sxs = 0, cys = 0, sys = 0; float pit = (s.type == Session.BAYER ? 2f : 1f) * Math.max(1f, s.up);
            float ci = (nx - 1) * 0.5f, cj = (ny - 1) * 0.5f;
            for (int k = 0; k < K; k++) {
                float[] a = fl[k].aff;
                double ox = 2 * Math.PI * (a[0] + a[1] * ci + a[2] * cj) / pit, oy = 2 * Math.PI * (a[3] + a[4] * ci + a[5] * cj) / pit;
                cxs += Math.cos(ox); sxs += Math.sin(ox); cys += Math.cos(oy); sys += Math.sin(oy);
            }
            double rr = (Math.sqrt(cxs * cxs + sxs * sxs) + Math.sqrt(cys * cys + sys * sys)) / (2.0 * K);
            div = (float) Math.max(0.0, Math.min(1.0, (1.0 - rr - 0.2) / 0.4));
            sig = 0.52f - (0.52f - sig) * div;
            log.append(String.format(Locale.US, ", sub-pixel diversity %.2f", div));
        }
        final float divF = div;
        sig *= p.detail;
        if (K == 1 && sc <= 1.01f && !bayer) sig = 0.2f;
        if (bayer) sig *= 0.75f;
        if (p.hook != null) sig = 0.3f;
        if (K == 1 && bayer) sig = 0.5f;
        final float[] lut = new float[LN * 4];
        for (int i = 0; i < LN; i++) {
            float fr = (i + 0.5f) / LN - 0.5f, sum = 0;
            for (int t = 0; t < 3; t++) {
                float d = (t - 1) - fr;
                lut[i * 4 + t] = (float) Math.exp(-d * d / (2 * sig * sig)); sum += lut[i * 4 + t];
            }
            lut[i * 4 + 3] = sum;
        }
        final boolean clip = p.sigmaClip && K >= 5;
        float avs = 0; for (int i = 0; i < LN; i++) avs += lut[i * 4 + 3]; avs /= LN;
        // YUV merge: every frame is interpolated with a Catmull-Rom kernel (always smooth: no steps even when all frames
        // share the same sub-pixel phase) and weighted by how close its own sample grid is to the output point (sub-pixel SR).
        final float[] crL = new float[(LN + 1) * 4], gp = new float[LN + 1];
        final float sigP = sig * Math.max(1f, s.up); final boolean flat = FLAT || p.hook != null || K == 1 || sigP > 1.2f;
        double gs = 0;
        for (int i = 0; i <= LN; i++) {
            float t = i / (float) LN;
            crL[i * 4] = bc(t + 1); crL[i * 4 + 1] = bc(t); crL[i * 4 + 2] = bc(1 - t); crL[i * 4 + 3] = bc(2 - t);
            float d = Math.min(t, 1 - t); gp[i] = flat ? 1f : (float) Math.exp(-d * d / (2 * sigP * sigP));
            if (i < LN) gs += gp[i];
        }
        final float EPS = EPSK, avgP = (float) ((gs / LN) * (gs / LN)) + EPS;
        final float invAvg = bayer ? 1f / (avs * avs) : 1f / avgP;          // 1 / mean kernel mass of one frame -> "effective frames" per pixel
        final float[] lutB = new float[LN * 4];          // wide kernel for the reference-only fallback (Bayer)
        for (int i = 0; i < LN; i++) {
            float fr = (i + 0.5f) / LN - 0.5f, sum = 0;
            for (int t = 0; t < 3; t++) { float d = (t - 1) - fr; lutB[i * 4 + t] = (float) Math.exp(-d * d / (2 * 0.55f * 0.55f)); sum += lutB[i * 4 + t]; }
            lutB[i * 4 + 3] = sum;
        }
        final double[] supSum = {0, 0};
        final int nch = 3;
        final int bandRowsMax = BH + 2 * HALO;
        final float[][] acc = new float[nch][bandRowsMax * OW], wgt = new float[bandRowsMax * OW > 0 ? nch : 0][];
        final float[][] sum2 = clip ? new float[nch][bandRowsMax * OW] : null;
        final float[][] mu = clip ? new float[nch][bandRowsMax * OW] : null;
        final int OWc = OW / 2;
        if (bayer) { for (int c = 0; c < 3; c++) wgt[c] = new float[bandRowsMax * OW]; }
        else { wgt[0] = new float[bandRowsMax * OW]; wgt[1] = new float[(bandRowsMax / 2 + 1) * OWc]; wgt[2] = wgt[1];
               acc[1] = new float[(bandRowsMax / 2 + 1) * OWc]; acc[2] = new float[(bandRowsMax / 2 + 1) * OWc]; }
        final float[][] accB = bayer ? new float[3][bandRowsMax * OW] : null, wB = bayer ? new float[3][bandRowsMax * OW] : null;
        final FrameBuf[] fb = new FrameBuf[K];
        final Tiff tiff = Tiff.create(outTiff, OW, OH, Tiff.orientationFor(s.rot));
        // raw colour pipeline constants
        final int[] cfaCh = cfaChannels(s.cfa);
        float mb = (s.black[0] + s.black[1] + s.black[2] + s.black[3]) * 0.25f;
        final float norm = 1f / Math.max(1f, s.white - mb);
        final float[] lsm3 = lsm3(s);
        final float rawGain = !bayer ? 1f : p.rawGain > 0 ? p.rawGain : estimateRawGain(s, ref, norm, p.mode == ASTRO ? 32f : 8f);
        if (bayer) log.append(String.format(Locale.US, ", raw gain %.2f", rawGain));
        final float[] gam = new float[4097];
        for (int i = 0; i <= 4096; i++) { float v = i / 4096f; gam[i] = v <= 0.0031308f ? 12.92f * v : (float) (1.055 * Math.pow(v, 1 / 2.4) - 0.055); }
        final float[] R = new float[bandRowsMax * OW], G = new float[bandRowsMax * OW], B = new float[bandRowsMax * OW];
        final short[] out16 = new short[BH * OW * 3];
        try {
            for (int k = 0; k < K; k++) { fb[k] = new FrameBuf(); fb[k].f = new RandomAccessFile(s.frame(idx[k]), "r"); }
            for (int j0 = 0; j0 < OH; j0 += BH) {
                if (pr.cancelled()) return null;
                final int ja = Math.max(0, j0 - HALO), jb = Math.min(OH, j0 + BH + HALO), rows = jb - ja;
                float ylo = cy + (ja + 0.5f) * inv - 0.5f, yhi = cy + (jb - 0.5f) * inv - 0.5f;
                int n0 = clampi((int) Math.floor((ylo + 0.5f) / Align.NS - 0.5f), 0, ny - 1);
                int n1 = clampi((int) Math.floor((yhi + 0.5f) / Align.NS - 0.5f) + 1, 0, ny - 1);
                for (int k = 0; k < K; k++) {
                    float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE; float[] dy = fl[k].dy;
                    for (int q = n0 * nx; q < (n1 + 1) * nx; q++) { lo = Math.min(lo, dy[q]); hi = Math.max(hi, dy[q]); }
                    load(s, fb[k], (int) Math.floor(ylo + lo) - MARGIN, (int) Math.ceil(yhi + hi) + MARGIN);
                }
                final int accLen = rows * OW, cLen = (rows / 2 + 1) * OWc;
                for (int pass = 0; pass < (clip ? 2 : 1); pass++) {
                    final int ps = pass;
                    for (int c = 0; c < nch; c++) {
                        int len = (!bayer && c > 0) ? cLen : accLen;
                        Arrays.fill(acc[c], 0, len, 0f);
                        if (bayer || c < 2) Arrays.fill(wgt[c], 0, len, 0f);
                        if (clip && ps == 0 && (bayer || c == 0)) Arrays.fill(sum2[c], 0, len, 0f);
                        if (bayer) { Arrays.fill(accB[c], 0, len, 0f); Arrays.fill(wB[c], 0, len, 0f); }
                    }
                    Par.range(ja, jb, new Par.Body() {
                        public void run(int j) {
                            if (bayer) rowBayer(j); else rowYuv(j);
                        }

                        void rowYuv(int j) {
                            final int w = s.w, h = s.h, cw = w / 2, chh = h / 2;
                            float[] rdx = new float[nx], rdy = new float[nx];
                            float Y = cy + (j + 0.5f) * inv - 0.5f;
                            float gy = (Y + 0.5f) / Align.NS - 0.5f;
                            int iy = gy < 0 ? 0 : (int) gy; float ty = gy < 0 ? 0 : gy - iy;
                            if (iy >= ny - 1) { iy = ny - 1; ty = 0; }
                            int iy1 = Math.min(ny - 1, iy + 1);
                            final int ro = (j - ja) * OW, co = ((j - ja) / 2) * OWc;
                            final boolean cRow = ((j - ja) & 1) == 0 && (ps == 1 || !clip);
                            float fmy = (Y + 0.5f) * mscaleF - 0.5f; if (fmy < 0) fmy = 0;
                            int my0 = Math.min(mhF - 1, (int) fmy); final int my1 = Math.min(mhF - 1, my0 + 1); final float tmy = Math.min(1f, fmy - my0);
                            my0 *= mwF; final int my1o = my1 * mwF; final float[] wrow = new float[mwF];
                            final float[] aY = acc[0], wY = wgt[0], aU = acc[1], aV = acc[2], wC = wgt[1];
                            for (int k = 0; k < K; k++) {
                                Align.Flow f = fl[k];
                                for (int c = 0; c < nx; c++) {
                                    float a = f.dx[iy * nx + c]; rdx[c] = a + (f.dx[iy1 * nx + c] - a) * ty;
                                    a = f.dy[iy * nx + c]; rdy[c] = a + (f.dy[iy1 * nx + c] - a) * ty;
                                }
                                FrameBuf b = fb[k]; byte[] wmk = wmF[k]; float g = gain[k];
                                if (wmk != null) for (int c = 0; c < mwF; c++) { int a0 = wmk[my0 + c] & 255; wrow[c] = (a0 + ((wmk[my1o + c] & 255) - a0) * tmy) * (1f / 255f); }
                                final byte[] yb = b.y; final int r0 = b.r0, rmax = b.r0 + b.nr - 2;
                                float X = cx + 0.5f * inv - 0.5f;
                                for (int i = 0; i < OW; i++, X += inv) {
                                    float gx = (X + 0.5f) * (1f / Align.NS) - 0.5f;
                                    int ix; float tx;
                                    if (gx < 0) { ix = 0; tx = 0; } else { ix = (int) gx; tx = gx - ix; if (ix >= nx - 1) { ix = nx - 1; tx = 0; } }
                                    int ix1 = ix + 1 < nx ? ix + 1 : ix;
                                    float dx = rdx[ix] + (rdx[ix1] - rdx[ix]) * tx, dy = rdy[ix] + (rdy[ix1] - rdy[ix]) * tx;
                                    float wf = 1f;
                                    if (wmk != null) {
                                        float fmx = (X + 0.5f) * mscaleF - 0.5f; if (fmx < 0) fmx = 0;
                                        int mx0 = (int) fmx;
                                        if (mx0 >= mwF - 1) wf = wrow[mwF - 1]; else wf = wrow[mx0] + (wrow[mx0 + 1] - wrow[mx0]) * (fmx - mx0);
                                        if (wf < 0.004f) continue;
                                    }
                                    float u = X + dx, v = Y + dy;
                                    if (u < -0.5f || v < -0.5f || u > w - 0.5f || v > h - 0.5f) continue;
                                    float uu = u < 1f ? 1f : u > w - 2.01f ? w - 2.01f : u, vv = v < 1f ? 1f : v > h - 2.01f ? h - 2.01f : v;
                                    int iu = (int) uu, iv = (int) vv;
                                    if (iv <= r0 || iv >= rmax) continue;
                                    int pu = (int) ((uu - iu) * LN + 0.5f), pv = (int) ((vv - iv) * LN + 0.5f);
                                    int lu = pu * 4, lv = pv * 4;
                                    float x0 = crL[lu], x1 = crL[lu + 1], x2 = crL[lu + 2], x3 = crL[lu + 3];
                                    int pq = (iv - r0) * w + iu;
                                    float a0 = (yb[pq - w - 1] & 255) * x0 + (yb[pq - w] & 255) * x1 + (yb[pq - w + 1] & 255) * x2 + (yb[pq - w + 2] & 255) * x3;
                                    float a1 = (yb[pq - 1] & 255) * x0 + (yb[pq] & 255) * x1 + (yb[pq + 1] & 255) * x2 + (yb[pq + 2] & 255) * x3;
                                    float a2 = (yb[pq + w - 1] & 255) * x0 + (yb[pq + w] & 255) * x1 + (yb[pq + w + 1] & 255) * x2 + (yb[pq + w + 2] & 255) * x3;
                                    float a3 = (yb[pq + 2 * w - 1] & 255) * x0 + (yb[pq + 2 * w] & 255) * x1 + (yb[pq + 2 * w + 1] & 255) * x2 + (yb[pq + 2 * w + 2] & 255) * x3;
                                    float e = a0 * crL[lv] + a1 * crL[lv + 1] + a2 * crL[lv + 2] + a3 * crL[lv + 3];
                                    e = (e < 0f ? 0f : e > 255f ? 255f : e) * g;
                                    float q = wf * (EPS + gp[pu] * gp[pv]);
                                    if (clip) {
                                        if (ps == 0) sum2[0][ro + i] += q * e * e;
                                        else { float d = e - mu[0][ro + i]; if (d * d > sum2[0][ro + i]) continue; }
                                    }
                                    aY[ro + i] += q * e; wY[ro + i] += q;
                                    if (cRow && (i & 1) == 0) {
                                        float uc = (u + 0.5f * inv - 0.5f) * 0.5f, vc = (v + 0.5f * inv - 0.5f) * 0.5f;
                                        if (uc < 0) uc = 0; else if (uc > cw - 1.001f) uc = cw - 1.001f;
                                        if (vc < 0) vc = 0; else if (vc > chh - 1.001f) vc = chh - 1.001f;
                                        int ic = (int) uc, jc = (int) vc;
                                        if (jc < b.cr0 || jc + 1 >= b.cr0 + b.cnr) continue;
                                        float fu = uc - ic, fv = vc - jc; int pc = (jc - b.cr0) * cw + ic;
                                        float w00 = (1 - fu) * (1 - fv), w01 = fu * (1 - fv), w10 = (1 - fu) * fv, w11 = fu * fv;
                                        aU[co + (i >> 1)] += wf * ((b.u[pc] & 255) * w00 + (b.u[pc + 1] & 255) * w01 + (b.u[pc + cw] & 255) * w10 + (b.u[pc + cw + 1] & 255) * w11);
                                        aV[co + (i >> 1)] += wf * ((b.v[pc] & 255) * w00 + (b.v[pc + 1] & 255) * w01 + (b.v[pc + cw] & 255) * w10 + (b.v[pc + cw + 1] & 255) * w11);
                                        wC[co + (i >> 1)] += wf;
                                    }
                                }
                            }
                        }

                        void rowBayer(int j) {
                            final int w = s.w, h = s.h, w2 = 2 * w;
                            float[] rdx = new float[nx], rdy = new float[nx];
                            float[] ev = new float[3], qv = new float[3];
                            float Y = cy + (j + 0.5f) * inv - 0.5f;
                            float gy = (Y + 0.5f) / Align.NS - 0.5f;
                            int iy = gy < 0 ? 0 : (int) gy; float ty = gy < 0 ? 0 : gy - iy;
                            if (iy >= ny - 1) { iy = ny - 1; ty = 0; }
                            int iy1 = Math.min(ny - 1, iy + 1);
                            final int ro = (j - ja) * OW;
                            float fmy = (Y + 0.5f) * mscaleF - 0.5f; if (fmy < 0) fmy = 0;
                            int my0 = Math.min(mhF - 1, (int) fmy); final int my1 = Math.min(mhF - 1, my0 + 1); final float tmy = Math.min(1f, fmy - my0);
                            my0 *= mwF; final int my1o = my1 * mwF; final float[] wrow = new float[mwF];
                            for (int k = 0; k < K; k++) {
                                Align.Flow f = fl[k];
                                for (int c = 0; c < nx; c++) {
                                    float a = f.dx[iy * nx + c]; rdx[c] = a + (f.dx[iy1 * nx + c] - a) * ty;
                                    a = f.dy[iy * nx + c]; rdy[c] = a + (f.dy[iy1 * nx + c] - a) * ty;
                                }
                                FrameBuf b = fb[k]; byte[] wmk = wmF[k]; float g = gain[k];
                                if (wmk != null) for (int c = 0; c < mwF; c++) { int a0 = wmk[my0 + c] & 255; wrow[c] = (a0 + ((wmk[my1o + c] & 255) - a0) * tmy) * (1f / 255f); }
                                final short[] rw = b.raw; final int r0 = b.r0, rmax = b.r0 + b.nr - 1;
                                float X = cx + 0.5f * inv - 0.5f;
                                for (int i = 0; i < OW; i++, X += inv) {
                                    float gx = (X + 0.5f) * (1f / Align.NS) - 0.5f;
                                    int ix; float tx;
                                    if (gx < 0) { ix = 0; tx = 0; } else { ix = (int) gx; tx = gx - ix; if (ix >= nx - 1) { ix = nx - 1; tx = 0; } }
                                    int ix1 = ix + 1 < nx ? ix + 1 : ix;
                                    float dx = rdx[ix] + (rdx[ix1] - rdx[ix]) * tx, dy = rdy[ix] + (rdy[ix1] - rdy[ix]) * tx;
                                    float wf = 1f;
                                    if (wmk != null) {
                                        float fmx = (X + 0.5f) * mscaleF - 0.5f; if (fmx < 0) fmx = 0;
                                        int mx0 = (int) fmx;
                                        if (mx0 >= mwF - 1) wf = wrow[mwF - 1]; else wf = wrow[mx0] + (wrow[mx0 + 1] - wrow[mx0]) * (fmx - mx0);
                                        if (wf < 0.004f) continue;
                                    }
                                    float u = X + dx, v = Y + dy;
                                    if (u < -0.5f || v < -0.5f || u > w - 0.5f || v > h - 0.5f) continue;
                                    ev[0] = ev[1] = ev[2] = 0; qv[0] = qv[1] = qv[2] = 0;
                                    for (int py = 0; py < 2; py++) {
                                        float bq = (v - py) * 0.5f; int ib = (int) Math.floor(bq + 0.5f);
                                        int row = py + 2 * ib;
                                        if (row < 2) { row = py + 2; ib = 1; } else if (row > h - 3) { row = ((h - 3 - py) >> 1) * 2 + py; ib = (row - py) >> 1; }
                                        if (row - 2 < r0 || row + 2 > rmax) continue;
                                        int lv = (int) ((bq - ib + 0.5f) * LN); lv = (lv < 0 ? 0 : lv >= LN ? LN - 1 : lv) * 4;
                                        float y0 = lut[lv], y1 = lut[lv + 1], y2 = lut[lv + 2];
                                        for (int px = 0; px < 2; px++) {
                                            float aq = (u - px) * 0.5f; int ia = (int) Math.floor(aq + 0.5f);
                                            int col = px + 2 * ia;
                                            if (col < 2) { col = px + 2; ia = 1; } else if (col > w - 3) { col = ((w - 3 - px) >> 1) * 2 + px; ia = (col - px) >> 1; }
                                            int lu = (int) ((aq - ia + 0.5f) * LN); lu = (lu < 0 ? 0 : lu >= LN ? LN - 1 : lu) * 4;
                                            float x0 = lut[lu], x1 = lut[lu + 1], x2 = lut[lu + 2];
                                            int pq = (row - r0) * w + col;
                                            float a0 = (rw[pq - w2 - 2] & 0xFFFF) * x0 + (rw[pq - w2] & 0xFFFF) * x1 + (rw[pq - w2 + 2] & 0xFFFF) * x2;
                                            float a1 = (rw[pq - 2] & 0xFFFF) * x0 + (rw[pq] & 0xFFFF) * x1 + (rw[pq + 2] & 0xFFFF) * x2;
                                            float a2 = (rw[pq + w2 - 2] & 0xFFFF) * x0 + (rw[pq + w2] & 0xFFFF) * x1 + (rw[pq + w2 + 2] & 0xFFFF) * x2;
                                            float ws = lut[lu + 3] * lut[lv + 3];
                                            int cp = py * 2 + px, ch = cfaCh[cp];
                                            ev[ch] += a0 * y0 + a1 * y1 + a2 * y2 - s.black[cp] * ws; qv[ch] += ws;
                                            if (k == 0) {
                                                float bx0 = lutB[lu], bx1 = lutB[lu + 1], bx2 = lutB[lu + 2], by0 = lutB[lv], by1 = lutB[lv + 1], by2 = lutB[lv + 2];
                                                float b0 = (rw[pq - w2 - 2] & 0xFFFF) * bx0 + (rw[pq - w2] & 0xFFFF) * bx1 + (rw[pq - w2 + 2] & 0xFFFF) * bx2;
                                                float b1 = (rw[pq - 2] & 0xFFFF) * bx0 + (rw[pq] & 0xFFFF) * bx1 + (rw[pq + 2] & 0xFFFF) * bx2;
                                                float b2 = (rw[pq + w2 - 2] & 0xFFFF) * bx0 + (rw[pq + w2] & 0xFFFF) * bx1 + (rw[pq + w2 + 2] & 0xFFFF) * bx2;
                                                float wsb = lutB[lu + 3] * lutB[lv + 3];
                                                accB[ch][ro + i] += b0 * by0 + b1 * by1 + b2 * by2 - s.black[cp] * wsb; wB[ch][ro + i] += wsb;
                                            }
                                        }
                                    }
                                    for (int c = 0; c < 3; c++) {
                                        if (qv[c] <= 0) continue;
                                        float e = ev[c] / qv[c] * g, q = wf * qv[c];
                                        if (clip) {
                                            if (ps == 0) sum2[c][ro + i] += q * e * e;
                                            else { float d = e - mu[c][ro + i]; if (d * d > sum2[c][ro + i]) continue; }
                                        }
                                        acc[c][ro + i] += q * e; wgt[c][ro + i] += q;
                                    }
                                }
                            }
                        }
                    });
                    if (clip && ps == 0) {
                        for (int c = 0; c < (bayer ? 3 : 1); c++) for (int i = 0; i < accLen; i++) {
                            float ww = wgt[c][i];
                            if (ww > 1e-9f) {
                                float m = acc[c][i] / ww, var = Math.max(0f, sum2[c][i] / ww - m * m);
                                mu[c][i] = m; sum2[c][i] = 6.25f * var + (bayer ? 4f : 1f);
                            } else { mu[c][i] = 0; sum2[c][i] = Float.MAX_VALUE; }
                        }
                    }
                }
                // ---- normalise + colour
                if (!bayer) {
                    final float[] aY = acc[0], wY = wgt[0], aU = acc[1], aV = acc[2], wC = wgt[1];
                    final int crows = rows / 2 + ((rows & 1) != 0 ? 1 : 0);
                    for (int i = 0; i < crows * OWc; i++) { if (wC[i] > 1e-6f) { aU[i] /= wC[i]; aV[i] /= wC[i]; } else { aU[i] = 128; aV[i] = 128; } }
                    Par.range(0, rows, new Par.Body() {
                        public void run(int r) {
                            float cj = (r - 0.5f) * 0.5f; if (cj < 0) cj = 0; if (cj > crows - 1) cj = crows - 1;
                            int j0c = (int) cj, j1c = Math.min(crows - 1, j0c + 1); float fj = cj - j0c;
                            for (int i = 0; i < OW; i++) {
                                int q = r * OW + i;
                                float yv = wY[q] > 1e-9f ? aY[q] / wY[q] : 0f;
                                float ne = wY[q] * invAvg;
                                if (wY[q] <= 1e-9f) { // nothing accumulated here (image border): interpolate the reference
                                    float bs = cubic(fb[0], s.w, s.h, cx + (i + 0.5f) * inv - 0.5f, cy + (ja + r + 0.5f) * inv - 0.5f);
                                    if (bs >= 0) yv = bs;
                                }
                                if (i % 8 == 0 && r % 8 == 0) synchronized (supSum) { supSum[0] += Math.min(ne, K) ; supSum[1] += 1; }
                                float ci = (i - 0.5f) * 0.5f; if (ci < 0) ci = 0; if (ci > OWc - 1) ci = OWc - 1;
                                int i0c = (int) ci, i1c = Math.min(OWc - 1, i0c + 1); float fi = ci - i0c;
                                float u0 = aU[j0c * OWc + i0c] + (aU[j0c * OWc + i1c] - aU[j0c * OWc + i0c]) * fi;
                                float u1 = aU[j1c * OWc + i0c] + (aU[j1c * OWc + i1c] - aU[j1c * OWc + i0c]) * fi;
                                float v0 = aV[j0c * OWc + i0c] + (aV[j0c * OWc + i1c] - aV[j0c * OWc + i0c]) * fi;
                                float v1 = aV[j1c * OWc + i0c] + (aV[j1c * OWc + i1c] - aV[j1c * OWc + i0c]) * fi;
                                float uu = u0 + (u1 - u0) * fj - 128f, vv = v0 + (v1 - v0) * fj - 128f;
                                R[q] = (yv + 1.402f * vv) * (1f / 255f);
                                G[q] = (yv - 0.344136f * uu - 0.714136f * vv) * (1f / 255f);
                                B[q] = (yv + 1.772f * uu) * (1f / 255f);
                            }
                        }
                    });
                } else {
                    final float[] m = s.ccm;
                    Par.range(0, rows, new Par.Body() {
                        public void run(int r) {
                            float Y = cy + (ja + r + 0.5f) * inv - 0.5f;
                            for (int i = 0; i < OW; i++) {
                                int q = r * OW + i;
                                float X = cx + (i + 0.5f) * inv - 0.5f;
                                float rr = wgt[0][q] > 1e-9f ? acc[0][q] / wgt[0][q] : 0f;
                                float gg = wgt[1][q] > 1e-9f ? acc[1][q] / wgt[1][q] : 0f;
                                float bb = wgt[2][q] > 1e-9f ? acc[2][q] / wgt[2][q] : 0f;
                                float ne = wgt[1][q] * invAvg * 0.5f;
                                if (ne < 4.1f) {
                                    float tt = (ne - 1.9f) / 2.2f; tt = tt < 0 ? 0 : tt > 1 ? 1 : tt; tt = tt * tt * (3 - 2 * tt);
                                    if (wB[0][q] > 1e-9f) rr = tt * rr + (1 - tt) * accB[0][q] / wB[0][q];
                                    if (wB[1][q] > 1e-9f) gg = tt * gg + (1 - tt) * accB[1][q] / wB[1][q];
                                    if (wB[2][q] > 1e-9f) bb = tt * bb + (1 - tt) * accB[2][q] / wB[2][q];
                                }
                                if (i % 8 == 0 && r % 8 == 0) synchronized (supSum) { supSum[0] += Math.min(ne, K); supSum[1] += 1; }
                                rr *= norm; gg *= norm; bb *= norm;
                                if (lsm3 != null) {
                                    float gx = (s.roiX + X + 0.5f) / s.fullW * s.lsmW - 0.5f, gyy = (s.roiY + Y + 0.5f) / s.fullH * s.lsmH - 0.5f;
                                    gx = Math.max(0f, Math.min(s.lsmW - 1.001f, gx)); gyy = Math.max(0f, Math.min(s.lsmH - 1.001f, gyy));
                                    int ix = (int) gx, iy = (int) gyy; float fx = gx - ix, fy = gyy - iy;
                                    int p0 = (iy * s.lsmW + ix) * 3, p1 = p0 + 3, p2 = p0 + s.lsmW * 3, p3 = p2 + 3;
                                    float w00 = (1 - fx) * (1 - fy), w01 = fx * (1 - fy), w10 = (1 - fx) * fy, w11 = fx * fy;
                                    rr *= lsm3[p0] * w00 + lsm3[p1] * w01 + lsm3[p2] * w10 + lsm3[p3] * w11;
                                    gg *= lsm3[p0 + 1] * w00 + lsm3[p1 + 1] * w01 + lsm3[p2 + 1] * w10 + lsm3[p3 + 1] * w11;
                                    bb *= lsm3[p0 + 2] * w00 + lsm3[p1 + 2] * w01 + lsm3[p2 + 2] * w10 + lsm3[p3 + 2] * w11;
                                }
                                rr = Math.min(1f, Math.max(0f, rr * s.wb[0])); gg = Math.min(1f, Math.max(0f, gg * s.wb[1])); bb = Math.min(1f, Math.max(0f, bb * s.wb[2]));
                                float r2 = (m[0] * rr + m[1] * gg + m[2] * bb) * rawGain, g2 = (m[3] * rr + m[4] * gg + m[5] * bb) * rawGain, b2 = (m[6] * rr + m[7] * gg + m[8] * bb) * rawGain;
                                R[q] = tone(gam, r2); G[q] = tone(gam, g2); B[q] = tone(gam, b2);
                            }
                        }
                    });
                }
                final int jEnd = Math.min(OH, j0 + BH), off = j0 - ja;
                final float eg = p.expGain > 1.001f ? (float) Math.pow(p.expGain, 1 / 2.2) : 1f;   // a factor g in linear light is g^(1/2.2) on the gamma-encoded values
                for (int r = 0; r < jEnd - j0; r++) {
                    int o = (r + off) * OW, d = r * OW * 3;
                    for (int i = 0; i < OW; i++) {
                        if (eg != 1f) { R[o + i] *= eg; G[o + i] *= eg; B[o + i] *= eg; }
                        out16[d++] = to16(R[o + i]); out16[d++] = to16(G[o + i]); out16[d++] = to16(B[o + i]);
                    }
                }
                tiff.writeRows(j0, jEnd - j0, out16);
                pr.on("merge", jEnd / (float) OH);
            }
        } finally {
            for (FrameBuf b : fb) if (b != null && b.f != null) try { b.f.close(); } catch (IOException e) { /* ignore */ }
            tiff.close();
        }
        if (p.sharpen > 0.01f) {
            float sp = bayer ? sig * 2f : 0.38f;
            float ue = bayer ? 1f : 1f + 0.5f * (Math.max(1f, s.up) - 1f);   // camera-enlarged frames: wider blur, estimated conservatively
            float ds = Math.min(bayer ? 4.5f : ue > 1.01f ? 3f : 4.5f, SIG_K * (!bayer && p.preSharpened ? 0.6f : 1f) * sc * (float) Math.sqrt(0.33f * ue * ue + sp * sp));
            float strength = p.sharpen * (float) Math.min(1.0, Math.sqrt(K / 6.0)) * (bayer ? 1f : 0.3f + 0.7f * divF) * SHARP_K;
            deconvPass(outTiff, ds, strength * 5.7f, pr);
        }
        if (scOut > sc * 1.01f) { // final smooth (bicubic) enlargement to the requested size
            File tmp = new File(outTiff.getPath() + ".up");
            int fw = Math.max(2, Math.round(s.cropW * scOut)) & ~1, fh = Math.max(2, Math.round(s.cropH * scOut)) & ~1;
            Tiff.resize(outTiff, tmp, fw, fh);
            if (!outTiff.delete() || !tmp.renameTo(outTiff)) throw new IOException("cannot replace result");
            res.w = fw; res.h = fh; res.scale = scOut;
        }
        res.support = supSum[1] > 0 ? (float) (supSum[0] / supSum[1]) : K;
        res.log = log.toString();
        return res;
    }

    /** Catmull-Rom interpolation of a frame's loaded Y rows at full-res position (x,y); -1 if rows are not loaded. */
    private static float cubic(FrameBuf b, int w, int h, float x, float y) {
        int ix = (int) Math.floor(x), iy = (int) Math.floor(y); float fx = x - ix, fy = y - iy, acc = 0;
        for (int n = -1; n <= 2; n++) {
            int yy = iy + n; yy = yy < 0 ? 0 : yy >= h ? h - 1 : yy;
            if (yy < b.r0 || yy >= b.r0 + b.nr) return -1f;
            float wy = crw(n - fy), row = 0; int o = (yy - b.r0) * w;
            for (int m = -1; m <= 2; m++) { int xx = ix + m; xx = xx < 0 ? 0 : xx >= w ? w - 1 : xx; row += crw(m - fx) * (b.y[o + xx] & 255); }
            acc += wy * row;
        }
        return acc < 0 ? 0 : acc > 255 ? 255 : acc;
    }

    /** Mitchell-Netravali family of cubic kernels (B=0, C=0.5 is Catmull-Rom). */
    private static float bc(float x) {
        float B = KB, C = KC; x = Math.abs(x);
        if (x < 1) return ((12 - 9 * B - 6 * C) * x * x * x + (-18 + 12 * B + 6 * C) * x * x + (6 - 2 * B)) / 6f;
        if (x < 2) return ((-B - 6 * C) * x * x * x + (6 * B + 30 * C) * x * x + (-12 * B - 48 * C) * x + (8 * B + 24 * C)) / 6f;
        return 0;
    }

    private static boolean bayerS(Session s) { return s.type == Session.BAYER; }

    private static float crw(float t) {
        t = Math.abs(t);
        return t < 1 ? 1.5f * t * t * t - 2.5f * t * t + 1 : t < 2 ? -0.5f * t * t * t + 2.5f * t * t - 4 * t + 2 : 0;
    }

    /**
     * Van Cittert deconvolution of the merged image with a Gaussian model of the total blur
     * (lens + pixel aperture + merge kernel), with overshoot limiting. Streams through the TIFF in bands.
     */
    public static void deconvPass(File tiffFile, final float sigma, float iters, final Progress pr) throws IOException {
        final Tiff t = Tiff.openRW(tiffFile);
        try {
            final int W = t.w, H = t.h;
            final int n = Math.max(1, (int) Math.ceil(iters)); final float beta = iters / n;
            final int rad = Math.max(1, (int) Math.ceil(sigma * 2.5f)), halo = n * rad + 2, B = 192;
            final float[] gk = new float[2 * rad + 1]; float gs = 0;
            for (int i = -rad; i <= rad; i++) { gk[i + rad] = (float) Math.exp(-i * i / (2 * sigma * sigma)); gs += gk[i + rad]; }
            for (int i = 0; i < gk.length; i++) gk[i] /= gs;
            final int maxRows = B + 2 * halo;
            final short[] px = new short[maxRows * W * 3];
            final float[] L = new float[maxRows * W], X = new float[maxRows * W], T1 = new float[maxRows * W], T2 = new float[maxRows * W];
            // all source bands must be read before they are overwritten: keep the previous band's original tail
            short[] keep = null; int keepY = -1, keepRows = 0;
            for (int y0 = 0; y0 < H; y0 += B) {
                if (pr.cancelled()) return;
                final int ya = Math.max(0, y0 - halo), yb = Math.min(H, y0 + B + halo), rows = yb - ya;
                t.readRows(ya, rows, px);
                if (keep != null) { // restore original (un-sharpened) rows of the already processed region
                    int from = Math.max(ya, keepY), to = Math.min(yb, keepY + keepRows);
                    if (to > from) System.arraycopy(keep, (from - keepY) * W * 3, px, (from - ya) * W * 3, (to - from) * W * 3);
                }
                // remember originals of the rows that the next band will need as its upper halo
                int ky = Math.max(ya, Math.min(H, y0 + B) - halo), kr = Math.min(H, y0 + B) - ky;
                if (kr > 0) { if (keep == null || keep.length < kr * W * 3) keep = new short[(halo + 1) * W * 3]; System.arraycopy(px, (ky - ya) * W * 3, keep, 0, kr * W * 3); }
                keepY = ky; keepRows = Math.max(0, kr);
                Par.range(0, rows, new Par.Body() {
                    public void run(int r) {
                        int o = r * W, q = o * 3;
                        for (int i = 0; i < W; i++, q += 3)
                            L[o + i] = (0.299f * (px[q] & 0xFFFF) + 0.587f * (px[q + 1] & 0xFFFF) + 0.114f * (px[q + 2] & 0xFFFF)) * (1f / 65535f);
                    }
                });
                System.arraycopy(L, 0, X, 0, rows * W);
                for (int it = 0; it < n; it++) {
                    Par.range(0, rows, new Par.Body() {
                        public void run(int r) {
                            int o = r * W;
                            for (int i = 0; i < W; i++) {
                                float a = 0;
                                if (i >= rad && i < W - rad) for (int k = -rad; k <= rad; k++) a += gk[k + rad] * X[o + i + k];
                                else for (int k = -rad; k <= rad; k++) { int x = i + k; a += gk[k + rad] * X[o + (x < 0 ? 0 : x >= W ? W - 1 : x)]; }
                                T1[o + i] = a;
                            }
                        }
                    });
                    Par.range(0, rows, new Par.Body() {
                        public void run(int r) {
                            int o = r * W;
                            for (int i = 0; i < W; i++) {
                                float a = 0;
                                for (int k = -rad; k <= rad; k++) { int rr = r + k; rr = rr < 0 ? 0 : rr >= rows ? rows - 1 : rr; a += gk[k + rad] * T1[rr * W + i]; }
                                T2[o + i] = X[o + i] + beta * (L[o + i] - a);
                            }
                        }
                    });
                    System.arraycopy(T2, 0, X, 0, rows * W);
                }
                final int w0 = y0 - ya, w1 = Math.min(H, y0 + B) - ya;
                Par.range(w0, w1, new Par.Body() {
                    public void run(int r) {
                        int o = r * W;
                        for (int i = 0; i < W; i++) {
                            float mn = 1e9f, mx = -1e9f;
                            for (int b = r - 2; b <= r + 2; b++) {
                                int rr = b < 0 ? 0 : b >= rows ? rows - 1 : b;
                                for (int a = i - 2; a <= i + 2; a++) { float v = L[rr * W + (a < 0 ? 0 : a >= W ? W - 1 : a)]; if (v < mn) mn = v; if (v > mx) mx = v; }
                            }
                            float tol = 0.45f * (mx - mn) + 0.004f, v = X[o + i];
                            if (v > mx + tol) v = mx + tol; else if (v < mn - tol) v = mn - tol;
                            float d = (v - L[o + i]) * 65535f;
                            int q = (o + i) * 3;
                            for (int c = 0; c < 3; c++) { float z = (px[q + c] & 0xFFFF) + d; px[q + c] = (short) (z <= 0 ? 0 : z >= 65535f ? 65535 : (int) (z + 0.5f)); }
                        }
                    }
                });
                t.writeRowsAt(y0, w1 - w0, px, w0 * W * 3);
                pr.on("sharpen", Math.min(H, y0 + B) / (float) H);
            }
        } finally { t.close(); }
    }

    private static short to16(float v) { return (short) (v <= 0f ? 0 : v >= 1f ? 65535 : (int) (v * 65535f + 0.5f)); }

    private static float tone(float[] gam, float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        float t = v * 4096f; int i = (int) t;
        return gam[i] + (gam[i + 1] - gam[i]) * (t - i);
    }

    private static int clampi(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }

    /** CFA position (y*2+x) -> RGB channel. */
    static int[] cfaChannels(int cfa) {
        switch (cfa) {
            case 1: return new int[]{1, 0, 2, 1};  // GRBG
            case 2: return new int[]{1, 2, 0, 1};  // GBRG
            case 3: return new int[]{2, 1, 1, 0};  // BGGR
            default: return new int[]{0, 1, 1, 2}; // RGGB
        }
    }

    private static float[] lsm3(Session s) {
        if (s.lsm == null || s.lsmW < 2 || s.lsmH < 2) return null;
        float[] o = new float[s.lsmW * s.lsmH * 3];
        for (int i = 0; i < s.lsmW * s.lsmH; i++) {
            o[i * 3] = s.lsm[i * 4]; o[i * 3 + 1] = 0.5f * (s.lsm[i * 4 + 1] + s.lsm[i * 4 + 2]); o[i * 3 + 2] = s.lsm[i * 4 + 3];
        }
        return o;
    }

    private static void load(Session s, FrameBuf b, int lo, int hi) throws IOException {
        int w = s.w, h = s.h;
        int r0 = Math.max(0, lo) & ~1, r1 = Math.min(h - 1, hi) | 1;
        if (r1 > h - 1) r1 = h - 1;
        if (r1 < r0) { b.r0 = 0; b.nr = 0; b.cr0 = 0; b.cnr = 0; return; }
        int nr = r1 - r0 + 1;
        b.r0 = r0; b.nr = nr;
        if (s.type == Session.YUV) {
            int cw = w / 2, chh = h / 2;
            if (b.y == null || b.y.length < nr * w) b.y = new byte[nr * w + w];
            b.f.seek((long) r0 * w); b.f.readFully(b.y, 0, nr * w);
            b.cr0 = r0 / 2; b.cnr = Math.min(chh - b.cr0, (nr + 1) / 2);
            if (b.u == null || b.u.length < b.cnr * cw) { b.u = new byte[b.cnr * cw + cw]; b.v = new byte[b.cnr * cw + cw]; }
            b.f.seek((long) w * h + (long) b.cr0 * cw); b.f.readFully(b.u, 0, b.cnr * cw);
            b.f.seek((long) w * h + (long) cw * chh + (long) b.cr0 * cw); b.f.readFully(b.v, 0, b.cnr * cw);
        } else {
            if (b.io == null || b.io.length < nr * w * 2) { b.io = new byte[nr * w * 2 + 2 * w]; b.raw = new short[nr * w + w]; }
            b.f.seek((long) r0 * w * 2); b.f.readFully(b.io, 0, nr * w * 2);
            ByteBuffer.wrap(b.io).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(b.raw, 0, nr * w);
        }
    }

    /** Exposure gain bringing a linear raw frame to a pleasant level (mean ~0.18, highlights protected). */
    private static float estimateRawGain(Session s, int ref, float norm, float maxGain) throws IOException {
        int[] cfaCh = cfaChannels(s.cfa);
        int[] hist = new int[1024]; long cnt = 0; double sum = 0;
        RandomAccessFile f = new RandomAccessFile(s.frame(ref), "r");
        try {
            byte[] b = new byte[s.w * 4];
            int step = Math.max(2, (s.h / 300) & ~1);
            for (int y = 0; y + 1 < s.h; y += step) {
                f.seek((long) y * s.w * 2); f.readFully(b);
                for (int x = 0; x + 1 < s.w; x += 8) {
                    float lum = 0;
                    for (int cp = 0; cp < 4; cp++) {
                        int o = ((cp >> 1) * s.w + x + (cp & 1)) * 2;
                        float v = (((b[o] & 255) | (b[o + 1] & 255) << 8) - s.black[cp]) * norm * s.wb[cfaCh[cp]];
                        lum += v * (cfaCh[cp] == 1 ? 0.3f : cfaCh[cp] == 0 ? 0.3f : 0.1f);
                    }
                    lum = Math.max(0f, Math.min(1f, lum));
                    hist[(int) (lum * 1023)]++; cnt++; sum += lum;
                }
            }
        } finally { f.close(); }
        if (cnt == 0) return 1f;
        double m = sum / cnt; long c = 0; int p99 = 1023;
        for (int i = 1023; i >= 0; i--) { c += hist[i]; if (c > cnt / 100) { p99 = i; break; } }
        double g = Math.min(0.18 / Math.max(1e-4, m), 0.95 / Math.max(1e-3, p99 / 1023.0));
        return (float) Math.max(1.0, Math.min(maxGain, g));
    }
}
