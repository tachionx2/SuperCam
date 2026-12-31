package app.ultrazoom.sr.core;

import java.io.IOException;

/** Stereo pair rectification (vertical disparity and roll removed, convergence at the scene centre) and anaglyph / side-by-side output. */
public final class Stereo {
    public static final class Out { public int[] ana, sbs; public int w, h; public float disparity; }

    static int[] rot(int[] a, int[] dim, int rot) {
        int w = dim[0], h = dim[1]; if (rot == 0) return a;
        boolean sw = rot == 90 || rot == 270; int nw = sw ? h : w, nh = sw ? w : h; int[] o = new int[nw * nh];
        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
            int sx, sy;
            if (rot == 90) { sx = y; sy = h - 1 - x; } else if (rot == 180) { sx = w - 1 - x; sy = h - 1 - y; } else { sx = w - 1 - y; sy = x; }
            o[y * nw + x] = a[sy * w + sx];
        }
        dim[0] = nw; dim[1] = nh; return o;
    }

    private static float[] gray(int[] a) { float[] g = new float[a.length]; for (int i = 0; i < a.length; i++) { int c = a[i]; g[i] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) / 256f; } return g; }

    /** Frame 0 = left eye, frame 1 = right eye; rot = clockwise rotation that makes the frames upright. */
    public static Out make(Session s, int maxSide, int rot) throws IOException {
        if (s.n < 2) throw new IOException("two frames needed");
        float k = Math.min(1f, maxSide / (float) Math.max(s.cropW, s.cropH)); int ow = Math.max(2, Math.round(s.cropW * k)) & ~1, oh = Math.max(2, Math.round(s.cropH * k)) & ~1;
        int[] d = {ow, oh}; int[] L = rot(FocusStack.plane(s, 0, null, ow, oh), d, rot); d[0] = ow; d[1] = oh; int[] R = rot(FocusStack.plane(s, 1, null, ow, oh), d, rot);
        final int w = d[0], h = d[1];
        Align.Flow f = Align.align(Align.pyramid(gray(L), w, h), Align.pyramid(gray(R), w, h), Align.AFFINE, true);
        float ci = (f.nx - 1) * 0.5f, cj = (f.ny - 1) * 0.5f, c0 = 0.5f * (f.aff[0] + f.aff[1] * ci + f.aff[2] * cj), theta = 0.5f * f.aff[4] / Align.S;
        Out o = new Out(); o.w = w; o.h = h; o.disparity = c0; o.ana = new int[w * h]; o.sbs = new int[2 * w * h];
        for (int y = 0; y < h; y++) {
            float gj = (y + 0.5f) / Align.S - 0.5f;
            for (int x = 0; x < w; x++) {
                float gi = (x + 0.5f) / Align.S - 0.5f;
                // right eye: keep the horizontal parallax, remove vertical offset and roll, converge on the image centre
                float u = x + c0 - theta * (y - h * 0.5f), v = y + 0.5f * (f.aff[3] + f.aff[4] * gi + f.aff[5] * gj);
                int iu = Math.round(u), iv = Math.round(v); int l = L[y * w + x], r = iu < 0 || iv < 0 || iu >= w || iv >= h ? l : R[iv * w + iu];
                float lr = (l >> 16) & 255, lg = (l >> 8) & 255, lb = l & 255, rr = (r >> 16) & 255, rg = (r >> 8) & 255, rb = r & 255;
                // Dubois least-squares anaglyph (red / cyan)
                int R8 = (int) (0.437f * lr + 0.449f * lg + 0.164f * lb - 0.011f * rr - 0.032f * rg - 0.007f * rb);
                int G8 = (int) (-0.062f * lr - 0.062f * lg - 0.024f * lb + 0.377f * rr + 0.761f * rg + 0.009f * rb);
                int B8 = (int) (-0.048f * lr - 0.050f * lg - 0.017f * lb - 0.026f * rr - 0.093f * rg + 1.234f * rb);
                o.ana[y * w + x] = 0xFF000000 | (R8 < 0 ? 0 : R8 > 255 ? 255 : R8) << 16 | (G8 < 0 ? 0 : G8 > 255 ? 255 : G8) << 8 | (B8 < 0 ? 0 : B8 > 255 ? 255 : B8);
                o.sbs[y * 2 * w + x] = l; o.sbs[y * 2 * w + w + x] = r;
            }
        }
        return o;
    }
}
