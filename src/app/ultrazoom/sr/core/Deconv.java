package app.ultrazoom.sr.core;

import java.util.Arrays;

/** FFT-based deconvolution (Richardson-Lucy, Wiener) and PSF estimation from point sources. */
public final class Deconv {
    public static final int RL = 0, WIENER = 1;
    public static final int N = 256;        // tile size

    public static final class Plan {
        final int n, log; final float[] cos, sin; final int[] rev;
        public Plan(int n) {
            this.n = n; int l = 0; while ((1 << l) < n) l++; log = l;
            cos = new float[n / 2]; sin = new float[n / 2]; rev = new int[n];
            for (int i = 0; i < n / 2; i++) { cos[i] = (float) Math.cos(-2 * Math.PI * i / n); sin[i] = (float) Math.sin(-2 * Math.PI * i / n); }
            for (int i = 0; i < n; i++) { int r = 0; for (int b = 0; b < l; b++) if ((i & (1 << b)) != 0) r |= 1 << (l - 1 - b); rev[i] = r; }
        }
    }

    static void fft1(Plan p, float[] re, float[] im, int off, boolean inv) {
        final int n = p.n;
        for (int i = 0; i < n; i++) { int j = p.rev[i]; if (j > i) { float t = re[off + i]; re[off + i] = re[off + j]; re[off + j] = t; t = im[off + i]; im[off + i] = im[off + j]; im[off + j] = t; } }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1, step = n / len;
            for (int i = 0; i < n; i += len) {
                for (int k = 0; k < half; k++) {
                    float wr = p.cos[k * step], wi = inv ? -p.sin[k * step] : p.sin[k * step];
                    int a = off + i + k, b = a + half;
                    float xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi;
                }
            }
        }
    }

    static void fft2(Plan p, float[] re, float[] im, boolean inv) {
        final int n = p.n;
        for (int y = 0; y < n; y++) fft1(p, re, im, y * n, inv);
        float[] tr = new float[n], ti = new float[n];
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) { tr[y] = re[y * n + x]; ti[y] = im[y * n + x]; }
            fft1(p, tr, ti, 0, inv);
            for (int y = 0; y < n; y++) { re[y * n + x] = tr[y]; im[y * n + x] = ti[y]; }
        }
        if (inv) { float s = 1f / (n * n); for (int i = 0; i < n * n; i++) { re[i] *= s; im[i] *= s; } }
    }

    public static float[] gaussianPsf(float sigma, int size) {
        float[] k = new float[size * size]; int c = size / 2; double s = 0;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            double d = (x - c) * (x - c) + (y - c) * (y - c);
            k[y * size + x] = (float) Math.exp(-d / (2.0 * sigma * sigma)); s += k[y * size + x];
        }
        for (int i = 0; i < k.length; i++) k[i] /= (float) s;
        return k;
    }

    /** Resample a PSF by factor f (<1 shrinks), keeping it centred and normalised. Size stays odd. */
    public static float[] scalePsf(float[] psf, int size, float f, int[] outSize) {
        int ns = Math.max(3, ((int) Math.ceil(size * f)) | 1);
        float[] o = new float[ns * ns]; float c = size / 2, nc = ns / 2; double s = 0;
        for (int y = 0; y < ns; y++) for (int x = 0; x < ns; x++) {
            float u = (x - nc) / f + c, v = (y - nc) / f + c;
            int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
            if (iu < 0 || iv < 0 || iu >= size - 1 || iv >= size - 1) continue;
            float fu = u - iu, fv = v - iv;
            float a = psf[iv * size + iu] * (1 - fu) + psf[iv * size + iu + 1] * fu, b = psf[(iv + 1) * size + iu] * (1 - fu) + psf[(iv + 1) * size + iu + 1] * fu;
            o[y * ns + x] = a * (1 - fv) + b * fv; s += o[y * ns + x];
        }
        if (s <= 0) { o[(ns / 2) * ns + ns / 2] = 1; s = 1; }
        for (int i = 0; i < o.length; i++) o[i] /= (float) s;
        outSize[0] = ns;
        return o;
    }

    /** Full width at half maximum (pixels) estimated from second moments. */
    public static float fwhm(float[] psf, int size) {
        double s = 0, m2 = 0; int c = size / 2;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) { double v = psf[y * size + x]; s += v; m2 += v * ((x - c) * (x - c) + (y - c) * (y - c)); }
        return s > 0 ? (float) (2.3548 * Math.sqrt(m2 / s / 2.0)) : 0f;
    }

    /** Extract a PSF around a point source near (px,py) of a linear luminance image. Returns null if unusable. */
    public static float[] psfFromPoint(float[] lum, int w, int h, int px, int py, int size, int search) {
        int c = size / 2, bx = -1, by = -1; float best = -1;
        for (int y = Math.max(c, py - search); y <= Math.min(h - 1 - c, py + search); y++)
            for (int x = Math.max(c, px - search); x <= Math.min(w - 1 - c, px + search); x++)
                if (lum[y * w + x] > best) { best = lum[y * w + x]; bx = x; by = y; }
        if (bx < 0) return null;
        float[] p = new float[size * size], border = new float[4 * size]; int nb = 0;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            float v = lum[(by - c + y) * w + bx - c + x]; p[y * size + x] = v;
            if (x == 0 || y == 0 || x == size - 1 || y == size - 1) border[nb++] = v;
        }
        Arrays.sort(border, 0, nb);
        float bg = border[nb / 2]; double s = 0; float rad = c;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            float r = (float) Math.sqrt((x - c) * (x - c) + (y - c) * (y - c)) / rad;
            float win = r >= 1 ? 0 : r < 0.6f ? 1 : 0.5f * (1 + (float) Math.cos(Math.PI * (r - 0.6f) / 0.4f));
            float v = Math.max(0f, p[y * size + x] - bg) * win; p[y * size + x] = v; s += v;
        }
        if (s <= 1e-6 || best - bg < 0.02f) return null;
        for (int i = 0; i < p.length; i++) p[i] /= (float) s;
        return p;
    }

    /** Average PSF from the brightest isolated, unsaturated point sources. Returns null if none found. */
    public static float[] psfAuto(float[] lum, int w, int h, int size, int[] found) {
        int c = size / 2;
        float[] smp = new float[Math.max(1, (w / 7) * (h / 7))]; int ns = 0;
        for (int y = 3; y < h; y += 7) for (int x = 3; x < w; x += 7) if (ns < smp.length) smp[ns++] = lum[y * w + x];
        Arrays.sort(smp, 0, ns);
        float med = smp[ns / 2], mad = Math.max(1e-4f, smp[ns * 3 / 4] - med);
        float thr = med + 10f * mad;
        final int MAXC = 16; int[] cx = new int[MAXC], cyy = new int[MAXC]; float[] cv = new float[MAXC]; int nc = 0;
        for (int y = size; y < h - size; y++) for (int x = size; x < w - size; x++) {
            float v = lum[y * w + x];
            if (v < thr || v > 0.85f) continue;
            boolean ok = true;
            for (int b = -c; b <= c && ok; b += 1) for (int a = -c; a <= c; a++) {
                float o = lum[(y + b) * w + x + a];
                if (o > v || (o == v && (b < 0 || (b == 0 && a < 0)))) { ok = false; break; }
            }
            if (!ok) continue;
            int at = nc < MAXC ? nc++ : -1;
            if (at < 0) { int mn = 0; for (int i = 1; i < MAXC; i++) if (cv[i] < cv[mn]) mn = i; if (cv[mn] < v) at = mn; }
            if (at >= 0) { cx[at] = x; cyy[at] = y; cv[at] = v; }
        }
        float[] acc = new float[size * size]; int used = 0;
        for (int i = 0; i < nc; i++) {
            float[] p = psfFromPoint(lum, w, h, cx[i], cyy[i], size, 0);
            if (p == null) continue;
            float fw = fwhm(p, size);
            if (fw > size / 2.5f || fw < 0.5f) continue;
            for (int k = 0; k < acc.length; k++) acc[k] += p[k];
            used++;
        }
        found[0] = used;
        if (used == 0) return null;
        for (int k = 0; k < acc.length; k++) acc[k] /= used;
        return acc;
    }

    /** Frequency response of a PSF placed at the origin of an NxN tile. Returns {re, im}. */
    public static float[][] otf(Plan pl, float[] psf, int size) {
        int n = pl.n, c = size / 2;
        float[] re = new float[n * n], im = new float[n * n];
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            int yy = (y - c + n) % n, xx = (x - c + n) % n;
            re[yy * n + xx] += psf[y * size + x];
        }
        fft2(pl, re, im, false);
        return new float[][]{re, im};
    }

    /** Deconvolve one NxN tile in place. */
    public static void tile(Plan pl, float[] img, float[][] H, int method, int iters, float k) {
        int n = pl.n, nn = n * n;
        float[] hr = H[0], hi = H[1];
        float[] re = new float[nn], im = new float[nn];
        if (method == WIENER) {
            System.arraycopy(img, 0, re, 0, nn);
            fft2(pl, re, im, false);
            for (int i = 0; i < nn; i++) {
                float d = hr[i] * hr[i] + hi[i] * hi[i] + k;
                float a = (re[i] * hr[i] + im[i] * hi[i]) / d, b = (im[i] * hr[i] - re[i] * hi[i]) / d;
                re[i] = a; im[i] = b;
            }
            fft2(pl, re, im, true);
            for (int i = 0; i < nn; i++) img[i] = Math.max(0f, re[i]);
            return;
        }
        float[] est = new float[nn];
        for (int i = 0; i < nn; i++) est[i] = Math.max(1e-5f, img[i]);
        for (int it = 0; it < iters; it++) {
            System.arraycopy(est, 0, re, 0, nn); Arrays.fill(im, 0f);
            fft2(pl, re, im, false);
            for (int i = 0; i < nn; i++) { float a = re[i] * hr[i] - im[i] * hi[i], b = re[i] * hi[i] + im[i] * hr[i]; re[i] = a; im[i] = b; }
            fft2(pl, re, im, true);
            for (int i = 0; i < nn; i++) { re[i] = Math.max(1e-5f, img[i]) / Math.max(1e-5f, re[i]); im[i] = 0f; }
            fft2(pl, re, im, false);
            for (int i = 0; i < nn; i++) { float a = re[i] * hr[i] + im[i] * hi[i], b = im[i] * hr[i] - re[i] * hi[i]; re[i] = a; im[i] = b; }
            fft2(pl, re, im, true);
            for (int i = 0; i < nn; i++) { float r = re[i]; r = r < 0.2f ? 0.2f : r > 5f ? 5f : r; est[i] *= r; }
        }
        System.arraycopy(est, 0, img, 0, nn);
    }

    public interface Progress { void on(float frac); boolean cancelled(); }

    static float toLin(float v) { return v <= 0 ? 0 : (float) Math.pow(v, 2.2); }

    /**
     * Deconvolve the luminance of gamma-encoded RGB planes (0..1) in place and re-apply the gain to colour.
     * amount blends the result with the original (0..1).
     */
    public static void apply(final float[][] rgb, final int w, final int h, final float[] psf, final int size,
                             final int method, final int iters, final float k, final float amount, final boolean bw, final Progress pr) {
        final float[] lin = new float[w * h], out = new float[w * h];
        for (int i = 0; i < w * h; i++) lin[i] = toLin(0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i]);
        final Plan pl = new Plan(N);
        final float[][] H = otf(pl, psf, size);
        final int m = Math.min(N / 4, Math.max(12, size)), stepT = N - 2 * m;
        final int tx = (w + stepT - 1) / stepT, ty = (h + stepT - 1) / stepT;
        final int[] done = {0};
        Par.range(0, tx * ty, new Par.Body() {
            public void run(int t) {
                if (pr != null && pr.cancelled()) return;
                int x0 = (t % tx) * stepT - m, y0 = (t / tx) * stepT - m;
                float[] tl = new float[N * N];
                for (int y = 0; y < N; y++) {
                    int sy = y0 + y; if (sy < 0) sy = -sy; if (sy >= h) sy = 2 * h - 2 - sy; sy = sy < 0 ? 0 : sy >= h ? h - 1 : sy;
                    for (int x = 0; x < N; x++) {
                        int sx = x0 + x; if (sx < 0) sx = -sx; if (sx >= w) sx = 2 * w - 2 - sx; sx = sx < 0 ? 0 : sx >= w ? w - 1 : sx;
                        tl[y * N + x] = lin[sy * w + sx];
                    }
                }
                tile(pl, tl, H, method, iters, k);
                for (int y = m; y < N - m; y++) {
                    int sy = y0 + y; if (sy < 0 || sy >= h) continue;
                    for (int x = m; x < N - m; x++) { int sx = x0 + x; if (sx >= 0 && sx < w) out[sy * w + sx] = tl[y * N + x]; }
                }
                if (pr != null) synchronized (done) { done[0]++; pr.on(done[0] / (float) (tx * ty)); }
            }
        });
        for (int i = 0; i < w * h; i++) {
            float a = lin[i] + 1e-4f, b = out[i] + 1e-4f;
            float r = (float) Math.pow(b / a, 1 / 2.2); r = r < 0.3f ? 0.3f : r > 3.5f ? 3.5f : r;
            r = 1f + (r - 1f) * amount;
            if (bw) { float l = (0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i]) * r; rgb[0][i] = rgb[1][i] = rgb[2][i] = Math.min(1f, l); }
            else { rgb[0][i] = Math.min(1f, rgb[0][i] * r); rgb[1][i] = Math.min(1f, rgb[1][i] * r); rgb[2][i] = Math.min(1f, rgb[2][i] * r); }
        }
    }

    /** Levels / stretch: black point, white point and midtone gamma (asinh-like for g > 1). In place. */
    public static void stretch(float[][] rgb, int n, float black, float white, float mid) {
        float sc = 1f / Math.max(1e-4f, white - black);
        float[] lutv = new float[1025];
        for (int i = 0; i <= 1024; i++) {
            float v = i / 1024f;
            lutv[i] = mid == 1f ? v : (float) ((mid - 1) * v / ((2 * mid - 1) * v - mid)); // midtone transfer function
            if (mid != 1f) lutv[i] = Math.max(0f, Math.min(1f, mtf(1f / (1f + mid), v)));
        }
        for (int c = 0; c < 3; c++) for (int i = 0; i < n; i++) {
            float v = (rgb[c][i] - black) * sc; v = v < 0 ? 0 : v > 1 ? 1 : v;
            float t = v * 1024f; int k = (int) t; if (k >= 1024) k = 1023;
            rgb[c][i] = lutv[k] + (lutv[k + 1] - lutv[k]) * (t - k);
        }
    }

    /** PixInsight-style midtones transfer function; m in (0,1), m=0.5 is identity. */
    public static float mtf(float m, float x) {
        if (x <= 0) return 0; if (x >= 1) return 1;
        return (m - 1) * x / ((2 * m - 1) * x - m);
    }

    /** Unsharp mask on luminance, in place. */
    public static void unsharp(float[][] rgb, int w, int h, float sigma, float amount) {
        int r = Math.max(1, (int) Math.ceil(sigma * 2.5f));
        float[] k = new float[2 * r + 1]; float s = 0;
        for (int i = -r; i <= r; i++) { k[i + r] = (float) Math.exp(-i * i / (2 * sigma * sigma)); s += k[i + r]; }
        for (int i = 0; i < k.length; i++) k[i] /= s;
        float[] L = new float[w * h], T = new float[w * h];
        for (int i = 0; i < w * h; i++) L[i] = 0.299f * rgb[0][i] + 0.587f * rgb[1][i] + 0.114f * rgb[2][i];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float a = 0; for (int t = -r; t <= r; t++) { int xx = x + t; xx = xx < 0 ? 0 : xx >= w ? w - 1 : xx; a += k[t + r] * L[y * w + xx]; }
            T[y * w + x] = a;
        }
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float a = 0; for (int t = -r; t <= r; t++) { int yy = y + t; yy = yy < 0 ? 0 : yy >= h ? h - 1 : yy; a += k[t + r] * T[yy * w + x]; }
            float d = amount * (L[y * w + x] - a); int i = y * w + x;
            rgb[0][i] = Math.max(0f, Math.min(1f, rgb[0][i] + d)); rgb[1][i] = Math.max(0f, Math.min(1f, rgb[1][i] + d)); rgb[2][i] = Math.max(0f, Math.min(1f, rgb[2][i] + d));
        }
    }
}
