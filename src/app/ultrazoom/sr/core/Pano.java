package app.ultrazoom.sr.core;

import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Panorama / photosphere compositing in equirectangular projection from frames with known orientation
 * (rotation-vector sensor), refined frame by frame against the canvas, feather-blended.
 * Rotation matrices map device coordinates (x right, y up, z towards the user, portrait) to world (z up).
 * Camera: rear, sensor orientation 90 deg: image +u = device -y, image +v = device -x, viewing direction = device -z.
 */
public final class Pano {
    public static final class Out { public int[] argb; public int w, h; public boolean full; public float lonSpan, latSpan; }

    public interface Progress { void on(float f); }

    /** Viewing direction {yaw, pitch} in radians of a pose. */
    public static float[] look(float[] R) { float x = -R[2], y = -R[5], z = -R[8]; return new float[]{(float) Math.atan2(x, y), (float) Math.asin(Math.max(-1, Math.min(1, z)))}; }

    private static final class Fr { int w, h, cw, ch; byte[] y, u, v; float f; float[] R; float dLon, dLat; }

    private static Fr load(Session s, int i, float[] R, int D) throws IOException {
        int w = s.w, h = s.h, cw = w / 2, chh = h / 2;
        byte[] y = new byte[w * h], u = new byte[cw * chh], v = new byte[cw * chh];
        RandomAccessFile rf = new RandomAccessFile(s.frame(i), "r");
        try { rf.readFully(y); rf.readFully(u); rf.readFully(v); } finally { rf.close(); }
        Fr f = new Fr(); f.R = R; f.f = s.focalMm / s.sensorWmm * s.w / D;
        f.w = w / D; f.h = h / D; f.y = new byte[f.w * f.h];
        for (int r = 0; r < f.h; r++) for (int c = 0; c < f.w; c++) { int a = 0; for (int b = 0; b < D; b++) for (int e = 0; e < D; e++) a += y[(r * D + b) * w + c * D + e] & 255; f.y[r * f.w + c] = (byte) (a / (D * D)); }
        int Dc = Math.max(1, D / 2) * (D == 1 ? 1 : 1); int cd = D == 1 ? 1 : D;   // chroma is already half size
        f.cw = Math.max(1, cw / cd); f.ch = Math.max(1, chh / cd); f.u = new byte[f.cw * f.ch]; f.v = new byte[f.cw * f.ch];
        for (int r = 0; r < f.ch; r++) for (int c = 0; c < f.cw; c++) { f.u[r * f.cw + c] = u[Math.min(chh - 1, r * cd) * cw + Math.min(cw - 1, c * cd)]; f.v[r * f.cw + c] = v[Math.min(chh - 1, r * cd) * cw + Math.min(cw - 1, c * cd)]; }
        return f;
    }

    /** Project world direction (lon,lat) into frame; returns false if outside. out = {u, v, edgeWeight}. */
    private static boolean proj(Fr f, double lon, double lat, float[] o) {
        double cl = Math.cos(lat), dx = cl * Math.sin(lon), dy = cl * Math.cos(lon), dz = Math.sin(lat);
        float[] R = f.R;
        double a = R[0] * dx + R[3] * dy + R[6] * dz, b = R[1] * dx + R[4] * dy + R[7] * dz, c = R[2] * dx + R[5] * dy + R[8] * dz;
        if (c > -0.2) return false;
        double u = f.f * b / c + f.w * 0.5, v = f.f * a / c + f.h * 0.5;
        if (u < 1 || v < 1 || u > f.w - 2 || v > f.h - 2) return false;
        double ex = Math.min(u, f.w - 1 - u) / (f.w * 0.5), ey = Math.min(v, f.h - 1 - v) / (f.h * 0.5), e = Math.min(ex, ey);
        o[0] = (float) u; o[1] = (float) v; o[2] = (float) (e * e) + 1e-4f;
        return true;
    }

