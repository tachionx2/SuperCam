import app.ultrazoom.sr.d3.*;
import org.opencv.core.*; import org.opencv.imgcodecs.Imgcodecs; import org.opencv.imgproc.Imgproc;
import java.io.File; import java.util.*;
/** T3Recon <folder of images> <out prefix> <quality 0-2> <object 0/1> [focalRel] [max images] */
public class T3Recon {
    public static void main(String[] a) throws Exception {
        Recon.loadNative(); Recon.DEBUG = true;
        File[] all = new File(a[0]).listFiles(); Arrays.sort(all); final ArrayList<File> fs = new ArrayList<File>();
        for (File f : all) { String n = f.getName().toLowerCase(); if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")) fs.add(f); }
        int max = a.length > 5 ? Integer.parseInt(a[5]) : 999; while (fs.size() > max) fs.remove(fs.size() - 1);
        Recon.Params p = new Recon.Params(); p.quality = Integer.parseInt(a[2]); p.object = a[3].equals("1"); if (a.length > 4) p.focalRel = Double.parseDouble(a[4]);
        final long t0 = System.currentTimeMillis(); final String[] last = {""};
        Recon.Result r = Recon.run(new Recon.Source() {
            public int count() { return fs.size(); }
            public Mat load(int i, int maxSide) { Mat m = Imgcodecs.imread(fs.get(i).getPath(), Imgcodecs.IMREAD_COLOR); if (m.empty()) return null; double s = maxSide / (double) Math.max(m.cols(), m.rows()); if (s < 1) { Mat d = new Mat(); Imgproc.resize(m, d, new Size(Math.round(m.cols() * s), Math.round(m.rows() * s)), 0, 0, Imgproc.INTER_AREA); m.release(); m = d; } return m; }
        }, p, new Recon.Progress() { public void step(String st, float f, String d) { if (!st.equals(last[0])) { System.out.printf("  [%5.1f s] %s%n", (System.currentTimeMillis() - t0) / 1000.0, st); last[0] = st; } } public boolean cancelled() { return false; } });
        System.out.print(r.log); System.out.printf("error=%s  total %.1f s  heap %d MB%n", r.error, (System.currentTimeMillis() - t0) / 1000.0, (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20);
        if (r.mesh == null) return;
        double[] av = r.mesh.areaVolume(); float[] b = r.mesh.bounds(); System.out.printf("mesh: %d vertices, %d triangles, box %.2f x %.2f x %.2f%n", r.mesh.nv(), r.mesh.nt(), b[3] - b[0], b[4] - b[1], b[5] - b[2]);
        MeshIO.ply(r.mesh, new File(a[1] + ".ply")); MeshIO.glb(r.mesh, new File(a[1] + ".glb"));
        TriMesh view = r.mesh.limit(120000); view.normals(); int W = 520, H = 520; int[] img = new int[W * H * 4]; int[] one = new int[W * H]; float[] zb = new float[W * H];
        float[][] poses = {{0f, 0f, 0}, {0.6f, 0.15f, 0}, {-0.6f, 0.15f, 0}, {0f, 0f, 1}};
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(W * 4, H, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int k = 0; k < 4; k++) { MeshRender.render(view, one, zb, W, H, poses[k][0], poses[k][1], 1.15f, 0, 0, (int) poses[k][2], 0xFF202020); bi.setRGB(k * W, 0, W, H, one, 0, W); }
        javax.imageio.ImageIO.write(bi, "png", new File(a[1] + ".png"));
    }
}
