import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test8 {
    static Chemo.Sample smp(String lab, double val, double r, double g, double b) { Chemo.Sample s = new Chemo.Sample(); s.label = lab; s.value = val; s.r = r; s.g = g; s.b = b; s.white = true; return s; }
    public static void main(String[] a) throws Exception {
        Random rnd = new Random(7); double[] v = new double[Spectro.NV], st = new double[64];
        // 1. quantitative: dye concentration, transmittance = 10^(-eps*c), 1 % noise
        double[] eps = {0.05, 0.40, 0.90}; Chemo.Model m = new Chemo.Model(); m.name = "dye"; m.unit = "mg/L";
        double[] concs = {0.2, 0.5, 0.8, 1.0, 1.3, 1.6, 2.0, 0.35, 1.15, 1.8};
        for (double c : concs) m.samples.add(smp("", c, Math.pow(10, -eps[0] * c) * (1 + 0.01 * rnd.nextGaussian()), Math.pow(10, -eps[1] * c) * (1 + 0.01 * rnd.nextGaussian()), Math.pow(10, -eps[2] * c) * (1 + 0.01 * rnd.nextGaussian())));
        Chemo.fit(m);
        System.out.printf("quant  status %d features %s  RMSEC %.4f RMSECV %.4f R2cv %.4f%n", m.status, Arrays.toString(m.features), m.rmsec, m.rmsecv, m.r2cv);
        double worst = 0; for (double c : new double[]{0.3, 0.9, 1.7}) { Spectro.vars((float) Math.pow(10, -eps[0] * c), (float) Math.pow(10, -eps[1] * c), (float) Math.pow(10, -eps[2] * c), null, false, m.need(), v); worst = Math.max(worst, Math.abs(m.eval(v, st) - c)); }
        System.out.printf("       worst error on new concentrations %.4f ; outside(3.5)? ", worst); Spectro.vars((float) Math.pow(10, -eps[0] * 3.5), (float) Math.pow(10, -eps[1] * 3.5), (float) Math.pow(10, -eps[2] * 3.5), null, false, Spectro.NEED_ALL, v); System.out.println(m.outside(v));
        // three standards only: must still give a calibration line
        Chemo.Model m3 = new Chemo.Model(); for (double c : new double[]{0.5, 1.0, 2.0}) m3.samples.add(smp("", c, Math.pow(10, -eps[0] * c), Math.pow(10, -eps[1] * c), Math.pow(10, -eps[2] * c))); Chemo.fit(m3);
        Spectro.vars((float) Math.pow(10, -eps[0] * 1.5), (float) Math.pow(10, -eps[1] * 1.5), (float) Math.pow(10, -eps[2] * 1.5), null, false, m3.need(), v);
        System.out.printf("3 std  status %d features %s predicts 1.5 -> %.3f ; two samples -> status ", m3.status, Arrays.toString(m3.features), m3.eval(v, st)); m3.samples.remove(0); Chemo.fit(m3); System.out.println(m3.status);
        // 2. classification: three materials with different colour, varying brightness
        Chemo.Model mc = new Chemo.Model(); double[][] col = {{0.50, 0.42, 0.10}, {0.55, 0.50, 0.22}, {0.30, 0.45, 0.12}}; String[] nm = {"extra virgin", "refined", "pomace"};
        for (int k = 0; k < 3; k++) for (int i = 0; i < 6; i++) { double br = 0.6 + 0.8 * rnd.nextDouble(); mc.samples.add(smp(nm[k], Double.NaN, col[k][0] * br * (1 + 0.02 * rnd.nextGaussian()), col[k][1] * br * (1 + 0.02 * rnd.nextGaussian()), col[k][2] * br * (1 + 0.02 * rnd.nextGaussian()))); }
        Chemo.fit(mc); int ok = 0, tot = 0;
        for (int k = 0; k < 3; k++) for (int i = 0; i < 50; i++) { double br = 0.6 + 0.8 * rnd.nextDouble(); Spectro.vars((float) (col[k][0] * br * (1 + 0.02 * rnd.nextGaussian())), (float) (col[k][1] * br * (1 + 0.02 * rnd.nextGaussian())), (float) (col[k][2] * br * (1 + 0.02 * rnd.nextGaussian())), null, false, mc.need(), v); if (mc.classes[(int) mc.eval(v, st)].equals(nm[k])) ok++; tot++; }
        Spectro.vars((float) col[1][0], (float) col[1][1], (float) col[1][2], null, false, Spectro.NEED_ALL, v);
        System.out.printf("class  status %d features %s CV accuracy %.2f, new samples %d/%d, P(refined) %.2f%n", mc.status, Arrays.toString(mc.features), mc.accCv, ok, tot, mc.probabilities(v)[1]);
        // 3. JSON round trip (with samples) and refit after adding a sample
        Chemo.Model r = Chemo.fromJson(Chemo.toJson(m, true)); Spectro.vars(0.9f, 0.5f, 0.2f, null, false, Spectro.NEED_ALL, v); double y0 = m.eval(v.clone(), st), y1 = r.eval(v.clone(), st);
        System.out.printf("json   same prediction %b (%.5f), samples %d, imported %b ; class round trip %b%n", Math.abs(y0 - y1) < 1e-9, y1, r.samples.size(), r.imported, Chemo.fromJson(Chemo.toJson(mc, true)).eval(v.clone(), st) == mc.eval(v.clone(), st));
        // 4. import from a computer: scikit-learn style with StandardScaler, and a plain formula
        Chemo.Model sk = Chemo.fromJson("{\"name\":\"alcohol\",\"unit\":\"% vol\",\"type\":\"quant\",\"features\":[\"AR\",\"AG\",\"AB\",\"AB^2\"],\"mean\":[0.1,0.3,0.6,0.5],\"scale\":[0.05,0.2,0.4,0.3],\"coef\":[0.5,-1.0,2.0,0.3],\"intercept\":4.0}");
        Spectro.vars(0.8f, 0.5f, 0.3f, null, false, Spectro.NEED_ALL, v); double AR = v[6], AG = v[7], AB = v[8]; double ex = 4 + 0.5 * (AR - 0.1) / 0.05 - (AG - 0.3) / 0.2 + 2 * (AB - 0.6) / 0.4 + 0.3 * (AB * AB - 0.5) / 0.3;
        System.out.printf("import sklearn %.6f expected %.6f ; formula model %.4f (expect %.4f)%n", sk.eval(v.clone(), st), ex, Chemo.fromJson("{\"name\":\"f\",\"formula\":\"10*(AB-AG)+1\"}").eval(v.clone(), st), 10 * (AB - AG) + 1);
        Chemo.Model lg = Chemo.fromJson("{\"name\":\"honey\",\"classes\":[\"real\",\"adulterated\"],\"features\":[\"rn\",\"gn\"],\"class_coef\":[[8.0,-3.0]],\"class_intercept\":[-2.0]}");
        System.out.println("import logistic (binary, one row): class " + lg.classes[(int) lg.eval(v.clone(), st)] + "  p=" + Arrays.toString(lg.probabilities(v)));
        Chemo.Model cs = Chemo.fromCsv("feature;coefficient\nintercept;1,5\nAG;2,0\nAB^2;-0,5\n", "csv"); System.out.printf("import csv %.5f expected %.5f ; class csv -> ", cs.eval(v.clone(), st), 1.5 + 2 * AG - 0.5 * AB * AB);
        Chemo.Model cc = Chemo.fromCsv("term,oil,water\nbias,0.1,0.2\nrn,3,1\ngn,-1,2\n", "c2"); System.out.println(Arrays.toString(cc.classes) + " " + cc.classes[(int) cc.eval(v.clone(), st)]);
        for (String bad : new String[]{"{\"features\":[\"AR\"],\"coef\":[1,2]}", "{\"features\":[\"XX\"],\"coef\":[1]}", "not json", "[1,2]"}) try { Chemo.fromJson(bad); System.out.println("NOT REJECTED " + bad); } catch (IllegalArgumentException e) { System.out.print("rejected "); }
        System.out.println();
        // 5. imported model corrected with a few phone samples (bias, then slope + bias)
        Chemo.Model im = Chemo.fromJson("{\"name\":\"imp\",\"features\":[\"AB\"],\"coef\":[1.0],\"intercept\":0.0}");   // true law on this phone: y = 1.111*AB + 0.3
        for (double c : new double[]{0.5}) im.samples.add(smp("", 1.111 * 0.9 * c + 0.3, 1, 1, Math.pow(10, -0.9 * c))); Chemo.fit(im); System.out.printf("adjust 1 sample: a %.3f b %.3f status %d ; ", im.adjA, im.adjB, im.status);
        for (double c : new double[]{1.0, 1.5, 2.0}) im.samples.add(smp("", 1.111 * 0.9 * c + 0.3, 1, 1, Math.pow(10, -0.9 * c))); Chemo.fit(im); System.out.printf("4 samples: a %.3f b %.3f (expect 0.300 1.111)%n", im.adjA, im.adjB);
        // 6. spoken / typed labels
        for (String t : new String[]{"birra 5,2%", "olio extravergine", "12", "miele adulterato 30 per cento", "vino -1.5 gradi", "campione 3 bis"}) { Object[] o = Chemo.parseLabel(t); System.out.print("[" + o[0] + " | " + o[1] + "] "); }
        System.out.println(); System.out.println(Chemo.datasetCsv(m3).split("\n")[0]);
    }
}
