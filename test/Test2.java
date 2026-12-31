import app.ultrazoom.sr.core.*;
import java.io.File;
public class Test2 {
    public static void main(String[] a) throws Exception {
        Stacker.Progress pr = new Stacker.Progress() { public void on(String s, float f) {} public boolean cancelled() { return false; } };
        Session s = Session.load(new File(a[1]));
        long t = System.currentTimeMillis();
        if (a[0].equals("hdr")) { Stacker.Result r = Hdr.run(s, new File(a[2]), 1f, pr); System.out.println("hdr " + r.w + "x" + r.h + " " + (System.currentTimeMillis() - t) + " ms"); }
        else {
            FocusStack.Out o = FocusStack.run(s, new File(a[2]), pr);
            int[] d = new int[2]; float[] px = new float[1]; float[] z = FocusStack.heights(o, s, 300, d, px);
            float mn = 1e9f, mx = -1e9f; for (float v : z) { mn = Math.min(mn, v); mx = Math.max(mx, v); }
            System.out.println("stack " + o.res.w + "x" + o.res.h + " depth " + d[0] + "x" + d[1] + " z " + mn + ".." + mx + " mm, pitch " + px[0] + " | " + (System.currentTimeMillis() - t) + " ms");
            StringBuilder sb = new StringBuilder(); for (int x = 0; x < d[0]; x += d[0] / 8) sb.append(String.format("%.1f ", z[(d[1] / 2) * d[0] + x])); System.out.println("profile: " + sb);
            Mesh.writeStl(new File("/tmp/uzt/t.stl"), z, d[0], d[1], px[0] > 0 ? px[0] : 0.1f, 1f);
            Mesh.writeObj(new File("/tmp/uzt/t.obj"), new File("/tmp/uzt/t.mtl"), "t.jpg", z, d[0], d[1], px[0] > 0 ? px[0] : 0.1f);
        }
    }
}
