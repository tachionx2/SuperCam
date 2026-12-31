import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test7 {
    static float enc(double l) { return (float) (l <= 0.0031308 ? 12.92 * l : 1.055 * Math.pow(l, 1 / 2.4) - 0.055); }
    public static void main(String[] a) throws Exception {
        // every catalogue formula must compile and give a finite value on an ordinary pixel
        double[] v = new double[Spectro.NV], st = new double[32]; int bad = 0;
        for (Spectro.Preset p : Spectro.PRESETS) { Spectro.Expr e = Spectro.compile(p.formula); Spectro.vars(0.30f, 0.45f, 0.12f, null, p.emission, e.need, v); double x = e.eval(v, st); if (Double.isNaN(x) || Double.isInfinite(x)) { bad++; System.out.println("BAD " + p.nameEn); } }
        System.out.println(Spectro.PRESETS.length + " presets, bad " + bad);
        // parser
        System.out.println("parse  " + Spectro.compile("-(2+3)*4^2/8 + sqrt(16) - log(100) + min(3,5) + pow(2;3)").eval(v, st) + " (expect 3)");
        for (String f : new String[]{"R+", "foo(R)", "R*(G", "Q", "log(R,G)", ""}) try { Spectro.compile(f); System.out.println("NOT REJECTED " + f); } catch (IllegalArgumentException e) { System.out.print("rejected[" + f + "] "); }
        System.out.println();
        // Beer-Lambert: a dye with known absorbance per band, on a detector with dark offset and coloured lamp
        double[] lamp = {0.80, 0.70, 0.45}, dark = {0.02, 0.02, 0.03}, eps = {0.10, 0.60, 1.20};
        Spectro.Cal c = new Spectro.Cal(); c.dark = new float[]{(float) dark[0], (float) dark[1], (float) dark[2]}; c.white = new float[]{(float) (lamp[0] + dark[0]), (float) (lamp[1] + dark[1]), (float) (lamp[2] + dark[2])};
        Spectro.Expr eA = Spectro.compile("AB");
        for (double conc : new double[]{0.25, 0.5, 1.0}) { float[] s = new float[3]; for (int k = 0; k < 3; k++) s[k] = (float) (lamp[k] * Math.pow(10, -eps[k] * conc) + dark[k]); Spectro.vars(s[0], s[1], s[2], c, false, eA.need, v); System.out.printf("conc %.2f  A(B) %.4f (true %.4f)  A(G) ", conc, eA.eval(v, st), eps[2] * conc); Spectro.Expr g = Spectro.compile("AG"); Spectro.vars(s[0], s[1], s[2], c, false, g.need, v); System.out.printf("%.4f (true %.4f)%n", g.eval(v, st), eps[1] * conc); }
        // intensity independence of chromaticity and ratio indices
        Spectro.Expr ex = Spectro.compile("2*gn-rn-bn"), nd = Spectro.compile("(G-R)/(G+R)");
        Spectro.vars(0.30f, 0.45f, 0.12f, null, false, 0, v); double e1 = ex.eval(v, st), n1 = nd.eval(v, st); Spectro.vars(0.10f, 0.15f, 0.04f, null, false, 0, v); System.out.printf("ExG %.4f / %.4f   NGRDI %.4f / %.4f (same at 1/3 of the light)%n", e1, ex.eval(v, st), n1, nd.eval(v, st));
        // CIELAB of white and of sRGB red
        Spectro.Expr L = Spectro.compile("L"), A = Spectro.compile("a"), B = Spectro.compile("b");
        Spectro.vars(1, 1, 1, null, false, L.need, v); System.out.printf("white L a b  %.2f %.2f %.2f (100 0 0)%n", L.eval(v, st), A.eval(v, st), B.eval(v, st));
        Spectro.vars(1, 0, 0, null, false, L.need, v); System.out.printf("red   L a b  %.2f %.2f %.2f (53.24 80.09 67.20)%n", L.eval(v, st), A.eval(v, st), B.eval(v, st));
        // area statistics through the sRGB decoding
        int n = 5000; float[][] rgb = new float[3][n]; Random r = new Random(1); for (int i = 0; i < n; i++) { rgb[0][i] = enc(0.30 + 0.01 * r.nextGaussian()); rgb[1][i] = enc(0.45 + 0.01 * r.nextGaussian()); rgb[2][i] = enc(0.12 + 0.01 * r.nextGaussian()); }
        Spectro.Stat s = Spectro.measure(rgb, n, null, false, nd); System.out.printf("measure NGRDI %.4f mean %.4f sd %.4f raw %.3f %.3f %.3f (0.2000, raw 0.30 0.45 0.12)%n", s.value, s.mean, s.sd, s.raw[0], s.raw[1], s.raw[2]);
        float[] m = new float[n]; Spectro.map(rgb, n, null, false, nd, m); float[] rg = Spectro.range(m, n); System.out.printf("map range %.3f..%.3f%n", rg[0], rg[1]);
        // pulse: 72 bpm pulse hidden under a stronger common-mode (motion / light) fluctuation at 54 bpm
        double fps = 30; int T = 600; double[] R = new double[T], G = new double[T], Bc = new double[T];
        for (int i = 0; i < T; i++) { double t = i / fps, pu = Math.sin(2 * Math.PI * 1.2 * t), mo = 1 + 0.03 * Math.sin(2 * Math.PI * 0.9 * t) + 0.002 * r.nextGaussian();
            R[i] = 150 * mo * (1 + 0.0030 * pu) + 0.1 * r.nextGaussian(); G[i] = 110 * mo * (1 + 0.0080 * pu) + 0.1 * r.nextGaussian(); Bc[i] = 90 * mo * (1 + 0.0050 * pu) + 0.1 * r.nextGaussian(); }
        System.out.println("pulse  " + Arrays.toString(Spectro.pulse(R, G, Bc, fps)) + "  (true 72; green alone is fooled by the 54)");
    }
}
