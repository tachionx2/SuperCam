import app.ultrazoom.sr.core.*;
import java.io.*;
public class Test4 {
    public static void main(String[] a) throws Exception {
        Stacker.Progress pr = new Stacker.Progress() { public void on(String s, float f) {} public boolean cancelled() { return false; } };
        Session s = Session.load(new File("/tmp/uzt/fs"));
        FocusStack.Out o = FocusStack.run(s, new File("/tmp/uzt/o_fs.tif"), pr);
        int[] d = new int[2]; float[] px = new float[1]; float[] z = FocusStack.heights(o, s, 400, d, px);
        int[] pl = FocusStack.plane(s, 2, o.flows[2], d[0], d[1]);
        z = FocusStack.rotate(z, d, 0);
        int W = 700, H = 500; int[] out = new int[W * H]; float[] zb = new float[W * H];
        long t = System.currentTimeMillis();
        Render3D.render(z, pl, d[0], d[1], px[0], 1.5f, 0.6f, -1.0f, 1f, 0.7f, 1, out, zb, W, H, 0xFF101010);
        System.out.println("grid " + d[0] + "x" + d[1] + " render " + (System.currentTimeMillis() - t) + " ms, metric " + o.metric);
        DataOutputStream f = new DataOutputStream(new BufferedOutputStream(new FileOutputStream("/tmp/uzt/r3d.rgb")));
        for (int v : out) { f.writeByte(v >> 16); f.writeByte(v >> 8); f.writeByte(v); } f.close();
    }
}
