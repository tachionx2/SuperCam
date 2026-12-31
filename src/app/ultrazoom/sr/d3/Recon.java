package app.ultrazoom.sr.d3;

import org.opencv.calib3d.Calib3d;
import org.opencv.calib3d.StereoSGBM;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.DMatch;
import org.opencv.core.KeyPoint;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDMatch;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfKeyPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.MatOfPoint3f;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.features2d.DescriptorMatcher;
import org.opencv.features2d.SIFT;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Photogrammetry: pictures of a subject from many viewpoints -> camera poses (incremental structure from motion with
 * bundle adjustment) -> depth maps (semi-global matching on rectified pairs, cross-checked between views) -> fused
 * surface (volumetric, marching tetrahedra) with vertex colours. Uses OpenCV for features, robust geometry and stereo.
 */
public final class Recon {
    private Recon() { }

    private static boolean loaded;
    /** Load the OpenCV native library (Android name first, then the desktop build used by the tests). */
    public static synchronized void loadNative() {
        if (loaded) return;
        try { System.loadLibrary("c++_shared"); } catch (Throwable e) { /* desktop, or already resolved by the linker */ }
        try { System.loadLibrary("opencv_java4"); } catch (UnsatisfiedLinkError e) { System.loadLibrary("opencv_java4100"); }
        loaded = true;
    }

    public interface Source {
        int count();
        /** Image i as 8-bit BGR, scaled so that its longer side is at most maxSide (never enlarged). Null if unreadable. */
        Mat load(int i, int maxSide);
    }

    public interface Progress {
        void step(String stage, float fraction, String detail);
        boolean cancelled();
    }

    public static final class Params {
        public int quality = 1;        // 0 fast, 1 normal, 2 high
        public boolean object = true;  // true: reconstruct what the cameras frame; false: the whole scene
        public double focalRel = 0;    // focal length / longer image side if known (e.g. from EXIF), 0 = estimate
        /** Optional, per picture: orientation of the camera when it was taken (camera axes -> world with z up, 9 numbers, row-major) from the phone's rotation sensor; null entries allowed. */
        public double[][] gyro;
        /** The camera stood still and the subject was turned (by hand or on a turntable): everything that does not move between the pictures is background and is ignored. */
        public boolean fixedCamera;
    }

    public static final class Result {
        public TriMesh mesh; public int images, registered, points, depthViews; public double rms, focalRel, k1;
        public float[] sparse; public int[] sparseCol; public double[] centres;   // sparse cloud and camera centres (same frame as the mesh)
        public final StringBuilder log = new StringBuilder(); public String error;
        /** Per picture: rotation (9, row-major) and translation of the camera, x_cam = R X + t; null when the picture was not placed. */
        public double[][] camR, camT; public double f, cx, cy; public int W, H; public boolean upright;
        /** Rotate the whole result (mesh, sparse cloud, cameras) by the rotation M (9, row-major): X' = M X. */
        public void rotate(double[] M) {
            if (mesh != null) { rot(mesh.v, M); mesh.normals(); } if (sparse != null) rot(sparse, M);
            if (centres != null) for (int i = 0; i < centres.length; i += 3) { double[] c = mv(M, new double[]{centres[i], centres[i + 1], centres[i + 2]}); centres[i] = c[0]; centres[i + 1] = c[1]; centres[i + 2] = c[2]; }
            if (camR != null) for (int i = 0; i < camR.length; i++) if (camR[i] != null) camR[i] = mulT(camR[i], M);
        }
        private static void rot(float[] v, double[] M) { for (int i = 0; i < v.length; i += 3) { double x = v[i], y = v[i + 1], z = v[i + 2]; v[i] = (float) (M[0] * x + M[1] * y + M[2] * z); v[i + 1] = (float) (M[3] * x + M[4] * y + M[5] * z); v[i + 2] = (float) (M[6] * x + M[7] * y + M[8] * z); } }
    }

    private static final class Cancel extends RuntimeException { }

