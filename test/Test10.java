import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test10 {
    static Random rnd = new Random(5);
    static Chemo.Sample smp(String lab, double val, double[] c, double br) { Chemo.Sample s = new Chemo.Sample(); s.label = lab; s.value = val; s.r = c[0] * br * (1 + 0.02 * rnd.nextGaussian()); s.g = c[1] * br * (1 + 0.02 * rnd.nextGaussian()); s.b = c[2] * br * (1 + 0.02 * rnd.nextGaussian()); s.white = true; return s; }
    static double acc(Chemo.Model m, double[][] col, String[] nm) { double[] v = new double[Spectro.NV], st = new double[64]; int ok = 0, n = 0; Random keep = rnd; rnd = new Random(99);
        for (int k = 0; k < col.length; k++) for (int i = 0; i < 100; i++) { Chemo.Sample s = smp("", 0, col[k], 0.6 + 0.8 * rnd.nextDouble()); Chemo.varsOf(s, v); if (m.classes[(int) m.eval(v, st)].equals(nm[k])) ok++; n++; } rnd = keep; return ok / (double) n; }
    public static void main(String[] a) throws Exception {
        String[] nm = {"extra virgin", "refined", "pomace"}; double[][] pc = {{0.50, 0.42, 0.10}, {0.55, 0.50, 0.22}, {0.30, 0.45, 0.12}};
        // "computer" model trained on one instrument
        Chemo.Model base = new Chemo.Model(); base.kind = Chemo.K_CLASS; for (int k = 0; k < 3; k++) for (int i = 0; i < 15; i++) base.samples.add(smp(nm[k], Double.NaN, pc[k], 0.6 + 0.8 * rnd.nextDouble())); Chemo.fit(base);
        Chemo.Model imp = Chemo.fromJson(Chemo.toJson(base, false)); imp.imported = true; imp.status = Chemo.S_IMPORTED;
        // the phone sees the same materials with a colour cast
        double[][] ph = new double[3][3]; for (int k = 0; k < 3; k++) { ph[k][0] = pc[k][0] * 0.80; ph[k][1] = pc[k][1] * 1.02; ph[k][2] = pc[k][2] * 1.55; }
        System.out.printf("imported class model: accuracy on computer data %.2f, on the phone %.2f%n", acc(imp, pc, nm), acc(imp, ph, nm));
        for (int round = 1; round <= 4; round++) { for (int k = 0; k < 3; k++) imp.samples.add(smp(nm[k], Double.NaN, ph[k], 0.6 + 0.8 * rnd.nextDouble())); Chemo.fit(imp);
            System.out.printf("  after %2d corrections: phone accuracy %.2f  (offsets %s, memory %b, classes still %s)%n", imp.samples.size(), acc(imp, ph, nm), imp.cBias == null ? "off" : "on", imp.memOn, Arrays.toString(imp.classes)); }
        imp.samples.add(smp("unknown stuff", Double.NaN, ph[0], 1)); Chemo.fit(imp); System.out.println("  a label outside the model is ignored: used " + imp.nFit + " of " + imp.samples.size() + ", classes " + imp.classes.length);
        Chemo.Model back = Chemo.fromJson(Chemo.toJson(imp, true)); System.out.printf("  saved and reloaded: phone accuracy %.2f, memory %b%n", acc(back, ph, nm), back.memOn);
        // imported quantitative model with a local error on the phone: slope / offset, then memory
        Chemo.Model q = Chemo.fromJson("{\"name\":\"q\",\"features\":[\"AB\"],\"coef\":[1.0],\"intercept\":0.0}"); double[] v = new double[Spectro.NV], st = new double[64];
        double[][] hues = {{1, 1}, {0.7, 1}, {1, 0.7}};   // three kinds of matrix: the true law depends on the matrix
        for (int rep = 0; rep < 4; rep++) for (int h = 0; h < 3; h++) for (double c : new double[]{0.4, 1.0, 1.6}) { Chemo.Sample s = new Chemo.Sample(); s.r = hues[h][0]; s.g = hues[h][1]; s.b = Math.pow(10, -0.9 * c); s.value = 1.2 * 0.9 * c + 0.2 + 0.25 * h + 0.01 * rnd.nextGaussian(); q.samples.add(s); }
        Chemo.fit(q); double e = 0; int n = 0; for (int h = 0; h < 3; h++) for (double c : new double[]{0.4, 1.0, 1.6}) { Spectro.vars((float) hues[h][0], (float) hues[h][1], (float) Math.pow(10, -0.9 * c), null, true, Spectro.NEED_ALL, v); double d = q.eval(v, st) - (1.2 * 0.9 * c + 0.2 + 0.25 * h); e += d * d; n++; }
        System.out.printf("imported quantity: y = %.3f + %.3f*model, residual before memory %.3f, leave-one-out with memory %.3f, memory %b, error on seen samples %.3f%n", q.adjA, q.adjB, q.accBefore, q.accAfter, q.memOn, Math.sqrt(e / n));
        // declared kind: class names that contain numbers stay names
        Chemo.Model c = new Chemo.Model(); c.kind = Chemo.K_CLASS; for (int i = 0; i < 4; i++) { c.samples.add(smp("campione 3", Double.NaN, pc[0], 1)); c.samples.add(smp("campione 7", Double.NaN, pc[2], 1)); } Chemo.fit(c);
        Chemo.Model qq = new Chemo.Model(); qq.kind = Chemo.K_QUANT; for (int i = 0; i < 2; i++) qq.samples.add(smp("x", 1 + i, pc[0], 1)); qq.samples.add(smp("only a name", Double.NaN, pc[1], 1)); Chemo.fit(qq);
        System.out.println("class kind -> status " + c.status + " classes " + Arrays.toString(c.classes) + " ; quantity kind with 2 values -> status " + qq.status + " (0 = waits for more values, does not turn into classes)");
    }
}
