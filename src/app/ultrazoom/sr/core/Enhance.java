package app.ultrazoom.sr.core;

import java.util.Arrays;

/** Image optimisation: transform-domain denoising, background (gradient) flattening, automatic stretch, saturation. */
public final class Enhance {
    private static final float[] C = new float[64];
    static { for (int k = 0; k < 8; k++) for (int n = 0; n < 8; n++) C[k * 8 + n] = (float) ((k == 0 ? Math.sqrt(1 / 8.0) : Math.sqrt(2 / 8.0)) * Math.cos(Math.PI * (n + 0.5) * k / 8)); }

    /** Robust noise estimate (sigma) of a plane from its second differences. */
    public static float noise(float[] a, int w, int h) {
        int n = 0; float[] s = new float[Math.max(1, (w / 3) * (h / 3))];
        for (int y = 1; y < h - 1; y += 3) for (int x = 1; x < w - 1 && n < s.length; x += 3) { int i = y * w + x; s[n++] = Math.abs(4 * a[i] - a[i - 1] - a[i + 1] - a[i - w] - a[i + w]); }
        if (n < 16) return 0.01f;
        Arrays.sort(s, 0, n);
        return Math.max(1e-4f, 1.4826f * s[n / 2] / 4.472f); // sqrt(20)
    }

    /** Sliding-window 8x8 DCT hard-thresholding (Yu & Sapiro), overlapping blocks aggregated. thr = threshold on coefficients. */
    public static void dctDenoise(final float[] a, final int w, final int h, final float thr) {
        if (w < 8 || h < 8 || thr <= 0) return;
        final float[] acc = new float[w * h], wt = new float[w * h];
        final int S = 3, SH = 48, stripes = (h + SH - 1) / SH;
        for (int phase = 0; phase < 2; phase++) {
            final int ph = phase;
            Par.range(0, (stripes + 1 - ph) / 2, new Par.Body() {
                public void run(int si) {
                    int st = si * 2 + ph; float[] b = new float[64], t = new float[64];
                    for (int y0 = st * SH; y0 < Math.min(h, (st + 1) * SH); y0 += S) {
                        int y = Math.min(y0, h - 8);
                        for (int x0 = 0; x0 < w; x0 += S) {
                            int x = Math.min(x0, w - 8);
                            for (int j = 0; j < 8; j++) System.arraycopy(a, (y + j) * w + x, b, j * 8, 8);
                            for (int j = 0; j < 8; j++) for (int k = 0; k < 8; k++) { float v = 0; for (int n = 0; n < 8; n++) v += C[k * 8 + n] * b[j * 8 + n]; t[j * 8 + k] = v; }
                            for (int k = 0; k < 8; k++) for (int j = 0; j < 8; j++) { float v = 0; for (int n = 0; n < 8; n++) v += C[j * 8 + n] * t[n * 8 + k]; b[j * 8 + k] = v; }
                            int nz = 1;
                            for (int i = 1; i < 64; i++) { if (Math.abs(b[i]) < thr) b[i] = 0; else nz++; }
                            float wgt = 1f / nz;
                            for (int k = 0; k < 8; k++) for (int j = 0; j < 8; j++) { float v = 0; for (int n = 0; n < 8; n++) v += C[n * 8 + j] * b[n * 8 + k]; t[j * 8 + k] = v; }
                            for (int j = 0; j < 8; j++) for (int k = 0; k < 8; k++) { float v = 0; for (int n = 0; n < 8; n++) v += C[n * 8 + k] * t[j * 8 + n]; int q = (y + j) * w + x + k; acc[q] += wgt * v; wt[q] += wgt; }
                            if (x == w - 8) break;
                        }
                        if (y == h - 8) break;
                    }
                }
            });
        }
        for (int i = 0; i < w * h; i++) if (wt[i] > 0) a[i] = acc[i] / wt[i];
    }

    /** Luma/chroma denoising of gamma RGB planes (0..1). strength 1 = matched to the measured noise. */
    public static void denoise(float[][] rgb, int w, int h, float strength) {
        int n = w * h; float[] y = new float[n], u = new float[n], v = new float[n];
        for (int i = 0; i < n; i++) { float r = rgb[0][i], g = rgb[1][i], b = rgb[2][i]; y[i] = 0.299f * r + 0.587f * g + 0.114f * b; u[i] = b - y[i]; v[i] = r - y[i]; }
        float sy = noise(y, w, h), su = noise(u, w, h), sv = noise(v, w, h);
        dctDenoise(y, w, h, 2.7f * sy * strength); dctDenoise(u, w, h, 3.6f * su * strength); dctDenoise(v, w, h, 3.6f * sv * strength);
        for (int i = 0; i < n; i++) { float r = v[i] + y[i], b = u[i] + y[i], g = (y[i] - 0.299f * r - 0.114f * b) / 0.587f; rgb[0][i] = r; rgb[1][i] = g; rgb[2][i] = b; }
    }

