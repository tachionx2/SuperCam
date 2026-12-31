package app.ultrazoom.sr.core;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/** Height-field mesh export: binary STL (closed solid with base, printable) and textured OBJ. */
public final class Mesh {
    private static void tri(DataOutputStream o, ByteBuffer b, float[] a, float[] c, float[] d) throws IOException {
        float ux = c[0] - a[0], uy = c[1] - a[1], uz = c[2] - a[2], vx = d[0] - a[0], vy = d[1] - a[1], vz = d[2] - a[2];
        float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz); if (l < 1e-12f) l = 1;
        b.clear(); b.putFloat(nx / l).putFloat(ny / l).putFloat(nz / l);
        b.putFloat(a[0]).putFloat(a[1]).putFloat(a[2]).putFloat(c[0]).putFloat(c[1]).putFloat(c[2]).putFloat(d[0]).putFloat(d[1]).putFloat(d[2]).putShort((short) 0);
        o.write(b.array(), 0, 50);
    }

    /** z: heights in mm (row-major, w x h), pitch: mm per sample, base: thickness below the lowest point. */
    public static void writeStl(File f, float[] z, int w, int h, float pitch, float base) throws IOException {
        DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f), 1 << 16));
        try {
            int n = (w - 1) * (h - 1) * 2 + 4 * (w - 1) + 4 * (h - 1) + 2;
            byte[] hd = new byte[80]; byte[] t = "UltraZoom SR height field".getBytes(); System.arraycopy(t, 0, hd, 0, t.length); o.write(hd);
            ByteBuffer b = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(n); o.write(b.array(), 0, 4);
            for (int y = 0; y < h - 1; y++) for (int x = 0; x < w - 1; x++) {
                float[] p00 = v(x, y, z, w, h, pitch), p10 = v(x + 1, y, z, w, h, pitch), p01 = v(x, y + 1, z, w, h, pitch), p11 = v(x + 1, y + 1, z, w, h, pitch);
                tri(o, b, p00, p01, p10); tri(o, b, p10, p01, p11);
            }
            for (int x = 0; x < w - 1; x++) { // front / back walls
                float[] a = v(x, h - 1, z, w, h, pitch), c = v(x + 1, h - 1, z, w, h, pitch), a0 = {a[0], a[1], -base}, c0 = {c[0], c[1], -base};
                tri(o, b, a, a0, c); tri(o, b, c, a0, c0);
                a = v(x, 0, z, w, h, pitch); c = v(x + 1, 0, z, w, h, pitch); a0 = new float[]{a[0], a[1], -base}; c0 = new float[]{c[0], c[1], -base};
                tri(o, b, a, c, a0); tri(o, b, c, c0, a0);
            }
            for (int y = 0; y < h - 1; y++) { // side walls
                float[] a = v(0, y, z, w, h, pitch), c = v(0, y + 1, z, w, h, pitch), a0 = {a[0], a[1], -base}, c0 = {c[0], c[1], -base};
                tri(o, b, a, a0, c); tri(o, b, c, a0, c0);
                a = v(w - 1, y, z, w, h, pitch); c = v(w - 1, y + 1, z, w, h, pitch); a0 = new float[]{a[0], a[1], -base}; c0 = new float[]{c[0], c[1], -base};
                tri(o, b, a, c, a0); tri(o, b, c, c0, a0);
            }
            float X = (w - 1) * pitch, Y = (h - 1) * pitch;
            tri(o, b, new float[]{0, 0, -base}, new float[]{X, 0, -base}, new float[]{0, Y, -base}); tri(o, b, new float[]{X, 0, -base}, new float[]{X, Y, -base}, new float[]{0, Y, -base});
        } finally { o.close(); }
    }

    private static float[] v(int x, int y, float[] z, int w, int h, float pitch) { return new float[]{x * pitch, (h - 1 - y) * pitch, z[y * w + x]}; }

    public static void writeObj(File obj, File mtl, String texture, float[] z, int w, int h, float pitch) throws IOException {
        PrintWriter m = new PrintWriter(new FileWriter(mtl));
        try { m.println("newmtl surface\nKa 1 1 1\nKd 1 1 1\nKs 0 0 0\nmap_Kd " + texture); } finally { m.close(); }
        PrintWriter o = new PrintWriter(new BufferedWriter(new FileWriter(obj), 1 << 16));
        try {
            o.println("# UltraZoom SR - units: mm\nmtllib " + mtl.getName() + "\nusemtl surface");
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) o.printf(Locale.US, "v %.4f %.4f %.4f\n", x * pitch, (h - 1 - y) * pitch, z[y * w + x]);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) o.printf(Locale.US, "vt %.5f %.5f\n", x / (float) (w - 1), 1f - y / (float) (h - 1));
            for (int y = 0; y < h - 1; y++) for (int x = 0; x < w - 1; x++) {
                int a = y * w + x + 1, b = a + 1, c = a + w, d = c + 1;
                o.println("f " + a + "/" + a + " " + c + "/" + c + " " + b + "/" + b); o.println("f " + b + "/" + b + " " + c + "/" + c + " " + d + "/" + d);
            }
        } finally { o.close(); }
    }
}
