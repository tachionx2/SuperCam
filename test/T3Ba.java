import app.ultrazoom.sr.d3.*;
import java.util.*;
public class T3Ba {
    public static void main(String[] a) {
        Random r = new Random(2); int nc = 12, np = 600; double f = 1100, k1 = -0.06, cx = 800, cy = 600;
        double[] cams = new double[nc * 6], pts = new double[np * 3];
        for (int i = 0; i < np; i++) { pts[i * 3] = r.nextGaussian(); pts[i * 3 + 1] = r.nextGaussian() * 0.7; pts[i * 3 + 2] = r.nextGaussian(); }
        for (int c = 0; c < nc; c++) { double ang = c * 0.35; double[] R = Ba.rot(0.1 * Math.sin(c), ang, 0.03 * c); double[] C = {6 * Math.sin(ang), 0.5 * Math.cos(c), -6 * Math.cos(ang)};
            double[] w = Ba.angleAxis(R); cams[c * 6] = w[0]; cams[c * 6 + 1] = w[1]; cams[c * 6 + 2] = w[2]; for (int i = 0; i < 3; i++) cams[c * 6 + 3 + i] = -(R[i * 3] * C[0] + R[i * 3 + 1] * C[1] + R[i * 3 + 2] * C[2]); }
        // angle-axis round trip incl. near pi
        double[] w0 = {3.0, 0.5, -0.8}; double[] w1 = Ba.angleAxis(Ba.rot(w0[0], w0[1], w0[2])); double[] R0 = Ba.rot(w0[0], w0[1], w0[2]), R1 = Ba.rot(w1[0], w1[1], w1[2]); double dm = 0; for (int i = 0; i < 9; i++) dm = Math.max(dm, Math.abs(R0[i] - R1[i]));
        System.out.printf("angle-axis round trip max diff %.1e%n", dm);
        Ba.Problem p = new Ba.Problem(); ArrayList<double[]> obs = new ArrayList<double[]>(); double[] uv = new double[2];
        for (int c = 0; c < nc; c++) for (int i = 0; i < np; i++) { double z = Ba.project(cams, c * 6, pts, i * 3, f, k1, cx, cy, uv); if (z > 0.5 && uv[0] > 0 && uv[0] < 1600 && uv[1] > 0 && uv[1] < 1200 && r.nextDouble() < 0.7) { boolean out = r.nextDouble() < 0.02; obs.add(new double[]{c, i, uv[0] + 0.5 * r.nextGaussian() + (out ? 40 * r.nextGaussian() : 0), uv[1] + 0.5 * r.nextGaussian() + (out ? 40 * r.nextGaussian() : 0)}); } }
        p.nc = nc; p.np = np; p.no = obs.size(); p.oc = new int[p.no]; p.op = new int[p.no]; p.ou = new double[p.no]; p.ov = new double[p.no];
        for (int o = 0; o < p.no; o++) { double[] q = obs.get(o); p.oc[o] = (int) q[0]; p.op[o] = (int) q[1]; p.ou[o] = q[2]; p.ov[o] = q[3]; }
        p.cams = cams.clone(); p.pts = pts.clone(); p.intr = new double[]{f * 0.8, 0, cx, cy}; p.optF = true; p.optK = true;
        for (int c = 1; c < nc; c++) { for (int k = 0; k < 3; k++) p.cams[c * 6 + k] += 0.02 * r.nextGaussian(); for (int k = 3; k < 6; k++) p.cams[c * 6 + k] += 0.15 * r.nextGaussian(); }
        for (int i = 0; i < np * 3; i++) p.pts[i] += 0.08 * r.nextGaussian();
        long t = System.currentTimeMillis(); int it = Ba.solve(p, 40); t = System.currentTimeMillis() - t;
        System.out.printf("BA: %d cams, %d pts, %d obs (2%% gross outliers, 0.5 px noise): %d steps, %d ms, rms %.3f px, f %.1f (true %.0f, start %.0f), k1 %.4f (true %.3f)%n", nc, np, p.no, it, t, p.rms, p.intr[0], f, f * 0.8, p.intr[1], k1);
    }
}
