import app.ultrazoom.sr.core.*;
import java.io.File;
/** Composite long exposure: Test14 <session> <out prefix> : the same frames merged as they are and brightened 4x and 16x in linear light. */
public class Test14 {
    public static void main(String[] a) throws Exception {
        float[] gs = {1f, 4f, 16f};
        for (float g : gs) { Session s = Session.load(new File(a[0])); Stacker.Params p = new Stacker.Params(); p.mode = Stacker.SR; p.scale = 1; p.sharpen = 0; p.robust = false; p.expGain = g;
            Stacker.Result r = Stacker.run(s, p, new File(a[1] + "_g" + (int) g + ".tif"), new Stacker.Progress() { public void on(String st, float f) {} public boolean cancelled() { return false; } });
            System.out.println("gain " + g + ": " + r.w + "x" + r.h); }
    }
}
