package app.ultrazoom.sr.d3;

/**
 * Volumetric fusion of depth maps (truncated signed distance, positive in front of the surface) and surface extraction
 * by marching tetrahedra. Pure Java.
 */
public final class Tsdf {
    public final int nx, ny, nz; public final float vox; public final float[] org;
    private final short[] d, w; private final byte[] cr, cg, cb; private final float trunc;

    /** Volume covering the box [lo, hi] with about `res` voxels along its longest side (fewer if `maxVoxels` would be exceeded). */
    public Tsdf(float[] lo, float[] hi, int res, long maxVoxels) {
        float sx = hi[0] - lo[0], sy = hi[1] - lo[1], sz = hi[2] - lo[2], m = Math.max(sx, Math.max(sy, sz)), vx = m / res;
        while ((long) (sx / vx + 3) * (long) (sy / vx + 3) * (long) (sz / vx + 3) > maxVoxels) vx *= 1.05f;
        vox = vx; nx = (int) (sx / vx) + 3; ny = (int) (sy / vx) + 3; nz = (int) (sz / vx) + 3; org = new float[]{lo[0] - vx, lo[1] - vx, lo[2] - vx};
        int n = nx * ny * nz; d = new short[n]; w = new short[n]; cr = new byte[n]; cg = new byte[n]; cb = new byte[n]; trunc = 3 * vx;
    }

    /** A depth map with its camera: world point X -> camera R X + t, pixel = f x/z + c. depth <= 0 means no data; rgb is 0xRRGGBB. */
    public static final class View {
        public int w, h; public float[] depth; public int[] rgb; public short[] c565; public double f, cx, cy; public double[] R, t;
        int colour(int q) { if (rgb != null) return rgb[q]; int c = c565[q] & 0xFFFF; return ((c >> 11) << 3 | 4) << 16 | (((c >> 5) & 63) << 2 | 2) << 8 | ((c & 31) << 3 | 4); }
        public double[] centre() { return new double[]{-(R[0] * t[0] + R[3] * t[1] + R[6] * t[2]), -(R[1] * t[0] + R[4] * t[1] + R[7] * t[2]), -(R[2] * t[0] + R[5] * t[1] + R[8] * t[2])}; }
    }

    public void integrate(View vw) {
        double[] C = vw.centre(), R = vw.R; float step = vox * 0.75f; int ns = (int) Math.ceil(2 * trunc / step);
        for (int y = 0; y < vw.h; y++) for (int x = 0; x < vw.w; x++) {
            float z = vw.depth[y * vw.w + x]; if (z <= 0) continue;
            double dx = (x - vw.cx) / vw.f, dy = (y - vw.cy) / vw.f;   // camera ray with unit depth
            double wx = R[0] * dx + R[3] * dy + R[6], wy = R[1] * dx + R[4] * dy + R[7], wz = R[2] * dx + R[5] * dy + R[8];
            int c = vw.colour(y * vw.w + x); int last = -1;
            for (int s = 0; s <= ns; s++) {
                double tz = z - trunc + s * step; if (tz <= 0) continue;
                int ix = (int) Math.floor((C[0] + wx * tz - org[0]) / vox + 0.5), iy = (int) Math.floor((C[1] + wy * tz - org[1]) / vox + 0.5), iz = (int) Math.floor((C[2] + wz * tz - org[2]) / vox + 0.5);
                if (ix < 0 || iy < 0 || iz < 0 || ix >= nx || iy >= ny || iz >= nz) continue;
                int q = (iz * ny + iy) * nx + ix; if (q == last) continue; last = q;
                // signed distance of the voxel centre along this ray
                double vx = org[0] + ix * vox - C[0], vy = org[1] + iy * vox - C[1], vz = org[2] + iz * vox - C[2], depthV = R[6] * vx + R[7] * vy + R[8] * vz;
                double sd = (z - depthV) / trunc; if (sd > 1) sd = 1; else if (sd < -1) continue;
                int ww = w[q]; float nd = (d[q] / 32767f * ww + (float) sd) / (ww + 1); d[q] = (short) Math.round(nd * 32767f);
                if (Math.abs(sd) < 0.5) { int cw = Math.min(ww, 30); cr[q] = (byte) (((cr[q] & 255) * cw + ((c >> 16) & 255)) / (cw + 1)); cg[q] = (byte) (((cg[q] & 255) * cw + ((c >> 8) & 255)) / (cw + 1)); cb[q] = (byte) (((cb[q] & 255) * cw + (c & 255)) / (cw + 1)); }
                else if (ww == 0) { cr[q] = (byte) (c >> 16); cg[q] = (byte) (c >> 8); cb[q] = (byte) c; }
                if (ww < 200) w[q] = (short) (ww + 1);
            }
        }
    }

