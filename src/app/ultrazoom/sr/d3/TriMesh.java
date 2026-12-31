package app.ultrazoom.sr.d3;

import java.util.Arrays;

/** Indexed triangle mesh with one colour per vertex. */
public final class TriMesh {
    public float[] v;      // x, y, z per vertex
    public int[] col;      // 0xRRGGBB per vertex
    public int[] tri;      // three vertex indices per triangle
    public float[] nrm;    // unit normal per vertex (see normals())

    public TriMesh(float[] v, int[] col, int[] tri) { this.v = v; this.col = col; this.tri = tri; }
    public int nv() { return v.length / 3; }
    public int nt() { return tri.length / 3; }

    public float[] bounds() {
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < v.length; i += 3) for (int k = 0; k < 3; k++) { if (v[i + k] < b[k]) b[k] = v[i + k]; if (v[i + k] > b[3 + k]) b[3 + k] = v[i + k]; }
        return b;
    }

    public void normals() {
        float[] n = new float[v.length];
        for (int t = 0; t < tri.length; t += 3) {
            int a = tri[t] * 3, b = tri[t + 1] * 3, c = tri[t + 2] * 3;
            float ux = v[b] - v[a], uy = v[b + 1] - v[a + 1], uz = v[b + 2] - v[a + 2], wx = v[c] - v[a], wy = v[c + 1] - v[a + 1], wz = v[c + 2] - v[a + 2];
            float nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
            n[a] += nx; n[a + 1] += ny; n[a + 2] += nz; n[b] += nx; n[b + 1] += ny; n[b + 2] += nz; n[c] += nx; n[c + 1] += ny; n[c + 2] += nz;
        }
        for (int i = 0; i < n.length; i += 3) { float l = (float) Math.sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2]); if (l > 1e-20f) { n[i] /= l; n[i + 1] /= l; n[i + 2] /= l; } else n[i + 2] = 1; }
        nrm = n;
    }

    /** Surface area and enclosed volume (the latter is meaningful only for a closed mesh). */
    public double[] areaVolume() {
        double ar = 0, vol = 0;
        for (int t = 0; t < tri.length; t += 3) {
            int a = tri[t] * 3, b = tri[t + 1] * 3, c = tri[t + 2] * 3;
            double ax = v[a], ay = v[a + 1], az = v[a + 2], bx = v[b], by = v[b + 1], bz = v[b + 2], cx = v[c], cy = v[c + 1], cz = v[c + 2];
            double nx = (by - ay) * (cz - az) - (bz - az) * (cy - ay), ny = (bz - az) * (cx - ax) - (bx - ax) * (cz - az), nz = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
            ar += 0.5 * Math.sqrt(nx * nx + ny * ny + nz * nz); vol += (ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx)) / 6;
        }
        return new double[]{ar, Math.abs(vol)};
    }

    /** Keep the connected pieces that hold at least `minShare` of the triangles of the largest piece. */
    public TriMesh largeComponents(double minShare) {
        int nv = nv(), nt = nt(); int[] parent = new int[nv]; for (int i = 0; i < nv; i++) parent[i] = i;
        for (int t = 0; t < tri.length; t += 3) { union(parent, tri[t], tri[t + 1]); union(parent, tri[t], tri[t + 2]); }
        int[] cnt = new int[nv]; int best = 0; for (int t = 0; t < tri.length; t += 3) { int r = find(parent, tri[t]); if (++cnt[r] > best) best = cnt[r]; }
        int thr = (int) Math.max(1, best * minShare); int[] map = new int[nv]; Arrays.fill(map, -1); int nn = 0, kt = 0;
        for (int t = 0; t < tri.length; t += 3) if (cnt[find(parent, tri[t])] >= thr) { kt++; for (int k = 0; k < 3; k++) if (map[tri[t + k]] < 0) map[tri[t + k]] = nn++; }
        float[] v2 = new float[nn * 3]; int[] c2 = new int[nn], t2 = new int[kt * 3]; int q = 0;
        for (int i = 0; i < nv; i++) if (map[i] >= 0) { System.arraycopy(v, i * 3, v2, map[i] * 3, 3); c2[map[i]] = col[i]; }
        for (int t = 0; t < tri.length; t += 3) if (cnt[find(parent, tri[t])] >= thr) { t2[q++] = map[tri[t]]; t2[q++] = map[tri[t + 1]]; t2[q++] = map[tri[t + 2]]; }
        return new TriMesh(v2, c2, t2);
    }

    private static int find(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }
    private static void union(int[] p, int a, int b) { a = find(p, a); b = find(p, b); if (a != b) p[a] = b; }

    /** Taubin smoothing (no shrinkage): `iters` pairs of a positive and a negative Laplacian step. */
    public void smooth(int iters) {
        int nv = nv(); float[] acc = new float[v.length]; int[] deg = new int[nv];
        for (int it = 0; it < iters * 2; it++) {
            Arrays.fill(acc, 0); Arrays.fill(deg, 0);
            for (int t = 0; t < tri.length; t += 3) for (int k = 0; k < 3; k++) { int a = tri[t + k], b = tri[t + (k + 1) % 3]; acc[a * 3] += v[b * 3]; acc[a * 3 + 1] += v[b * 3 + 1]; acc[a * 3 + 2] += v[b * 3 + 2]; deg[a]++; acc[b * 3] += v[a * 3]; acc[b * 3 + 1] += v[a * 3 + 1]; acc[b * 3 + 2] += v[a * 3 + 2]; deg[b]++; }
            float f = it % 2 == 0 ? 0.5f : -0.53f;
            for (int i = 0; i < nv; i++) if (deg[i] > 0) for (int k = 0; k < 3; k++) v[i * 3 + k] += f * (acc[i * 3 + k] / deg[i] - v[i * 3 + k]);
        }
    }

    /** Vertex clustering on a grid of the given cell size: a lighter mesh for display or export. */
    public TriMesh simplify(float cell) {
        float[] b = bounds(); int nv = nv(); LongMap map = new LongMap(Math.max(1024, nv / 2)); int[] idx = new int[nv];
        double[] sx = new double[nv * 3]; long[] sc = new long[nv * 3]; int[] n = new int[nv]; int nn = 0;
        for (int i = 0; i < nv; i++) {
            long cx = (long) ((v[i * 3] - b[0]) / cell), cy = (long) ((v[i * 3 + 1] - b[1]) / cell), cz = (long) ((v[i * 3 + 2] - b[2]) / cell), key = cx | cy << 21 | cz << 42;
            int j = map.get(key); if (j < 0) { j = nn++; map.put(key, j); }
            idx[i] = j; for (int k = 0; k < 3; k++) sx[j * 3 + k] += v[i * 3 + k]; sc[j * 3] += (col[i] >> 16) & 255; sc[j * 3 + 1] += (col[i] >> 8) & 255; sc[j * 3 + 2] += col[i] & 255; n[j]++;
        }
        float[] v2 = new float[nn * 3]; int[] c2 = new int[nn];
        for (int j = 0; j < nn; j++) { for (int k = 0; k < 3; k++) v2[j * 3 + k] = (float) (sx[j * 3 + k] / n[j]); c2[j] = (int) (sc[j * 3] / n[j]) << 16 | (int) (sc[j * 3 + 1] / n[j]) << 8 | (int) (sc[j * 3 + 2] / n[j]); }
        int[] t2 = new int[tri.length]; int q = 0;
        for (int t = 0; t < tri.length; t += 3) { int a = idx[tri[t]], bb = idx[tri[t + 1]], c = idx[tri[t + 2]]; if (a != bb && bb != c && a != c) { t2[q++] = a; t2[q++] = bb; t2[q++] = c; } }
        return new TriMesh(v2, c2, Arrays.copyOf(t2, q));
    }

    /** Simplify until the mesh has at most about `maxTri` triangles. */
    public TriMesh limit(int maxTri) {
        if (nt() <= maxTri) return this;
        float[] b = bounds(); double ar = areaVolume()[0]; float cell = (float) Math.sqrt(ar / maxTri * 1.2); TriMesh m = this;
        for (int i = 0; i < 6; i++) { m = simplify(cell); if (m.nt() <= maxTri) break; cell *= 1.25f; }
        return m;
    }

    public void scale(float s) { for (int i = 0; i < v.length; i++) v[i] *= s; }

    /** Open-addressing map from long keys to non-negative ints. */
    static final class LongMap {
        long[] keys; int[] vals; int size, mask;
        LongMap(int cap) { int c = 16; while (c < cap * 2) c <<= 1; keys = new long[c]; vals = new int[c]; Arrays.fill(vals, -1); mask = c - 1; }
        private static int h(long k) { k ^= k >>> 33; k *= 0xff51afd7ed558ccdL; k ^= k >>> 33; return (int) k; }
        int get(long k) { int i = h(k) & mask; while (vals[i] >= 0) { if (keys[i] == k) return vals[i]; i = (i + 1) & mask; } return -1; }
        void put(long k, int v) {
            if (size * 2 >= keys.length) { long[] ok = keys; int[] ov = vals; keys = new long[ok.length * 2]; vals = new int[ok.length * 2]; Arrays.fill(vals, -1); mask = keys.length - 1; size = 0; for (int i = 0; i < ok.length; i++) if (ov[i] >= 0) put(ok[i], ov[i]); }
            int i = h(k) & mask; while (vals[i] >= 0) { if (keys[i] == k) { vals[i] = v; return; } i = (i + 1) & mask; }
            keys[i] = k; vals[i] = v; size++;
        }
    }
}
