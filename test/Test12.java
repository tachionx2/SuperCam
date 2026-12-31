import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test12 {
    /** A dot lattice seen through the glass: horizontal magnification mx (with a little barrel-like variation), vertical 1, blur and noise. */
    static float[] view(int w, int h, double pitch, double mx, double rot, double noise, long seed) {
        Random r = new Random(seed); float[] o = new float[w * h]; double c = Math.cos(rot), s = Math.sin(rot);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { double acc = 0;
            for (int k = 0; k < 9; k++) { double xx = x + (k % 3 - 1) * 0.8, yy = y + (k / 3 - 1) * 0.8, u = (xx - w / 2.0), t = (yy - h / 2.0); u = u / mx * (1 - 0.02 * (u / w) * (u / w)); double X = c * u - s * t + 3.3, Y = s * u + c * t + 1.7;
                double dx = X - (Math.floor(X / pitch) + 0.5) * pitch, dy = Y - (Math.floor(Y / pitch) + 0.5) * pitch; acc += Math.hypot(dx, dy) < 0.27 * pitch ? 0.15 : 0.85; }
            o[y * w + x] = (float) (acc / 9 * (0.9 + 0.2 * y / h) + noise * r.nextGaussian()); }
        return o;
    }
    public static void main(String[] a) {
        System.out.printf("theory: ratio water %.4f, 40%% vol (n 1.3552) %.4f at distance 10 radii ; far away %.4f / %.4f%n", Refract.ratioFor(1.3330, 10), Refract.ratioFor(1.3552, 10), Refract.ratioFor(1.3330, 1e6), Refract.ratioFor(1.3552, 1e6));
        double worst = 0;
        for (double mx : new double[]{1.80, 1.95, 2.00, 2.043, 2.10, 2.30}) for (double pitch : new double[]{9.0, 13.7}) { Refract.Reading r = Refract.measure(view(260, 200, pitch, mx, 0.02, 0.03, 5), 260, 200); worst = Math.max(worst, Math.abs(r.ratio / mx - 1)); if (!r.ok) System.out.println("NOT OK " + mx + " " + pitch); }
        System.out.printf("measured ratio: worst relative error %.4f%% over 12 synthetic views (noise, blur, 1 degree tilt, shading)%n", worst * 100);
        // full chain: water reading, then liquids of known index in the same set-up
        double dist = 8; Refract.Reading w = Refract.measure(view(260, 200, 11, Refract.ratioFor(1.3330, dist), 0.01, 0.03, 1), 260, 200);
        for (double[] t : new double[][]{{1.3330, 0}, {1.3395, 12.4}, {1.3469, 24.6}, {1.3552, 40}, {1.3616, 57.9}}) { Refract.Reading r = Refract.measure(view(260, 200, 11, Refract.ratioFor(t[0], dist), 0.01, 0.03, 2), 260, 200); double n = Refract.index(r.ratio, w.ratio, dist);
            System.out.printf("  true n %.4f (%4.1f %% vol) -> measured n %.4f, ethanol %5.1f %% vol ; with the distance guessed wrong (12 instead of 8): %5.1f%n", t[0], t[1], n, Refract.ethanol(n), Refract.ethanol(Refract.index(r.ratio, w.ratio, 12))); }
        float[] flat = new float[260 * 200]; Random rr = new Random(1); for (int i = 0; i < flat.length; i++) flat[i] = 0.5f + 0.05f * (float) rr.nextGaussian(); System.out.println("no pattern in the area -> ok = " + Refract.measure(flat, 260, 200).ok);
        int[] p = Refract.pattern(900, 600); int dark = 0; for (int q : p) if ((q & 255) < 128) dark++; System.out.printf("pattern 900x600: %.0f%% dark%n", 100.0 * dark / p.length);
    }
}
