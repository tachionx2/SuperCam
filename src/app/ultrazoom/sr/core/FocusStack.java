package app.ultrazoom.sr.core;

import java.io.*;

/**
 * Focus stacking / shape-from-focus: frames taken at different focus distances are registered, a focus measure
 * (modified Laplacian) selects per pixel the sharpest frame -> all-in-focus image + depth map.
 */
public final class FocusStack {
    public static final class Out { public Stacker.Result res; public float[] depthMm; public float[] conf; public int w, h, q = 4; public float pixelMm; public Align.Flow[] flows; public boolean metric; }

    public static Out run(final Session s, File outTiff, final Stacker.Progress pr) throws IOException {
        final Out out = new Out();
        Stacker.Params p = new Stacker.Params();
        p.mode = Stacker.ASTRO; p.scale = 1; p.sharpen = 0; p.robust = false; p.sigmaClip = false;
        p.hook = new Stacker.Hook() {
            public byte[][] weights(Session ss, int[] idx, Align.Flow[] fl, int[] o, Stacker.Progress prg) throws IOException {
                final int gw = ss.w / 2, gh = ss.h / 2, n = gw * gh, K = idx.length;
                out.flows = new Align.Flow[ss.n];
                for (int k = 0; k < K; k++) out.flows[idx[k]] = fl[k];
                float[] bestV = new float[n], prevV = new float[n], nextV = new float[n], last = new float[n], sum = new float[n], tmp = new float[n];
                byte[] bestJ = new byte[n];
                int[] byFrame = new int[ss.n]; java.util.Arrays.fill(byFrame, -1);
                for (int k = 0; k < K; k++) byFrame[idx[k]] = k;
                for (int j = 0; j < ss.n; j++) { // sweep order
                    int k = byFrame[j]; if (k < 0) continue;
                    Align.Pyr py = new Align.Pyr(); py.n = 1; py.w = new int[]{gw}; py.h = new int[]{gh}; py.im = new float[][]{ss.gray(j)};
                    float[] g = Align.warp(py, 0, fl[k], 1f), fm = new float[n];
                    for (int y = 1; y < gh - 1; y++) for (int x = 1; x < gw - 1; x++) {
                        int i = y * gw + x; float c = g[i], v = Math.abs(2 * c - g[i - 1] - g[i + 1]) + Math.abs(2 * c - g[i - gw] - g[i + gw]);
                        fm[i] = v != v ? 0f : v;
                    }
                    Align.box(fm, gw, gh, 4, tmp);
                    for (int i = 0; i < n; i++) {
                        float v = fm[i]; sum[i] += v;
                        if ((bestJ[i] & 255) == j - 1 && j > 0) nextV[i] = v;
                        if (v > bestV[i]) { bestV[i] = v; bestJ[i] = (byte) j; prevV[i] = last[i]; nextV[i] = 0; }
                        last[i] = v;
                    }
                    prg.on("align", 0.5f + 0.5f * (j + 1) / ss.n);
                }
                // sub-frame depth index + confidence
                float[] d = new float[n], cf = new float[n];
                for (int i = 0; i < n; i++) {
                    float v = bestV[i], a = prevV[i], b = nextV[i], den = a - 2 * v + b, off = 0;
                    if (den < -1e-6f && a > 0 && b > 0) off = Math.max(-0.5f, Math.min(0.5f, 0.5f * (a - b) / den));
                    d[i] = (bestJ[i] & 255) + off;
                    float mean = sum[i] / Math.max(1, K);
                    cf[i] = v < 1.2f ? 0f : Math.min(1f, (v / (mean + 0.3f) - 1f) * 0.6f) + 0.001f;
                }
                // confidence-weighted smoothing (fills textureless areas from their surroundings)
                float[] nu = new float[n], de = new float[n];
                for (int it = 0; it < 3; it++) {
                    for (int i = 0; i < n; i++) { nu[i] = d[i] * cf[i]; de[i] = cf[i]; }
                    int r = it == 0 ? 12 : 5; Align.box(nu, gw, gh, r, tmp); Align.box(de, gw, gh, r, tmp);
                    for (int i = 0; i < n; i++) { float sm = de[i] > 1e-6f ? nu[i] / de[i] : d[i]; float t = it == 0 ? Math.min(1f, cf[i] * 1.5f) : 0.5f; d[i] = sm + (d[i] - sm) * t; if (it == 0) cf[i] = Math.max(cf[i], 0.02f); }
                }
                // weight maps at quarter resolution: blend the two frames adjacent to the depth index
                final int ds = K > 40 ? 4 : 2;            // long stacks: coarser weight maps to bound memory
                final int mw = Math.max(1, gw / ds), mh = Math.max(1, gh / ds);
                float[] dq = new float[mw * mh], cq = new float[mw * mh];
                for (int y = 0; y < mh; y++) for (int x = 0; x < mw; x++) {
                    float sd = 0, sc = 0; int cn = 0;
                    for (int b = 0; b < ds; b++) for (int a = 0; a < ds; a++) { int xx = Math.min(gw - 1, ds * x + a), yy = Math.min(gh - 1, ds * y + b); sd += d[yy * gw + xx]; sc += cf[yy * gw + xx]; cn++; }
                    dq[y * mw + x] = sd / cn; cq[y * mw + x] = sc / cn;
                }
                out.q = 2 * ds;
                byte[][] wm = new byte[K][mw * mh];
                for (int k = 0; k < K; k++) { int j = idx[k]; for (int i = 0; i < mw * mh; i++) { float t = 1f - Math.abs(dq[i] - j); wm[k][i] = (byte) (t <= 0 ? 0 : Math.round(Math.min(1f, t) * 255f)); } }
                { // 3x3 median: removes isolated spikes from the depth map
                    float[] md = new float[mw * mh], v9 = new float[9];
                    for (int y = 0; y < mh; y++) for (int x = 0; x < mw; x++) {
                        int c = 0;
                        for (int b = -1; b <= 1; b++) for (int a2 = -1; a2 <= 1; a2++) v9[c++] = dq[Math.max(0, Math.min(mh - 1, y + b)) * mw + Math.max(0, Math.min(mw - 1, x + a2))];
                        java.util.Arrays.sort(v9); md[y * mw + x] = v9[4];
                    }
                    dq = md;
                }
                // metric depth
                out.w = mw; out.h = mh; out.conf = cq; out.depthMm = new float[mw * mh];
                float[] fo = ss.focus; double meanD = 0; int cnt = 0;
                for (int i = 0; i < mw * mh; i++) {
                    float mm = dq[i];
                    if (fo != null && fo.length >= 2) {
                        float fi = Math.max(0, Math.min(fo.length - 1.001f, dq[i])); int i0 = (int) fi;
                        float dio = fo[i0] + (fo[i0 + 1] - fo[i0]) * (fi - i0);
                        mm = 1000f / Math.max(0.5f, dio);
                    }
                    out.depthMm[i] = mm; meanD += mm; cnt++;
                }
                meanD /= Math.max(1, cnt);
                out.pixelMm = ss.focalMm > 0 && ss.sensorWmm > 0 && fo != null && fo.length >= 2 ? (float) (ss.sensorWmm * Math.max(1.0, meanD - ss.focalMm) / ss.focalMm / mw) : 0f;
                out.metric = out.pixelMm > 0;
                o[0] = mw; o[1] = mh; o[2] = 2 * ds;
                return wm;
            }
        };
        out.res = Stacker.run(s, p, outTiff, pr);
        return out;
    }