    // ------------------------------------------------------------------ background flattening
    public static final class Bg { public int deg; public float[][] coef = new float[3][]; public float[] pedestal = new float[3]; }

    private static int terms(int deg) { return (deg + 1) * (deg + 2) / 2; }

    private static void basis(float x, float y, int deg, double[] o) { int k = 0; for (int i = 0; i <= deg; i++) for (int j = 0; j <= i; j++) o[k++] = Math.pow(x, i - j) * Math.pow(y, j); }

    static float lin(float v) { return v <= 0 ? 0 : (float) Math.pow(v, 2.2); }

    /**
     * Fit a low-order 2-D polynomial to the sky background of an overview image (gamma RGB), in linear light.
     * Samples are low percentiles of grid cells; cells containing objects are rejected by asymmetric robust re-weighting.
     */
    public static Bg fitBackground(float[][] rgb, int w, int h, int deg) {
        Bg bg = new Bg(); bg.deg = deg;
        int gx = Math.max(4, Math.min(28, w / 12)), gy = Math.max(4, Math.min(28, h / 12)), nt = terms(deg), nc = gx * gy;
        float[] buf = new float[(w / gx + 2) * (h / gy + 2)];
        for (int c = 0; c < 3; c++) {
            float[] sx = new float[nc], sy = new float[nc], sv = new float[nc];
            for (int cy = 0; cy < gy; cy++) for (int cx = 0; cx < gx; cx++) {
                int x0 = cx * w / gx, x1 = (cx + 1) * w / gx, y0 = cy * h / gy, y1 = (cy + 1) * h / gy, n = 0;
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) buf[n++] = rgb[c][y * w + x];
                Arrays.sort(buf, 0, n);
                int q = cy * gx + cx; sv[q] = lin(buf[Math.min(n - 1, n * 3 / 10)]); sx[q] = ((x0 + x1) * 0.5f) / w * 2 - 1; sy[q] = ((y0 + y1) * 0.5f) / h * 2 - 1;
            }
            double[] coef = new double[nt], wts = new double[nc], bs = new double[nt]; Arrays.fill(wts, 1);
            for (int it = 0; it < 6; it++) {
                double[][] A = new double[nt][nt + 1];
                for (int q = 0; q < nc; q++) { basis(sx[q], sy[q], deg, bs); for (int i = 0; i < nt; i++) { for (int j = 0; j < nt; j++) A[i][j] += wts[q] * bs[i] * bs[j]; A[i][nt] += wts[q] * bs[i] * sv[q]; } }
                for (int i = 0; i < nt; i++) A[i][i] += 1e-9;
                coef = solve(A, nt);
                float[] res = new float[nc], ab = new float[nc];
                for (int q = 0; q < nc; q++) { basis(sx[q], sy[q], deg, bs); double m = 0; for (int i = 0; i < nt; i++) m += coef[i] * bs[i]; res[q] = (float) (sv[q] - m); ab[q] = Math.abs(res[q]); }
                Arrays.sort(ab); float sc = Math.max(1e-5f, 1.4826f * ab[nc / 2]);
                for (int q = 0; q < nc; q++) { double t = res[q] / sc; wts[q] = t > 0 ? 1.0 / (1.0 + t * t) : 1.0 / (1.0 + 0.1 * t * t); }
            }
            bg.coef[c] = new float[nt]; for (int i = 0; i < nt; i++) bg.coef[c][i] = (float) coef[i];
            float[] ms = new float[nc];
            for (int q = 0; q < nc; q++) { basis(sx[q], sy[q], deg, bs); double m = 0; for (int i = 0; i < nt; i++) m += coef[i] * bs[i]; ms[q] = (float) m; }
            Arrays.sort(ms); bg.pedestal[c] = Math.max(0f, ms[0]);
        }
        float p = Math.min(bg.pedestal[0], Math.min(bg.pedestal[1], bg.pedestal[2]));   // neutral sky: same pedestal for the three channels
        bg.pedestal[0] = bg.pedestal[1] = bg.pedestal[2] = p;
        return bg;
    }

    private static double[] solve(double[][] a, int n) {
        for (int c = 0; c < n; c++) {
            int p = c; for (int r = c + 1; r < n; r++) if (Math.abs(a[r][c]) > Math.abs(a[p][c])) p = r;
            double[] t = a[c]; a[c] = a[p]; a[p] = t;
            if (Math.abs(a[c][c]) < 1e-14) continue;
            for (int r = 0; r < n; r++) if (r != c) { double m = a[r][c] / a[c][c]; for (int k = c; k <= n; k++) a[r][k] -= m * a[c][k]; }
        }
        double[] x = new double[n]; for (int i = 0; i < n; i++) x[i] = Math.abs(a[i][i]) < 1e-14 ? 0 : a[i][n] / a[i][i];
        return x;
    }

    /** Subtract the background model from a tile (origin x0,y0, sampling step) of an image of size W x H. */
    public static void flatten(float[][] rgb, int w, int h, int x0, int y0, int step, int W, int H, Bg bg) {
        int nt = terms(bg.deg); double[] bs = new double[nt];
        float[] g = new float[2049]; for (int i = 0; i <= 2048; i++) g[i] = (float) Math.pow(i / 2048.0, 1 / 2.2);
        float[] row = new float[w];
        for (int c = 0; c < 3; c++) for (int y = 0; y < h; y++) {
            float ny = (y0 + (y + 0.5f) * step) / H * 2 - 1;
            for (int x = 0; x < w; x += 8) { // the model is smooth: evaluate every 8th pixel and interpolate
                basis((x0 + (x + 0.5f) * step) / W * 2 - 1, ny, bg.deg, bs); double m = 0; for (int i = 0; i < nt; i++) m += bg.coef[c][i] * bs[i]; row[x] = (float) m;
            }
            int lastX = ((w - 1) / 8) * 8;
            for (int x = 0; x < w; x++) {
                int xa = (x / 8) * 8, xb = Math.min(lastX, xa + 8); float m = xa == xb ? row[xa] : row[xa] + (row[xb] - row[xa]) * (x - xa) / 8f;
                float v = lin(rgb[c][y * w + x]) - m + bg.pedestal[c] * 0.25f;
                v = v <= 0 ? 0 : v >= 1 ? 1 : v; float t = v * 2048f; int k = (int) t; if (k >= 2048) k = 2047;
                rgb[c][y * w + x] = g[k] + (g[k + 1] - g[k]) * (t - k);
            }
        }
    }

    /** Automatic stretch parameters {black, white, mid} for Deconv.stretch. mode 1 = levels (percentiles), 2 = astro (screen transfer function). */
    public static float[] autoStretch(float[][] rgb, int n, int mode) {
        int[] hist = new int[4096];
        for (int i = 0; i < n; i++) { float l = 0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i]; hist[Math.max(0, Math.min(4095, (int) (l * 4095f)))]++; }
        float p005 = pct(hist, n, 0.004f), p50 = pct(hist, n, 0.5f), p997 = pct(hist, n, 0.998f);
        if (mode == 1) return new float[]{p005, Math.max(p005 + 0.05f, p997), 1f};
        int[] dev = new int[4096]; for (int i = 0; i < 4096; i++) dev[Math.min(4095, Math.abs(i - (int) (p50 * 4095f)))] += hist[i];
        float mad = pct(dev, n, 0.5f) * 1.4826f;
        float black = Math.max(0f, p50 - 2.8f * mad), x = Math.max(1e-4f, (p50 - black) / Math.max(1e-4f, 1f - black));
        float m = Deconv.mtf(0.20f, x); m = Math.max(0.001f, Math.min(0.5f, m));
        return new float[]{black, 1f, 1f / m - 1f};
    }

    private static float pct(int[] h, int n, float p) { long c = 0, t = (long) (n * p); for (int i = 0; i < h.length; i++) { c += h[i]; if (c >= t) return i / (float) (h.length - 1); } return 1f; }

    public static void saturation(float[][] rgb, int n, float s) {
        for (int i = 0; i < n; i++) {
            float l = 0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i];
            for (int c = 0; c < 3; c++) { float v = l + (rgb[c][i] - l) * s; rgb[c][i] = v < 0 ? 0 : v > 1 ? 1 : v; }
        }
    }
}
