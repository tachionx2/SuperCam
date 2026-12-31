
import app.ultrazoom.sr.d3.*;
import org.opencv.core.*; import org.opencv.imgcodecs.Imgcodecs; import org.opencv.imgproc.Imgproc;
import java.io.File; import java.util.*;
/** T3Tex <folder> <out prefix> <quality> <object 0/1>: reconstruction, a second run with a simulated rotation sensor, hole filling, texture, textured files and renders. */
public class T3Tex {
    public static void main(String[] a) throws Exception {
        Recon.loadNative();
        File[] all = new File(a[0]).listFiles(); Arrays.sort(all); final ArrayList<File> fs = new ArrayList<File>();
        for (File f : all) { String n = f.getName().toLowerCase(); if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")) fs.add(f); }
        Recon.Source src = new Recon.Source() {
            public int count() { return fs.size(); }
            public Mat load(int i, int maxSide) { Mat m = Imgcodecs.imread(fs.get(i).getPath(), Imgcodecs.IMREAD_COLOR); if (m.empty()) return null; double s = maxSide / (double) Math.max(m.cols(), m.rows()); if (s < 1) { Mat d = new Mat(); Imgproc.resize(m, d, new Size(Math.round(m.cols() * s), Math.round(m.rows() * s)), 0, 0, Imgproc.INTER_AREA); m.release(); m = d; } return m; } };
        Recon.Params p = new Recon.Params(); p.quality = Integer.parseInt(a[2]); p.object = a[3].equals("1");
        long t0 = System.currentTimeMillis(); Recon.Result r = Recon.run(src, p, null); System.out.print(r.log); System.out.printf("run 1: %.1f s, error=%s%n", (System.currentTimeMillis() - t0) / 1000.0, r.error); if (r.mesh == null) return;
        // simulated rotation sensor: the true "camera -> world" of every picture, for a world tilted with respect to the model, plus 2 degrees of noise
        Random rnd = new Random(5); double[] Q0 = Ba.rot(0.9, -0.5, 0.3); double[][] gy = new double[fs.size()][];
        for (int i = 0; i < gy.length; i++) if (r.camR[i] != null) { double[] n = Ba.rot(rnd.nextGaussian() * 0.035, rnd.nextGaussian() * 0.035, rnd.nextGaussian() * 0.035), Rt = new double[9]; for (int k = 0; k < 9; k++) Rt[k] = r.camR[i][(k % 3) * 3 + k / 3]; gy[i] = m3(m3(Q0, Rt), n); }
        int placed = 0; for (double[] c : r.camR) if (c != null) placed++;
        p.gyro = gy; t0 = System.currentTimeMillis(); Recon.Result r2 = Recon.run(src, p, null); int placed2 = 0; if (r2.camR != null) for (double[] c : r2.camR) if (c != null) placed2++;
        System.out.print(r2.log); System.out.printf("run 2 (rotation sensor): %.1f s, placed %d (run 1: %d), upright=%b%n", (System.currentTimeMillis() - t0) / 1000.0, placed2, placed, r2.upright);
        if (r2.mesh != null && r2.upright) { double worst = 0; for (int i = 0; i < gy.length; i++) if (r2.camR[i] != null && gy[i] != null) { double[] q = m3(gy[i], r2.camR[i]); worst = Math.max(worst, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, -q[7]))))); }   // world up (0,0,1) must be the model's -y
            System.out.printf("gravity: worst angle between world up and model -y over the cameras %.1f deg -> %s%n", worst, worst < 8 ? "OK" : "FAIL"); }
        // wrong axis convention must be refused
        double[][] bad = new double[gy.length][]; double[] E = Ba.rot(0, 0, Math.PI / 2); for (int i = 0; i < gy.length; i++) if (gy[i] != null) bad[i] = m3(gy[i], E);
        System.out.println("wrong convention refused: " + (Recon.upright(r.camR, bad, null) == null ? "OK" : "FAIL"));
        Recon.Result use = r2.mesh != null ? r2 : r; TriMesh m = use.mesh.copy();
        int open0 = m.openEdges(), holes = m.fillHoles(80), open1 = m.openEdges(); System.out.printf("holes: %d closed, open edges %d -> %d%n", holes, open0, open1);
        m.smooth(1); m = m.limit(90000); m.normals(); int side = 4096;
        t0 = System.currentTimeMillis(); int used = Texture.apply(m, use, src, 2000, side, null); System.out.printf("texture: %d triangles, %d pictures used, %.1f s%n", m.nt(), used, (System.currentTimeMillis() - t0) / 1000.0);
        byte[] jpg = Texture.jpeg(m, 90); java.nio.file.Files.write(new File(a[1] + "_tex.jpg").toPath(), jpg);
        MeshIO.glbTex(m, jpg, new File(a[1] + "_tex.glb")); MeshIO.objTex(m, new File(a[1]).getName() + "_tex", new File(a[1] + "_tex.obj"), new File(a[1] + "_tex.mtl"));
        int W = 640, H = 560; int[] one = new int[W * H]; float[] zb = new float[W * H]; java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(W * 3, H * 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        TriMesh plain = m.copy(); plain.uv = null; plain.tex = null; float[][] poses = {{0f, 0f}, {0.6f, 0.2f}, {-0.6f, 0.2f}};
        for (int k = 0; k < 3; k++) { MeshRender.render(plain, one, zb, W, H, poses[k][0], poses[k][1], 1.5f, 0, 0, 2, 0xFF202020); bi.setRGB(k * W, 0, W, H, one, 0, W); MeshRender.render(m, one, zb, W, H, poses[k][0], poses[k][1], 1.5f, 0, 0, 2, 0xFF202020); bi.setRGB(k * W, H, W, H, one, 0, W); }
        javax.imageio.ImageIO.write(bi, "png", new File(a[1] + "_tex.png"));
    }
    static double[] m3(double[] A, double[] B) { double[] C = new double[9]; for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) C[i * 3 + j] = A[i * 3] * B[j] + A[i * 3 + 1] * B[3 + j] + A[i * 3 + 2] * B[6 + j]; return C; }
}