    /** Height field (mm, up = towards the camera) from the depth map, cropped like the output image, decimated to <= maxSide. */
    public static float[] heights(Out o, Session s, int maxSide, int[] dim, float[] pix) {
        int x0 = s.cropX / o.q, y0 = s.cropY / o.q, cw = Math.max(2, Math.min(o.w - x0, s.cropW / o.q)), ch = Math.max(2, Math.min(o.h - y0, s.cropH / o.q));
        int step = Math.max(1, (int) Math.ceil(Math.max(cw, ch) / (float) maxSide)), w = cw / step, h = ch / step;
        float[] z = new float[w * h]; float far = -Float.MAX_VALUE;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { float v = o.depthMm[(y0 + y * step) * o.w + x0 + x * step]; z[y * w + x] = v; far = Math.max(far, v); }
        for (int i = 0; i < z.length; i++) z[i] = far - z[i];
        dim[0] = w; dim[1] = h; pix[0] = o.pixelMm > 0 ? o.pixelMm * step : 0f;
        return z;
    }

    /** One focal plane, registered to the reference, as ARGB pixels of the output crop scaled to ow x oh. */
    public static int[] plane(Session s, int j, Align.Flow f, int ow, int oh) throws IOException {
        int w = s.w, h = s.h, cw = w / 2, chh = h / 2;
        byte[] y = new byte[w * h], u = new byte[cw * chh], v = new byte[cw * chh];
        RandomAccessFile rf = new RandomAccessFile(s.frame(j), "r");
        try { rf.readFully(y); rf.readFully(u); rf.readFully(v); } finally { rf.close(); }
        int[] px = new int[ow * oh];
        float[] a = f != null ? f.aff : new float[6];
        for (int r = 0; r < oh; r++) {
            float Y = s.cropY + (r + 0.5f) * s.cropH / oh - 0.5f, gj = (Y + 0.5f) / Align.NS - 0.5f;
            for (int c = 0; c < ow; c++) {
                float X = s.cropX + (c + 0.5f) * s.cropW / ow - 0.5f, gi = (X + 0.5f) / Align.NS - 0.5f;
                float uu = X + a[0] + a[1] * gi + a[2] * gj, vv = Y + a[3] + a[4] * gi + a[5] * gj;
                if (uu < 0) uu = 0; else if (uu > w - 1.001f) uu = w - 1.001f;
                if (vv < 0) vv = 0; else if (vv > h - 1.001f) vv = h - 1.001f;
                int iu = (int) uu, iv = (int) vv; float fu = uu - iu, fv = vv - iv; int p = iv * w + iu;
                float t = (y[p] & 255) + ((y[p + 1] & 255) - (y[p] & 255)) * fu, b = (y[p + w] & 255) + ((y[p + w + 1] & 255) - (y[p + w] & 255)) * fu;
                float yv = t + (b - t) * fv; int pc = Math.min(chh - 1, iv / 2) * cw + Math.min(cw - 1, iu / 2);
                float cb = (u[pc] & 255) - 128f, cr = (v[pc] & 255) - 128f;
                int R = (int) (yv + 1.402f * cr), G = (int) (yv - 0.344136f * cb - 0.714136f * cr), B = (int) (yv + 1.772f * cb);
                px[r * ow + c] = 0xFF000000 | (R < 0 ? 0 : R > 255 ? 255 : R) << 16 | (G < 0 ? 0 : G > 255 ? 255 : G) << 8 | (B < 0 ? 0 : B > 255 ? 255 : B);
            }
        }
        return px;
    }

    /** Rotate a row-major grid clockwise by rot degrees (0/90/180/270). dim is updated. */
    public static float[] rotate(float[] z, int[] dim, int rot) {
        int w = dim[0], h = dim[1];
        if (rot == 0) return z;
        boolean sw = rot == 90 || rot == 270; int nw = sw ? h : w, nh = sw ? w : h; float[] o = new float[nw * nh];
        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
            int sx, sy;
            if (rot == 90) { sx = y; sy = h - 1 - x; } else if (rot == 180) { sx = w - 1 - x; sy = h - 1 - y; } else { sx = w - 1 - y; sy = x; }
            o[y * nw + x] = z[sy * w + sx];
        }
        dim[0] = nw; dim[1] = nh;
        return o;
    }
}
