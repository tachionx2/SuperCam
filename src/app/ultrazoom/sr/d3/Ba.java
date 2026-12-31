package app.ultrazoom.sr.d3;

/**
 * Bundle adjustment: Levenberg-Marquardt with the Schur complement on the points, Huber weights, numeric Jacobians.
 * Cameras: angle-axis rotation (3) + translation (3), world -> camera. Shared intrinsics: focal f and radial k1
 * (principal point fixed). Camera 0 of the list is held fixed (gauge).
 */
public final class Ba {
    private Ba() { }

    /** x_cam = R(w) X + t;  u = f (1 + k1 r^2) x/z + cx. Writes (u, v) and returns the depth z. */
    public static double project(double[] cam, int co, double[] X, int xo, double f, double k1, double cx, double cy, double[] uv) {
        double wx = cam[co], wy = cam[co + 1], wz = cam[co + 2], th2 = wx * wx + wy * wy + wz * wz, px = X[xo], py = X[xo + 1], pz = X[xo + 2], rx, ry, rz;
        if (th2 > 1e-16) {
            double th = Math.sqrt(th2), c = Math.cos(th), s = Math.sin(th), kx = wx / th, ky = wy / th, kz = wz / th, d = (kx * px + ky * py + kz * pz) * (1 - c);
            rx = px * c + (ky * pz - kz * py) * s + kx * d; ry = py * c + (kz * px - kx * pz) * s + ky * d; rz = pz * c + (kx * py - ky * px) * s + kz * d;
        } else { rx = px + wy * pz - wz * py; ry = py + wz * px - wx * pz; rz = pz + wx * py - wy * px; }
        rx += cam[co + 3]; ry += cam[co + 4]; rz += cam[co + 5];
        double z = Math.abs(rz) < 1e-9 ? 1e-9 : rz, x = rx / z, y = ry / z, r2 = x * x + y * y, dd = 1 + k1 * r2;
        uv[0] = f * dd * x + cx; uv[1] = f * dd * y + cy;
        return rz;
    }

    public static final class Problem {
        public int nc, np, no;                 // cameras, points, observations
        public double[] cams, pts, intr;       // 6 per camera, 3 per point, {f, k1, cx, cy}
        public int[] oc, op; public double[] ou, ov;   // observation -> camera, point, measured pixel
        public boolean optF, optK;             // refine focal / radial distortion
        public boolean[] fixedCam;             // optional: cameras held fixed (besides the first one)
        public double huber = 2.0;             // pixels
        public double rms;                     // robust RMS reprojection error after solve(), pixels
    }

    private static double cost(Problem p, double[] cams, double[] pts, double[] intr, double[] res) {
        double[] uv = new double[2]; double c = 0;
        for (int o = 0; o < p.no; o++) {
            project(cams, p.oc[o] * 6, pts, p.op[o] * 3, intr[0], intr[1], intr[2], intr[3], uv);
            double ex = uv[0] - p.ou[o], ey = uv[1] - p.ov[o], e = Math.sqrt(ex * ex + ey * ey), w = e <= p.huber ? 1 : Math.sqrt(p.huber / e);
            if (res != null) { res[2 * o] = ex * w; res[2 * o + 1] = ey * w; }
            c += e <= p.huber ? e * e : 2 * p.huber * e - p.huber * p.huber;
        }
        return c;
    }

