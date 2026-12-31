import app.ultrazoom.sr.core.*;
import java.io.*;
public class Test5 {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("evm")) {
            int w = 160, h = 120; Evm e = new Evm(w, h); e.lowHz = 0.8f; e.highHz = 2.0f; e.alpha = 20; double amp0 = 0, amp1 = 0;
            for (int t = 0; t < 300; t++) {
                double sh = 0.15 * Math.sin(2 * Math.PI * 1.2 * t / 30.0); int[] px = new int[w * h];
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { int v = (int) (128 + 100 * Math.tanh((x - 80 - sh) / 6.0)); px[y * w + x] = 0xFF000000 | v << 16 | v << 8 | v; }
                int before = px[60 * w + 80] & 255; e.process(px, 1 / 30f); int after = px[60 * w + 80] & 255;
                if (t > 150) { amp0 = Math.max(amp0, Math.abs(before - 128)); amp1 = Math.max(amp1, Math.abs(after - 128)); }
            }
            System.out.println("edge oscillation amplitude: in " + amp0 + " -> out " + amp1 + " grey levels; dominant " + e.dominantHz() + " Hz (true 1.2)");
            return;
        }
        Session s = Session.load(new File("/tmp/uzt/pano"));
        BufferedReader br = new BufferedReader(new FileReader("/tmp/uzt/pano/poses.txt")); float[][] P = new float[s.n][9];
        for (int i = 0; i < s.n; i++) { String[] t = br.readLine().trim().split(" "); for (int k = 0; k < 9; k++) P[i][k] = Float.parseFloat(t[k]); }
        long t0 = System.currentTimeMillis();
        Pano.Out o = Pano.stitch(s, P, false, 6000, null);
        System.out.println("pano " + o.w + "x" + o.h + " span " + Math.toDegrees(o.lonSpan) + " deg, " + (System.currentTimeMillis() - t0) + " ms");
        DataOutputStream f = new DataOutputStream(new BufferedOutputStream(new FileOutputStream("/tmp/uzt/pano.rgb")));
        for (int v : o.argb) { f.writeByte(v >> 16); f.writeByte(v >> 8); f.writeByte(v); } f.close();
        new PrintWriter("/tmp/uzt/pano.dim").printf("%d %d", o.w, o.h).close();
        Stereo.Out so = Stereo.make(s, 800, 90); System.out.println("stereo " + so.w + "x" + so.h + " disparity " + so.disparity);
    }
}
