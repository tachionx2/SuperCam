import app.ultrazoom.sr.d3.*;
/** Picking: a point unprojected from the picture must lie on the surface and project back to the same pixel. */
public class T3Pick {
    public static void main(String[] a) {
        int n = 60; float[] v = new float[(n + 1) * (2 * n) * 3]; int[] col = new int[v.length / 3]; java.util.ArrayList<Integer> t = new java.util.ArrayList<Integer>();
        for (int i = 0; i <= n; i++) for (int j = 0; j < 2 * n; j++) { double th = Math.PI * i / n, ph = Math.PI * j / n; int q = i * 2 * n + j; v[q * 3] = (float) (2 + Math.sin(th) * Math.cos(ph)); v[q * 3 + 1] = (float) (-1 + Math.cos(th)); v[q * 3 + 2] = (float) (5 + Math.sin(th) * Math.sin(ph)); col[q] = 0xFF8040; }
        for (int i = 0; i < n; i++) for (int j = 0; j < 2 * n; j++) { int q = i * 2 * n + j, r = i * 2 * n + (j + 1) % (2 * n), q2 = q + 2 * n, r2 = r + 2 * n; t.add(q); t.add(q2); t.add(r); t.add(r); t.add(q2); t.add(r2); }
        int[] tri = new int[t.size()]; for (int i = 0; i < tri.length; i++) tri[i] = t.get(i); TriMesh m = new TriMesh(v, col, tri); m.normals();
        int W = 400, H = 300; int[] out = new int[W * H]; float[] zb = new float[W * H]; double worstR = 0, worstP = 0; int hits = 0;
        float[][] views = {{0, 0, 1, 0, 0}, {0.7f, -0.4f, 1.6f, 30, -20}, {-2.1f, 0.9f, 0.8f, -15, 12}};
        for (float[] w : views) { MeshRender.render(m, out, zb, W, H, w[0], w[1], w[2], w[3], w[4], 0, 0);
            for (int y = 5; y < H; y += 7) for (int x = 5; x < W; x += 7) { float[] X = MeshRender.unproject(m, zb, W, H, w[0], w[1], w[2], w[3], w[4], x, y); if (X == null) continue; hits++;
                double r = Math.sqrt((X[0] - 2) * (X[0] - 2) + (X[1] + 1) * (X[1] + 1) + (X[2] - 5) * (X[2] - 5)); worstR = Math.max(worstR, Math.abs(r - 1));
                float[] p = MeshRender.project(m, W, H, w[0], w[1], w[2], w[3], w[4], X); worstP = Math.max(worstP, Math.hypot(p[0] - x, p[1] - y)); } }
        System.out.printf("picks %d, worst radius error %.4f, worst reprojection %.4f px -> %s%n", hits, worstR, worstP, hits > 500 && worstR < 0.01 && worstP < 0.01 ? "OK" : "FAIL");
    }
}
