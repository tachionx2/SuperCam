package app.ultrazoom.sr.d3;

/** Helpers for the guided shooting that do not depend on Android. */
public final class Guide {
    private Guide() { }

    /** Mean absolute difference between two small grey pictures (0..255); -1 if one is missing. */
    public static float meanDiff(int[] a, int[] b) { if (a == null || b == null || a.length != b.length) return -1; long s = 0; for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]); return s / (float) a.length; }

    /** How far the picture has moved since the reference, as a fraction of the frame (0..1); -1 if it cannot be told (plain or changed scene). */
    public static float shiftOf(int[] a, int[] b, int w, int h) {
        if (a == null || b == null) return -1; long best = Long.MAX_VALUE, sum = 0; int n = 0, bx = 0, by = 0;
        for (int dy = -h / 2; dy <= h / 2; dy += 1) for (int dx = -w / 2; dx <= w / 2; dx += 1) {
            int x0 = Math.max(0, dx), x1 = Math.min(w, w + dx), y0 = Math.max(0, dy), y1 = Math.min(h, h + dy); long s = 0;
            for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) s += Math.abs(a[y * w + x] - b[(y - dy) * w + x - dx]);
            int cnt = ((y1 - y0 + 1) / 2) * ((x1 - x0 + 1) / 2); if (cnt < 40) continue; long m = s * 256 / cnt; sum += m; n++; if (m < best) { best = m; bx = dx; by = dy; }
        }
        if (n == 0 || sum / n < 256 * 3 || best * n > sum * 0.62) return -1;   // no clear best position
        return Math.max(Math.abs(bx) / (float) w, Math.abs(by) / (float) h);
    }

}