    public static Out stitch(Session s, float[][] poses, boolean sphere, int maxW, Progress pr) throws IOException {
        int n = Math.min(s.n, poses.length); if (n < 1) throw new IOException("no frames");
        if (s.focalMm <= 0 || s.sensorWmm <= 0) throw new IOException("lens data missing");
        double fpx = s.focalMm / s.sensorWmm * s.w, hf = Math.atan(s.w * 0.5 / fpx), vf = Math.atan(s.h * 0.5 / fpx);
        // angular extent
        double lon0 = look(poses[0])[0], minLo = 0, maxLo = 0, minLa = 1e9, maxLa = -1e9, prev = 0;
        for (int i = 0; i < n; i++) {
            float[] l = look(poses[i]); double d = l[0] - lon0 - prev; while (d > Math.PI) d -= 2 * Math.PI; while (d < -Math.PI) d += 2 * Math.PI; prev += d;
            minLo = Math.min(minLo, prev); maxLo = Math.max(maxLo, prev); minLa = Math.min(minLa, l[1]); maxLa = Math.max(maxLa, l[1]);
        }
        double half = Math.max(hf, vf);   // conservative margin (frame is portrait: the long image side is vertical)
        double loA = lon0 + minLo - vf * 0 - Math.min(hf, vf), loB = lon0 + maxLo + Math.min(hf, vf), laA = Math.max(-Math.PI / 2, minLa - half), laB = Math.min(Math.PI / 2, maxLa + half);
        boolean full = sphere || (loB - loA) >= 2 * Math.PI * 0.97;
        if (full) { loA = lon0 - Math.PI; loB = lon0 + Math.PI; if (sphere) { laA = -Math.PI / 2; laB = Math.PI / 2; } }
        double ppr = Math.min(fpx * 0.5, maxW / (loB - loA));                 // pixels per radian
        ppr = Math.min(ppr, Math.sqrt(12e6 / ((loB - loA) * (laB - laA))));
        final int W = Math.max(16, (int) Math.round((loB - loA) * ppr)) & ~1, H = Math.max(16, (int) Math.round((laB - laA) * ppr)) & ~1;
        int D = Math.max(1, (int) Math.floor(fpx / ppr)); if (D > 1 && (D & 1) == 1) D--; D = Math.max(1, Math.min(8, D));
        final int[] can = new int[W * H]; final float[] wsum = new float[W * H];
        final int LS = 4, lw = W / LS + 1, lh = H / LS + 1; final float[] lg = new float[lw * lh], lwt = new float[lw * lh];
        final double fLoA = loA, fLaB = laB, fppr = ppr;
        for (int k = 0; k < n; k++) {
            final Fr f = load(s, k, poses[k], D);
            // ---- refine the gyro pose against what is already on the canvas (low resolution, luminance)
            if (k > 0) {
                float[] pg = new float[lw * lh]; boolean[] pm = new boolean[lw * lh]; float[] o = new float[3];
                for (int y = 0; y < lh; y++) for (int x = 0; x < lw; x++) { if (proj(f, fLoA + (x * LS + 0.5) / fppr, fLaB - (y * LS + 0.5) / fppr, o)) { pg[y * lw + x] = f.y[(int) o[1] * f.w + (int) o[0]] & 255; pm[y * lw + x] = true; } }
                int Rr = (int) Math.max(3, Math.min(14, Math.toRadians(3.5) * fppr / LS)); double best = 1e18; int bx = 0, by = 0;
                for (int dy = -Rr; dy <= Rr; dy++) for (int dx = -Rr; dx <= Rr; dx++) {
                    double sad = 0; int cnt = 0;
                    for (int y = Math.max(0, -dy); y < Math.min(lh, lh - dy); y += 2) for (int x = Math.max(0, -dx); x < Math.min(lw, lw - dx); x += 2) {
                        int q = y * lw + x, t = (y + dy) * lw + x + dx;
                        if (pm[q] && lwt[t] > 0) { sad += Math.abs(pg[q] - lg[t]); cnt++; }
                    }
                    if (cnt > 150) { double e = sad / cnt * (1 + 0.004 * (Math.abs(dx) + Math.abs(dy))); if (e < best) { best = e; bx = dx; by = dy; } }
                }
                f.dLon = (float) (bx * LS / fppr); f.dLat = (float) (-by * LS / fppr);
            }
            final float dLon = f.dLon, dLat = f.dLat;
            Par.range(0, H, new Par.Body() {
                public void run(int y) {
                    float[] o = new float[3]; double lat = fLaB - (y + 0.5) / fppr - dLat;
                    for (int x = 0; x < W; x++) {
                        if (!proj(f, fLoA + (x + 0.5) / fppr - dLon, lat, o)) continue;
                        int iu = (int) o[0], iv = (int) o[1]; float fu = o[0] - iu, fv = o[1] - iv; int p = iv * f.w + iu;
                        float t = (f.y[p] & 255) + ((f.y[p + 1] & 255) - (f.y[p] & 255)) * fu, b = (f.y[p + f.w] & 255) + ((f.y[p + f.w + 1] & 255) - (f.y[p + f.w] & 255)) * fu, yv = t + (b - t) * fv;
                        int pc = Math.min(f.ch - 1, iv * f.ch / f.h) * f.cw + Math.min(f.cw - 1, iu * f.cw / f.w);
                        float cb = (f.u[pc] & 255) - 128f, cr = (f.v[pc] & 255) - 128f;
                        float r = yv + 1.402f * cr, g = yv - 0.344136f * cb - 0.714136f * cr, bl = yv + 1.772f * cb;
                        int q = y * W + x; float wn = o[2], ws = wsum[q], a = wn / (ws + wn); int c = can[q];
                        if (ws > 0) { r = ((c >> 16) & 255) + (r - ((c >> 16) & 255)) * a; g = ((c >> 8) & 255) + (g - ((c >> 8) & 255)) * a; bl = (c & 255) + (bl - (c & 255)) * a; }
                        int ri = (int) (r + 0.5f), gi = (int) (g + 0.5f), bi = (int) (bl + 0.5f);
                        can[q] = 0xFF000000 | (ri < 0 ? 0 : ri > 255 ? 255 : ri) << 16 | (gi < 0 ? 0 : gi > 255 ? 255 : gi) << 8 | (bi < 0 ? 0 : bi > 255 ? 255 : bi);
                        wsum[q] = ws + wn;
                    }
                }
            });
            for (int y = 0; y < lh; y++) for (int x = 0; x < lw; x++) { int q = Math.min(H - 1, y * LS) * W + Math.min(W - 1, x * LS); if (wsum[q] > 0) { int c = can[q]; lg[y * lw + x] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8; lwt[y * lw + x] = 1; } }
            if (pr != null) pr.on((k + 1) / (float) n);
        }
        Out out = new Out(); out.full = full; out.lonSpan = (float) (loB - loA); out.latSpan = (float) (laB - laA);
        if (full && sphere) { out.argb = can; out.w = W; out.h = H; return out; }
        // crop to the covered rows / columns
        int x0 = W, x1 = -1, y0 = H, y1 = -1;
        for (int y = 0; y < H; y += 2) for (int x = 0; x < W; x += 2) if (wsum[y * W + x] > 0) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        if (x1 < 0) throw new IOException("nothing stitched");
        if (full) { x0 = 0; x1 = W - 1; }
        int cw = (x1 - x0 + 1) & ~1, chh = (y1 - y0 + 1) & ~1; int[] o = new int[cw * chh];
        for (int y = 0; y < chh; y++) System.arraycopy(can, (y0 + y) * W + x0, o, y * cw, cw);
        for (int i = 0; i < o.length; i++) if (o[i] == 0) o[i] = 0xFF000000;
        out.argb = o; out.w = cw; out.h = chh; return out;
    }