    /** Run up to `iters` iterations; returns the number of accepted steps. */
    public static int solve(Problem p, int iters) {
        final int ni = (p.optF ? 1 : 0) + (p.optK ? 1 : 0), nc = p.nc, np = p.np, no = p.no;
        int[] cmap = new int[nc]; int na = 0;
        for (int c = 0; c < nc; c++) { boolean fx = c == 0 || (p.fixedCam != null && p.fixedCam[c]); cmap[c] = fx ? -1 : na; if (!fx) na += 6; }
        final int io = na; na += ni;
        if (no == 0 || (na == 0 && np == 0)) return 0;
        // observations grouped by point
        int[] cnt = new int[np + 1]; for (int o = 0; o < no; o++) cnt[p.op[o] + 1]++; for (int i = 0; i < np; i++) cnt[i + 1] += cnt[i];
        int[] byP = new int[no], fill = cnt.clone(); for (int o = 0; o < no; o++) byP[fill[p.op[o]]++] = o;
        double[] res = new double[2 * no], uv0 = new double[2], uv1 = new double[2];
        double cur = cost(p, p.cams, p.pts, p.intr, res), lambda = 1e-3; int accepted = 0;
        final int W = 6 + ni; double[] Ja = new double[2 * W * no], Jp = new double[6 * no];
        double[] A = new double[na * na], ga = new double[na], V = new double[9 * np], gp = new double[3 * np], Vi = new double[9 * np], S = new double[na * na], rhs = new double[na];
        double[] nCams = new double[p.cams.length], nPts = new double[p.pts.length], nIntr = p.intr.clone(), dp = new double[3 * np], Y = new double[W * 3], tmp = new double[6];
        for (int it = 0; it < iters; it++) {
            // Jacobians (forward differences) weighted like the residuals
            for (int o = 0; o < no; o++) {
                int c = p.oc[o] * 6, q = p.op[o] * 3; project(p.cams, c, p.pts, q, p.intr[0], p.intr[1], p.intr[2], p.intr[3], uv0);
                double ex = uv0[0] - p.ou[o], ey = uv0[1] - p.ov[o], e = Math.sqrt(ex * ex + ey * ey), w = e <= p.huber ? 1 : Math.sqrt(p.huber / e);
                if (cmap[p.oc[o]] >= 0) for (int k = 0; k < 6; k++) { double old = p.cams[c + k], h = k < 3 ? 1e-6 : 1e-6 * (1 + Math.abs(old)); p.cams[c + k] = old + h; project(p.cams, c, p.pts, q, p.intr[0], p.intr[1], p.intr[2], p.intr[3], uv1); p.cams[c + k] = old; Ja[(2 * o) * W + k] = w * (uv1[0] - uv0[0]) / h; Ja[(2 * o + 1) * W + k] = w * (uv1[1] - uv0[1]) / h; }
                else for (int k = 0; k < 6; k++) { Ja[(2 * o) * W + k] = 0; Ja[(2 * o + 1) * W + k] = 0; }
                int k = 6;
                if (p.optF) { double h = 1e-4 * p.intr[0]; project(p.cams, c, p.pts, q, p.intr[0] + h, p.intr[1], p.intr[2], p.intr[3], uv1); Ja[(2 * o) * W + k] = w * (uv1[0] - uv0[0]) / h; Ja[(2 * o + 1) * W + k] = w * (uv1[1] - uv0[1]) / h; k++; }
                if (p.optK) { double h = 1e-5; project(p.cams, c, p.pts, q, p.intr[0], p.intr[1] + h, p.intr[2], p.intr[3], uv1); Ja[(2 * o) * W + k] = w * (uv1[0] - uv0[0]) / h; Ja[(2 * o + 1) * W + k] = w * (uv1[1] - uv0[1]) / h; }
                for (int j = 0; j < 3; j++) { double old = p.pts[q + j], h = 1e-6 * (1 + Math.abs(old)); p.pts[q + j] = old + h; project(p.cams, c, p.pts, q, p.intr[0], p.intr[1], p.intr[2], p.intr[3], uv1); p.pts[q + j] = old; Jp[(2 * o) * 3 + j] = w * (uv1[0] - uv0[0]) / h; Jp[(2 * o + 1) * 3 + j] = w * (uv1[1] - uv0[1]) / h; }
            }
            java.util.Arrays.fill(A, 0); java.util.Arrays.fill(ga, 0); java.util.Arrays.fill(V, 0); java.util.Arrays.fill(gp, 0);
            int[] rows = new int[W];
            for (int o = 0; o < no; o++) {
                int cm = cmap[p.oc[o]], q = p.op[o]; for (int k = 0; k < 6; k++) rows[k] = cm < 0 ? -1 : cm + k; for (int k = 0; k < ni; k++) rows[6 + k] = io + k;
                for (int r = 0; r < 2; r++) { int jo = (2 * o + r) * W, po = (2 * o + r) * 3; double rr = res[2 * o + r];
                    for (int a = 0; a < W; a++) { int ra = rows[a]; if (ra < 0) continue; double ja = Ja[jo + a]; ga[ra] -= ja * rr; for (int b = 0; b < W; b++) { int rb = rows[b]; if (rb >= 0) A[ra * na + rb] += ja * Ja[jo + b]; } }
                    for (int a = 0; a < 3; a++) { double ja = Jp[po + a]; gp[q * 3 + a] -= ja * rr; for (int b = 0; b < 3; b++) V[q * 9 + a * 3 + b] += ja * Jp[po + b]; } }
            }
            boolean stepped = false;
            for (int tries = 0; tries < 8 && !stepped; tries++) {
                // damped inverse of the point blocks
                for (int q = 0; q < np; q++) { int b = q * 9; double a00 = V[b] * (1 + lambda) + 1e-12, a01 = V[b + 1], a02 = V[b + 2], a11 = V[b + 4] * (1 + lambda) + 1e-12, a12 = V[b + 5], a22 = V[b + 8] * (1 + lambda) + 1e-12;
                    double c00 = a11 * a22 - a12 * a12, c01 = a02 * a12 - a01 * a22, c02 = a01 * a12 - a02 * a11, det = a00 * c00 + a01 * c01 + a02 * c02; if (Math.abs(det) < 1e-30) det = 1e-30;
                    Vi[b] = c00 / det; Vi[b + 1] = Vi[b + 3] = c01 / det; Vi[b + 2] = Vi[b + 6] = c02 / det; Vi[b + 4] = (a00 * a22 - a02 * a02) / det; Vi[b + 5] = Vi[b + 7] = (a01 * a02 - a00 * a12) / det; Vi[b + 8] = (a00 * a11 - a01 * a01) / det; }
                System.arraycopy(A, 0, S, 0, na * na); System.arraycopy(ga, 0, rhs, 0, na);
                for (int i = 0; i < na; i++) S[i * na + i] = S[i * na + i] * (1 + lambda) + 1e-9;
                if (na > 0) for (int q = 0; q < np; q++) {
                    int b = q * 9;
                    for (int i1 = cnt[q]; i1 < cnt[q + 1]; i1++) {
                        int o1 = byP[i1], cm1 = cmap[p.oc[o1]];
                        // Wo1 = Ja^T Jp (W x 3), Y = Wo1 Vi
                        for (int a = 0; a < W; a++) { double w0 = 0, w1 = 0, w2 = 0; for (int r = 0; r < 2; r++) { double ja = Ja[(2 * o1 + r) * W + a]; int po = (2 * o1 + r) * 3; w0 += ja * Jp[po]; w1 += ja * Jp[po + 1]; w2 += ja * Jp[po + 2]; }
                            Y[a * 3] = w0 * Vi[b] + w1 * Vi[b + 3] + w2 * Vi[b + 6]; Y[a * 3 + 1] = w0 * Vi[b + 1] + w1 * Vi[b + 4] + w2 * Vi[b + 7]; Y[a * 3 + 2] = w0 * Vi[b + 2] + w1 * Vi[b + 5] + w2 * Vi[b + 8]; }
                        for (int a = 0; a < W; a++) { int ra = a < 6 ? (cm1 < 0 ? -1 : cm1 + a) : io + a - 6; if (ra < 0) continue; rhs[ra] -= Y[a * 3] * gp[q * 3] + Y[a * 3 + 1] * gp[q * 3 + 1] + Y[a * 3 + 2] * gp[q * 3 + 2]; }
                        for (int i2 = cnt[q]; i2 < cnt[q + 1]; i2++) {
                            int o2 = byP[i2], cm2 = cmap[p.oc[o2]];
                            for (int bb = 0; bb < W; bb++) { int rb = bb < 6 ? (cm2 < 0 ? -1 : cm2 + bb) : io + bb - 6; if (rb < 0) continue;
                                double w0 = 0, w1 = 0, w2 = 0; for (int r = 0; r < 2; r++) { double ja = Ja[(2 * o2 + r) * W + bb]; int po = (2 * o2 + r) * 3; w0 += ja * Jp[po]; w1 += ja * Jp[po + 1]; w2 += ja * Jp[po + 2]; }
                                for (int a = 0; a < W; a++) { int ra = a < 6 ? (cm1 < 0 ? -1 : cm1 + a) : io + a - 6; if (ra >= 0) S[ra * na + rb] -= Y[a * 3] * w0 + Y[a * 3 + 1] * w1 + Y[a * 3 + 2] * w2; } }
                        }
                    }
                }
                double[] da = na > 0 ? solveSym(S, rhs, na) : new double[0];
                if (da == null) { lambda *= 10; continue; }
                for (int q = 0; q < np; q++) {   // back-substitution: dp = Vi (gp - W^T da)
                    double g0 = gp[q * 3], g1 = gp[q * 3 + 1], g2 = gp[q * 3 + 2]; int b = q * 9;
                    for (int i1 = cnt[q]; i1 < cnt[q + 1]; i1++) { int o1 = byP[i1], cm1 = cmap[p.oc[o1]];
                        for (int a = 0; a < W; a++) { int ra = a < 6 ? (cm1 < 0 ? -1 : cm1 + a) : io + a - 6; if (ra < 0) continue; double d = da[ra]; if (d == 0) continue;
                            for (int r = 0; r < 2; r++) { double ja = Ja[(2 * o1 + r) * W + a] * d; int po = (2 * o1 + r) * 3; g0 -= ja * Jp[po]; g1 -= ja * Jp[po + 1]; g2 -= ja * Jp[po + 2]; } } }
                    dp[q * 3] = Vi[b] * g0 + Vi[b + 1] * g1 + Vi[b + 2] * g2; dp[q * 3 + 1] = Vi[b + 3] * g0 + Vi[b + 4] * g1 + Vi[b + 5] * g2; dp[q * 3 + 2] = Vi[b + 6] * g0 + Vi[b + 7] * g1 + Vi[b + 8] * g2;
                }
                System.arraycopy(p.cams, 0, nCams, 0, nCams.length);
                for (int c = 0; c < nc; c++) if (cmap[c] >= 0) for (int k = 0; k < 6; k++) nCams[c * 6 + k] += da[cmap[c] + k];
                for (int i = 0; i < nPts.length; i++) nPts[i] = p.pts[i] + dp[i];
                System.arraycopy(p.intr, 0, nIntr, 0, 4); int k = io; if (p.optF) nIntr[0] += da[k++]; if (p.optK) nIntr[1] += da[k];
                double nc2 = nIntr[0] > 1 ? cost(p, nCams, nPts, nIntr, null) : Double.POSITIVE_INFINITY;
                if (nc2 < cur) {
                    System.arraycopy(nCams, 0, p.cams, 0, nCams.length); System.arraycopy(nPts, 0, p.pts, 0, nPts.length); System.arraycopy(nIntr, 0, p.intr, 0, 4);
                    double gain = (cur - nc2) / Math.max(1e-30, cur); cur = cost(p, p.cams, p.pts, p.intr, res); lambda = Math.max(1e-9, lambda * 0.3); stepped = true; accepted++;
                    if (gain < 1e-6) { it = iters; }
                } else lambda *= 10;
            }
            if (!stepped) break;
        }
        p.rms = Math.sqrt(cur / Math.max(1, no));
        return accepted;
    }

