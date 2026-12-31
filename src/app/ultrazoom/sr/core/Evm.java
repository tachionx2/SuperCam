package app.ultrazoom.sr.core;

/**
 * Eulerian video magnification (Wu et al., MIT 2012), streaming version: spatial pyramid + temporal IIR band-pass
 * (difference of two first-order low-pass filters) + amplification. Motion mode works on a Laplacian pyramid of the
 * luminance; colour mode on a coarse Gaussian level of all channels (blood-flow / pulse).
 */
public final class Evm {
    public float lowHz = 0.8f, highHz = 2.5f, alpha = 30f; public boolean color;
    private final int w, h, L; private final int[] lw, lh;
    private float[][] lp1, lp2;      // per level temporal low-pass states (luminance)
    private float[][] c1, c2;        // colour-mode states for Y,U,V at the coarse level
    private boolean init;
    private final float[] sig = new float[256], sdt = new float[256]; private int sn;

    public Evm(int w, int h) {
        this.w = w; this.h = h; int l = 1, a = w, b = h;
        while (Math.min(a, b) >= 24 && l < 6) { a /= 2; b /= 2; l++; }
        L = l; lw = new int[L]; lh = new int[L]; lw[0] = w; lh[0] = h;
        for (int i = 1; i < L; i++) { lw[i] = Math.max(1, lw[i - 1] / 2); lh[i] = Math.max(1, lh[i - 1] / 2); }
    }

    public void reset() { init = false; sn = 0; }

