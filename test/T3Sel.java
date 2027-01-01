
import app.ultrazoom.sr.d3.*;
/** Frame selection from the rotation-sensor log of a video. */
public class T3Sel {
    static float[] rz(double deg) { double a = Math.toRadians(deg); float c = (float) Math.cos(a), s = (float) Math.sin(a); return new float[]{c, 0, s, 0, 1, 0, -s, 0, c}; }   // turn about the vertical axis of the picture
    public static void main(String[] a) {
        boolean ok = true; java.util.Random rnd = new java.util.Random(1);
        // 1) 30 s walk around a subject: 360 degrees, with pauses (speed drops every 2 s) and hand shake
        int n = 1500; long[] t = new long[n]; float[][] R = new float[n][]; double ang = 0;
        for (int i = 0; i < n; i++) { t[i] = i * 20; double sp = 12 * (1 + 0.9 * Math.sin(2 * Math.PI * t[i] / 2000.0)); ang += sp * 0.02; R[i] = rz(ang + rnd.nextGaussian() * 0.05); }
        long[] s = Guide.selectFrames(t, R, 30000, 60); double maxStep = 0, meanSp = 0, allSp = 0;
        for (int k = 0; k < s.length; k++) { int i = Guide.nearest(t, s[k]); double sp = 12 * (1 + 0.9 * Math.sin(2 * Math.PI * t[i] / 2000.0)); meanSp += sp / s.length; if (k > 0) { int j = Guide.nearest(t, s[k - 1]); maxStep = Math.max(maxStep, Math.toDegrees(Math.acos(Math.min(1, R[i][2] * R[j][2] + R[i][5] * R[j][5] + R[i][8] * R[j][8])))); } }
        double s1 = 0, s2 = 0; for (int i = 0; i < n; i++) { double sp = 12 * (1 + 0.9 * Math.sin(2 * Math.PI * t[i] / 2000.0)); s1 += sp; s2 += sp * sp; } allSp = s2 / s1;   // what frames evenly spaced in angle would meet
        System.out.printf("walk around: %d frames, largest turn between two %.1f deg, mean turning speed at the chosen instants %.1f deg/s (frames evenly spaced in angle: %.1f)%n", s.length, maxStep, meanSp, allSp); ok &= s.length >= 30 && s.length <= 60 && maxStep < 16 && meanSp < allSp;
        // 2) phone standing still (turntable): evenly in time
        for (int i = 0; i < n; i++) R[i] = rz(rnd.nextGaussian() * 0.02); s = Guide.selectFrames(t, R, 30000, 60); long gmin = Long.MAX_VALUE, gmax = 0; for (int k = 1; k < s.length; k++) { gmin = Math.min(gmin, s[k] - s[k - 1]); gmax = Math.max(gmax, s[k] - s[k - 1]); }
        System.out.printf("phone still: %d frames, gaps %d..%d ms%n", s.length, gmin, gmax); ok &= s.length >= 30 && s.length <= 60 && gmin >= 250;
        // 3) very fast spin: the step widens so that at most 60 remain
        ang = 0; for (int i = 0; i < n; i++) { ang += 80 * 0.02; R[i] = rz(ang); } s = Guide.selectFrames(t, R, 30000, 60); System.out.println("fast spin: " + s.length + " frames"); ok &= s.length <= 60 && s.length >= 20;
        System.out.println("no log: " + (Guide.selectFrames(new long[3], new float[3][], 30000, 60) == null) + "  -> " + (ok ? "OK" : "FAIL"));
    }
}
