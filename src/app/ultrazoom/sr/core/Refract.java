package app.ultrazoom.sr.core;

/**
 * Refractive index of a clear liquid from the way a filled cylindrical glass magnifies a regular dot pattern placed against
 * its back wall. The cylinder is a lens only horizontally: the horizontal period of the pattern is stretched by about
 * n / (2 - n) while the vertical period is not, so the ratio of the two periods measures n without knowing the pattern
 * pitch, the zoom or the pixel size. A reading taken with water in the same glass removes glass and distance effects.
 */
public final class Refract {
    private Refract() { }

    public static final double N_WATER = 1.3330;
    // ethanol - water at 20 C, sodium D line: % vol (from % mass and density) and refractive index, up to the range where n still rises clearly
    private static final double[] VOL = {0, 12.44, 24.55, 36.25, 47.39, 57.89, 67.74}, NI = {1.3330, 1.3395, 1.3469, 1.3535, 1.3583, 1.3616, 1.3638};

    /** Result of a pattern measurement: periods in pixels, their ratio (horizontal / vertical) and the share of the signal in each fundamental. */
    public static final class Reading { public double px, py, ratio, qx, qy; public boolean ok; }

    /** Period of the strongest regular component of a profile, with its share of the (detrended) signal energy. */
    private static double[] period(double[] s, double minP, double maxP) {
        int n = s.length; double[] d = new double[n]; double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = 0; i < n; i++) { sx += i; sy += s[i]; sxx += (double) i * i; sxy += i * s[i]; }
        double b = (n * sxy - sx * sy) / Math.max(1e-12, n * sxx - sx * sx), a = (sy - b * sx) / n, e = 0;
        for (int i = 0; i < n; i++) { double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / n); d[i] = (s[i] - a - b * i) * w; e += d[i] * d[i]; }
        if (e < 1e-12) return new double[]{0, 0};
        double f0 = 1 / maxP, f1 = 1 / minP, best = -1, bf = f0; int steps = Math.max(64, 8 * n);
        for (int k = 0; k <= steps; k++) { double f = f0 + (f1 - f0) * k / steps, p = power(d, f); if (p > best) { best = p; bf = f; } }
        double lo = Math.max(f0, bf - (f1 - f0) / steps), hi = Math.min(f1, bf + (f1 - f0) / steps);
        for (int it = 0; it < 40; it++) { double m1 = lo + (hi - lo) * 0.382, m2 = lo + (hi - lo) * 0.618; if (power(d, m1) > power(d, m2)) hi = m2; else lo = m1; }
        bf = 0.5 * (lo + hi);
        return new double[]{1 / bf, Math.min(1, 2 * power(d, bf) / (e * 0.375 * n))};   // 0.375 n = energy gain of the Hann window
    }

    private static double power(double[] d, double f) { double c = 0, s = 0, w = 2 * Math.PI * f; for (int i = 0; i < d.length; i++) { c += d[i] * Math.cos(w * i); s += d[i] * Math.sin(w * i); } return c * c + s * s; }

    /** Measure the horizontal and vertical period of a dot lattice in a luminance patch (row-major, w x h). */
    public static Reading measure(float[] lum, int w, int h) {
        Reading r = new Reading(); if (w < 24 || h < 24) return r;
        double[] col = new double[w], row = new double[h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { double v = lum[y * w + x]; col[x] += v / h; row[y] += v / w; }
        double[] a = period(col, 4, w / 2.5), b = period(row, 4, h / 2.5);
        r.px = a[0]; r.qx = a[1]; r.py = b[0]; r.qy = b[1]; r.ratio = r.py > 0 ? r.px / r.py : 0;
        r.ok = r.qx > 0.25 && r.qy > 0.25 && r.px > 0 && r.py > 0;
        return r;
    }

    /**
     * Expected period ratio for a liquid of index n in a thin-walled cylinder, pattern on the back wall, camera at
     * `dist` glass radii from the front wall (paraxial): horizontal image at 2R/(2-n) with magnification n/(2-n),
     * vertical image at the apparent depth 2R/n with magnification 1.
     */
    public static double ratioFor(double n, double dist) { return n / (2 - n) * (dist + 2 / n) / (dist + 2 / (2 - n)); }

    /** Index from a measured ratio; `waterRatio` (same glass, same distance, water inside) cancels glass and set-up errors, pass 0 if not available. */
    public static double index(double ratio, double waterRatio, double dist) {
        double target = waterRatio > 0 ? ratio / waterRatio * ratioFor(N_WATER, dist) : ratio, lo = 1.0, hi = 1.9;
        for (int i = 0; i < 60; i++) { double m = 0.5 * (lo + hi); if (ratioFor(m, dist) < target) lo = m; else hi = m; }
        return 0.5 * (lo + hi);
    }

    /** Ethanol content (% vol, 20 C) of a pure water-ethanol mixture with this index; -1 below water, 100 above the unambiguous range (about 68 %). */
    public static double ethanol(double n) {
        if (n < NI[0] - 0.0015) return -1;
        if (n <= NI[0]) return 0;
        for (int i = 1; i < NI.length; i++) if (n <= NI[i]) return VOL[i - 1] + (VOL[i] - VOL[i - 1]) * (n - NI[i - 1]) / (NI[i] - NI[i - 1]);
        return 100;
    }

    /** Dot lattice to print or show on a screen: three bands of different pitch on white, ARGB pixels (w x h). */
    public static int[] pattern(int w, int h) {
        int[] px = new int[w * h]; java.util.Arrays.fill(px, 0xFFFFFFFF);
        double[] pitch = {w / 90.0, w / 54.0, w / 32.0}; int band = h / 3;
        for (int k = 0; k < 3; k++) {
            double p = pitch[k], rad = p * 0.27; int y0 = k * band + (int) (p * 0.5), y1 = (k + 1) * band - (int) (p * 0.5);
            for (int y = y0; y < y1; y++) { double cy = (Math.floor((y - y0) / p) + 0.5) * p + y0; if (cy + rad > y1) continue;
                for (int x = 0; x < w; x++) { double cx = (Math.floor(x / p) + 0.5) * p; double d = Math.hypot(x - cx, y - cy); if (d < rad + 0.5) { int g = d < rad - 0.5 ? 0 : (int) (255 * (d - rad + 0.5)); px[y * w + x] = 0xFF000000 | g << 16 | g << 8 | g; } } }
        }
        return px;
    }
}
