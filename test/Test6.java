import app.ultrazoom.sr.core.*;
import java.util.*;
public class Test6 {
    public static void main(String[] a) throws Exception {
        int w = 900, h = 600; float[][] rgb = new float[3][w * h]; Random r = new Random(4);
        float[] base = new float[w * h];
        for (int k = 0; k < 220; k++) { int x0 = r.nextInt(w - 40), y0 = r.nextInt(h - 40), bw = 6 + r.nextInt(50), bh = 6 + r.nextInt(50); float v = r.nextFloat();
            for (int y = y0; y < Math.min(h, y0 + bh); y++) for (int x = x0; x < Math.min(w, x0 + bw); x++) base[y * w + x] = v; }
        Align.box(base, w, h, 1, new float[w * h]);
        for (int i = 0; i < w * h; i++) { rgb[0][i] = base[i] * 0.9f + 0.02f * r.nextFloat(); rgb[1][i] = base[i] + 0.02f * r.nextFloat(); rgb[2][i] = base[i] * 0.8f + 0.02f * r.nextFloat(); }
        float[] ca = {1.3f, -0.7f, 2.2f, -0.9f, 0.4f, -3.1f};
        Channels.align(rgb, w, h, 1, 0, 0, w, h, ca);            // introduce a known colour misalignment
        long t = System.currentTimeMillis(); float[] e = Channels.estimate(rgb, w, h);
        System.out.println("true  " + Arrays.toString(ca)); System.out.println("corr  " + Arrays.toString(e) + "  " + (System.currentTimeMillis() - t) + " ms");
        float[][] c = {rgb[0].clone(), rgb[1].clone(), rgb[2].clone()}; Channels.align(c, w, h, 1, 0, 0, w, h, e);
        double e0 = 0, e1 = 0; for (int y = 30; y < h - 30; y++) for (int x = 30; x < w - 30; x++) { int q = y * w + x; e0 += Math.abs(rgb[0][q] / 0.9f - rgb[1][q]) + Math.abs(rgb[2][q] / 0.8f - rgb[1][q]); e1 += Math.abs(c[0][q] / 0.9f - c[1][q]) + Math.abs(c[2][q] / 0.8f - c[1][q]); }
        System.out.printf("colour fringe error before %.4f after %.4f%n", e0 / (w * h), e1 / (w * h));
        // tile consistency: aligning a tile must equal the same region of the whole image
        float[][] tl = new float[3][200 * 100]; for (int ch = 0; ch < 3; ch++) for (int y = 0; y < 100; y++) for (int x = 0; x < 200; x++) tl[ch][y * 200 + x] = rgb[ch][(y + 300) * w + x + 500];
        Channels.align(tl, 200, 100, 1, 500, 300, w, h, e); double dm = 0; for (int y = 10; y < 90; y++) for (int x = 10; x < 190; x++) dm = Math.max(dm, Math.abs(tl[0][y * 200 + x] - c[0][(y + 300) * w + x + 500]));
        System.out.println("tile vs whole max diff " + dm);
        // channel maths
        float[][] p = {{0.8f, 0.2f}, {0.5f, 0.5f}, {0.2f, 0.8f}}; Channels.apply(p, 2, 4); System.out.println("R-B  " + p[0][0] + " " + p[0][1]);
        int[] px = {0xFF2060C0, 0xFFC06020}; Channels.apply(px, 2, 3); System.out.println(Integer.toHexString(px[0]) + " " + Integer.toHexString(px[1]));
        px = new int[]{0xFF2060C0, 0xFFC06020}; Channels.apply(px, 2, 5); System.out.println("B-R  " + Integer.toHexString(px[0]) + " " + Integer.toHexString(px[1]));
        java.io.File f = new java.io.File("/tmp/uzt/ch.tif"); Tiff o = Tiff.create(f, 4, 2, 1); short[] rows = new short[24]; for (int i = 0; i < 24; i++) rows[i] = (short) (i * 2500); o.writeRows(0, 2, rows); o.close();
        Channels.applyTiff(f, 2); Tiff i2 = Tiff.open(f); short[] b = new short[24]; i2.readRows(0, 2, b); i2.close(); System.out.println("tiff G " + (b[0] & 0xFFFF) + " " + (b[1] & 0xFFFF) + " " + (b[2] & 0xFFFF) + " | " + (b[21] & 0xFFFF) + " (expect 2500 x3 | 55000)");
    }
}
