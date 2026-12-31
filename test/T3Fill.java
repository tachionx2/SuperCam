
import app.ultrazoom.sr.d3.*;
/** Hole filling on a sphere with pieces cut out, and the picture-shift estimate used by the guided shooting. */
public class T3Fill {
    public static void main(String[] a) {
        int n = 48; float[] v = new float[(n - 1) * (2 * n) * 3 + 6]; int nv = v.length / 3; int[] col = new int[nv]; java.util.ArrayList<Integer> t = new java.util.ArrayList<Integer>();
        for (int i = 1; i < n; i++) for (int j = 0; j < 2 * n; j++) { double th = Math.PI * i / n, ph = Math.PI * j / n; int q = (i - 1) * 2 * n + j; v[q * 3] = (float) (Math.sin(th) * Math.cos(ph)); v[q * 3 + 1] = (float) Math.cos(th); v[q * 3 + 2] = (float) (Math.sin(th) * Math.sin(ph)); col[q] = 0x808080; }
        int top = nv - 2, bot = nv - 1; v[top * 3 + 1] = 1; v[bot * 3 + 1] = -1;
        for (int i = 0; i < n - 2; i++) for (int j = 0; j < 2 * n; j++) { int q = i * 2 * n + j, r = i * 2 * n + (j + 1) % (2 * n), q2 = q + 2 * n, r2 = r + 2 * n; boolean hole = (i >= 10 && i < 13 && j >= 5 && j < 9) || (i == 30 && j == 40); if (hole) continue; t.add(q); t.add(r); t.add(q2); t.add(r); t.add(r2); t.add(q2); }
        for (int j = 0; j < 2 * n; j++) { int q = j, r = (j + 1) % (2 * n); t.add(top); t.add(r); t.add(q); int b0 = (n - 2) * 2 * n; t.add(bot); t.add(b0 + q); t.add(b0 + r); }
        int[] tri = new int[t.size()]; for (int i = 0; i < tri.length; i++) tri[i] = t.get(i); TriMesh m = new TriMesh(v, col, tri);
        double v0 = m.areaVolume()[1]; int open0 = m.openEdges(), closed = m.fillHoles(60), open1 = m.openEdges(); double v1 = Math.abs(m.areaVolume()[1]);
        System.out.printf("sphere with 2 holes: open edges %d -> %d, holes closed %d, volume %.4f (4.1888) -> %s%n", open0, open1, closed, v1, open1 == 0 && closed == 2 && Math.abs(v1 - 4.1888) < 0.03 ? "OK" : "FAIL");
        TriMesh big = new TriMesh(m.v.clone(), m.col.clone(), tri.clone()); System.out.println("rim longer than the limit left open: " + (big.fillHoles(6) == 1 && big.openEdges() > 0 ? "OK" : "FAIL"));
        // shift estimate
        int w = 36, h = 48; java.util.Random rnd = new java.util.Random(3); int W = 120, H = 140; double[] big2 = new double[W * H]; for (int i = 0; i < big2.length; i++) big2[i] = rnd.nextDouble();
        for (int it = 0; it < 4; it++) { double[] s2 = new double[W * H]; for (int y = 1; y < H - 1; y++) for (int x = 1; x < W - 1; x++) s2[y * W + x] = (big2[y * W + x] * 2 + big2[y * W + x - 1] + big2[y * W + x + 1] + big2[y * W + x - W] + big2[y * W + x + W]) / 6; big2 = s2; }
        boolean ok = true; int[][] cases = {{0, 0}, {5, 0}, {-9, 3}, {0, 14}, {12, -10}};
        for (int[] c : cases) { int[] A = new int[w * h], B = new int[w * h]; for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { A[y * w + x] = (int) (big2[(y + 40) * W + x + 40] * 2000) + rnd.nextInt(8); B[y * w + x] = (int) (big2[(y + 40 - c[1]) * W + x + 40 - c[0]] * 2000) + rnd.nextInt(8); }
            float s = Guide.shiftOf(B, A, w, h), want = Math.max(Math.abs(c[0]) / (float) w, Math.abs(c[1]) / (float) h); if (Math.abs(s - want) > 0.03) ok = false; System.out.printf("  shift (%d, %d): %.3f (expected %.3f)%n", c[0], c[1], s, want); }
        int[] flat = new int[w * h]; java.util.Arrays.fill(flat, 100); System.out.println("shift estimate: " + (ok ? "OK" : "FAIL") + ", plain picture gives " + Guide.shiftOf(flat, flat, w, h));
    }
}