    // ------------------------------------------------------------------ small 3x3 helpers (row-major)
    private static double[] mul(double[] A, double[] B) { double[] C = new double[9]; for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) C[i * 3 + j] = A[i * 3] * B[j] + A[i * 3 + 1] * B[3 + j] + A[i * 3 + 2] * B[6 + j]; return C; }
    private static double[] mulT(double[] A, double[] B) { double[] C = new double[9]; for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) C[i * 3 + j] = A[i * 3] * B[j * 3] + A[i * 3 + 1] * B[j * 3 + 1] + A[i * 3 + 2] * B[j * 3 + 2]; return C; }   // A * B^T
    private static double[] mv(double[] A, double[] v) { return new double[]{A[0] * v[0] + A[1] * v[1] + A[2] * v[2], A[3] * v[0] + A[4] * v[1] + A[5] * v[2], A[6] * v[0] + A[7] * v[1] + A[8] * v[2]}; }
    private static double[] mtv(double[] A, double[] v) { return new double[]{A[0] * v[0] + A[3] * v[1] + A[6] * v[2], A[1] * v[0] + A[4] * v[1] + A[7] * v[2], A[2] * v[0] + A[5] * v[1] + A[8] * v[2]}; }
    private static Mat mat3(double[] a) { Mat m = new Mat(3, 3, CvType.CV_64F); m.put(0, 0, a); return m; }
    private static double[] arr(Mat m) { double[] a = new double[(int) m.total()]; Mat d = new Mat(); m.convertTo(d, CvType.CV_64F); d.get(0, 0, a); d.release(); return a; }
    private static Mat kMat(double f, double cx, double cy) { return mat3(new double[]{f, 0, cx, 0, f, cy, 0, 0, 1}); }

    // ------------------------------------------------------------------ reconstruction state
    private static final class Img { int n, tries, failC; float[] x, y; int[] col; Mat desc; int[] track; boolean reg, failed; boolean[] still; double[] cam = new double[6]; }
    private static final class Pair { int a, b; int[] ia, ib; int inl; double hRatio; }
    private static final class Track { int n; int[] img, kp; boolean has; double[] X = new double[3]; boolean[] used; }

    public static Result run(Source src, Params par, Progress pg) {
        Result res = new Result();
        try { loadNative(); return doRun(src, par, pg, res); }
        catch (Cancel c) { res.error = "cancelled"; return res; }
        catch (OutOfMemoryError e) { res.error = "memory"; return res; }
        catch (UnsatisfiedLinkError e) { res.error = "native"; res.log.append(String.valueOf(e)); return res; }
        catch (Throwable t) { res.error = String.valueOf(t); StackTraceElement[] st = t.getStackTrace(); for (int i = 0; i < Math.min(4, st.length); i++) res.log.append("\n  at ").append(st[i]); return res; }
    }

    private static void tick(Progress pg, String stage, float f, String detail) { if (pg != null) { if (pg.cancelled()) throw new Cancel(); pg.step(stage, f, detail); } }

    private static Result doRun(Source src, Params par, Progress pg, Result res) {
        final int N = src.count(); res.images = N; FIXED = par.fixedCamera; if (FIXED) { par.gyro = null; par.object = true; }
        if (N < 3) { res.error = "few"; return res; }
        final int SF = par.quality == 0 ? 1280 : par.quality == 1 ? 1600 : 2000, NFEAT = par.quality == 0 ? 2500 : par.quality == 1 ? 3500 : 5000;
        // ---------- 1. features
        Img[] im = new Img[N]; int W = 0, H = 0; SIFT sift = SIFT.create(NFEAT);
        for (int i = 0; i < N; i++) {
            tick(pg, "features", i / (float) N, (i + 1) + "/" + N);
            Mat bgr = turn(src.load(i, SF), W, H); Img q = im[i] = new Img();
            if (bgr == null || bgr.empty()) { q.n = 0; q.failed = true; continue; }
            if (W == 0) { W = bgr.cols(); H = bgr.rows(); }
            if (bgr.cols() != W || bgr.rows() != H) { q.n = 0; q.failed = true; bgr.release(); res.log.append("image ").append(i + 1).append(": different size, skipped\n"); continue; }
            Mat gray = new Mat(); Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY); MatOfKeyPoint kp = new MatOfKeyPoint(); q.desc = new Mat();
            Mat dm = new Mat();
            if (FIXED) {   // details are looked for only where something changes from one picture to the next: on the subject
                Mat pv = i > 0 ? turn(src.load(i - 1, SF), W, H) : null, nx = i + 1 < N ? turn(src.load(i + 1, SF), W, H) : null, st = stillMask(bgr, pv, nx); release(pv, nx);
                if (st != null) { Core.bitwise_not(st, dm); st.release(); Mat k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(9, 9)); Imgproc.morphologyEx(dm, dm, Imgproc.MORPH_OPEN, k); Imgproc.dilate(dm, dm, k); k.release(); if (Core.countNonZero(dm) < 0.01 * dm.total()) { dm.release(); dm = new Mat(); } }
            }
            sift.detectAndCompute(gray, dm, kp, q.desc); dm.release(); KeyPoint[] ks = kp.toArray(); q.n = ks.length; q.x = new float[q.n]; q.y = new float[q.n]; q.col = new int[q.n]; q.track = new int[q.n]; Arrays.fill(q.track, -1); q.still = new boolean[q.n];
            byte[] px = new byte[3];
            for (int k = 0; k < q.n; k++) { q.x[k] = (float) ks[k].pt.x; q.y[k] = (float) ks[k].pt.y; bgr.get(Math.max(0, Math.min(H - 1, (int) ks[k].pt.y)), Math.max(0, Math.min(W - 1, (int) ks[k].pt.x)), px); q.col[k] = (px[2] & 255) << 16 | (px[1] & 255) << 8 | (px[0] & 255); }
            gray.release(); bgr.release(); kp.release();
        }
        if (W == 0) { res.error = "unreadable"; return res; }
        final double cx = W / 2.0, cy = H / 2.0, LONG = Math.max(W, H); W0 = W; H0 = H;
        // ---------- 2. matching and geometric verification
        ArrayList<int[]> cand = new ArrayList<int[]>(); int win = N <= 36 ? N : 10;
        int skipped = 0;
        for (int a = 0; a < N; a++) for (int b = a + 1; b < N; b++) {
            double ang = par.gyro != null && par.gyro[a] != null && par.gyro[b] != null ? viewAngle(par.gyro[a], par.gyro[b]) : -1;   // between the viewing directions: turning the phone about its lens does not matter
            if (ang > 75) { skipped++; continue; }   // the phone was turned too far between the two pictures for them to show the same things
            if (b - a <= win || (N > 36 && (b - a) >= N - 4) || (ang >= 0 && ang < 28)) cand.add(new int[]{a, b});
        }
        if (skipped > 0) res.log.append(skipped).append(" pairs skipped by the rotation sensor\n");
        ArrayList<Pair> pairs = new ArrayList<Pair>(); DescriptorMatcher matcher = DescriptorMatcher.create(DescriptorMatcher.FLANNBASED);
        for (int pi = 0; pi < cand.size(); pi++) {
            if (pi % 4 == 0) tick(pg, "matching", pi / (float) cand.size(), pairs.size() + " ok");
            int a = cand.get(pi)[0], b = cand.get(pi)[1]; Img A = im[a], B = im[b]; if (A.n < 30 || B.n < 30) continue;
            List<MatOfDMatch> knn = new ArrayList<MatOfDMatch>(); matcher.knnMatch(A.desc, B.desc, knn, 2);
            int[] bestFor = new int[B.n]; float[] bestD = new float[B.n]; Arrays.fill(bestFor, -1);
            for (MatOfDMatch mm : knn) { DMatch[] d = mm.toArray(); mm.release(); if (d.length < 2 || d[0].distance > 0.78f * d[1].distance) continue; int t = d[0].trainIdx; if (bestFor[t] < 0 || d[0].distance < bestD[t]) { bestFor[t] = d[0].queryIdx; bestD[t] = d[0].distance; } }
            if (par.fixedCamera) {   // matches that stay where they were belong to the background (the camera did not move)
                double thr = Math.max(2.0, 0.0025 * Math.max(W, H)); int tot = 0, st = 0;
                for (int t = 0; t < B.n; t++) if (bestFor[t] >= 0) { tot++; if (Math.hypot(A.x[bestFor[t]] - B.x[t], A.y[bestFor[t]] - B.y[t]) < thr) st++; }
                if (tot > 0 && st >= 0.85 * tot) continue;   // nothing moved between these two pictures: the same view twice
                for (int t = 0; t < B.n; t++) if (bestFor[t] >= 0 && Math.hypot(A.x[bestFor[t]] - B.x[t], A.y[bestFor[t]] - B.y[t]) < thr) { A.still[bestFor[t]] = true; B.still[t] = true; }
                for (int t = 0; t < B.n; t++) if (bestFor[t] >= 0 && (A.still[bestFor[t]] || B.still[t])) bestFor[t] = -1;
            }
            int m = 0; for (int t = 0; t < B.n; t++) if (bestFor[t] >= 0) m++;
            if (m < 30) continue;
            int[] ia = new int[m], ib = new int[m]; Point[] pa = new Point[m], pb = new Point[m]; int k = 0;
            for (int t = 0; t < B.n; t++) if (bestFor[t] >= 0) { ia[k] = bestFor[t]; ib[k] = t; pa[k] = new Point(A.x[ia[k]], A.y[ia[k]]); pb[k] = new Point(B.x[t], B.y[t]); k++; }
            MatOfPoint2f ma = new MatOfPoint2f(pa), mb = new MatOfPoint2f(pb); Mat mask = new Mat();
            Mat F = Calib3d.findFundamentalMat(ma, mb, Calib3d.FM_RANSAC, 2.0 * LONG / 1600, 0.999, mask);
            if (!F.empty() && mask.rows() == m) {
                byte[] mk = new byte[m]; mask.get(0, 0, mk); int inl = 0; for (byte v : mk) if (v != 0) inl++;
                if (inl >= 28) {
                    Pair p = new Pair(); p.a = a; p.b = b; p.inl = inl; p.ia = new int[inl]; p.ib = new int[inl]; Point[] qa = new Point[inl], qb = new Point[inl]; int q = 0;
                    for (int j = 0; j < m; j++) if (mk[j] != 0) { p.ia[q] = ia[j]; p.ib[q] = ib[j]; qa[q] = pa[j]; qb[q] = pb[j]; q++; }
                    Mat hm = new Mat(); MatOfPoint2f fa = new MatOfPoint2f(qa), fb = new MatOfPoint2f(qb); Mat Hm = Calib3d.findHomography(fa, fb, Calib3d.RANSAC, 4.0 * LONG / 1600, hm);
                    int hin = 0; if (!Hm.empty() && hm.rows() == inl) { byte[] hk = new byte[inl]; hm.get(0, 0, hk); for (byte v : hk) if (v != 0) hin++; }
                    p.hRatio = hin / (double) inl; pairs.add(p); hm.release(); Hm.release(); fa.release(); fb.release();
                }
            }
            F.release(); mask.release(); ma.release(); mb.release();
        }
        res.log.append(String.format(Locale.US, "%d images %dx%d, %d verified pairs of %d\n", N, W, H, pairs.size(), cand.size()));
        if (pairs.isEmpty()) { res.error = "nomatch"; return res; }
        // ---------- 3. tracks (union-find over matched key points)
        int[] off = new int[N + 1]; for (int i = 0; i < N; i++) off[i + 1] = off[i] + im[i].n;
        int[] par2 = new int[off[N]]; for (int i = 0; i < par2.length; i++) par2[i] = i;
        for (Pair p : pairs) for (int k = 0; k < p.inl; k++) { int x = find(par2, off[p.a] + p.ia[k]), y = find(par2, off[p.b] + p.ib[k]); if (x != y) par2[x] = y; }
        int[] cntR = new int[par2.length]; for (int i = 0; i < par2.length; i++) cntR[find(par2, i)]++;
        int[] tid = new int[par2.length]; Arrays.fill(tid, -1); ArrayList<Track> tracks = new ArrayList<Track>();
        for (int i = 0; i < N; i++) for (int k = 0; k < im[i].n; k++) {
            int r = find(par2, off[i] + k); if (cntR[r] < 2) continue;
            if (tid[r] < 0) { tid[r] = tracks.size(); Track t = new Track(); t.img = new int[cntR[r]]; t.kp = new int[cntR[r]]; t.used = new boolean[cntR[r]]; tracks.add(t); }
            Track t = tracks.get(tid[r]); t.img[t.n] = i; t.kp[t.n] = k; t.n++;
        }
        int good = 0;
        for (int ti = 0; ti < tracks.size(); ti++) { Track t = tracks.get(ti); boolean dup = false; for (int k = 1; k < t.n && !dup; k++) if (t.img[k] == t.img[k - 1]) dup = true;   // key points are visited image by image, so duplicates are adjacent
            if (dup) { t.n = 0; continue; } good++; for (int k = 0; k < t.n; k++) im[t.img[k]].track[t.kp[k]] = ti; }
        res.log.append(good + " tracks\n");
        // ---------- 4. initial pair and focal length
        Pair init = null; double bestScore = -1;
        for (Pair p : pairs) { if (p.inl < 50) continue; double s = p.inl * Math.min(1.0, (1 - p.hRatio) * 3.0); if (s > bestScore) { bestScore = s; init = p; } }
        if (init == null) { for (Pair p : pairs) if (init == null || p.inl > init.inl) init = p; }
        double[] fc = par.focalRel > 0 ? new double[]{par.focalRel} : new double[]{0.7, 0.85, 1.0, 1.2, 1.5, 2.0}; double f = 0; double[] bestR = null, bestT = null; int bestIn = -1;
        if (fc.length > 1) {   // unknown focal: the candidate on which the best pairs agree most (one pair alone is easily fooled)
            ArrayList<Pair> top = new ArrayList<Pair>(pairs); java.util.Collections.sort(top, new java.util.Comparator<Pair>() { public int compare(Pair x, Pair y) { return Double.compare(y.inl * Math.min(1.0, (1 - y.hRatio) * 3.0), x.inl * Math.min(1.0, (1 - x.hRatio) * 3.0)); } });
            double[] vote = new double[fc.length]; int np2 = Math.min(6, top.size());
            for (int pi = 0; pi < np2; pi++) { Pair p = top.get(pi); Point[] ua = new Point[p.inl], ub = new Point[p.inl]; for (int k = 0; k < p.inl; k++) { ua[k] = new Point(im[p.a].x[p.ia[k]], im[p.a].y[p.ia[k]]); ub[k] = new Point(im[p.b].x[p.ib[k]], im[p.b].y[p.ib[k]]); }
                MatOfPoint2f xa = new MatOfPoint2f(ua), xb = new MatOfPoint2f(ub);
                for (int c = 0; c < fc.length; c++) { Mat K = kMat(fc[c] * LONG, cx, cy), mask = new Mat(), R = new Mat(), t = new Mat(); Mat E = Calib3d.findEssentialMat(xa, xb, K, Calib3d.RANSAC, 0.999, 1.0 * LONG / 1600, 2000, mask);
                    if (!E.empty() && E.rows() == 3) vote[c] += Calib3d.recoverPose(E, xa, xb, K, R, t, mask) / (double) p.inl; K.release(); mask.release(); R.release(); t.release(); E.release(); }
                xa.release(); xb.release(); }
            int bc = 0; for (int c = 1; c < fc.length; c++) if (vote[c] > vote[bc] * 1.01) bc = c;   // ties go to the shorter focal
            fc = new double[]{fc[bc]};
        }
        Point[] qa = new Point[init.inl], qb = new Point[init.inl]; for (int k = 0; k < init.inl; k++) { qa[k] = new Point(im[init.a].x[init.ia[k]], im[init.a].y[init.ia[k]]); qb[k] = new Point(im[init.b].x[init.ib[k]], im[init.b].y[init.ib[k]]); }
        MatOfPoint2f ma = new MatOfPoint2f(qa), mb = new MatOfPoint2f(qb);
        for (double fr : fc) {
            Mat K = kMat(fr * LONG, cx, cy), mask = new Mat(), R = new Mat(), t = new Mat();
            Mat E = Calib3d.findEssentialMat(ma, mb, K, Calib3d.RANSAC, 0.999, 1.5 * LONG / 1600, 2000, mask);
            if (!E.empty() && E.rows() == 3) { int in = Calib3d.recoverPose(E, ma, mb, K, R, t, mask); if (in > bestIn) { bestIn = in; f = fr * LONG; bestR = arr(R); bestT = arr(t); } }
            K.release(); mask.release(); R.release(); t.release(); E.release();
        }
        if (bestR == null || bestIn < 20) { res.error = "noinit"; return res; }
        double k1 = 0; Img A = im[init.a], B = im[init.b]; A.reg = true; B.reg = true;
        double[] wB = Ba.angleAxis(bestR); B.cam = new double[]{wB[0], wB[1], wB[2], bestT[0], bestT[1], bestT[2]};
        ArrayList<Integer> order = new ArrayList<Integer>(); order.add(init.a); order.add(init.b);
        double[] intr = {f, k1, cx, cy};
        triangulateNew(tracks, im, intr, 3.0 * LONG / 1600, 1.5);
        final boolean hint = par.focalRel > 0; boolean freeF = !hint;   // a focal read from the picture data is trusted until enough cameras can refine it
        bundle(tracks, im, order, intr, freeF, false, 12, 40000);   // two views: structure and relative pose (and the focal if unknown)
        filter(tracks, im, intr, 4.0 * LONG / 1600);
        res.log.append(String.format(Locale.US, "start: images %d + %d, %d matches, f = %.3f x long side\n", init.a + 1, init.b + 1, init.inl, intr[0] / LONG));
        // ---------- 5. incremental registration
        int since = 0;
        for (;;) {
            tick(pg, "cameras", order.size() / (float) N, order.size() + "/" + N);
            int best = -1, bc = 0;
            for (int i = 0; i < N; i++) { Img q = im[i]; if (q.reg || q.n == 0) continue; int c = 0; for (int k = 0; k < q.n; k++) { int ti = q.track[k]; if (ti >= 0 && tracks.get(ti).has) c++; }
                if (q.failed && (q.tries >= 3 || c < q.failC * 1.3 + 10)) continue;   // a picture that could not be placed gets another chance once more of the scene is known
                if (c > bc) { bc = c; best = i; } }
            if (best < 0 || bc < 15) break;
            Img q = im[best]; Point3[] o3 = new Point3[bc]; Point[] o2 = new Point[bc]; int[] ok = new int[bc]; int c = 0;
            for (int k = 0; k < q.n; k++) { int ti = q.track[k]; if (ti >= 0 && tracks.get(ti).has) { double[] X = tracks.get(ti).X; o3[c] = new Point3(X[0], X[1], X[2]); o2[c] = new Point(q.x[k], q.y[k]); ok[c++] = k; } }
            MatOfPoint3f m3 = new MatOfPoint3f(o3); MatOfPoint2f m2 = new MatOfPoint2f(o2); Mat K = kMat(intr[0], cx, cy), rv = new Mat(), tv = new Mat(), inl = new Mat(); MatOfDouble dist = new MatOfDouble(intr[1], 0, 0, 0);
            boolean okp = false; try { okp = Calib3d.solvePnPRansac(m3, m2, K, dist, rv, tv, false, 400, (float) (4.0 * LONG / 1600), 0.999, inl, Calib3d.SOLVEPNP_EPNP); } catch (Throwable t) { okp = false; }
            int ni = okp ? inl.rows() : 0;
            if (ni < 12) { q.failed = true; q.tries++; q.failC = bc; res.log.append("image ").append(best + 1).append(": not registered (").append(ni).append(" of ").append(bc).append(")\n"); }
            else {
                double[] r = arr(rv), t = arr(tv); q.cam = new double[]{r[0], r[1], r[2], t[0], t[1], t[2]}; q.reg = true; order.add(best);
                int[] ii = new int[ni]; inl.get(0, 0, ii); for (int j = 0; j < ni; j++) { int k = ok[ii[j]]; Track tr = tracks.get(q.track[k]); for (int u = 0; u < tr.n; u++) if (tr.img[u] == best) tr.used[u] = true; }
                triangulateNew(tracks, im, intr, 3.0 * LONG / 1600, 1.5);
                since++;
                if (order.size() <= 10 || since >= 3) { bundle(tracks, im, order, intr, (freeF && order.size() >= 4) || (hint && order.size() >= 8), order.size() >= 8, 6, 9000); filter(tracks, im, intr, 4.0 * LONG / 1600); triangulateNew(tracks, im, intr, 3.0 * LONG / 1600, 1.5); since = 0; }
            }
            m3.release(); m2.release(); K.release(); rv.release(); tv.release(); inl.release(); dist.release();
        }
        tick(pg, "adjust", 0.5f, "");
        bundle(tracks, im, order, intr, (freeF && order.size() >= 4) || (hint && order.size() >= 6), order.size() >= 6, 25, 30000); filter(tracks, im, intr, 3.0 * LONG / 1600);
        triangulateNew(tracks, im, intr, 2.5 * LONG / 1600, 2.0);
        double rms = bundle(tracks, im, order, intr, (freeF && order.size() >= 4) || (hint && order.size() >= 6), order.size() >= 6, 15, 30000); filter(tracks, im, intr, 2.5 * LONG / 1600);
        int np = 0; for (Track t : tracks) if (t.n > 0 && t.has) np++;
        res.registered = order.size(); res.points = np; res.rms = rms; res.focalRel = intr[0] / LONG; res.k1 = intr[1];
        res.log.append(String.format(Locale.US, "cameras %d of %d, %d points, reprojection %.2f px, f = %.3f x long side, k1 = %.4f\n", order.size(), N, np, rms, res.focalRel, intr[1]));
        res.sparse = new float[np * 3]; res.sparseCol = new int[np]; int si = 0;
        for (Track t : tracks) if (t.n > 0 && t.has) { res.sparse[si * 3] = (float) t.X[0]; res.sparse[si * 3 + 1] = (float) t.X[1]; res.sparse[si * 3 + 2] = (float) t.X[2]; res.sparseCol[si++] = im[t.img[0]].col[t.kp[0]]; }
        res.centres = new double[order.size() * 3]; for (int o = 0; o < order.size(); o++) { double[] cm = im[order.get(o)].cam, C = mtv(Ba.rot(cm[0], cm[1], cm[2]), new double[]{-cm[3], -cm[4], -cm[5]}); System.arraycopy(C, 0, res.centres, o * 3, 3); }
        for (Img q : im) if (q.desc != null) { q.desc.release(); q.desc = null; }
        if (order.size() < 3 || np < 50) { res.error = "fewcams"; return res; }
        // ---------- 6. volume to reconstruct
        float[] lo = new float[3], hi = new float[3]; bounds(par.object, tracks, im, order, intr, W, H, lo, hi);
        // ---------- 7. dense depth maps
        final int SD = par.quality == 0 ? 640 : par.quality == 1 ? 800 : 960; final int perView = par.quality == 0 ? 1 : 2, maxBase = par.quality == 0 ? 26 : par.quality == 1 ? 22 : 26;   // at most 26 / 44 / 52 depth maps: memory
        ArrayList<Integer> baseCams = new ArrayList<Integer>(); double stepC = Math.max(1.0, order.size() / (double) maxBase); for (double o = 0; o < order.size() - 0.5; o += stepC) baseCams.add(order.get((int) o));
        ArrayList<Tsdf.View> views = new ArrayList<Tsdf.View>(); double sd = 0;
        Mat[] cache = new Mat[N];
        for (int bi = 0; bi < baseCams.size(); bi++) {
            int i = baseCams.get(bi); tick(pg, "depth", bi / (float) baseCams.size(), views.size() + "");
            int[] nb = neighbours(i, tracks, im, order, perView * 3 + 1); if (DEBUG && nb.length == 0) res.log.append("  depth ").append(i + 1).append(": no partner\n");
            int done = 0;
            for (int j : nb) {
                if (done >= perView) break;
                Mat ci = loadCached(src, cache, i, SD), cj = loadCached(src, cache, j, SD); if (ci == null || cj == null) continue;
                sd = ci.cols() / (double) W;
                Tsdf.View v = null; try { v = depthView(ci, cj, im[i].cam, im[j].cam, intr, sd, tracks, i, j, lo, hi, true); } catch (Cancel c) { throw c; } catch (OutOfMemoryError e) { throw e; } catch (Throwable t) { res.log.append("depth ").append(i + 1).append('-').append(j + 1).append(": ").append(t).append('\n'); }
                if (DEBUG) res.log.append("  depth ").append(i + 1).append('-').append(j + 1).append(": ").append(v == null ? "FAILED " : "").append(why).append('\n');
                if (v != null) { views.add(v); done++; }
            }
            for (int q = 0; q < N; q++) if (cache[q] != null && q != i && (bi + 1 >= baseCams.size() || !isNeighbourSoon(q, baseCams, bi))) { cache[q].release(); cache[q] = null; }
        }
        for (Mat m : cache) if (m != null) m.release();
        res.depthViews = views.size();
        if (views.size() < 2) { res.error = "nodepth"; return res; }
        // ---------- 8. consistency between depth maps
        tick(pg, "check", 0f, "");
        long kept = consistency(views, pg);
        res.log.append(String.format(Locale.US, "%d depth maps, %d consistent points\n", views.size(), kept));
        // ---------- 9. fusion and surface
        int vres = par.quality == 0 ? 150 : par.quality == 1 ? 210 : 290; long maxVox = par.quality == 0 ? 4000000L : par.quality == 1 ? 9000000L : 16000000L;
        Tsdf vol = new Tsdf(lo, hi, vres, maxVox);
        for (int k = 0; k < views.size(); k++) { tick(pg, "fusion", k / (float) views.size(), ""); vol.integrate(views.get(k)); views.set(k, null); }
        tick(pg, "surface", 0.3f, "");
        TriMesh m = vol.mesh(2); if (m.nt() < 200) m = vol.mesh(1);
        if (m.nt() == 0) { res.error = "nosurface"; return res; }
        m = m.largeComponents(par.object ? 0.08 : 0.01); m.smooth(1); m = m.limit(par.quality == 0 ? 250000 : par.quality == 1 ? 500000 : 900000); m.normals();
        res.camR = new double[N][]; res.camT = new double[N][]; res.f = intr[0]; res.k1 = intr[1]; res.cx = intr[2]; res.cy = intr[3]; res.W = W; res.H = H;
        for (int o : order) { double[] cm = im[o].cam; res.camR[o] = Ba.rot(cm[0], cm[1], cm[2]); res.camT[o] = new double[]{cm[3], cm[4], cm[5]}; }
        res.mesh = m;
        if (par.gyro != null) { double[] M = upright(res.camR, par.gyro, res.log); if (M != null) { res.rotate(M); res.upright = true; } }
        res.log.append(String.format(Locale.US, "volume %dx%dx%d, mesh %d triangles\n", vol.nx, vol.ny, vol.nz, m.nt()));
        tick(pg, "done", 1f, "");
        return res;
    }

    /** Angle in degrees between the viewing directions (third column) of two camera -> world rotations. */
    static double viewAngle(double[] A, double[] B) { return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, A[2] * B[2] + A[5] * B[5] + A[8] * B[8])))); }

    /** Angle in degrees between two orientations (rotation matrices). */
    static double angle(double[] A, double[] B) { double tr = 0; for (int i = 0; i < 9; i++) tr += A[i] * B[i]; return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (tr - 1) / 2)))); }

    /**
     * Rotation that stands the model up, from the phone's rotation sensor: every placed camera says "model -> world" = S_i R_i; they are
     * averaged, and the result is refused (null) when they disagree by more than 12 degrees on average (sensor drift or a wrong axis convention).
     * The returned frame has x to the right, y down (gravity), z along the horizontal direction in which the first camera looks.
     */
    public static double[] upright(double[][] camR, double[][] gyro, StringBuilder log) {
        double[] sum = new double[9]; int n = 0, first = -1;
        for (int i = 0; i < camR.length; i++) if (camR[i] != null && gyro[i] != null) { double[] q = mul(gyro[i], camR[i]); for (int k = 0; k < 9; k++) sum[k] += q[k]; n++; if (first < 0) first = i; }
        if (n < 3) return null;
        double[] Q = sum; for (int k = 0; k < 9; k++) Q[k] /= n;
        for (int it = 0; it < 30; it++) {   // nearest rotation to the average (polar decomposition by Newton iteration)
            double det = Q[0] * (Q[4] * Q[8] - Q[5] * Q[7]) - Q[1] * (Q[3] * Q[8] - Q[5] * Q[6]) + Q[2] * (Q[3] * Q[7] - Q[4] * Q[6]); if (Math.abs(det) < 1e-9) return null;
            double[] it9 = {(Q[4] * Q[8] - Q[5] * Q[7]) / det, (Q[5] * Q[6] - Q[3] * Q[8]) / det, (Q[3] * Q[7] - Q[4] * Q[6]) / det, (Q[2] * Q[7] - Q[1] * Q[8]) / det, (Q[0] * Q[8] - Q[2] * Q[6]) / det, (Q[1] * Q[6] - Q[0] * Q[7]) / det, (Q[1] * Q[5] - Q[2] * Q[4]) / det, (Q[2] * Q[3] - Q[0] * Q[5]) / det, (Q[0] * Q[4] - Q[1] * Q[3]) / det};   // inverse transposed
            for (int k = 0; k < 9; k++) Q[k] = 0.5 * (Q[k] + it9[k]);
        }
        double dev = 0; for (int i = 0; i < camR.length; i++) if (camR[i] != null && gyro[i] != null) dev += angle(mul(gyro[i], camR[i]), Q); dev /= n;
        if (log != null) log.append(String.format(Locale.US, "rotation sensor: %d pictures, agreement %.1f deg%s\n", n, dev, dev > 12 ? " (not used)" : ""));
        if (dev > 12) return null;
        double[] fw = mv(Q, new double[]{camR[first][6], camR[first][7], camR[first][8]});   // viewing direction of the first camera, in the world
        double hn = Math.hypot(fw[0], fw[1]); double[] z = hn < 0.2 ? new double[]{0, 1, 0} : new double[]{fw[0] / hn, fw[1] / hn, 0}, y = {0, 0, -1}, x = {y[1] * z[2] - y[2] * z[1], y[2] * z[0] - y[0] * z[2], y[0] * z[1] - y[1] * z[0]};
        return mul(new double[]{x[0], x[1], x[2], y[0], y[1], y[2], z[0], z[1], z[2]}, Q);
    }

    /** The same turn that the reconstruction applied to a picture whose sides are swapped with respect to the first one. */
    public static Mat oriented(Mat m, int W, int H) { return turn(m, W, H); }

    private static boolean isNeighbourSoon(int q, ArrayList<Integer> base, int bi) { for (int k = bi + 1; k < Math.min(base.size(), bi + 3); k++) if (base.get(k) == q) return true; return false; }

    /** A picture taken with the phone turned (sides swapped with respect to the first one) is rotated by 90 degrees: the geometry does not care. */
    private static Mat turn(Mat m, int W, int H) { if (m == null || m.empty() || W == 0 || W == H) return m; if ((m.cols() > m.rows()) == (W > H)) return m; Mat r = new Mat(); Core.rotate(m, r, Core.ROTATE_90_CLOCKWISE); m.release(); return r; }
    private static int W0, H0; private static boolean FIXED;
    private static Mat loadCached(Source src, Mat[] cache, int i, int maxSide) { if (cache[i] == null) { Mat m = turn(src.load(i, maxSide), W0, H0); if (m == null || m.empty()) return null; if (FIXED) { Mat p = i > 0 ? turn(src.load(i - 1, maxSide), W0, H0) : null, n = i + 1 < src.count() ? turn(src.load(i + 1, maxSide), W0, H0) : null; maskStill(m, p, n); release(p, n); } cache[i] = m; } return cache[i]; }

    private static int find(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }

    // ------------------------------------------------------------------ triangulation, bundle adjustment, filtering
    /** Unit ray (world frame) through a pixel of camera `cam`, with radial distortion removed, and the camera centre. */
    private static void ray(double[] cam, double[] intr, double u, double v, double[] dir, double[] C) {
        double x = (u - intr[2]) / intr[0], y = (v - intr[3]) / intr[0];
        if (intr[1] != 0) { double xu = x, yu = y; for (int it = 0; it < 5; it++) { double r2 = xu * xu + yu * yu, d = 1 + intr[1] * r2; xu = x / d; yu = y / d; } x = xu; y = yu; }
        double[] R = Ba.rot(cam[0], cam[1], cam[2]), d = mtv(R, new double[]{x, y, 1}), c = mtv(R, new double[]{-cam[3], -cam[4], -cam[5]});
        double n = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]); dir[0] = d[0] / n; dir[1] = d[1] / n; dir[2] = d[2] / n; C[0] = c[0]; C[1] = c[1]; C[2] = c[2];
    }

    /** Give a 3D point to every track seen in two or more registered images that does not have one yet. */
    private static void triangulateNew(ArrayList<Track> tracks, Img[] im, double[] intr, double maxErr, double minAngleDeg) {
        double[] d1 = new double[3], c1 = new double[3], d2 = new double[3], c2 = new double[3], uv = new double[2]; double cosMax = Math.cos(Math.toRadians(minAngleDeg));
        for (Track t : tracks) {
            if (t.n == 0 || t.has) continue;
            int ba = -1, bb = -1; double bestCos = cosMax;
            for (int a = 0; a < t.n; a++) { if (!im[t.img[a]].reg) continue; ray(im[t.img[a]].cam, intr, im[t.img[a]].x[t.kp[a]], im[t.img[a]].y[t.kp[a]], d1, c1);
                for (int b = a + 1; b < t.n; b++) { if (!im[t.img[b]].reg) continue; ray(im[t.img[b]].cam, intr, im[t.img[b]].x[t.kp[b]], im[t.img[b]].y[t.kp[b]], d2, c2); double cs = d1[0] * d2[0] + d1[1] * d2[1] + d1[2] * d2[2]; if (cs < bestCos) { bestCos = cs; ba = a; bb = b; } } }
            if (ba < 0) continue;
            ray(im[t.img[ba]].cam, intr, im[t.img[ba]].x[t.kp[ba]], im[t.img[ba]].y[t.kp[ba]], d1, c1); ray(im[t.img[bb]].cam, intr, im[t.img[bb]].x[t.kp[bb]], im[t.img[bb]].y[t.kp[bb]], d2, c2);
            double wx = c1[0] - c2[0], wy = c1[1] - c2[1], wz = c1[2] - c2[2], b = d1[0] * d2[0] + d1[1] * d2[1] + d1[2] * d2[2], d = d1[0] * wx + d1[1] * wy + d1[2] * wz, e = d2[0] * wx + d2[1] * wy + d2[2] * wz, den = 1 - b * b; if (den < 1e-12) continue;
            double s = (b * e - d) / den, u = (e - b * d) / den; if (s <= 0 || u <= 0) continue;
            double[] X = {(c1[0] + s * d1[0] + c2[0] + u * d2[0]) / 2, (c1[1] + s * d1[1] + c2[1] + u * d2[1]) / 2, (c1[2] + s * d1[2] + c2[2] + u * d2[2]) / 2};
            boolean ok = true; int seen = 0; boolean[] use = new boolean[t.n];
            for (int k = 0; k < t.n; k++) { Img q = im[t.img[k]]; if (!q.reg) continue; double z = Ba.project(q.cam, 0, X, 0, intr[0], intr[1], intr[2], intr[3], uv); double ex = uv[0] - q.x[t.kp[k]], ey = uv[1] - q.y[t.kp[k]];
                if (z > 0 && ex * ex + ey * ey < maxErr * maxErr) { use[k] = true; seen++; } else if (k == ba || k == bb) ok = false; }
            if (!ok || seen < 2) continue;
            t.has = true; t.X = X; System.arraycopy(use, 0, t.used, 0, t.n);
        }
    }

    /** Bundle adjustment over the registered cameras and (at most maxPts of) the points; returns the RMS reprojection error. */
    private static double bundle(ArrayList<Track> tracks, Img[] im, ArrayList<Integer> order, double[] intr, boolean optF, boolean optK, int iters, int maxPts) {
        int nc = order.size(); int[] camIdx = new int[im.length]; Arrays.fill(camIdx, -1); for (int o = 0; o < nc; o++) camIdx[order.get(o)] = o;
        ArrayList<Track> use = new ArrayList<Track>(); for (Track t : tracks) if (t.n > 0 && t.has) use.add(t);
        if (use.size() > maxPts) {   // keep the tracks seen by most cameras
            final int[] cnt = new int[use.size()]; Integer[] ord = new Integer[use.size()]; for (int i = 0; i < ord.length; i++) { ord[i] = i; Track t = use.get(i); for (int k = 0; k < t.n; k++) if (t.used[k] && camIdx[t.img[k]] >= 0) cnt[i]++; }
            Arrays.sort(ord, new java.util.Comparator<Integer>() { public int compare(Integer a, Integer b) { return cnt[b] - cnt[a]; } });
            ArrayList<Track> sel = new ArrayList<Track>(maxPts); for (int i = 0; i < maxPts; i++) sel.add(use.get(ord[i])); use = sel;
        }
        int no = 0; for (Track t : use) for (int k = 0; k < t.n; k++) if (t.used[k] && camIdx[t.img[k]] >= 0) no++;
        if (no < 10) return 0;
        Ba.Problem p = new Ba.Problem(); p.nc = nc; p.np = use.size(); p.no = no; p.cams = new double[nc * 6]; p.pts = new double[p.np * 3]; p.oc = new int[no]; p.op = new int[no]; p.ou = new double[no]; p.ov = new double[no];
        for (int o = 0; o < nc; o++) System.arraycopy(im[order.get(o)].cam, 0, p.cams, o * 6, 6);
        int oi = 0; for (int i = 0; i < use.size(); i++) { Track t = use.get(i); System.arraycopy(t.X, 0, p.pts, i * 3, 3); for (int k = 0; k < t.n; k++) if (t.used[k] && camIdx[t.img[k]] >= 0) { p.oc[oi] = camIdx[t.img[k]]; p.op[oi] = i; p.ou[oi] = im[t.img[k]].x[t.kp[k]]; p.ov[oi] = im[t.img[k]].y[t.kp[k]]; oi++; } }
        p.intr = intr.clone(); p.optF = optF; p.optK = optK; p.huber = 2.0 * intr[2] / 800;
        Ba.solve(p, iters);
        if (p.intr[0] > 0.3 * intr[2] * 2 && p.intr[0] < 6 * intr[2] * 2 && Math.abs(p.intr[1]) < 1.0) { intr[0] = p.intr[0]; intr[1] = p.intr[1]; }
        for (int o = 0; o < nc; o++) System.arraycopy(p.cams, o * 6, im[order.get(o)].cam, 0, 6);
        for (int i = 0; i < use.size(); i++) System.arraycopy(p.pts, i * 3, use.get(i).X, 0, 3);
        return p.rms;
    }

    /** Drop observations with a large reprojection error or behind the camera; a point left with fewer than two views is forgotten. */
    private static void filter(ArrayList<Track> tracks, Img[] im, double[] intr, double maxErr) {
        double[] uv = new double[2];
        for (Track t : tracks) {
            if (t.n == 0 || !t.has) continue; int left = 0;
            for (int k = 0; k < t.n; k++) { Img q = im[t.img[k]]; if (!q.reg) { t.used[k] = false; continue; } double z = Ba.project(q.cam, 0, t.X, 0, intr[0], intr[1], intr[2], intr[3], uv), ex = uv[0] - q.x[t.kp[k]], ey = uv[1] - q.y[t.kp[k]]; boolean ok = z > 0 && ex * ex + ey * ey < maxErr * maxErr; if (t.used[k] && !ok) t.used[k] = false; else if (!t.used[k] && ok) t.used[k] = true; if (t.used[k]) left++; }
            if (left < 2) { t.has = false; Arrays.fill(t.used, false); }
        }
    }

    // ------------------------------------------------------------------ volume of interest
    private static void bounds(boolean object, ArrayList<Track> tracks, Img[] im, ArrayList<Integer> order, double[] intr, int W, int H, float[] lo, float[] hi) {
        ArrayList<double[]> pts = new ArrayList<double[]>(); for (Track t : tracks) if (t.n > 0 && t.has) { int c = 0; for (int k = 0; k < t.n; k++) if (t.used[k]) c++; if (c >= 3 || tracks.size() < 4000) pts.add(t.X); }
        int n = pts.size(); double[][] ax = new double[3][n]; for (int i = 0; i < n; i++) for (int k = 0; k < 3; k++) ax[k][i] = pts.get(i)[k]; for (int k = 0; k < 3; k++) Arrays.sort(ax[k]);
        double pl = object ? 0.02 : 0.01;
        for (int k = 0; k < 3; k++) { double a = ax[k][(int) (n * pl)], b = ax[k][Math.min(n - 1, (int) (n * (1 - pl)))], m = (b - a) * (object ? 0.08 : 0.12); lo[k] = (float) (a - m); hi[k] = (float) (b + m); }
        if (!object) return;
        // the point all optical axes look at (least squares), and the size of what a camera frames at that distance
        double[] M = new double[9], rhs = new double[3]; int nc = order.size(); double[][] C = new double[nc][], D = new double[nc][];
        for (int o = 0; o < nc; o++) { double[] cm = im[order.get(o)].cam, R = Ba.rot(cm[0], cm[1], cm[2]); C[o] = mtv(R, new double[]{-cm[3], -cm[4], -cm[5]}); D[o] = new double[]{R[6], R[7], R[8]};
            for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) { double a = (i == j ? 1 : 0) - D[o][i] * D[o][j]; M[i * 3 + j] += a; rhs[i] += a * C[o][j]; } }
        for (int i = 0; i < 3; i++) M[i * 3 + i] += 1e-9;
        double[] X = Ba.solveSym(M, rhs, 3); if (X == null) return;
        double[] dist = new double[nc]; int inFront = 0; for (int o = 0; o < nc; o++) { double dx = X[0] - C[o][0], dy = X[1] - C[o][1], dz = X[2] - C[o][2]; dist[o] = Math.sqrt(dx * dx + dy * dy + dz * dz); if (dx * D[o][0] + dy * D[o][1] + dz * D[o][2] > 0) inFront++; }
        if (inFront < nc * 0.7) return;   // the cameras do not converge on a subject (e.g. a facade walked along): keep the point-cloud box
        Arrays.sort(dist); double med = dist[nc / 2], half = med * (Math.max(W, H) / 2.0) / intr[0] * 1.1;
        // keep the framed box only where it is tighter than the cloud, and only if it still holds a good share of the points
        int inside = 0; for (double[] q : pts) if (Math.abs(q[0] - X[0]) < half && Math.abs(q[1] - X[1]) < half && Math.abs(q[2] - X[2]) < half) inside++;
        if (inside < n * 0.25) return;
        for (int k = 0; k < 3; k++) { lo[k] = (float) Math.max(lo[k], X[k] - half); hi[k] = (float) Math.min(hi[k], X[k] + half); }
    }

    // ------------------------------------------------------------------ dense matching
    /** Best partners of camera i for stereo: many shared points and a moderate angle between the viewing rays. */
    private static int[] neighbours(int i, ArrayList<Track> tracks, Img[] im, ArrayList<Integer> order, int count) {
        int N = im.length; int[] shared = new int[N]; double[] ang = new double[N]; double[] Ci = centre(im[i].cam);
        double[][] Cs = new double[N][]; for (int o : order) Cs[o] = centre(im[o].cam);
        for (Track t : tracks) { if (t.n == 0 || !t.has) continue; boolean in = false; for (int k = 0; k < t.n; k++) if (t.img[k] == i && t.used[k]) in = true; if (!in) continue;
            for (int k = 0; k < t.n; k++) { int j = t.img[k]; if (j == i || !t.used[k] || !im[j].reg) continue; double ax = Ci[0] - t.X[0], ay = Ci[1] - t.X[1], az = Ci[2] - t.X[2], bx = Cs[j][0] - t.X[0], by = Cs[j][1] - t.X[1], bz = Cs[j][2] - t.X[2];
                double cs = (ax * bx + ay * by + az * bz) / Math.sqrt((ax * ax + ay * ay + az * az) * (bx * bx + by * by + bz * bz) + 1e-30); ang[j] += Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cs)))); shared[j]++; } }
        final double[] score = new double[N]; Integer[] ord = new Integer[N];
        for (int j = 0; j < N; j++) { ord[j] = j; if (shared[j] < 20) continue; double a = ang[j] / shared[j]; if (a < 2 || a > 30) continue; score[j] = shared[j] * Math.exp(-(a - 8) * (a - 8) / (2 * 6.0 * 6.0)); }
        Arrays.sort(ord, new java.util.Comparator<Integer>() { public int compare(Integer a, Integer b) { return Double.compare(score[b], score[a]); } });
        int m = 0; while (m < count && m < N && score[ord[m]] > 0) m++;
        int[] r = new int[m]; for (int k = 0; k < m; k++) r[k] = ord[k]; return r;
    }

    private static double[] centre(double[] cam) { return mtv(Ba.rot(cam[0], cam[1], cam[2]), new double[]{-cam[3], -cam[4], -cam[5]}); }

    /** Depth map of camera i from the pair (i, j): rectification, semi-global matching, depth in the rectified frame of i. */
    public static boolean DEBUG; static String why = "";
    private static Tsdf.View depthView(Mat ci, Mat cj, double[] camI, double[] camJ, double[] intr, double s, ArrayList<Track> tracks, int i, int j, float[] lo, float[] hi, boolean mayShrink) {
        int w = ci.cols(), h = ci.rows(); Size size = new Size(w, h);
        double[] Ri = Ba.rot(camI[0], camI[1], camI[2]), Rj = Ba.rot(camJ[0], camJ[1], camJ[2]), ti = {camI[3], camI[4], camI[5]}, tj = {camJ[3], camJ[4], camJ[5]};
        double[] Rrel = mulT(Rj, Ri), rt = mv(Rrel, ti), trel = {tj[0] - rt[0], tj[1] - rt[1], tj[2] - rt[2]};
        // the two cameras must have moved sideways with respect to each other: a forward step cannot be rectified
        double[] bi = mv(Ri, new double[]{0, 0, 0}), cI = centre(camI), cJ = centre(camJ), bw = {cJ[0] - cI[0], cJ[1] - cI[1], cJ[2] - cI[2]}; bi = mv(Ri, bw); double[] bj = mv(Rj, bw); double bn = Math.sqrt(bw[0] * bw[0] + bw[1] * bw[1] + bw[2] * bw[2]);
        if (bn < 1e-12 || Math.abs(bi[2]) > 0.45 * bn || Math.abs(bj[2]) > 0.45 * bn) { why = "forward motion"; return null; }
        Mat K = kMat(intr[0] * s, intr[2] * s, intr[3] * s), D = new MatOfDouble(intr[1], 0, 0, 0), R = mat3(Rrel), T = new Mat(3, 1, CvType.CV_64F); T.put(0, 0, trel);
        Mat R1 = new Mat(), R2 = new Mat(), P1 = new Mat(), P2 = new Mat(), Q = new Mat(); Rect roi1 = new Rect(), roi2 = new Rect();
        Calib3d.stereoRectify(K, D, K, D, size, R, T, R1, R2, P1, P2, Q, Calib3d.CALIB_ZERO_DISPARITY, -1, size, roi1, roi2);
        double[] p1 = arr(P1), p2 = arr(P2), r1 = arr(R1);
        double fr = p1[0], cxr = p1[2], cyr = p1[6]; boolean vertical = Math.abs(p2[7]) > Math.abs(p2[3]); double shift = vertical ? p2[7] : p2[3];
        if (!(fr > 0.5 * intr[0] * s && fr < 2.0 * intr[0] * s) || Math.abs(shift) < 1e-9 || Math.abs(cxr) > 4 * w || Math.abs(cyr) > 4 * h) { why = "rectify f=" + fr + " shift=" + shift + " roi=" + roi1.width + "x" + roi1.height; release(K, D, R, T, R1, R2, P1, P2, Q); return null; }
        Mat m1x = new Mat(), m1y = new Mat(), m2x = new Mat(), m2y = new Mat(), ri = new Mat(), rj = new Mat();
        Calib3d.initUndistortRectifyMap(K, D, R1, P1, size, CvType.CV_32FC1, m1x, m1y); Calib3d.initUndistortRectifyMap(K, D, R2, P2, size, CvType.CV_32FC1, m2x, m2y);
        Imgproc.remap(ci, ri, m1x, m1y, Imgproc.INTER_LINEAR); Imgproc.remap(cj, rj, m2x, m2y, Imgproc.INTER_LINEAR);
        release(m1x, m1y, m2x, m2y, K, D, R, T, R2, P2, Q, R1, P1);
        // expected disparities from the sparse points both cameras see
        double[] Rr = mul(r1, Ri), tr = mv(r1, ti); ArrayList<Double> ds = new ArrayList<Double>(), all = new ArrayList<Double>();
        for (Track t : tracks) { if (t.n == 0 || !t.has) continue; boolean a = false, b = false; for (int k = 0; k < t.n; k++) if (t.used[k]) { if (t.img[k] == i) a = true; else if (t.img[k] == j) b = true; } if (!a || !b) continue;
            double z = Rr[6] * t.X[0] + Rr[7] * t.X[1] + Rr[8] * t.X[2] + tr[2]; if (z <= 0) continue; all.add(Math.abs(shift) / z);
            if (t.X[0] >= lo[0] && t.X[0] <= hi[0] && t.X[1] >= lo[1] && t.X[1] <= hi[1] && t.X[2] >= lo[2] && t.X[2] <= hi[2]) ds.add(Math.abs(shift) / z); }
        if (ds.size() < 12) ds = all;   // only the part of the scene inside the volume matters, when enough of it is known
        if (ds.size() < 12) { why = "few shared points"; release(ri, rj); return null; }
        java.util.Collections.sort(ds); double dLo = ds.get((int) (ds.size() * 0.01)), dHi = ds.get(Math.min(ds.size() - 1, (int) (ds.size() * 0.99)));
        int minD = (int) Math.floor(Math.max(0, dLo * 0.75 - 4)), numD = (int) (Math.ceil((dHi * 1.3 + 6 - minD) / 16.0) * 16); if (numD < 16) numD = 16;
        if (numD > 256) {   // too wide a search: the same pair at half the size
            release(ri, rj); if (!mayShrink || w < 360) { why = "disparity range " + numD; return null; }
            Mat hi2 = new Mat(), hj2 = new Mat(); Imgproc.resize(ci, hi2, new Size(w / 2, h / 2), 0, 0, Imgproc.INTER_AREA); Imgproc.resize(cj, hj2, new Size(w / 2, h / 2), 0, 0, Imgproc.INTER_AREA);
            try { return depthView(hi2, hj2, camI, camJ, intr, s * (w / 2) / (double) w, tracks, i, j, lo, hi, false); } finally { release(hi2, hj2); }
        }
        // matching wants horizontal epipolar lines with the reference on the left
        Mat gi = new Mat(), gj = new Mat(); Imgproc.cvtColor(ri, gi, Imgproc.COLOR_BGR2GRAY); Imgproc.cvtColor(rj, gj, Imgproc.COLOR_BGR2GRAY);
        if (vertical) { Mat a = new Mat(), b = new Mat(); Core.transpose(gi, a); Core.transpose(gj, b); gi.release(); gj.release(); gi = a; gj = b; }
        boolean flip = shift > 0; if (flip) { Core.flip(gi, gi, 1); Core.flip(gj, gj, 1); }
        int bs = 5; StereoSGBM sg = StereoSGBM.create(minD, numD, bs, 8 * bs * bs, 32 * bs * bs, 1, 31, 10, 120, 2, StereoSGBM.MODE_SGBM_3WAY);
        Mat disp = new Mat(); sg.compute(gi, gj, disp); release(gi, gj);
        if (flip) Core.flip(disp, disp, 1); if (vertical) { Mat a = new Mat(); Core.transpose(disp, a); disp.release(); disp = a; }
        short[] dv = new short[w * h]; disp.get(0, 0, dv); disp.release();
        byte[] bgr = new byte[w * h * 3]; ri.get(0, 0, bgr); release(ri, rj);
        Tsdf.View v = new Tsdf.View(); v.w = w; v.h = h; v.f = fr; v.cx = cxr; v.cy = cyr; v.R = Rr; v.t = tr; v.depth = new float[w * h]; v.c565 = new short[w * h]; int valid = 0; double sh = Math.abs(shift) * 16;
        int thr = minD * 16;
        for (int q = 0; q < w * h; q++) { int d = dv[q]; int b = bgr[q * 3] & 255, g = bgr[q * 3 + 1] & 255, r = bgr[q * 3 + 2] & 255; if (d > thr && d > 8 && !(FIXED && (b | g | r) == 0)) { v.depth[q] = (float) (sh / d); valid++; } v.c565[q] = (short) ((r >> 3) << 11 | (g >> 2) << 5 | (b >> 3)); }
        // depth steps are where stereo invents surface ("flying pixels"): drop the values next to a jump of more than 3 %
        boolean[] bad = new boolean[w * h];
        for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) { int q = y * w + x; float z = v.depth[q]; if (z <= 0) continue; float t = 0.03f * z;
            float a = v.depth[q - 1], b = v.depth[q + 1], c = v.depth[q - w], d = v.depth[q + w];
            if ((a > 0 && Math.abs(a - z) > t) || (b > 0 && Math.abs(b - z) > t) || (c > 0 && Math.abs(c - z) > t) || (d > 0 && Math.abs(d - z) > t)) { bad[q] = bad[q - 1] = bad[q + 1] = bad[q - w] = bad[q + w] = true; } }
        valid = 0; for (int q = 0; q < w * h; q++) { if (bad[q]) v.depth[q] = 0; else if (v.depth[q] > 0) valid++; }
        why = "valid " + (100L * valid / (w * h)) + "% disp " + minD + "+" + numD + (vertical ? " V" : " H");
        return valid < w * h * 0.03 ? null : v;
    }

    /** Fixed camera: paint black whatever looks the same in the previous and in the next picture (the background); black is then ignored by the depth maps. */
    private static void maskStill(Mat m, Mat... nb) { Mat all = stillMask(m, nb); if (all == null) return; m.setTo(new org.opencv.core.Scalar(0, 0, 0), all); all.release(); }

    /** 255 where the picture looks the same as its neighbours in the sequence (null if there is no usable neighbour). */
    private static Mat stillMask(Mat m, Mat... nb) {
        Mat g = new Mat(), all = null; Imgproc.cvtColor(m, g, Imgproc.COLOR_BGR2GRAY); Imgproc.GaussianBlur(g, g, new Size(5, 5), 0);
        for (Mat n : nb) { if (n == null || n.empty() || n.cols() != m.cols() || n.rows() != m.rows()) continue; Mat gn = new Mat(), d = new Mat(); Imgproc.cvtColor(n, gn, Imgproc.COLOR_BGR2GRAY); Imgproc.GaussianBlur(gn, gn, new Size(5, 5), 0);
            Core.absdiff(g, gn, d); Imgproc.threshold(d, d, 7, 255, Imgproc.THRESH_BINARY_INV); gn.release(); if (all == null) all = d; else { Core.bitwise_and(all, d, all); d.release(); } }
        g.release(); if (all == null) return null;
        Mat k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5)); Imgproc.morphologyEx(all, all, Imgproc.MORPH_OPEN, k); k.release(); return all;
    }

    private static void release(Mat... ms) { for (Mat m : ms) if (m != null) m.release(); }

    /** Keep a depth value only if another depth map agrees with it (1 %); returns the number of values kept. */
    private static long consistency(final ArrayList<Tsdf.View> views, Progress pg) {
        final int n = views.size(); final double[][] C = new double[n][]; for (int k = 0; k < n; k++) C[k] = views.get(k).centre();
        final boolean[][] keep = new boolean[n][]; long total = 0;
        for (int a = 0; a < n; a++) {
            tick(pg, "check", a / (float) n, "");
            final Tsdf.View va = views.get(a); final boolean[] kp = keep[a] = new boolean[va.w * va.h];
            // partners: the nearest other views with a different centre
            final int fa = a; Integer[] ord = new Integer[n]; for (int k = 0; k < n; k++) ord[k] = k;
            Arrays.sort(ord, new java.util.Comparator<Integer>() { public int compare(Integer x, Integer y) { return Double.compare(d2(C[fa], C[x]), d2(C[fa], C[y])); } });
            final ArrayList<Tsdf.View> part = new ArrayList<Tsdf.View>(); for (int k = 0; k < n && part.size() < 4; k++) { int b = ord[k]; if (b != a && d2(C[a], C[b]) > 1e-12) part.add(views.get(b)); }
            final double[] Ca = C[a]; final double[] R = va.R;
            app.ultrazoom.sr.core.Par.range(0, va.h, new app.ultrazoom.sr.core.Par.Body() { public void run(int y) {
                for (int x = 0; x < va.w; x++) { float z = va.depth[y * va.w + x]; if (z <= 0) continue;
                    double dx = (x - va.cx) / va.f * z, dy = (y - va.cy) / va.f * z; double X = Ca[0] + R[0] * dx + R[3] * dy + R[6] * z, Y = Ca[1] + R[1] * dx + R[4] * dy + R[7] * z, Z = Ca[2] + R[2] * dx + R[5] * dy + R[8] * z;
                    int agree = 0;
                    for (Tsdf.View vb : part) { double[] Rb = vb.R, tb = vb.t; double zc = Rb[6] * X + Rb[7] * Y + Rb[8] * Z + tb[2]; if (zc <= 0) continue;
                        int u = (int) Math.round(vb.f * (Rb[0] * X + Rb[1] * Y + Rb[2] * Z + tb[0]) / zc + vb.cx), vv = (int) Math.round(vb.f * (Rb[3] * X + Rb[4] * Y + Rb[5] * Z + tb[1]) / zc + vb.cy); if (u < 0 || vv < 0 || u >= vb.w || vv >= vb.h) continue;
                        float zb = vb.depth[vv * vb.w + u]; if (zb > 0 && Math.abs(zb - zc) < 0.012 * zc) { agree++; break; } }
                    if (agree > 0) kp[y * va.w + x] = true; }
            } });
        }
        for (int a = 0; a < n; a++) { Tsdf.View va = views.get(a); for (int q = 0; q < keep[a].length; q++) { if (!keep[a][q]) va.depth[q] = 0; else total++; } }
        return total;
    }

    private static double d2(double[] a, double[] b) { double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2]; return x * x + y * y + z * z; }
}
