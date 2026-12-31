package app.ultrazoom.sr.core;

import java.io.*;
import java.util.Locale;
import java.util.Properties;

/** A capture session on disk: N frames (YUV420 planar 8-bit or Bayer 16-bit) plus metadata. */
public final class Session {
    public static final int YUV = 0, BAYER = 1;
    public File dir;
    public int type, w, h, n;
    public int cfa;                      // 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR
    public float[] black = {0, 0, 0, 0}; // per CFA position
    public float white = 1023;
    public float[] wb = {1, 1, 1};       // R,G,B gains
    public float[] ccm = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    public int rot;                      // clockwise degrees to display upright
    public int cropX, cropY, cropW, cropH; // output crop inside the stored ROI
    public int fullW, fullH, roiX, roiY; // ROI position on the full sensor (for shading map)
    public float[] lsm; public int lsmW, lsmH; // lens shading gains, 4 per cell (R,Ge,Go,B)
    public String mode = "SR", info = "";
    public long expNs; public int iso; public float zoom = 1;
    /** Factor by which the camera had already enlarged the frames (digital part of the zoom done by the ISP); 1 = sensor-native sampling. */
    public float up = 1;
    public float[] focus = {};           // per-frame focus distance in diopters (focus stacking)
    public float focalMm, sensorWmm;     // lens focal length and sensor width covered by the stored ROI

    public File frame(int i) { return new File(dir, String.format(Locale.US, "f%05d.raw", i)); }

    public long frameBytes() { return type == YUV ? (long) w * h + 2L * (w / 2) * (h / 2) : 2L * w * h; }