    /** Solve a symmetric positive system by Cholesky (falls back to null when not positive definite). */
    static double[] solveSym(double[] M, double[] b, int n) {
        double[] L = new double[n * n];
        for (int i = 0; i < n; i++) for (int j = 0; j <= i; j++) {
            double s = M[i * n + j]; for (int k = 0; k < j; k++) s -= L[i * n + k] * L[j * n + k];
            if (i == j) { if (s <= 1e-300) return null; L[i * n + i] = Math.sqrt(s); } else L[i * n + j] = s / L[j * n + j];
        }
        double[] y = new double[n], x = new double[n];
        for (int i = 0; i < n; i++) { double s = b[i]; for (int k = 0; k < i; k++) s -= L[i * n + k] * y[k]; y[i] = s / L[i * n + i]; }
        for (int i = n - 1; i >= 0; i--) { double s = y[i]; for (int k = i + 1; k < n; k++) s -= L[k * n + i] * x[k]; x[i] = s / L[i * n + i]; }
        return x;
    }

    /** Rotation matrix (row-major 3x3) of an angle-axis vector, and back. */
    public static double[] rot(double wx, double wy, double wz) {
        double th = Math.sqrt(wx * wx + wy * wy + wz * wz); if (th < 1e-12) return new double[]{1, -wz, wy, wz, 1, -wx, -wy, wx, 1};
        double c = Math.cos(th), s = Math.sin(th), t = 1 - c, x = wx / th, y = wy / th, z = wz / th;
        return new double[]{c + x * x * t, x * y * t - z * s, x * z * t + y * s, y * x * t + z * s, c + y * y * t, y * z * t - x * s, z * x * t - y * s, z * y * t + x * s, c + z * z * t};
    }