    private static float[] down(float[] a, int w, int h, int nw, int nh) {
        float[] b = new float[nw * nh];
        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) { int x1 = Math.min(w - 1, 2 * x + 1), y1 = Math.min(h - 1, 2 * y + 1); b[y * nw + x] = 0.25f * (a[2 * y * w + 2 * x] + a[2 * y * w + x1] + a[y1 * w + 2 * x] + a[y1 * w + x1]); }
        return b;
    }

    private static float[] up(float[] a, int w, int h, int nw, int nh) {
        float[] o = new float[nw * nh];
        for (int y = 0; y < nh; y++) { float fy = (y + 0.5f) * h / nh - 0.5f; for (int x = 0; x < nw; x++) o[y * nw + x] = Hdr.bil(a, w, h, (x + 0.5f) * w / nw - 0.5f, fy); }
        return o;
    }

    /** Process one frame in place (ARGB). dt = seconds since the previous frame. */
    public void process(int[] px, float dt) {
        int n = w * h; float[] Y = new float[n], U = new float[n], V = new float[n];
        for (int i = 0; i < n; i++) { int c = px[i]; float r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255; Y[i] = 0.299f * r + 0.587f * g + 0.114f * b; U[i] = b - Y[i]; V[i] = r - Y[i]; }
        dt = Math.max(0.005f, Math.min(0.5f, dt));
        float a1 = 1f - (float) Math.exp(-2 * Math.PI * highHz * dt), a2 = 1f - (float) Math.exp(-2 * Math.PI * lowHz * dt);
        float[][] g = new float[L][]; g[0] = Y;
        for (int l = 1; l < L; l++) g[l] = down(g[l - 1], lw[l - 1], lh[l - 1], lw[l], lh[l]);
        float meanBand = 0;
        if (color) {
            int cl = Math.min(L - 1, 3); float[][] src = {g[cl], null, null};
            float[] t = U; for (int l = 1; l <= cl; l++) t = down(t, lw[l - 1], lh[l - 1], lw[l], lh[l]); src[1] = t;
            t = V; for (int l = 1; l <= cl; l++) t = down(t, lw[l - 1], lh[l - 1], lw[l], lh[l]); src[2] = t;
            if (!init || c1 == null || c1[0].length != src[0].length) { c1 = new float[][]{src[0].clone(), src[1].clone(), src[2].clone()}; c2 = new float[][]{src[0].clone(), src[1].clone(), src[2].clone()}; lp1 = null; init = true; }
            float[][] dst = {Y, U, V};
            for (int c = 0; c < 3; c++) {
                float[] band = new float[src[c].length]; double m = 0;
                for (int i = 0; i < band.length; i++) { c1[c][i] += a1 * (src[c][i] - c1[c][i]); c2[c][i] += a2 * (src[c][i] - c2[c][i]); band[i] = c1[c][i] - c2[c][i]; m += band[i]; }
                if (c == 0) meanBand = (float) (m / band.length);
                float[] upb = band; for (int l = cl; l > 0; l--) upb = up(upb, lw[l], lh[l], lw[l - 1], lh[l - 1]);
                float k = alpha * (c == 0 ? 0.4f : 1f);
                for (int i = 0; i < n; i++) { float d = k * upb[i]; dst[c][i] += d > 60 ? 60 : d < -60 ? -60 : d; }
            }
        } else {
            if (!init || lp1 == null) { lp1 = new float[L][]; lp2 = new float[L][]; c1 = null; }
            float[] acc = null;
            for (int l = L - 1; l >= 0; l--) {
                float[] lap;
                if (l == L - 1) lap = g[l];
                else { float[] u = up(g[l + 1], lw[l + 1], lh[l + 1], lw[l], lh[l]); lap = new float[u.length]; for (int i = 0; i < u.length; i++) lap[i] = g[l][i] - u[i]; }
                if (!init || lp1[l] == null) { lp1[l] = lap.clone(); lp2[l] = lap.clone(); }
                float k = l == 0 ? 0f : l == 1 ? 0.5f * alpha : l == L - 1 ? 0f : alpha;   // finest level: noise; coarsest (DC): brightness flicker
                float[] band = new float[lap.length]; double m = 0;
                for (int i = 0; i < lap.length; i++) { lp1[l][i] += a1 * (lap[i] - lp1[l][i]); lp2[l][i] += a2 * (lap[i] - lp2[l][i]); float b = lp1[l][i] - lp2[l][i]; m += Math.abs(b); band[i] = k * b; }
                if (l == Math.min(L - 2, 2)) { meanBand = 0; int cx = lw[l] / 2, cy = lh[l] / 2; meanBand = lp1[l][cy * lw[l] + cx] - lp2[l][cy * lw[l] + cx]; }
                if (acc != null) { float[] u = up(acc, lw[l + 1], lh[l + 1], lw[l], lh[l]); for (int i = 0; i < u.length; i++) band[i] += u[i]; }
                acc = band;
            }
            init = true;
            for (int i = 0; i < n; i++) { float d = acc[i]; Y[i] += d > 90 ? 90 : d < -90 ? -90 : d; }
        }
        if (sn < sig.length) { sig[sn] = meanBand; sdt[sn++] = dt; } else { System.arraycopy(sig, 1, sig, 0, sig.length - 1); System.arraycopy(sdt, 1, sdt, 0, sdt.length - 1); sig[sig.length - 1] = meanBand; sdt[sdt.length - 1] = dt; }
        for (int i = 0; i < n; i++) {
            int r = (int) (V[i] + Y[i]), b = (int) (U[i] + Y[i]), gg = (int) ((Y[i] - 0.299f * (V[i] + Y[i]) - 0.114f * (U[i] + Y[i])) / 0.587f);
            px[i] = 0xFF000000 | (r < 0 ? 0 : r > 255 ? 255 : r) << 16 | (gg < 0 ? 0 : gg > 255 ? 255 : gg) << 8 | (b < 0 ? 0 : b > 255 ? 255 : b);
        }
    }

    /** Dominant frequency (Hz) of the band-passed signal inside the pass band, 0 if not enough data. */
    public float dominantHz() {
        if (sn < 48) return 0f;
        double T = 0; double[] t = new double[sn]; for (int i = 0; i < sn; i++) { T += sdt[i]; t[i] = T; }
        if (T < 2.5 / Math.max(0.05f, lowHz) && T < 6) return 0f;
        double best = 0, bf = 0, tot = 0; int steps = 48;
        for (int s = 0; s <= steps; s++) {
            double f = lowHz + (highHz - lowHz) * s / steps, re = 0, im = 0;
            for (int i = 0; i < sn; i++) { double ph = 2 * Math.PI * f * t[i]; re += sig[i] * Math.cos(ph); im += sig[i] * Math.sin(ph); }
            double p = re * re + im * im; tot += p; if (p > best) { best = p; bf = f; }
        }
        return best > 3.0 * tot / (steps + 1) ? (float) bf : 0f;
    }
}
