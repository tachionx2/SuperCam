import app.ultrazoom.sr.d3.*;
import java.io.File;
public class T3Vol {
    public static void main(String[] a) throws Exception {
        // depth maps of a sphere (radius 1) seen from 14 directions, with noise; fused and meshed: area 4 pi = 12.566, volume 4.189
        java.util.Random r = new java.util.Random(1); int W = 240, H = 240; double f = 300;
        Tsdf vol = new Tsdf(new float[]{-1.3f, -1.3f, -1.3f}, new float[]{1.3f, 1.3f, 1.3f}, 96, 20000000L); long t0 = System.currentTimeMillis();
        for (int k = 0; k < 14; k++) {
            double az = k * 2.4, el = Math.asin(-0.9 + 1.8 * (k + 0.5) / 14); double[] C = {4 * Math.cos(el) * Math.cos(az), 4 * Math.sin(el), 4 * Math.cos(el) * Math.sin(az)};
            double[] zc = {-C[0] / 4, -C[1] / 4, -C[2] / 4}, up = Math.abs(zc[1]) > 0.9 ? new double[]{1, 0, 0} : new double[]{0, 1, 0};
            double[] xc = {up[1] * zc[2] - up[2] * zc[1], up[2] * zc[0] - up[0] * zc[2], up[0] * zc[1] - up[1] * zc[0]}; double n = Math.sqrt(xc[0] * xc[0] + xc[1] * xc[1] + xc[2] * xc[2]); for (int i = 0; i < 3; i++) xc[i] /= n;
            double[] yc = {zc[1] * xc[2] - zc[2] * xc[1], zc[2] * xc[0] - zc[0] * xc[2], zc[0] * xc[1] - zc[1] * xc[0]};
            Tsdf.View v = new Tsdf.View(); v.w = W; v.h = H; v.f = f; v.cx = W / 2.0; v.cy = H / 2.0; v.R = new double[]{xc[0], xc[1], xc[2], yc[0], yc[1], yc[2], zc[0], zc[1], zc[2]};
            v.t = new double[3]; for (int i = 0; i < 3; i++) v.t[i] = -(v.R[i * 3] * C[0] + v.R[i * 3 + 1] * C[1] + v.R[i * 3 + 2] * C[2]);
            v.depth = new float[W * H]; v.rgb = new int[W * H];
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { double dx = (x - v.cx) / f, dy = (y - v.cy) / f; double[] d = {xc[0] * dx + yc[0] * dy + zc[0], xc[1] * dx + yc[1] * dy + zc[1], xc[2] * dx + yc[2] * dy + zc[2]};
                double A = d[0] * d[0] + d[1] * d[1] + d[2] * d[2], B = 2 * (C[0] * d[0] + C[1] * d[1] + C[2] * d[2]), Cc = 15, disc = B * B - 4 * A * Cc; if (disc <= 0) continue; double tz = (-B - Math.sqrt(disc)) / (2 * A);
                v.depth[y * W + x] = (float) (tz * (1 + 0.002 * r.nextGaussian())); double px = C[0] + d[0] * tz, py = C[1] + d[1] * tz; v.rgb[y * W + x] = (px > 0 ? 0xC00000 : 0x0000C0) | (py > 0 ? 0x00A000 : 0); }
            vol.integrate(v);
        }
        TriMesh m = vol.mesh(1); long t1 = System.currentTimeMillis(); int n0 = m.nt(); m = m.largeComponents(0.05); m.smooth(2); double[] av = m.areaVolume(); m.normals();
        double rmax = 0, rmin = 9, out = 0; for (int i = 0; i < m.nv(); i++) { double rr = Math.sqrt(m.v[i * 3] * m.v[i * 3] + m.v[i * 3 + 1] * m.v[i * 3 + 1] + m.v[i * 3 + 2] * m.v[i * 3 + 2]); rmax = Math.max(rmax, rr); rmin = Math.min(rmin, rr); out += (m.nrm[i * 3] * m.v[i * 3] + m.nrm[i * 3 + 1] * m.v[i * 3 + 1] + m.nrm[i * 3 + 2] * m.v[i * 3 + 2]) / rr; }
        System.out.printf("volume %dx%dx%d, %d ms, %d triangles (%d kept), area %.3f (12.566), volume %.3f (4.189), radius %.3f..%.3f, normals outward %.2f%n", vol.nx, vol.ny, vol.nz, t1 - t0, n0, m.nt(), av[0], av[1], rmin, rmax, out / m.nv());
        TriMesh s = m.limit(8000); System.out.printf("simplified to %d triangles, area %.3f%n", s.nt(), s.areaVolume()[0]);
        File d = new File("/tmp/uzt"); MeshIO.ply(m, new File(d, "s.ply")); MeshIO.obj(s, new File(d, "s.obj")); MeshIO.stl(s, new File(d, "s.stl")); MeshIO.glb(m, new File(d, "s.glb"));
        int[] img = new int[400 * 400]; float[] zb = new float[400 * 400]; long t2 = System.currentTimeMillis(); MeshRender.render(m, img, zb, 400, 400, 0.6f, 0.3f, 1f, 0, 0, 0, 0xFF101010); long t3 = System.currentTimeMillis();
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(400, 400, java.awt.image.BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, 400, 400, img, 0, 400); javax.imageio.ImageIO.write(bi, "png", new File(d, "s.png"));
        System.out.println("render " + (t3 - t2) + " ms; files: " + new File(d, "s.ply").length() + " " + new File(d, "s.obj").length() + " " + new File(d, "s.stl").length() + " " + new File(d, "s.glb").length());
    }
}