    private static String fa(float[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) sb.append(','); sb.append(a[i]); }
        return sb.toString();
    }

    private static float[] pa(String s, float[] def) {
        if (s == null || s.length() == 0) return def;
        String[] t = s.split(",");
        float[] a = new float[t.length];
        for (int i = 0; i < t.length; i++) a[i] = Float.parseFloat(t[i]);
        return a;
    }

    public void save() throws IOException {
        Properties p = new Properties();
        p.setProperty("type", "" + type); p.setProperty("w", "" + w); p.setProperty("h", "" + h);
        p.setProperty("n", "" + n); p.setProperty("cfa", "" + cfa); p.setProperty("black", fa(black));
        p.setProperty("white", "" + white); p.setProperty("wb", fa(wb)); p.setProperty("ccm", fa(ccm));
        p.setProperty("rot", "" + rot);
        p.setProperty("crop", cropX + "," + cropY + "," + cropW + "," + cropH);
        p.setProperty("full", fullW + "," + fullH + "," + roiX + "," + roiY);
        p.setProperty("mode", mode); p.setProperty("info", info);
        p.setProperty("expNs", "" + expNs); p.setProperty("iso", "" + iso); p.setProperty("zoom", "" + zoom); p.setProperty("up", "" + up);
        p.setProperty("focus", fa(focus)); p.setProperty("focalMm", "" + focalMm); p.setProperty("sensorWmm", "" + sensorWmm);
        if (lsm != null) {
            p.setProperty("lsmW", "" + lsmW); p.setProperty("lsmH", "" + lsmH);
            DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(new File(dir, "lsm.bin"))));
            try { for (float v : lsm) o.writeFloat(v); } finally { o.close(); }
        }
        OutputStream os = new FileOutputStream(new File(dir, "meta.properties"));
        try { p.store(os, "UltraZoom SR session"); } finally { os.close(); }
    }

    public static Session load(File dir) throws IOException {
        Properties p = new Properties();
        InputStream is = new FileInputStream(new File(dir, "meta.properties"));
        try { p.load(is); } finally { is.close(); }
        Session s = new Session();
        s.dir = dir;
        s.type = Integer.parseInt(p.getProperty("type", "0"));
        s.w = Integer.parseInt(p.getProperty("w")); s.h = Integer.parseInt(p.getProperty("h"));
        s.n = Integer.parseInt(p.getProperty("n", "0")); s.cfa = Integer.parseInt(p.getProperty("cfa", "0"));
        s.black = pa(p.getProperty("black"), s.black); s.white = Float.parseFloat(p.getProperty("white", "1023"));
        s.wb = pa(p.getProperty("wb"), s.wb); s.ccm = pa(p.getProperty("ccm"), s.ccm);
        s.rot = Integer.parseInt(p.getProperty("rot", "0"));
        float[] c = pa(p.getProperty("crop"), new float[]{0, 0, s.w, s.h});
        s.cropX = (int) c[0]; s.cropY = (int) c[1]; s.cropW = (int) c[2]; s.cropH = (int) c[3];
        float[] f = pa(p.getProperty("full"), new float[]{s.w, s.h, 0, 0});
        s.fullW = (int) f[0]; s.fullH = (int) f[1]; s.roiX = (int) f[2]; s.roiY = (int) f[3];
        s.mode = p.getProperty("mode", "SR"); s.info = p.getProperty("info", "");
        s.expNs = Long.parseLong(p.getProperty("expNs", "0")); s.iso = Integer.parseInt(p.getProperty("iso", "0"));
        s.zoom = Float.parseFloat(p.getProperty("zoom", "1")); s.up = Math.max(1f, Float.parseFloat(p.getProperty("up", "1")));
        s.focus = pa(p.getProperty("focus"), s.focus); s.focalMm = Float.parseFloat(p.getProperty("focalMm", "0")); s.sensorWmm = Float.parseFloat(p.getProperty("sensorWmm", "0"));
        if (p.getProperty("lsmW") != null && new File(dir, "lsm.bin").exists()) {
            s.lsmW = Integer.parseInt(p.getProperty("lsmW")); s.lsmH = Integer.parseInt(p.getProperty("lsmH"));
            s.lsm = new float[s.lsmW * s.lsmH * 4];
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir, "lsm.bin"))));
            try { for (int i = 0; i < s.lsm.length; i++) s.lsm[i] = in.readFloat(); } finally { in.close(); }
        }
        // trust the files actually present
        int cnt = 0;
        while (s.frame(cnt).exists() && s.frame(cnt).length() >= s.frameBytes()) cnt++;
        if (s.n == 0 || cnt < s.n) s.n = cnt;
        return s;
    }

    /** Half-resolution luminance proxy (2x2 sums) used for alignment. Values roughly 0..255. */
    public float[] gray(int i) throws IOException {
        int gw = w / 2, gh = h / 2;
        float[] g = new float[gw * gh];
        RandomAccessFile f = new RandomAccessFile(frame(i), "r");
        try {
            int strip = 64; // rows (even)
            if (type == YUV) {
                byte[] b = new byte[w * strip];
                for (int y = 0; y < gh * 2; y += strip) {
                    int rows = Math.min(strip, gh * 2 - y);
                    f.seek((long) y * w); f.readFully(b, 0, rows * w);
                    for (int r = 0; r < rows; r += 2) {
                        int o = (y + r) / 2 * gw, p0 = r * w, p1 = p0 + w;
                        for (int x = 0; x < gw; x++) {
                            int q = 2 * x;
                            g[o + x] = ((b[p0 + q] & 255) + (b[p0 + q + 1] & 255) + (b[p1 + q] & 255) + (b[p1 + q + 1] & 255)) * 0.25f;
                        }
                    }
                }
            } else {
                byte[] b = new byte[w * strip * 2];
                float bl = black[0] + black[1] + black[2] + black[3];
                float k = 255f / (float) Math.sqrt(Math.max(1f, 4 * white - bl));
                for (int y = 0; y < gh * 2; y += strip) {
                    int rows = Math.min(strip, gh * 2 - y);
                    f.seek((long) y * w * 2); f.readFully(b, 0, rows * w * 2);
                    for (int r = 0; r < rows; r += 2) {
                        int o = (y + r) / 2 * gw, p0 = r * w * 2, p1 = p0 + w * 2;
                        for (int x = 0; x < gw; x++) {
                            int q = 4 * x;
                            int v = ((b[p0 + q] & 255) | (b[p0 + q + 1] & 255) << 8) + ((b[p0 + q + 2] & 255) | (b[p0 + q + 3] & 255) << 8)
                                  + ((b[p1 + q] & 255) | (b[p1 + q + 1] & 255) << 8) + ((b[p1 + q + 2] & 255) | (b[p1 + q + 3] & 255) << 8);
                            float d = v - bl;
                            g[o + x] = d > 0 ? (float) Math.sqrt(d) * k : 0f; // variance-stabilised
                        }
                    }
                }
            }
        } finally { f.close(); }
        return g;
    }
}
