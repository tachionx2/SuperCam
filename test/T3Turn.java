
import app.ultrazoom.sr.d3.*;
import org.opencv.core.*; import org.opencv.imgcodecs.Imgcodecs; import org.opencv.imgproc.Imgproc;
import java.io.File; import java.util.*;
/**
 * Fixed camera, turning subject. Builds a test set from real pictures taken around an object: the object (cut out with the reconstructed mesh)
 * is pasted on one and the same background picture, as if the camera had stood still while the object turned. Then reconstructs it with and without
 * the fixed-camera option.  T3Turn <object pictures> <background picture> <work dir> <out prefix>
 */
public class T3Turn {
    static Recon.Source dirSource(final ArrayList<File> fs) { return new Recon.Source() { public int count() { return fs.size(); }
        public Mat load(int i, int maxSide) { Mat m = Imgcodecs.imread(fs.get(i).getPath(), Imgcodecs.IMREAD_COLOR); if (m.empty()) return null; double s = maxSide / (double) Math.max(m.cols(), m.rows()); if (s < 1) { Mat d = new Mat(); Imgproc.resize(m, d, new Size(Math.round(m.cols() * s), Math.round(m.rows() * s)), 0, 0, Imgproc.INTER_AREA); m.release(); m = d; } return m; } }; }
    public static void main(String[] a) throws Exception {
        Recon.loadNative(); File[] all = new File(a[0]).listFiles(); Arrays.sort(all); ArrayList<File> fs = new ArrayList<File>(); for (File f : all) if (f.getName().toLowerCase().endsWith(".jpg")) fs.add(f);
        Recon.Params p = new Recon.Params(); p.quality = 0; p.object = true; Recon.Source src = dirSource(fs); Recon.Result r = Recon.run(src, p, null); if (r.mesh == null) { System.out.println("reference failed " + r.error); return; }
        // tight box around the middle of the model = "the object"
        float[] v = r.mesh.v; int nv = v.length / 3; float[][] ax = new float[3][nv]; for (int i = 0; i < nv; i++) for (int k = 0; k < 3; k++) ax[k][i] = v[i * 3 + k]; float[] lo = new float[3], hi = new float[3]; for (int k = 0; k < 3; k++) { Arrays.sort(ax[k]); lo[k] = ax[k][(int) (nv * 0.2)]; hi[k] = ax[k][(int) (nv * 0.8)]; }
        File wd = new File(a[2]); wd.mkdirs(); for (File f : wd.listFiles()) f.delete(); ArrayList<File> out = new ArrayList<File>(); Mat bg0 = Imgcodecs.imread(a[1]);
        for (int i = 0; i < fs.size(); i++) { if (r.camR[i] == null) continue; Mat im = src.load(i, 1600); im = Recon.oriented(im, r.W, r.H); double sc = im.cols() / (double) r.W; Mat mask = Mat.zeros(im.rows(), im.cols(), CvType.CV_8U); double[] R = r.camR[i], t = r.camT[i];
            for (int q = 0; q < nv; q++) { double X = v[q * 3], Y = v[q * 3 + 1], Z = v[q * 3 + 2]; if (X < lo[0] || X > hi[0] || Y < lo[1] || Y > hi[1] || Z < lo[2] || Z > hi[2]) continue; double z = R[6] * X + R[7] * Y + R[8] * Z + t[2]; if (z <= 0) continue; double x = (R[0] * X + R[1] * Y + R[2] * Z + t[0]) / z, y = (R[3] * X + R[4] * Y + R[5] * Z + t[1]) / z;
                Imgproc.circle(mask, new Point((r.f * x + r.cx) * sc, (r.f * y + r.cy) * sc), 5, new Scalar(255), -1); }
            Mat bg = new Mat(); Imgproc.resize(bg0, bg, im.size()); Mat noise = new Mat(im.size(), im.type()); Core.randn(noise, 0, 1.5); Core.add(bg, noise, bg, new Mat(), im.type()); im.copyTo(bg, mask);
            File f = new File(wd, String.format("t_%03d.jpg", i)); Imgcodecs.imwrite(f.getPath(), bg); out.add(f); im.release(); bg.release(); mask.release(); }
        System.out.println("test set: " + out.size() + " pictures, object on a still background");
        for (int mode = 0; mode < 2; mode++) { Recon.Params q = new Recon.Params(); q.quality = 1; q.object = true; q.fixedCamera = mode == 1; long t0 = System.currentTimeMillis(); Recon.Result rr = Recon.run(dirSource(out), q, null);
            System.out.println((mode == 1 ? "FIXED CAMERA option: " : "normal reconstruction: ") + "error=" + rr.error + ", placed " + rr.registered + " of " + out.size() + ", points " + rr.points + String.format(", rms %.2f px, f %.3f, %.0f s", rr.rms, rr.focalRel, (System.currentTimeMillis() - t0) / 1000.0) + (rr.mesh != null ? ", triangles " + rr.mesh.nt() : ""));
            if (rr.registered >= 3 && rr.centres != null) { double mn = 1e9, mx = 0; for (int i = 0; i < rr.centres.length; i += 3) for (int j = i + 3; j < rr.centres.length; j += 3) { double d = Math.sqrt(Math.pow(rr.centres[i] - rr.centres[j], 2) + Math.pow(rr.centres[i + 1] - rr.centres[j + 1], 2) + Math.pow(rr.centres[i + 2] - rr.centres[j + 2], 2)); mx = Math.max(mx, d); } System.out.printf("   largest distance between (virtual) camera positions: %.2f%n", mx); }
            if (rr.mesh != null) { TriMesh m = rr.mesh.limit(120000); m.normals(); int W = 520, H = 520; int[] one = new int[W * H]; float[] zb = new float[W * H]; java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(W * 3, H, java.awt.image.BufferedImage.TYPE_INT_ARGB); float[] yw = {0f, 0.7f, -0.7f};
                for (int k = 0; k < 3; k++) { MeshRender.render(m, one, zb, W, H, yw[k], 0.15f, 1.2f, 0, 0, 2, 0xFF202020); bi.setRGB(k * W, 0, W, H, one, 0, W); } javax.imageio.ImageIO.write(bi, "png", new File(a[3] + (mode == 1 ? "_fixed" : "_normal") + ".png")); }
        }
    }
}
