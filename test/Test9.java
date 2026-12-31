import app.ultrazoom.sr.core.*;
import java.nio.file.*;
import java.util.*;
/** gen N file: random samples -> the app's data table.  pred model.json samples.txt: predictions of an imported model, one per line. */
public class Test9 {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("gen")) {
            Random r = new Random(3); Chemo.Model m = new Chemo.Model(); StringBuilder raw = new StringBuilder();
            for (int i = 0; i < Integer.parseInt(a[1]); i++) { Chemo.Sample s = new Chemo.Sample(); s.r = 0.05 + 0.9 * r.nextDouble(); s.g = 0.05 + 0.9 * r.nextDouble(); s.b = 0.05 + 0.9 * r.nextDouble(); m.samples.add(s); raw.append(s.r).append(' ').append(s.g).append(' ').append(s.b).append('\n'); }
            Files.write(Paths.get(a[2]), Chemo.datasetCsv(m).getBytes("UTF-8")); Files.write(Paths.get(a[2] + ".rgb"), raw.toString().getBytes("UTF-8")); return;
        }
        Chemo.Model m = Chemo.fromJson(new String(Files.readAllBytes(Paths.get(a[1])), "UTF-8"));
        m = Chemo.fromJson(Chemo.toJson(m, true));   // also checks that the app's own copy of the file predicts the same
        double[] v = new double[Spectro.NV], st = new double[64]; StringBuilder o = new StringBuilder(); long t = System.nanoTime(); int n = 0;
        for (String line : Files.readAllLines(Paths.get(a[2]))) { String[] p = line.trim().split(" "); if (p.length < 3) continue;
            Spectro.vars((float) Double.parseDouble(p[0]), (float) Double.parseDouble(p[1]), (float) Double.parseDouble(p[2]), null, true, Spectro.NEED_ALL, v);
            double y = m.eval(v, st); o.append(m.classify ? m.classes[(int) y] : String.valueOf(y)).append('\n'); n++; }
        Files.write(Paths.get(a[3]), o.toString().getBytes("UTF-8"));
        System.out.printf("%-34s cost %6d ops/pixel, %.2f us/eval%n", m.name, m.cost(), (System.nanoTime() - t) / 1e3 / n);
    }
}
