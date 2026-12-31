package app.ultrazoom.sr.d3;

/** Software z-buffer renderer for a coloured triangle mesh (orthographic view, one light with the viewer). */
public final class MeshRender {
    private MeshRender() { }

    /**
     * Draw into `out` (W x H, ARGB). The mesh is rotated by yaw (about the vertical) and pitch about its bounding-box centre;
     * zoom 1 fits the object. mode: 0 colour with shading, 1 plain grey shading (shape only), 2 colour without shading.
     */
    public static void render(TriMesh m, int[] out, float[] zb, int W, int H, float yaw, float pitch, float zoom, float panX, float panY, int mode, int bg) {
        java.util.Arrays.fill(out, bg); java.util.Arrays.fill(zb, Float.NEGATIVE_INFINITY);
        if (m == null || m.nt() == 0) return; if (m.nrm == null) m.normals();
        float[] b = m.bounds(); float cx = (b[0] + b[3]) / 2, cy = (b[1] + b[4]) / 2, cz = (b[2] + b[5]) / 2, rad = 0.5f * (float) Math.sqrt((b[3] - b[0]) * (b[3] - b[0]) + (b[4] - b[1]) * (b[4] - b[1]) + (b[5] - b[2]) * (b[5] - b[2]));
        float s = Math.min(W, H) * 0.48f / Math.max(1e-9f, rad) * zoom, cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw), cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        int nv = m.nv(); float[] px = new float[nv], py = new float[nv], pz = new float[nv], sh = new float[nv];
        for (int i = 0; i < nv; i++) {
            float x = m.v[i * 3] - cx, y = m.v[i * 3 + 1] - cy, z = m.v[i * 3 + 2] - cz, x1 = cyw * x + syw * z, z1 = -syw * x + cyw * z, y2 = cp * y - sp * z1, z2 = sp * y + cp * z1;
            px[i] = W / 2f + panX + x1 * s; py[i] = H / 2f + panY + y2 * s; pz[i] = -z2;   // camera looks along +z of the object frame: nearer = smaller z2
            float nx = m.nrm[i * 3], ny = m.nrm[i * 3 + 1], nz = m.nrm[i * 3 + 2], nz1 = -syw * nx + cyw * nz, nz2 = sp * ny + cp * nz1;
            sh[i] = 0.35f + 0.65f * Math.abs(nz2);
        }
        for (int t = 0; t < m.tri.length; t += 3) {
            int a = m.tri[t], bb = m.tri[t + 1], c = m.tri[t + 2];
            float x0 = px[a], y0 = py[a], x1 = px[bb], y1 = py[bb], x2 = px[c], y2 = py[c];
            int minX = (int) Math.max(0, Math.floor(Math.min(x0, Math.min(x1, x2)))), maxX = (int) Math.min(W - 1, Math.ceil(Math.max(x0, Math.max(x1, x2)))), minY = (int) Math.max(0, Math.floor(Math.min(y0, Math.min(y1, y2)))), maxY = (int) Math.min(H - 1, Math.ceil(Math.max(y0, Math.max(y1, y2))));
            if (minX > maxX || minY > maxY) continue;
            float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0); if (Math.abs(area) < 1e-9f) continue; float inv = 1 / area;
            int ca = m.col[a], cb = m.col[bb], cc = m.col[c]; boolean tx = m.uv != null && m.tex != null && mode != 1; int ub = t * 2, TW = m.texW;
            for (int y = minY; y <= maxY; y++) for (int x = minX; x <= maxX; x++) {
                float w1 = ((x - x0) * (y2 - y0) - (x2 - x0) * (y - y0)) * inv, w2 = ((x1 - x0) * (y - y0) - (x - x0) * (y1 - y0)) * inv, w0 = 1 - w1 - w2;
                if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue;
                float z = w0 * pz[a] + w1 * pz[bb] + w2 * pz[c]; int q = y * W + x; if (z <= zb[q]) continue; zb[q] = z;
                float l = mode == 2 ? 1 : w0 * sh[a] + w1 * sh[bb] + w2 * sh[c]; int r, g, bl;
                if (mode == 1) { r = g = bl = (int) (215 * l); }
                else if (tx) { int tu = (int) ((w0 * m.uv[ub] + w1 * m.uv[ub + 2] + w2 * m.uv[ub + 4]) * TW), tvv = (int) ((w0 * m.uv[ub + 1] + w1 * m.uv[ub + 3] + w2 * m.uv[ub + 5]) * TW); int cq = m.tex[Math.max(0, Math.min(TW - 1, tvv)) * TW + Math.max(0, Math.min(TW - 1, tu))]; r = (int) (((cq >> 16) & 255) * l); g = (int) (((cq >> 8) & 255) * l); bl = (int) ((cq & 255) * l); }
                else { r = (int) ((w0 * ((ca >> 16) & 255) + w1 * ((cb >> 16) & 255) + w2 * ((cc >> 16) & 255)) * l); g = (int) ((w0 * ((ca >> 8) & 255) + w1 * ((cb >> 8) & 255) + w2 * ((cc >> 8) & 255)) * l); bl = (int) ((w0 * (ca & 255) + w1 * (cb & 255) + w2 * (cc & 255)) * l); }
                out[q] = 0xFF000000 | Math.min(255, r) << 16 | Math.min(255, g) << 8 | Math.min(255, bl);
            }
        }
    }

    /** View transform shared by render, unproject and project: {cx, cy, cz, scale}. */
    private static float[] frame(TriMesh m, int W, int H, float zoom) {
        float[] b = m.bounds(); float rad = 0.5f * (float) Math.sqrt((b[3] - b[0]) * (b[3] - b[0]) + (b[4] - b[1]) * (b[4] - b[1]) + (b[5] - b[2]) * (b[5] - b[2]));
        return new float[]{(b[0] + b[3]) / 2, (b[1] + b[4]) / 2, (b[2] + b[5]) / 2, Math.min(W, H) * 0.48f / Math.max(1e-9f, rad) * zoom};
    }

    /** The point of the surface shown at pixel (x, y) of a picture drawn by render() with the same arguments and z-buffer; null on the background. */
    public static float[] unproject(TriMesh m, float[] zb, int W, int H, float yaw, float pitch, float zoom, float panX, float panY, int x, int y) {
        if (m == null || zb == null || x < 0 || y < 0 || x >= W || y >= H) return null; float d = zb[y * W + x]; if (d == Float.NEGATIVE_INFINITY) return null;
        float[] f = frame(m, W, H, zoom); float cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw), cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        float x1 = (x - W / 2f - panX) / f[3], y2 = (y - H / 2f - panY) / f[3], z2 = -d, yy = cp * y2 + sp * z2, z1 = -sp * y2 + cp * z2;
        return new float[]{cyw * x1 - syw * z1 + f[0], yy + f[1], syw * x1 + cyw * z1 + f[2]};
    }

    /** Pixel at which render() with the same arguments draws the point X of the model. */
    public static float[] project(TriMesh m, int W, int H, float yaw, float pitch, float zoom, float panX, float panY, float[] X) {
        float[] f = frame(m, W, H, zoom); float cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw), cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        float x = X[0] - f[0], y = X[1] - f[1], z = X[2] - f[2], x1 = cyw * x + syw * z, z1 = -syw * x + cyw * z, y2 = cp * y - sp * z1;
        return new float[]{W / 2f + panX + x1 * f[3], H / 2f + panY + y2 * f[3]};
    }
}