    /** Perspective view of an equirectangular image (interactive 360 viewer). fov = vertical field of view in radians. */
    public static void view(final int[] eq, final int ew, final int eh, final float yaw, final float pitch, final float fov, final int[] out, final int W, final int H) {
        final double f = H * 0.5 / Math.tan(fov * 0.5), cp = Math.cos(pitch), sp = Math.sin(pitch), cy = Math.cos(yaw), sy = Math.sin(yaw);
        Par.range(0, H, new Par.Body() {
            public void run(int j) {
                for (int i = 0; i < W; i++) {
                    double x = i - W * 0.5 + 0.5, yv = H * 0.5 - j - 0.5, z = f;
                    double y2 = yv * cp + z * sp, z2 = -yv * sp + z * cp;           // pitch
                    double x3 = x * cy + z2 * sy, z3 = -x * sy + z2 * cy;            // yaw
                    double lon = Math.atan2(x3, z3), lat = Math.atan2(y2, Math.sqrt(x3 * x3 + z3 * z3));
                    int ex = (int) ((lon / (2 * Math.PI) + 0.5) * ew), ey = (int) ((0.5 - lat / Math.PI) * eh);
                    ex = ((ex % ew) + ew) % ew; ey = ey < 0 ? 0 : ey >= eh ? eh - 1 : ey;
                    out[j * W + i] = eq[ey * ew + ex];
                }
            }
        });
    }
}