    public static double[] angleAxis(double[] R) {
        double tr = R[0] + R[4] + R[8], c = Math.max(-1, Math.min(1, (tr - 1) / 2)), th = Math.acos(c);
        if (th < 1e-9) return new double[]{(R[7] - R[5]) / 2, (R[2] - R[6]) / 2, (R[3] - R[1]) / 2};
        if (Math.PI - th < 1e-4) {   // near 180 degrees: take the axis from the largest diagonal term
            double xx = (R[0] + 1) / 2, yy = (R[4] + 1) / 2, zz = (R[8] + 1) / 2, x, y, z;
            if (xx >= yy && xx >= zz) { x = Math.sqrt(Math.max(0, xx)); y = (R[1] + R[3]) / (4 * x); z = (R[2] + R[6]) / (4 * x); }
            else if (yy >= zz) { y = Math.sqrt(Math.max(0, yy)); x = (R[1] + R[3]) / (4 * y); z = (R[5] + R[7]) / (4 * y); }
            else { z = Math.sqrt(Math.max(0, zz)); x = (R[2] + R[6]) / (4 * z); y = (R[5] + R[7]) / (4 * z); }
            double n = Math.sqrt(x * x + y * y + z * z); return new double[]{x / n * th, y / n * th, z / n * th};
        }
        double k = th / (2 * Math.sin(th)); return new double[]{(R[7] - R[5]) * k, (R[2] - R[6]) * k, (R[3] - R[1]) * k};
    }
}
