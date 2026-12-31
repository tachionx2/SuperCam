import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test11 {
    static Random rnd = new Random(11);
    static Chemo.Sample s(double r, double g, double b, String lab, double val) { Chemo.Sample q = new Chemo.Sample(); q.r = r; q.g = g; q.b = b; q.label = lab; q.value = val; q.white = true; return q; }
    static double truth(double r, double g, double b) { double AB = -Math.log10(b), AG = -Math.log10(g), rn = r / (r + g + b); return 3 * AB - 2 * AG * AG + Math.sin(6 * rn); }   // deliberately non-linear
    static String cls(double r, double g, double b) { double rn = r / (r + g + b), gn = g / (r + g + b); double d = Math.hypot(rn - 0.36, gn - 0.36); return d < 0.07 ? "core" : rn > gn ? "reddish" : "greenish"; }   // a class enclosed by the others: not linearly separable
    public static void main(String[] a) throws Exception {
        String[] names = {"linear (auto)", "PLS", "forest", "SVM", "neural net", "BEST"}; double[] v = new double[Spectro.NV], st = new double[64];
        for (int task = 0; task < 2; task++) {
            ArrayList<Chemo.Sample> train = new ArrayList<Chemo.Sample>(), test = new ArrayList<Chemo.Sample>();
            for (int i = 0; i < 520; i++) { double r = 0.1 + 0.8 * rnd.nextDouble(), g = 0.1 + 0.8 * rnd.nextDouble(), b = 0.1 + 0.8 * rnd.nextDouble(); Chemo.Sample q = task == 0 ? s(r, g, b, "", truth(r, g, b) + 0.02 * rnd.nextGaussian()) : s(r, g, b, cls(r, g, b), Double.NaN); (i < 120 ? train : test).add(q); }
            System.out.println(task == 0 ? "QUANTITY, non-linear law, 120 samples (test on 400 new ones; spread of the values " + String.format("%.2f", 1.0) + "+)" : "CLASSES, one class enclosed by the others, 120 samples");
            for (int alg = 0; alg <= 5; alg++) {
                Chemo.Model m = new Chemo.Model(); m.name = "t"; m.kind = task == 0 ? Chemo.K_QUANT : Chemo.K_CLASS; m.train = alg; m.samples.addAll(train);
                long t0 = System.currentTimeMillis(); Chemo.fit(m); long dt = System.currentTimeMillis() - t0;
                Chemo.Model back = Chemo.fromJson(Chemo.toJson(m, false));   // what the phone stores and reloads
                double se = 0, dmax = 0; int ok = 0;
                for (Chemo.Sample q : test) { Chemo.varsOf(q, v); double o = m.eval(v, st), o2 = back.eval(v, st); dmax = Math.max(dmax, Math.abs(o - o2)); if (task == 0) se += (o - q.value) * (o - q.value); else if (m.classes[(int) o].equals(q.label)) ok++; }
                if (task == 0) System.out.printf("  %-14s cross-validated error %.3f, error on new samples %.3f   used: %-7s %5d ms  reload diff %.1e%n", names[alg], m.rmsecv, Math.sqrt(se / test.size()), m.trained, dt, dmax);
                else System.out.printf("  %-14s cross-validated accuracy %.0f%%, on new samples %.0f%%   used: %-7s %5d ms  reload diff %.1e%n", names[alg], m.accCv * 100, 100.0 * ok / test.size(), m.trained, dt, dmax);
                if (alg == 5) System.out.println("     " + m.cvNote);
            }
        }
        Chemo.Model few = new Chemo.Model(); few.kind = Chemo.K_QUANT; few.train = Chemo.T_MLP; for (int i = 0; i < 5; i++) few.samples.add(s(0.5, 0.5, Math.pow(10, -0.3 * (i + 1)), "", i + 1)); Chemo.fit(few);
        System.out.println("5 samples with neural net requested -> status " + few.status + ", used " + few.trained + " (" + few.cvNote + ")");
    }
}
