import app.ultrazoom.sr.core.*;
import java.io.*;
public class Test3 {
    public static void main(String[] a) throws Exception {
        int w = Integer.parseInt(a[1]), h = Integer.parseInt(a[2]);
        byte[] d = new byte[w * h * 3]; DataInputStream in = new DataInputStream(new FileInputStream(a[0])); in.readFully(d); in.close();
        float[][] rgb = new float[3][w * h];
        for (int i = 0; i < w * h; i++) for (int c = 0; c < 3; c++) rgb[c][i] = (d[i * 3 + c] & 255) / 255f;
        long t = System.currentTimeMillis();
        if (a[4].equals("dn")) Enhance.denoise(rgb, w, h, 1f);
        else { Enhance.Bg bg = Enhance.fitBackground(rgb, w, h, 2); Enhance.flatten(rgb, w, h, 0, 0, 1, w, h, bg); float[] s = Enhance.autoStretch(rgb, w * h, 2); System.out.println("stretch " + s[0] + " " + s[1] + " " + s[2]); Deconv.stretch(rgb, w * h, s[0], s[1], s[2]); }
        System.out.println((System.currentTimeMillis() - t) + " ms");
        for (int i = 0; i < w * h; i++) for (int c = 0; c < 3; c++) d[i * 3 + c] = (byte) Math.max(0, Math.min(255, Math.round(rgb[c][i] * 255f)));
        FileOutputStream o = new FileOutputStream(a[3]); o.write(d); o.close();
    }
}
