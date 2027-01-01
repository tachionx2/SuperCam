package app.ultrazoom.sr.d3;

/** Helpers for the guided shooting that do not depend on Android. */
public final class Guide {
    private Guide() { }

    /**
     * Which moments of a video to use for a 3D scan, from the rotation-sensor log recorded with it (t[i] in ms from the start of the video,
     * R[i] = phone orientation, 9 numbers). A new frame is taken when the viewing direction has turned by about 7 degrees since the last one, or after
     * about durMs / 40 without turning (sideways walk, turntable); never closer than 250 ms; at most maxFrames (the step is widened until they fit).
     * Around every chosen moment the instant in which the phone turned slowest is preferred (least motion blur).
     * Returns the times in ms, or null if the log is too short to be of use.
     */
    public static long[] selectFrames(long[] t, float[][] R, long durMs, int maxFrames) {
        int n = t == null ? 0 : t.length; if (n < 10 || durMs < 1000) return null;
        float[] speed = new float[n];   // degrees per second
        for (int i = 1; i < n; i++) { double tr = 0; for (int k = 0; k < 9; k++) tr += R[i][k] * R[i - 1][k]; double a = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (tr - 1) / 2)))); speed[i] = (float) (a * 1000.0 / Math.max(1, t[i] - t[i - 1])); }
        speed[0] = speed[1];
        for (double step = 7; step < 60; step *= 1.25) {
            java.util.ArrayList<Long> out = new java.util.ArrayList<Long>(); long gap = Math.max(300, durMs / 40); int last = -1, i = 0;
            while (i < n && t[i] < 150) i++;
            while (i < n && t[i] <= durMs - 150) {
                int best;
                if (last < 0) { best = i; for (int j = i; j < n && t[j] <= t[i] + 400; j++) if (speed[j] < speed[best]) best = j; }
                else {
                    // the window opens when the view has changed enough (60 % of the step, or 70 % of the time gap) and closes before it has changed too much;
                    // inside it, the instant in which the phone was turning slowest
                    int i0 = -1; for (int j = i; j < n && t[j] <= durMs - 150; j++) { long dt = t[j] - t[last]; if (dt < 250) continue; if (view(R[j], R[last]) >= 0.6 * step || dt >= 0.7 * gap) { i0 = j; break; } }
                    if (i0 < 0) break; best = i0;
                    for (int j = i0; j < n && t[j] <= durMs - 150; j++) { if (view(R[j], R[last]) > 1.4 * step || t[j] - t[last] > 1.3 * gap) break; if (speed[j] < speed[best]) best = j; }
                }
                out.add(t[best]); last = best; i = best + 1;
            }
            if (out.size() <= maxFrames) { long[] r = new long[out.size()]; for (int q = 0; q < r.length; q++) r[q] = out.get(q); return r.length >= 3 ? r : null; }
        }
        return null;
    }

    private static double view(float[] A, float[] B) { return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, A[2] * B[2] + A[5] * B[5] + A[8] * B[8])))); }

    /** Index of the log entry nearest in time. */
    public static int nearest(long[] t, long ms) { int lo = 0, hi = t.length - 1; while (hi - lo > 1) { int m = (lo + hi) / 2; if (t[m] <= ms) lo = m; else hi = m; } return Math.abs(t[lo] - ms) <= Math.abs(t[hi] - ms) ? lo : hi; }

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
