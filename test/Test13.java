import app.ultrazoom.sr.core.*;
import java.util.*;
/** Normalised channels: every quantity must stop depending on brightness, and a model built on them must survive a change of light. */
public class Test13 {
    static Chemo.Sample s(double r, double g, double b, String lab, double val) { Chemo.Sample q = new Chemo.Sample(); q.r = r; q.g = g; q.b = b; q.label = lab; q.value = val; q.white = true; return q; }
    public static void main(String[] a) {
        Random rnd = new Random(7); boolean ok = true;
        // 1) variables under NORM with dark and white: the lamp changes by a factor k between the white reference and the sample
        Spectro.Cal c = new Spectro.Cal(); c.dark = new float[]{0.02f, 0.025f, 0.03f}; c.white = new float[]{0.72f, 0.80f, 0.66f}; c.norm = true; double worst = 0, worstPlain = 0;
        for (int t = 0; t < 2000; t++) { double[] refl = {0.05 + 0.9 * rnd.nextDouble(), 0.05 + 0.9 * rnd.nextDouble(), 0.05 + 0.9 * rnd.nextDouble()}; double[][] out = new double[2][]; double[][] outP = new double[2][];
            for (int q = 0; q < 2; q++) { double k = q == 0 ? 1 : 0.4 + 1.4 * rnd.nextDouble(); float[] px = new float[3]; for (int ch = 0; ch < 3; ch++) px[ch] = (float) (c.dark[ch] + k * refl[ch] * (c.white[ch] - c.dark[ch]));
                double[] v = new double[Spectro.NV]; Spectro.vars(px[0], px[1], px[2], c, false, Spectro.NEED_ALL, v); out[q] = v; Spectro.Cal p = c.copy(); p.norm = false; double[] vp = new double[Spectro.NV]; Spectro.vars(px[0], px[1], px[2], p, false, Spectro.NEED_ALL, vp); outP[q] = vp; }
            for (int i = 0; i < Spectro.NV; i++) { worst = Math.max(worst, Math.abs(out[0][i] - out[1][i])); } for (int i = 6; i < 9; i++) worstPlain = Math.max(worstPlain, Math.abs(outP[0][i] - outP[1][i])); }
        System.out.printf("NORM on: largest change of ANY quantity (R G B, shares, absorbances, L a b, H S V, C, Y) when the light changes 0.4x-1.8x: %.2e; absorbances without NORM change by up to %.2f -> %s%n", worst, worstPlain, worst < 2e-3 && worstPlain > 0.1 ? "OK" : "FAIL"); ok &= worst < 2e-3;   // float rounding of the pixel, on quantities that go up to 100 (L) and 360 (H)
        // a neutral sample gives absorbance 0 on the normalised channels
        Spectro.Cal nOnly = new Spectro.Cal(); nOnly.norm = true; double[] v = new double[Spectro.NV]; Spectro.vars(0.3f, 0.3f, 0.3f, nOnly, true, Spectro.NEED_ALL, v); System.out.printf("neutral grey under NORM: A = %.4f %.4f %.4f%n", v[6], v[7], v[8]); ok &= Math.abs(v[6]) < 1e-6;
        // 2) models: a dye (Beer-Lambert, different strength per channel); training light fixed, test light 0.5x-1.5x
        for (int task = 0; task < 2; task++) for (int alg : new int[]{Chemo.T_AUTO, Chemo.T_PLS, Chemo.T_BEST}) {
            double[] res = new double[2];
            for (int nm = 0; nm < 2; nm++) { Random r2 = new Random(11); Chemo.Model m = new Chemo.Model(); m.name = "t"; m.kind = task == 0 ? Chemo.K_QUANT : Chemo.K_CLASS; m.train = alg; m.norm = nm == 1;
                for (int i = 0; i < 60; i++) { double x = 0.1 + 1.9 * r2.nextDouble(), k = 0.9 + 0.2 * r2.nextDouble(); m.samples.add(s(k * Math.pow(10, -0.05 * x) * (1 + 0.01 * r2.nextGaussian()), k * Math.pow(10, -0.30 * x) * (1 + 0.01 * r2.nextGaussian()), k * Math.pow(10, -0.12 * x) * (1 + 0.01 * r2.nextGaussian()), x < 0.7 ? "low" : x < 1.4 ? "mid" : "high", x)); }
                Chemo.fit(m); Chemo.Model back = Chemo.fromJson(Chemo.toJson(m, false)); if (back.norm != m.norm) ok = false;
                double se = 0; int hit = 0, n = 400; double[] vv = new double[Spectro.NV], st = new double[64];
                for (int i = 0; i < n; i++) { double x = 0.1 + 1.9 * r2.nextDouble(), k = 0.5 + r2.nextDouble(); Chemo.Sample q = s(k * Math.pow(10, -0.05 * x), k * Math.pow(10, -0.30 * x), k * Math.pow(10, -0.12 * x), x < 0.7 ? "low" : x < 1.4 ? "mid" : "high", x);
                    Chemo.varsOf(q, vv, back.norm); double o = back.eval(vv, st); if (task == 0) se += (o - x) * (o - x); else if (back.classes[(int) o].equals(q.label)) hit++; }
                res[nm] = task == 0 ? Math.sqrt(se / n) : 100.0 * hit / n; }
            System.out.printf("%s, method %s, test light 0.5x-1.5x: absolute channels %s, NORMALISED %s%n", task == 0 ? "quantity (error, range 0.1-2.0)" : "3 classes (correct)", Chemo.TRAIN[alg], task == 0 ? String.format("%.3f", res[0]) : String.format("%.0f%%", res[0]), task == 0 ? String.format("%.3f", res[1]) : String.format("%.0f%%", res[1]));
            ok &= task == 0 ? res[1] < 0.08 && res[1] < res[0] : res[1] > 93 && res[1] >= res[0];
        }
        System.out.println(ok ? "ALL OK" : "FAIL");
    }
}
