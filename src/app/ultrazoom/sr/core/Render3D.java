package app.ultrazoom.sr.core;

import java.util.Arrays;

/** Small software renderer (orthographic, z-buffer) for textured height fields. */
public final class Render3D {
    /**
     * z: heights (gw x gh, row-major, same unit as pitch), col: ARGB colour per grid node.
     * yaw/tilt in radians, zoom 1 = fit. step > 1 renders a decimated grid (fast preview). shade 0..1.
     */
    public static void render(float[] z, int[] col, int gw, int gh, float pitch, float zscale, float yaw, float tilt, float zoom,
                              float shade, int step, int[] out, float[] zb, int W, int H, int bgColor) {
        Arrays.fill(out, 0, W * H, bgColor); Arrays.fill(zb, 0, W * H, -Float.MAX_VALUE);
        float zmin = Float.MAX_VALUE, zmax = -Float.MAX_VALUE;
        for (float v : z) { if (v < zmin) zmin = v; if (v > zmax) zmax = v; }
        float zmid = 0.5f * (zmin + zmax), ext = Math.max(gw, gh) * pitch, sc = zoom * 0.92f * Math.min(W, H) / ext;
        float cy = (float) Math.cos(yaw), sy = (float) Math.sin(yaw), ct = (float) Math.cos(tilt), st = (float) Math.sin(tilt);
        int nx = (gw - 1) / step + 1, ny = (gh - 1) / step + 1;
        float[] px = new float[nx * ny], py = new float[nx * ny], pz = new float[nx * ny];
        for (int j = 0; j < ny; j++) for (int i = 0; i < nx; i++) {
            int gi = i * step, gj = j * step;
            float x = (gi - (gw - 1) * 0.5f) * pitch, y = ((gh - 1) * 0.5f - gj) * pitch, zz = (z[gj * gw + gi] - zmid) * zscale;
            float xr = x * cy - y * sy, yr = x * sy + y * cy;          // rotate about the vertical (z) axis
            float y2 = yr * ct - zz * st, z2 = yr * st + zz * ct;        // tilt about the screen x axis
            int q = j * nx + i; px[q] = W * 0.5f + xr * sc; py[q] = H * 0.5f - y2 * sc; pz[q] = z2;
        }
        // light from the upper left, in model space
        float lx = -0.45f, ly = 0.45f, lz = 0.77f;
        for (int j = 0; j < ny - 1; j++) for (int i = 0; i < nx - 1; i++) {
            int q = j * nx + i, gi = i * step, gj = j * step;
            int c = col[gj * gw + gi];
            if (shade > 0) {
                float dzx = (z[gj * gw + Math.min(gw - 1, gi + step)] - z[gj * gw + gi]) * zscale / (pitch * step);
                float dzy = (z[gj * gw + gi] - z[Math.min(gh - 1, gj + step) * gw + gi]) * zscale / (pitch * step);
                float nl = (float) Math.sqrt(dzx * dzx + dzy * dzy + 1), d = (-dzx * lx - dzy * ly + lz) / nl;
                float k = 1f + shade * (Math.max(0.15f, Math.min(1.6f, d / lz)) - 1f);
                int r = (int) (((c >> 16) & 255) * k), g = (int) (((c >> 8) & 255) * k), b = (int) ((c & 255) * k);
                c = 0xFF000000 | (r > 255 ? 255 : r) << 16 | (g > 255 ? 255 : g) << 8 | (b > 255 ? 255 : b);
            }
            tri(out, zb, W, H, px[q], py[q], pz[q], px[q + 1], py[q + 1], pz[q + 1], px[q + nx], py[q + nx], pz[q + nx], c);
            tri(out, zb, W, H, px[q + 1], py[q + 1], pz[q + 1], px[q + nx + 1], py[q + nx + 1], pz[q + nx + 1], px[q + nx], py[q + nx], pz[q + nx], c);
        }
    }

    private static void tri(int[] out, float[] zb, int W, int H, float x0, float y0, float z0, float x1, float y1, float z1, float x2, float y2, float z2, int c) {
        float minx = Math.min(x0, Math.min(x1, x2)), maxx = Math.max(x0, Math.max(x1, x2)), miny = Math.min(y0, Math.min(y1, y2)), maxy = Math.max(y0, Math.max(y1, y2));
        int ix0 = Math.max(0, (int) Math.floor(minx)), ix1 = Math.min(W - 1, (int) Math.ceil(maxx)), iy0 = Math.max(0, (int) Math.floor(miny)), iy1 = Math.min(H - 1, (int) Math.ceil(maxy));
        if (ix0 > ix1 || iy0 > iy1) return;
        float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (Math.abs(area) < 1e-6f) return;
        float ia = 1f / area;
        for (int y = iy0; y <= iy1; y++) for (int x = ix0; x <= ix1; x++) {
            float fx = x + 0.5f, fy = y + 0.5f;
            float w0 = ((x1 - fx) * (y2 - fy) - (x2 - fx) * (y1 - fy)) * ia, w1 = ((x2 - fx) * (y0 - fy) - (x0 - fx) * (y2 - fy)) * ia, w2 = 1f - w0 - w1;
            if (w0 < -0.02f || w1 < -0.02f || w2 < -0.02f) continue;
            float zz = w0 * z0 + w1 * z1 + w2 * z2; int q = y * W + x;
            if (zz > zb[q]) { zb[q] = zz; out[q] = c; }
        }
    }
}
