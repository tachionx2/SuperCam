package app.ultrazoom.sr.d3;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.imgcodecs.Imgcodecs;

import java.util.Arrays;

import app.ultrazoom.sr.core.Par;

/**
 * Texture for a reconstructed mesh, taken from the pictures themselves. Every triangle gets its own small patch of one square picture
 * (two triangles per square cell). Each texel is the blend of the pictures that see that piece of surface best: frontal, not hidden by
 * other parts of the model, away from the picture border. The blend weights vary smoothly over the surface, so there are no seams
 * between neighbouring triangles. Where no picture sees the surface, the colour of the vertices is kept.
 */
public final class Texture {
    private Texture() { }

    /** Largest number of triangles that fits a texture of the given side (cells of at least 6 texels). */
    public static int maxTriangles(int side) { int c = side / 6; return 2 * c * c; }

    /**
     * Compute m.uv / m.tex / m.texW. `r` holds the cameras (same frame as the mesh), `src` the pictures, `maxSide` the size at which they are read.
     * Returns the number of pictures used, or -1 if the mesh has too many triangles for this texture size.
     */
    public static int apply(final TriMesh m, final Recon.Result r, Recon.Source src, int maxSide, final int side, Recon.Progress pg) {
        final int T = m.nt(), nv = m.nv(); if (T == 0 || T > maxTriangles(side) || r.camR == null) return -1; if (m.nrm == null) m.normals();
        final int cols = (int) Math.ceil(Math.sqrt((T + 1) / 2)), s = side / Math.max(1, ((long) cols * cols * 2 < T ? cols + 1 : cols)); final int ncol = side / s;
        final float span = s - 4.5f; final float[] uv = new float[T * 6]; final int[] tex = new int[side * side]; final short[] wsum = new short[side * side];
        // layout and base colour (vertex colours)
        Par.range(0, T, new Par.Body() { public void run(int t) {
            int cell = t / 2, ox = (cell % ncol) * s, oy = (cell / ncol) * s; boolean up = (t & 1) == 0; float inv = 1f / side;
            float ax = up ? ox + 1.5f : ox + s - 1.5f, ay = up ? oy + 1.5f : oy + s - 1.5f, d = up ? span : -span;
            uv[t * 6] = ax * inv; uv[t * 6 + 1] = ay * inv; uv[t * 6 + 2] = (ax + d) * inv; uv[t * 6 + 3] = ay * inv; uv[t * 6 + 4] = ax * inv; uv[t * 6 + 5] = (ay + d) * inv;
            int c0 = m.col[m.tri[t * 3]], c1 = m.col[m.tri[t * 3 + 1]], c2 = m.col[m.tri[t * 3 + 2]];
            for (int j = 0; j < s; j++) for (int i = 0; i < s; i++) { if (up != (i + j <= s - 1)) continue;
                float b1 = Math.max(0, Math.min(1, (up ? i + 0.5f - 1.5f : s - 1.5f - (i + 0.5f)) / span)), b2 = Math.max(0, Math.min(1 - b1, (up ? j + 0.5f - 1.5f : s - 1.5f - (j + 0.5f)) / span)), b0 = 1 - b1 - b2;
                int rr = (int) (b0 * ((c0 >> 16) & 255) + b1 * ((c1 >> 16) & 255) + b2 * ((c2 >> 16) & 255)), g = (int) (b0 * ((c0 >> 8) & 255) + b1 * ((c1 >> 8) & 255) + b2 * ((c2 >> 8) & 255)), b = (int) (b0 * (c0 & 255) + b1 * (c1 & 255) + b2 * (c2 & 255));
                tex[(oy + j) * side + ox + i] = rr << 16 | g << 8 | b; }
        } });
        // how well every picture sees every vertex (0..255), with a depth test against the mesh itself
        final int N = r.camR.length; final byte[][] wq = new byte[N][]; final byte[] wmax = new byte[nv]; int cams = 0;
        final int ZW = 360, ZH = Math.max(8, (int) Math.round(ZW * (double) r.H / r.W)); final float zs = ZW / (float) r.W;
        for (int ci = 0; ci < N; ci++) {
            if (r.camR[ci] == null) continue; cams++;
            if (pg != null) { if (pg.cancelled()) return 0; pg.step("texture", 0.3f * ci / N, ""); }
            final double[] R = r.camR[ci], t = r.camT[ci]; final float[] px = new float[nv], py = new float[nv], pz = new float[nv]; final byte[] w = wq[ci] = new byte[nv];
            final float[] zb = new float[ZW * ZH]; Arrays.fill(zb, Float.MAX_VALUE);
            Par.range(0, nv, new Par.Body() { public void run(int i) {
                double X = m.v[i * 3], Y = m.v[i * 3 + 1], Z = m.v[i * 3 + 2], x = R[0] * X + R[1] * Y + R[2] * Z + t[0], y = R[3] * X + R[4] * Y + R[5] * Z + t[1], z = R[6] * X + R[7] * Y + R[8] * Z + t[2];
                pz[i] = (float) z; if (z <= 1e-9) { px[i] = py[i] = Float.NaN; return; }
                double xn = x / z, yn = y / z, d = 1 + r.k1 * (xn * xn + yn * yn); px[i] = (float) (r.f * xn * d + r.cx); py[i] = (float) (r.f * yn * d + r.cy);
            } });
            for (int q = 0; q < T * 3; q += 3) {   // depth picture of the mesh as seen by this camera
                int a = m.tri[q], b = m.tri[q + 1], c = m.tri[q + 2]; if (pz[a] <= 1e-9 || pz[b] <= 1e-9 || pz[c] <= 1e-9) continue;
                float x0 = px[a] * zs, y0 = py[a] * zs, x1 = px[b] * zs, y1 = py[b] * zs, x2 = px[c] * zs, y2 = py[c] * zs;
                int minX = (int) Math.max(0, Math.floor(Math.min(x0, Math.min(x1, x2)))), maxX = (int) Math.min(ZW - 1, Math.ceil(Math.max(x0, Math.max(x1, x2)))), minY = (int) Math.max(0, Math.floor(Math.min(y0, Math.min(y1, y2)))), maxY = (int) Math.min(ZH - 1, Math.ceil(Math.max(y0, Math.max(y1, y2))));
                if (minX > maxX || minY > maxY || (maxX - minX) > ZW || (maxY - minY) > ZH) continue;
                float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0), zmin = Math.min(pz[a], Math.min(pz[b], pz[c]));
                if (Math.abs(area) < 1e-6f) { int xi = Math.round(x0), yi = Math.round(y0); if (xi >= 0 && yi >= 0 && xi < ZW && yi < ZH && zmin < zb[yi * ZW + xi]) zb[yi * ZW + xi] = zmin; continue; }
                float inv = 1 / area;
                for (int y = minY; y <= maxY; y++) for (int x = minX; x <= maxX; x++) {
                    float w1 = ((x - x0) * (y2 - y0) - (x2 - x0) * (y - y0)) * inv, w2 = ((x1 - x0) * (y - y0) - (x - x0) * (y1 - y0)) * inv, w0 = 1 - w1 - w2; if (w0 < -0.02f || w1 < -0.02f || w2 < -0.02f) continue;
                    float z = w0 * pz[a] + w1 * pz[b] + w2 * pz[c]; if (z < zb[y * ZW + x]) zb[y * ZW + x] = z; }
            }
            final double[] C = {-(R[0] * t[0] + R[3] * t[1] + R[6] * t[2]), -(R[1] * t[0] + R[4] * t[1] + R[7] * t[2]), -(R[2] * t[0] + R[5] * t[1] + R[8] * t[2])};
            Par.range(0, nv, new Par.Body() { public void run(int i) {
                if (!(pz[i] > 1e-9) || Float.isNaN(px[i])) return; float u = px[i] / r.W, v = py[i] / r.H; if (u < 0.02f || v < 0.02f || u > 0.98f || v > 0.98f) return;
                double dx = C[0] - m.v[i * 3], dy = C[1] - m.v[i * 3 + 1], dz = C[2] - m.v[i * 3 + 2], dn = Math.sqrt(dx * dx + dy * dy + dz * dz), cs = (dx * m.nrm[i * 3] + dy * m.nrm[i * 3 + 1] + dz * m.nrm[i * 3 + 2]) / Math.max(1e-12, dn); if (cs < 0.2) return;
                int xi = Math.min(ZW - 1, (int) (px[i] * zs)), yi = Math.min(ZH - 1, (int) (py[i] * zs)); float near = Float.MAX_VALUE;   // nearest surface around the pixel
                for (int yy = Math.max(0, yi - 1); yy <= Math.min(ZH - 1, yi + 1); yy++) for (int xx = Math.max(0, xi - 1); xx <= Math.min(ZW - 1, xi + 1); xx++) near = Math.min(near, zb[yy * ZW + xx]);
                if (pz[i] > near * 1.04f) return;   // hidden behind another part of the model
                double edge = Math.min(Math.min(u, 1 - u), Math.min(v, 1 - v)), fall = Math.min(1, (edge - 0.02) / 0.10); w[i] = (byte) Math.max(1, (int) (255 * cs * cs * (0.3 + 0.7 * fall)));
            } });
            for (int i = 0; i < nv; i++) if ((w[i] & 255) > (wmax[i] & 255)) wmax[i] = w[i];
        }
        // paint, one picture at a time
        int used = 0, done = 0;
        for (int ci = 0; ci < N; ci++) {
            if (wq[ci] == null) continue; done++;
            if (pg != null) { if (pg.cancelled()) return 0; pg.step("texture", 0.3f + 0.7f * done / Math.max(1, cams), ""); }
            final byte[] w = wq[ci]; final float[] e = new float[nv]; boolean any = false;
            for (int i = 0; i < nv; i++) { float v = (w[i] & 255) - 0.72f * (wmax[i] & 255); if (v > 0) { e[i] = v / 255f; any = true; } }   // only the pictures close to the best one contribute
            if (!any) continue;
            Mat img = Recon.oriented(src.load(ci, maxSide), r.W, r.H); if (img == null || img.empty()) continue;
            final int iw = img.cols(), ih = img.rows(); final byte[] bgr = new byte[iw * ih * 3]; img.get(0, 0, bgr); img.release();
            final double R[] = r.camR[ci], t[] = r.camT[ci], sc = iw / (double) r.W; used++;
            Par.range(0, T, new Par.Body() { public void run(int tt) {
                int a = m.tri[tt * 3], b = m.tri[tt * 3 + 1], c = m.tri[tt * 3 + 2]; float ea = e[a], eb = e[b], ec = e[c]; if (ea <= 0 && eb <= 0 && ec <= 0) return;
                int cell = tt / 2, ox = (cell % ncol) * s, oy = (cell / ncol) * s; boolean up = (tt & 1) == 0;
                for (int j = 0; j < s; j++) for (int i = 0; i < s; i++) { if (up != (i + j <= s - 1)) continue;
                    float b1 = (up ? i + 0.5f - 1.5f : s - 1.5f - (i + 0.5f)) / span, b2 = (up ? j + 0.5f - 1.5f : s - 1.5f - (j + 0.5f)) / span, b0 = 1 - b1 - b2;
                    float k1 = Math.max(0, Math.min(1, b1)), k2 = Math.max(0, Math.min(1 - k1, b2)), k0 = 1 - k1 - k2, wt = k0 * ea + k1 * eb + k2 * ec; if (wt <= 0.004f) continue;
                    double X = b0 * m.v[a * 3] + b1 * m.v[b * 3] + b2 * m.v[c * 3], Y = b0 * m.v[a * 3 + 1] + b1 * m.v[b * 3 + 1] + b2 * m.v[c * 3 + 1], Z = b0 * m.v[a * 3 + 2] + b1 * m.v[b * 3 + 2] + b2 * m.v[c * 3 + 2];
                    double z = R[6] * X + R[7] * Y + R[8] * Z + t[2]; if (z <= 1e-9) continue; double xn = (R[0] * X + R[1] * Y + R[2] * Z + t[0]) / z, yn = (R[3] * X + R[4] * Y + R[5] * Z + t[1]) / z, d = 1 + r.k1 * (xn * xn + yn * yn);
                    double u = (r.f * xn * d + r.cx) * sc - 0.5, v = (r.f * yn * d + r.cy) * sc - 0.5; int x0 = (int) Math.floor(u), y0 = (int) Math.floor(v); if (x0 < 0 || y0 < 0 || x0 >= iw - 1 || y0 >= ih - 1) continue;
                    float fx = (float) (u - x0), fy = (float) (v - y0); int p = (y0 * iw + x0) * 3, q = p + iw * 3; float w00 = (1 - fx) * (1 - fy), w10 = fx * (1 - fy), w01 = (1 - fx) * fy, w11 = fx * fy;
                    float bb = w00 * (bgr[p] & 255) + w10 * (bgr[p + 3] & 255) + w01 * (bgr[q] & 255) + w11 * (bgr[q + 3] & 255), gg = w00 * (bgr[p + 1] & 255) + w10 * (bgr[p + 4] & 255) + w01 * (bgr[q + 1] & 255) + w11 * (bgr[q + 4] & 255), rr = w00 * (bgr[p + 2] & 255) + w10 * (bgr[p + 5] & 255) + w01 * (bgr[q + 2] & 255) + w11 * (bgr[q + 5] & 255);
                    int idx = (oy + j) * side + ox + i, wi = Math.max(1, (int) (wt * 400)), W0 = wsum[idx]; int old = tex[idx]; float inv = 1f / (W0 + wi);
                    int nr = (int) ((((old >> 16) & 255) * W0 + rr * wi) * inv + 0.5f), ng = (int) ((((old >> 8) & 255) * W0 + gg * wi) * inv + 0.5f), nb = (int) (((old & 255) * W0 + bb * wi) * inv + 0.5f);
                    tex[idx] = Math.min(255, nr) << 16 | Math.min(255, ng) << 8 | Math.min(255, nb); wsum[idx] = (short) Math.min(30000, W0 + wi); }
            } });
        }
        m.uv = uv; m.tex = tex; m.texW = side; return used;
    }

    /** The texture picture of a mesh as JPEG bytes. */
    public static byte[] jpeg(TriMesh m, int quality) {
        int n = m.texW; Mat im = new Mat(n, n, CvType.CV_8UC3); byte[] row = new byte[n * 3];
        for (int y = 0; y < n; y++) { for (int x = 0; x < n; x++) { int c = m.tex[y * n + x]; row[x * 3] = (byte) c; row[x * 3 + 1] = (byte) (c >> 8); row[x * 3 + 2] = (byte) (c >> 16); } im.put(y, 0, row); }
        MatOfByte out = new MatOfByte(); Imgcodecs.imencode(".jpg", im, out, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality)); byte[] b = out.toArray(); out.release(); im.release(); return b;
    }
}
