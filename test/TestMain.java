import app.ultrazoom.sr.core.*;
import java.io.File;
public class TestMain {
    public static void main(String[] a) throws Exception {
        Session s = Session.load(new File(a[0]));
        Stacker.Params p = new Stacker.Params();
        p.mode = Integer.parseInt(a[2]); p.scale = Float.parseFloat(a[3]);
        if (a.length > 4) p.keepPct = Integer.parseInt(a[4]);
        if (a.length > 5) p.sharpen = Float.parseFloat(a[5]);
        if (a.length > 6) p.sigmaClip = a[6].equals("1");
        if (a.length > 7) p.detail = Float.parseFloat(a[7]);
        if (a.length > 8) p.refIndex = Integer.parseInt(a[8]);
        if (a.length > 9) p.robust = a[9].equals("1");
        if (System.getProperty("sk") != null) Stacker.SHARP_K = Float.parseFloat(System.getProperty("sk"));
        if (System.getProperty("gk") != null) Stacker.SIG_K = Float.parseFloat(System.getProperty("gk"));
        if (System.getProperty("flat") != null) Stacker.FLAT = true;
        if (System.getProperty("kb") != null) { Stacker.KB = Float.parseFloat(System.getProperty("kb")); Stacker.KC = (1 - Stacker.KB) / 2; }
        if (System.getProperty("eps") != null) Stacker.EPSK = Float.parseFloat(System.getProperty("eps"));
        long t = System.currentTimeMillis();
        Stacker.Result r = Stacker.run(s, p, new File(a[1]), new Stacker.Progress() {
            public void on(String st, float f) {}
            public boolean cancelled() { return false; }
        });
        System.out.println(r.w + "x" + r.h + " scale " + r.scale + " | " + r.log + " | " + (System.currentTimeMillis() - t) + " ms");
    }
}