    private static final int[][] CORNER = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}};
    private static final int[][] TETS = {{0, 5, 1, 6}, {0, 1, 2, 6}, {0, 2, 3, 6}, {0, 3, 7, 6}, {0, 7, 4, 6}, {0, 4, 5, 6}};

    /** Extract the zero surface; only cells whose eight corners were observed at least `minWeight` times are used. */
    public TriMesh mesh(int minWeight) {
        FloatList vs = new FloatList(); IntList cs = new IntList(), ts = new IntList(); TriMesh.LongMap edge = new TriMesh.LongMap(1 << 16);
        long N = (long) nx * ny * nz; int[] ci = new int[8]; float[] cd = new float[8]; int[] iv = new int[4], ov = new int[4];
        for (int z = 0; z < nz - 1; z++) for (int y = 0; y < ny - 1; y++) for (int x = 0; x < nx - 1; x++) {
            boolean ok = true, neg = false, pos = false;
            for (int k = 0; k < 8 && ok; k++) { int q = ((z + CORNER[k][2]) * ny + y + CORNER[k][1]) * nx + x + CORNER[k][0]; if (w[q] < minWeight) ok = false; else { ci[k] = q; cd[k] = d[q]; if (cd[k] < 0) neg = true; else pos = true; } }
            if (!ok || !neg || !pos) continue;
            for (int[] t : TETS) {
                int ni = 0, no = 0; for (int k = 0; k < 4; k++) { if (cd[t[k]] < 0) iv[ni++] = t[k]; else ov[no++] = t[k]; }
                if (ni == 0 || ni == 4) continue;
                // direction from the inside corners to the outside ones: the triangle normal must follow it
                float gx = 0, gy = 0, gz = 0; for (int k = 0; k < ni; k++) { gx -= CORNER[iv[k]][0] / (float) ni; gy -= CORNER[iv[k]][1] / (float) ni; gz -= CORNER[iv[k]][2] / (float) ni; } for (int k = 0; k < no; k++) { gx += CORNER[ov[k]][0] / (float) no; gy += CORNER[ov[k]][1] / (float) no; gz += CORNER[ov[k]][2] / (float) no; }
                if (ni == 1 || ni == 3) {
                    int[] one = ni == 1 ? iv : ov, three = ni == 1 ? ov : iv;
                    emit(vs, cs, ts, edge, N, ci, cd, one[0], three[0], one[0], three[1], one[0], three[2], gx, gy, gz);
                } else {
                    emit(vs, cs, ts, edge, N, ci, cd, iv[0], ov[0], iv[0], ov[1], iv[1], ov[1], gx, gy, gz);
                    emit(vs, cs, ts, edge, N, ci, cd, iv[0], ov[0], iv[1], ov[1], iv[1], ov[0], gx, gy, gz);
                }
            }
        }
        return new TriMesh(vs.toArray(), cs.toArray(), ts.toArray());
    }

    private void emit(FloatList vs, IntList cs, IntList ts, TriMesh.LongMap edge, long N, int[] ci, float[] cd, int a0, int a1, int b0, int b1, int c0, int c1, float gx, float gy, float gz) {
        int a = vert(vs, cs, edge, N, ci[a0], ci[a1], cd[a0], cd[a1]), b = vert(vs, cs, edge, N, ci[b0], ci[b1], cd[b0], cd[b1]), c = vert(vs, cs, edge, N, ci[c0], ci[c1], cd[c0], cd[c1]);
        if (a == b || b == c || a == c) return;
        float[] v = vs.a; float ux = v[b * 3] - v[a * 3], uy = v[b * 3 + 1] - v[a * 3 + 1], uz = v[b * 3 + 2] - v[a * 3 + 2], wx = v[c * 3] - v[a * 3], wy = v[c * 3 + 1] - v[a * 3 + 1], wz = v[c * 3 + 2] - v[a * 3 + 2];
        float nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nzz = ux * wy - uy * wx;
        if (nx * gx + ny * gy + nzz * gz >= 0) { ts.add(a); ts.add(b); ts.add(c); } else { ts.add(a); ts.add(c); ts.add(b); }
    }

    private int vert(FloatList vs, IntList cs, TriMesh.LongMap edge, long N, int q0, int q1, float d0, float d1) {
        if (q0 > q1) { int t = q0; q0 = q1; q1 = t; float f = d0; d0 = d1; d1 = f; }
        long key = q0 * N + q1; int i = edge.get(key); if (i >= 0) return i;
        float t = d0 / (d0 - d1); if (t < 0) t = 0; else if (t > 1) t = 1;
        int x0 = q0 % nx, y0 = (q0 / nx) % ny, z0 = q0 / (nx * ny), x1 = q1 % nx, y1 = (q1 / nx) % ny, z1 = q1 / (nx * ny);
        i = vs.n / 3; vs.add(org[0] + (x0 + t * (x1 - x0)) * vox); vs.add(org[1] + (y0 + t * (y1 - y0)) * vox); vs.add(org[2] + (z0 + t * (z1 - z0)) * vox);
        int r = Math.round((cr[q0] & 255) * (1 - t) + (cr[q1] & 255) * t), g = Math.round((cg[q0] & 255) * (1 - t) + (cg[q1] & 255) * t), b = Math.round((cb[q0] & 255) * (1 - t) + (cb[q1] & 255) * t);
        cs.add(r << 16 | g << 8 | b); edge.put(key, i); return i;
    }

    static final class FloatList { float[] a = new float[1 << 16]; int n; void add(float f) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = f; } float[] toArray() { return java.util.Arrays.copyOf(a, n); } }
    static final class IntList { int[] a = new int[1 << 16]; int n; void add(int f) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = f; } int[] toArray() { return java.util.Arrays.copyOf(a, n); } }
}
